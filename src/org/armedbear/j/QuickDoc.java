/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import java.awt.BorderLayout;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import javax.swing.BorderFactory;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import org.armedbear.j.CancellationToken.Source;
import org.armedbear.j.mode.markdown.DocPane;

/**
 * quickDoc: the documentation of the symbol at the caret in a popup beside
 * it, the one completion previews a candidate's documentation in, as
 * IntelliJ's Quick Documentation. Links in it show their target's
 * documentation in place; Escape or a non-navigation command closes it.
 */
public final class QuickDoc {
    private QuickDoc() {}

    static final int COLUMNS = 80;
    private static final int LINES = 18;

    /** Use the Markdown view's native increments without giving it keyboard focus. */
    static void scroll(JScrollPane pane, int direction, boolean page) {
        var bar = pane.getVerticalScrollBar();
        int increment = page ? bar.getBlockIncrement(direction) : bar.getUnitIncrement(direction);
        bar.setValue(bar.getValue() + direction * increment);
    }

    public static void quickDoc(Editor editor) {
        if (editor == null || editor.getDot() == null)
            return;
        Source token = new Source();
        CompletionStage<String> stage;
        try {
            stage = editor.getMode().getQuickDocumentation(editor, token);
        }
        catch (CompletionCommands.Unavailable unavailable) {
            editor.status(unavailable.getMessage());
            return;
        }
        if (stage == null) {
            editor.status("No documentation here");
            return;
        }
        Popup popup = new Popup(editor, token);
        editor.showCaretPopup(popup);
        editor.replacingCaretPopup();
        Buffer buffer = editor.getBuffer();
        long revision = buffer.getTextRevision();
        Position dot = editor.getDotCopy();
        stage.whenComplete((markdown, failure) -> SwingUtilities.invokeLater(() -> {
            if (editor.getCaretPopup() != popup)
                return;
            if (token.isCancelled() || Editor.currentEditor() != editor || editor.getBuffer() != buffer
                    || buffer.getTextRevision() != revision || !dot.equals(editor.getDot())) {
                editor.closeCaretPopup();
                return;
            }
            Throwable cause = failure;
            while (cause instanceof CompletionException && cause.getCause() != null)
                cause = cause.getCause();
            if (cause == null && markdown != null && !markdown.isBlank()) {
                popup.showMarkdown(markdown);
                return;
            }
            editor.closeCaretPopup();
            if (cause == null)
                editor.status("No documentation here");
            else if (!(cause instanceof CancellationException))
                editor.status(cause.getMessage() == null ? "Documentation lookup failed" : cause.getMessage());
        }));
    }

    /** The documentation beside the caret; the editor keeps keyboard focus. */
    static final class Popup extends JPanel implements CaretPopup {
        private final Editor editor;
        private final DocPane pane;
        private final JScrollPane scroll;
        private final KeyMap keys = new KeyMap();
        private final Source lookup;
        private final Buffer buffer;
        private final java.util.function.Consumer<Editor> watcher;
        private Source following;

        Popup(Editor editor, Source lookup) {
            super(new BorderLayout());
            this.editor = editor;
            this.lookup = lookup;
            buffer = editor.getBuffer();
            // Another window or buffer takes the keys it would have read.
            watcher = ignored -> {
                if (editor.getCaretPopup() == this
                        && (Editor.currentEditor() != editor || editor.getBuffer() != buffer))
                    editor.closeCaretPopup();
            };
            Editor.registerViewWatcher(watcher);
            Formatter formatter = editor.getFormatter();
            pane = new DocPane(editor.getBuffer(), formatter.getBackgroundColor(), formatter.getColor(0), this::follow);
            scroll = new JScrollPane(pane);
            scroll.setFocusable(false);
            scroll.getVerticalScrollBar().setFocusable(false);
            scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
            scroll.setBorder(BorderFactory.createEmptyBorder());
            add(scroll);
            setBorder(BorderFactory.createLineBorder(formatter.getColor(0)));
            keys.mapKey(KeyEvent.VK_UP, 0, "quickDocUp", () -> scroll(-1, false));
            keys.mapKey(KeyEvent.VK_DOWN, 0, "quickDocDown", () -> scroll(1, false));
            keys.mapKey(KeyEvent.VK_PAGE_UP, 0, "quickDocPageUp", () -> scroll(-1, true));
            keys.mapKey(KeyEvent.VK_PAGE_DOWN, 0, "quickDocPageDown", () -> scroll(1, true));
            keys.mapKey(KeyEvent.VK_ESCAPE, 0, "quickDocDismiss", editor::closeCaretPopup);
            showMarkdown("Loading documentation…");
        }

        private void scroll(int direction, boolean page) {
            QuickDoc.scroll(scroll, direction, page);
            editor.replacingCaretPopup();
        }

        private void follow(String target) {
            if (following != null)
                following.cancel();
            Source token = new Source();
            following = token;
            DocLinks.follow(editor, target, true, markdown -> {
                if (editor.getCaretPopup() == this) {
                    showMarkdown(markdown);
                }
            }, editor::closeCaretPopup, token);
        }

        private void showMarkdown(String markdown) {
            pane.setMarkdown(markdown);
            attach();
        }

        private void attach() {
            JRootPane root = SwingUtilities.getRootPane(editor);
            if (root == null)
                return;
            if (getParent() == null)
                root.getLayeredPane().add(this, JLayeredPane.POPUP_LAYER);
            Display display = editor.getDisplay();
            int available = display.getWidth();
            var insets = pane.getInsets();
            int width = Math.min(COLUMNS * pane.getFontMetrics(pane.getFont()).charWidth('m') + insets.left
                    + insets.right + scroll.getVerticalScrollBar().getPreferredSize().width + 4, available);
            pane.setSize(new Dimension(width - scroll.getVerticalScrollBar().getPreferredSize().width - 4,
                    Short.MAX_VALUE));
            int height = Math.min(pane.getPreferredSize().height + 4,
                    Math.min(LINES * Display.getCharHeight(), display.getHeight()));
            Point caret = display.getCaretPoint();
            int x = Math.max(0, Math.min(caret.x, available - width));
            int y = caret.y + Display.getCharHeight();
            if (y + height > display.getHeight())
                y = Math.max(0, caret.y - height);
            Point position = SwingUtilities.convertPoint(display, x, y, getParent());
            setBounds(position.x, position.y, width, height);
            revalidate();
            repaint();
        }

        @Override
        public KeyMap getKeyMap() {
            return keys;
        }

        @Override
        public boolean handlesTextEntryKeys() {
            return true;
        }

        @Override
        public void scrolled() {
            editor.closeCaretPopup();
        }

        @Override
        public void removed() {
            Editor.unregisterViewWatcher(watcher);
            lookup.cancel();
            if (following != null)
                following.cancel();
            Container parent = getParent();
            if (parent != null) {
                Rectangle bounds = getBounds();
                parent.remove(this);
                parent.repaint(bounds.x, bounds.y, bounds.width, bounds.height);
            }
        }
    }
}
