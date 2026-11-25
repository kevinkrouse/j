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
 * A buffer-owned policy describing where user edits may land. Ordinary buffers
 * allow every edit. A protected buffer (an interactive REPL) confines edits to
 * its live input area.
 *
 * <p>User-edit commands must check their effective footprint before changing
 * text or recording undo. Internal transcript writes are not user edits.
 */
public interface EditInputPolicy {
    /** The policy for ordinary buffers: every edit allowed. */
    EditInputPolicy ORDINARY = new EditInputPolicy() {
        @Override
        public boolean allowsEdit(Position start, Position end) {
            return true;
        }

        @Override
        public String toString() {
            return "EditInputPolicy.ORDINARY";
        }
    };

    /**
     * Whether a user edit whose effective footprint spans {@code [start, end)}
     * is permitted. A pure insertion passes {@code start == end} at the
     * insertion point; a replacement or deletion passes the whole span it
     * would remove or overwrite. Implementations must reject any span that
     * touches protected text.
     *
     * @param start the beginning of the affected span
     * @param end   the end of the affected span (may equal {@code start})
     * @return true if the edit may proceed
     */
    boolean allowsEdit(Position start, Position end);

    /**
     * Whether language assists (completion, electric pairing, reindentation,
     * structural editing) apply. False where the editable text is not code,
     * such as raw input a running program is reading.
     */
    default boolean allowsAssists() {
        return true;
    }
}
