/*
 * ClojureFlatIndex.java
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
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j.mode.clojure;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Flat immutable index with source-ordered forms and max-end span lookup. */
final class ClojureFlatIndex extends ClojureIndex {
    private final ClojureSource source;
    private final List<ClojureToken> tokens;
    private final List<ClojureForm> forms;
    private final ClojureForm root;
    private final List<ClojureForm> byStart;
    // Descending starts at a shared end make backward motion choose the outermost form.
    private final List<ClojureForm> byEnd;
    private final List<ClojureForm> topLevelForms;
    // Start order plus maximum ends handles overlapping metadata spans.
    private final ClojureForm[] allByStart;
    private final int[] allStarts;
    private final int[] maxEnd;
    private final int treeBase;
    private final int visitCount;
    private final long charsConsumed;
    private final long operationCount;
    private final boolean inputComplete;
    private final boolean hasErrors;

    ClojureFlatIndex(ClojureSource source, List<ClojureToken> tokens, List<RawForm> rawForms,
            int visitCount, long charsConsumed, long operationCount,
            boolean inputComplete, boolean hasErrors) {
        this.source = source;
        this.tokens = List.copyOf(tokens);
        long work = operationCount + tokens.size();
        ClojureForm[] byIndex = new ClojureForm[rawForms.size()];
        for (RawForm r : rawForms) {
            int[] childIdx = r.childIndices();
            ClojureForm[] children = new ClojureForm[childIdx.length];
            for (int i = 0; i < childIdx.length; ++i)
                children[i] = byIndex[childIdx[i]];
            int[] prefixIdx = r.prefixTokenIndices();
            List<ClojureToken> prefixTokens = new ArrayList<>(prefixIdx.length);
            for (int tokenIndex : prefixIdx)
                prefixTokens.add(tokens.get(tokenIndex));
            byIndex[r.formIndex()] = new ClojureForm(this, source, r.formIndex(), r.parentIndex(),
                    r.start(), r.end(),
                    r.openTokenIndex() >= 0 ? tokens.get(r.openTokenIndex()) : null,
                    r.closeTokenIndex() >= 0 ? tokens.get(r.closeTokenIndex()) : null,
                    List.of(children), prefixTokens, r.state(), r.discarded(),
                    r.metadataDescriptor(), r.setLiteral(), r.anonymousFunction(),
                    r.oddMapEntries());
            work += 1L + childIdx.length + prefixIdx.length;
        }
        this.forms = Collections.unmodifiableList(Arrays.asList(byIndex));
        this.root = byIndex[0];
        this.visitCount = visitCount;
        this.charsConsumed = charsConsumed;
        this.inputComplete = inputComplete;
        this.hasErrors = hasErrors;
        int n = byIndex.length - 1;
        boolean[] excluded = new boolean[byIndex.length];
        for (int i = 1; i < byIndex.length; ++i) {
            ClojureForm form = byIndex[i];
            excluded[i] = excluded[form.parent().formIndex()]
                    || form.isDiscarded() || form.isMetadataDescriptor();
            ++work;
        }
        ClojureForm[] closeOrder = new ClojureForm[n];
        int at = 0;
        for (RawForm raw : rawForms) {
            if (raw.formIndex() != 0)
                closeOrder[at++] = byIndex[raw.formIndex()];
            ++work;
        }
        this.allByStart = new ClojureForm[n];
        int[] counts = n == 0 ? new int[0] : new int[source.length() + 2];
        if (n != 0)
            work += orderByOffset(closeOrder, allByStart, counts, false);
        List<ClojureForm> motion = new ArrayList<>();
        for (ClojureForm form : allByStart) {
            if (!excluded[form.formIndex()])
                motion.add(form);
            ++work;
        }
        this.byStart = List.copyOf(motion);
        ClojureForm[] reverseMotion = new ClojureForm[motion.size()];
        for (int i = 0; i < reverseMotion.length; ++i) {
            reverseMotion[i] = motion.get(motion.size() - 1 - i);
            ++work;
        }
        ClojureForm[] endOrder = new ClojureForm[reverseMotion.length];
        if (endOrder.length != 0)
            work += orderByOffset(reverseMotion, endOrder, counts, true);
        this.byEnd = List.of(endOrder);
        List<ClojureForm> top = new ArrayList<>();
        for (ClojureForm child : root.children()) {
            if (!excluded[child.formIndex()])
                top.add(child);
            ++work;
        }
        this.topLevelForms = List.copyOf(top);
        this.allStarts = new int[n];
        for (int i = 0; i < n; ++i) {
            this.allStarts[i] = allByStart[i].start();
            ++work;
        }
        int base = 1;
        while (base < n)
            base <<= 1;
        this.treeBase = base;
        this.maxEnd = new int[2 * base];
        for (int i = 0; i < n; ++i) {
            this.maxEnd[base + i] = allByStart[i].end();
            ++work;
        }
        for (int i = base - 1; i > 0; --i) {
            this.maxEnd[i] = Math.max(this.maxEnd[2 * i], this.maxEnd[2 * i + 1]);
            ++work;
        }
        this.operationCount = work;
    }

