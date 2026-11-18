/*
 * ClojureLineScannerTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.mode.clojure;

import static org.armedbear.j.LexicalContext.COMMENT;
import static org.armedbear.j.LexicalContext.NEUTRAL;
import static org.armedbear.j.LexicalContext.OPAQUE;
import static org.armedbear.j.LexicalContext.STRING;
import static org.armedbear.j.mode.clojure.ClojureTokenRole.*;
import static org.armedbear.j.mode.clojure.ClojureTokenState.COMPLETE;
import static org.armedbear.j.mode.clojure.ClojureTokenState.INVALID;
import static org.armedbear.j.mode.clojure.ClojureTokenState.PROVISIONAL;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import org.armedbear.j.LexicalContext;
import org.junit.jupiter.api.Test;

public class ClojureLineScannerTest {
    private record Expected(String text, ClojureTokenRole role, ClojureTokenState state) {}

    private static Expected span(String text, ClojureTokenRole role) {
        return new Expected(text, role, COMPLETE);
    }

    private static Expected span(String text, ClojureTokenRole role, ClojureTokenState state) {
        return new Expected(text, role, state);
    }

    private static ClojureLineScanner.Result assertSpans(String text, int flags, Expected... expected) {
        ClojureLineScanner.Result result = ClojureLineScanner.scan(text, flags);
        assertEquals(expected.length, result.spans().size(), "span count for " + text);
        int offset = 0;
        for (int i = 0; i < expected.length; ++i) {
            Expected e = expected[i];
            ClojureLineScanner.Span actual = result.spans().get(i);
            assertEquals(offset, actual.start(), "start of span " + i);
            offset += e.text().length();
            assertEquals(offset, actual.end(), "end of span " + i);
            assertEquals(e.text(), text.substring(actual.start(), actual.end()), "text of span " + i);
            assertEquals(e.role(), actual.role(), "role of span " + i);
            assertEquals(e.state(), actual.state(), "state of span " + i);
        }
        assertEquals(text.length(), offset, "spans tile the entire line");
        return result;
    }

    private static void assertBoundaries(String text, int flags, LexicalContext... expected) {
        assertEquals(text.length() + 1, expected.length);
        assertArrayEquals(expected, ClojureLineScanner.contexts(text, flags, text.length()));
        for (int end = 0; end <= text.length(); ++end) {
            assertArrayEquals(Arrays.copyOf(expected, end + 1),
                    ClojureLineScanner.contexts(text, flags, end), "bounded end " + end);
        }
    }

    @Test
    public void stringsMaskBothQuotesAndRespectEscapes() {
        String text = "\"a\\\"b\"";
        assertEquals(0, assertSpans(text, 0, span(text, ClojureTokenRole.STRING)).nextState());
        assertEquals("XXXXXX", new String(ClojureLineScanner.mask(text, 0)));
        assertBoundaries(text, 0, NEUTRAL, STRING, STRING, STRING, STRING, STRING, NEUTRAL);
    }

    @Test
    public void boundedBadStringEscapesDoNotHideTheClosingQuote() {
        String text = "\"\\u0\" [x]";
        assertEquals(0, assertSpans(text, 0,
                span("\"\\u0\"", ClojureTokenRole.STRING, INVALID), span(" ", WHITESPACE),
                span("[", OPEN), span("x", SYMBOL), span("]", CLOSE)).nextState());
        assertEquals("XXXXX [x]", new String(ClojureLineScanner.mask(text, 0)));
        assertBoundaries("\"\\q\"", 0, NEUTRAL, STRING, STRING, STRING, NEUTRAL);
    }

    @Test
    public void validStringEscapesUseTheSharedLexicon() {
        String text = "\"\\t\\u0041\\377\\\"\\\\\"";
        assertEquals(0, assertSpans(text, 0, span(text, ClojureTokenRole.STRING)).nextState());
        assertEquals("X".repeat(text.length()), new String(ClojureLineScanner.mask(text, 0)));
    }

    @Test
    public void regexQuotesAreLexicalAndPatternValidityBelongsToTheReader() {
        String text = "#\"a\\\"b\"";
        assertEquals(0, assertSpans(text, 0, span(text, REGEX)).nextState());
        assertEquals("XXXXXXX", new String(ClojureLineScanner.mask(text, 0)));
        assertBoundaries(text, 0, NEUTRAL, NEUTRAL, STRING, STRING, STRING, STRING, STRING, NEUTRAL);
        assertSpans("#\"[\"", 0, span("#\"[\"", REGEX));
        assertSpans("#\"\\q\"", 0, span("#\"\\q\"", REGEX));
    }

    @Test
    public void charactersConsumeMacroCharactersWithoutStartingOtherTokens() {
        String text = "\\\" \\; \\space \\  \\( \\\\";
        assertSpans(text, 0,
                span("\\\"", CHARACTER), span(" ", WHITESPACE),
                span("\\;", CHARACTER), span(" ", WHITESPACE),
                span("\\space", CHARACTER), span(" ", WHITESPACE),
                span("\\ ", CHARACTER), span(" ", WHITESPACE),
                span("\\(", CHARACTER), span(" ", WHITESPACE), span("\\\\", CHARACTER));
        assertEquals("XX XX XXXXXX XX XX XX", new String(ClojureLineScanner.mask(text, 0)));
        assertBoundaries("\\\"", 0, NEUTRAL, OPAQUE, NEUTRAL);
        assertBoundaries("\\;", 0, NEUTRAL, OPAQUE, NEUTRAL);
        assertBoundaries("\\ ", 0, NEUTRAL, OPAQUE, NEUTRAL);
        assertBoundaries("\\space", 0, NEUTRAL, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, NEUTRAL);
    }

    @Test
    public void invalidCharacterRunsStillReleaseTheirCompletedBoundary() {
        assertSpans("\\sp", 0, span("\\sp", CHARACTER, INVALID));
        assertSpans("\\u00", 0, span("\\u00", CHARACTER, INVALID));
        assertSpans("\\(a)", 0, span("\\(a", CHARACTER, INVALID), span(")", CLOSE));
        assertSpans("\\\"x", 0, span("\\\"x", CHARACTER, INVALID));
        assertEquals("XXX)", new String(ClojureLineScanner.mask("\\(a)", 0)));
        assertBoundaries("\\sp", 0, NEUTRAL, OPAQUE, OPAQUE, NEUTRAL);
        assertBoundaries("\\u00", 0, NEUTRAL, OPAQUE, OPAQUE, OPAQUE, NEUTRAL);
        assertBoundaries("\\\"x", 0, NEUTRAL, OPAQUE, OPAQUE, NEUTRAL);
    }

    @Test
    public void loneBackslashRemainsOpaqueButDoesNotCarryToAnotherLine() {
        assertEquals(0, assertSpans("\\", 0, span("\\", CHARACTER, PROVISIONAL)).nextState());
        assertEquals("X", new String(ClojureLineScanner.mask("\\", 0)));
        assertBoundaries("\\", 0, NEUTRAL, OPAQUE);
        assertBoundaries("x", 0, NEUTRAL, NEUTRAL);
    }

    @Test
    public void stringAndRegexContinuationDropEscapeAcrossPhysicalNewline() {
        ClojureLineScanner.Result string = assertSpans("\"a\\", 0,
                span("\"a\\", ClojureTokenRole.STRING, PROVISIONAL));
        assertEquals(ClojureLineScanner.STRING, string.nextState());
        assertSpans("\" [x]", string.nextState(), span("\"", ClojureTokenRole.STRING),
                span(" ", WHITESPACE), span("[", OPEN), span("x", SYMBOL), span("]", CLOSE));
        assertEquals("X [x]", new String(ClojureLineScanner.mask("\" [x]", string.nextState())));
        assertBoundaries("\" [x]", string.nextState(), STRING, NEUTRAL, NEUTRAL, NEUTRAL, NEUTRAL, NEUTRAL);

        ClojureLineScanner.Result regex = assertSpans("#\"a\\", 0,
                span("#\"a\\", REGEX, PROVISIONAL));
        assertEquals(ClojureLineScanner.REGEX, regex.nextState());
        assertSpans("\" [x]", regex.nextState(), span("\"", REGEX), span(" ", WHITESPACE),
                span("[", OPEN), span("x", SYMBOL), span("]", CLOSE));
        assertBoundaries("\"", regex.nextState(), STRING, NEUTRAL);
    }

    @Test
    public void unclosedContinuationMasksAllContentAndKeepsOnlyItsLiteralBit() {
        String text = "([;\\";
        assertEquals(ClojureLineScanner.STRING, assertSpans(text, ClojureLineScanner.STRING,
                span(text, ClojureTokenRole.STRING, PROVISIONAL)).nextState());
        assertEquals(ClojureLineScanner.REGEX, assertSpans(text, ClojureLineScanner.REGEX,
                span(text, REGEX, PROVISIONAL)).nextState());
        assertEquals("XXXX", new String(ClojureLineScanner.mask(text, ClojureLineScanner.REGEX)));
        assertBoundaries(text, ClojureLineScanner.STRING, STRING, STRING, STRING, STRING, STRING);
        assertBoundaries(text, ClojureLineScanner.REGEX, STRING, STRING, STRING, STRING, STRING);
    }

    @Test
    public void explicitEnteringEscapeConsumesTheFirstQuoteOnlyOnce() {
        String text = "\"x\" ()";
        int flags = ClojureLineScanner.STRING | ClojureLineScanner.ESCAPED | 0x100;
        assertEquals(0, assertSpans(text, flags,
                span("\"x\"", ClojureTokenRole.STRING), span(" ", WHITESPACE),
                span("(", OPEN), span(")", CLOSE)).nextState());
        assertEquals("XXX ()", new String(ClojureLineScanner.mask(text, flags)));
        assertBoundaries(text, flags, STRING, STRING, STRING, NEUTRAL, NEUTRAL, NEUTRAL, NEUTRAL);
        assertEquals(0, assertSpans(text, ClojureLineScanner.REGEX | ClojureLineScanner.ESCAPED,
                span("\"x\"", REGEX), span(" ", WHITESPACE), span("(", OPEN), span(")", CLOSE)).nextState());
        assertSpans("\"x\"", ClojureLineScanner.ESCAPED, span("\"x\"", ClojureTokenRole.STRING));
    }

    @Test
    public void commentsIncludeTheirFirstConsumedCharacterAndResetForTheNextLine() {
        assertSpans("(x); [\"\\]", 0, span("(", OPEN), span("x", SYMBOL), span(")", CLOSE),
                span("; [\"\\]", ClojureTokenRole.COMMENT));
        assertEquals("(x)      ", new String(ClojureLineScanner.mask("(x); [\"\\]", 0)));
        assertBoundaries(";x", 0, NEUTRAL, COMMENT, COMMENT);
        assertSpans("#!x", 0, span("#!x", ClojureTokenRole.COMMENT));
        assertEquals("   ", new String(ClojureLineScanner.mask("#!x", 0)));
        assertBoundaries("#!x", 0, NEUTRAL, COMMENT, COMMENT, COMMENT);
        assertEquals(0, ClojureLineScanner.scan("#!x", 0).nextState());
        assertBoundaries("x", 0, NEUTRAL, NEUTRAL);
    }

    @Test
    public void characterBoundariesRemainDistinctFromAdjacentStringAndCommentBoundaries() {
        String text = "\\\"\"x\";?";
        assertSpans(text, 0, span("\\\"", CHARACTER), span("\"x\"", ClojureTokenRole.STRING),
                span(";?", ClojureTokenRole.COMMENT));
        assertEquals("XXXXX  ", new String(ClojureLineScanner.mask(text, 0)));
        assertBoundaries(text, 0, NEUTRAL, OPAQUE, NEUTRAL, STRING, STRING, NEUTRAL, COMMENT, COMMENT);
    }

    @Test
    public void dispatchPrefixesKeepTheirOwnSpansAndLeaveOpenersSeparate() {
        assertSpans("#_#'#^#?#?@#(#{", 0,
                span("#_", DISCARD), span("#'", VAR_QUOTE), span("#^", METADATA),
                span("#?", READER_CONDITION), span("#?@", READER_CONDITION_SPLICE),
                span("#", ANONYMOUS_FUNCTION), span("(", OPEN), span("#", SET_LITERAL), span("{", OPEN));
        assertSpans("'`~x~@y@z^m", 0,
                span("'", QUOTE), span("`", SYNTAX_QUOTE), span("~", UNQUOTE), span("x", SYMBOL),
                span("~@", UNQUOTE_SPLICING), span("y", SYMBOL), span("@", DEREF), span("z", SYMBOL),
                span("^", METADATA), span("m", SYMBOL));
    }

    @Test
    public void namespacedMapsAndTagsStopBeforeFollowingDelimiters() {
        assertSpans("#:name{#::alias{#::{#tag[#foo/bar(", 0,
                span("#:name", NAMESPACED_MAP), span("{", OPEN),
                span("#::alias", AUTO_NAMESPACED_MAP), span("{", OPEN),
                span("#::", AUTO_NAMESPACED_MAP), span("{", OPEN),
                span("#tag", TAG), span("[", OPEN), span("#foo/bar", TAG), span("(", OPEN));
        assertSpans("# tag[]", 0, span("# tag", TAG), span("[", OPEN), span("]", CLOSE));
        assertSpans("#:1{", 0, span("#:1", NAMESPACED_MAP, INVALID), span("{", OPEN));
        assertSpans("#:{", 0, span("#:", NAMESPACED_MAP, INVALID), span("{", OPEN));
        assertSpans("#:", 0, span("#:", NAMESPACED_MAP, PROVISIONAL));
        assertSpans("#foo/", 0, span("#foo/", TAG, PROVISIONAL));
    }

    @Test
    public void symbolicNumbersAndMalformedDispatchRetainLexicalBoundaries() {
        assertSpans("##Inf ##-Inf ##NaN", 0,
                span("##Inf", NUMBER), span(" ", WHITESPACE), span("##-Inf", NUMBER),
                span(" ", WHITESPACE), span("##NaN", NUMBER));
        assertSpans("##I", 0, span("##I", ClojureTokenRole.INVALID, PROVISIONAL));
        assertSpans("##wat]", 0, span("##wat", ClojureTokenRole.INVALID, INVALID), span("]", CLOSE));
        assertSpans("#", 0, span("#", ClojureTokenRole.INVALID, PROVISIONAL));
    }

    @Test
    public void atomsUseSharedClassificationWithoutFunctionAncestry() {
        assertSpans("a'b a#b a%b a/b :k ::n/k true false nil 1 -2.5 1/2 % %& %12 %0", 0,
                span("a'b", SYMBOL), span(" ", WHITESPACE), span("a#b", SYMBOL),
                span(" ", WHITESPACE), span("a%b", SYMBOL), span(" ", WHITESPACE),
                span("a/b", QUALIFIED_SYMBOL), span(" ", WHITESPACE), span(":k", KEYWORD),
                span(" ", WHITESPACE), span("::n/k", KEYWORD), span(" ", WHITESPACE),
                span("true", BOOLEAN), span(" ", WHITESPACE), span("false", BOOLEAN),
                span(" ", WHITESPACE), span("nil", NIL), span(" ", WHITESPACE),
                span("1", NUMBER), span(" ", WHITESPACE), span("-2.5", NUMBER),
                span(" ", WHITESPACE), span("1/2", NUMBER), span(" ", WHITESPACE),
                span("%", ARG), span(" ", WHITESPACE), span("%&", ARG),
                span(" ", WHITESPACE), span("%12", ARG), span(" ", WHITESPACE), span("%0", SYMBOL));
        assertSpans("1'x 1#tag 1%2", 0,
                span("1", NUMBER), span("'", QUOTE), span("x", SYMBOL), span(" ", WHITESPACE),
                span("1", NUMBER), span("#tag", TAG), span(" ", WHITESPACE), span("1", NUMBER), span("%2", ARG));
        assertSpans("a ,\t b", 0, span("a", SYMBOL), span(" ,\t ", WHITESPACE), span("b", SYMBOL));
        assertBoundaries("a'b#c%d", 0, NEUTRAL, NEUTRAL, NEUTRAL, NEUTRAL, NEUTRAL, NEUTRAL, NEUTRAL, NEUTRAL);
    }

    @Test
    public void invalidAndProvisionalAtomsUseLexiconStates() {
        assertSpans("08", 0, span("08", ClojureTokenRole.INVALID, INVALID));
        assertSpans("1e", 0, span("1e", NUMBER, PROVISIONAL));
        assertSpans("1e]", 0, span("1e", ClojureTokenRole.INVALID, INVALID), span("]", CLOSE));
        assertSpans("foo/", 0, span("foo/", SYMBOL, PROVISIONAL));
        assertSpans(":foo/", 0, span(":foo/", KEYWORD, PROVISIONAL));
        assertSpans(":", 0, span(":", KEYWORD, PROVISIONAL));
        assertSpans("::", 0, span("::", KEYWORD, PROVISIONAL));
    }

    @Test
    public void maskPreservesOffsetsAndOnlyRealDelimiters() {
        String text = "(\"(\" #\"[\" \\) [x]);}";
        assertEquals("(XXX XXXX XX [x])  ", new String(ClojureLineScanner.mask(text, 0)));
        assertEquals(text.length(), ClojureLineScanner.mask(text, 0).length);
        assertEquals("#1#XXX", new String(ClojureLineScanner.mask("#1#\"x\"", 0)));
        assertEquals("# 1XXXX", new String(ClojureLineScanner.mask("# 1#\"x\"", 0)));
    }

    @Test
    public void emptyLinesAndClampedBulkEndpointsKeepEnteringContext() {
        assertEquals(0, assertSpans("", 0).nextState());
        assertEquals(ClojureLineScanner.STRING,
                assertSpans("", ClojureLineScanner.STRING | ClojureLineScanner.ESCAPED).nextState());
        assertEquals(ClojureLineScanner.REGEX,
                assertSpans("", ClojureLineScanner.REGEX | ClojureLineScanner.ESCAPED).nextState());
        assertBoundaries("", 0, NEUTRAL);
        assertBoundaries("", ClojureLineScanner.STRING, STRING);
        assertArrayEquals(new char[0], ClojureLineScanner.mask("", ClojureLineScanner.STRING));
        assertArrayEquals(new LexicalContext[] {NEUTRAL}, ClojureLineScanner.contexts("\"x\"", 0, -1));
        assertArrayEquals(new LexicalContext[] {NEUTRAL, STRING, STRING, NEUTRAL},
                ClojureLineScanner.contexts("\"x\"", 0, 100));
    }
}
