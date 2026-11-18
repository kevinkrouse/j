/*
 * ReaderRound5RegressionTest.java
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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Behavior regressions for the round-5 reader review. Expectations
 * follow the Clojure 1.12.5 reader; PROVISIONAL at end of input is the
 * editor's append-repairable policy, and static reader-conditional
 * branch validation is a deliberate editor difference.
 */
public class ReaderRound5RegressionTest {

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

    private static void assertTiles(ClojureIndex ix) {
        int expected = 0;
        for (ClojureToken t : ix.tokens()) {
            assertEquals(expected, t.start(), "gap or overlap before " + t);
            assertTrue(t.end() > t.start(), "empty token " + t);
            expected = t.end();
        }
        assertEquals(ix.length(), expected, "tokens stop short of the end");
    }

    private static void assertValid(String src) {
        ClojureIndex ix = ClojureReader.parse(src);
        assertTiles(ix);
        assertFalse(ix.hasErrors(), src);
        assertTrue(ix.isInputComplete(), src);
    }

    private static void assertBoundedError(String src) {
        ClojureIndex ix = ClojureReader.parse(src);
        assertTiles(ix);
        assertTrue(ix.hasErrors(), src);
        assertTrue(ix.isInputComplete(), src);
    }

    // ---- 1. character literals take the character after the backslash ----

