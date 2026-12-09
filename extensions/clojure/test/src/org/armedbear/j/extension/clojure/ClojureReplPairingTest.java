/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Optional;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Mode;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.mode.clojure.ClojureModes;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Phase 1p typed pairs in the REPL's live code input, through real key events. */
public class ClojureReplPairingTest {
    @BeforeAll
    static void registerClojureModes() {
        // The way Extensions.load does, so the REPL mode can consult Clojure mode's settings.
        if (Editor.getModeList().getModeFromModeName(ClojureReplMode.NAME) == null)
            Editor.getModeList().register(new ClojureModes());
    }


    private static ClojureReplBuffer show(EditorHarness h, String namespace, boolean vim) {
        ClojureReplBuffer repl = new ClojureReplBuffer("pairing-test");
        repl.setMode(ClojureReplMode.create(90540));
        repl.setProperty(Property.USE_TABS, false);
        repl.setProperty(Property.RESTRICT_CARET, true);
        if (vim) {
            h.vim();
            repl.setProperty(Property.EDIT_MODE, "vim");
        }
        h.showBuffer(repl);
        repl.showPrompt(namespace);
        h.editor().setDot(repl.promptLine(), repl.promptOrigin());
        return repl;
    }

    private static ClojureReplBuffer show(EditorHarness h) {
        return show(h, "user", false);
    }

    private static void input(Editor editor, ClojureReplBuffer repl, String text, int caret) {
        editor.insertString(text);
        editor.setDot(repl.promptLine(), repl.promptOrigin() + caret);
        editor.moveCaretToDotCol();
    }