    // Stable counting preserves close-order end ties when ordering starts.
    private static long orderByOffset(ClojureForm[] input, ClojureForm[] output,
            int[] counts, boolean byEnd) {
        Arrays.fill(counts, 0);
        for (ClojureForm form : input)
            ++counts[(byEnd ? form.end() : form.start()) + 1];
        for (int i = 1; i < counts.length; ++i)
            counts[i] += counts[i - 1];
        for (ClojureForm form : input)
            output[counts[byEnd ? form.end() : form.start()]++] = form;
        return 2L * counts.length - 1 + 2L * input.length;
    }

    /** The snapshot this index was built from. */
    public ClojureSource source() {
        return source;
    }

    /** The text revision the snapshot was taken at; 0 when not buffer-backed. */
    public long revision() {
        return source.revision();
    }

    /** Number of UTF-16 code units indexed. */
    public int length() {
        return source.length();
    }

    /** The whole token stream, in source order. Unmodifiable. */
    public List<ClojureToken> tokens() {
        return tokens;
    }

    /** The synthetic root form whose children are the top-level forms. */
    public ClojureForm root() {
        return root;
    }

    /**
     * A form by its position in the index's form list. The root is at
     * index 0; {@link ClojureForm#formIndex()} round-trips through
     * this. Unmodifiable.
     */
    public ClojureForm formByIndex(int formIndex) {
        return forms.get(formIndex);
    }

    /**
     * Every form in the tree, root first, in {@code formIndex} order:
     * the order forms were opened (preorder), so a parent always
     * precedes its children. Not close order — the reader closes
     * children first, but the published list is indexed by
     * formIndex so {@link #formByIndex} is a direct lookup and
     * {@link ClojureForm#formIndex()} round-trips. Unmodifiable.
     */
    public List<ClojureForm> forms() {
        return forms;
    }

    /**
     * The top-level forms: the root's children that are neither
     * discarded nor metadata descriptors. Cached at construction;
     * every call returns the same unmodifiable list.
     */
    public List<ClojureForm> topLevelForms() {
        return topLevelForms;
    }

    /**
     * The innermost form whose span contains {@code offset}, including
     * discarded forms and metadata descriptors. Null when
     * {@code offset} is outside every form (top-level trivia) or out
     * of range.
     *
     * <p>O(log n) span comparisons: the innermost containing form is
     * the one with the greatest {@code start} among the forms that
     * contain the offset, so this binary-searches for the rightmost
     * entry with {@code start <= offset} and then walks the segment
     * tree of maximum ends for the rightmost of those with
     * {@code end > offset}. A level holding thousands of siblings
     * costs the same as one holding two, and the overlapping
     * descriptor/target spans of metadata constructs resolve to the
     * innermost form without any per-sibling inspection.
     */
    public ClojureForm formAt(int offset) {
        return lookup(offset, null);
    }

    FormAtResult formAtCounted(int offset) {
        int[] comparisons = new int[1];
        ClojureForm form = lookup(offset, comparisons);
        return new FormAtResult(form, comparisons[0]);
    }

