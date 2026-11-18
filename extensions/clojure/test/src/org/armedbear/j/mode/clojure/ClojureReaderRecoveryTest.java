/*
 * ClojureReaderRecoveryTest.java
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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Malformed and incomplete input is ordinary data: the reader records
 * what is wrong and keeps indexing. A broken form never stops a later
 * form from being found, and the whole index is built in one pass.
 */
public class ClojureReaderRecoveryTest {

    // ---- recovery after mismatches ------------------------------------

    @Test
    public void mismatchedCloserIsErrorAndLaterFormsStillIndex() {
        ClojureIndex ix = ClojureReader.parse("(foo] bar) (baz)");
        // The mismatch is recorded on the inner form.
        ClojureForm bad = ix.formAt(1);
        assertEquals(ClojureFormState.ERROR, bad.state());
        assertTrue(ix.hasErrors());
        // The later form is still there and complete.
        ClojureForm later = ix.formAfter(10);
        assertNotNull(later);
        assertEquals(11, later.start(), "(baz) starts at 11");
        assertTrue(later.isComplete());
        assertEquals("(baz)", later.text());
    }

    @Test
    public void strayCloserAtTopLevelIsIndexedAndParsingContinues() {
        ClojureIndex ix = ClojureReader.parse("abc)def (ghi)");
        assertTrue(ix.hasErrors());
        // The stray closer did not stop the (ghi) form.
        ClojureForm f = ix.formAfter(7);
        assertNotNull(f);
        assertEquals(8, f.start(), "(ghi) starts at 8");
        assertEquals("(ghi)", f.text());
        // The whole source was still consumed.
        assertEquals(13, ix.charsConsumed());
    }

    @Test
    public void unclosedFormsCloseIncompleteAtEndOfInput() {
        ClojureIndex ix = ClojureReader.parse("(foo [bar");
        assertFalse(ix.isInputComplete());
        ClojureForm outer = ix.formAt(1);
        assertEquals(ClojureFormState.INCOMPLETE, outer.state());
        assertEquals(9, outer.end(), "the span runs to the end of input");
        ClojureForm inner = ix.formAt(6);
        assertEquals(ClojureFormState.INCOMPLETE, inner.state());
        assertEquals(9, inner.end());
    }

    @Test
    public void incompleteVectorIsNotSentToAReplAsComplete() {
        // The plan's "an incomplete vector must not be sent to a REPL":
        // the reader reports it incomplete, so callers can refuse.
        ClojureIndex ix = ClojureReader.parse("[1 2 3");
        assertFalse(ix.isInputComplete());
        ClojureForm f = ix.topLevelForms().get(0);
        assertTrue(f.isIncomplete());
        assertFalse(f.isComplete());
    }

    @Test
    public void nestedUnclosedFormsAllCloseIncomplete() {
        ClojureIndex ix = ClojureReader.parse("(a (b (c");
        assertFalse(ix.isInputComplete());
        assertEquals(1, ix.topLevelForms().size(), "one top-level form, incomplete");
        ClojureForm a = ix.formAt(1);
        assertEquals(ClojureFormState.INCOMPLETE, a.state());
        ClojureForm b = ix.formAt(4);
        assertEquals(ClojureFormState.INCOMPLETE, b.state());
        ClojureForm c = ix.formAt(7);
        assertEquals(ClojureFormState.INCOMPLETE, c.state());
    }

    @Test
    public void recoveryAfterUnclosedThenClosed() {
        // An unclosed form followed by a closed one: the closed one is
        // nested inside the unclosed one (the closer matches the inner
        // open), and the outer stays incomplete.
        ClojureIndex ix = ClojureReader.parse("(a (b) ");
        ClojureForm outer = ix.formAt(1);
        assertEquals(ClojureFormState.INCOMPLETE, outer.state());
        ClojureForm inner = ix.formAt(4);
        assertTrue(inner.isComplete());
    }

    // ---- malformed prefixes -------------------------------------------

