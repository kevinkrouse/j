/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.stream.Stream;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.IndentCommands;
import org.armedbear.j.Mode;
import org.armedbear.j.MotionCommands;
import org.armedbear.j.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Phase 1p typed pairs in Clojure and EDN file buffers. */
public class ClojurePairingTest {
    private static EditorHarness clojure(String text) {
        return configured(EditorHarness.create(text).mode(ClojureMode.create(90041)));
    }

    private static EditorHarness edn(String text) {
        return configured(EditorHarness.create(text).mode(EdnMode.create(90042)));
    }

    private static EditorHarness configured(EditorHarness h) {
        h.buffer().setProperty(Property.USE_TABS, false);
        h.buffer().setProperty(Property.RESTRICT_CARET, true);
        return h;
    }

    // Clojure has no word guard: an opener or quote after a symbol, number or string starts a new form.
    @ParameterizedTest
    @CsvSource(value = {"(|()", "[|[]", "{|{}", "\"|\"\"", "#(|#()", "#{|#{}", "#\"|#\"\"",
            "#?(|#?()", "#:ns{|#:ns{}", "#::{|#::{}", "#_[|#_[]", "'(|'()", "foo?(|foo?()",
            ":a(|:a()", "ready?\"|ready?\"\"", "1(|1()", "\\a(|\\a()", "\"s\"\"|\"s\"\"\""},
            delimiter = '|', quoteCharacter = '%')
    void typedOpenersPairAfterAnyCode(String typed, String expected) {
        EditorHarness h = clojure("");
        try {
            h.keys(typed);
            h.assertText(expected + "\n");
            assertEquals(typed.length(), h.offset());
        }
        finally { h.close(); }
    }

    @Test
    void closerTypesOverAndPairUndoesAsOneStep() {
        EditorHarness h = clojure("");
        try {
            h.keys("(inc 1)");
            h.assertText("(inc 1)\n");
            assertEquals(7, h.offset());
            // Replacing the text leaves the display caret column where the last line ended.
            h.text("");
            h.editor().moveCaretToDotCol();
            h.keys("[");
            h.assertText("[]\n");
            h.editor().executeCommand("undo");
            h.assertText("\n");
        }
        finally { h.close(); }
    }

    @Test
    void backspaceDeletesAnEmptyRealPairAsOneStep() {
        EditorHarness h = clojure("(f #{})").cursor(0, 5);
        try {
            h.keys("<BS>");
            h.assertText("(f #)\n");
            h.editor().executeCommand("undo");
            h.assertText("(f #{})\n");
        }
        finally { h.close(); }
    }

    @Test
    void stringAndCommentInteriorsInsertPlainOpeners() {
        String[] sources = {"(str \"a\")", "; note"};
        int[] carets = {7, 2};
        for (int i = 0; i < sources.length; ++i) {
            EditorHarness h = clojure(sources[i]).cursor(0, carets[i]);
            try {
                h.keys("(");
                h.assertText(sources[i].substring(0, carets[i]) + "(" + sources[i].substring(carets[i]) + "\n");
            }
            finally { h.close(); }
        }
    }

    @Test
    void disabledElectricPairsInsertsPlainOpeners() {
        EditorHarness h = clojure("");
        try {
            h.buffer().setProperty(Property.ELECTRIC_PAIRS, false);
            h.keys("(#{\"");
            h.assertText("(#{\"\n");
        }
        finally { h.close(); }
    }

    // ---- character literals ---------------------------------------------

    @ParameterizedTest
    @ValueSource(chars = {'(', ')', '[', ']', '{', '}', '"'})
    void typingACharacterLiteralInsertsExactlyItsTwoCharacters(char delimiter) {
        EditorHarness h = clojure("(str )").cursor(0, 5);
        try {
            h.keys("\\" + delimiter);
            h.assertText("(str \\" + delimiter + ")\n");
            assertEquals(7, h.offset());
            h.keys(")");
            h.assertText("(str \\" + delimiter + ")\n");
            assertEquals(8, h.offset());
        }
        finally { h.close(); }
    }

    @Test
    void literalCloserBeforeTheSameCloserInsertsInsteadOfTypingOver() {
        EditorHarness h = clojure("(str \\)").cursor(0, 6);
        try {
            h.keys(")");
            h.assertText("(str \\))\n");
            assertEquals(7, h.offset());
            h.editor().executeCommand("undo");
            h.assertText("(str \\)\n");
            h.assertCursorAt(0, 6);
        }
        finally { h.close(); }
    }

