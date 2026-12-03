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
import java.util.Arrays;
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
import javax.swing.Icon;
import javax.swing.JLayeredPane;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.undo.CompoundEdit;
import org.armedbear.j.CancellationToken.Source;
import org.armedbear.j.mode.markdown.DocPane;
import org.armedbear.j.util.Icons;

/** Asynchronous completion shared by language modes. */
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

    /** Exact, prefix, then ordered subsequence; a typed qualifier is literal. */
    public static int matchRank(String prefix, String candidate) {
        if (candidate.length() < prefix.length())
            return -1;
        int i = qualifierEnd(prefix);
        if (i != 0 && (qualifierEnd(candidate) != i || !candidate.regionMatches(0, prefix, 0, i)))
            return -1;
        if (candidate.startsWith(prefix))
            return candidate.length() == prefix.length() ? 0 : 1;
        for (int j = i; j < candidate.length(); ) {
            int cp = candidate.codePointAt(j);
            if (cp == prefix.codePointAt(i)) {
                i += Character.charCount(cp);
                if (i == prefix.length())
                    return 2;
            }
            j += Character.charCount(cp);
        }
        return -1;
    }

    /** The characters of candidate that matchRank matched, ascending; null when it doesn't match. */
    public static int[] matchPositions(String prefix, String candidate) {
        int rank = matchRank(prefix, candidate);
        if (rank < 0)
            return null;
        int[] positions = new int[prefix.length()];
        int i = rank == 2 ? qualifierEnd(prefix) : prefix.length();
        for (int k = 0; k < i; k++)
            positions[k] = k;
        // The same greedy walk as matchRank's.
        for (int j = i; i < prefix.length(); ) {
            int cp = candidate.codePointAt(j);
            int n = Character.charCount(cp);
            if (cp == prefix.codePointAt(i))
                for (int k = 0; k < n; k++)
                    positions[i++] = j + k;
            j += n;
        }
        return positions;
    }

    // Only drawn, by the finders' renderer: never accepted as a finder item.
    private record Shown(CompletionCandidate candidate) implements FinderItem {
        @Override public String matchText() { return candidate.text(); }
        @Override public String label() { return candidate.text(); }
        @Override public int labelOffset() { return 0; }
        @Override public String keyText() { return candidate.source(); }
        @Override public Icon icon() { return candidate.kind().icon(); }

        @Override
        public void accept(Editor editor, boolean otherWindow) {
            throw new UnsupportedOperationException();
        }
    }

    private static int qualifierEnd(String symbol) {
        int slash = symbol.lastIndexOf('/');
        // A Clojure qualified symbol ending in // names the member /.
        if (slash > 1 && slash == symbol.length() - 1 && symbol.charAt(slash - 1) == '/')
            --slash;
        return slash > 0 ? slash + 1 : 0;
    }

    private record Dismissed(WeakReference<Buffer> buffer, WeakReference<Line> line, int start, String prefix) {
        boolean matches(Editor editor, CompletionRequest request) {
            return buffer.get() == editor.getBuffer() && line.get() == editor.getDotLine()
                    && start == editor.getDotOffset() - request.prefix().length() && prefix.equals(request.prefix());
        }
    }

    static void afterPrefixEdit(Editor editor) {
        cancelAutomatic(editor);
        if (Editor.currentEditor() != editor || editor.getCaretPopup() != null || !editor.getMode().completesAsYouType()
                || !editor.getBuffer().getEditInputPolicy().allowsAssists())
            return;
        var pending = new Automatic(editor);
        editor.getDisplay().putClientProperty(Automatic.class, pending);
        Editor.registerViewWatcher(pending.watcher);
        pending.timer.start();
    }

    static void cancelAutomatic(Editor editor) {
        Display display = editor.getDisplay();
        if (display.getClientProperty(Automatic.class) instanceof Automatic pending) {
            pending.timer.stop();
            Editor.unregisterViewWatcher(pending.watcher);
            display.putClientProperty(Automatic.class, null);
        }
    }

    private static final class Automatic {
        final Editor editor;
        final Buffer buffer;
        final Mode mode;
        final long revision;
        final Line line;
        final int offset;
        final Consumer<Editor> watcher;
        final Timer timer;

        Automatic(Editor editor) {
            this.editor = editor;
            buffer = editor.getBuffer();
            mode = editor.getMode();
            revision = buffer.getTextRevision();
            line = editor.getDotLine();
            offset = editor.getDotOffset();
            watcher = ignored -> {
                if (!current())
                    cancelAutomatic(editor);
            };
            timer = new Timer(mode.completeAsYouTypeDelay(), ignored -> open());
            timer.setRepeats(false);
        }

        private boolean current() {
            return Editor.currentEditor() == editor && editor.getBuffer() == buffer && editor.getMode() == mode
                    && editor.getCaretPopup() == null && buffer.getTextRevision() == revision
                    && editor.getDot() != null && editor.getDotLine() == line && editor.getDotOffset() == offset
                    && editor.getMark() == null;
        }

        private void open() {
            cancelAutomatic(editor);
            if (!current() || !mode.completesAsYouType() || !buffer.getEditInputPolicy().allowsAssists()
                    || editor.isKeySequencePending() || (editor.getInputHandler() != null
                        && editor.getInputHandler().getCaretShape() == InputHandler.CaretShape.BLOCK))
                return;
            CompletionRequest request = mode.getCompletionRequest(editor);
            if (request == null || request.prefix().isEmpty() || !completeCodePoints(request.prefix()))
                return;
            Display display = editor.getDisplay();
            if (display.getClientProperty(Dismissed.class) instanceof Dismissed dismissed) {
                if (dismissed.matches(editor, request))
                    return;
                display.putClientProperty(Dismissed.class, null);
            }
            openPopup(editor, request, false);
        }
    }

    public static void completeAtPoint(Editor editor) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> completeAtPoint(editor));
            return;
        }
        cancelAutomatic(editor);
        editor.getDisplay().putClientProperty(Dismissed.class, null);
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
        openPopup(editor, request, true);
    }

    private static void openPopup(Editor editor, CompletionRequest request, boolean explicit) {
        Popup popup = new Popup(editor, request, explicit);
        editor.showCaretPopup(popup);
        if (explicit) {
            editor.replacingCaretPopup();
            popup.retain = true;
        }
        popup.request();
    }

    // Columns of the documentation preview, when the window is wide enough.
    private static final int PREVIEW_COLUMNS = QuickDoc.COLUMNS;

    static final class Popup extends JPanel implements CaretPopup {
        private final Editor editor;
        private final Buffer buffer;
        private final Mode mode;
        private final Line line;
        private final int start;
        private final boolean explicit;
        private final KeyMap keys = new KeyMap();
        private final KeyMap pendingKeys = new KeyMap();
        private final DefaultListModel<CompletionCandidate> model = new DefaultListModel<>();
        private final JList<CompletionCandidate> list = new JList<>(model);
        private final Timer refresh;
        private final Timer previewDelay;
        private final DocPane documentation;
        private final JScrollPane preview;
        private Source previewCancellation;
        private Future<?> previewWork;
        private boolean filtering;
        private CompletionRequest previewContext;
        private CompletionCandidate previewCandidate;
        private volatile CompletionRequest context;
        private volatile Source cancellation;
        private Future<?> submitted;
        private volatile boolean closed;
        private boolean prefixEdit;
        private boolean retain;
        private boolean documented;
        private List<CompletionCandidate> candidates = List.of();
        private final Consumer<Editor> watcher;
        private final Buffer.Follower follower;

        Popup(Editor editor, CompletionRequest request, boolean explicit) {
            super(new java.awt.BorderLayout());
            this.editor = editor;
            this.explicit = explicit;
            buffer = editor.getBuffer();
            mode = editor.getMode();
            line = editor.getDotLine();
            context = request;
            start = editor.getDotOffset() - request.prefix().length();
            keys.mapKey(KeyEvent.VK_TAB, 0, "completionAccept", this::accept);
            keys.mapKey(KeyEvent.VK_ENTER, 0, "completionAccept", this::accept);
            Runnable next = () -> navigate(1, false);
            Runnable previous = () -> navigate(-1, false);
            keys.mapKey(KeyEvent.VK_DOWN, 0, "completionNext", next);
            keys.mapKey(KeyEvent.VK_N, CTRL_MASK, "completionNext", next);
            keys.mapKey(KeyEvent.VK_UP, 0, "completionPrevious", previous);
            keys.mapKey(KeyEvent.VK_P, CTRL_MASK, "completionPrevious", previous);
            keys.mapKey(KeyEvent.VK_PAGE_DOWN, 0, "completionPageDown", () -> navigate(1, true));
            keys.mapKey(KeyEvent.VK_PAGE_UP, 0, "completionPageUp", () -> navigate(-1, true));
            keys.mapKey(KeyEvent.VK_ESCAPE, 0, "completionDismiss", this::dismiss);
            keys.mapKey(KeyEvent.VK_Q, CTRL_MASK, "completionToggleDocumentation", this::toggleDocumentation);
            documented = mode.showsCompletionDocumentation();
            // An automatic popup is invisible until candidates arrive, so it must
            // not take Escape away from the input handler (e.g. leaving Vim insert).
            if (explicit)
                pendingKeys.mapKey(KeyEvent.VK_ESCAPE, 0, "completionDismiss", this::dismiss);
            list.setFocusable(false);
            list.setFont(Display.getPlainFont());
            list.setFixedCellHeight(Math.max(Display.getCharHeight(),
                Math.max(list.getFontMetrics(list.getFont()).getHeight(), UIScale.scale(Icons.ICON_SIZE)))
                + UIScale.scale(4));
            FinderCellRenderer renderer = new FinderCellRenderer();
            list.setCellRenderer((l, candidate, index, selected, focused) -> renderer.render(l,
                new FinderItem.Row(new Shown(candidate), matchPositions(context.prefix(), candidate.text())), selected));
            list.setBackground(editor.getFormatter().getBackgroundColor());
            list.setForeground(editor.getFormatter().getColor(0));
            JScrollPane scroll = new JScrollPane(list);
            scroll.setFocusable(false);
            scroll.getVerticalScrollBar().setFocusable(false);
            scroll.getHorizontalScrollBar().setFocusable(false);
            add(scroll);
            setBorder(BorderFactory.createLineBorder(list.getForeground()));
            documentation = new DocPane(buffer, list.getBackground(), list.getForeground(), this::followLink);
            preview = new JScrollPane(documentation);
            preview.setFocusable(false);
            preview.getVerticalScrollBar().setFocusable(false);
            preview.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
            preview.setVisible(false);
            add(preview, java.awt.BorderLayout.EAST);
            previewDelay = new Timer(150, e -> requestPreview());
            previewDelay.setRepeats(false);
            list.addListSelectionListener(e -> {
                if (!filtering && !e.getValueIsAdjusting())
                    updatePreview();
            });
            refresh = new Timer(100, e -> request());
            refresh.setRepeats(false);
            watcher = ed -> {
                if (!closed && editor.getCaretPopup() == this && !current(context))
                    editor.closeCaretPopup();
            };
            follower = new Buffer.Follower() {
                @Override
                public void textChanged() {
                    Source token = cancellation;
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
            Source token = cancellation;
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
            final Source token = new Source();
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
                                    if (!explicit)
                                        return;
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
                                        if (explicit)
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

        private void failed(CompletionRequest request, Source token) {
            SwingUtilities.invokeLater(() -> {
                if (!token.isCancelled() && cancellation == token && editor.getCaretPopup() == this) {
                    boolean valid = current(request);
                    editor.closeCaretPopup();
                    if (valid && explicit)
                        editor.status("Completion failed");
                }
            });
        }

        private void filter() {
            CompletionCandidate selected = list.getSelectedValue();
            String prefix = context.prefix();
            var prefixes = new ArrayList<CompletionCandidate>();
            var fuzzy = new ArrayList<CompletionCandidate>();
            filtering = true;
            model.clear();
            for (CompletionCandidate candidate : candidates) {
                switch (matchRank(prefix, candidate.text())) {
                    case 0 -> model.addElement(candidate);
                    case 1 -> prefixes.add(candidate);
                    case 2 -> fuzzy.add(candidate);
                    default -> { }
                }
            }
            model.addAll(prefixes);
            model.addAll(fuzzy);
            // An automatic popup offering only what is typed would just take Enter and Tab.
            if (!explicit && prefixes.isEmpty() && fuzzy.isEmpty())
                model.clear();
            if (!model.isEmpty()) {
                list.setSelectedIndex(0);
                if (selected != null && model.contains(selected))
                    list.setSelectedValue(selected, true);
                attach();
            } else
                detach();
            filtering = false;
            updatePreview();
        }

        private void dismiss() {
            editor.getDisplay().putClientProperty(Dismissed.class,
                    new Dismissed(new WeakReference<>(buffer), new WeakReference<>(line), start, context.prefix()));
            editor.closeCaretPopup();
        }

        private void updatePreview() {
            CompletionCandidate selected = list.getSelectedValue();
            if (context == previewContext && java.util.Objects.equals(selected, previewCandidate))
                return;
            cancelPreview();
            previewContext = context;
            previewCandidate = selected;
            if (preview.isVisible()) {
                preview.setVisible(false);
                documentation.setMarkdown("");
                if (!model.isEmpty())
                    attach();
            }
            if (selected != null && documented)
                previewDelay.restart();
        }

        // Ctrl-Q: the preview shown at once for the highlighted candidate, or hidden.
        private void toggleDocumentation() {
            if (!current(context)) {
                editor.closeCaretPopup();
                return;
            }
            documented = !documented;
            previewContext = null;
            previewCandidate = null;
            updatePreview();
            if (documented) {
                previewDelay.stop();
                requestPreview();
            }
            retain = true;
            editor.replacingCaretPopup();
        }

        private void requestPreview() {
            CompletionRequest request = previewContext;
            CompletionCandidate candidate = previewCandidate;
            if (candidate == null || !current(request))
                return;
            Source token = new Source();
            previewCancellation = token;
            try {
                previewWork = WORKERS.submit(() -> {
                    try {
                        token.throwIfCancelled();
                        mode.getCompletionDocumentation(request, candidate, token).whenComplete((text, error) -> {
                            if (error != null || text == null || text.isBlank() || token.isCancelled())
                                return;
                            SwingUtilities.invokeLater(() -> {
                                if (previewCancellation != token || !current(request)
                                        || !candidate.equals(list.getSelectedValue()))
                                    return;
                                documentation.setMarkdown(text);
                                preview.setVisible(true);
                                attach();
                            });
                        });
                    }
                    catch (RuntimeException ignored) {
                        // Preview is supplemental; failure must not affect completion.
                    }
                });
            }
            catch (java.util.concurrent.RejectedExecutionException ignored) {
            }
        }

        private void cancelPreview() {
            previewDelay.stop();
            if (previewCancellation != null) {
                previewCancellation.cancel();
                previewCancellation = null;
            }
            if (previewWork != null) {
                previewWork.cancel(true);
                previewWork = null;
                WORKERS.purge();
            }
        }

        // A link in the preview: its documentation in place, else elsewhere.
        private void followLink(String target) {
            cancelPreview();
            Source token = new Source();
            previewCancellation = token;
            DocLinks.follow(editor, target, true, markdown -> {
                if (previewCancellation == token && editor.getCaretPopup() == this) {
                    documentation.setMarkdown(markdown);
                    attach();
                }
            }, editor::closeCaretPopup, token);
        }

        private void navigate(int direction, boolean page) {
            if (!current(context)) {
                editor.closeCaretPopup();
                return;
            }
            if (page && preview.isVisible()) {
                QuickDoc.scroll(preview, direction, true);
            } else if (!model.isEmpty()) {
                int index = list.getSelectedIndex();
                int next;
                if (page) {
                    int rows = Math.max(1, list.getLastVisibleIndex() - list.getFirstVisibleIndex());
                    next = Math.clamp(index + direction * rows, 0, model.size() - 1);
                } else
                    next = Math.floorMod(index + direction, model.size());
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
                // Preserve the common prefix, including the qualifier. Fuzzy acceptance
                // may have to replace text before the caret; replay that same edit.
                String prefix = context.prefix(), candidate = chosen.text();
                int common = 0;
                while (common < prefix.length() && common < candidate.length()
                        && prefix.codePointAt(common) == candidate.codePointAt(common))
                    common += Character.charCount(prefix.codePointAt(common));
                PrefixReplacement replacement = new PrefixReplacement(prefix.length() - common, end - caret,
                        candidate.substring(common));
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
            CompletionRequest next = prefixEdit && sameLocation() ? mode.getCompletionRequest(editor) : null;
            CompletionRequest old = context;
            boolean prefixOnly = prefixEdit
                    && next != null
                    && start >= 0
                    && next.context().equals(old.context())
                    && next.revision() != old.revision()
                    && next.caretOffset() - next.prefix().length() == old.caretOffset() - old.prefix().length()
                    && next.source().regionMatches(0, old.source(), 0, next.caretOffset() - next.prefix().length())
                    && next.source().length() - next.caretOffset() == old.source().length() - old.caretOffset()
                    && next.source().regionMatches(next.caretOffset(), old.source(), old.caretOffset(),
                            old.source().length() - old.caretOffset())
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
            int available = display.getWidth();
            int listWidth = Math.max(UIScale.scale(180), desired.width + 24);
            int previewWidth = 0;
            if (preview.isVisible()) {
                // Docstrings are laid out for about 80 columns; give them that
                // when the window has room, never less than half of it.
                var insets = documentation.getInsets();
                int columns = PREVIEW_COLUMNS * documentation.getFontMetrics(documentation.getFont()).charWidth('m')
                        + insets.left + insets.right + preview.getVerticalScrollBar().getPreferredSize().width + 2;
                previewWidth = Math.max(Math.min(columns, available - listWidth), Math.min(columns, available / 2));
            }
            int width = Math.min(listWidth + previewWidth, available);
            if (preview.isVisible())
                preview.setPreferredSize(new Dimension(previewWidth, 0));
            int height = Math
                    .min(Math.max(1, Math.min(8, model.size())) * list.getFixedCellHeight() + 6, display.getHeight());
            if (preview.isVisible())
                height = Math.min(Math.max(height, 6 * list.getFixedCellHeight()), display.getHeight());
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
            cancelPreview();
            cancelRequest();
            buffer.removeFollower(follower);
            Editor.unregisterViewWatcher(watcher);
            detach();
        }
    }
}
