/*
 * EditInputPolicy.java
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

package org.armedbear.j;

/**
 * A buffer-owned policy describing where user edits may land and how they
 * behave. Ordinary buffers allow every edit with ordinary semantics. A
 * protected buffer — an interactive REPL — confines edits to its live input
 * area and switches that area between {@link Mode#CODE} and
 * {@link Mode#RAW_STDIN}.
 *
 * <p>The policy is consulted by the core insertion, deletion, newline,
 * indentation, kill, paste and completion coordinators before any partial
 * mutation or undo record is created, so a rejected edit leaves the buffer and
 * its undo history untouched. It is an edit-boundary policy for all user
 * mutation paths, not just electric-pair entry points.
 */
public interface EditInputPolicy {
    /**
     * The behavior class of the editable area.
     *
     * <ul>
     *   <li>{@link #ORDINARY} — a normal buffer: every edit allowed, ordinary
     *       pairing, indentation and completion.</li>
     *   <li>{@link #CODE} — the REPL's editable code input: pairing,
     *       indentation and completion apply, but only inside the input range.</li>
     *   <li>{@link #RAW_STDIN} — the REPL is awaiting runtime input: the input
     *       range accepts raw text with no pairing, indentation, completion or
     *       structural editing.</li>
     * </ul>
     */
    enum Mode {
        ORDINARY,
        CODE,
        RAW_STDIN
    }

    /** The policy for ordinary buffers: everything allowed, ordinary behavior. */
    EditInputPolicy ORDINARY = new EditInputPolicy() {
        @Override
        public Mode mode() {
            return Mode.ORDINARY;
        }

        @Override
        public boolean allowsEdit(Position start, Position end) {
            return true;
        }

        @Override
        public String toString() {
            return "EditInputPolicy.ORDINARY";
        }
    };

    /** The behavior class of the editable area. */
    Mode mode();

    /**
     * Whether a user edit whose effective footprint spans {@code [start, end)}
     * is permitted. A pure insertion passes {@code start == end} at the
     * insertion point; a replacement or deletion passes the whole span it
     * would remove or overwrite. Implementations must reject any span that
     * touches protected text, so the caller can refuse before mutating.
     *
     * @param start the beginning of the affected span
     * @param end   the end of the affected span (may equal {@code start})
     * @return true if the edit may proceed
     */
    boolean allowsEdit(Position start, Position end);

    /** Whether language completion may run in the current mode. */
    default boolean allowsCompletion() {
        return mode() != Mode.RAW_STDIN;
    }

    /** Whether indentation may run in the current mode. */
    default boolean allowsIndentation() {
        return mode() != Mode.RAW_STDIN;
    }

    /** Whether electric/auto pairing may run in the current mode. */
    default boolean allowsPairing() {
        return mode() != Mode.RAW_STDIN;
    }

    /** Whether structural (sexp) editing may run in the current mode. */
    default boolean allowsStructuralEditing() {
        return mode() != Mode.RAW_STDIN;
    }
}
