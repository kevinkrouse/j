/*
 * ClojureReaderSemanticsTest.java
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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The reader semantics pinned by the third review round: nested
 * metadata resolution with no lost outer state, the rule that a
 * prefix appears only on the target it actually decorates, linear
 * prefix storage, chain termination on bounded-invalid dispatch,
 * role-specific operand validation, the full numeric grammar, and
 * validated string escapes. Every case is a counterexample from the
 * review or an adjacent EOF/bounded variant of one.
 */
public class ClojureReaderSemanticsTest {

    private static ClojureToken tok(ClojureIndex ix, int i) {
        return ix.tokens().get(i);
    }

    private static List<ClojureToken> code(ClojureIndex ix) {
        return ix.tokens().stream().filter(t -> !t.isTrivia()).toList();
    }

    /** Total stored prefix relationships across every token and form. */
    private static long totalPrefixRelations(ClojureIndex ix) {
        long n = 0;
        for (ClojureToken t : ix.tokens())
            n += t.prefixes().size();
        for (ClojureForm f : ix.forms())
            n += f.prefixes().size();
        return n;
    }

    // ---- req 1: nested metadata resolution, no lost outer state ----

    @Test
    public void doubleCaretMapDescriptorResolvesOuterAndInner() {
        // ^^String {} y — the outer ^ takes the inner construct as
        // its descriptor; the inner ^ takes the map as its
        // descriptor and y as its target. Nothing outer is dropped.
        ClojureIndex ix = ClojureReader.parse("^^String {} y");
        ClojureToken outer = tok(ix, 0);
        ClojureToken inner = tok(ix, 1);
        assertEquals(ClojureTokenRole.METADATA, outer.role());
        assertEquals(ClojureTokenRole.METADATA, inner.role());
        // Inner: descriptor is String, target is the map.
        assertEquals(2, inner.descriptorStart());
        assertEquals(8, inner.descriptorEnd());
        assertEquals(9, inner.targetStart());
        assertEquals(11, inner.targetEnd());
        // Outer: descriptor is the whole inner construct, target is y.
        assertEquals(1, outer.descriptorStart());
        assertEquals(11, outer.descriptorEnd());
        assertEquals(12, outer.targetStart());
        assertEquals(13, outer.targetEnd());
        assertTrue(ix.isInputComplete());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void doubleCaretSymbolDescriptorResolvesOuterAndInner() {
        ClojureIndex ix = ClojureReader.parse("^^String x y");
        ClojureToken outer = tok(ix, 0);
        ClojureToken inner = tok(ix, 1);
        assertEquals(2, inner.descriptorStart());
        assertEquals(8, inner.descriptorEnd());
        assertEquals(9, inner.targetStart());
        assertEquals(10, inner.targetEnd());
        assertEquals(1, outer.descriptorStart());
        assertEquals(10, outer.descriptorEnd());
        assertEquals(11, outer.targetStart());
        assertEquals(12, outer.targetEnd());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void chainedKeywordMetadataResolves() {
        ClojureIndex ix = ClojureReader.parse("^:a ^:b f");
        ClojureToken outer = code(ix).get(0);
        ClojureToken inner = code(ix).get(2);
        assertEquals(1, outer.descriptorStart());
        assertEquals(3, outer.descriptorEnd());
        assertEquals(4, outer.targetStart());
        assertEquals(9, outer.targetEnd());
        assertEquals(5, inner.descriptorStart());
        assertEquals(7, inner.descriptorEnd());
        assertEquals(8, inner.targetStart());
        assertEquals(9, inner.targetEnd());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void collectionDescriptorAndTargetResolve() {
        // A vector descriptor decorating a vector target.
        ClojureIndex ix = ClojureReader.parse("^[:tag] [1 2]");
        ClojureToken caret = tok(ix, 0);
        assertEquals(1, caret.descriptorStart());
        assertEquals(7, caret.descriptorEnd());
        assertEquals(8, caret.targetStart());
        assertEquals(13, caret.targetEnd());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void closerAtDescriptorBoundaryIsInvalid() {
        // `^)` — a closer where the descriptor should be: bounded
        // invalid, the chain is terminated, input is complete.
        ClojureIndex ix = ClojureReader.parse("(^)");
        ClojureToken caret = tok(ix, 1);
        assertEquals(ClojureTokenRole.METADATA, caret.role());
        assertEquals(ClojureTokenState.INVALID, caret.state());
        assertFalse(caret.hasDescriptor());
        assertTrue(ix.isInputComplete());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void closerAtTargetBoundaryIsInvalid() {
        // `^:m)` — descriptor arrived, closer where the target should
        // be: bounded invalid, no target.
        ClojureIndex ix = ClojureReader.parse("(^:m)");
        ClojureToken caret = tok(ix, 1);
        assertEquals(ClojureTokenState.INVALID, caret.state());
        assertTrue(caret.hasDescriptor());
        assertFalse(caret.hasTarget());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void eofAtDescriptorBoundaryIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("^");
        ClojureToken caret = tok(ix, 0);
        assertEquals(ClojureTokenState.PROVISIONAL, caret.state());
        assertFalse(caret.hasDescriptor());
        assertFalse(ix.isInputComplete());
    }

    @Test
    public void eofAtTargetBoundaryIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("^:m");
        ClojureToken caret = tok(ix, 0);
        assertEquals(ClojureTokenState.PROVISIONAL, caret.state());
        assertTrue(caret.hasDescriptor());
        assertFalse(caret.hasTarget());
        assertFalse(ix.isInputComplete());
    }

    @Test
    public void laterFormRecoversAfterMalformedMetadata() {
        // A bounded-invalid metadata construct must not poison the
        // next form.
        ClojureIndex ix = ClojureReader.parse("^:m 1 (later)");
        List<ClojureForm> top = ix.topLevelForms();
        assertEquals(1, top.size());
        assertEquals(6, top.get(0).start());
        assertTrue(top.get(0).isComplete());
        assertTrue(top.get(0).prefixes().isEmpty(), "the later form is untouched");
    }

    // ---- req 2: prefixes() only holds decorating prefixes ----

    @Test
    public void consumingMetadataDoesNotDecorateInnerTarget() {
        // ^^:b f — the outer ^ consumes the inner construct as its
        // descriptor, so it decorates the outer construct, not f.
        // f lists only the inner ^:b.
        ClojureIndex ix = ClojureReader.parse("^^:b f");
        ClojureToken outer = code(ix).get(0);
        ClojureToken inner = code(ix).get(1);
        ClojureToken f = code(ix).get(3);
        assertEquals(1, f.prefixes().size(), "f is decorated only by the inner ^");
        assertSame(inner, f.prefixes().get(0));
        assertFalse(f.prefixes().contains(outer),
                "the consuming outer ^ must not appear on f");
    }

    @Test
    public void consumingMetadataDoesNotDecorateDescriptorForm() {
        // ^{:a 1} x — the descriptor map is not decorated by its own ^.
        ClojureIndex ix = ClojureReader.parse("^{:a 1} x");
        ClojureForm descriptor = ix.formAt(2);
        assertTrue(descriptor.prefixes().isEmpty());
    }

    @Test
    public void derefConstructAsDescriptorDecoratesOnlyTarget() {
        // ^@x y — the deref construct is the descriptor; y is
        // decorated by the ^, x only by the deref.
        ClojureIndex ix = ClojureReader.parse("^@x y");
        ClojureToken caret = code(ix).get(0);
        ClojureToken deref = code(ix).get(1);
        ClojureToken x = code(ix).get(2);
        ClojureToken y = code(ix).get(3);
        assertEquals(1, x.prefixes().size());
        assertSame(deref, x.prefixes().get(0));
        assertEquals(1, y.prefixes().size());
        assertSame(caret, y.prefixes().get(0));
    }

    @Test
    public void eachPrefixDecoratesExactlyOneTarget() {
        // In a chain, every prefix lands in exactly one published
        // prefix list — the invariant behind linear storage. `#_'foo`
        // has two prefixes (discard, quote), both decorating `foo`,
        // so two relationships and no prefix counted twice.
        ClojureIndex ix = ClojureReader.parse("#_'foo");
        long relations = totalPrefixRelations(ix);
        assertEquals(2, relations, "two prefixes, each in exactly one target list");
        ClojureToken foo = code(ix).get(2);
        assertEquals(2, foo.prefixes().size());
    }

    // ---- req 3: linear prefix storage, no quadratic copying ----

    private static String nestedDescriptorSource(int depth) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < depth; ++i)
            s.append("^{:k ");
        s.append("x");
        for (int i = 0; i < depth; ++i)
            s.append("} y");
        return s.toString();
    }

    private static String nestedChainSource(int depth) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < depth; ++i)
            s.append("^:a ");
        s.append("x");
        return s.toString();
    }

