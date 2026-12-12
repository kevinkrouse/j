/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.FoldCommands;
import org.armedbear.j.Line;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Top-level (comment ...) forms fold by the reader, and a file opens with them folded. */
class ClojureCommentFoldTest {
    private static final String SOURCE = String.join("\n",
            "(ns demo)",
            "",
            "(defn f []",
            "  1)",
            "",
            "(comment",
            "  (f)",
            "  (throw (ex-info \"boom\" {})))",
            "",
            "(def x 2)");

    private EditorHarness h;

    @AfterEach
    void tearDown() {
        Editor.preferences().removeProperty(ClojureMode.FOLD_COMMENT_FORMS);
        if (h != null)
            h.close();
    }

    private EditorHarness on(String text) {
        h = EditorHarness.create(text).mode(ClojureMode.create(90710));
        Editor.setCurrentEditor(h.editor());
        return h;
    }

    private Line line(int n) {
        return h.buffer().getLine(n);
    }

    // The lines to be seen, "|" between, "+" after one with a fold below.
    private String visible() {
        StringBuilder sb = new StringBuilder();
        for (Line line = h.buffer().getFirstLine(); line != null; line = line.next()) {
            if (line.isHidden())
                continue;
            if (sb.length() > 0)
                sb.append('|');
            sb.append(line.getText().strip());
            if (line.next() != null && line.next().isHidden())
                sb.append('+');
        }
        return sb.toString();
    }

    private void awaitMarker(int n) throws Exception {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        final boolean[] marked = {false};
        while (!marked[0]) {
            SwingUtilities.invokeAndWait(() -> marked[0] = h.editor().getDisplay().isFoldStart(line(n)));
            if (marked[0])
                return;
            assertTrue(System.nanoTime() < deadline, "no fold marker on line " + n);
            Thread.sleep(5);
        }
    }

    @Test
    void theGutterMarksACommentHeadAndItsFoldHidesTheBodyUntilUnfolded() throws Exception {
        on(SOURCE);
        awaitMarker(5);
        assertArrayEquals(new Line[] { line(6), line(7) },
                h.buffer().getMode().getFoldBelow(h.buffer(), line(5)), "the body through its closer");
        // Other forms keep their indentation folds.
        assertTrue(h.editor().getDisplay().isFoldStart(line(2)));

        h.cursor(5, 0);
        FoldCommands.toggleFold(h.editor());
        assertEquals("(ns demo)||(defn f []|1)||(comment+||(def x 2)", visible());
        assertTrue(h.buffer().getMode().isFolded(line(5)));
        FoldCommands.toggleFold(h.editor());
        assertEquals("(ns demo)||(defn f []|1)||(comment|(f)|(throw (ex-info \"boom\" {})))||(def x 2)",
                visible());

        FoldCommands.toggleFoldAt(h.editor(), line(5));
        assertTrue(h.buffer().getMode().isFolded(line(5)), "the gutter's click folds it");
        FoldCommands.unfold(h.editor(), line(6));
        assertFalse(h.buffer().getMode().isFolded(line(5)));
    }

    @Test
    void theGutterRefoldsACommentWhoseHeadIsOnTheNextLine() {
        on("(\ncomment\n:body)\n(def x 1)").cursor(3, 0);
        FoldCommands.foldOnOpen(h.editor());
        assertEquals("(+|(def x 1)", visible());
        FoldCommands.toggleFoldAt(h.editor(), line(0));
        assertEquals("(|comment|:body)|(def x 1)", visible());
        FoldCommands.toggleFoldAt(h.editor(), line(0));
        assertEquals("(+|(def x 1)", visible());
    }

    @Test
    void aFileOpensWithItsCommentFormsFoldedButNotOneTheCaretIsIn() {
        on(SOURCE);
        FoldCommands.foldOnOpen(h.editor());
        assertEquals("(ns demo)||(defn f []|1)||(comment+||(def x 2)", visible());
        h.close();

        on(SOURCE).cursor(6, 2);
        FoldCommands.foldOnOpen(h.editor());
        assertFalse(h.buffer().getMode().isFolded(line(5)));
    }

    @Test
    void thePreferenceOffLeavesCommentFormsOpen() throws Exception {
        Editor.preferences().setProperty(ClojureMode.FOLD_COMMENT_FORMS, "false");
        on(SOURCE);
        FoldCommands.foldOnOpen(h.editor());
        assertFalse(h.buffer().getMode().isFolded(line(5)));
        awaitMarker(5);
    }

    @Test
    void aColdGutterQueryPublishesASplitHeadAfterTheReaderCanRun() throws Exception {
        on("(def x 1)");
        // The worker cannot read while this thread holds the write lock. The gutter
        // must return without doing the reader work itself, then invalidate that miss.
        h.buffer().withWriteLock(() -> {
            h.buffer().setText("(\ncomment\n:body)\n(def x 1)");
            h.cursor(3, 0);
            assertFalse(h.editor().getDisplay().isFoldStart(line(0)));
        });
        awaitMarker(0);
        FoldCommands.toggleFoldAt(h.editor(), line(0));
        assertEquals("(+|(def x 1)", visible());
    }

    @Test
    void foldAllLeavesAnOutlineOfTopLevelFormsCommentsAmongThem() {
        on(SOURCE);
        FoldCommands.foldAll(h.editor());
        assertEquals("(ns demo)||(defn f []+||(comment+||(def x 2)", visible());
        FoldCommands.unfoldAll(h.editor());
        assertFalse(h.buffer().getMode().isFolded(line(5)));
    }

    @Test
    void foldAllFoldsADiscardedTopLevelFormToo() {
        on("(def b 2)\n#_(defn big []\n  1\n  2)\n(def c 3)");
        FoldCommands.foldAll(h.editor());
        assertEquals("(def b 2)|#_(defn big []+|(def c 3)", visible());
    }

    @Test
    void onlyAReadTopLevelCommentCallFolds() {
        on(String.join("\n",
                "\"(comment",
                "  not code)\"",
                "; (comment",
                ";   prose)",
                "#_(comment",
                "  (drop))",
                "'(comment",
                "  data)",
                "(do (comment",
                "      nested))",
                "(comment (one-line))",
                "(clojure.core/comment",
                "  (kept))",
                "(comment",
                "  (unclosed)"));
        var folds = h.buffer().getMode().openFolds(h.buffer());
        assertEquals(1, folds.size(), "only the qualified call");
        assertArrayEquals(new Line[] { line(12), line(12) }, folds.get(0));
        for (int n : new int[] { 0, 2, 4, 6, 8, 10, 13 })
            assertNull(h.buffer().getMode().getFoldRange(h.editor(), line(n)), "line " + n);
    }

    @Test
    void anEditThatUnmakesTheCommentFormUnmakesItsFold() {
        on(SOURCE);
        assertNotNull(h.buffer().getMode().getFoldRange(h.editor(), line(5)));
        h.cursor(5, 1);
        h.keys("x");
        assertEquals("(xcomment", line(5).getText());
        assertNull(h.buffer().getMode().getFoldRange(h.editor(), line(5)));
        assertTrue(h.buffer().getMode().openFolds(h.buffer()).isEmpty());
    }
}