    @Test
    void enterAfterACharacterLiteralOpenerIsAnOrdinarySplit() {
        EditorHarness h = clojure("(str \\()").cursor(0, 7);
        try {
            h.buffer().setProperty(Property.ELECTRIC_PAIRS_OPEN_LINE, true);
            h.keys("<Enter>");
            assertEquals(2, h.text().lines().count());
            assertTrue(h.text().startsWith("(str \\(\n"));
        }
        finally { h.close(); }
    }

    // ---- selection wrapping ---------------------------------------------

    // A map needs an even number of forms, so the brace wraps two.
    @ParameterizedTest
    @CsvSource(value = {"(|alpha|(alpha) beta", "[|alpha|[alpha] beta", "{|alpha beta|{alpha beta}",
            "\"|alpha|\"alpha\" beta"}, delimiter = '|')
    void typedDelimitersWrapCompleteSelectionsInBothDirectionsWithOneUndo(char opener, String selected,
            String expected) {
        int end = selected.length();
        for (boolean forward : new boolean[] {false, true}) {
            EditorHarness h = clojure("alpha beta").cursor(0, forward ? end : 0);
            try {
                h.editor().setMark(0, forward ? 0 : end);
                h.keys(String.valueOf(opener));
                h.assertText(expected + "\n");
                assertEquals(forward ? end + 1 : 1, h.offset());
                assertEquals(forward ? 1 : end + 1, h.editor().getMarkOffset());
                h.editor().executeCommand("undo");
                h.assertText("alpha beta\n");
            }
            finally { h.close(); }
        }
    }

    @Test
    void typedQuoteEncodesASelectedStringForm() {
        EditorHarness h = clojure("(println \"hi\")").cursor(0, 14);
        try {
            h.editor().setMark(0, 0);
            h.keys("\"");
            h.assertText("\"(println \\\"hi\\\")\"\n");
        }
        finally { h.close(); }
    }

    @ParameterizedTest
    @ValueSource(chars = {'"', '(', '['})
    void partialFormSelectionsAreRefusedWithoutAnEdit(char opener) {
        for (boolean forward : new boolean[] {false, true}) {
            EditorHarness h = clojure("(foo bar)").cursor(0, forward ? 4 : 0);
            try {
                h.editor().setMark(0, forward ? 0 : 4);
                h.keys(String.valueOf(opener));
                h.assertText("(foo bar)\n");
                assertTrue(h.editor().getMark() != null);
            }
            finally { h.close(); }
        }
    }

    // Typed delimiters reach the same comment and string-body policies as insertParentheses.
    @Test
    void typedDelimitersWrapCommentAndDocstringTextWithinTheirLiterals() {
        EditorHarness h = clojure(";a ] text").cursor(0, 9);
        try {
            h.editor().setMark(0, 3);
            h.keys("(");
            h.assertText(";a (] text)\n");
            h.text("(defn f \"a\\n b\" [])").cursor(0, 12);
            h.editor().setMark(0, 9);
            h.keys("(");
            h.assertText("(defn f \"(a\\n) b\" [])\n");
            h.editor().executeCommand("undo");
            h.assertText("(defn f \"a\\n b\" [])\n");
            // Splitting the \n escape, or mixing docstring text with code, is refused.
            h.cursor(0, 12).editor().setMark(0, 11);
            h.keys("[");
            h.assertText("(defn f \"a\\n b\" [])\n");
            h.cursor(0, 17).editor().setMark(0, 9);
            h.keys("{");
            h.assertText("(defn f \"a\\n b\" [])\n");
        }
        finally { h.close(); }
    }

    // ---- Enter and openLine ---------------------------------------------

    @Test
    void openLineIsOptInForBothFileModes() {
        for (Mode mode : new Mode[] {ClojureMode.create(90043), EdnMode.create(90044)}) {
            assertFalse(mode.getBooleanProperty(Property.ELECTRIC_PAIRS_OPEN_LINE), mode.toString());
            assertEquals("()[]{}\"\"", mode.getPairs());
        }
    }

    @Test
    void enterBetweenEmptyDelimitersIsAnOrdinarySplitByDefault() {
        EditorHarness h = clojure("");
        try {
            h.keys("(<Enter>");
            h.assertText("(\n )\n");
            h.assertCursorAt(1, 1);
            h.editor().executeCommand("undo");
            h.assertText("()\n");
        }
        finally { h.close(); }
    }

    static Stream<Arguments> expansions() {
        return Stream.of(
                Arguments.of("", "(", "(\n x\n)\n"),
                Arguments.of("", "[", "[\n x\n]\n"),
                Arguments.of("", "{", "{\n x\n}\n"),
                Arguments.of("", "#{", "#{\n  x\n }\n"),
                Arguments.of("(do\n  )", "[", "(do\n  [\n   x\n  ])\n"),
                Arguments.of("(defn f []\n  )", "(", "(defn f []\n  (\n   x\n  ))\n"));
    }

