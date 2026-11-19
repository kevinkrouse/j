/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.ElectricCommands;
import org.armedbear.j.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureWrappingTest {
    private static EditorHarness clojure(String source) {
        return EditorHarness.create(source).mode(ClojureMode.create(90032));
    }

    private static void select(EditorHarness h, int begin, int end, boolean forward) {
        h.cursor(0, forward ? end : begin);
        h.editor().setMark(0, forward ? begin : end);
    }

    private static void wrap(EditorHarness h, char opener, char closer) {
        h.buffer().withWriteLock(() -> h.buffer().getMode().getStructuralEditing()
                .wrapSelection(h.editor(), opener, closer));
    }

    @ParameterizedTest
    @ValueSource(strings = {"(println \"hi\")", "\\newline", "a\n\tb\r\b\f\u0000", "\"a\\n\""})
    void encodedSourceReadsBackExactlyAndKeepsPhysicalNewlinesAndTabs(String source) {
        String encoded = ClojureStrings.encodeSourceLiteral(source);
        ClojureIndex index = ClojureReader.parse(encoded);
        assertFalse(index.hasErrors());
        assertTrue(index.isInputComplete());
        assertEquals(source, ClojureStrings.decodeLiteral(index.tokenAt(0)));
        assertEquals(source.chars().filter(c -> c == '\n').count(), encoded.chars().filter(c -> c == '\n').count());
        assertEquals(source.chars().filter(c -> c == '\t').count(), encoded.chars().filter(c -> c == '\t').count());
    }

    @Test
    void explicitWrapPreservesBothSelectionDirectionsAndOneUndo() {
        for (boolean forward : new boolean[] {false, true}) {
            EditorHarness h = clojure("[alpha beta]");
            try {
                select(h, 1, 6, forward);
                ElectricCommands.insertParentheses(h.editor());
                h.assertText("[(alpha) beta]\n");
                assertEquals(forward ? 7 : 2, h.offset());
                assertEquals(forward ? 2 : 7, h.editor().getMarkOffset());
                h.editor().executeCommand("undo");
                h.assertText("[alpha beta]\n");
            }
            finally { h.close(); }
        }
    }

    @Test
    void neutralQuoteWrapEncodesExistingStringFormsInsteadOfReinterpretingTheirEscapes() {
        String original = "(println \"hi\")\n\\newline";
        EditorHarness h = clojure(original).cursor(1, 8);
        try {
            h.editor().setMark(0, 0);
            wrap(h, '"', '"');
            ClojureIndex index = ((ClojureFormatter) h.buffer().getFormatter()).index().index();
            assertEquals(original, ClojureStrings.decodeLiteral(index.tokenAt(0)));
            assertEquals(2, h.text().lines().count());
            h.editor().executeCommand("undo");
            h.assertText(original + "\n");
        }
        finally { h.close(); }
    }

    @Test
    void wrappingCannotStrandACloserOrChangeMapParity() {
        EditorHarness h = clojure("(foo bar)");
        try {
            select(h, 0, 4, true);
            wrap(h, '"', '"');
            h.assertText("(foo bar)\n");
            assertEquals(0, h.editor().getMarkOffset());
            h.text("{:a 1 :b 2}");
            select(h, 1, 5, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("{:a 1 :b 2}\n");
            select(h, 4, 5, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("{:a (1) :b 2}\n");
        }
        finally { h.close(); }
    }

    @Test
    void unrelatedMalformedTopLevelFormsDoNotBlockAValidWrap() {
        EditorHarness h = clojure("]\n(foo)\n[").cursor(1, 5);
        try {
            h.editor().setMark(1, 0);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("]\n((foo))\n[\n");
        }
        finally { h.close(); }
    }

    @Test
    void wrappingCannotCrossDiscardOwnershipButCanEditWithinADiscardedCollection() {
        for (String source : new String[] {"#_a b", "(x #_(a b) c)", "(x d #_(b c))"}) {
            EditorHarness h = clojure(source);
            try {
                int begin = source.equals("#_a b") ? 2 : source.startsWith("(x #_") ? source.indexOf("b)") : 3;
                int end = source.equals("#_a b") ? 5 : source.startsWith("(x #_") ? source.length() - 1
                        : source.indexOf("b c") + 1;
                select(h, begin, end, true);
                ElectricCommands.insertParentheses(h.editor());
                h.assertText(source + "\n");
            }
            finally { h.close(); }
        }
        EditorHarness h = clojure("#_(a b)");
        try {
            select(h, 3, 4, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("#_((a) b)\n");
        }
        finally { h.close(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"(do (foo)", "(do (foo) \\bogus)", "(let [m {:a}] (foo))",
        "(do (broken ] (foo))", "(do (foo) \"unfinished"})
    void unrelatedExistingParentDefectsDoNotBlockAValidWrap(String source) {
        int begin = source.indexOf("(foo)"), end = begin + 5;
        EditorHarness h = clojure(source);
        try {
            select(h, begin, end, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(source.substring(0, begin) + "((foo))" + source.substring(end) + "\n");
            h.editor().executeCommand("undo");
            h.assertText(source + "\n");
        }
        finally { h.close(); }
    }

    @Test
    void anExistingParentErrorDoesNotPermitANewMapParityError() {
        EditorHarness h = clojure("{:a 1 :b \\bogus}");
        try {
            select(h, 1, 5, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("{:a 1 :b \\bogus}\n");
        }
        finally { h.close(); }
    }

    @Test
    void anInvalidConditionalPrefixCannotHideNewArityOrFeatureErrors() {
        String source = "#?(:none 0 :clj (foo))";
        EditorHarness h = clojure(source);
        try {
            int branch = source.indexOf("0 :clj"), feature = source.indexOf(":clj");
            select(h, branch, branch + 6, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(source + "\n");
            select(h, feature, feature + 4, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(source + "\n");
            int form = source.indexOf("(foo)");
            select(h, form, form + 5, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(source.substring(0, form) + "((foo))" + source.substring(form + 5) + "\n");
        }
        finally { h.close(); }
        source = "#?@(:none [] :clj (foo))";
        h = clojure(source);
        try {
            int form = source.indexOf("(foo)");
            select(h, form, form + 5, true);
            wrap(h, '"', '"');
            h.assertText(source + "\n");
        }
        finally { h.close(); }
    }

    @Test
    void mapsReceivingSplicesStillRefuseOddEntryCountChanges() {
        String[][] cases = {{"{:a 1 #?@(:clj [:b 2])}", ":a 1"}, {"{:a 1  #?@(:clj [:b 2])}", " "},
            {"{#?@(:clj [:a 1 :b 2])}", ":a 1"}, {"{#?@(:clj [:a 1])}", "[:a 1]"},
            {"'{:a 1 #?@(:clj [:b 2])}", ":a 1"}, {"{#?@(:clj [a b] :cljs [c d]) e f}", "[a b] :cljs [c d]"},
            {"{#?@(:clj @x)}", "@x"}, {"{#?@(:clj [:a 1]) :b 2 #?@(:clj [:c 3])}", "#?@(:clj [:a 1])"},
            {"{#?@(:clj [#?@(:cljs [a b]) c d])}", "#?@(:cljs [a b])"},
            {"{#?@(:clj #?(:clj [:a 1]))}", "[:a 1]"}, {"{#?@(:clj #?(:clj [:a 1]))}", ":a 1"},
            {"{#?@(:clj '[:a 1]) :b :c}", ":a 1"}, {"#?(#?@(:clj [:clj]) a :cljs b)", "a :cljs"}};
        for (String[] c : cases) {
            EditorHarness h = clojure(c[0]);
            try {
                int begin = c[1].equals(" ") ? c[0].indexOf("  ") + 1 : c[0].indexOf(c[1]);
                select(h, begin, begin + c[1].length(), true);
                ElectricCommands.insertParentheses(h.editor());
                h.assertText(c[0] + "\n");
            }
            finally { h.close(); }
        }
        EditorHarness h = clojure("{:a 1 #?@(:clj [:b 2])}");
        try {
            select(h, 4, 5, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("{:a (1) #?@(:clj [:b 2])}\n");
            h.text("{:a #?(:clj {:x 1}) :b 2}");
            select(h, 16, 17, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("{:a #?(:clj {:x (1)}) :b 2}\n");
        }
        finally { h.close(); }
        h = clojure("[#?@(:clj [a])]");
        try {
            select(h, 1, 14, true);
            wrap(h, '{', '}');
            h.assertText("[#?@(:clj [a])]\n");
        }
        finally { h.close(); }
    }

    @Test
    void aSelectionMayStartWithAWholeLineComment() {
        EditorHarness h = clojure(";doc\n(defn f [])").cursor(1, 11);
        try {
            h.editor().setMark(0, 0);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("(;doc\n(defn f []))\n");
        }
        finally { h.close(); }
    }

    @Test
    void evenWidthConditionalWrapsCannotShiftLaterBranches() {
        for (String[] c : new String[][] {{"#?(:clj a :cljs b :default)", "a :cljs"}, {"#?(:clj  a :cljs)", " "}}) {
            EditorHarness h = clojure(c[0]);
            try {
                int begin = c[1].equals(" ") ? c[0].indexOf("  ") + 1 : c[0].indexOf(c[1]);
                select(h, begin, begin + c[1].length(), true);
                ElectricCommands.insertParentheses(h.editor());
                h.assertText(c[0] + "\n");
            }
            finally { h.close(); }
        }
    }

    @Test
    void validSpliceBranchValuesCanBeWrappedInsideTheirCollection() {
        EditorHarness h = clojure("[#?@(:clj [a b])]");
        try {
            select(h, 10, 15, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("[#?@(:clj ([a b]))]\n");
        }
        finally { h.close(); }
    }

    @Test
    void anInvalidDispatchCannotCaptureTheNewWrapper() {
        for (String source : new String[] {"#[a]", "(f #[a])", "#? [a]", "#?  :clj [a]", "(f #?  [a])"}) {
            EditorHarness h = clojure(source);
            try {
                int begin = source.contains("  ") ? source.indexOf("  ") + 1 : source.indexOf("[a]");
                select(h, begin, source.indexOf("[a]") + 3, true);
                ElectricCommands.insertParentheses(h.editor());
                h.assertText(source + "\n");
                if (source.contains("#[")) {
                    // Only an adjacent `#` turns a quote into a regex; `#? "..."` stays an unowned error.
                    wrap(h, '"', '"');
                    h.assertText(source + "\n");
                }
            }
            finally { h.close(); }
        }
    }

    @Test
    void deepDiscardedCodeWrapsButADanglingMetadataCannotTakeTheWrapper() {
        EditorHarness h = clojure("#_(x (a b))");
        try {
            select(h, 6, 7, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("#_(x ((a) b))\n");
            h.text("(f ^  )");
            select(h, 5, 6, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("(f ^  )\n");
        }
        finally { h.close(); }
    }

    @Test
    void topLevelWrapsSeeTheirPrecedingContext() {
        EditorHarness h = clojure("(ns a) ; note\n(foo)").cursor(1, 5);
        try {
            h.editor().setMark(0, 13);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("(ns a) ; note\n(foo)\n");
            h.text("'  ");
            select(h, 2, 3, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("'  \n");
            h.text("(foo 08 bar)");
            select(h, 8, 11, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("(foo 08 (bar))\n");
            h.text("08 bar");
            select(h, 3, 6, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("08 (bar)\n");
        }
        finally { h.close(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"#  ", "'  ;c\n  ", "^:foo  ", "(f ^:foo  )", "#_ #_ a  ", "# ;c\n  "})
    void pendingPrefixesAndDispatchesCannotCaptureAWhitespaceWrap(String source) {
        int end = source.endsWith(")") ? source.length() - 1 : source.length();
        EditorHarness h = clojure(source);
        try {
            Position at = h.buffer().getPosition(end - 1), stop = h.buffer().getPosition(end);
            h.editor().setDot(stop.getLine(), stop.getOffset());
            h.editor().setMark(new Position(at));
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(source + "\n");
        }
        finally { h.close(); }
    }

    @Test
    void anOpenerCannotJoinACommentEvenWhenTheCloserFixesAnUnclosedParent() {
        String source = "(do ;c\n (foo)";
        EditorHarness h = clojure(source).cursor(1, 6);
        try {
            h.editor().setMark(0, 6);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(source + "\n");
            h.text("(a ;c\n b ;\"\n)").cursor(1, 2);
            h.editor().setMark(0, 5);
            wrap(h, '"', '"');
            h.assertText("(a ;c\n b ;\"\n)\n");
            h.text("##Foo (bar)");
            select(h, 6, 11, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("##Foo ((bar))\n");
        }
        finally { h.close(); }
    }

    @Test
    void commentWrappingStartsAfterTheWholeMarker() {
        EditorHarness h = clojure(";;foo");
        try {
            select(h, 1, 5, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(";;foo\n");
            select(h, 2, 5, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(";;(foo)\n");
        }
        finally { h.close(); }
    }

    @Test
    void zeroWidthSelectionUsesOrdinaryParenthesisInsertion() {
        EditorHarness h = clojure("[a]");
        try {
            select(h, 1, 1, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText("[()a]\n");
        }
        finally { h.close(); }
    }

    @Test
    void arbitraryCommentBodyTextCanWrapButItsMarkerAndExtentCannotBeCrossed() {
        EditorHarness h = clojure(";a ] text");
        try {
            select(h, 3, 9, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(";a (] text)\n");
            h.editor().executeCommand("undo");
            select(h, 0, 9, true);
            wrap(h, '"', '"');
            h.assertText(";a ] text\n");
            h.text(";body\n(code)").cursor(1, 6);
            h.editor().setMark(0, 2);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(";body\n(code)\n");
        }
        finally { h.close(); }
    }

    @Test
    void stringQuoteWrappingPreservesExistingEscapeSource() {
        EditorHarness h = clojure("\"a\\n b\"");
        try {
            select(h, 2, 4, true);
            wrap(h, '"', '"');
            h.assertText("\"a\\\"\\n\\\" b\"\n");
            ClojureIndex index = ((ClojureFormatter) h.buffer().getFormatter()).index().index();
            assertEquals("a\"\n\" b", ClojureStrings.decodeLiteral(index.tokenAt(0)));
            h.editor().executeCommand("undo");
            h.assertText("\"a\\n b\"\n");
        }
        finally { h.close(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"a\\n b\"", "\"a\\u0041 b\"", "\"a\\101 b\""})
    void onlyCompleteStringEscapeBoundariesCanWrap(String source) {
        int end = source.indexOf(' ');
        EditorHarness h = clojure(source);
        try {
            select(h, 3, end, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(source + "\n");
            select(h, 2, end - 1, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(source + "\n");
            select(h, 2, end, true);
            ElectricCommands.insertParentheses(h.editor());
            h.assertText(source.substring(0, 2) + "(" + source.substring(2, end) + ")" + source.substring(end) + "\n");
        }
        finally { h.close(); }
    }
}
