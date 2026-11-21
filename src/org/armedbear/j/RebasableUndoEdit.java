/*
 * RebasableUndoEdit.java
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
 * An undo record whose saved geometry can be shifted when lines are inserted
 * above it. A protected buffer (an interactive REPL) inserts asynchronous
 * transcript output above the live input without an undo record; every pending
 * record that describes edits inside that input must move down by the inserted
 * line count, or its saved line numbers and saved whole-buffer line counts
 * would point at the wrong lines when undo or redo later runs.
 *
 * <p>The shift is a pure insertion of {@code delta} lines before the line
 * currently numbered {@code fromLine}. Every saved line number at or below
 * {@code fromLine} is left alone; every saved line number at or after it moves
 * by {@code delta}. A saved whole-buffer line count also grows by {@code delta}
 * so a range computed as {@code currentCount - savedCount} stays correct.
 *
 * <p>A record that cannot be rebased — one whose saved geometry encodes
 * whole-buffer layout that a single insertion cannot shift, such as a fold
 * snapshot — does not implement this interface. The traversal reports it so the
 * caller can avoid leaving it pending across a transcript write.
 */
public interface RebasableUndoEdit {
    /**
     * Shift this record's saved line geometry for an insertion of {@code delta}
     * lines before line {@code fromLine}.
     *
     * @param fromLine the line number the insertion begins before
     * @param delta    the number of lines inserted (positive)
     * @return true if rebased; false if this record cannot be rebased
     */
    boolean rebaseLines(int fromLine, int delta);
}
