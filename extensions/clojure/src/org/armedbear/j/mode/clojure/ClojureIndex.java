/*
 * ClojureIndex.java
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

import java.util.List;

/**
 * Immutable UTF-16 source index. Tokens tile the source; form spans are
 * half-open and retain incomplete forms, discarded data and metadata descriptors.
 * Motion queries exclude discarded/descriptor subtrees; {@link #formAt} does not.
 */
public abstract class ClojureIndex {
    private volatile ClojureForms logicalForms;

    final ClojureForms logicalForms() {
        ClojureForms result = logicalForms;
        if (result == null) {
            synchronized (this) {
                result = logicalForms;
                if (result == null)
                    logicalForms = result = new ClojureForms(this);
            }
        }
        return result;
    }

    /** Close order lets parents receive fully constructed immutable children. */
    record RawForm(int formIndex, int parentIndex, int start, int end,
            int openTokenIndex, int closeTokenIndex, int[] childIndices,
            int[] prefixTokenIndices, ClojureFormState state, boolean discarded,
            boolean metadataDescriptor, boolean setLiteral, boolean anonymousFunction,
            boolean oddMapEntries) {
    }

    /** Lookup result and call-local span comparisons, with no shared mutable tally. */
    record FormAtResult(ClojureForm form, int comparisons) {
    }

    /** The snapshot this index was built from. */
    public abstract ClojureSource source();

    /** The snapshot's text revision; 0 when not buffer-backed. */
    public abstract long revision();

    /** Number of UTF-16 code units indexed. */
    public abstract int length();

    /** The unmodifiable token stream, in source order. */
    public abstract List<ClojureToken> tokens();

    /** The synthetic root whose children are the top-level forms. */
    public abstract ClojureForm root();

    /** A form by its formIndex, with the root at 0. */
    public abstract ClojureForm formByIndex(int formIndex);

    /** All forms, root first in preorder/formIndex order; unmodifiable. */
    public abstract List<ClojureForm> forms();

    /** Root children excluding discarded forms and metadata descriptors; unmodifiable. */
    public abstract List<ClojureForm> topLevelForms();

    /**
     * The innermost non-root form with {@code start <= offset < end}, including
     * discarded forms and descriptors; null for top-level trivia or out-of-range offsets.
     */
    public abstract ClojureForm formAt(int offset);

    /** The same lookup as formAt, with call-local span-comparison accounting. */
    abstract FormAtResult formAtCounted(int offset);

    /**
     * The motion form with the greatest {@code end <= offset}, or null;
     * shared ends select the outermost form.
     */
    public abstract ClojureForm formBefore(int offset);

    /** The motion form with the least {@code start >= offset}, or null. */
    public abstract ClojureForm formAfter(int offset);

    /** The token with {@code start <= offset < end}, or null outside the source. */
    public abstract ClojureToken tokenAt(int offset);

    /** The token whose span ends exactly at offset, or null. */
    public abstract ClojureToken tokenEndingAt(int offset);

    /** The token whose span starts exactly at offset, or null. */
    public abstract ClojureToken tokenStartingAt(int offset);

    /** Whether no form is unclosed and no token is still growing; errors alone do not block input. */
    public abstract boolean isInputComplete();

    /** Whether parsing found any error-state form or token. */
    public abstract boolean hasErrors();

    /** Token-count consistency check, not a complexity measure. */
    public abstract int visitCount();

    /** Source code units consumed; token tiling is checked separately. */
    public abstract long charsConsumed();

    /** Counted parser and index-construction work for deterministic scaling guards. */
    public abstract long operationCount();
}
