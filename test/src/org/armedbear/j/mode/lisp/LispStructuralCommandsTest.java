/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.lisp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Position;
import org.armedbear.j.Region;
import org.armedbear.j.vim.VimMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

final class LispStructuralCommandsTest {
    private static EditorHarness lisp(String marked) {
        int at = marked.indexOf('^');
        String source = marked.replace("^", "");
        int line = (int) source.substring(0, at).chars().filter(c -> c == '\n').count();
        EditorHarness h = EditorHarness.create(source).mode(LispMode.getMode());
        h.cursor(line, at - source.lastIndexOf('\n', at - 1) - 1).editor().moveCaretToDotCol();
        return h;
    }

    @ParameterizedTest
    @CsvSource(value = {
        "slurpForward → (a ^b) c → (a b c)", "slurpBackward → a (b ^c) → (a b c)",
        "barfForward → (a ^b c) d → (a b) c d", "barfBackward → a (b c ^d) → a b (c d)",
        "raiseSexp → ((x ^(a b) y) c) → ((a b) c)", "spliceSexp → (a (b ^c) d) → (a b c d)",
        "spliceKillingForward → (a (b^ c d) e) → (a b e)",
        "spliceKillingBackward → (a (b ^c d) e) → (a c d e)",
        "splitSexp → #(a ^b) → #(a) #(b)", "joinSexp → #(a) ^#(b) → #(a b)",
        "wrapParens → (^a b) → ((a) b)", "wrapQuotes → (^a b) → (\"a\" b)"
    }, delimiter = '→', quoteCharacter = '%')
    void sharedCommandsOperateOnLispDatumsAndUndoInOneStep(String command, String marked, String expected) {
        EditorHarness h = lisp(marked);
        try {
            h.editor().executeCommand(command);
            h.assertText(expected + "\n");
            assertFalse(new LispStructuralReader(h.text()).hasError(0, h.text().length()), h.text());
            h.editor().executeCommand("undo");
            h.assertText(marked.replace("^", "") + "\n");
            h.assertCursorAt(0, marked.indexOf('^'));
            h.editor().executeCommand("redo");
            h.assertText(expected + "\n");
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"#'(lambda () nil)", "#-some-feature (progn a b)", "#.(error \"never evaluated\")",
            "'(head . tail)", "#(a #\\))", "escaped| space (|name", "\\(symbol", "[lisp-symbol]"})
    void motionIncludesNativePrefixAndEscapeSpansWithoutRunningTheReader(String form) {
        EditorHarness h = lisp("^" + form + " tail");
        try {
            h.keys("<C-A-f>").assertCursorAt(0, form.length());
            h.keys("<C-A-b>").assertCursorAt(0, 0);
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
        "slurpForward → (a . ^b) c", "joinSexp → #(a) ^(b)", "spliceSexp → '(a ^b)",
        "joinSexp → (a) #|keep|# ^(b)", "joinSexp → #xF ^z",
        "wrapBrackets → (^a b)", "wrapBraces → (^a b)"
    }, delimiter = '→', quoteCharacter = '%')
    void invalidTransformsDoNotChangeLispInput(String command, String marked) {
        EditorHarness h = lisp(marked);
        try {
            h.editor().executeCommand(command);
            h.assertText(marked.replace("^", "") + "\n");
            h.assertCursorAt(0, marked.indexOf('^'));
        } finally {
            h.close();
        }
    }