    @ParameterizedTest
    @CsvSource(value = {"(|()", "#{|#{}", "#\"|#\"\"", "ready?(|ready?()", "\\(|\\(", "(str \\)|(str \\))"},
            delimiter = '|', quoteCharacter = '%')
    void typedPairsFollowTheFileRules(String typed, String expected) {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            h.keys(typed);
            assertEquals(expected, repl.currentInputSource());
            assertEquals(repl.promptOrigin() + typed.length(), h.editor().getDotOffset());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    // Unmatched openers in the transcript and the prompt must not count as
    // enclosing the input: the ) after the caret is free to close the new (.
    @Test
    void transcriptAndPromptDelimitersAreOpaqueToPointAndBulkContext() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, "x(", false);
        try {
            repl.transcriptWrite("(((\n");
            int origin = repl.promptOrigin();
            Mode mode = repl.getMode();
            assertEquals(LexicalContext.OPAQUE, mode.lexicalContext(repl, new Position(repl.getFirstLine(), 1)));
            assertEquals(LexicalContext.OPAQUE, mode.lexicalContext(repl, new Position(repl.promptLine(), 1)));
            input(h.editor(), repl, ")", 0);
            Optional<LexicalContext[]> bulk = mode.lexicalContexts(repl, repl.promptLine(), repl.promptLine().length());
            assertTrue(bulk.isPresent());
            assertEquals(repl.promptLine().length() + 1, bulk.get().length, "indexed by physical offset");
            assertEquals(LexicalContext.OPAQUE, bulk.get()[1], "the prompt's ( is not code");
            assertEquals(LexicalContext.NEUTRAL, bulk.get()[origin]);
            h.keys("(");
            assertEquals("()", repl.currentInputSource());
            assertEquals(origin + 1, h.editor().getDotOffset());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    // The balance scan must not spend its budget on transcript it can never count.
    @Test
    void longTranscriptKeepsTheBalanceCheck() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            repl.transcriptWrite(("x".repeat(60) + "\n").repeat(3000));
            input(h.editor(), repl, "(g) x)", 0);
            h.keys("(");
            assertEquals("((g) x)", repl.currentInputSource(), "the waiting ) closes the new (");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void rawStdinTakesLiteralCharactersAndPlainWraps() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            repl.setInputMode(ClojureReplBuffer.InputMode.RAW_STDIN);
            h.keys("(\"[");
            assertEquals("(\"[", repl.promptLine().getText().substring(repl.promptOrigin()));
            // Raw text is no reader input: insertParentheses wraps it plainly, never refused.
            h.editor().setMark(new Position(repl.promptLine(), repl.promptOrigin()));
            h.editor().executeCommand("insertParentheses");
            h.editor().executeCommand("wrapParens");
            assertEquals("((\"[)", repl.promptLine().getText().substring(repl.promptOrigin()));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void characterLiteralDeletesWholeAndUndoesInOneStep() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            h.keys("(str \\(");
            assertEquals("(str \\()", repl.currentInputSource());
            h.keys("<BS>");
            assertEquals("(str )", repl.currentInputSource(), "the whole \\( goes, the closer stays");
            h.keys("<C-z>");
            assertEquals("(str \\()", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void emptyPairDeletesAsOneAndUndoesInOneStep() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            h.keys("(#{");
            assertEquals("(#{})", repl.currentInputSource());
            h.keys("<BS>");
            assertEquals("()", repl.currentInputSource());
            h.keys("<C-z>");
            assertEquals("(#{})", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void structuralEditsUndoInsideThePromptAndNeverTouchProtectedText() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            repl.transcriptWrite("opaque [transcript)\n");
            Editor editor = h.editor();
            input(editor, repl, "[a] b", 1);
            editor.executeCommand("slurpForward");
            assertEquals("[a b]", repl.currentInputSource());
            editor.executeCommand("undo");
            assertEquals("[a] b", repl.currentInputSource());
            int origin = repl.promptOrigin();
            editor.setMark(new Position(repl.getFirstLine(), 0));
            editor.executeCommand("wrapParens");
            editor.executeCommand("structuralBackspace");
            editor.executeCommand("forceDelete");
            assertEquals("[a] b", repl.currentInputSource());
            editor.setMark(null);
            editor.setDot(repl.promptLine(), origin);
            editor.moveCaretToDotCol();
            editor.executeCommand("forceBackspace");
            assertEquals("opaque [transcript)", repl.getFirstLine().getText());
            assertEquals("[a] b", repl.currentInputSource());
            h.keys("<Del>");
            assertEquals("[a] b", repl.currentInputSource());
            editor.executeCommand("forceDelete");
            assertEquals("a] b", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void vimLinewiseStructuralDeletionDoesNotFallBackToTheRawPromptSelection() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, "user", true);
        try {
            Editor editor = h.editor();
            input(editor, repl, "[a] b", 1);
            h.keys("V");
            editor.setDot(repl.promptLine(), repl.promptOrigin() + 2);
            editor.moveCaretToDotCol();
            editor.executeCommand("structuralBackspace");
            editor.executeCommand("structuralDelete");
            assertEquals("[a] b", repl.currentInputSource());
            assertTrue(editor.getMark() != null, "the refused linewise selection remains active");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void typedDelimitersWrapOnlyCompleteSelections() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            Editor editor = h.editor();
            int origin = repl.promptOrigin();
            input(editor, repl, "alpha beta", 5);
            editor.setMark(new Position(repl.promptLine(), origin));
            h.keys("(");
            assertEquals("(alpha) beta", repl.currentInputSource());
            assertEquals(origin + 6, editor.getDotOffset());
            assertEquals(origin + 1, editor.getMark().getOffset());
            h.keys("<C-z>");
            assertEquals("alpha beta", repl.currentInputSource());
            // Backward: the caret keeps the start, the mark the end.
            editor.setDot(repl.promptLine(), origin);
            editor.setMark(new Position(repl.promptLine(), origin + 5));
            h.keys("(");
            assertEquals("(alpha) beta", repl.currentInputSource());
            assertEquals(origin + 1, editor.getDotOffset());
            assertEquals(origin + 6, editor.getMark().getOffset());
            h.keys("<C-z>");
            assertEquals("alpha beta", repl.currentInputSource());
            editor.setDot(repl.promptLine(), origin + 10);
            editor.setMark(new Position(repl.promptLine(), origin));
            h.keys("\"");
            assertEquals("\"alpha beta\"", repl.currentInputSource());
            editor.setDot(repl.promptLine(), origin + 6);
            editor.setMark(new Position(repl.promptLine(), origin));
            h.keys("[");
            assertEquals("\"alpha beta\"", repl.currentInputSource(), "a selection splitting a string is refused");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void literalDeletesForwardAndEnterAfterItNeverExpands() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            int origin = repl.promptOrigin();
            repl.setProperty(Property.ELECTRIC_PAIRS_OPEN_LINE, true);
            h.keys("(str \\(");
            assertEquals("(str \\()", repl.currentInputSource());
            // \( is a character, not an opener: Enter is an ordinary split.
            h.keys("<Enter>");
            String[] lines = repl.currentInputSource().split("\n", -1);
            assertEquals(2, lines.length, repl.currentInputSource());
            assertEquals("(str \\(", lines[0]);
            assertEquals(")", lines[1].strip());
            h.keys("<C-z>");
            assertEquals("(str \\()", repl.currentInputSource());
            h.editor().setDot(repl.promptLine(), origin + 5);
            h.editor().moveCaretToDotCol();
            h.keys("<Del>");
            assertEquals("(str )", repl.currentInputSource(), "Delete at its start removes the whole literal");
            h.keys("<C-z>");
            assertEquals("(str \\()", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void enterSplitsByDefaultAndExpandsWhenOptedIn() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            int origin = repl.promptOrigin();
            assertFalse(repl.getBooleanProperty(Property.ELECTRIC_PAIRS_OPEN_LINE));
            h.keys("(<Enter>");
            assertTrue(repl.history().isEmpty(), "the generated closer keeps Enter local");
            assertEquals("(\n" + " ".repeat(origin + 1) + ")", repl.currentInputSource());
            h.keys("<C-z>");
            assertEquals("()", repl.currentInputSource());
            caretBetween(h, repl);
            repl.setProperty(Property.ELECTRIC_PAIRS_OPEN_LINE, true);
            h.keys("<Enter>x");
            assertEquals("(\n" + " ".repeat(origin + 1) + "x\n" + " ".repeat(origin) + ")",
                    repl.currentInputSource(), "the closer lines up with the opener after the prompt");
            h.keys("<C-z><C-z>");
            assertEquals("()", repl.currentInputSource(), "the expansion undoes in one step");
            caretBetween(h, repl);
            h.keys("<C-j>");
            assertEquals("(\n" + " ".repeat(origin + 1) + "\n" + " ".repeat(origin) + ")",
                    repl.currentInputSource(), "Ctrl-J takes the same expansion");
            assertTrue(repl.history().isEmpty());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    private static void caretBetween(EditorHarness h, ClojureReplBuffer repl) {
        h.editor().setDot(repl.promptLine(), repl.promptOrigin() + 1);
        h.editor().moveCaretToDotCol();
    }

    @Test
    void vimDotReplayRederivesThePair() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, "user", true);
        try {
            input(h.editor(), repl, "x", 0);
            h.keys("a #{<Esc>");
            assertEquals("x #{}", repl.currentInputSource());
            h.keys("$.");
            assertEquals("x #{} #{}", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void bothWindowsPairOnTheSameInput() {
        EditorHarness first = EditorHarness.create();
        EditorHarness second = EditorHarness.create();
        ClojureReplBuffer repl = show(first);
        try {
            second.showBuffer(repl);
            int origin = repl.promptOrigin();
            first.keys("(");
            second.editor().setDot(repl.promptLine(), origin + 1);
            second.editor().moveCaretToDotCol();
            second.keys("[");
            assertEquals("([])", repl.currentInputSource());
            assertEquals(origin + 2, second.editor().getDotOffset());
        } finally {
            first.close();
            second.close();
            repl.dispose();
        }
    }
}
