/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;

/**
 * The REPL's core indentation paths: region indent, newlineAndIndent and Vim
 * o/O reindent live continuation lines to the reader-correct display column
 * (prompt width plus the source indent) through ordinary leading whitespace,
 * as in a file buffer, and leave transcript and the prompt line alone.
 */
public class ClojureReplIndentTest {

    private static ClojureReplBuffer show(EditorHarness h, String namespace) {
        ClojureReplBuffer repl = new ClojureReplBuffer("indent-test");
        repl.setMode(ClojureReplMode.create(90520));
        repl.setProperty(Property.USE_TABS, false);
        repl.setProperty(Property.RESTRICT_CARET, true);
        h.showBuffer(repl);
        repl.showPrompt(namespace);
        h.editor().setDot(repl.promptLine(), repl.promptOrigin());
        return repl;
    }

    private static String spaces(int n) {
        return " ".repeat(n);
    }

    /** Select the whole live input (and anything above from {@code from}) and indent the region. */
    private static void indentRegion(Editor editor, ClojureReplBuffer repl, Position from) {
        Line last = repl.lastLine();
        editor.setMark(from);
        editor.setDot(last, last.length());
        editor.executeCommand("indentRegion");
        editor.setMark(null);
    }

    @Test
    void regionIndentReindentsContinuationLinesAndLeavesPromptAndTranscript() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, "user");
        try {
            repl.transcriptWrite("  out (not code)\n");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(let [a 1\nb 2]\n(+ a\nb))");
            int origin = repl.promptOrigin();
            String prompt = repl.promptLine().getText();
            indentRegion(editor, repl, new Position(repl.getFirstLine(), 0));
            assertEquals("(let [a 1\n" + spaces(origin + 6) + "b 2]\n"
                    + spaces(origin + 2) + "(+ a\n" + spaces(origin + 5) + "b))",
                    repl.currentInputSource());
            assertEquals(prompt, repl.promptLine().getText(), "the prompt line is never reindented");
            assertEquals("  out (not code)", repl.getFirstLine().getText(), "transcript untouched");
            assertTrue(repl.history().isEmpty(), "indentation never submits");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void regionIndentLeavesCorrectLinesAndMultilineStringsUntouched() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, "user");
        try {
            Editor editor = h.editor();
            int origin = repl.promptOrigin();
            String body = spaces(origin + 2) + "(str \"one\n  two\"\n" + spaces(origin + 7) + "x))";
            editor.insertString("(do\n" + body);
            Line correct = repl.promptLine().next();
            String correctText = correct.getText();
            indentRegion(editor, repl, new Position(repl.promptLine(), origin));
            assertEquals("(do\n" + body, repl.currentInputSource(),
                    "correct lines and string interiors keep their whitespace");
            assertSame(correct, repl.promptLine().next(), "line untouched");
            assertEquals(correctText, correct.getText());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void longNamespacePromptShiftsTargetColumns() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, "my.very.long.project.namespace");
        try {
            Editor editor = h.editor();
            int origin = repl.promptOrigin();
            assertTrue(origin > 30, "long prompt origin: " + origin);
            editor.insertString("(let [x 1]\n(+ x 1))");
            indentRegion(editor, repl, new Position(repl.promptLine(), origin));
            assertEquals("(let [x 1]\n" + spaces(origin + 2) + "(+ x 1))", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void useTabsPreferenceWritesTabsAndLaterLinesSeeThem() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, "user");
        try {
            repl.setProperty(Property.USE_TABS, true);
            assertEquals(8, repl.getTabWidth());
            assertEquals(7, repl.promptOrigin());
            Editor editor = h.editor();
            editor.insertString("(let [x 1]\n(do\n(+ x 1)))");
            indentRegion(editor, repl, new Position(repl.promptLine(), repl.promptOrigin()));
            // Columns 9 and 11: one tab to column 8, then spaces.
            assertEquals("(let [x 1]\n\t (do\n\t   (+ x 1)))", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void newlineAndIndentMidInputSplitsAtTheReaderColumn() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, "user");
        try {
            Editor editor = h.editor();
            editor.insertString("(let [x 1] (+ x 1))");
            int origin = repl.promptOrigin();
            editor.setDot(repl.promptLine(), origin + "(let [x 1]".length());
            editor.executeCommand("newlineAndIndent");
            assertEquals("(let [x 1]\n" + spaces(origin + 2) + "(+ x 1))", repl.currentInputSource());
            assertSame(repl.promptLine().next(), editor.getDotLine());
            assertEquals(origin + 2, editor.getDotOffset(), "caret at the indentation");
            // At the end of an incomplete form the empty line gets real
            // whitespace (restrictCaret fills to the caret) at the target.
            editor.setDot(repl.lastLine(), repl.lastLine().length() - 1);
            editor.executeCommand("newlineAndIndent");
            assertEquals("(let [x 1]\n" + spaces(origin + 2) + "(+ x 1)\n" + spaces(origin + 2) + ")",
                    repl.currentInputSource());
            assertTrue(repl.history().isEmpty());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void newlineAndIndentInRawStdinInsertsPlainNewline() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, "user");
        try {
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("r");
            repl.handleEvent(new NreplSession.Event("c", "s", "r", NreplSession.Role.USER,
                    NreplSession.Kind.NEED_INPUT, "input> ", false));
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(let [x");
            editor.executeCommand("newlineAndIndent");
            assertEquals("(let [x\n", repl.currentInputSource(), "raw stdin gets no language indentation");
            assertEquals(0, editor.getDotOffset());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void vimOpenLineIndentsAndUntouchedAutoIndentIsRemoved() {
        EditorHarness h = EditorHarness.create().vim();
        ClojureReplBuffer repl = show(h, "user");
        try {
            repl.setProperty(Property.EDIT_MODE, "vim");
            h.showBuffer(repl);
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(let [x 1]");
            int origin = repl.promptOrigin();
            editor.setDot(repl.promptLine(), origin);
            h.keys("o(+ x 1)<Esc>");
            assertEquals("(let [x 1]\n" + spaces(origin + 2) + "(+ x 1)", repl.currentInputSource());
            // O above the continuation line opens at the same body column.
            h.keys("Ox<Esc>");
            assertEquals("(let [x 1]\n" + spaces(origin + 2) + "x\n" + spaces(origin + 2) + "(+ x 1)",
                    repl.currentInputSource());
            // An opened line left untouched loses its auto-indent on Escape.
            editor.setDot(repl.lastLine(), 0);
            h.keys("o<Esc>");
            assertEquals("(let [x 1]\n" + spaces(origin + 2) + "x\n" + spaces(origin + 2) + "(+ x 1)\n",
                    repl.currentInputSource());
            assertTrue(repl.history().isEmpty());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void indentationWhileOutputArrivesKeepsInputIntact() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, "user");
        try {
            Editor editor = h.editor();
            int origin = repl.promptOrigin();
            editor.insertString("(let [x 1]\n(+ x");
            repl.transcriptWrite("late out\n");
            indentRegion(editor, repl, new Position(repl.promptLine(), origin));
            assertEquals("(let [x 1]\n" + spaces(origin + 2) + "(+ x", repl.currentInputSource());
            editor.setDot(repl.lastLine(), repl.lastLine().length());
            editor.executeCommand("newlineAndIndent");
            repl.transcriptWrite("more\nout\n");
            editor.insertString("1))");
            assertEquals("(let [x 1]\n" + spaces(origin + 2) + "(+ x\n" + spaces(origin + 5) + "1))",
                    repl.currentInputSource());
            Line prompt = repl.promptLine();
            assertEquals(prompt.getText().substring(0, origin) + "(let [x 1]", prompt.getText(),
                    "the prompt line is intact");
            assertEquals("out", prompt.previous().getText());
            assertEquals("more", prompt.previous().previous().getText());
            assertEquals("late out", prompt.previous().previous().previous().getText());
            // Undo after the output still edits only the input.
            repl.undo();
            assertEquals("(let [x 1]\n" + spaces(origin + 2) + "(+ x\n" + spaces(origin + 5),
                    repl.currentInputSource());
            assertEquals("out", repl.promptLine().previous().getText());
        } finally {
            h.close();
            repl.dispose();
        }
    }
}