    @ParameterizedTest
    @MethodSource("expansions")
    void optedInExpansionUsesSourceIndentationAndSurvivesReindent(String outer, String typed, String expected) {
        EditorHarness h = clojure(outer);
        try {
            h.buffer().setProperty(Property.ELECTRIC_PAIRS_OPEN_LINE, true);
            int line = outer.isEmpty() ? 0 : 1;
            h.cursor(line, outer.isEmpty() ? 0 : 2);
            h.keys(typed + "<Enter>");
            assertEquals(line + 3, h.text().lines().count());
            h.keys("x");
            h.assertText(expected);
            MotionCommands.selectAll(h.editor());
            IndentCommands.indentRegion(h.editor());
            h.assertText(expected);
            h.editor().setMark(null);
            h.cursor(line + 2, 0).keys("<Tab>");
            h.assertText(expected);
        }
        finally { h.close(); }
    }

    @Test
    void untouchedExpansionUndoesInOneStepAndKeepsItsCloserUnderTabAndRegionReindent() {
        EditorHarness h = clojure("");
        try {
            h.buffer().setProperty(Property.ELECTRIC_PAIRS_OPEN_LINE, true);
            h.keys("(<Enter>");
            h.assertText("(\n \n)\n");
            h.assertCursorAt(1, 1);
            h.editor().executeCommand("undo");
            h.assertText("()\n");
            h.assertCursorAt(0, 1);
            h.cursor(0, 1).keys("<Enter>");
            h.cursor(2, 0).keys("<Tab>");
            h.assertText("(\n \n)\n");
            MotionCommands.selectAll(h.editor());
            IndentCommands.indentRegion(h.editor());
            assertTrue(h.text().startsWith("(\n") && h.text().endsWith("\n)\n"), h.text());
            assertEquals(3, h.text().lines().count());
        }
        finally { h.close(); }
    }

    // ---- replay ---------------------------------------------------------

    @Test
    void vimLiveAndDotReplaySharePairingAndLiteralInsertion() {
        EditorHarness h = clojure("x\nx\nx\nx").vim().cursor(0, 1);
        try {
            h.keys("a #{<Esc>");
            h.assertText("x #{}\nx\nx\nx\n");
            h.cursor(1, 0).keys("$.");
            h.assertText("x #{}\nx #{}\nx\nx\n");
            h.cursor(2, 0).keys("A \\(<Esc>");
            h.assertText("x #{}\nx #{}\nx \\(\nx\n");
            h.cursor(3, 0).keys("$.");
            h.assertText("x #{}\nx #{}\nx \\(\nx \\(\n");
            h.keys("u");
            h.assertText("x #{}\nx #{}\nx \\(\nx\n");
        }
        finally { h.close(); }
    }

    // A literal closer typed before the same closer inserts on replay too, never types over.
    @Test
    void dotReplayInsertsALiteralCloserBeforeTheSameCloser() {
        EditorHarness h = clojure("(str )\n(str )").vim().cursor(0, 4);
        try {
            h.keys("a\\)<Esc>");
            h.assertText("(str \\))\n(str )\n");
            h.cursor(1, 4).keys(".");
            h.assertText("(str \\))\n(str \\))\n");
        }
        finally { h.close(); }
    }

    // ---- EDN --------------------------------------------------------------

    @ParameterizedTest
    @CsvSource(value = {"{|{}", "[|[]", "\"|\"\"", "#{|#{}", "#_[|#_[]", "#inst\"|#inst\"\"", ":a[|:a[]",
            "ready?(|ready?()"}, delimiter = '|')
    void ednDataPairsLikeClojure(String typed, String expected) {
        EditorHarness h = edn("");
        try {
            h.keys(typed);
            h.assertText(expected + "\n");
        }
        finally { h.close(); }
    }

    @Test
    void ednLiteralsWrappingAndEnterFollowTheSharedPolicies() {
        EditorHarness h = edn("[ ]").cursor(0, 1);
        try {
            h.keys("\\]");
            h.assertText("[\\] ]\n");
            h.text(":a :b").cursor(0, 5);
            h.editor().setMark(0, 0);
            h.keys("{");
            h.assertText("{:a :b}\n");
            h.editor().executeCommand("undo");
            h.text("");
            h.editor().moveCaretToDotCol();
            h.keys("[<Enter>");
            h.assertText("[\n ]\n");
            h.text("");
            h.editor().moveCaretToDotCol();
            h.buffer().setProperty(Property.ELECTRIC_PAIRS_OPEN_LINE, true);
            h.keys("{<Enter>:k");
            h.assertText("{\n :k\n}\n");
        }
        finally { h.close(); }
    }
}
