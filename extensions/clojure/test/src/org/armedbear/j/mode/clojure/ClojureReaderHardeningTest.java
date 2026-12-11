/*
 * ClojureReaderHardeningTest.java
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * The contracts that broke in the first integration round and are
 * now pinned: metadata descriptor/target separation, discard
 * propagation cost, and lexical boundary ownership.
 */
public class ClojureReaderHardeningTest {

    private static ClojureToken tok(ClojureIndex ix, int i) {
        return ix.tokens().get(i);
    }

    // ---- metadata grammar: the prefix decorates the target ------------

    @Test
    public void keywordDescriptorDecoratesTarget() {
        // ^:private f  —  `f` is decorated, not `:private`.
        ClojureIndex ix = ClojureReader.parse("^:private f");
        ClojureToken caret = tok(ix, 0);
        assertEquals(ClojureTokenRole.METADATA, caret.role());
        assertEquals(1, caret.descriptorStart(), "descriptor is :private");
        assertEquals(9, caret.descriptorEnd());
        assertEquals(10, caret.targetStart(), "target is f");
        assertEquals(11, caret.targetEnd());
        // The single-operand span mirrors the target.
        assertEquals(ClojureToken.OperandKind.TOKEN, caret.operandKind());
        assertEquals(caret.targetStart(), caret.operandStart());
        assertEquals(caret.targetEnd(), caret.operandEnd());
        assertTrue(caret.hasDescriptor());
        assertTrue(caret.hasTarget());
        assertEquals(ClojureTokenState.COMPLETE, caret.state());
        // The target carries the prefix chain.
        ClojureToken f = tok(ix, 3);
        assertEquals(1, f.prefixes().size());
        assertSame(caret, f.prefixes().get(0));
    }

    @Test
    public void typeDescriptorDecoratesTarget() {
        ClojureIndex ix = ClojureReader.parse("^String f");
        ClojureToken caret = tok(ix, 0);
        assertEquals(1, caret.descriptorStart());
        assertEquals(7, caret.descriptorEnd(), "descriptor is String");
        assertEquals(8, caret.targetStart());
        assertEquals(9, caret.targetEnd());
        assertEquals(8, caret.operandStart(), "operand mirrors target");
        assertEquals(9, caret.operandEnd());
    }

    @Test
    public void mapDescriptorDecoratesTarget() {
        // ^{:tag T} f  —  the map is the metadata's own value; `f` is
        // the decorated target.
        ClojureIndex ix = ClojureReader.parse("^{:tag T} f");
        ClojureToken caret = tok(ix, 0);
        assertEquals(1, caret.descriptorStart(), "descriptor is the map");
        assertEquals(9, caret.descriptorEnd());
        assertEquals(10, caret.targetStart(), "target is f");
        assertEquals(11, caret.targetEnd());
        // The descriptor map is not decorated by its own `^`.
        ClojureForm descriptor = ix.formAt(2);
        assertNotNull(descriptor);
        assertEquals(1, descriptor.start());
        assertEquals(9, descriptor.end());
        assertTrue(descriptor.prefixes().isEmpty(),
                "a metadata descriptor is not decorated by the ^");
    }

    @Test
    public void collectionTargetGetsFormOperand() {
        // ^:private (foo)  —  the target is a delimited form.
        ClojureIndex ix = ClojureReader.parse("^:private (foo)");
        ClojureToken caret = tok(ix, 0);
        assertEquals(1, caret.descriptorStart());
        assertEquals(9, caret.descriptorEnd());
        assertEquals(10, caret.targetStart(), "target is the form");
        assertEquals(15, caret.targetEnd());
        assertEquals(ClojureToken.OperandKind.FORM, caret.operandKind());
        ClojureForm target = ix.formAt(11);
        // The form's own span includes the prefix chain; the caret's
        // target span is the delimited region.
        assertEquals(0, target.start());
        assertEquals(15, target.end());
        assertEquals(1, target.prefixes().size(), "the form lists the ^");
        assertSame(caret, target.prefixes().get(0));
    }

