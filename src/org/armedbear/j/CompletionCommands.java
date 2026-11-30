/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.armedbear.j.Constants.CTRL_MASK;

import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JLayeredPane;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.undo.CompoundEdit;

/** Explicit, asynchronous prefix completion shared by language modes. */
public final class CompletionCommands {
    private CompletionCommands() {}

    /** An expected provider refusal with actionable, user-facing text (not a server diagnostic). */
    public static final class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }

        private void report(Editor editor, CompletionRequest request) {
            Display display = editor.getDisplay();
            if (display.getClientProperty(Notice.class) instanceof Notice last
                    && last.matches(editor, request) && getMessage().equals(last.message()))
                return;
            display.putClientProperty(Notice.class, new Notice(new WeakReference<>(editor.getBuffer()),
                    request.revision(), request.caretOffset(), request.context(), getMessage()));
            editor.status(getMessage());
        }
    }

    // Per display; do not retain a closed buffer or its captured source text.
    private record Notice(WeakReference<Buffer> buffer, long revision, int caret,
            Map<String, String> context, String message) {
        boolean matches(Editor editor, CompletionRequest request) {
            return buffer.get() == editor.getBuffer() && revision == request.revision()
                    && caret == request.caretOffset() && context.equals(request.context());
        }
    }

    private static Throwable providerFailure(Throwable error) {
        while (error instanceof java.util.concurrent.CompletionException && error.getCause() != null)
            error = error.getCause();
        return error;
    }

    /** An accepted completion, replayed literally without consulting a provider. */
    public record PrefixReplacement(int prefixLength, int suffixLength, String text) {
        public void apply(Editor editor) {
            if (!editor.checkReadOnly() || editor.getDotOffset() < prefixLength
                    || editor.getDotOffset() + suffixLength > editor.getDotLine().length())
                return;
            editor.getBuffer().withWriteLock(() -> {
                if (!editor.checkEditAllowed(editor.getDotLine(), editor.getDotOffset() - prefixLength,
                        editor.getDotLine(), editor.getDotOffset() + suffixLength))
                    return;
                CompoundEdit edit = editor.beginCompoundEdit();
                try {
                    editor.deleteRegion(
                        new Position(editor.getDotLine(), editor.getDotOffset() - prefixLength),
                        new Position(editor.getDotLine(), editor.getDotOffset() + suffixLength));
                    editor.insertString(text);
                }
                finally {
                    editor.endCompoundEdit(edit);
                }
            });
        }
    }

    private static final ThreadPoolExecutor WORKERS =
            new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32), task -> {
                Thread thread = new Thread(task, "j-completion");
                thread.setDaemon(true);
                return thread;
            });

    static {
        WORKERS.allowCoreThreadTimeOut(true);
    }

    /** Runs a CPU-only provider on the bounded completion pool, completing on failure or cancellation. */
    public static <T> CompletionStage<T> computeAsync(Supplier<T> work, CancellationToken cancellation) {
        CompletableFuture<T> result = new CompletableFuture<>();
        AutoCloseable subscription = cancellation.onCancel(() -> result.cancel(false));
        result.whenComplete((value, error) -> {
            try {
                subscription.close();
            }
            catch (Exception e) {
                Log.error(e);
            }
        });
        try {
            WORKERS.execute(() -> {
                try {
                    cancellation.throwIfCancelled();
                    result.complete(work.get());
                }
                catch (RuntimeException | Error e) {
                    result.completeExceptionally(e);
                }
            });
        }
        catch (RuntimeException e) {
            result.completeExceptionally(e);
        }
        return result;
    }

    /** For mode overrides that add immutable language/project/namespace context. */
    public static CompletionRequest capture(Editor editor, Map<String, String> context) {
        Buffer buffer = editor.getBuffer();
        if (editor.getDot() == null || editor.getMark() != null || buffer.isBusy() || buffer.isReadOnly()
                || !buffer.getEditInputPolicy().allowsAssists())
            return null;
        CompletionRequest[] captured = new CompletionRequest[1];
        buffer.withReadLock(() -> {
            Line line = editor.getDotLine();
            if (line == null)
                return;
            int caret = editor.getDotOffset();
            if (caret > line.length() || editor.getDisplay().getAbsoluteCaretCol() != buffer.getCol(line, caret))
                return;
            int start = caret;
            String text = line.getText();
            while (start > 0) {
                int cp = text.codePointBefore(start);
                // AWT delivers supplementary input as two typed events. Retain
                // the partial prefix between them, but never query a provider for it.
                if (!buffer.getMode().isIdentifierPart(cp) && !(cp >= 0xd800 && cp <= 0xdfff))
                    break;
                start -= Character.charCount(cp);
            }
            int base = 0;
            Line scan = buffer.getFirstLine();
            while (scan != null && scan != line) {
                base += scan.length() + 1;
                scan = scan.next();
            }
            if (scan != null)
                captured[0] = new CompletionRequest(buffer
                        .getText(), buffer.getTextRevision(), base + caret, line.substring(start, caret), context);
        });
        return captured[0];
    }

    private static boolean completeCodePoints(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i == text.length() || !Character.isLowSurrogate(text.charAt(i)))
                    return false;
            } else if (Character.isLowSurrogate(c))
                return false;
        }
        return true;
    }

    public static void completeAtPoint(Editor editor) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> completeAtPoint(editor));
            return;
        }
        if (!editor.getBuffer().getEditInputPolicy().allowsAssists()) {
            editor.status("No completion here");
            return;
        }
        editor.closeCaretPopup();
        CompletionRequest request = editor.getMode().getCompletionRequest(editor);
        Display display = editor.getDisplay();
        if (display.getClientProperty(Notice.class) instanceof Notice notice
                && (request == null || !notice.matches(editor, request)))
            display.putClientProperty(Notice.class, null);
        if (request == null) {
            editor.status("No completion here");
            return;
        }
        Popup popup = new Popup(editor, request);
        editor.showCaretPopup(popup);
        editor.replacingCaretPopup();
        popup.retain = true;
        popup.request();
    }

    /** Cancellation callbacks run outside the token lock, including late subscriptions. */
    private static final class Cancellation implements CancellationToken {
        private boolean cancelled;
        private final List<Runnable> callbacks = new ArrayList<>();

        @Override
        public synchronized boolean isCancelled() {
            return cancelled;
        }

        @Override
        public AutoCloseable onCancel(Runnable callback) {
            synchronized (this) {
                if (!cancelled) {
                    callbacks.add(callback);
                    return () -> {
                        synchronized (this) {
                            callbacks.remove(callback);
                        }
                    };
                }
            }
            callback.run();
            return () -> {};
        }

        void cancel() {
            final List<Runnable> pending;
            synchronized (this) {
                if (cancelled)
                    return;
                cancelled = true;
                pending = List.copyOf(callbacks);
                callbacks.clear();
            }
            for (Runnable callback : pending) {
                try {
                    callback.run();
                }
                catch (RuntimeException e) {
                    Log.error(e);
                }
            }
        }
    }

    static final class Popup extends JPanel implements CaretPopup {
        private final Editor editor;
        private final Buffer buffer;
        private final Mode mode;
        private final Line line;
        private final int start;
        private final KeyMap keys = new KeyMap();
        private final KeyMap pendingKeys = new KeyMap();
        private final DefaultListModel<CompletionCandidate> model = new DefaultListModel<>();
        private final JList<CompletionCandidate> list = new JList<>(model);
        private final Timer refresh;
        private volatile CompletionRequest context;
        private volatile Cancellation cancellation;
        private Future<?> submitted;
        private volatile boolean closed;
        private boolean prefixEdit;
        private boolean retain;
        private List<CompletionCandidate> candidates = List.of();
        private final Consumer<Editor> watcher;
        private final Buffer.Follower follower;

        Popup(Editor editor, CompletionRequest request) {
            super(new java.awt.BorderLayout());
            this.editor = editor;
            buffer = editor.getBuffer();
            mode = editor.getMode();
            line = editor.getDotLine();
            context = request;
            start = editor.getDotOffset() - request.prefix().length();
            keys.mapKey(KeyEvent.VK_TAB, 0, "completionAccept", this::accept);
            keys.mapKey(KeyEvent.VK_ENTER, 0, "completionAccept", this::accept);
            keys.mapKey(KeyEvent.VK_N, CTRL_MASK, "completionNext", () -> select(1));
            keys.mapKey(KeyEvent.VK_P, CTRL_MASK, "completionPrevious", () -> select(-1));
            keys.mapKey(KeyEvent.VK_ESCAPE, 0, "completionDismiss", editor::closeCaretPopup);
            pendingKeys.mapKey(KeyEvent.VK_ESCAPE, 0, "completionDismiss", editor::closeCaretPopup);
            list.setFocusable(false);
            list.setFont(Display.getPlainFont());
            list.setFixedCellHeight(
                Math.max(Display.getCharHeight(), list.getFontMetrics(list.getFont()).getHeight()) + UIScale.scale(4));
            list.setBackground(editor.getFormatter().getBackgroundColor());
            list.setForeground(editor.getFormatter().getColor(0));
            JScrollPane scroll = new JScrollPane(list);
            scroll.setFocusable(false);
            add(scroll);
            setBorder(BorderFactory.createLineBorder(list.getForeground()));
            refresh = new Timer(100, e -> request());
            refresh.setRepeats(false);
            watcher = ed -> {
                if (!closed && editor.getCaretPopup() == this && !current(context))
                    editor.closeCaretPopup();
            };
            follower = new Buffer.Follower() {
                @Override
                public void textChanged() {
                    Cancellation token = cancellation;
                    if (token != null)
                        token.cancel();
                    SwingUtilities.invokeLater(() -> {
                        if (!closed && buffer.getTextRevision() != context.revision())
                            editor.closeCaretPopup();
                    });
                }

                @Override
                public void vcsChecked() {}
            };
            Editor.registerViewWatcher(watcher);
            buffer.addFollower(follower);
        }

        private boolean sameLocation() {
            return !closed
                    && editor.getBuffer() == buffer
                    && editor.getMode() == mode
                    && editor.getDotLine() == line
                    && editor.getMark() == null;
        }

        private boolean current(CompletionRequest request) {
            return editor.getCaretPopup() == this
                    && sameLocation()
                    && Editor.currentEditor() == editor
                    && buffer.getTextRevision() == request.revision()
                    && request.equals(mode.getCompletionRequest(editor));
        }

        private void cancelRequest() {
            Cancellation token = cancellation;
            if (token != null)
                token.cancel();
            if (submitted != null) {
                submitted.cancel(true);
                submitted = null;
            }
            WORKERS.purge();
        }

        private void request() {
            cancelRequest();
            final CompletionRequest request = context;
            if (!completeCodePoints(request.prefix()))
                return;
            if (!current(request)) {
                editor.closeCaretPopup();
                return;
            }
            final Cancellation token = new Cancellation();
            cancellation = token;
            try {
                submitted = WORKERS.submit(() -> {
                    try {
                        token.throwIfCancelled();
                        CompletionStage<List<CompletionCandidate>> stage = mode.getCompletions(request, token);
                        stage.whenComplete((result, error) -> {
                            final List<CompletionCandidate> copied;
                            try {
                                copied = error == null ? List.copyOf(result) : List.of();
                            }
                            catch (RuntimeException e) {
                                failed(request, token);
                                return;
                            }
                            SwingUtilities.invokeLater(() -> {
                                if (token.isCancelled() || cancellation != token || closed)
                                    return;
                                if (!current(request)) {
                                    if (editor.getCaretPopup() == this)
                                        editor.closeCaretPopup();
                                    return;
                                }
                                if (error != null) {
                                    editor.closeCaretPopup();
                                    Throwable failure = providerFailure(error);
                                    if (failure instanceof Unavailable unavailable)
                                        unavailable.report(editor, request);
                                    else if (!(failure instanceof java.util.concurrent.CancellationException))
                                        editor.status("Completion failed");
                                } else {
                                    editor.getDisplay().putClientProperty(Notice.class, null);
                                    candidates = copied;
                                    filter();
                                    if (model.isEmpty()) {
                                        editor.closeCaretPopup();
                                        editor.status("No completions");
                                    }
                                }
                            });
                        });
                    }
                    catch (RuntimeException | Error e) {
                        failed(request, token);
                    }
                });
            }
            catch (RuntimeException e) {
                failed(request, token);
            }
        }

        private void failed(CompletionRequest request, Cancellation token) {
            SwingUtilities.invokeLater(() -> {
                if (!token.isCancelled() && cancellation == token && editor.getCaretPopup() == this) {
                    boolean valid = current(request);
                    editor.closeCaretPopup();
                    if (valid)
                        editor.status("Completion failed");
                }
            });
        }

        private void filter() {
            CompletionCandidate selected = list.getSelectedValue();
            model.clear();
            for (CompletionCandidate candidate : candidates)
                if (candidate.text().startsWith(context.prefix()))
                    model.addElement(candidate);
            if (!model.isEmpty()) {
                list.setSelectedIndex(0);
                if (selected != null && model.contains(selected))
                    list.setSelectedValue(selected, true);
                attach();
            } else
                detach();
        }

        private void select(int delta) {
            if (!current(context)) {
                editor.closeCaretPopup();
                return;
            }
            if (!model.isEmpty()) {
                int next = Math.floorMod(list.getSelectedIndex() + delta, model.size());
                list.setSelectedIndex(next);
                list.ensureIndexIsVisible(next);
            }
            retain = true;
            editor.replacingCaretPopup();
        }

        private void accept() {
            if (!current(context)) {
                editor.closeCaretPopup();
                return;
            }
            CompletionCandidate chosen = list.getSelectedValue();
            editor.closeCaretPopup();
            if (chosen == null || !editor.checkReadOnly())
                return;
            buffer.withWriteLock(() -> {
                if (buffer.getTextRevision() != context.revision())
                    return;
                String text = line.getText();
                int caret = editor.getDotOffset();
                int end = caret;
                while (end < text.length() && mode.isIdentifierPart(text.codePointAt(end)))
                    end += Character.charCount(text.codePointAt(end));
                // Keep the already typed prefix. Only the accepted suffix is
                // inserted, so repeat does not delete a prefix from before insert mode.
                PrefixReplacement replacement = new PrefixReplacement(0, end - caret,
                        chosen.text().substring(context.prefix().length()));
                replacement.apply(editor);
                InputHandler handler = editor.getInputHandler();
                if (handler != null)
                    handler.recordCompletion(replacement);
                if (Editor.isRecordingMacro())
                    Macro.record(editor, replacement);
            });
        }

        @Override
        public void beforeKeyEvent(Editor ignored, JEvent event) {
            prefixEdit = !editor.isKeySequencePending()
                    && sameLocation()
                    && (editor.getInputHandler() == null
                            || editor.getInputHandler().getCaretShape() != InputHandler.CaretShape.BLOCK)
                    && ((event.getID() == JEvent.KEY_TYPED
                            && (mode.isIdentifierPart((int) event.getKeyChar())
                                    || Character.isSurrogate(event.getKeyChar()))
                            && !Character.isISOControl(event.getKeyChar()))
                            || (event.getID() == JEvent.KEY_PRESSED
                                    && event.getKeyCode() == KeyEvent.VK_BACK_SPACE
                                    && event.getModifiers() == 0));
        }

        @Override
        public void afterCommand(Editor ignored) {
            if (closed)
                return;
            if (retain && current(context)) {
                retain = false;
                editor.replacingCaretPopup();
                return;
            }
            retain = false;
            CompletionRequest next = sameLocation() ? mode.getCompletionRequest(editor) : null;
            CompletionRequest old = context;
            boolean prefixOnly = prefixEdit
                    && next != null
                    && start >= 0
                    && next.context().equals(old.context())
                    && next.revision() != old.revision()
                    && next.caretOffset() - next.prefix().length() == old.caretOffset() - old.prefix().length()
                    && next.source()
                            .substring(0, next.caretOffset() - next.prefix().length())
                            .equals(old.source().substring(0, old.caretOffset() - old.prefix().length()))
                    && next.source().substring(next.caretOffset()).equals(old.source().substring(old.caretOffset()))
                    && (Math.abs(next.prefix().length() - old.prefix().length()) == 1
                            || Math.abs(
                                next.prefix().codePointCount(0, next.prefix().length())
                                        - old.prefix().codePointCount(0, old.prefix().length())) == 1);
            prefixEdit = false;
            if (!prefixOnly)
                return;
            cancelRequest();
            context = next;
            filter();
            if (completeCodePoints(next.prefix()))
                refresh.restart();
            else
                refresh.stop();
            editor.replacingCaretPopup();
        }

        @Override
        public KeyMap getKeyMap() {
            return model.isEmpty() ? pendingKeys : keys;
        }

        @Override
        public boolean handlesTextEntryKeys() {
            return true;
        }

        @Override
        public void scrolled() {
            editor.closeCaretPopup();
        }

        private void attach() {
            JRootPane root = SwingUtilities.getRootPane(editor);
            if (root == null)
                return;
            if (getParent() == null)
                root.getLayeredPane().add(this, JLayeredPane.POPUP_LAYER);
            Display display = editor.getDisplay();
            Point caret = display.getCaretPoint();
            Dimension desired = list.getPreferredSize();
            int width = Math.min(Math.max(180, desired.width + 24), Math.max(0, display.getWidth()));
            int height = Math
                    .min(Math.max(1, Math.min(8, model.size())) * list.getFixedCellHeight() + 6, display.getHeight());
            int x = Math.max(0, Math.min(caret.x, display.getWidth() - width));
            int y = caret.y + Display.getCharHeight() / 2;
            if (y + height > display.getHeight())
                y = Math.max(0, caret.y - Display.getCharHeight() / 2 - height);
            Point position = SwingUtilities.convertPoint(display, x, y, getParent());
            setBounds(position.x, position.y, width, height);
            revalidate();
            repaint();
        }

        private void detach() {
            Container parent = getParent();
            if (parent != null) {
                Rectangle bounds = getBounds();
                parent.remove(this);
                parent.repaint(bounds.x, bounds.y, bounds.width, bounds.height);
            }
        }

        @Override
        public void removed() {
            closed = true;
            refresh.stop();
            cancelRequest();
            buffer.removeFollower(follower);
            Editor.unregisterViewWatcher(watcher);
            detach();
        }
    }
}
