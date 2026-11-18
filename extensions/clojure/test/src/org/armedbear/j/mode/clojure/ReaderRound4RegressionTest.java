/*
 * ReaderRound4RegressionTest.java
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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Behavior regressions for the round-4 reader review. Expectations
 * follow the Clojure 1.12.5 reader; PROVISIONAL at end of input is the
 * editor's append-repairable policy, and static reader-conditional
 * branch validation is a deliberate editor difference.
 */
public class ReaderRound4RegressionTest {

    private static ClojureToken at(ClojureIndex ix, int offset) {
        ClojureToken t = ix.tokenStartingAt(offset);
        assertNotNull(t, "no token starts at " + offset);
        return t;
    }

    private static ClojureForm formOpenedAt(ClojureIndex ix, int offset) {
        for (ClojureForm f : ix.forms())
            if (f.open() != null && f.open().start() == offset)
                return f;
        throw new AssertionError("no form opens at " + offset);
    }

    /** Tokens tile the source exactly: contiguous, from 0 to the end. */
    private static void assertTiles(ClojureIndex ix) {
        int expected = 0;
        for (ClojureToken t : ix.tokens()) {
            assertEquals(expected, t.start(), "gap or overlap before " + t);
            assertTrue(t.end() > t.start(), "empty token " + t);
            expected = t.end();
        }
        assertEquals(ix.length(), expected, "tokens stop short of the end");
    }

    private static void assertOperand(ClojureToken t, ClojureToken.OperandKind kind, int start, int end) {
        assertEquals(kind, t.operandKind(), t + " operand kind");
        assertEquals(start, t.operandStart(), t + " operand start");
        assertEquals(end, t.operandEnd(), t + " operand end");
    }

    // ---- 1. chain finalization: never joined, linear ---------------------