    @Test
    public void chainedMetadataNests() {
        // In ^:private ^String f, the outer prefix decorates the inner
        // construct and the inner prefix decorates `f`.
        ClojureIndex ix = ClojureReader.parse("^:private ^String f");
        ClojureToken outer = tok(ix, 0);
        ClojureToken inner = tok(ix, 3);
        assertEquals(1, outer.descriptorStart());
        assertEquals(9, outer.descriptorEnd());
        assertEquals(10, outer.targetStart(), "outer target is the inner construct");
        assertEquals(19, outer.targetEnd());
        assertEquals(11, inner.descriptorStart(), "inner descriptor is String");
        assertEquals(17, inner.descriptorEnd());
        assertEquals(18, inner.targetStart(), "inner target is f");
        assertEquals(19, inner.targetEnd());
        ClojureToken f = tok(ix, 6);
        assertEquals(2, f.prefixes().size(), "f lists the whole chain");
        assertSame(outer, f.prefixes().get(0));
        assertSame(inner, f.prefixes().get(1));
    }

    // ---- map parity: a metadata construct is one value ----------------

    @Test
    public void metadataDecoratedValueKeepsMapParity() {
        ClojureIndex ix = ClojureReader.parse("{:a ^String x}");
        assertFalse(ix.topLevelForms().get(0).isOddMapEntries(),
                "{:a ^String x} is two entries");
        assertFalse(ix.hasErrors());
    }

    @Test
    public void mapDescriptorKeepsMapParity() {
        ClojureIndex ix = ClojureReader.parse("{:a ^{:tag String} x}");
        assertFalse(ix.topLevelForms().get(0).isOddMapEntries(),
                "the descriptor map is not an entry of the outer map");
        assertFalse(ix.hasErrors());
    }

    @Test
    public void oddMapStillDiagnosedAroundMetadata() {
        ClojureIndex ix = ClojureReader.parse("{:a ^String x :b}");
        assertTrue(ix.topLevelForms().get(0).isOddMapEntries());
    }

    // ---- missing descriptor / missing target --------------------------

