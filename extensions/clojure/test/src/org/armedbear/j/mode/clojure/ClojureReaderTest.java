/*
 * ClojureReaderTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */

package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The tolerant reader's token and form recognition: exact UTF-16
 * offsets, roles, completeness, prefix chains, discards and the query
 * API. Malformed and incomplete input is ordinary data here.
 */
public class ClojureReaderTest {

    /** The non-trivia tokens, so a test can name them by position. */
    private static List<ClojureToken> code(ClojureIndex ix) {
        List<ClojureToken> out = new ArrayList<>();
        for (ClojureToken t : ix.tokens())
            if (!t.isTrivia())
                out.add(t);
        return out;
    }

    private static void assertToken(ClojureToken t, ClojureTokenRole role,
            int start, int end, String text) {
        assertEquals(role, t.role(), "role of [" + t.text() + "]");
        assertEquals(start, t.start(), "start of [" + text + "]");
        assertEquals(end, t.end(), "end of [" + text + "]");
        assertEquals(text, t.text(), "text");
    }

    // ---- whitespace and comments --------------------------------------

    @Test
    public void commasAreWhitespace() {
        ClojureIndex ix = ClojureReader.parse("(a , b)");
        // The space-comma-space run is one whitespace token: commas are
        // whitespace and consecutive whitespace merges.
        List<ClojureToken> ts = ix.tokens();
        assertEquals(ClojureTokenRole.OPEN, ts.get(0).role());
        assertEquals(ClojureTokenRole.SYMBOL, ts.get(1).role());
        assertEquals(ClojureTokenRole.WHITESPACE, ts.get(2).role());
        assertEquals(2, ts.get(2).start());
        assertEquals(5, ts.get(2).end(), "the ' , ' run is one whitespace token");
        assertEquals(ClojureTokenRole.SYMBOL, ts.get(3).role());
        assertEquals(ClojureTokenRole.CLOSE, ts.get(4).role());
    }

    @Test
    public void lineCommentRunsToLineEnd() {
        ClojureIndex ix = ClojureReader.parse("; hi\n(a)");
        assertToken(ix.tokens().get(0), ClojureTokenRole.COMMENT, 0, 4, "; hi");
        assertEquals(ClojureTokenRole.WHITESPACE, ix.tokens().get(1).role());
        assertEquals(ClojureTokenRole.OPEN, ix.tokens().get(2).role());
    }

    @Test
    public void tokensTileTheSourceWithNoGaps() {
        ClojureIndex ix = ClojureReader.parse("(a , b) ; c\n[1]");
        int prev = 0;
        for (ClojureToken t : ix.tokens()) {
            assertEquals(prev, t.start(), "gap before " + t);
            prev = t.end();
        }
        assertEquals(ix.length(), prev, "tokens must end at the source length");
    }

    // ---- delimiters ----------------------------------------------------

    @Test
    public void listVectorMapSetForms() {
        ClojureIndex ix = ClojureReader.parse("(a) [b] {:c 1} #{1 2}");
        List<ClojureForm> top = ix.topLevelForms();
        assertEquals(4, top.size());
        assertEquals('(', top.get(0).delimiter());
        assertEquals('[', top.get(1).delimiter());
        assertEquals('{', top.get(2).delimiter());
        assertEquals('{', top.get(3).delimiter());
        assertTrue(top.get(3).isSetLiteral(), "#{...} is a set");
        assertFalse(top.get(2).isSetLiteral(), "{...} is a map");
    }

    @Test
    public void delimitersInsideStringsAndCommentsAreNotStructural() {
        ClojureIndex ix = ClojureReader.parse("\"( [ {\" ; ) ] }");
        // Only the string and the comment; no forms at all.
        assertEquals(0, ix.topLevelForms().size());
        assertEquals(ClojureTokenRole.STRING, ix.tokens().get(0).role());
        assertEquals(ClojureTokenRole.COMMENT, ix.tokens().get(2).role());
    }

    // ---- strings and regexes ------------------------------------------

