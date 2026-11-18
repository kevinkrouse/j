/*
 * ClojureForm.java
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

import java.util.AbstractList;
import java.util.List;
import java.util.function.IntFunction;

/**
 * Immutable delimited span, including decorating prefixes. An unclosed form
 * ends at the snapshot's end; discarded forms remain indexed for source edits.
 */
public final class ClojureForm {
    private final ClojureIndex index;
    private final ClojureSource source;
    private final int formIndex;
    private final int parentIndex;
    private final int start;
    private final int end;
    private final ClojureToken open;
    private final ClojureToken close;
    private final List<ClojureForm> children;
    private final List<ClojureToken> prefixes;
    private final ClojureFormState state;
    private final boolean discarded;
    private final boolean metadataDescriptor;
    private final boolean setLiteral;
    private final boolean anonymousFunction;
    private final boolean oddMapEntries;

    ClojureForm(ClojureIndex index, ClojureSource source, int formIndex, int parentIndex,
            int start, int end, ClojureToken open, ClojureToken close,
            List<ClojureForm> children, List<ClojureToken> prefixes,
            ClojureFormState state, boolean discarded, boolean metadataDescriptor,
            boolean setLiteral, boolean anonymousFunction, boolean oddMapEntries) {
        this(index, source, formIndex, parentIndex, start, end, open, close,
                children, prefixes, state, discarded, metadataDescriptor,
                setLiteral, anonymousFunction, oddMapEntries, false);
    }

    private ClojureForm(ClojureIndex index, ClojureSource source, int formIndex, int parentIndex,
            int start, int end, ClojureToken open, ClojureToken close,
            List<ClojureForm> children, List<ClojureToken> prefixes,
            ClojureFormState state, boolean discarded, boolean metadataDescriptor,
            boolean setLiteral, boolean anonymousFunction, boolean oddMapEntries,
            boolean trustedLists) {
        this.index = index;
        this.source = source;
        this.formIndex = formIndex;
        this.parentIndex = parentIndex;
        this.start = start;
        this.end = end;
        this.open = open;
        this.close = close;
        this.children = trustedLists ? children : List.copyOf(children);
        this.prefixes = trustedLists ? prefixes : List.copyOf(prefixes);
        this.state = state;
        this.discarded = discarded;
        this.metadataDescriptor = metadataDescriptor;
        this.setLiteral = setLiteral;
        this.anonymousFunction = anonymousFunction;
        this.oddMapEntries = oddMapEntries;
    }

    static ClojureForm translated(ClojureIndex owner, ClojureForm local,
            int shift, int formBase, IntFunction<ClojureToken> tokenAt,
            IntFunction<ClojureForm> formAt) {
        if (local.formIndex == 0)
            return owner.root();
        List<ClojureForm> children = local.children.isEmpty() ? List.of() : new AbstractList<>() {
            @Override
            public ClojureForm get(int index) {
                return formAt.apply(local.children.get(index).formIndex());
            }

            @Override
            public int size() {
                return local.children.size();
            }
        };
        List<ClojureToken> prefixes = local.prefixes.isEmpty() ? List.of() : new AbstractList<>() {
            @Override
            public ClojureToken get(int index) {
                return tokenAt.apply(local.prefixes.get(index).index());
            }

            @Override
            public int size() {
                return local.prefixes.size();
            }
        };
        return new ClojureForm(owner, owner.source(), local.formIndex + formBase,
                local.parentIndex == 0 ? 0 : local.parentIndex + formBase,
                local.start + shift, local.end + shift,
                local.open == null ? null : tokenAt.apply(local.open.index()),
                local.close == null ? null : tokenAt.apply(local.close.index()),
                children, prefixes, local.state, local.discarded, local.metadataDescriptor,
                local.setLiteral, local.anonymousFunction, local.oddMapEntries, true);
    }

    static ClojureForm globalRoot(ClojureIndex owner, List<ClojureForm> children) {
        return new ClojureForm(owner, owner.source(), 0, -1, 0, owner.length(),
                null, null, children, List.of(), ClojureFormState.COMPLETE,
                false, false, false, false, false, true);
    }

    public ClojureSource source() {
        return source;
    }

    public int formIndex() {
        return formIndex;
    }

    /** First code unit: the opening delimiter, or the outermost prefix token. */
    public int start() {
        return start;
    }

    /** One past the last code unit: the closer, or the end of indexed input. */
    public int end() {
        return end;
    }

    /** The form this one is nested in, or null at the top level. */
    public ClojureForm parent() {
        return parentIndex < 0 ? null : index.formByIndex(parentIndex);
    }

    /** Null only for the synthetic root. */
    public ClojureToken open() {
        return open;
    }

    /** The closing delimiter token; null when incomplete. */
    public ClojureToken close() {
        return close;
    }

    /** Directly nested forms, in source order. Unmodifiable. */
    public List<ClojureForm> children() {
        return children;
    }

    /** Decorating prefixes, outermost first. */
    public List<ClojureToken> prefixes() {
        return prefixes;
    }

    /** COMPLETE, INCOMPLETE (no closer) or ERROR (mismatched closer). */
    public ClojureFormState state() {
        return state;
    }

    public boolean isComplete() {
        return state == ClojureFormState.COMPLETE;
    }

    public boolean isIncomplete() {
        return state == ClojureFormState.INCOMPLETE;
    }

    public boolean isError() {
        return state == ClojureFormState.ERROR;
    }

    public boolean isDiscarded() {
        return discarded;
    }

    /** Descriptors remain locatable but are not independent motion targets. */
    public boolean isMetadataDescriptor() {
        return metadataDescriptor;
    }

    public boolean isSetLiteral() {
        return setLiteral;
    }

    public boolean isAnonymousFunction() {
        return anonymousFunction;
    }

    /** Separate from delimiter errors so a closed odd map remains locatable. */
    public boolean isOddMapEntries() {
        return oddMapEntries;
    }

    public char delimiter() {
        return open != null ? open.delimiter() : '\0';
    }

    public String text() {
        return source().text(start, end);
    }

    public boolean containsOffset(int offset) {
        return start <= offset && offset < end;
    }

    @Override
    public String toString() {
        return "form[" + start + "," + end + ")" + delimiter()
                + (discarded ? " discarded" : "")
                + (metadataDescriptor ? " descriptor" : "") + " " + state;
    }
}