    @Test
    public void nestedMetadataStoresLinearPrefixRelations() {
        // Each `^` construct contributes exactly one stored prefix
        // relationship, so the total is linear in the construct count,
        // not quadratic in nesting depth.
        long n = totalPrefixRelations(ClojureReader.parse(nestedDescriptorSource(100)));
        long twoN = totalPrefixRelations(ClojureReader.parse(nestedDescriptorSource(200)));
        assertEquals(100, n, "one relation per metadata construct");
        assertEquals(200, twoN, "one relation per metadata construct");
        assertTrue(twoN <= 2 * n + 1,
                "relations(2N)=" + twoN + " vs relations(N)=" + n + " is superlinear");
    }

    @Test
    public void nestedMetadataScalesLinearlyInOperations() {
        long n = ClojureReader.parse(nestedDescriptorSource(200)).operationCount();
        long twoN = ClojureReader.parse(nestedDescriptorSource(400)).operationCount();
        assertTrue(twoN <= 2.5 * n,
                "ops(2N)=" + twoN + " vs ops(N)=" + n + " is superlinear");
    }

    @Test
    public void repeatedMetadataChainScalesLinearlyInOperations() {
        long n = ClojureReader.parse(nestedChainSource(200)).operationCount();
        long twoN = ClojureReader.parse(nestedChainSource(400)).operationCount();
        assertTrue(twoN <= 2.5 * n,
                "ops(2N)=" + twoN + " vs ops(N)=" + n + " is superlinear");
    }