    @Test
    public void danglingPrefixAtEndIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("'");
        assertFalse(ix.isInputComplete());
        ClojureToken t = ix.tokens().get(0);
        assertEquals(ClojureTokenRole.QUOTE, t.role());
        assertEquals(ClojureTokenState.PROVISIONAL, t.state());
        assertEquals(ClojureToken.OperandKind.NONE, t.operandKind());
    }

    @Test
    public void danglingChainAtEndIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("#_ '");
        assertFalse(ix.isInputComplete());
        // tokens: DISCARD, WHITESPACE, QUOTE — the chain spans the space.
        assertEquals(ClojureTokenState.PROVISIONAL, ix.tokens().get(0).state());
        assertEquals(ClojureTokenRole.WHITESPACE, ix.tokens().get(1).role());
        assertEquals(ClojureTokenState.PROVISIONAL, ix.tokens().get(2).state());
    }

    @Test
    public void prefixBeforeCloserIsInvalidButInputIsComplete() {
        // A prefix whose operand is a closer: the prefix never gets a
        // value. The form still closes; the prefix is an error, but
        // the closer already terminated it, so the input is complete.
        ClojureIndex ix = ClojureReader.parse("(foo ')");
        ClojureToken quote = ix.tokens().get(3);
        assertEquals(ClojureTokenRole.QUOTE, quote.role());
        assertEquals(ClojureTokenState.INVALID, quote.state());
        assertEquals(ClojureToken.OperandKind.NONE, quote.operandKind());
        assertTrue(ix.hasErrors());
        assertTrue(ix.isInputComplete(),
                "a bounded prefix error does not leave the source awaiting input");
        // The form itself still closed correctly.
        assertTrue(ix.formAt(1).isComplete());
    }

    @Test
    public void chainedPrefixesBeforeCloserAreInvalidAndRecover() {
        // (#_ ') (bar)  —  the whole chain dies at the closer; the
        // next form parses clean.
        ClojureIndex ix = ClojureReader.parse("(#_ ') (bar)");
        ClojureToken discard = ix.tokens().get(1);
        ClojureToken quote = ix.tokens().get(3);
        assertEquals(ClojureTokenState.INVALID, discard.state());
        assertEquals(ClojureTokenState.INVALID, quote.state());
        assertTrue(ix.isInputComplete());
        ClojureForm later = ix.formAfter(6);
        assertNotNull(later);
        assertEquals(7, later.start());
        assertEquals("(bar)", later.text());
        assertTrue(later.prefixes().isEmpty(), "the later form is untouched");
    }

    @Test
    public void loneHashAtEndIsProvisional() {
        // Only a `#` at actual end of input can still grow into a
        // dispatch: provisional.
        ClojureIndex ix = ClojureReader.parse("#");
        assertFalse(ix.isInputComplete());
        assertEquals(ClojureTokenRole.INVALID, ix.tokens().get(0).role());
        assertEquals(ClojureTokenState.PROVISIONAL, ix.tokens().get(0).state());
    }

    @Test
    public void loneHashAtBoundaryIsInvalidNotIncomplete() {
        // `#)`, `# )` — a closer already bounds the dispatch, so it can
        // never complete: an error, but the input is not awaiting more.
        for (String s : new String[]{"#)", "# )"}) {
            ClojureIndex ix = ClojureReader.parse(s);
            ClojureToken t = ix.tokens().get(0);
            assertEquals(ClojureTokenRole.INVALID, t.role(), s);
            assertEquals(ClojureTokenState.INVALID, t.state(), s);
            assertTrue(ix.hasErrors(), s);
            assertTrue(ix.isInputComplete(), s + " must not report the source as awaiting input");
        }
    }

    @Test
    public void hashBeforeTriviaReadsTheTagAfterIt() {
        // The JVM reader reads a tag as a form, skipping whitespace and
        // comments: `# x` and `#;c\nx` are tags awaiting their value,
        // and `#;` still awaits its tag.
        for (String s : new String[]{"# x", "#;c\nx"}) {
            ClojureIndex ix = ClojureReader.parse(s);
            ClojureToken t = ix.tokens().get(0);
            assertEquals(ClojureTokenRole.TAG, t.role(), s);
            assertEquals(ClojureTokenState.PROVISIONAL, t.state(), s);
            assertEquals(s.length(), t.end(), s);
            assertFalse(ix.isInputComplete(), s);
        }
        ClojureIndex ix = ClojureReader.parse("#;");
        assertEquals(ClojureTokenState.PROVISIONAL, ix.tokens().get(0).state());
        assertEquals(ClojureTokenRole.COMMENT, ix.tokens().get(1).role());
        assertFalse(ix.isInputComplete());
    }

    @Test
    public void loneHashBeforeCloserRecoversToLaterForm() {
        ClojureIndex ix = ClojureReader.parse("(#) (bar)");
        assertEquals(ClojureTokenState.INVALID, ix.tokens().get(1).state());
        assertTrue(ix.isInputComplete());
        ClojureForm later = ix.formAfter(4);
        assertNotNull(later);
        assertEquals(4, later.start());
        assertEquals("(bar)", later.text());
    }

    @Test
    public void badSymbolicNumericIsInvalidButIndexed() {
        ClojureIndex ix = ClojureReader.parse("##Foo bar");
        assertTrue(ix.hasErrors());
        assertEquals(ClojureTokenRole.INVALID, ix.tokens().get(0).role());
        // The following symbol is still indexed.
        assertEquals(ClojureTokenRole.SYMBOL, ix.tokens().get(2).role());
    }

    @Test
    public void malformedInputNeverThrows() {
        String[] nasty = {
            "(", ")", "[", "]", "{", "}", "'", "`", "~", "~@", "@", "^",
            "#", "#_", "#'", "#?", "#?@", "#:", "#::", "#:", "##", "##-",
            "\\", "\\u", "\\u0", "\\o", "\"", "#\"", "#(", "#{",
            "(]", "{)", "[}", "(((", ")))", "(([]", "'#_", "#_#",
            "\\", "\\\\u", "\\\\o", "#:{}", "#::{}", "#js", "#js ",
            "##I", "##N", "%", "%&", "%1",
        };
        for (String s : nasty) {
            assertDoesNotThrow(() -> ClojureReader.parse(s), "parse(" + s + ") must not throw");
        }
    }

    @Test
    public void everyCharacterOfMalformedInputIsStillTiled() {
        // Even with a mismatch, the token stream covers the whole source.
        ClojureIndex ix = ClojureReader.parse("(a] b) [c} d]");
        int prev = 0;
        for (ClojureToken t : ix.tokens()) {
            assertEquals(prev, t.start(), "gap before " + t);
            prev = t.end();
        }
        assertEquals(ix.length(), prev);
    }

    // ---- linearity ----------------------------------------------------

    @Test
    public void singlePassConsumesEveryCharacterOnce() {
        String src = "(defn foo [a b] {:a a :b b} #_discarded \"string\" \\c)";
        ClojureIndex ix = ClojureReader.parse(src);
        assertEquals(src.length(), ix.charsConsumed(),
                "the parse pass consumed exactly the source length");
        assertEquals(ix.tokens().size(), ix.visitCount(),
                "every token is visited exactly once");
    }

    @Test
    public void largeSourceIsIndexedLinearly() {
        // A large source: a long list of forms. charsConsumed == length
        // is the tiling invariant (the pass covered the input exactly
        // once); the linearity witness is operationCount, which counts
        // real parser work and would grow superlinearly under a rescan.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 2000; ++i)
            sb.append("(defn f").append(i).append(" [x] {:x x})\n");
        String src = sb.toString();
        ClojureIndex ix = ClojureReader.parse(src);
        assertEquals(src.length(), ix.charsConsumed(),
                "consistency: consumed exactly once, no gap or overlap");
        assertEquals(ix.tokens().size(), ix.visitCount());
        assertEquals(2000, ix.topLevelForms().size());
        // Doubling the source must roughly double the work, not quadruple
        // it: a quadratic rescan would blow this bound by ~4x.
        StringBuilder sb2 = new StringBuilder();
        for (int i = 0; i < 4000; ++i)
            sb2.append("(defn f").append(i).append(" [x] {:x x})\n");
        ClojureIndex ix2 = ClojureReader.parse(sb2.toString());
        long n = ix.operationCount();
        long twoN = ix2.operationCount();
        assertTrue(twoN <= 2.5 * n,
                "ops(2N)=" + twoN + " vs ops(N)=" + n + " is superlinear");
    }

    @Test
    public void queriesDoNotRescan() {
        // After the index is built, queries are binary searches: they
        // never change the consumed count or visit count.
        String src = "(a) (b) (c) (d) (e)";
        ClojureIndex ix = ClojureReader.parse(src);
        long consumed = ix.charsConsumed();
        int visits = ix.visitCount();
        for (int off = 0; off < src.length(); ++off) {
            ix.formAt(off);
            ix.tokenAt(off);
            ix.formBefore(off);
            ix.formAfter(off);
        }
        assertEquals(consumed, ix.charsConsumed(), "queries must not rescan the source");
        assertEquals(visits, ix.visitCount(), "queries must not re-visit tokens");
    }

    @Test
    public void deepNestingIsIndexedInOnePass() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 500; ++i)
            sb.append('(');
        sb.append("x");
        for (int i = 0; i < 500; ++i)
            sb.append(')');
        String src = sb.toString();
        ClojureIndex ix = ClojureReader.parse(src);
        assertEquals(src.length(), ix.charsConsumed());
        // The innermost form is found and its parent chain is 500 deep.
        ClojureForm inner = ix.formAt(501);
        assertNotNull(inner);
        int depth = 0;
        for (ClojureForm f = inner; f != null; f = f.parent())
            ++depth;
        assertEquals(501, depth, "500 nested forms plus the root");
    }

    // ---- recovery keeps later forms queryable --------------------------

    @Test
    public void formsAfterARecoverableErrorAreStillFoundByEveryQuery() {
        ClojureIndex ix = ClojureReader.parse("(bad] (good) [also-good]");
        // formAt inside the good forms works.
        assertNotNull(ix.formAt(7));
        assertEquals("(good)", ix.formAt(7).text());
        assertNotNull(ix.formAt(16));
        assertEquals("[also-good]", ix.formAt(16).text());
        // formBefore from inside the last form finds the one before it.
        assertEquals(6, ix.formBefore(22).start(), "(good) ends before offset 22");
        // formAfter from the start finds the first non-discarded form.
        assertEquals(6, ix.formAfter(5).start());
        // The top-level list has all three forms; the error form is not
        // discarded, so it stays a motion target.
        assertEquals(3, ix.topLevelForms().size());
    }
}