    @Test
    public void stringWithEscapesAndMultilineContent() {
        ClojureIndex ix = ClojureReader.parse("\"a\\\"b\"\n\"multi\nline\"");
        List<ClojureToken> ts = code(ix);
        assertToken(ts.get(0), ClojureTokenRole.STRING, 0, 6, "\"a\\\"b\"");
        assertEquals(ClojureTokenState.COMPLETE, ts.get(0).state());
        assertToken(ts.get(1), ClojureTokenRole.STRING, 7, 19, "\"multi\nline\"");
        assertEquals(ClojureTokenState.COMPLETE, ts.get(1).state());
    }

    @Test
    public void regexLiteralSpansTheHash() {
        ClojureIndex ix = ClojureReader.parse("#\"re\\gx\"");
        ClojureToken t = code(ix).get(0);
        assertEquals(ClojureTokenRole.REGEX, t.role());
        assertEquals(0, t.start());
        assertEquals(8, t.end());
        assertEquals("#\"re\\gx\"", t.text());
    }

    @Test
    public void unterminatedStringIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("\"oops");
        ClojureToken t = code(ix).get(0);
        assertEquals(ClojureTokenRole.STRING, t.role());
        assertEquals(ClojureTokenState.PROVISIONAL, t.state());
        assertFalse(ix.isInputComplete());
    }

    @Test
    public void trailingEscapeInStringIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("\"abc\\");
        ClojureToken t = code(ix).get(0);
        assertEquals(ClojureTokenRole.STRING, t.role());
        assertEquals(ClojureTokenState.PROVISIONAL, t.state());
    }

    // ---- symbols, keywords, constants ---------------------------------

    @Test
    public void symbolRoles() {
        ClojureIndex ix = ClojureReader.parse("sym ns/sym :kw :ns/kw ::kw ::ns/kw nil true false 42");
        List<ClojureToken> ts = code(ix);
        assertEquals(ClojureTokenRole.SYMBOL, ts.get(0).role());
        assertEquals(ClojureTokenRole.QUALIFIED_SYMBOL, ts.get(1).role());
        assertEquals(ClojureTokenRole.KEYWORD, ts.get(2).role());
        assertEquals(ClojureTokenRole.KEYWORD, ts.get(3).role());
        assertEquals(ClojureTokenRole.KEYWORD, ts.get(4).role());
        assertEquals(ClojureTokenRole.KEYWORD, ts.get(5).role());
        assertEquals(ClojureTokenRole.NIL, ts.get(6).role());
        assertEquals(ClojureTokenRole.BOOLEAN, ts.get(7).role());
        assertEquals(ClojureTokenRole.BOOLEAN, ts.get(8).role());
        assertEquals(ClojureTokenRole.NUMBER, ts.get(9).role());
    }

    @Test
    public void keywordOffsetsForAllForms() {
        ClojureIndex ix = ClojureReader.parse(":a ::b :ns/c ::ns/d");
        List<ClojureToken> ts = code(ix);
        assertEquals(2, ts.get(0).end() - ts.get(0).start());
        assertEquals(3, ts.get(1).end() - ts.get(1).start());
        assertEquals(5, ts.get(2).end() - ts.get(2).start());
        assertEquals(6, ts.get(3).end() - ts.get(3).start());
    }

    @Test
    public void numericForms() {
        ClojureIndex ix = ClojureReader.parse("42 -7 +5 3.14 1/2 1e10 -1.5E-3");
        for (ClojureToken t : code(ix))
            assertEquals(ClojureTokenRole.NUMBER, t.role(), "number [" + t.text() + "]");
    }

    // ---- anonymous-function arguments ---------------------------------

    @Test
    public void percentArguments() {
        ClojureIndex ix = ClojureReader.parse("% %& %1 %42 %999999");
        List<ClojureToken> ts = code(ix);
        for (ClojureToken t : ts)
            assertEquals(ClojureTokenRole.ARG, t.role(), "arg [" + t.text() + "]");
        assertEquals("%", ts.get(0).text());
        assertEquals("%&", ts.get(1).text());
        assertEquals("%42", ts.get(3).text());
        assertEquals("%999999", ts.get(4).text(), "any %N that fits an int");
    }

    @Test
    public void percentFollowedBySymbolCharsIsASymbol() {
        ClojureIndex ix = ClojureReader.parse("%foo");
        assertEquals(ClojureTokenRole.SYMBOL, code(ix).get(0).role());
    }

    // ---- character literals -------------------------------------------

    @Test
    public void completeCharacterLiterals() {
        ClojureIndex ix = ClojureReader.parse("\\a \\newline \\u00e9 \\o101");
        List<ClojureToken> ts = code(ix);
        assertEquals(4, ts.size());
        for (ClojureToken t : ts) {
            assertEquals(ClojureTokenRole.CHARACTER, t.role());
            assertEquals(ClojureTokenState.COMPLETE, t.state(), "complete [" + t.text() + "]");
        }
        assertEquals("\\newline", ts.get(1).text());
        assertEquals("\\u00e9", ts.get(2).text());
        assertEquals("\\o101", ts.get(3).text());
    }

    @Test
    public void delimiterCharacterLiteralsAreComplete() {
        // \\( \) \[ \{ \\\: own their delimiter character; the pairing
        // spec depends on this.
        ClojureIndex ix = ClojureReader.parse("\\( \\) \\[ \\{ \\:");
        for (ClojureToken t : code(ix)) {
            assertEquals(ClojureTokenRole.CHARACTER, t.role());
            assertEquals(ClojureTokenState.COMPLETE, t.state(), "complete [" + t.text() + "]");
        }
    }

    @Test
    public void incompleteCharAtBoundaryIsInvalidAndStopsAtBoundary() {
        // Every prefix of \newline that is not itself a complete
        // single-character literal, and a short unicode literal: stopped
        // by whitespace, the token can never complete, so it is INVALID
        // (bounded) and never swallows the following whitespace or
        // delimiter. (`\n`, `\\u` and `\o` are complete one-letter
        // literals and `\o1`, `\o10` complete octal ones, so they are not
        // in this list.)
        String[] prefixes = {"\\ne", "\\new", "\\newl", "\\newli",
                "\\newlin", "\\u0", "\\u00", "\\u00e"};
        for (String p : prefixes) {
            String src = p + " x";
            ClojureIndex ix = ClojureReader.parse(src);
            ClojureToken t = ix.tokens().get(0);
            assertEquals(ClojureTokenRole.CHARACTER, t.role(), p);
            assertEquals(ClojureTokenState.INVALID, t.state(),
                    p + " stopped by whitespace is bounded-invalid");
            assertEquals(p.length(), t.end(), "span stops at the boundary for [" + p + "]");
            // The next token is the whitespace, not swallowed into the char.
            assertEquals(ClojureTokenRole.WHITESPACE, ix.tokens().get(1).role(), p);
        }
    }

    @Test
    public void backslashTakesTheWhitespaceAfterIt() {
        // A backslash takes the next character whatever it is, then the
        // token run: `\ ` is a space, and `\ x` is the one bad literal
        // " x" (the JVM reader's "Unsupported character: \ x").
        ClojureIndex space = ClojureReader.parse("\\ ");
        assertEquals(ClojureTokenState.COMPLETE, space.tokens().get(0).state());
        assertEquals(2, space.tokens().get(0).end());
        assertFalse(space.hasErrors());
        ClojureIndex ix = ClojureReader.parse("\\ x");
        ClojureToken t = ix.tokens().get(0);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(3, t.end());
        assertEquals(1, ix.tokens().size());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void incompleteCharAtEndOfInputIsProvisional() {
        // The same partial tokens, but with the source ending in them:
        // the rest may still arrive, so PROVISIONAL, not invalid.
        String[] prefixes = {"\\", "\\ne", "\\new", "\\newl", "\\newli",
                "\\newlin", "\\u0", "\\u00", "\\u00e"};
        for (String p : prefixes) {
            ClojureIndex ix = ClojureReader.parse(p);
            ClojureToken t = ix.tokens().get(0);
            assertEquals(ClojureTokenRole.CHARACTER, t.role(), p);
            assertEquals(ClojureTokenState.PROVISIONAL, t.state(),
                    p + " at end of input awaits completion");
            assertEquals(p.length(), t.end(), p);
            assertFalse(ix.isInputComplete(), p);
        }
    }

    @Test
    public void incompleteCharBeforeDelimiterDoesNotSwallowIt() {
        ClojureIndex ix = ClojureReader.parse("\\ne)");
        assertEquals(ClojureTokenRole.CHARACTER, ix.tokens().get(0).role());
        assertEquals(3, ix.tokens().get(0).end(), "\\ne stops before the )");
        assertEquals(ClojureTokenRole.CLOSE, ix.tokens().get(1).role());
    }

    @Test
    public void invalidCharacterValueIsLocatedSeparately() {
        // \neq is not a name or a prefix of one: INVALID, but the span is
        // still located exactly.
        ClojureIndex ix = ClojureReader.parse("\\neq x");
        ClojureToken t = ix.tokens().get(0);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(4, t.end(), "the bad value's span is located");
        assertTrue(ix.hasErrors());
    }

    @Test
    public void unicodeEscapeWithBadDigitIsInvalidButLocated() {
        ClojureIndex ix = ClojureReader.parse("\\u00g x");
        ClojureToken t = ix.tokens().get(0);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(5, t.end(), "the bad digit is inside the located span");
    }

    // ---- prefixes and chains ------------------------------------------

    @Test
    public void simplePrefixOperand() {
        ClojureIndex ix = ClojureReader.parse("'foo");
        ClojureToken q = ix.tokens().get(0);
        assertEquals(ClojureTokenRole.QUOTE, q.role());
        assertTrue(q.isPrefix());
        assertEquals(ClojureToken.OperandKind.TOKEN, q.operandKind());
        assertEquals(1, q.operandStart());
        assertEquals(4, q.operandEnd());
        ClojureToken foo = ix.tokens().get(1);
        assertEquals(1, foo.prefixes().size());
        assertSame(q, foo.prefixes().get(0));
    }

    @Test
    public void chainedPrefixesAreStructural() {
        // #_ 'foo : the discard wraps the quote wraps the symbol.
        ClojureIndex ix = ClojureReader.parse("#_'foo");
        ClojureToken discard = ix.tokens().get(0);
        ClojureToken quote = ix.tokens().get(1);
        ClojureToken foo = ix.tokens().get(2);
        assertEquals(ClojureTokenRole.DISCARD, discard.role());
        assertEquals(ClojureTokenRole.QUOTE, quote.role());
        // The outer prefix's operand spans the inner prefix plus the value.
        assertEquals(2, discard.operandStart());
        assertEquals(6, discard.operandEnd());
        // The inner prefix's operand is the value.
        assertEquals(3, quote.operandStart());
        assertEquals(6, quote.operandEnd());
        // The value lists the whole chain, outermost first.
        assertEquals(2, foo.prefixes().size());
        assertSame(discard, foo.prefixes().get(0));
        assertSame(quote, foo.prefixes().get(1));
        // Everything in the chain is discarded.
        assertTrue(discard.isDiscarded());
        assertTrue(quote.isDiscarded());
        assertTrue(foo.isDiscarded());
    }

    /**
     * One row of the named-prefix behavioral table: the source, the
     * expected role of the prefix token, the expected token state, the
     * expected operand kind, and the expected operand span. The table
     * asserts behavior, not just that the source was consumed.
     */
    private record PrefixCase(String src, ClojureTokenRole role,
            ClojureTokenState state, ClojureToken.OperandKind operandKind,
            int operandStart, int operandEnd) {
    }

    private static PrefixCase pc(String src, ClojureTokenRole role,
            ClojureTokenState state, ClojureToken.OperandKind kind, int s, int e) {
        return new PrefixCase(src, role, state, kind, s, e);
    }

    @Test
    public void allNamedPrefixesRecognized() {
        // Every prefix named in the plan's Phase 1 list, pinned by
        // behavior: role, token state, operand kind and operand span.
        // A prefix's operand is the value it decorates; the span is
        // exact, and the state says whether the construct is finished.
        List<PrefixCase> cases = List.of(
                pc("'x", ClojureTokenRole.QUOTE, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.TOKEN, 1, 2),
                pc("`x", ClojureTokenRole.SYNTAX_QUOTE, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.TOKEN, 1, 2),
                pc("~x", ClojureTokenRole.UNQUOTE, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.TOKEN, 1, 2),
                pc("~@x", ClojureTokenRole.UNQUOTE_SPLICING, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.TOKEN, 2, 3),
                pc("@x", ClojureTokenRole.DEREF, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.TOKEN, 1, 2),
                pc("^x", ClojureTokenRole.METADATA, ClojureTokenState.PROVISIONAL,
                        ClojureToken.OperandKind.NONE, -1, -1),
                pc("#'x", ClojureTokenRole.VAR_QUOTE, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.TOKEN, 2, 3),
                pc("#_x", ClojureTokenRole.DISCARD, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.TOKEN, 2, 3),
                pc("#(x)", ClojureTokenRole.ANONYMOUS_FUNCTION, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.FORM, 1, 4),
                pc("#{x}", ClojureTokenRole.SET_LITERAL, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.FORM, 1, 4),
                pc("#\"x\"", ClojureTokenRole.REGEX, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.NONE, -1, -1),
                pc("#js x", ClojureTokenRole.TAG, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.TOKEN, 4, 5),
                pc("#?(:a 1)", ClojureTokenRole.READER_CONDITION, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.FORM, 2, 8),
                // A bare top-level splice has nothing to splice into:
                // INVALID, but it still owns its list.
                pc("#?@(:a [1])", ClojureTokenRole.READER_CONDITION_SPLICE, ClojureTokenState.INVALID,
                        ClojureToken.OperandKind.FORM, 3, 11),
                pc("#:ns{:a 1}", ClojureTokenRole.NAMESPACED_MAP, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.FORM, 4, 10),
                pc("#::{:a 1}", ClojureTokenRole.AUTO_NAMESPACED_MAP, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.FORM, 3, 9),
                pc("#::al{:a 1}", ClojureTokenRole.AUTO_NAMESPACED_MAP, ClojureTokenState.COMPLETE,
                        ClojureToken.OperandKind.FORM, 5, 11));
        for (PrefixCase c : cases) {
            ClojureIndex ix = ClojureReader.parse(c.src());
            ClojureToken t = ix.tokens().get(0);
            assertEquals(c.role(), t.role(), c.src() + " role");
            assertEquals(c.state(), t.state(), c.src() + " state");
            assertEquals(c.operandKind(), t.operandKind(), c.src() + " operand kind");
            assertEquals(c.operandStart(), t.operandStart(), c.src() + " operand start");
            assertEquals(c.operandEnd(), t.operandEnd(), c.src() + " operand end");
            assertEquals(c.src().length(), ix.charsConsumed(), c.src() + " consumed");
        }
        // The symbolic numerics are values, not prefixes: no operand.
        for (String s : List.of("##Inf", "##-Inf", "##NaN")) {
            ClojureIndex ix = ClojureReader.parse(s);
            ClojureToken t = ix.tokens().get(0);
            assertEquals(ClojureTokenRole.NUMBER, t.role(), s);
            assertEquals(ClojureTokenState.COMPLETE, t.state(), s);
            assertEquals(ClojureToken.OperandKind.NONE, t.operandKind(), s);
            assertEquals(s.length(), ix.charsConsumed(), s);
        }
    }

    @Test
    public void symbolicNumericsAreNumbers() {
        ClojureIndex ix = ClojureReader.parse("##Inf ##-Inf ##NaN");
        for (ClojureToken t : code(ix))
            assertEquals(ClojureTokenRole.NUMBER, t.role(), "[" + t.text() + "]");
    }

    @Test
    public void anonymousFunctionFormIsMarked() {
        ClojureIndex ix = ClojureReader.parse("#(%)");
        ClojureForm f = ix.topLevelForms().get(0);
        assertTrue(f.isAnonymousFunction());
        assertEquals('(', f.delimiter());
    }

    @Test
    public void namespacedMapFormsAreMarked() {
        ClojureIndex ix = ClojureReader.parse("#:ns{:a 1} #::{:a 1} #::al{:a 1}");
        List<ClojureForm> top = ix.topLevelForms();
        assertEquals(3, top.size());
        for (ClojureForm f : top)
            assertEquals('{', f.delimiter());
        // The prefix roles distinguish the three kinds.
        assertEquals(ClojureTokenRole.NAMESPACED_MAP, ix.tokens().get(0).role());
        assertEquals(ClojureTokenRole.AUTO_NAMESPACED_MAP, ix.tokens().get(7).role());
        assertEquals(ClojureTokenRole.AUTO_NAMESPACED_MAP, ix.tokens().get(14).role());
    }

    @Test
    public void readerConditionalBranchesPreservedWithoutEvaluation() {
        ClojureIndex ix = ClojureReader.parse("#?(:clj 1 :else 2)");
        ClojureForm f = ix.topLevelForms().get(0);
        assertEquals('(', f.delimiter());
        assertEquals(ClojureTokenRole.READER_CONDITION, ix.tokens().get(0).role());
        // Both branches are present as child tokens; nothing dropped,
        // nothing evaluated: the test asserts the source text survives.
        List<String> inside = new ArrayList<>();
        for (ClojureToken t : ix.tokens())
            if (t.start() >= f.open().end() && t.end() <= f.close().start() && !t.isTrivia())
                inside.add(t.text());
        assertEquals(List.of(":clj", "1", ":else", "2"), inside);
    }

    @Test
    public void discardFormIsIndexedButNotAMotionTarget() {
        ClojureIndex ix = ClojureReader.parse("(a #_(b c) d)");
        // The discarded form is in the tree; a and d are tokens, not forms.
        ClojureForm outer = ix.topLevelForms().get(0);
        assertEquals(1, outer.children().size(), "the discarded (b c) is the only child form");
        ClojureForm discarded = outer.children().get(0);
        assertTrue(discarded.isDiscarded());
        // formAt still finds it.
        assertNotNull(ix.formAt(7));
        assertTrue(ix.formAt(7).isDiscarded());
        // But it is not a top-level form and not a motion target.
        assertEquals(1, ix.topLevelForms().size());
        assertNull(ix.formAfter(2), "nothing non-discarded starts at/after the discard");
    }

    @Test
    public void discardOfATokenIsNotAMotionTarget() {
        ClojureIndex ix = ClojureReader.parse("(a #_b c)");
        ClojureForm outer = ix.topLevelForms().get(0);
        // a, #_b and c are all tokens; no child forms.
        assertEquals(0, outer.children().size(), "only forms are children");
        // The discarded token is still in the token stream.
        boolean foundDiscardedToken = false;
        for (ClojureToken t : ix.tokens())
            if (t.role() == ClojureTokenRole.SYMBOL && t.text().equals("b"))
                foundDiscardedToken = t.isDiscarded();
        assertTrue(foundDiscardedToken, "#_b is indexed as discarded data");
    }

    // ---- form queries -------------------------------------------------

    @Test
    public void formAtFindsInnermostForm() {
        ClojureIndex ix = ClojureReader.parse("(foo (bar) baz)");
        ClojureForm inner = ix.formAt(6);
        assertNotNull(inner);
        assertEquals(5, inner.start());
        assertEquals(10, inner.end());
        assertEquals('(', inner.delimiter());
        // Its parent is the outer form.
        assertEquals(0, inner.parent().start());
        assertEquals(15, inner.parent().end());
    }

    @Test
    public void formBeforeAndAfter() {
        ClojureIndex ix = ClojureReader.parse("(a) (b) (c)");
        assertEquals(3, ix.formBefore(5).end(), "the (a) form ends at 3");
        assertEquals(8, ix.formAfter(5).start(), "the (c) form starts at 8");
        assertNull(ix.formBefore(0));
        assertNull(ix.formAfter(11));
    }

    @Test
    public void tokenAtBoundarySemantics() {
        ClojureIndex ix = ClojureReader.parse("(ab)");
        // tokenAt returns the token with start <= offset < end.
        assertEquals(ClojureTokenRole.OPEN, ix.tokenAt(0).role());
        assertEquals(ClojureTokenRole.SYMBOL, ix.tokenAt(1).role());
        assertEquals(ClojureTokenRole.CLOSE, ix.tokenAt(3).role());
        assertNull(ix.tokenAt(4), "at the end there is no token");
        // tokenStartingAt / tokenEndingAt are exact.
        assertEquals(ClojureTokenRole.SYMBOL, ix.tokenStartingAt(1).role());
        assertNull(ix.tokenStartingAt(2));
        assertEquals(ClojureTokenRole.SYMBOL, ix.tokenEndingAt(3).role());
        assertNull(ix.tokenEndingAt(2));
    }

    @Test
    public void formContainsOffsetIsHalfOpen() {
        ClojureIndex ix = ClojureReader.parse("(ab)");
        ClojureForm f = ix.formAt(0);
        assertTrue(f.containsOffset(0));
        assertTrue(f.containsOffset(3));
        assertFalse(f.containsOffset(4), "end is exclusive");
    }

    // ---- map parity ----------------------------------------------------

    @Test
    public void oddMapEntriesIsDiagnosed() {
        ClojureIndex ix = ClojureReader.parse("{:a 1 :b}");
        ClojureForm f = ix.topLevelForms().get(0);
        assertTrue(f.isOddMapEntries());
        assertTrue(ix.hasErrors());
        // Still locatable and well-delimited.
        assertEquals(ClojureFormState.COMPLETE, f.state());
    }

    @Test
    public void evenMapIsFine() {
        ClojureIndex ix = ClojureReader.parse("{:a 1 :b 2}");
        assertFalse(ix.topLevelForms().get(0).isOddMapEntries());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void setIgnoresParity() {
        // A set with an odd number of elements is not a parity error.
        ClojureIndex ix = ClojureReader.parse("#{1 2 3}");
        assertFalse(ix.topLevelForms().get(0).isOddMapEntries());
    }

    // ---- source snapshot ----------------------------------------------

    @Test
    public void sourceRevisionIsCarried() {
        ClojureSource src = new ClojureSource("(a)", 42);
        ClojureIndex ix = ClojureReader.parse(src);
        assertSame(src, ix.source());
        assertEquals(42, ix.revision());
        assertEquals(42, ix.formAt(0).source().revision());
    }

    @Test
    public void contentEqualsAvoidsCopy() {
        ClojureSource src = ClojureSource.of("(foo bar)");
        assertTrue(src.contentEquals(1, 4, "foo"));
        assertFalse(src.contentEquals(1, 4, "bar"));
        assertFalse(src.contentEquals(1, 5, "foo"));
    }

    @Test
    public void unicodeOffsetsAreCodeUnits() {
        // A surrogate pair is two UTF-16 code units; offsets count them.
        String emoji = "\uD83D\uDE00"; // 2 code units
        ClojureIndex ix = ClojureReader.parse("(x " + emoji + ")");
        // ( x WS emoji )  ->  1 + 1 + 1 + 2 + 1 = 6
        assertEquals(6, ix.length());
        assertEquals(ClojureTokenRole.CLOSE, ix.tokenAt(5).role());
    }
}