    @Test
    public void unclosedNestedDescriptorsKeepEveryPendingCaret() {
        int n = 500;
        String src = "^{".repeat(n);
        ClojureIndex ix = ClojureReader.parse(src);
        assertTiles(ix);
        for (int k = 0; k < n; ++k) {
            ClojureToken caret = at(ix, 2 * k);
            assertEquals(ClojureTokenRole.METADATA, caret.role());
            assertEquals(ClojureTokenState.PROVISIONAL, caret.state(), "caret " + k);
            assertEquals(2 * k + 1, caret.descriptorStart(), "caret " + k);
            assertEquals(src.length(), caret.descriptorEnd(), "caret " + k);
            assertFalse(caret.hasTarget(), "caret " + k);
        }
        assertFalse(ix.isInputComplete());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void unclosedNestedDescriptorsFinalizeInLinearWork() {
        long n = ClojureReader.parse("^{".repeat(2000)).operationCount();
        long twoN = ClojureReader.parse("^{".repeat(4000)).operationCount();
        assertTrue(twoN <= n * 5 / 2, "ops(2N)=" + twoN + " vs ops(N)=" + n + " is superlinear");
        assertTrue(twoN >= n * 3 / 2, "ops(2N)=" + twoN + " vs ops(N)=" + n + " misses counted work");
    }

    @Test
    public void unclosedDiscardedFramesFinalizeInLinearWork() {
        long n = ClojureReader.parse("'#_(".repeat(2000)).operationCount();
        long twoN = ClojureReader.parse("'#_(".repeat(4000)).operationCount();
        assertTrue(twoN <= n * 5 / 2, "ops(2N)=" + twoN + " vs ops(N)=" + n + " is superlinear");
        assertTrue(twoN >= n * 3 / 2, "ops(2N)=" + twoN + " vs ops(N)=" + n + " misses counted work");
    }

    @Test
    public void unclosedDiscardedFramesLeaveEachQuoteAwaiting() {
        int n = 50;
        String src = "'#_(".repeat(n);
        ClojureIndex ix = ClojureReader.parse(src);
        assertTiles(ix);
        for (int k = 0; k < n; ++k) {
            ClojureToken quote = at(ix, 4 * k);
            ClojureToken discard = at(ix, 4 * k + 1);
            assertEquals(ClojureTokenState.PROVISIONAL, quote.state(), "quote " + k);
            // Never linked across frames to a prefix inside the discard.
            assertOperand(quote, ClojureToken.OperandKind.NONE, -1, -1);
            assertOperand(discard, ClojureToken.OperandKind.FORM, 4 * k + 3, src.length());
        }
        assertFalse(ix.isInputComplete());
    }

    @Test
    public void unclosedDescriptorChainsDangleWithinTheirOwnFrames() {
        // '^{:a ^{  —  the quote still links to its own caret.
        ClojureIndex ix = ClojureReader.parse("'^{:a ^{");
        ClojureToken quote = at(ix, 0);
        ClojureToken outer = at(ix, 1);
        ClojureToken inner = at(ix, 6);
        assertEquals(ClojureTokenState.PROVISIONAL, quote.state());
        assertOperand(quote, ClojureToken.OperandKind.TOKEN, 1, 2);
        assertEquals(ClojureTokenState.PROVISIONAL, outer.state());
        assertEquals(2, outer.descriptorStart());
        assertEquals(8, outer.descriptorEnd());
        assertEquals(ClojureTokenState.PROVISIONAL, inner.state());
        assertEquals(7, inner.descriptorStart());
        assertEquals(8, inner.descriptorEnd());
        assertFalse(ix.isInputComplete());
    }

    // ---- 2. discarded data never satisfies a prefix ---------------------

    @Test
    public void metadataSkipsDiscardToItsTarget() {
        ClojureIndex ix = ClojureReader.parse("^:private #_x y");
        ClojureToken caret = at(ix, 0);
        ClojureToken discard = at(ix, 10);
        ClojureToken x = at(ix, 12);
        ClojureToken y = at(ix, 14);
        assertEquals(ClojureTokenState.COMPLETE, caret.state());
        assertEquals(1, caret.descriptorStart());
        assertEquals(9, caret.descriptorEnd());
        assertEquals(14, caret.targetStart());
        assertEquals(15, caret.targetEnd());
        assertOperand(caret, ClojureToken.OperandKind.TOKEN, 14, 15);
        assertOperand(discard, ClojureToken.OperandKind.TOKEN, 12, 13);
        assertEquals(List.of(discard), x.prefixes());
        assertEquals(List.of(caret), y.prefixes());
        assertTrue(x.isDiscarded());
        assertFalse(y.isDiscarded());
        assertTrue(ix.isInputComplete());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void singleOperandPrefixesSkipDiscardToTheNextValue() {
        String[][] cases = {
            {"'#_x y", "QUOTE"},
            {"@#_x y", "DEREF"},
            {"`#_x y", "SYNTAX_QUOTE"},
            {"#'#_x y", "VAR_QUOTE"},
        };
        for (String[] c : cases) {
            String src = c[0];
            ClojureIndex ix = ClojureReader.parse(src);
            ClojureToken prefix = at(ix, 0);
            ClojureToken discard = ix.tokens().get(1);
            ClojureToken x = ix.tokens().get(2);
            ClojureToken y = at(ix, src.length() - 1);
            assertEquals(ClojureTokenRole.valueOf(c[1]), prefix.role(), src);
            assertEquals(ClojureTokenRole.DISCARD, discard.role(), src);
            assertEquals(ClojureTokenState.COMPLETE, prefix.state(), src);
            assertOperand(prefix, ClojureToken.OperandKind.TOKEN, src.length() - 1, src.length());
            assertOperand(discard, ClojureToken.OperandKind.TOKEN, x.start(), x.end());
            assertEquals(List.of(prefix), y.prefixes(), src);
            assertEquals(List.of(discard), x.prefixes(), src);
            assertFalse(y.isDiscarded(), src);
            assertFalse(prefix.isDiscarded(), src);
            assertFalse(ix.hasErrors(), src);
        }
    }

    @Test
    public void tagSkipsDiscardToTheNextValue() {
        ClojureIndex ix = ClojureReader.parse("#foo #_x y");
        ClojureToken tag = at(ix, 0);
        assertEquals(ClojureTokenRole.TAG, tag.role());
        assertOperand(tag, ClojureToken.OperandKind.TOKEN, 9, 10);
        assertEquals(List.of(tag), at(ix, 9).prefixes());
        assertTrue(at(ix, 7).isDiscarded());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void quoteSkipsDiscardedFormToTheNextForm() {
        ClojureIndex ix = ClojureReader.parse("'#_(a) (b)");
        ClojureToken quote = at(ix, 0);
        ClojureToken discard = at(ix, 1);
        ClojureForm a = formOpenedAt(ix, 3);
        ClojureForm b = formOpenedAt(ix, 7);
        assertOperand(discard, ClojureToken.OperandKind.FORM, 3, 6);
        assertOperand(quote, ClojureToken.OperandKind.FORM, 7, 10);
        assertEquals(List.of(discard), a.prefixes());
        assertEquals(1, a.start(), "the discarded form starts at its own discard");
        assertTrue(a.isDiscarded());
        assertEquals(List.of(quote), b.prefixes());
        assertEquals(0, b.start());
        assertFalse(b.isDiscarded());
        assertEquals(List.of(b), ix.topLevelForms());
    }

    @Test
    public void nestedDiscardsDiscardTwoValues() {
        ClojureIndex ix = ClojureReader.parse("#_#_a b c");
        ClojureToken outer = at(ix, 0);
        ClojureToken inner = at(ix, 2);
        assertOperand(inner, ClojureToken.OperandKind.TOKEN, 4, 5);
        assertOperand(outer, ClojureToken.OperandKind.TOKEN, 6, 7);
        assertTrue(at(ix, 4).isDiscarded());
        assertTrue(at(ix, 6).isDiscarded());
        assertFalse(at(ix, 8).isDiscarded());
        assertTrue(at(ix, 8).prefixes().isEmpty());
        assertTrue(ix.isInputComplete());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void discardedDescriptorCandidateIsSkipped() {
        ClojureIndex ix = ClojureReader.parse("^#_:a :b x");
        ClojureToken caret = at(ix, 0);
        assertEquals(6, caret.descriptorStart());
        assertEquals(8, caret.descriptorEnd());
        assertEquals(9, caret.targetStart());
        assertEquals(10, caret.targetEnd());
        assertTrue(at(ix, 3).isDiscarded());
        assertFalse(at(ix, 6).isDiscarded());
        assertEquals(List.of(caret), at(ix, 9).prefixes());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void discardedDescriptorFormIsSkipped() {
        ClojureIndex ix = ClojureReader.parse("^#_{:a 1} {:b 2} x");
        ClojureToken caret = at(ix, 0);
        assertEquals(10, caret.descriptorStart());
        assertEquals(16, caret.descriptorEnd());
        assertEquals(17, caret.targetStart());
        assertEquals(18, caret.targetEnd());
        assertTrue(formOpenedAt(ix, 3).isDiscarded());
        assertTrue(formOpenedAt(ix, 10).isMetadataDescriptor());
        assertFalse(formOpenedAt(ix, 10).isDiscarded());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void metadataTargetSkipsBothNestedDiscards() {
        ClojureIndex ix = ClojureReader.parse("^:a #_#_x y z");
        ClojureToken caret = at(ix, 0);
        assertEquals(12, caret.targetStart());
        assertEquals(13, caret.targetEnd());
        assertTrue(at(ix, 8).isDiscarded());
        assertTrue(at(ix, 10).isDiscarded());
        assertFalse(at(ix, 12).isDiscarded());
        assertEquals(ClojureTokenState.COMPLETE, caret.state());
    }

    @Test
    public void metadataBeforeDiscardAtEndOfInputIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("^:m #_");
        ClojureToken caret = at(ix, 0);
        assertEquals(ClojureTokenState.PROVISIONAL, caret.state());
        assertEquals(1, caret.descriptorStart());
        assertEquals(3, caret.descriptorEnd());
        assertFalse(caret.hasTarget());
        assertEquals(ClojureTokenState.PROVISIONAL, at(ix, 4).state());
        assertFalse(ix.isInputComplete());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void metadataBeforeDiscardAtCloserIsBoundedInvalid() {
        ClojureIndex ix = ClojureReader.parse("(^:m #_x)");
        ClojureToken caret = at(ix, 1);
        ClojureToken discard = at(ix, 5);
        assertEquals(ClojureTokenState.INVALID, caret.state());
        assertFalse(caret.hasTarget());
        assertEquals(ClojureTokenState.COMPLETE, discard.state());
        assertOperand(discard, ClojureToken.OperandKind.TOKEN, 7, 8);
        assertTrue(ix.isInputComplete());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void quoteBeforeDiscardAtEndOfInputHasNoOperand() {
        ClojureIndex ix = ClojureReader.parse("'#_");
        ClojureToken quote = at(ix, 0);
        assertEquals(ClojureTokenState.PROVISIONAL, quote.state());
        assertOperand(quote, ClojureToken.OperandKind.NONE, -1, -1);
        assertFalse(ix.isInputComplete());
    }

    @Test
    public void readerConditionalRejectsDiscardBeforeItsList() {
        ClojureIndex ix = ClojureReader.parse("#?#_(:clj x) y");
        ClojureToken cond = at(ix, 0);
        ClojureToken y = at(ix, 13);
        assertEquals(ClojureTokenRole.READER_CONDITION, cond.role());
        assertEquals(ClojureTokenState.INVALID, cond.state());
        assertOperand(cond, ClojureToken.OperandKind.NONE, -1, -1);
        assertTrue(formOpenedAt(ix, 4).isDiscarded());
        assertTrue(y.prefixes().isEmpty(), "y is recovered independently");
        assertFalse(y.isDiscarded());
        assertTrue(ix.isInputComplete());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void readerConditionalNeedsAListAfterWhitespaceOnly() {
        ClojureIndex bad = ClojureReader.parse("#?x");
        assertEquals(ClojureTokenState.INVALID, at(bad, 0).state());
        assertOperand(at(bad, 0), ClojureToken.OperandKind.NONE, -1, -1);
        assertTrue(at(bad, 2).prefixes().isEmpty());
        ClojureIndex spliceBad = ClojureReader.parse("[#?@[1] 2]");
        assertEquals(ClojureTokenState.INVALID, at(spliceBad, 1).state());
        assertTrue(formOpenedAt(spliceBad, 4).prefixes().isEmpty());
        assertTrue(ClojureReader.parse("#? ;c\n(:clj 1)").hasErrors());
        assertTrue(ClojureReader.parse("'#?x").hasErrors());
        assertEquals(ClojureTokenState.INVALID, at(ClojureReader.parse("'#?x"), 0).state(),
                "the invalid dispatch terminates the waiting chain");
        ClojureIndex spaced = ClojureReader.parse("#? (:clj 1)");
        assertFalse(spaced.hasErrors());
        assertOperand(at(spaced, 0), ClojureToken.OperandKind.FORM, 3, 11);
        assertFalse(ClojureReader.parse("[#?@ (:clj [1])]").hasErrors());
        for (String eof : List.of("#?", "#? ", "[#?@", "[#?@ ")) {
            ClojureIndex ix = ClojureReader.parse(eof);
            assertFalse(ix.isInputComplete(), eof);
            assertFalse(ix.hasErrors(), eof);
        }
    }

    // ---- 3. truncated unicode string escape ------------------------------

    @Test
    public void truncatedUnicodeStringEscapeOwnsTheRestOfTheSource() {
        for (String src : List.of("\"\\u00", "\"a\\u0", "\"\\u", "\"\\u00e")) {
            ClojureIndex ix = ClojureReader.parse(src);
            assertEquals(1, ix.tokens().size(), src);
            ClojureToken s = ix.tokens().get(0);
            assertEquals(ClojureTokenRole.STRING, s.role(), src);
            assertEquals(ClojureTokenState.PROVISIONAL, s.state(), src);
            assertEquals(src.length(), s.end(), src);
            assertFalse(ix.isInputComplete(), src);
        }
        ClojureIndex after = ClojureReader.parse("x \"\\u0");
        assertEquals(3, after.tokens().size());
        assertEquals(6, at(after, 2).end());
        ClojureIndex bounded = ClojureReader.parse("\"\\u12\" x");
        assertEquals(ClojureTokenState.INVALID, at(bounded, 0).state());
        assertEquals(6, at(bounded, 0).end());
        assertEquals(ClojureTokenRole.SYMBOL, at(bounded, 7).role());
    }

    // ---- 4. numbers --------------------------------------------------------

    @Test
    public void appendRepairableNumberTailsAreProvisionalOnlyAtEndOfInput() {
        for (String s : List.of("1e", "1e+", "1e-", "1.5e", "1.e+", "0x", "-0x", "0X",
                "2r", "36r", "+2R", "1/", "-1/", "+1/")) {
            ClojureIndex eof = ClojureReader.parse(s);
            assertEquals(ClojureTokenRole.NUMBER, at(eof, 0).role(), s);
            assertEquals(ClojureTokenState.PROVISIONAL, at(eof, 0).state(), s);
            assertFalse(eof.isInputComplete(), s);
            assertFalse(eof.hasErrors(), s);
            ClojureIndex bounded = ClojureReader.parse("(" + s + ")");
            assertEquals(ClojureTokenRole.INVALID, at(bounded, 1).role(), s);
            assertEquals(ClojureTokenState.INVALID, at(bounded, 1).state(), s);
            assertEquals(1 + s.length(), at(bounded, 1).end(), s);
            assertTrue(bounded.hasErrors(), s);
            assertTrue(bounded.isInputComplete(), s);
        }
    }

    @Test
    public void impossibleNumbersAreInvalidEvenAtEndOfInput() {
        for (String s : List.of("08", "-08", "37r", "0r", "1/0", "1e5N", "08N")) {
            ClojureIndex ix = ClojureReader.parse(s);
            assertEquals(ClojureTokenState.INVALID, at(ix, 0).state(), s);
            assertTrue(ix.isInputComplete(), s);
            assertTrue(ix.hasErrors(), s);
        }
    }

    @Test
    public void dotLedTokensAreSymbols() {
        for (String s : List.of(".5", "-.5", "+.5")) {
            ClojureIndex ix = ClojureReader.parse(s);
            assertEquals(ClojureTokenRole.SYMBOL, at(ix, 0).role(), s);
            assertEquals(ClojureTokenState.COMPLETE, at(ix, 0).state(), s);
            assertFalse(ix.hasErrors(), s);
        }
    }

    // ---- 5. character literals ----------------------------------------------

    @Test
    public void bareUAndOAreOneLetterCharacters() {
        for (String src : List.of("\\u", "\\o", "\\u x", "[\\o]", "(\\u)", "\\u;c")) {
            ClojureIndex ix = ClojureReader.parse(src);
            ClojureToken c = ix.tokenAt(src.indexOf('\\'));
            assertEquals(ClojureTokenRole.CHARACTER, c.role(), src);
            assertEquals(ClojureTokenState.COMPLETE, c.state(), src);
            assertEquals(2, c.end() - c.start(), src);
            assertFalse(ix.hasErrors(), src);
        }
    }

    @Test
    public void unicodeCharactersRejectSurrogatesAndBadLengths() {
        for (String ok : List.of("\\u0041", "\\uD7FF", "\\uE000", "\\uffff")) {
            ClojureIndex ix = ClojureReader.parse(ok);
            assertEquals(ClojureTokenState.COMPLETE, at(ix, 0).state(), ok);
        }
        for (String bad : List.of("\\uD800", "\\uDBFF", "\\uDC00", "\\uDFFF", "\\u12345",
                "\\ux", "\\u00g", "\\uD800 x")) {
            ClojureIndex ix = ClojureReader.parse(bad);
            assertEquals(ClojureTokenRole.CHARACTER, at(ix, 0).role(), bad);
            assertEquals(ClojureTokenState.INVALID, at(ix, 0).state(), bad);
            assertTrue(ix.isInputComplete(), bad);
        }
        for (String partial : List.of("\\u0", "\\u00", "\\u00e")) {
            assertEquals(ClojureTokenState.PROVISIONAL,
                    at(ClojureReader.parse(partial), 0).state(), partial);
            ClojureIndex bounded = ClojureReader.parse(partial + ")");
            assertEquals(ClojureTokenState.INVALID, at(bounded, 0).state(), partial);
            assertEquals(partial.length(), at(bounded, 0).end(), partial);
        }
    }

    @Test
    public void octalCharactersTakeOneToThreeDigitsUpTo0377() {
        for (String ok : List.of("\\o0", "\\o7", "\\o77", "\\o377", "\\o000", "\\o7 x")) {
            ClojureIndex ix = ClojureReader.parse(ok);
            assertEquals(ClojureTokenState.COMPLETE, at(ix, 0).state(), ok);
            assertTrue(ix.isInputComplete(), ok);
        }
        for (String bad : List.of("\\o400", "\\o8", "\\o9", "\\o1234", "\\o0000", "\\o78")) {
            ClojureIndex ix = ClojureReader.parse(bad);
            assertEquals(ClojureTokenState.INVALID, at(ix, 0).state(), bad);
            assertEquals(bad.length(), at(ix, 0).end(), bad);
            assertTrue(ix.isInputComplete(), bad);
        }
    }

    // ---- 6. regexes ----------------------------------------------------------

    @Test
    public void completeRegexIsValidatedByPatternCompile() {
        for (String bad : List.of("#\"a\\qb\"", "#\"[\"", "#\"(\"", "#\"a{2,1}\"")) {
            ClojureIndex ix = ClojureReader.parse(bad);
            ClojureToken r = at(ix, 0);
            assertEquals(ClojureTokenRole.REGEX, r.role(), bad);
            assertEquals(ClojureTokenState.INVALID, r.state(), bad);
            assertEquals(bad.length(), r.end(), bad);
            assertTrue(ix.isInputComplete(), bad);
        }
        for (String ok : List.of("#\"\\d\"", "#\"a\\\"b\"", "#\"\\[\"", "#\"\\p{L}+\"")) {
            ClojureIndex ix = ClojureReader.parse(ok);
            assertEquals(ClojureTokenState.COMPLETE, at(ix, 0).state(), ok);
            assertFalse(ix.hasErrors(), ok);
        }
        // Unterminated: still typing, never compiled.
        ClojureIndex open = ClojureReader.parse("#\"[\\q");
        assertEquals(ClojureTokenState.PROVISIONAL, at(open, 0).state());
        assertFalse(open.hasErrors());
    }

    // ---- 7. namespaced maps ---------------------------------------------------

    @Test
    public void namespacedMapNamespaceMustBeAnUnqualifiedSymbol() {
        for (String bad : List.of("#:foo/bar{}", "#:1{}", "#:nil{}", "#:a:{}", "#::foo/bar{}",
                "#::1{}", "#:'a{}")) {
            ClojureIndex ix = ClojureReader.parse(bad);
            ClojureToken ns = at(ix, 0);
            assertEquals(ClojureTokenState.INVALID, ns.state(), bad);
            assertEquals(bad.length() - 2, ns.end(), bad);
            // The map is still its operand: nothing later is stolen.
            assertOperand(ns, ClojureToken.OperandKind.FORM, bad.length() - 2, bad.length());
            assertTrue(ix.hasErrors(), bad);
        }
        for (String ok : List.of("#:a.b{}", "#:foo {}", "#::{}", "#:: {}", "#::alias{:a 1}",
                "#:/{}", "#:foo#{}")) {
            ClojureIndex ix = ClojureReader.parse(ok);
            assertEquals(ClojureTokenState.COMPLETE, at(ix, 0).state(), ok);
            assertFalse(ix.hasErrors(), ok);
        }
        // The alias is preserved as written, never resolved.
        ClojureIndex alias = ClojureReader.parse("#::str{:a 1}");
        assertEquals(ClojureTokenRole.AUTO_NAMESPACED_MAP, at(alias, 0).role());
        assertEquals("#::str", at(alias, 0).text());
    }

    // ---- 8. symbols, keywords, tags --------------------------------------------

    @Test
    public void validSymbolSpellings() {
        String[][] cases = {
            {"/", "SYMBOL"}, {"clojure.core//", "QUALIFIED_SYMBOL"}, {"a//b", "QUALIFIED_SYMBOL"},
            {"foo/bar/baz", "QUALIFIED_SYMBOL"}, {"foo/:bar", "QUALIFIED_SYMBOL"},
            {"a:b", "SYMBOL"}, {"a/1", "QUALIFIED_SYMBOL"}, {"nil/x", "QUALIFIED_SYMBOL"},
            {"%foo", "SYMBOL"}, {"%0", "SYMBOL"},
        };
        for (String[] c : cases) {
            ClojureIndex ix = ClojureReader.parse(c[0]);
            assertEquals(ClojureTokenRole.valueOf(c[1]), at(ix, 0).role(), c[0]);
            assertEquals(ClojureTokenState.COMPLETE, at(ix, 0).state(), c[0]);
            assertFalse(ix.hasErrors(), c[0]);
        }
    }

    @Test
    public void invalidSymbolSpellings() {
        for (String s : List.of("/foo", "foo/", "a/1b", "a/10", "foo:/bar", "foo:", "a::b", "//")) {
            ClojureIndex ix = ClojureReader.parse(s + " x");
            assertEquals(ClojureTokenRole.INVALID, at(ix, 0).role(), s);
            assertEquals(ClojureTokenState.INVALID, at(ix, 0).state(), s);
            assertEquals(s.length(), at(ix, 0).end(), s);
            assertTrue(ix.isInputComplete(), s);
        }
        // Only a namespace awaiting its name is repairable at end of input.
        ClojureIndex eof = ClojureReader.parse("foo/");
        assertEquals(ClojureTokenRole.SYMBOL, at(eof, 0).role());
        assertEquals(ClojureTokenState.PROVISIONAL, at(eof, 0).state());
        assertFalse(eof.isInputComplete());
        for (String s : List.of("/foo", "foo:", "a::b", "a/1b", "foo:/")) {
            assertEquals(ClojureTokenState.INVALID, at(ClojureReader.parse(s), 0).state(), s);
        }
    }

    @Test
    public void keywordSpellings() {
        for (String ok : List.of(":1", ":1a", ":a/b/c", "::foo", "::alias/name", ":a:b", ":foo/:bar")) {
            ClojureIndex ix = ClojureReader.parse(ok + " x");
            assertEquals(ClojureTokenRole.KEYWORD, at(ix, 0).role(), ok);
            assertEquals(ClojureTokenState.COMPLETE, at(ix, 0).state(), ok);
            assertFalse(ix.hasErrors(), ok);
        }
        for (String bad : List.of(":/foo", ":foo/", ":foo:", ":a/1", ":a::b", ":", "::", ":::a")) {
            ClojureIndex ix = ClojureReader.parse(bad + " x");
            assertEquals(ClojureTokenRole.KEYWORD, at(ix, 0).role(), bad);
            assertEquals(ClojureTokenState.INVALID, at(ix, 0).state(), bad);
            assertEquals(bad.length(), at(ix, 0).end(), bad);
            assertTrue(ix.isInputComplete(), bad);
        }
        for (String eof : List.of(":", "::", ":foo/")) {
            ClojureIndex ix = ClojureReader.parse(eof);
            assertEquals(ClojureTokenState.PROVISIONAL, at(ix, 0).state(), eof);
            assertFalse(ix.isInputComplete(), eof);
        }
        for (String eof : List.of(":/foo", ":foo:", ":a/1")) {
            assertEquals(ClojureTokenState.INVALID, at(ClojureReader.parse(eof), 0).state(), eof);
        }
    }

    @Test
    public void tagSpellings() {
        for (String src : List.of("#-foo 1", "#foo/bar 1", "#a/1 1", "#a:b 1")) {
            ClojureIndex ix = ClojureReader.parse(src);
            ClojureToken tag = at(ix, 0);
            assertEquals(ClojureTokenRole.TAG, tag.role(), src);
            assertEquals(ClojureTokenState.COMPLETE, tag.state(), src);
            assertOperand(tag, ClojureToken.OperandKind.TOKEN, src.length() - 1, src.length());
            assertFalse(ix.hasErrors(), src);
        }
        for (String src : List.of("#foo/ 1", "#foo: 1", "#/foo 1", "#nil 1", "#=foo 1")) {
            ClojureIndex ix = ClojureReader.parse(src);
            ClojureToken bad = at(ix, 0);
            assertEquals(ClojureTokenRole.INVALID, bad.role(), src);
            assertEquals(ClojureTokenState.INVALID, bad.state(), src);
            assertEquals(src.length() - 2, bad.end(), src);
            assertTrue(at(ix, src.length() - 1).prefixes().isEmpty(), src);
            assertTrue(ix.isInputComplete(), src);
        }
        ClojureIndex eof = ClojureReader.parse("#foo/");
        assertEquals(ClojureTokenRole.TAG, at(eof, 0).role());
        assertEquals(ClojureTokenState.PROVISIONAL, at(eof, 0).state());
        assertFalse(eof.isInputComplete());
    }

    @Test
    public void invalidTagDispatchTerminatesThePendingChain() {
        ClojureIndex quoted = ClojureReader.parse("'#foo/ 1");
        assertEquals(ClojureTokenState.INVALID, at(quoted, 0).state());
        assertTrue(at(quoted, 7).prefixes().isEmpty());
        ClojureIndex discarded = ClojureReader.parse("#_#foo: x");
        assertEquals(ClojureTokenState.INVALID, at(discarded, 0).state());
        assertFalse(at(discarded, 8).isDiscarded());
        assertTrue(discarded.isInputComplete());
    }

    // ---- 9. reader conditionals --------------------------------------------------

    @Test
    public void readerConditionalBranchesAreValidatedStatically() {
        for (String ok : List.of("#?()", "#?(:clj 1)", "#?(:clj 1 :cljs 2)", "#?(:clj #_x 1)",
                "#?(#_:a :clj 1)", "#?(:clj #?(:clj 1))", "[#?()]", "[#?@(:clj [1] :cljs [2])]",
                "(quote #?@(:clj [1]))", "#_#?@(:clj [1]) 2", "'#?@(:clj [1])")) {
            ClojureIndex ix = ClojureReader.parse(ok);
            assertFalse(ix.hasErrors(), ok);
            assertTrue(ix.isInputComplete(), ok);
        }
        // Not a keyword feature, odd branch count — including a tail the
        // JVM reader would skip after matching :clj.
        for (String bad : List.of("#?(x)", "#?(:clj)", "#?(:clj 1 x)", "#?(:clj 1 :cljs)", "#?(1 2)",
                "#?('a 1)", "[#?@(:clj)]")) {
            ClojureIndex ix = ClojureReader.parse(bad);
            ClojureToken cond = ix.tokenAt(bad.indexOf('#'));
            assertEquals(ClojureTokenState.INVALID, cond.state(), bad);
            assertTrue(ix.hasErrors(), bad);
            assertTrue(ix.isInputComplete(), bad);
        }
        // Still typing: an unclosed body is not judged for parity.
        ClojureIndex typing = ClojureReader.parse("#?(:clj");
        assertEquals(ClojureTokenState.COMPLETE, at(typing, 0).state());
        assertFalse(typing.hasErrors());
        assertFalse(typing.isInputComplete());
    }

    @Test
    public void bareTopLevelSpliceIsInvalidButKeepsItsList() {
        ClojureIndex ix = ClojureReader.parse("#?@(:clj [1])");
        ClojureToken splice = at(ix, 0);
        assertEquals(ClojureTokenRole.READER_CONDITION_SPLICE, splice.role());
        assertEquals(ClojureTokenState.INVALID, splice.state());
        assertOperand(splice, ClojureToken.OperandKind.FORM, 3, 13);
        assertTrue(ix.hasErrors());
        assertTrue(ix.isInputComplete());
    }

    // ---- 10. anonymous functions -----------------------------------------------

    @Test
    public void nestedAnonymousFunctionIsInvalidEvenDiscarded() {
        String[][] cases = {{"#(#(%))", "2"}, {"#(list #(%))", "7"}, {"#(#_#(%) %)", "4"},
            {"#([#(%)])", "3"}};
        for (String[] c : cases) {
            ClojureIndex ix = ClojureReader.parse(c[0]);
            ClojureToken inner = at(ix, Integer.parseInt(c[1]));
            assertEquals(ClojureTokenRole.ANONYMOUS_FUNCTION, inner.role(), c[0]);
            assertEquals(ClojureTokenState.INVALID, inner.state(), c[0]);
            assertEquals(ClojureTokenState.COMPLETE, at(ix, 0).state(), c[0]);
            assertTrue(ix.hasErrors(), c[0]);
        }
        assertFalse(ClojureReader.parse("(fn [] #_#(%)) #(%) #(%)").hasErrors());
    }

    @Test
    public void argSpellingsInsideAnonymousFunction() {
        assertFalse(ClojureReader.parse("#(vector % %1 %& %12 %2147483647)").hasErrors());
        for (String src : List.of("#(%0)", "#(%foo)", "#(%01)", "#(%&a)", "#(%1a)", "#([%foo])",
                "#(%1 #_%foo)", "#(%2147483648)")) {
            ClojureIndex ix = ClojureReader.parse(src);
            ClojureToken bad = ix.tokenAt(src.lastIndexOf('%'));
            assertEquals(ClojureTokenRole.ARG, bad.role(), src);
            assertEquals(ClojureTokenState.INVALID, bad.state(), src);
            assertTrue(ix.hasErrors(), src);
        }
        ClojureIndex outside = ClojureReader.parse("%foo %0 %1 %&a");
        assertEquals(ClojureTokenRole.SYMBOL, at(outside, 0).role());
        assertEquals(ClojureTokenRole.SYMBOL, at(outside, 5).role());
        assertEquals(ClojureTokenRole.ARG, at(outside, 8).role());
        assertEquals(ClojureTokenRole.SYMBOL, at(outside, 11).role());
        assertEquals(3, at(outside, 11).end() - 11, "%&a is one token");
        assertFalse(outside.hasErrors());
    }

    // ---- 11. combinations: tiling, spans and recovery ---------------------------

    @Test
    public void combinedSourceTilesAndRecovers() {
        String src = "(ns a) ^:private #_x '#_(b) z #?#_(:clj y) w \"\\u0\" #:1{} #foo/ 1 "
                + "\\o400 #\"[\" :a/1 #(#(%)) [#?@(:clj [1])] (ok)";
        ClojureIndex ix = ClojureReader.parse(src);
        assertTiles(ix);
        assertEquals(src.length(), ix.charsConsumed());
        assertTrue(ix.hasErrors());
        assertTrue(ix.isInputComplete());
        // ^:private and the quote skip both discarded values and land on z.
        ClojureToken caret = at(ix, 7);
        ClojureToken quote = at(ix, src.indexOf('\''));
        ClojureToken z = at(ix, src.indexOf(" z ") + 1);
        assertEquals(ClojureTokenState.COMPLETE, caret.state());
        assertEquals(ClojureTokenState.COMPLETE, quote.state());
        assertEquals(quote.start(), caret.targetStart());
        assertEquals(z.end(), caret.targetEnd());
        assertOperand(quote, ClojureToken.OperandKind.TOKEN, z.start(), z.end());
        assertEquals(List.of(caret, quote), z.prefixes());
        // The bad conditional dispatch leaves w independent.
        assertEquals(ClojureTokenState.INVALID, at(ix, src.indexOf("#?#_")).state());
        ClojureToken w = at(ix, src.indexOf(" w ") + 1);
        assertTrue(w.prefixes().isEmpty());
        assertFalse(w.isDiscarded());
        // Every bounded error is located and the trailing form recovers.
        assertEquals(ClojureTokenState.INVALID, at(ix, src.indexOf('"')).state());
        assertEquals(ClojureTokenState.INVALID, at(ix, src.indexOf("#:1")).state());
        assertEquals(ClojureTokenRole.INVALID, at(ix, src.indexOf("#foo/")).role());
        assertTrue(at(ix, src.indexOf("#foo/") + 6).prefixes().isEmpty());
        assertEquals(ClojureTokenState.INVALID, at(ix, src.indexOf("\\o400")).state());
        assertEquals(ClojureTokenState.INVALID, at(ix, src.indexOf("#\"[")).state());
        assertEquals(ClojureTokenState.INVALID, at(ix, src.indexOf(":a/1")).state());
        assertEquals(ClojureTokenState.INVALID, at(ix, src.indexOf("#(#(") + 2).state());
        assertEquals(ClojureTokenState.COMPLETE, at(ix, src.indexOf("#?@")).state());
        ClojureForm ok = ix.formAfter(src.lastIndexOf('('));
        assertNotNull(ok);
        assertEquals(src.lastIndexOf('('), ok.start());
        assertTrue(ok.prefixes().isEmpty());
        assertTrue(ok.isComplete());
    }
}
