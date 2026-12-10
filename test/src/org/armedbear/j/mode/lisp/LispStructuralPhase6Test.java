/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.lisp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Region;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The Phase 6 wrap arguments, drags, cursor insertion and expandSelection, in Lisp. */
final class LispStructuralPhase6Test {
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
        "dragSexpForward form → (^a b) (c d) → (c d) (a b) → 6"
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
        "wrapParens form → ^a b", "dragSexpForward → (^)", "dragSexpForward → (a) ^(b)"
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
}
