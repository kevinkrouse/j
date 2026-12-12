/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.scheme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Region;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The Phase 6 wrap arguments, drags and cursor insertion, in Scheme. */
final class SchemeStructuralPhase6Test {
    @BeforeAll
    static void registerModes() { Editor.getModeList().register(new SchemeModes()); }

    private static EditorHarness scheme(String marked) {
        int at = marked.indexOf('^');
        String source = marked.replace("^", "");
        int line = (int) source.substring(0, at).chars().filter(c -> c == '\n').count();
        EditorHarness h = EditorHarness.create(source).mode(SchemeMode.getMode());
        h.cursor(line, at - source.lastIndexOf('\n', at - 1) - 1).editor().moveCaretToDotCol();
        return h;
    }

    @ParameterizedTest
    @CsvSource(value = {
        "wrapParens insert → (a ^b c) → (a ( b) c) → 4",
        "wrapParens tail → (a ^b c) → (a (b) c) → 5",
        "wrapParens form insert → (a ^b c) → ( (a b c)) → 1",
        "wrapParens form tail → (a ^b c) → ((a b c)) → 8",
        "wrapBrackets insert → (a ^b c) → (a [ b] c) → 4",
        "raiseSexp form → (1 (2 ^3) 4) → (2 3) → 0",
        "dragSexpForward → (1 (^2 3) 4) → (1 (3 2) 4) → 6",
        "dragSexpForward form → (1 (^2 3) 4) → (1 4 (2 3)) → 5",
        "dragSexpBackward form → (1 (^2 3) 4) → ((2 3) 1 4) → 1",
        "insertAtHead → (a ^b) → ( a b) → 1",
        "insertAtTail → (a ^b) → (a b) → 4",
        "dragSexpForward form → (a ^(w x) (y z)) → (a (y z) (w x)) → 9",
        "dragSexpBackward form → (a (y z) ^(w x)) → (a (w x) (y z)) → 3",
        "dragSexpForward form → (a ^'(w x) (y z)) → (a (y z) '(w x)) → 9",
        "raiseSexp form → (a ^(w x) (y z)) → (w x) → 0",
        "insertAtHead → (a ^(w x) (y z)) → (a ( w x) (y z)) → 4",
        "insertAtTail → (a ^(w x) (y z)) → (a (w x) (y z)) → 7",
        "dragSexpForward → (x ^(a b) y) → (x y (a b)) → 5",
        "dragSexpForward → (x ^#(a b) y) → (x y #(a b)) → 5",
        "dragSexpForward → (x ^[a b] y) → (x y [a b]) → 5",
        "dragSexpForward → ^(a b) (c d) → (c d) (a b) → 6",
        "dragSexpForward → (^a'\\)) → ('\\) a) → 5",
        "dragSexpForward → (^a'foo\\)) → ('foo\\) a) → 8",
        "dragSexpForward → (^a'b) → ('b a) → 4"
    }, delimiter = '→', quoteCharacter = '%')
    void phaseSixCommandsMoveTextAndCaretAsVimSexpDoes(String command, String marked, String expected, int caret)
            throws Exception {
        EditorHarness h = scheme(marked);
        try {
            String[] words = command.split(" ", 2);
            h.editor().execute(words[0], words.length > 1 ? words[1] : null);
            h.assertText(expected + "\n");
            h.assertCursorAt(0, caret);
            h.editor().executeCommand("undo");
            h.assertText(marked.replace("^", "") + "\n");
        } finally {
            h.close();
        }
    }

    @Test
    void canWrapASelectionStartingWithACompleteDiscard() throws Exception {
        EditorHarness h = scheme("(a #;x b^ c)");
        try {
            h.editor().setMark(0, 3);
            h.editor().executeCommand("wrapParens");
            h.assertText("(a (#;x b) c)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void wrappingNestedCommentTextCannotExposeCode() throws Exception {
        String source = "(f #| #| a |# LIVE #| b |# |# y)";
        int begin = source.indexOf("#| a") + 1, end = source.indexOf("b |#") + 3;
        EditorHarness h = EditorHarness.create(source).mode(SchemeMode.getMode()).cursor(0, end);
        try {
            h.editor().setMark(0, begin);
            h.editor().execute("wrapParens", "form");
            h.assertText(source + "\n");
            assertEquals(source.substring(begin, end), Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {"dragSexpForward → (x ^#;a b c)", "dragSexpForward → (x) ^(y)",
            "raiseSexp → (a ^#;x b c)", "wrapParens insert → (a ^#;x b c)",
            "raiseSexp → (a #;^x b c)", "wrapParens insert → (a #;^x b c)"},
            delimiter = '→', quoteCharacter = '%')
    void phaseSixRefusalsLeaveTextAndCaretAlone(String command, String marked) throws Exception {
        EditorHarness h = scheme(marked);
        try {
            String[] words = command.split(" ", 2);
            h.editor().execute(words[0], words.length > 1 ? words[1] : null);
            assertFalse(h.status().isEmpty(), "refusal must be reported");
            h.assertText(marked.replace("^", "") + "\n");
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
        "^  alpha (b) → alpha", "^  alpha → alpha",
        "(a ^(b c) d) → (b c)", "(a (b c)^ d) → (b c)", "(a) (b)^ → (b)", "^(a) (b) → (a)"
    }, delimiter = '→', quoteCharacter = '%')
    void expandSelectionFirstTakesTheFormAtOrBesideTheCaret(String marked, String expected) {
        EditorHarness h = scheme(marked);
        try {
            h.editor().executeCommand("expandSelection");
            assertEquals(expected, Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aWrapKeepsTheTextSelectedOppositeTheRequestedCaret(boolean tail) throws Exception {
        EditorHarness h = scheme(tail ? "(a ^beta c)" : "(a beta^ c)");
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
        EditorHarness h = scheme(marked);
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
        EditorHarness h = scheme("(^x\n(define real 1)");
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
    @ValueSource(strings = {"; note", "#| note |#"})
    void wholeLineGrowthIncludesTrailingComments(String suffix) {
        EditorHarness h = scheme("  (x\n   ^y) " + suffix + "\n(next)");
        try {
            h.editor().executeCommand("expandSelection");
            assertEquals("  (x\n   y) " + suffix + "\n", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @Test
    void expandSelectionGrowsFromTheFormAtTheCaretToTheEnclosingOne() {
        EditorHarness h = EditorHarness.create("(outer (inner x) tail)").mode(SchemeMode.getMode())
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

    @Test
    void expandSelectionKeepsASelectionNoFormEncloses() {
        EditorHarness h = scheme("(^a b) c");
        try {
            h.editor().setMark(0, 7);
            h.editor().executeCommand("expandSelection");
            assertEquals("No form to select", h.status());
            assertEquals("a b) c", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
        "\\[ → [x (a b c)]", "\\] → [(a b c)x]", "\\e[ → (a [x b] c)", "\\e] → (a [bx] c)"
    }, delimiter = '→')
    void vimBracketWrapsTakeTheFormOrElementAndInsertAtTheirHeadOrTail(String keys, String expected) {
        EditorHarness h = EditorHarness.create().mode(SchemeMode.getMode()).vim().value("(a b c)");
        try {
            h.cursor(0, 3).keys(keys + "x<Esc>");
            h.assertText(expected + "\n");
            h.keys("u");
            h.assertText("(a b c)\n");
        } finally {
            h.close();
        }
    }
}
