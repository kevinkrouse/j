/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Region;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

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

    /** A one-line buffer with the caret at offset; for text whose own ^ is metadata. */
    private static EditorHarness openAt(String source, int caret, boolean edn) {
        EditorHarness h = EditorHarness.create(source)
                .mode(edn ? EdnMode.create(90641) : ClojureMode.create(90642));
        h.cursor(0, caret).editor().moveCaretToDotCol();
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
        "insertAtHead → (x #_^(a b) y) → (x #_( a b) y) → 6",
        "dragSexpForward → (^(x)#_y z) → (z #_y (x)) → 7",
        "dragSexpForward → [^(f)#_(g) h] → [h #_(g) (f)] → 9",
        "dragSexpBackward → (a #_y^(z)) → ((z) #_y a) → 1",
        "wrapParens form → (a #_^y z) → ((a #_y z)) → 1",
        "dragSexpForward → (^a@b) → (@b a) → 4",
        "dragSexpBackward → (a^@b) → (@b a) → 1"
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
        "raiseSexp form → (a ^#_(b c) d)",
        "raiseSexp form → (w (a ^#_b d) x)",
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

    @Test
    void insertAtHeadOnATopLevelMetadataMapEditsTheMap() throws Exception {
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = openAt("^{:k 1} (a b)", 1, edn);
            try {
                h.editor().execute("insertAtHead", null);
                h.assertText("^{ :k 1} (a b)\n");
                h.assertCursorAt(0, 2);
            } finally {
                h.close();
            }
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
        "insertAtHead → (x ^{:k |1} (y)) → (x ^{ :k 1} (y))",
        "insertAtHead → ^{:k |1} (a) → ^{ :k 1} (a)",
        "raiseSexp → (f ^{:k |1} (g) b) → {:k 1}",
        "insertAtHead → (x ^{:doc |\"d\"} y) → (x ^{ :doc \"d\"} y)"
    }, delimiter = '→')
    void aCaretInMetadataTargetsTheDescriptor(String command, String marked, String expected) throws Exception {
        EditorHarness h = openAt(marked.replace("|", ""), marked.indexOf('|'), false);
        try {
            h.editor().execute(command, command.equals("raiseSexp") ? "form" : null);
            h.assertText(expected + "\n");
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
        "(f ^{:k |1} (g) b) → (f ^{:k ( 1)} (g) b)",
        "(f |^{:k 1} (g) b) → (f ( ^{:k 1} (g)) b)"
    }, delimiter = '→')
    void elementWrapUsesTheMetadataValueOrTheWholePrefixChain(String marked, String expected) throws Exception {
        EditorHarness h = openAt(marked.replace("|", ""), marked.indexOf('|'), false);
        try {
            h.editor().execute("wrapParens", "insert");
            h.assertText(expected + "\n");
        } finally {
            h.close();
        }
    }

    @Test
    void aFormWrapFromACommentWrapsItsCollection() throws Exception {
        EditorHarness h = open("(defn f []\n  ;; ^note\n  (g))", false);
        try {
            h.editor().execute("wrapParens", "form insert");
            h.assertText("( (defn f []\n  ;; note\n  (g)))\n");
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aWrapKeepsTheTextSelectedOppositeTheRequestedCaret(boolean tail) throws Exception {
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = openAt("(a beta c)", tail ? 3 : 7, edn);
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
    }

    @ParameterizedTest
    @CsvSource(value = {"^(ab) c → 3", "(^(ab)) → 4"}, delimiter = '→')
    void growthIncludesTheOpeningDelimiterAtTheMark(String marked, int end) {
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = openAt(marked.replace("^", ""), end, edn);
            try {
                h.editor().setMark(0, marked.indexOf('^'));
                h.editor().executeCommand("expandSelection");
                assertEquals("(ab)", Region.ofSelection(h.editor()).toString());
            } finally {
                h.close();
            }
        }
    }

    @Test
    void anUnclosedCollectionIsNeverSelected() {
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = open("(^x\n(def real 1)", edn);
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
    }

    @ParameterizedTest
    @CsvSource(value = {"(f ' #_x a b) → 7", "(f ^:k #_x (a) b) → 9"}, delimiter = '→', quoteCharacter = '%')
    void anElementDragRefusesOnADiscardInsideAPrefixChain(String source, int caret) throws Exception {
        for (String command : new String[] {"dragSexpForward", "dragSexpBackward"}) {
            EditorHarness h = openAt(source, caret, false);
            try {
                h.editor().execute(command, null);
                assertFalse(h.status().isEmpty(), "refusal must be reported");
                h.assertText(source + "\n");
                h.assertCursorAt(0, caret);
            } finally {
                h.close();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anInsertWrapOfASelectionLeavesOnlyTheCaretToTypeAt(boolean backward) throws Exception {
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = openAt("(a beta c)", backward ? 3 : 7, edn);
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
    }

    @Test
    void anInsertWrapChecksTheReplacementWithItsHeadSpace() throws Exception {
        // ( a) would duplicate the first key, though (a) would not.
        String source = "{\"( a)\" 1 \"a\" 2}";
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = openAt(source, 12, edn);
            try {
                h.editor().setMark(0, 11);
                h.editor().execute("wrapParens", "insert");
                assertFalse(h.status().isEmpty(), "refusal must be reported");
                h.assertText(source + "\n");
                assertEquals("a", Region.ofSelection(h.editor()).toString());
            } finally {
                h.close();
            }
        }
    }

    @Test
    void expandSelectionKeepsASelectionNoFormEncloses() {
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = openAt("(a b) c", 1, edn);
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

    @ParameterizedTest
    @ValueSource(strings = {"^alpha (x)", "^  alpha (x)", "^  alpha"})
    void expandSelectionTakesTheTopLevelAtomAtOrAfterTheCaret(String marked) {
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = open(marked, edn);
            try {
                h.editor().executeCommand("expandSelection");
                assertEquals("alpha", Region.ofSelection(h.editor()).toString());
            } finally {
                h.close();
            }
        }
    }

    @Test
    void expandSelectionOnADiscardSelectsNothingRatherThanItsPrefix() {
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = open("(a ^#_(b) c)", edn);
            try {
                h.editor().executeCommand("expandSelection");
                assertEquals("No form to select", h.status());
                assertNull(h.editor().getMark());
            } finally {
                h.close();
            }
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
        "\\[ → [x (a b c)]", "\\] → [(a b c)x]", "\\e[ → (a [x b] c)", "\\e] → (a [bx] c)"
    }, delimiter = '→')
    void vimBracketWrapsTakeTheFormOrElementAndInsertAtTheirHeadOrTail(String keys, String expected) {
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = EditorHarness.create().mode(edn ? EdnMode.create(90649) : ClojureMode.create(90650))
                    .vim().value("(a b c)");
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
}
