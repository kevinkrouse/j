/*
 * ClojureToken.java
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
 * Immutable UTF-16 token span {@code [start, end)} in a source snapshot.
 * Prefix operands are spans, not links to mutable parser state.
 *
 * Metadata records its descriptor and target separately; its ordinary operand
 * span equals the target. Missing spans are {@code -1}. When both exist,
 * {@code descriptorEnd <= targetStart}. Only EOF leaves missing operands
 * provisional; a terminating closer makes them invalid.
 */
public final class ClojureToken {
    public enum OperandKind {
        NONE,
        TOKEN,
        FORM
    }

    private final ClojureSource source;
    private final int index;
    private final int start;
    private final int end;
    private final ClojureTokenRole role;
    private final ClojureTokenState state;
    /** For OPEN/CLOSE: the delimiter character; NUL otherwise. */
    private final char delimiter;
    private final List<ClojureToken> prefixes;
    private final OperandKind operandKind;
    private final int operandStart;
    private final int operandEnd;
    private final int descriptorStart;
    private final int descriptorEnd;
    private final int targetStart;
    private final int targetEnd;
    private final boolean discarded;

    ClojureToken(ClojureSource source, int index, int start, int end,
            ClojureTokenRole role, ClojureTokenState state, char delimiter,
            List<ClojureToken> prefixes, OperandKind operandKind,
            int operandStart, int operandEnd,
            int descriptorStart, int descriptorEnd,
            int targetStart, int targetEnd, boolean discarded) {
        this(source, index, start, end, role, state, delimiter, prefixes, operandKind,
                operandStart, operandEnd, descriptorStart, descriptorEnd,
                targetStart, targetEnd, discarded, false);
    }

    private ClojureToken(ClojureSource source, int index, int start, int end,
            ClojureTokenRole role, ClojureTokenState state, char delimiter,
            List<ClojureToken> prefixes, OperandKind operandKind,
            int operandStart, int operandEnd,
            int descriptorStart, int descriptorEnd,
            int targetStart, int targetEnd, boolean discarded, boolean trustedLists) {
        this.source = source;
        this.index = index;
        this.start = start;
        this.end = end;
        this.role = role;
        this.state = state;
        this.delimiter = delimiter;
        this.prefixes = trustedLists ? prefixes : List.copyOf(prefixes);
        this.operandKind = operandKind;
        this.operandStart = operandStart;
        this.operandEnd = operandEnd;
        this.descriptorStart = descriptorStart;
        this.descriptorEnd = descriptorEnd;
        this.targetStart = targetStart;
        this.targetEnd = targetEnd;
        this.discarded = discarded;
    }

    static ClojureToken translated(ClojureSource source, ClojureToken local,
            int shift, int tokenBase, IntFunction<ClojureToken> tokenAt) {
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
        return new ClojureToken(source, local.index + tokenBase,
                local.start + shift, local.end + shift, local.role, local.state,
                local.delimiter, prefixes, local.operandKind,
                shifted(local.operandStart, shift), shifted(local.operandEnd, shift),
                shifted(local.descriptorStart, shift), shifted(local.descriptorEnd, shift),
                shifted(local.targetStart, shift), shifted(local.targetEnd, shift),
                local.discarded, true);
    }

    private static int shifted(int offset, int shift) {
        return offset < 0 ? offset : offset + shift;
    }

    public ClojureSource source() {
        return source;
    }

    public int index() {
        return index;
    }

    public int start() {
        return start;
    }

    public int end() {
        return end;
    }

    public ClojureTokenRole role() {
        return role;
    }

    public ClojureTokenState state() {
        return state;
    }

    public char delimiter() {
        return delimiter;
    }

    /** Decorating prefixes, outermost first; excludes prefixes consuming another construct. */
    public List<ClojureToken> prefixes() {
        return prefixes;
    }

    public boolean isPrefix() {
        return role.isPrefix();
    }

    public OperandKind operandKind() {
        return operandKind;
    }

    /** Missing operands use {@code -1} for both boundaries. */
    public int operandStart() {
        return operandStart;
    }

    public int operandEnd() {
        return operandEnd;
    }

    /** Metadata value span, distinct from the decorated target; {@code -1} if absent. */
    public int descriptorStart() {
        return descriptorStart;
    }

    public int descriptorEnd() {
        return descriptorEnd;
    }

    /** Decorated metadata target span; {@code -1} if absent. */
    public int targetStart() {
        return targetStart;
    }

    public int targetEnd() {
        return targetEnd;
    }

    public boolean hasDescriptor() {
        return descriptorStart >= 0;
    }

    public boolean hasTarget() {
        return targetStart >= 0;
    }

    /** Discarded source remains indexed but is excluded from motion targets. */
    public boolean isDiscarded() {
        return discarded;
    }

    public boolean isTrivia() {
        return role.isTrivia();
    }

    public boolean isProvisional() {
        return state == ClojureTokenState.PROVISIONAL;
    }

    public boolean isInvalid() {
        return state == ClojureTokenState.INVALID;
    }

    public String text() {
        return source.text(start, end);
    }

    /** Strict interior only: endpoints are safe edit boundaries, not token interiors. */
    public boolean containsOffset(int offset) {
        return start < offset && offset < end;
    }

    @Override
    public String toString() {
        return role + "[" + start + "," + end + ")"
                + (state == ClojureTokenState.COMPLETE ? "" : ":" + state);
    }
}