    @Test
    void strictDeletionHonorsCommonLispCharactersAndKeepsPrefixComments() {
        EditorHarness h = lisp("(#\\(^)");
        try {
            h.keys("<BS>");
            h.assertText("()\n");
            h.text("' #|keep|# #()").cursor(0, 13).editor().moveCaretToDotCol();
            h.keys("<BS>");
            h.assertText("' #|keep|# #()\n");
            h.text("(a)").cursor(0, 2).editor().moveCaretToDotCol();
            h.keys("<Del>");
            h.assertText("(a)\n");
            h.editor().executeCommand("forceDelete");
            h.assertText("(a\n");
            h.editor().executeCommand("undo");
            h.assertText("(a)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void vimUsesCountsAndStillSupportsBracketTextObjects() {
        EditorHarness h = lisp("^(a) (b) c").vim();
        try {
            h.keys("2)").assertCursorAt(0, 7);
            h.keys("(").assertCursorAt(0, 4);
            h.keys("%").assertCursorAt(0, 6);
            h.keys("di(");
            h.assertText("(a) () c\n");
            h.keys("u");
            h.assertText("(a) (b) c\n");
        } finally {
            h.close();
        }
    }

    @Test
    void vimForwardFormMotionPreservesTheBoundaryAtLineAndBufferEnds() {
        EditorHarness h = lisp("^(alpha\n beta)\n(gamma)").vim();
        try {
            h.keys(")").assertCursorAt(1, 6);
            h.keys("l").assertCursorAt(1, 6);
            h.keys("(").assertCursorAt(0, 0);
            h.keys("))").assertCursorAt(2, 7);
            h.keys("(").assertCursorAt(2, 0);
            h.keys(")").assertCursorAt(2, 7);
            h.keys("2(").assertCursorAt(0, 0);
            h.keys("2)").assertCursorAt(2, 7);
        } finally {
            h.close();
        }
    }

    @Test
    void vimVisualFormMotionIncludesOnlyTheFormAndCanBeReversed() {
        EditorHarness h = lisp("^(outer (a\n b)c)\n(next)").vim();
        try {
            h.cursor(0, 7).keys("v)").assertCursorAt(1, 2);
            assertEquals("(a\n b)", Region.ofSelection(h.editor()).toString());
            h.keys("(").assertCursorAt(0, 7);
            h.keys("))").assertCursorAt(1, 3);
            assertEquals("(a\n b)c", Region.ofSelection(h.editor()).toString());
            h.keys("<Esc>gg0v)").assertCursorAt(1, 4);
            assertEquals("(outer (a\n b)c)", Region.ofSelection(h.editor()).toString());
            h.keys("o<Esc>gv");
            assertEquals("(outer (a\n b)c)", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @Test
    void vimVisualFormMotionCountsAnAlreadySelectedSingleCharacterForm() {
        EditorHarness h = lisp("^a b").vim();
        try {
            h.keys("v)").assertCursorAt(0, 0);
            assertEquals("a", Region.ofSelection(h.editor()).toString());
            h.keys(")").assertCursorAt(0, 2);
            assertEquals("a b", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @Test
    void vimReselectionKeepsTheFormBoundaryForTheNextFormMotion() {
        EditorHarness h = lisp("^(a) (b)").vim();
        try {
            h.keys("v)").assertCursorAt(0, 2);
            h.keys("<Esc>gv)").assertCursorAt(0, 6);
            assertEquals("(a) (b)", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"D", "C"})
    void vimEndOfLineOperatorAfterAFormMotionKeepsTheCloser(String operator) {
        EditorHarness h = lisp("^(a)").vim();
        try {
            h.keys(")").assertCursorAt(0, 3);
            h.keys(operator + "<Esc>");
            h.assertText("(a)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void vimWrapKeepsAForwardMultilineSelectionInsideTheWrapper() {
        EditorHarness h = lisp("^a\nb\nc").vim();
        try {
            h.keys("vj");
            h.editor().executeCommand("wrapParens");
            h.assertText("(a\nb)\nc\n");
            assertEquals("a\nb", Region.ofSelection(h.editor()).toString());
            h.keys("d");
            h.assertText("()\nc\n");
        } finally {
            h.close();
        }
    }

    @Test
    void namedDeletionLeavesVisualModeAndGvReselectsAfterUndo() {
        EditorHarness h = lisp("^(a) b").vim();
        try {
            h.keys("v)");
            h.editor().executeCommand("structuralDelete");
            h.assertText(" b\n");
            assertEquals(VimMode.NORMAL, h.vimState().getMode());
            h.keys("ugv");
            h.assertText("(a) b\n");
            assertEquals("(a)", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @Test
    void typingOverASelectionReplacesOnlyTheSelectedText() {
        EditorHarness h = lisp("#\\S^pace");
        try {
            h.editor().setMark(new Position(h.editor().getDotLine(), 4));
            h.keys("x");
            h.assertText("#\\Sxace\n");
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
        "abc^ d → ab d", "x ^y → xy", "(f #\\a^) → (f )", "(f #\\Sp^ace) → (f #\\Sace)", "\"ab^\" → \"a\""
    }, delimiter = '→', quoteCharacter = '%')
    void backspaceKeepsTheReaderPolicyBesideOrdinaryText(String marked, String expected) {
        EditorHarness h = lisp(marked);
        try {
            h.keys("<BS>");
            h.assertText(expected + "\n");
        } finally {
            h.close();
        }
    }

    @Test
    void backspaceOverALineBreakAsksTheReader() {
        // #\ before a line break is the Newline character, removed whole.
        EditorHarness h = lisp("(a #\\\n^b)");
        try {
            h.keys("<BS>");
            h.assertText("(a b)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void backspaceCannotBreakABlockComment() {
        // #| and |# are the comment's delimiters: deleting either is the reader's to refuse.
        EditorHarness h = lisp("#|^abc|#");
        try {
            h.keys("<BS>");
            h.assertText("#|abc|#\n");
        } finally {
            h.close();
        }
    }

    @Test
    void backspaceCannotLeaveALoneDot() {
        // Deleting one dot of ".." would leave a lone dot: the reader decides.
        EditorHarness h = lisp("..^ b");
        try {
            h.keys("<BS>");
            h.assertText(".. b\n");
        } finally {
            h.close();
        }
    }

    @Test
    void featureConditionalsSkipShapeChecksForTheOperandTheyMayDrop() {
        // The reader may drop either operand of a feature conditional, so its shape
        // is not fixed: a vector longer than its length, a dotted list, or an even
        // #s payload is still portable code when the extra element is conditional.
        assertFalse(new LispStructuralReader("#2a(1 #+x 2 3)").hasError(0, 14));
        assertFalse(new LispStructuralReader("#-x (a . b)").hasError(0, 11));
        assertFalse(new LispStructuralReader("#s(p #+x q 1 2)").hasError(0, 17));
        assertTrue(new LispStructuralReader("#2a(1 2").hasError(0, 7));
    }

    @Test
    void visualBlockFormMotionStopsOnTheCloser() {
        EditorHarness h = lisp("^(a) b").vim();
        try {
            h.keys("<C-v>)d");
            h.assertText(" b\n");
        } finally {
            h.close();
        }
    }
}