    @Test
    public void missingDescriptorAtEndIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("^");
        ClojureToken caret = tok(ix, 0);
        assertEquals(ClojureTokenRole.METADATA, caret.role());
        assertEquals(ClojureTokenState.PROVISIONAL, caret.state());
        assertFalse(caret.hasDescriptor());
        assertFalse(caret.hasTarget());
        assertEquals(-1, caret.descriptorStart());
        assertEquals(-1, caret.targetStart());
        assertEquals(ClojureToken.OperandKind.NONE, caret.operandKind());
        assertFalse(ix.isInputComplete());
    }

    @Test
    public void missingTargetAtEndIsProvisional() {
        ClojureIndex ix = ClojureReader.parse("^:private");
        ClojureToken caret = tok(ix, 0);
        assertEquals(ClojureTokenState.PROVISIONAL, caret.state());
        assertTrue(caret.hasDescriptor(), "the descriptor arrived");
        assertFalse(caret.hasTarget(), "the target never arrived");
        assertEquals(1, caret.descriptorStart());
        assertEquals(9, caret.descriptorEnd());
        assertEquals(-1, caret.targetStart());
        assertEquals(ClojureToken.OperandKind.NONE, caret.operandKind());
    }

    @Test
    public void closerTerminatesMetadataAndLaterFormCannotStealIt() {
        ClojureIndex ix = ClojureReader.parse("(^:private) (foo)");
        ClojureToken caret = tok(ix, 1);
        assertEquals(ClojureTokenRole.METADATA, caret.role());
        assertEquals(ClojureTokenState.INVALID, caret.state(),
                "a closer-terminated prefix is an error, not unfinished input");
        assertFalse(caret.hasTarget(), "the closer, not a later form, ends the prefix");
        assertTrue(ix.isInputComplete(),
                "the error is bounded: nothing more can arrive to satisfy the prefix");
        // The later form is untouched by the dangling prefix.
        ClojureForm later = ix.formAfter(11);
        assertNotNull(later);
        assertEquals(12, later.start());
        assertTrue(later.prefixes().isEmpty());
    }

    // ---- discard and metadata compose in either order ------------------

    @Test
    public void discardOutsideMetadataDiscardsWholeConstruct() {
        ClojureIndex ix = ClojureReader.parse("#_^:private x");
        ClojureToken discard = tok(ix, 0);
        ClojureToken caret = tok(ix, 1);
        ClojureToken descriptor = tok(ix, 2);
        ClojureToken x = tok(ix, 4);
        assertTrue(discard.isDiscarded());
        assertTrue(caret.isDiscarded());
        assertTrue(descriptor.isDiscarded());
        assertTrue(x.isDiscarded());
        assertEquals(3, caret.descriptorStart());
        assertEquals(11, caret.descriptorEnd());
        assertEquals(12, caret.targetStart());
        assertEquals(13, caret.targetEnd());
        assertEquals(2, x.prefixes().size());
        assertSame(discard, x.prefixes().get(0));
        assertSame(caret, x.prefixes().get(1));
    }

    @Test
    public void metadataOutsideDiscardStillAwaitsItsTarget() {
        // Discarded data is not a value: `^:private #_x` has no target
        // yet, so at end of input the caret is provisional.
        ClojureIndex ix = ClojureReader.parse("^:private #_x");
        ClojureToken caret = tok(ix, 0);
        ClojureToken discard = tok(ix, 3);
        ClojureToken x = tok(ix, 4);
        assertTrue(discard.isDiscarded());
        assertTrue(x.isDiscarded());
        assertFalse(caret.isDiscarded());
        assertEquals(ClojureTokenState.PROVISIONAL, caret.state());
        assertEquals(1, caret.descriptorStart());
        assertEquals(9, caret.descriptorEnd());
        assertFalse(caret.hasTarget(), "the discarded x is not the target");
        assertEquals(ClojureToken.OperandKind.NONE, caret.operandKind());
        assertFalse(ix.isInputComplete());
        assertNull(ix.formAfter(0), "discarded data is never a motion target");
    }

    @Test
    public void discardedMetadataDescriptorFormIsNotAMotionTarget() {
        ClojureIndex ix = ClojureReader.parse("#_^{:a 1} x");
        ClojureForm descriptor = ix.formAt(4);
        assertNotNull(descriptor);
        assertTrue(descriptor.isDiscarded());
        assertNull(ix.formAfter(0), "nothing non-discarded starts at/after 0");
        assertEquals(0, ix.topLevelForms().size());
    }

    // ---- discard scaling by operation count ----------------------------

    private static long nestedDiscardOps(int depth) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; ++i)
            sb.append("#_(");
        sb.append('x');
        for (int i = 0; i < depth; ++i)
            sb.append(')');
        return ClojureReader.parse(sb.toString()).operationCount();
    }

    private static long repeatedDiscardOps(int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; ++i)
            sb.append("#_x ");
        return ClojureReader.parse(sb.toString()).operationCount();
    }

    @Test
    public void nestedDiscardsScaleLinearly() {
        long n = nestedDiscardOps(200);
        long twoN = nestedDiscardOps(400);
        // A quadratic rescan would blow this up by ~4x, not ~2x.
        assertTrue(twoN <= 2.5 * n,
                "ops(2N)=" + twoN + " vs ops(N)=" + n + " is superlinear");
    }

    @Test
    public void repeatedDiscardsScaleLinearly() {
        long n = repeatedDiscardOps(200);
        long twoN = repeatedDiscardOps(400);
        assertTrue(twoN <= 2.5 * n,
                "ops(2N)=" + twoN + " vs ops(N)=" + n + " is superlinear");
    }

    @Test
    public void operationCountIsBoundedBySourceLength() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 100; ++i)
            sb.append("#_(#_x #_y) ");
        String src = sb.toString();
        ClojureIndex ix = ClojureReader.parse(src);
        assertTrue(ix.operationCount() <= 10L * src.length(),
                "operationCount " + ix.operationCount() + " exceeds linear bound");
    }

    @Test
    public void queriesDoNotAdvanceOperationCount() {
        ClojureIndex ix = ClojureReader.parse("(a #_(b c) d)");
        long ops = ix.operationCount();
        for (int off = 0; off < ix.length(); ++off) {
            ix.formAt(off);
            ix.tokenAt(off);
            ix.formBefore(off);
            ix.formAfter(off);
        }
        assertEquals(ops, ix.operationCount(), "queries must not count as parse work");
    }

    @Test
    public void nestedDiscardMarksEveryTokenDiscarded() {
        ClojureIndex ix = ClojureReader.parse("#_(#_(a b) c)");
        for (ClojureToken t : ix.tokens())
            assertTrue(t.isDiscarded(), "every token under a discard: " + t);
    }

    // ---- character-literal lexical boundaries --------------------------

    @Test
    public void unicodeLiteralWithAttachedSuffixIsOneInvalidToken() {
        ClojureIndex ix = ClojureReader.parse("\\u00e9z x");
        ClojureToken t = tok(ix, 0);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(7, t.end(), "the whole run through the boundary is one token");
        assertEquals(ClojureTokenRole.WHITESPACE, tok(ix, 1).role());
        assertTrue(ix.hasErrors());
    }

    @Test
    public void octalLiteralWithAttachedSuffixIsOneInvalidToken() {
        ClojureIndex ix = ClojureReader.parse("\\o1019 x");
        ClojureToken t = tok(ix, 0);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(6, t.end());
        assertEquals(ClojureTokenRole.WHITESPACE, tok(ix, 1).role());
    }

    @Test
    public void namedLiteralWithAttachedSuffixIsOneInvalidToken() {
        ClojureIndex ix = ClojureReader.parse("\\newline? x");
        ClojureToken t = tok(ix, 0);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(9, t.end(), "not a COMPLETE character plus a symbol");
        assertEquals(ClojureTokenRole.WHITESPACE, tok(ix, 1).role());
    }

    @Test
    public void suffixedCharStopsAtStructuralBoundary() {
        ClojureIndex ix = ClojureReader.parse("\\u00e9(a) \\newline;c\n\\o101\"s\"");
        assertEquals(ClojureTokenRole.CHARACTER, tok(ix, 0).role());
        assertEquals(ClojureTokenState.COMPLETE, tok(ix, 0).state());
        assertEquals(6, tok(ix, 0).end(), "stops before the (");
        assertEquals(ClojureTokenRole.OPEN, tok(ix, 1).role());
        // named char stops before the comment
        assertEquals(ClojureTokenRole.CHARACTER, tok(ix, 5).role());
        assertEquals(ClojureTokenState.COMPLETE, tok(ix, 5).state());
        assertEquals(18, tok(ix, 5).end());
        assertEquals(ClojureTokenRole.COMMENT, tok(ix, 6).role());
        // octal char stops before the quote
        assertEquals(ClojureTokenRole.CHARACTER, tok(ix, 8).role());
        assertEquals(ClojureTokenState.COMPLETE, tok(ix, 8).state());
        assertEquals(26, tok(ix, 8).end());
        assertEquals(ClojureTokenRole.STRING, tok(ix, 9).role());
    }

    // ---- symbolic numerics: prefix vs impossible at EOF ----------------

    @Test
    public void genuineSymbolicPrefixAtEndIsProvisional() {
        String[] prefixes = {"##I", "##In", "##-", "##-I", "##-In", "##N", "##Na"};
        for (String s : prefixes) {
            ClojureIndex ix = ClojureReader.parse(s);
            assertEquals(ClojureTokenState.PROVISIONAL, tok(ix, 0).state(), s);
        }
    }

    @Test
    public void impossibleSymbolicNumericAtEndIsInvalid() {
        String[] impossible = {"##Foo", "##F", "##Nan", "##-N", "##Inf1", "##in"};
        for (String s : impossible) {
            ClojureIndex ix = ClojureReader.parse(s);
            assertEquals(ClojureTokenRole.INVALID, tok(ix, 0).role(), s);
            assertEquals(ClojureTokenState.INVALID, tok(ix, 0).state(), s);
            assertTrue(ix.hasErrors(), s);
        }
    }

    @Test
    public void completeSymbolicNumericsStillNumbers() {
        ClojureIndex ix = ClojureReader.parse("##Inf ##-Inf ##NaN");
        for (ClojureToken t : ix.tokens())
            if (!t.isTrivia())
                assertEquals(ClojureTokenRole.NUMBER, t.role(), t.text());
    }

    // ---- non-metadata prefixes carry no descriptor/target ---------------

    @Test
    public void nonMetadataPrefixesHaveNoDescriptorOrTarget() {
        ClojureIndex ix = ClojureReader.parse("'x #_y @z");
        for (ClojureToken t : ix.tokens()) {
            if (t.role() == ClojureTokenRole.METADATA)
                continue;
            assertEquals(-1, t.descriptorStart(), t.role().toString());
            assertEquals(-1, t.targetStart(), t.role().toString());
        }
    }

    // ---- published immutability ----------------------------------------

    @Test
    public void exposedListsAreUnmodifiable() {
        ClojureIndex ix = ClojureReader.parse("(a #_(b) ^:m c)");
        assertThrows(UnsupportedOperationException.class,
                () -> ix.tokens().add(ix.tokens().get(0)));
        assertThrows(UnsupportedOperationException.class,
                () -> ix.forms().add(ix.root()));
        assertThrows(UnsupportedOperationException.class,
                () -> ix.topLevelForms().add(ix.root()));
        ClojureForm f = ix.formAt(1);
        assertThrows(UnsupportedOperationException.class,
                () -> f.children().add(f));
        assertThrows(UnsupportedOperationException.class,
                () -> f.prefixes().add(ix.tokens().get(0)));
        for (ClojureToken t : ix.tokens()) {
            assertThrows(UnsupportedOperationException.class,
                    () -> t.prefixes().add(t));
        }
    }

    // ---- formAt lookup cost: sublinear in siblings ----------------------

    @Test
    public void formAtOnLastOfManySiblingsIsLogarithmic() {
        // 2000 sibling forms inside one parent; look up the LAST one.
        // A per-sibling scan would inspect ~2000 children; the
        // segment-tree search must stay near log2(2000) ~ 11 levels of
        // comparisons. The bound is generous (4 * log2) but a linear
        // scan of 2000 blows through it by two orders of magnitude.
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < 2000; ++i)
            sb.append("(f").append(i).append(") ");
        sb.append(')');
        ClojureIndex ix = ClojureReader.parse(sb.toString());
        ClojureForm outer = ix.root().children().get(0);
        ClojureForm last = outer.children().get(1999);
        int off = last.start() + 1;
        ClojureIndex.FormAtResult found = ix.formAtCounted(off);
        assertNotNull(found.form());
        assertEquals(last.start(), found.form().start(), "found the last sibling");
        assertTrue(found.comparisons() <= 4 * 11 + 4,
                "formAt inspected " + found.comparisons() + " spans; must be logarithmic, not ~2000");
    }

    @Test
    public void formAtComparisonCountIsFlatAcrossSiblingCounts() {
        // Doubling the sibling count must not double the lookup cost:
        // log(2N) - log(N) = 1 comparison, not N.
        int off = 2;
        int smallCost = ClojureReader.parse(siblings(500)).formAtCounted(off).comparisons();
        int largeCost = ClojureReader.parse(siblings(1000)).formAtCounted(off).comparisons();
        assertTrue(largeCost <= smallCost + 8,
                "cost grew from " + smallCost + " to " + largeCost
                        + " when siblings doubled: not logarithmic");
    }

    private static String siblings(int count) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < count; ++i)
            sb.append("(x").append(i).append(") ");
        sb.append(')');
        return sb.toString();
    }

    @Test
    public void formAtResolvesDeepNestingWithoutSiblingScans() {
        // Deep nesting inside the last of many siblings: the innermost
        // form must win, and the cost must stay logarithmic.
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < 999; ++i)
            sb.append("(x) ");
        sb.append("((deep))");
        sb.append(')');
        ClojureIndex ix = ClojureReader.parse(sb.toString());
        int off = sb.indexOf("deep") + 2;
        ClojureIndex.FormAtResult inner = ix.formAtCounted(off);
        assertNotNull(inner.form());
        assertEquals('(', inner.form().delimiter());
        assertEquals("(deep)", inner.form().text(), "the innermost form wins");
        assertTrue(inner.comparisons() <= 4 * 11 + 4,
                "deep lookup cost " + inner.comparisons());
    }

    // ---- metadata descriptors are syntax operands, not motion targets --

    @Test
    public void mapDescriptorExcludedFromTopLevelAndMotion() {
        ClojureIndex ix = ClojureReader.parse("^{:a 1} (x)");
        ClojureForm descriptor = ix.formAt(2);
        assertNotNull(descriptor, "descriptor stays locatable");
        assertEquals(1, descriptor.start());
        assertEquals(7, descriptor.end());
        assertTrue(descriptor.isMetadataDescriptor());
        assertEquals(1, ix.topLevelForms().size(),
                "only the target construct is top-level");
        // The target's span includes the ^ prefix chain.
        assertEquals(0, ix.topLevelForms().get(0).start());
        assertNull(ix.formBefore(8), "the descriptor is not a backward motion target");
        assertNull(ix.formAfter(1), "the descriptor is not a forward motion target");
        assertNotNull(ix.formAfter(0));
        assertEquals(0, ix.formAfter(0).start());
    }

    @Test
    public void nestedDescriptorFormsStayExcluded() {
        ClojureIndex ix = ClojureReader.parse("^{:tag {:deep 1}} x");
        ClojureForm outer = ix.formAt(2);
        assertTrue(outer.isMetadataDescriptor());
        ClojureForm inner = ix.formAt(9);
        assertNotNull(inner);
        // The whole descriptor subtree is excluded, not just its root.
        assertTrue(inner.isMetadataDescriptor(),
                "a form inside a descriptor is itself excluded from motion");
        assertNull(ix.formBefore(17), "nothing in the descriptor moves");
        assertNull(ix.formAfter(1));
        assertEquals(0, ix.topLevelForms().size(),
                "descriptor-only top level has no motion forms");
    }

    @Test
    public void chainedMetadataDescriptorExcluded() {
        ClojureIndex ix = ClojureReader.parse("^{:a 1} ^{:b 2} x");
        assertTrue(ix.formAt(2).isMetadataDescriptor());
        assertTrue(ix.formAt(10).isMetadataDescriptor());
        assertEquals(0, ix.topLevelForms().size());
        assertNull(ix.formAfter(1));
        assertNull(ix.formBefore(17));
    }

    @Test
    public void descriptorInsideCollectionExcludedFromMotion() {
        ClojureIndex ix = ClojureReader.parse("(a ^{:tag T} b)");
        ClojureForm list = ix.formAt(1);
        assertEquals(0, list.start());
        assertFalse(list.isMetadataDescriptor());
        ClojureForm descriptor = ix.formAt(6);
        assertNotNull(descriptor);
        assertTrue(descriptor.isMetadataDescriptor());
        assertEquals(1, ix.topLevelForms().size(), "only the list");
        // The enclosing list stays a motion target; formAt still
        // resolves inside the descriptor for indentation.
        ClojureForm before = ix.formBefore(15);
        assertNotNull(before);
        assertEquals(0, before.start());
    }

    @Test
    public void targetFormOfMetadataIsStillMotionTarget() {
        ClojureIndex ix = ClojureReader.parse("^:m (x)");
        ClojureForm target = ix.formAt(5);
        assertFalse(target.isMetadataDescriptor());
        assertEquals(1, ix.topLevelForms().size());
        assertSame(target, ix.topLevelForms().get(0));
        assertNotNull(ix.formAfter(0));
        assertSame(target, ix.formAfter(0));
    }

    // ---- formBefore equal-end tie ordering -------------------------------

    @Test
    public void formBeforeAtEofReturnsOutermostOfUnclosedNest() {
        // (a (b (c  —  eight code units; all three forms end at the
        // end of input. A backward motion at the boundary must
        // deterministically return the outermost complete motion
        // unit, not an arbitrary stable-sort tie.
        ClojureIndex ix = ClojureReader.parse("(a (b (c");
        ClojureForm before = ix.formBefore(8);
        assertNotNull(before);
        assertEquals(0, before.start(), "the outermost form wins the equal-end tie");
        assertEquals(8, before.end());
    }

    @Test
    public void formBeforeTieOrderingIsStableAcrossReparse() {
        // The tie order is defined by descending start, so repeated
        // parses of the same input agree; no hash-order or close-order
        // drift. The outer and middle vectors both end at end of
        // input (9); the inner closes earlier.
        for (int i = 0; i < 3; ++i) {
            ClojureIndex ix = ClojureReader.parse("[[ [x ] ]");
            ClojureForm before = ix.formBefore(9);
            assertNotNull(before);
            assertEquals(0, before.start(), "outermost wins the equal-end tie");
        }
    }

    // ---- supplementary code points in character literals ----------------

    @Test
    public void supplementaryCharacterIsOneInvalidTokenSpanningBothCodeUnits() {
        // The JVM reader rejects it ("Unsupported character"), but the
        // literal still owns both code units.
        String src = "\\😀 x";
        ClojureIndex ix = ClojureReader.parse(src);
        ClojureToken t = tok(ix, 0);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(0, t.start());
        assertEquals(3, t.end(), "spans backslash plus both surrogate code units");
        assertEquals("\\😀", t.text());
        assertEquals(ClojureTokenRole.WHITESPACE, tok(ix, 1).role());
        assertTrue(ix.hasErrors());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void supplementaryCharacterBeforeCloserIsInvalid() {
        ClojureIndex ix = ClojureReader.parse("(\\😀)");
        ClojureToken t = tok(ix, 1);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(1, t.start());
        assertEquals(4, t.end());
        assertEquals(ClojureTokenRole.CLOSE, tok(ix, 2).role());
    }

    @Test
    public void unpairedHighSurrogateAtEndIsInvalid() {
        // Nothing can repair it: a low surrogate makes an unsupported
        // supplementary character, and a lone surrogate is malformed.
        String src = "\\" + "\uD83D";
        ClojureIndex ix = ClojureReader.parse(src);
        ClojureToken t = tok(ix, 0);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(2, t.end());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void unpairedHighSurrogateBeforeBoundaryIsInvalid() {
        ClojureIndex ix = ClojureReader.parse("\\" + "\uD83D" + ")");
        ClojureToken t = tok(ix, 0);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(2, t.end(), "stops before the closer");
        assertEquals(ClojureTokenRole.CLOSE, tok(ix, 1).role());
        assertTrue(ix.isInputComplete(),
                "a bounded partial character does not leave the source awaiting input");
    }

    @Test
    public void unpairedHighSurrogateBeforeWhitespaceIsInvalid() {
        ClojureIndex ix = ClojureReader.parse("\\" + "\uD83D" + " x");
        ClojureToken t = tok(ix, 0);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(2, t.end());
        assertEquals(ClojureTokenRole.WHITESPACE, tok(ix, 1).role());
        assertTrue(ix.isInputComplete());
    }

    @Test
    public void supplementaryCharacterWithAttachedSuffixIsInvalid() {
        String src = "\\😀x";
        ClojureIndex ix = ClojureReader.parse(src);
        ClojureToken t = tok(ix, 0);
        assertEquals(ClojureTokenRole.CHARACTER, t.role());
        assertEquals(ClojureTokenState.INVALID, t.state());
        assertEquals(4, t.end(), "the whole run through the boundary is one token");
        assertTrue(ix.hasErrors());
    }

    // ---- topLevelForms caching ------------------------------------------

    @Test
    public void topLevelFormsIsCached() {
        ClojureIndex ix = ClojureReader.parse("(a) (b) #_(c)");
        assertSame(ix.topLevelForms(), ix.topLevelForms(),
                "the cached list is returned, not reallocated");
    }

    // ---- deep nesting: construction and query survive the call stack ----

    @Test
    public void deepNestingParsesAndQueriesWithoutStackOverflow() {
        // 20000 levels: far past the default ~1k-frame call stack.
        // The reader's frame stack and the index's motion collection
        // are heap-allocated, so neither recurses with nesting depth.
        int depth = 20000;
        StringBuilder sb = new StringBuilder(4 * depth);
        for (int i = 0; i < depth; ++i)
            sb.append("(x");
        String src = sb.toString();
        ClojureIndex ix = ClojureReader.parse(src);
        assertFalse(ix.isInputComplete(), "unclosed nest awaits input");
        assertEquals(1, ix.topLevelForms().size());
        // Query the innermost form and walk back out via parent().
        ClojureForm innermost = ix.formAt(src.length() - 1);
        assertNotNull(innermost);
        assertTrue(innermost.isIncomplete());
        int walked = 0;
        ClojureForm f = innermost;
        while (f != null && f != ix.root()) {
            f = f.parent();
            ++walked;
        }
        assertEquals(depth, walked, "every level reachable through parent()");
    }

    @Test
    public void deepClosedNestingParsesAndQueriesWithoutStackOverflow() {
        int depth = 20000;
        StringBuilder sb = new StringBuilder(4 * depth);
        for (int i = 0; i < depth; ++i)
            sb.append("(x");
        for (int i = 0; i < depth; ++i)
            sb.append(')');
        String src = sb.toString();
        ClojureIndex ix = ClojureReader.parse(src);
        assertTrue(ix.isInputComplete());
        // The innermost form opens at 2*(depth-1): its `x` sits one
        // code unit in.
        int innerStart = 2 * (depth - 1);
        ClojureForm innermost = ix.formAt(innerStart + 1);
        assertNotNull(innermost);
        assertEquals(innerStart, innermost.start());
        assertEquals(innerStart + 3, innermost.end());
        assertTrue(innermost.isComplete());
        assertNotNull(ix.formBefore(src.length()));
        assertEquals(0, ix.formBefore(src.length()).start(), "outermost closes last");
    }

    // ---- concurrent formAt cannot interfere ------------------------------

    @Test
    public void concurrentFormAtCallsAgreeWithSequentialResults() throws Exception {
        ClojureIndex ix = ClojureReader.parse("(a (b (c d) e) #_(f) ^:m (g))");
        int threads = 8;
        int iterations = 20000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            for (int t = 0; t < threads; ++t) {
                pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < iterations; ++i) {
                            for (int off = 0; off < ix.length(); ++off) {
                                ClojureForm expected = ix.formAt(off);
                                ClojureIndex.FormAtResult counted = ix.formAtCounted(off);
                                if (counted.form() != expected)
                                    throw new AssertionError("counted lookup diverges at " + off);
                                if (counted.comparisons() <= 0)
                                    throw new AssertionError("no comparisons counted at " + off);
                            }
                        }
                    }
                    catch (Throwable e) {
                        failure.compareAndSet(null, e);
                    }
                });
            }
            start.countDown();
        }
        finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS), "workers hung");
        }
        if (failure.get() != null)
            throw new AssertionError("concurrent formAt interference", failure.get());
    }

    // ---- overlapping spans: the descriptor sits inside the target ------

    @Test
    public void overlappingDescriptorAndTargetSpansResolveInnermost() {
        // ^{:tag T} (f)  —  the descriptor map [1,9) and the target
        // form [0,13) overlap in span but are siblings in the tree:
        // the descriptor is not the target's child. formAt must
        // resolve the overlap to the innermost containing form.
        ClojureIndex ix = ClojureReader.parse("^{:tag T} (f)");
        ClojureForm descriptor = ix.formAt(2);
        assertNotNull(descriptor);
        assertTrue(descriptor.isMetadataDescriptor());
        assertEquals(1, descriptor.start());
        assertEquals(9, descriptor.end());
        ClojureForm target = ix.formAt(10);
        assertNotNull(target);
        assertFalse(target.isMetadataDescriptor());
        assertEquals(0, target.start());
        assertEquals(13, target.end());
        // The overlap is real: the descriptor's span lies strictly
        // inside the target's span, yet the tree keeps them siblings.
        assertTrue(descriptor.start() > target.start()
                        && descriptor.end() < target.end(),
                "the spans overlap without a parent-child relation");
        assertSame(ix.root(), descriptor.parent());
        assertSame(ix.root(), target.parent());
        // Inside the descriptor the innermost form still wins.
        assertSame(descriptor, ix.formAt(5));
    }

    @Test
    public void formsListIsInOpenOrderParentBeforeChild() {
        // forms() is formIndex/open order: the root first, then each
        // form in the order it was opened, so a parent always
        // precedes its children.
        ClojureIndex ix = ClojureReader.parse("(a (b) c)");
        List<ClojureForm> forms = ix.forms();
        assertSame(ix.root(), forms.get(0));
        ClojureForm outer = ix.formAt(1);
        ClojureForm inner = ix.formAt(4);
        assertTrue(forms.indexOf(outer) < forms.indexOf(inner),
                "open order: the outer form is listed before its child");
        for (ClojureForm f : forms)
            assertEquals(forms.indexOf(f), f.formIndex(),
                    "the list position round-trips through formIndex()");
    }
}
