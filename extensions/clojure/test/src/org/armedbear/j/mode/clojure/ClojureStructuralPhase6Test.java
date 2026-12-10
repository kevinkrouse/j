/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Region;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The Phase 6 wrap arguments, drags, cursor insertion and expandSelection, in Clojure and EDN. */
final class ClojureStructuralPhase6Test {
    private static EditorHarness open(String marked, boolean edn) {
        int at = marked.indexOf('^');
        String source = marked.replace("^", "");
        int line = (int) source.substring(0, at).chars().filter(c -> c == '\n').count();
        EditorHarness h = EditorHarness.create(source)
                .mode(edn ? EdnMode.create(90641) : ClojureMode.create(90642));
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
        "wrapBraces insert → (a ^b c) → (a { b} c) → 4",
        "wrapBraces tail insert → (a ^b c) → (a {b} c) → 5",
        "wrapBraces form insert → (a ^b c) → { (a b c)} → 1",
        "wrapBraces form tail insert → (a ^b c) → {(a b c)} → 8",
        "raiseSexp form → (1 (2 ^3) 4) → (2 3) → 0",
        "dragSexpForward → (1 (^2 3) 4) → (1 (3 2) 4) → 6",
        "dragSexpForward form → (1 (^2 3) 4) → (1 4 (2 3)) → 5",
        "dragSexpBackward form → (1 (^2 3) 4) → ((2 3) 1 4) → 1",
        "dragSexpBackward → (1 (2 ^3) 4) → (1 (3 2) 4) → 4",
        "insertAtHead → (a ^b) → ( a b) → 1",
        "insertAtTail → (a ^b) → (a b) → 4",
        "dragSexpForward form → (a ^(w x) (y z)) → (a (y z) (w x)) → 9",
        "dragSexpBackward form → (a (y z) ^(w x)) → (a (w x) (y z)) → 3",
        "dragSexpForward form → (a ^#{w x} (y z)) → (a (y z) #{w x}) → 9",
        "raiseSexp form → (a ^(w x) (y z)) → (w x) → 0",
        "insertAtHead → (a ^(w x) (y z)) → (a ( w x) (y z)) → 4",
        "insertAtTail → (a ^(w x) (y z)) → (a (w x) (y z)) → 7",
        "dragSexpForward → (a ^(b c) d) → (a d (b c)) → 5",
        "dragSexpForward → ^(a b) (c d) → (c d) (a b) → 6",
        "dragSexpForward form → (^a b) (c d) → (c d) (a b) → 6",
        "dragSexpBackward → (a b) ^(c d) → (c d) (a b) → 0",
        "wrapParens form insert → (a ^'(b c)) → (a ( '(b c))) → 4",
        "wrapParens form insert → (a ^#{b c}) → (a ( #{b c})) → 4",
        "wrapParens form insert → (a ^#?(:clj b)) → (a ( #?(:clj b))) → 4",
        "wrapParens form insert → (a ^() c) → (a ( ()) c) → 4",
        "wrapParens form insert → (a :m ^(b c)) → (a :m ( (b c))) → 7",
        "insertAtHead → (x #_^(a b) y) → (x #_( a b) y) → 6"
    }, delimiter = '→', quoteCharacter = '%')
    void phaseSixCommandsMoveTextAndCaretAsVimSexpDoes(String command, String marked, String expected, int caret)
            throws Exception {
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = open(marked, edn);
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
    }

    @ParameterizedTest
    @CsvSource(value = {
        "dragSexpForward → (1 2 ^3)", "dragSexpBackward → (^1 2 3)",
        "dragSexpForward form → (1 (2 3)^)", "dragSexpBackward form → (^1 (2 3))",
        "wrapParens form → ^a b", "dragSexpForward → (a ^#_b c d)", "dragSexpForward → (a #_^b c d)",
        "dragSexpForward → (^)", "dragSexpForward → (a) ^(b)"
    }, delimiter = '→', quoteCharacter = '%')
    void phaseSixRefusalsLeaveTextAndCaretAlone(String command, String marked) throws Exception {
        EditorHarness h = open(marked, false);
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
        EditorHarness h = EditorHarness.create("(outer (inner x) tail)").mode(ClojureMode.create(90643))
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
        "(a) (b)^ → (b)", "^(a) (b) → (a)"
    }, delimiter = '→', quoteCharacter = '%')
    void expandSelectionFirstTakesTheFormAtOrBesideTheCaret(String marked, String expected) {
        EditorHarness h = open(marked, false);
        try {
            h.editor().executeCommand("expandSelection");
            assertEquals(expected, Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @Test
    void vimVisualWrapPutsTheCaretAtTheHeadAndRefusesAPartialSelection() {
        EditorHarness h = EditorHarness.create().mode(ClojureMode.create(90647)).vim().value("(a b c)");
        try {
            h.cursor(0, 3).keys("vw\\ix<Esc>");
            h.assertText("(a (x b c))\n");
        } finally {
            h.close();
        }
        h = EditorHarness.create().mode(ClojureMode.create(90648)).vim().value("(a (b c) d)");
        try {
            // The selection stops inside (b c): wrapping it would break the form.
            h.cursor(0, 3).keys("vw\\i");
            assertFalse(h.status().isEmpty(), "refusal must be reported");
            h.keys("<Esc>");
            h.assertText("(a (b c) d)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void expandSelectionTakesWholeLinesWhenTheFormOwnsThem() {
        EditorHarness h = EditorHarness.create("(outer\n  (inner a\n   b)) ; keep\n(next)").mode(ClojureMode.create(90644))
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

    @Test
    void bracesAroundAnOddCountAreRefusedSayingSoUnlessTypingFollows() throws Exception {
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = open("(a ^b c)", edn);
            try {
                h.editor().execute("wrapBraces", null);
                h.assertText("(a b c)\n");
                assertEquals("Wrapping in {} would make a map with an odd number of forms", h.status());
                h.editor().execute("wrapBraces", "form");
                h.assertText("(a b c)\n");
                assertEquals("Wrapping in {} would make a map with an odd number of forms", h.status());
            } finally {
                h.close();
            }
        }
    }

    @Test
    void otherWrapRefusalsKeepTheirMessage() throws Exception {
        EditorHarness h = open("(a (b^ c))", false);
        try {
            // From a into (b: the selection ends inside a form.
            h.editor().setMark(0, 1);
            h.editor().execute("wrapBraces", "insert");
            h.assertText("(a (b c))\n");
            assertEquals("Selection is not a complete reader or literal boundary", h.status());
        } finally {
            h.close();
        }
    }

    @Test
    void vimBraceWrapLeavesTheCaretToTypeTheKey() {
        EditorHarness h = EditorHarness.create().mode(ClojureMode.create(90645)).vim().value("(a b c)");
        try {
            h.cursor(0, 3).keys("\\{:k<Esc>");
            h.assertText("{:k (a b c)}\n");
            h.keys("u");
            h.assertText("(a b c)\n");
            h.cursor(0, 3).keys("\\e} :v<Esc>");
            h.assertText("(a {b :v} c)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void aQuotedFormDragsFromItsQuote() throws Exception {
        EditorHarness h = open("(a ^'(w x) (y z))", false);
        try {
            h.editor().execute("dragSexpForward", "form");
            h.assertText("(a (y z) '(w x))\n");
            h.assertCursorAt(0, 9);
        } finally {
            h.close();
        }
    }

    @Test
    void vimDragForwardThenBackFromTheOpener() {
        EditorHarness h = EditorHarness.create().mode(ClojureMode.create(90646)).vim().value("(a (w x) (y z))");
        try {
            h.cursor(0, 4).keys(">f");
            h.assertText("(a (y z) (w x))\n");
            h.assertCursorAt(0, 9);
            h.keys("<f");
            h.assertText("(a (w x) (y z))\n");
            h.assertCursorAt(0, 3);
        } finally {
            h.close();
        }
    }
}