    @Test
    public void repeatedMetadataChainStoresLinearPrefixRelations() {
        long n = totalPrefixRelations(ClojureReader.parse(nestedChainSource(100)));
        long twoN = totalPrefixRelations(ClojureReader.parse(nestedChainSource(200)));
        assertEquals(100, n);
        assertEquals(200, twoN);
    }

    private static String doubleCaretSource(int count) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < count; ++i)
            s.append("^^String {} y ");
        return s.toString();
    }

    @Test
    public void repeatedDoubleCaretStoresLinearPrefixRelations() {
        // Each `^^String {} y` construct contributes exactly two
        // stored relationships — the inner caret decorating the map
        // and the outer caret decorating the inner construct — so the
        // total is 2N, linear in the construct count.
        long n = totalPrefixRelations(ClojureReader.parse(doubleCaretSource(100)));
        long twoN = totalPrefixRelations(ClojureReader.parse(doubleCaretSource(200)));
        assertEquals(200, n, "two relations per double-caret construct");
        assertEquals(400, twoN, "two relations per double-caret construct");
        assertTrue(twoN <= 2 * n + 1,
                "relations(2N)=" + twoN + " vs relations(N)=" + n + " is superlinear");
    }

    @Test
    public void repeatedDoubleCaretScalesLinearlyInOperations() {
        long n = ClojureReader.parse(doubleCaretSource(200)).operationCount();
        long twoN = ClojureReader.parse(doubleCaretSource(400)).operationCount();
        assertTrue(twoN <= 2.5 * n,
                "ops(2N)=" + twoN + " vs ops(N)=" + n + " is superlinear");
    }

    // ---- req 4: invalid hash dispatch terminates waiting chains ----

    @Test
    public void invalidSymbolicNumericTerminatesDiscardChain() {
        // #_##Foo x — the bad ## dispatch answers the discard with an
        // error, so the discard is INVALID and x is NOT discarded:
        // the later form cannot be stolen into the discard.
        ClojureIndex ix = ClojureReader.parse("#_##Foo x");
        ClojureToken discard = tok(ix, 0);
        ClojureToken bad = tok(ix, 1);
        ClojureToken x = tok(ix, 2);
        assertEquals(ClojureTokenState.INVALID, discard.state());
        assertEquals(ClojureTokenRole.INVALID, bad.role());
        assertFalse(x.isDiscarded(), "x is not swallowed by the dead discard");
        assertTrue(ix.isInputComplete());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void malformedTagTerminatesDiscardChain() {
        ClojureIndex ix = ClojureReader.parse("#_#1 x");
        ClojureToken discard = tok(ix, 0);
        ClojureToken x = tok(ix, 2);
        assertEquals(ClojureTokenState.INVALID, discard.state());
        assertFalse(x.isDiscarded());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void nestedInvalidDispatchTerminatesAllDiscards() {
        ClojureIndex ix = ClojureReader.parse("#_#_#1 x");
        assertFalse(tok(ix, 3).isDiscarded(), "the later x is not stolen");
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void invalidDispatchInsideFormRecoversLaterForm() {
        ClojureIndex ix = ClojureReader.parse("(#_##Foo x) (later)");
        ClojureForm later = ix.formAfter(12);
        assertEquals(12, later.start());
        assertTrue(later.isComplete());
        assertTrue(later.prefixes().isEmpty());
    }

    // ---- req 5: danglingPrefix(false) converts provisional too ----

    @Test
    public void emptyNamespacedMapAtCloserIsBoundedInvalid() {
        // (#:) — the `#:` has no namespace and the closer bounds it:
        // error, input complete, no later form stolen.
        ClojureIndex ix = ClojureReader.parse("(#:)");
        ClojureToken ns = tok(ix, 1);
        assertEquals(ClojureTokenRole.NAMESPACED_MAP, ns.role());
        assertEquals(ClojureTokenState.INVALID, ns.state());
        assertTrue(ix.isInputComplete());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void emptyNamespacedMapDoesNotStealLaterForm() {
        ClojureIndex ix = ClojureReader.parse("#:{} (x)");
        ClojureToken ns = tok(ix, 0);
        assertEquals(ClojureTokenState.INVALID, ns.state());
        // The `{}` and `(x)` are separate forms, neither decorated.
        List<ClojureForm> top = ix.topLevelForms();
        assertEquals(2, top.size());
        for (ClojureForm f : top)
            assertTrue(f.prefixes().isEmpty(), f + " is not decorated by the dead #:");
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void eofNamespacedMapStaysProvisional() {
        // A `#:` at end of input can still grow a namespace: provisional.
        ClojureIndex ix = ClojureReader.parse("#:");
        assertEquals(ClojureTokenState.PROVISIONAL, tok(ix, 0).state());
        assertFalse(ix.isInputComplete());
    }

    // ---- req 6: character literals bounded-invalid at boundary ----

    @Test
    public void partialUnicodeAtBoundaryIsInvalid() {
        ClojureIndex ix = ClojureReader.parse("\\u00 x");
        assertEquals(ClojureTokenState.INVALID, tok(ix, 0).state());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void partialNamedAtCloserIsInvalid() {
        ClojureIndex ix = ClojureReader.parse("\\ne)");
        assertEquals(ClojureTokenState.INVALID, tok(ix, 0).state());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void partialCharAtEofIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("\\u00");
        assertEquals(ClojureTokenState.PROVISIONAL, tok(ix, 0).state());
        assertFalse(ix.isInputComplete());
    }

    // ---- req 7: role-specific operand validation ----

    @Test
    public void namespacedMapRequiresMapTarget() {
        ClojureIndex ix = ClojureReader.parse("#:ns (x)");
        assertEquals(ClojureTokenState.INVALID, tok(ix, 0).state());
        assertTrue(ix.hasErrors());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void autoNamespacedMapRequiresMapTarget() {
        ClojureIndex ix = ClojureReader.parse("#::[x]");
        assertEquals(ClojureTokenState.INVALID, tok(ix, 0).state());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void readerConditionalRequiresListTarget() {
        ClojureIndex ix = ClojureReader.parse("#?x");
        assertEquals(ClojureTokenState.INVALID, tok(ix, 0).state());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void readerConditionalSpliceRequiresListTarget() {
        ClojureIndex ix = ClojureReader.parse("#?@[1]");
        assertEquals(ClojureTokenState.INVALID, tok(ix, 0).state());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void validNamespacedMapAndConditionalStayComplete() {
        assertFalse(ClojureReader.parse("#:ns{:a 1}").hasErrors());
        assertFalse(ClojureReader.parse("#?(:a x)").hasErrors());
        assertFalse(ClojureReader.parse("[#?@(:a [1])]").hasErrors());
    }

    @Test
    public void invalidRoleTargetStaysIndexedAndDoesNotPoisonLater() {
        ClojureIndex ix = ClojureReader.parse("#:ns (x) (good)");
        // The bad namespaced-map construct is still indexed; the good
        // form after it parses clean.
        ClojureForm good = ix.formAfter(9);
        assertEquals(9, good.start());
        assertTrue(good.isComplete());
        assertTrue(good.prefixes().isEmpty());
    }

    @Test
    public void anonymousFunctionAndSetPrefixRemainCoherent() {
        // The prefix is only emitted when its opening delimiter
        // immediately follows, so the construct is always coherent.
        ClojureIndex ix = ClojureReader.parse("#(f %) #{1 2}");
        assertFalse(ix.hasErrors());
        assertTrue(ix.topLevelForms().get(0).isAnonymousFunction());
        assertTrue(ix.topLevelForms().get(1).isSetLiteral());
    }

    // ---- req 8: metadata descriptor/target validation ----

    @Test
    public void validDescriptorTypesAccepted() {
        // Symbol, keyword, string, vector, map are the Clojure reader's
        // accepted descriptor set.
        assertFalse(ClojureReader.parse("^sym x").hasErrors());
        assertFalse(ClojureReader.parse("^:kw x").hasErrors());
        assertFalse(ClojureReader.parse("^\"str\" x").hasErrors());
        assertFalse(ClojureReader.parse("^[:a] x").hasErrors());
        assertFalse(ClojureReader.parse("^{:a 1} x").hasErrors());
    }

    @Test
    public void invalidDescriptorTypeRejected() {
        // A number is not a valid descriptor: `^1 x` is bounded invalid.
        ClojureIndex ix = ClojureReader.parse("^1 x");
        ClojureToken caret = tok(ix, 0);
        assertEquals(ClojureTokenState.INVALID, caret.state());
        assertEquals(1, caret.descriptorStart(), "the bad descriptor span is located");
        assertEquals(2, caret.descriptorEnd());
        assertTrue(ix.hasErrors());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void nonMetadataCapableTargetRejected() {
        // `^:m 1` — a number cannot carry metadata: bounded invalid
        // with the exact target span, recovery continues.
        ClojureIndex ix = ClojureReader.parse("^:m 1");
        ClojureToken caret = tok(ix, 0);
        assertEquals(ClojureTokenState.INVALID, caret.state());
        assertEquals(4, caret.targetStart(), "the bad target span is located");
        assertEquals(5, caret.targetEnd());
        assertTrue(ix.hasErrors());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void stringKeywordBooleanNilTargetsRejected() {
        for (String s : new String[]{"^:m \"s\"", "^:m :k", "^:m nil", "^:m true", "^:m \\c"}) {
            ClojureIndex ix = ClojureReader.parse(s);
            assertEquals(ClojureTokenState.INVALID, tok(ix, 0).state(), s);
            assertTrue(ix.hasErrors(), s);
        }
    }

    @Test
    public void metadataCapableTargetsAccepted() {
        // Symbols and persistent collection literals carry metadata.
        assertFalse(ClojureReader.parse("^:m x").hasErrors());
        assertFalse(ClojureReader.parse("^:m [1]").hasErrors());
        assertFalse(ClojureReader.parse("^:m {:a 1}").hasErrors());
        assertFalse(ClojureReader.parse("^:m #{1}").hasErrors());
        assertFalse(ClojureReader.parse("^:m (a)").hasErrors());
    }

    @Test
    public void setDescriptorRejected() {
        // A set is not a valid descriptor (Symbol/Keyword/String/Vector/Map).
        ClojureIndex ix = ClojureReader.parse("^#{1} x");
        assertEquals(ClojureTokenState.INVALID, tok(ix, 0).state());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void malformedMetadataRecoversLaterForm() {
        ClojureIndex ix = ClojureReader.parse("^1 x (later)");
        List<ClojureForm> top = ix.topLevelForms();
        assertEquals(1, top.size(), "only the later form is a top-level form");
        ClojureForm later = top.get(0);
        assertEquals(5, later.start());
        assertTrue(later.isComplete());
        assertTrue(later.prefixes().isEmpty());
    }

    // ---- req 9: string escapes ----

    @Test
    public void validStringEscapesAccepted() {
        assertFalse(ClojureReader.parse("\"a\\tb\"").hasErrors());
        assertFalse(ClojureReader.parse("\"a\\nb\"").hasErrors());
        assertFalse(ClojureReader.parse("\"a\\rb\"").hasErrors());
        assertFalse(ClojureReader.parse("\"a\\\\b\"").hasErrors());
        assertFalse(ClojureReader.parse("\"a\\\"b\"").hasErrors());
        assertFalse(ClojureReader.parse("\"a\\bb\"").hasErrors());
        assertFalse(ClojureReader.parse("\"a\\fb\"").hasErrors());
        assertFalse(ClojureReader.parse("\"a\\u00e9b\"").hasErrors());
        assertFalse(ClojureReader.parse("\"a\\101b\"").hasErrors());
        assertFalse(ClojureReader.parse("\"a\\377\"").hasErrors());
    }

    @Test
    public void badStringEscapeIsInvalidButSpanLocated() {
        ClojureIndex ix = ClojureReader.parse("\"a\\qb\"");
        ClojureToken s = tok(ix, 0);
        assertEquals(ClojureTokenRole.STRING, s.role());
        assertEquals(ClojureTokenState.INVALID, s.state());
        assertEquals(6, s.end(), "the whole literal span is located");
        assertTrue(ix.hasErrors());
    }

    @Test
    public void overflowOctalEscapeIsInvalid() {
        ClojureIndex ix = ClojureReader.parse("\"a\\400\"");
        assertEquals(ClojureTokenState.INVALID, tok(ix, 0).state());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void eofTrailingEscapeIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("\"abc\\");
        assertEquals(ClojureTokenState.PROVISIONAL, tok(ix, 0).state());
        assertFalse(ix.isInputComplete());
    }

    @Test
    public void eofPartialUnicodeEscapeIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("\"a\\u00");
        assertEquals(ClojureTokenState.PROVISIONAL, tok(ix, 0).state());
        assertFalse(ix.isInputComplete());
    }

    @Test
    public void multilineStringContentAccepted() {
        ClojureIndex ix = ClojureReader.parse("\"multi\nline\"");
        assertEquals(ClojureTokenState.COMPLETE, tok(ix, 0).state());
        assertFalse(ix.hasErrors());
    }

    @Test
    public void regexIsJudgedByPatternNotStringEscapes() {
        // A regex copies \X through unchanged and is then compiled:
        // `\d` is a legal regex escape, `\q` is not.
        assertFalse(ClojureReader.parse("#\"\\d\"").hasErrors());
        assertTrue(ClojureReader.parse("#\"a\\qb\"").hasErrors());
    }

    @Test
    public void badStringEscapeDoesNotPoisonLaterForm() {
        ClojureIndex ix = ClojureReader.parse("\"a\\q\" (later)");
        List<ClojureForm> top = ix.topLevelForms();
        assertEquals(1, top.size());
        ClojureForm later = top.get(0);
        assertEquals(6, later.start());
        assertTrue(later.isComplete());
        assertTrue(later.prefixes().isEmpty());
    }

    // ---- req 10: map parity only for closed maps ----

    @Test
    public void unclosedMapIsIncompleteNotMalformed() {
        ClojureIndex ix = ClojureReader.parse("{:a");
        ClojureForm f = ix.topLevelForms().get(0);
        assertTrue(f.isIncomplete());
        assertFalse(f.isOddMapEntries(), "an unclosed map is not yet malformed");
        assertFalse(ix.hasErrors(), "append can repair it");
        assertFalse(ix.isInputComplete());
    }

    @Test
    public void closedOddMapIsMalformed() {
        ClojureIndex ix = ClojureReader.parse("{:a 1 :b}");
        assertTrue(ix.topLevelForms().get(0).isOddMapEntries());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void closedEvenMapIsFine() {
        assertFalse(ClojureReader.parse("{:a 1 :b 2}").hasErrors());
    }

    // ---- req 11: numeric grammar ----

    @Test
    public void validNumericLiterals() {
        String[] valid = {
            "42", "-7", "+5", "0", "-0", "+0", "00", "007",
            "3.14", "1.", "0.0", "-0.0",
            "1/2", "-1/2", "+1/2", "0/5",
            "1e10", "-1.5E-3", "1e+5", "1e-5", "1.e5", "0.5e5", "0e3",
            "0x1f", "0X1F", "0xABCDEF",
            "2r1010", "8r17", "36rZ", "36rz", "36r36",
            "017", "017.5",
            "123N", "0x1N", "0x1fN", "017N", "0N", "00N",
            "1.5M", "1M", "0M", "00M", "1e5M", "1.5e2M", "08M", "017M",
            "08e2", "017e2", "08e2M", "0e5M",
        };
        for (String s : valid)
            assertEquals(ClojureTokenRole.NUMBER,
                    ClojureReader.parse(s).tokens().get(0).role(), s);
    }

    @Test
    public void digitLedNearMissesAreInvalidNumbers() {
        // Each is a read error in Clojure 1.12.5, not a symbol.
        String[] invalid = {
            "08", "1.5N", "1e10N", "1/2N", "1/2M", "0x1M",
            "1N2", "1M2", "1.2.3",
            "1r10", "37rA", "0r10", "2r2", "8r8",
            "1/0", "1/-2", "1n", "1m", "-08",
            // Append-repairable tails are invalid once bounded.
            "1e ", "1/ ", "0x ", "2r ", "1e+ ", "1e- ", "+1/ ",
        };
        for (String s : invalid) {
            ClojureIndex ix = ClojureReader.parse(s);
            assertEquals(ClojureTokenRole.INVALID, ix.tokens().get(0).role(), s);
            assertEquals(ClojureTokenState.INVALID, ix.tokens().get(0).state(), s);
            assertTrue(ix.hasErrors(), s);
            assertTrue(ix.isInputComplete(), s);
        }
    }

    @Test
    public void dotLedAndSignOnlyTokensAreSymbols() {
        for (String s : new String[] {".5", "-.5", "+.5", "-", "+", "-x"})
            assertEquals(ClojureTokenRole.SYMBOL, ClojureReader.parse(s).tokens().get(0).role(), s);
    }

    @Test
    public void invalidNumericRecoversLaterForm() {
        ClojureIndex ix = ClojureReader.parse("08 (later)");
        assertEquals(ClojureTokenRole.INVALID, tok(ix, 0).role());
        ClojureForm later = ix.formAfter(3);
        assertEquals(3, later.start());
        assertTrue(later.isComplete());
    }
}
