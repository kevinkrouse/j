/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.lisp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Region;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The Phase 6 wrap arguments, drags, cursor insertion and expandSelection, in Lisp. */
final class LispStructuralPhase6Test {
    @Test
    void wrappingNestedCommentTextCannotExposeCode() throws Exception {
        String source = "(f #| #| a |# LIVE #| b |# |# y)";
        int begin = source.indexOf("#| a") + 1, end = source.indexOf("b |#") + 3;
        EditorHarness h = EditorHarness.create(source).mode(LispMode.getMode()).cursor(0, end);
        try {
            h.editor().setMark(0, begin);
            h.editor().execute("wrapParens", "form");
            h.assertText(source + "\n");
            assertEquals(source.substring(begin, end), Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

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
        "wrapParens insert → (a ^b c) → (a ( b) c) → 4",
        "wrapParens tail → (a ^b c) → (a (b) c) → 5",
        "wrapParens form insert → (a ^b c) → ( (a b c)) → 1",
        "wrapParens form tail → (a ^b c) → ((a b c)) → 8",
        "raiseSexp form → (1 (2 ^3) 4) → (2 3) → 0",
        "dragSexpForward → (1 (^2 3) 4) → (1 (3 2) 4) → 6",
        "dragSexpForward form → (1 (^2 3) 4) → (1 4 (2 3)) → 5",
        "dragSexpBackward form → (1 (^2 3) 4) → ((2 3) 1 4) → 1",
        "dragSexpBackward → (1 (2 ^3) 4) → (1 (3 2) 4) → 4",
        "insertAtHead → (a ^b) → ( a b) → 1",
        "insertAtTail → (a ^b) → (a b) → 4",
        "dragSexpForward → (a ^(b c) d) → (a d (b c)) → 5",
        "dragSexpBackward → (a ^(b c) d) → ((b c) a d) → 1",
        "dragSexpForward → (x ^'(a b) (c d)) → (x (c d) '(a b)) → 9",
        "dragSexpForward → ^(a b) (c d) → (c d) (a b) → 6",
        "dragSexpBackward → (a b) ^(c d) → (c d) (a b) → 0",
        "dragSexpForward form → (^a b) (c d) → (c d) (a b) → 6",
        "dragSexpForward → (^(x)#|c|#z) → (z #|c|#(x)) → 8",
        "dragSexpForward → (^a'\\)) → ('\\) a) → 5",
        "dragSexpForward → (^a'foo\\)) → ('foo\\) a) → 8",
        "dragSexpForward → (^a'b) → ('b a) → 4",
        "dragSexpBackward → (a^'b) → ('b a) → 1"
    }, delimiter = '→', quoteCharacter = '%')
    void phaseSixCommandsMoveTextAndCaretAsVimSexpDoes(String command, String marked, String expected, int caret)
            throws Exception {
        EditorHarness h = lisp(marked);
        try {
            String[] words = command.split(" ", 2);
            h.editor().execute(words[0], words.length > 1 ? words[1] : null);
            h.assertText(expected + "\n");
            h.assertCursorAt(0, caret);
            h.editor().executeCommand("undo");
            h.assertText(marked.replace("^", "") + "\n");
            h.assertCursorAt(0, marked.indexOf('^'));
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
        "dragSexpForward → (1 2 ^3)", "dragSexpBackward → (^1 2 3)",
        "dragSexpForward form → (1 (2 3)^)", "dragSexpBackward form → (^1 (2 3))",
        "wrapParens form → ^a b", "dragSexpForward → (^)", "dragSexpForward → (a) ^(b)",
        "dragSexpBackward → %(a)  ^%", "dragSexpForward → %(a)  ^%", "dragSexpBackward → ^"
    }, delimiter = '→', quoteCharacter = '%')
    void phaseSixRefusalsLeaveTextAndCaretAlone(String command, String marked) throws Exception {
        EditorHarness h = lisp(marked);
        try {
            String[] words = command.split(" ", 2);
            h.editor().execute(words[0], words.length > 1 ? words[1] : null);
            assertFalse(h.status().isEmpty(), "refusal must be reported");
            h.assertText(marked.replace("^", "") + "\n");
            h.assertCursorAt(0, marked.indexOf('^'));
        } finally {
            h.close();
        }
    }

    @Test
    void expandSelectionGrowsFromTheFormAtTheCaretToTheEnclosingOne() {
        EditorHarness h = EditorHarness.create("(outer (inner x) tail)").mode(LispMode.getMode())
                .cursor(0, "(outer (inner".length());
        try {
            h.editor().executeCommand("expandSelection");
            assertEquals("(inner x)", Region.ofSelection(h.editor()).toString());
            h.editor().executeCommand("expandSelection");
            assertEquals("(outer (inner x) tail)", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
        "(a ^(b c) d) → (b c)", "(a (b c)^ d) → (b c)", "(a ^'(b c) d) → '(b c)",
        "^  alpha (b) → alpha", "^  alpha → alpha",
        "(a)\\n(b)^ → (b)", "(a) (b)^ → (b)", "^(a) (b) → (a)"
    }, delimiter = '→', quoteCharacter = '%')
    void expandSelectionFirstTakesTheFormAtOrBesideTheCaret(String marked, String expected) {
        EditorHarness h = lisp(marked.replace("\\n", "\n"));
        try {
            h.editor().executeCommand("expandSelection");
            assertEquals(expected, Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {"wrapParens form insert", "wrapParens form tail", "wrapParens form"})
    void aFormWrapOfASelectionChecksTheSelectionAsItStands(String command) throws Exception {
        EditorHarness h = lisp("(a (b^ c) d)");
        try {
            // From a into (b: the selection ends inside a form.
            h.editor().setMark(0, 1);
            String[] words = command.split(" ", 2);
            h.editor().execute(words[0], words[1]);
            assertFalse(h.status().isEmpty(), "refusal must be reported");
            h.assertText("(a (b c) d)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void vimVisualFormWrapRefusesAPartialSelectionAndWrapsAWholeOneAtItsHead() {
        EditorHarness h = EditorHarness.create().mode(LispMode.getMode()).vim().value("(a (b c) d)");
        try {
            h.cursor(0, 3).keys("vw\\i");
            assertFalse(h.status().isEmpty(), "refusal must be reported");
            h.keys("<Esc>");
            h.assertText("(a (b c) d)\n");
            h.cursor(0, 3).keys("v%\\ix<Esc>");
            h.assertText("(a (x (b c)) d)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void expandSelectionTakesWholeLinesWhenTheFormOwnsThem() {
        EditorHarness h = EditorHarness.create("(outer\n  (inner a\n   b)) ; keep\n(next)").mode(LispMode.getMode())
                .cursor(0, "(outer\n  (inner ".length());
        try {
            h.editor().executeCommand("expandSelection");
            assertEquals("(inner a\n   b)", Region.ofSelection(h.editor()).toString());
            h.editor().executeCommand("expandSelection");
            assertEquals("(outer\n  (inner a\n   b)) ; keep\n", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anInsertWrapOfASelectionLeavesOnlyTheCaretToTypeAt(boolean backward) throws Exception {
        EditorHarness h = lisp(backward ? "(a ^beta c)" : "(a beta^ c)");
        try {
            h.editor().setMark(0, backward ? 7 : 3);
            h.editor().execute("wrapParens", "insert");
            h.assertText("(a ( beta) c)\n");
            assertNull(h.editor().getMark());
            h.keys("x");
            h.assertText("(a (x beta) c)\n");
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aWrapKeepsTheTextSelectedOppositeTheRequestedCaret(boolean tail) throws Exception {
        EditorHarness h = lisp(tail ? "(a ^beta c)" : "(a beta^ c)");
        try {
            h.editor().setMark(0, tail ? 7 : 3);
            h.editor().execute("wrapParens", tail ? "tail" : "form");
            h.assertText("(a (beta) c)\n");
            h.assertCursorAt(0, tail ? 8 : 4);
            assertEquals("beta", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {"(ab^) c → 0", "((ab^)) → 1"}, delimiter = '→')
    void growthIncludesTheOpeningDelimiterAtTheMark(String marked, int mark) {
        EditorHarness h = lisp(marked);
        try {
            h.editor().setMark(0, mark);
            h.editor().executeCommand("expandSelection");
            assertEquals("(ab)", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @Test
    void anUnclosedCollectionIsNeverSelected() {
        EditorHarness h = lisp("(^x\n(def real 1)");
        try {
            h.editor().executeCommand("expandSelection");
            assertNull(h.editor().getMark());
            h.editor().setMark(0, 2);
            h.editor().executeCommand("expandSelection");
            assertEquals("x", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {";", "\\a"})
    void aLoneCommentMarkerButNotAnEscapedAtomBelongsToTheFormLine(String suffix) {
        EditorHarness h = lisp("  (x\n   ^y) " + suffix + "\n(next)");
        try {
            h.editor().executeCommand("expandSelection");
            assertEquals(suffix.equals(";") ? "  (x\n   y) ;\n" : "(x\n   y)", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @Test
    void expandSelectionKeepsASelectionNoFormEncloses() {
        EditorHarness h = lisp("(^a b) c");
        try {
            h.editor().setMark(0, 7);
            h.editor().executeCommand("expandSelection");
            assertEquals("No form to select", h.status());
            assertEquals("a b) c", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }
}