    private ClojureForm lookup(int offset, int[] comparisons) {
        if (offset < 0 || offset >= source.length())
            return null;
        int lo = 0;
        int hi = allStarts.length - 1;
        int r = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (comparisons != null)
                ++comparisons[0];
            if (allStarts[mid] <= offset) {
                r = mid;
                lo = mid + 1;
            }
            else {
                hi = mid - 1;
            }
        }
        if (r < 0)
            return null;
        int found = rightmostAbove(1, 0, treeBase - 1, 0, r, offset, comparisons);
        return found < 0 ? null : allByStart[found];
    }

    /**
     * Rightmost index in {@code [ql, qr]} whose form end exceeds
     * {@code threshold}, via the max-end segment tree; -1 when none.
     * Each visited node costs one max-end comparison, and the
     * right-first descent prunes whole subtrees, so the walk is
     * O(log n) regardless of how many forms share the range.
     */
    private int rightmostAbove(int node, int nl, int nr, int ql, int qr, int threshold,
            int[] comparisons) {
        if (comparisons != null)
            ++comparisons[0];
        if (qr < nl || nr < ql || maxEnd[node] <= threshold)
            return -1;
        if (nl == nr)
            return nl;
        int mid = (nl + nr) >>> 1;
        int right = rightmostAbove(2 * node + 1, mid + 1, nr, ql, qr, threshold, comparisons);
        if (right >= 0)
            return right;
        return rightmostAbove(2 * node, nl, mid, ql, qr, threshold, comparisons);
    }

    /**
     * The nearest motion form entirely before {@code offset}: the one
     * with the greatest {@code end} that is {@code <= offset}. Null
     * when none.
     *
     * <p>Tie ordering: several forms can share an end — unclosed
     * nested forms all close at the end of input. {@code byEnd} sorts
     * ties by descending start, so the last entry at a shared
     * boundary is the outermost form, and a backward motion at that
     * boundary deterministically lands on the outermost complete
     * motion unit rather than an arbitrary stable-sort tie.
     */
    public ClojureForm formBefore(int offset) {
        int lo = 0;
        int hi = byEnd.size() - 1;
        ClojureForm best = null;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (byEnd.get(mid).end() <= offset) {
                best = byEnd.get(mid);
                lo = mid + 1;
            }
            else {
                hi = mid - 1;
            }
        }
        return best;
    }

    /**
     * The nearest motion form starting at or after {@code offset}:
     * the one with the least {@code start} that is {@code >= offset}.
     * Null when none. Discarded data and metadata descriptors are not
     * motion forms.
     */
    public ClojureForm formAfter(int offset) {
        int lo = 0;
        int hi = byStart.size() - 1;
        ClojureForm best = null;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (byStart.get(mid).start() >= offset) {
                best = byStart.get(mid);
                hi = mid - 1;
            }
            else {
                lo = mid + 1;
            }
        }
        return best;
    }

    /**
     * The token containing {@code offset} ({@code start <= offset < end}),
     * or null at or past the end of input.
     */
    public ClojureToken tokenAt(int offset) {
        if (offset < 0 || offset >= source.length())
            return null;
        int lo = 0;
        int hi = tokens.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            ClojureToken t = tokens.get(mid);
            if (t.end() <= offset)
                lo = mid + 1;
            else if (t.start() > offset)
                hi = mid - 1;
            else
                return t;
        }
        return null;
    }

    /** The token whose span ends exactly at {@code offset}, or null. */
    public ClojureToken tokenEndingAt(int offset) {
        ClojureToken t = tokenAt(offset);
        // The token ending at `offset` is the one just before the token
        // that contains `offset` (or the last token, past the end).
        int prev = (t == null ? tokens.size() : t.index()) - 1;
        if (prev < 0)
            return null;
        ClojureToken candidate = tokens.get(prev);
        return candidate.end() == offset ? candidate : null;
    }

    /** The token whose span starts exactly at {@code offset}, or null. */
    public ClojureToken tokenStartingAt(int offset) {
        ClojureToken t = tokenAt(offset);
        return t != null && t.start() == offset ? t : null;
    }

    /**
     * Whether the reader would have blocked on this input: no unclosed
     * form and no token still growing. Errors (a bad escape, a mismatched
     * closer) do not make input incomplete; they are reported by
     * {@link #hasErrors()}.
     */
    public boolean isInputComplete() {
        return inputComplete;
    }

    /** Whether the parse found any error-state form or token. */
    public boolean hasErrors() {
        return hasErrors;
    }

    /** Token-count consistency check, not a complexity measure. */
    public int visitCount() {
        return visitCount;
    }

    /** Number of source code units consumed; token tiling is checked separately. */
    public long charsConsumed() {
        return charsConsumed;
    }

    /** Counted parser and index-construction work, used by deterministic scaling guards. */
    public long operationCount() {
        return operationCount;
    }
}
