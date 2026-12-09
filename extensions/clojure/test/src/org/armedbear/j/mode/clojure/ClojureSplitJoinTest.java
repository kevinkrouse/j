/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.armedbear.j.StructuralEditing.Operation.*;
import static org.junit.jupiter.api.Assertions.*;
import org.armedbear.j.StructuralEditing.Operation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ClojureSplitJoinTest {
    private record Point(String text, int caret) {
        static Point marked(String text) {
            int dot = text.indexOf('|');
            assertTrue(dot >= 0);
            return new Point(text.substring(0, dot) + text.substring(dot + 1), dot);
        }

        Point edit(Operation operation) {
            ClojureIndex original = ClojureReader.parse(text);
            ClojureStructuralEdit change = ClojureSplitJoin.plan(original, caret, operation);
            assertNotNull(change, () -> operation + " at " + this);
            assertTrue(ClojureStructuralValidation.accepts(original, change), () -> "invalid candidate: " + change);
            String edited = text.substring(0, change.begin()) + change.replacement() + text.substring(change.end());
            ClojureIndex parsed = ClojureReader.parse(edited);
            assertTrue(parsed.isInputComplete(), edited);
            assertFalse(parsed.hasErrors(), edited);
            return new Point(edited, change.caret());
        }
    }

    @Test
    void splitThenJoinAtTheNewCaretRestoresReaderCollections() {
        String[][] cases = {
            {"(a b| c)", "(a b) |(c)"},
            {"[first [x, |y] last]", "[first [x], |[y] last]"},
            {"#{a| b}", "#{a} |#{b}"},
            {"#:foo{:a 1| :b 2}", "#:foo{:a 1} |#:foo{:b 2}"},
            {"'(one| two)", "'(one) |'(two)"},
            {"{:a 1 #_gone| :b 2}", "{:a 1 #_gone} |{:b 2}"}
        };
        for (String[] pair : cases) {
            Point original = Point.marked(pair[0]);
            Point split = original.edit(SPLIT_SEXP);
            assertEquals(Point.marked(pair[1]), split);
            assertEquals(original.text, split.edit(JOIN_SEXP).text);
        }
    }

    @Test
    void physicalAndEscapedStringContentRoundTrips() {
        Point original = Point.marked("\"a\\\"\\\\\\u0042|\\141\n\tend\"");
        Point split = original.edit(SPLIT_SEXP);
        assertEquals(Point.marked("\"a\\\"\\\\\\u0042\" |\"\\141\n\tend\""), split);
        ClojureIndex parsed = ClojureReader.parse(split.text);
        assertEquals(ClojureStrings.decodeLiteral(ClojureReader.parse(original.text).tokenAt(0)),
                ClojureStrings.decodeLiteral(parsed.tokenAt(0)) + ClojureStrings.decodeLiteral(parsed.tokenAt(split.caret)));
        assertEquals(original, split.edit(JOIN_SEXP));
    }

    @Test
    void joinedStringDoesNotExtendAShortOctalEscape() {
        for (String tail : new String[] {"7", "f"}) {
            Point joined = Point.marked("\"\\12\" |\"" + tail + "\"").edit(JOIN_SEXP);
            assertEquals("\n" + tail, ClojureStrings.decodeLiteral(ClojureReader.parse(joined.text).tokenAt(0)));
        }
        assertEquals("\"\\\\127\"", Point.marked("\"\\\\12\" |\"7\"").edit(JOIN_SEXP).text);
    }

    @Test
    void joinsOnlyTheAdjacentAtomsAtTheCaret() {
        assertEquals(Point.marked("[one two|three four]"), Point.marked("[one two ,| three four]").edit(JOIN_SEXP));
        assertEquals(Point.marked("x 1|23 y"), Point.marked("x 1| 23 y").edit(JOIN_SEXP));
    }

    @ParameterizedTest
    @ValueSource(strings = {"(fo|o)", "[\\new|line x]", "[a #_| b c]", "[^:a |x]", "[#{a} #|{b}]",
            "{:a| 1}", "(a ;|comment\n b)", "(a ;comment|\n b)", "[a| b", "\"x\\|ny\"", "\"a\\u0|041b\"",
            "\"\\1|23\"", "#\"a|b\"", "[#some/tag \"a|b\"]",
            "#?(:clj 1| :cljs 2)", "#?@(:clj [1| 2])", "#tag[1| 2]"})
    void splitRefusesTokenPrefixEscapeAndCommentInteriors(String source) {
        Point point = Point.marked(source);
        assertNull(ClojureSplitJoin.plan(ClojureReader.parse(point.text), point.caret, SPLIT_SEXP));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[x] |(y)", "#{x} |{:k 1}", "'() |()", "#:a{} |#:b{}", "#() |()", "foo |\"bar\"",
            "\"foo\" |[bar]", "a |\\space", "a |#_gone b", "[one ;comment\n |two]", "[one|two three]",
            "'(x) |' ;keep this\n (y)", "[x] |[y", "[foo |1'x]", "[1 |%x]"})
    void joinRefusesMixedKindsPrefixesCommentsAndPartialForms(String source) {
        Point point = Point.marked(source);
        assertNull(ClojureSplitJoin.plan(ClojureReader.parse(point.text), point.caret, JOIN_SEXP));
    }
}