    @Test
    public void escapedQuoteDoesNotSwallowTheNextForm() {
        String src = "(= c \\\") (defn f [])";
        ClojureIndex ix = ClojureReader.parse(src);
        assertTiles(ix);
        ClojureToken quote = at(ix, 5);
        assertEquals(ClojureTokenRole.CHARACTER, quote.role());
        assertEquals(ClojureTokenState.COMPLETE, quote.state());
        assertEquals(7, quote.end());
        assertEquals(2, ix.topLevelForms().size());
        assertTrue(ix.topLevelForms().get(0).isComplete());
        assertTrue(ix.topLevelForms().get(1).isComplete());
        assertFalse(ix.hasErrors());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void escapedSemicolonKeepsTheRestOfTheLine() {
        String src = "(str \\; x)";
        ClojureIndex ix = ClojureReader.parse(src);
        assertEquals(ClojureTokenRole.CHARACTER, at(ix, 5).role());
        assertEquals(7, at(ix, 5).end());
        assertEquals(ClojureTokenRole.SYMBOL, at(ix, 8).role());
        assertTrue(ix.topLevelForms().get(0).isComplete());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void escapedSpaceAndCommaAreCharacters() {
        String src = "[\\ \\,]";
        ClojureIndex ix = ClojureReader.parse(src);
        for (int offset : new int[]{1, 3}) {
            ClojureToken c = at(ix, offset);
            assertEquals(ClojureTokenRole.CHARACTER, c.role(), "at " + offset);
            assertEquals(ClojureTokenState.COMPLETE, c.state(), "at " + offset);
            assertEquals(offset + 2, c.end(), "at " + offset);
        }
        assertFalse(ix.hasErrors());
    }

    @Test
    public void escapedSpaceExtendsThroughTheTokenRun() {
        // "Unsupported character: \ x" in the reference reader.
        ClojureIndex ix = ClojureReader.parse("\\ x");
        assertEquals(ClojureTokenState.INVALID, at(ix, 0).state());
        assertEquals(3, at(ix, 0).end());
        assertTrue(ix.isInputComplete());
    }

    // ---- 2. one terminating-character predicate --------------------------

    @Test
    public void terminatingMacrosEndSymbolsAndKeywords() {
        for (String src : List.of("[a@b]", "[:a@b]")) {
            ClojureIndex ix = ClojureReader.parse(src);
            assertEquals(ClojureTokenRole.DEREF, at(ix, src.indexOf('@')).role(), src);
            ClojureToken b = at(ix, src.indexOf('b'));
            assertEquals(List.of(at(ix, src.indexOf('@'))), b.prefixes(), src);
            assertFalse(ix.hasErrors(), src);
        }
        // `^` ends `a`, then the closer bounds the metadata: Unmatched delimiter.
        ClojureIndex caret = ClojureReader.parse("[a^b]");
        assertEquals(2, at(caret, 1).end());
        assertEquals(ClojureTokenRole.METADATA, at(caret, 2).role());
        assertEquals(ClojureTokenState.INVALID, at(caret, 2).state());
        assertTrue(caret.hasErrors());
        assertTrue(caret.isInputComplete());
        // Non-terminating macros continue a symbol.
        for (String src : List.of("[a'b]", "[a#b]", "[a%b]", "[:a'b]")) {
            ClojureIndex ix = ClojureReader.parse(src);
            assertEquals(src.length() - 1, at(ix, 1).end(), src);
            assertFalse(ix.hasErrors(), src);
        }
    }

    @Test
    public void argStopsAtTerminatingMacro() {
        String src = "#(%@x)";
        ClojureIndex ix = ClojureReader.parse(src);
        assertEquals(ClojureTokenRole.ARG, at(ix, 2).role());
        assertEquals(3, at(ix, 2).end());
        assertEquals(ClojureTokenRole.DEREF, at(ix, 3).role());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void numbersAlsoStopAtNonTerminatingMacros() {
        ClojureIndex ix = ClojureReader.parse("[1'x]");
        assertEquals(ClojureTokenRole.NUMBER, at(ix, 1).role());
        assertEquals(2, at(ix, 1).end());
        assertEquals(ClojureTokenRole.QUOTE, at(ix, 2).role());
        assertEquals(List.of(at(ix, 2)), at(ix, 3).prefixes());
        assertFalse(ix.hasErrors());
        ClojureIndex pct = ClojureReader.parse("[1%x]");
        assertEquals(2, at(pct, 1).end());
        assertEquals(ClojureTokenRole.SYMBOL, at(pct, 2).role());
        assertFalse(pct.hasErrors());
        // `#x` is a tag, which the closer then bounds.
        ClojureIndex hash = ClojureReader.parse("[1#x]");
        assertEquals(2, at(hash, 1).end());
        assertEquals(ClojureTokenState.INVALID, at(hash, 2).state());
        assertTrue(hash.hasErrors());
    }

    @Test
    public void characterLiteralIsFirstCharacterPlusTerminatingRun() {
        for (String src : List.of("[\\a1]", "[\\(a]", "[\\.x]", "[\\a'x]", "[\\@x]", "[\\,x]")) {
            ClojureIndex ix = ClojureReader.parse(src);
            ClojureToken c = at(ix, 1);
            assertEquals(ClojureTokenRole.CHARACTER, c.role(), src);
            assertEquals(ClojureTokenState.INVALID, c.state(), src);
            assertEquals(src.length() - 1, c.end(), src);
            assertTrue(ix.isInputComplete(), src);
        }
        for (String src : List.of("[\\newline@x]", "[\\u0041@x]", "[\\a@x]", "[\\o3@x]")) {
            ClojureIndex ix = ClojureReader.parse(src);
            int deref = src.indexOf('@');
            assertEquals(ClojureTokenState.COMPLETE, at(ix, 1).state(), src);
            assertEquals(deref, at(ix, 1).end(), src);
            assertEquals(ClojureTokenRole.DEREF, at(ix, deref).role(), src);
            assertFalse(ix.hasErrors(), src);
        }
        // A short escape bounded by a terminating macro is not repairable.
        assertBoundedError("\\u004@x");
    }

    // ---- 3. discarded subtrees are still read --------------------------

    @Test
    public void discardedMapsAndConditionalsAreStillValidated() {
        for (String src : List.of("#_{:a}", "#_#?(:clj)", "#_#?(x 1)", "#_#:a{:b 1 :c}"))
            assertBoundedError(src);
        assertTrue(formOpenedAt(ClojureReader.parse("#_{:a}"), 2).isOddMapEntries());
        // A value directly under #_ is still not an entry.
        assertValid("{:a 1 #_x :b 2}");
        assertValid("#_{:a 1 #_:b}");
    }

    // ---- 4. #?@ makes the receiving frame's arity unknown ---------------

    @Test
    public void spliceInMapOrConditionalSkipsParity() {
        String src = "{:a 1 #?@(:clj [:b 2] :cljs [:c 3])}";
        assertValid(src);
        assertFalse(formOpenedAt(ClojureReader.parse(src), 0).isOddMapEntries());
        assertValid("{#?@(:clj [:a]) 1}");
        assertValid("#?(:clj 1 #?@(:clj [:cljs]) 2)");
    }

    // ---- 5. a descriptor reached through a prefix -------------------------

    @Test
    public void decoratedDescriptorFormIsADescriptor() {
        String src = "^^:a {:b 1} x";
        ClojureIndex ix = ClojureReader.parse(src);
        ClojureToken outer = at(ix, 0);
        ClojureToken inner = at(ix, 1);
        assertEquals(1, outer.descriptorStart());
        assertEquals(11, outer.descriptorEnd());
        assertEquals(12, outer.targetStart());
        assertEquals(5, inner.targetStart());
        assertEquals(11, inner.targetEnd());
        ClojureForm map = formOpenedAt(ix, 5);
        assertEquals(1, map.start());
        assertEquals(List.of(inner), map.prefixes());
        assertTrue(map.isMetadataDescriptor());
        assertTrue(ix.topLevelForms().isEmpty());
        assertNull(ix.formAfter(0));
        assertNull(ix.formBefore(src.length()));
        assertEquals(List.of(outer), at(ix, 12).prefixes());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void decoratedDescriptorInsideArgVectorIsADescriptor() {
        String src = "(defn f [^^:x {:tag String} a])";
        ClojureIndex ix = ClojureReader.parse(src);
        ClojureForm map = formOpenedAt(ix, src.indexOf('{'));
        assertTrue(map.isMetadataDescriptor());
        assertEquals(1, ix.topLevelForms().size());
        assertNull(ix.formAfter(src.indexOf('^')));
        ClojureForm vector = formOpenedAt(ix, src.indexOf('['));
        assertEquals(vector, ix.formBefore(src.length() - 1));
        assertFalse(ix.hasErrors());
    }

    // ---- 6. value kinds through prefixes ------------------------------------

    @Test
    public void namespacedMapIsAMapDescriptor() {
        assertValid("^#:a{:b 1} x");
        assertValid("^#::{:b 1} x");
    }

    @Test
    public void readerConditionalPassesDescriptorTargetAndFeatureChecks() {
        for (String src : List.of("(defn f [^#?(:clj String :cljs js/String) x])", "^#?(:clj :k) y",
                "^#?(:clj ^:m x) y", "^:m #?(:clj x)", "#?(#?(:clj :clj) 1)"))
            assertValid(src);
        ClojureIndex ix = ClojureReader.parse("^#?(:clj :k) y");
        assertTrue(formOpenedAt(ix, 3).isMetadataDescriptor());
        assertEquals(List.of(at(ix, 0)), at(ix, 13).prefixes());
    }

    // ---- 7. #! comments and #^ metadata --------------------------------------

    @Test
    public void shebangIsALineComment() {
        String src = "#!/usr/bin/env bb\n(println 1)";
        ClojureIndex ix = ClojureReader.parse(src);
        assertEquals(ClojureTokenRole.COMMENT, at(ix, 0).role());
        assertEquals(17, at(ix, 0).end());
        assertEquals(1, ix.topLevelForms().size());
        assertTrue(ix.topLevelForms().get(0).prefixes().isEmpty());
        assertFalse(ix.hasErrors());
        // Trivia to pending prefixes, like `;`.
        ClojureIndex quoted = ClojureReader.parse("'#!c\nx");
        assertEquals(List.of(at(quoted, 0)), at(quoted, 5).prefixes());
        assertFalse(quoted.hasErrors());
    }

    @Test
    public void legacyHashCaretIsMetadata() {
        String src = "#^String x";
        ClojureIndex ix = ClojureReader.parse(src);
        ClojureToken caret = at(ix, 0);
        assertEquals(ClojureTokenRole.METADATA, caret.role());
        assertEquals(2, caret.end());
        assertEquals(2, caret.descriptorStart());
        assertEquals(8, caret.descriptorEnd());
        assertEquals(9, caret.targetStart());
        assertEquals(List.of(caret), at(ix, 9).prefixes());
        assertFalse(ix.hasErrors());
    }

    // ---- 8. namespaced maps need `{` after whitespace only -------------------

    @Test
    public void namespacedMapRequiresBraceAfterWhitespace() {
        for (String src : List.of("#:a #_x {:b 1}", "#:a ^:m {:b 1}", "#:a ;c\n{:b 1}", "#::a #_x {}")) {
            ClojureIndex ix = ClojureReader.parse(src);
            assertEquals(ClojureTokenState.INVALID, at(ix, 0).state(), src);
            assertTrue(ix.isInputComplete(), src);
            // The map after the dead prefix stays independent.
            assertFalse(formOpenedAt(ix, src.indexOf('{')).prefixes().contains(at(ix, 0)), src);
        }
        assertValid("#:a {:b 1}");
        assertValid("#:a\n{:b 1}");
        ClojureIndex typing = ClojureReader.parse("#:a ");
        assertFalse(typing.isInputComplete());
        assertFalse(typing.hasErrors());
    }

    // ---- 9. a tag after whitespace or a comment -----------------------------

    @Test
    public void tagMayFollowTrivia() {
        ClojureIndex ix = ClojureReader.parse("# x y");
        ClojureToken tag = at(ix, 0);
        assertEquals(ClojureTokenRole.TAG, tag.role());
        assertEquals(ClojureTokenState.COMPLETE, tag.state());
        assertEquals(3, tag.end());
        assertEquals(List.of(tag), at(ix, 4).prefixes());
        assertFalse(ix.hasErrors());
        assertValid("#,x y");
        assertValid("#;c\nx y");
        for (String src : List.of("# x", "#;c\nx", "#;c", "# ")) {
            ClojureIndex eof = ClojureReader.parse(src);
            assertTiles(eof);
            assertFalse(eof.hasErrors(), src);
            assertFalse(eof.isInputComplete(), src);
        }
        for (String src : List.of("#)", "(# )", "# 1 x")) {
            ClojureIndex bad = ClojureReader.parse(src);
            assertEquals(ClojureTokenRole.INVALID, bad.tokenAt(src.indexOf('#')).role(), src);
            assertBoundedError(src);
        }
    }

    // ---- 10. %N must fit an int ------------------------------------------------

    @Test
    public void argNumberMustFitAnInt() {
        ClojureIndex ix = ClojureReader.parse("#(%2147483648)");
        assertEquals(ClojureTokenRole.ARG, at(ix, 2).role());
        assertEquals(ClojureTokenState.INVALID, at(ix, 2).state());
        assertBoundedError("#(%21474836470)");
        assertValid("#(%2147483647)");
    }

    // ---- 11. supplementary characters -------------------------------------------

    @Test
    public void supplementaryCharacterLiteralIsInvalid() {
        ClojureIndex ix = ClojureReader.parse("\\😀");
        assertEquals(ClojureTokenRole.CHARACTER, at(ix, 0).role());
        assertEquals(ClojureTokenState.INVALID, at(ix, 0).state());
        assertEquals(3, at(ix, 0).end());
        assertTrue(ix.isInputComplete());
    }

    // ---- 12. #?@ branch values -------------------------------------------------

    @Test
    public void spliceBranchValuesMustBeListOrVector() {
        for (String src : List.of("[#?@(:clj 1)]", "[#?@(:clj {:a 1})]", "[#?@(:clj x)]", "[#?@(:clj #{1})]")) {
            ClojureIndex ix = ClojureReader.parse(src);
            assertEquals(ClojureTokenState.INVALID, at(ix, 1).state(), src);
            assertBoundedError(src);
        }
        for (String src : List.of("[#?@(:clj [1])]", "[#?@(:clj (1))]", "[#?@(:clj '(1))]",
                "[#?@(:clj #?(:clj [1]))]"))
            assertValid(src);
    }

    // ---- 13. long tokens count their characters -----------------------------

    @Test
    public void longSingleTokenScalesInOperations() {
        for (String unit : List.of("a", "1")) {
            long n = ClojureReader.parse(unit.repeat(20000)).operationCount();
            long twoN = ClojureReader.parse(unit.repeat(40000)).operationCount();
            assertTrue(twoN >= n * 3 / 2, "ops(2N)=" + twoN + " vs ops(N)=" + n + " misses counted work");
            assertTrue(twoN <= n * 5 / 2, "ops(2N)=" + twoN + " vs ops(N)=" + n + " is superlinear");
        }
        long n = ClojureReader.parse("\"" + "a".repeat(20000) + "\"").operationCount();
        long twoN = ClojureReader.parse("\"" + "a".repeat(40000) + "\"").operationCount();
        assertTrue(twoN >= n * 3 / 2, "ops(2N)=" + twoN + " vs ops(N)=" + n + " misses counted work");
    }
}
