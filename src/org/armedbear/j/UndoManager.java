/*
 * UndoManager.java
 *
 * Copyright (C) 2002-2003 Peter Graves
 * Copyright (C) 2013-2026 Kevin Krouse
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

import javax.swing.undo.CompoundEdit;
import javax.swing.undo.UndoableEdit;

public final class UndoManager extends javax.swing.undo.UndoManager {
    @Override
    public synchronized void undo() {
        UndoableEdit edit = editToBeUndone();
        super.undo();
        if (edit instanceof UndoBoundary)
            super.undo();
    }

    @Override
    public synchronized void redo() {
        UndoableEdit edit = editToBeRedone();
        super.redo();
        if (edit instanceof UndoBoundary)
            super.redo();
    }

    /** The edit the last undo took back, which redo puts back next. */
    public synchronized UndoableEdit lastUndone() {
        return editToBeRedone();
    }

    /** The edit the last redo put back, which undo takes back next. */
    public synchronized UndoableEdit lastRedone() {
        return editToBeUndone();
    }

    public void appendUndoFold(Editor editor) {
        if (edits.size() > 0) {
            UndoFold undoFold = new UndoFold(editor);
            UndoableEdit lastEdit = edits.remove(edits.size() - 1);
            CompoundEdit compoundEdit = new CompoundEdit();
            compoundEdit.addEdit(lastEdit);
            compoundEdit.addEdit(undoFold);
            compoundEdit.end();
            edits.add(compoundEdit);
        }
    }

    /**
     * Shift every pending record's saved line geometry for an insertion of
     * {@code delta} lines before line {@code fromLine}, recursing into compound
     * edits. A protected buffer inserts asynchronous transcript output above
     * its live input without an undo record; the records describing that input
     * must move down so their saved line numbers and saved whole-buffer line
     * counts stay correct when undo or redo later runs.
     *
     * @return the number of records that could not be rebased (fold snapshots
     *         or unknown kinds), so the caller can avoid leaving them pending
     *         across the transcript write
     */
    public synchronized int rebasePending(int fromLine, int delta) {
        int unrebased = 0;
        for (UndoableEdit edit : edits)
            unrebased += rebaseEdit(edit, fromLine, delta);
        return unrebased;
    }

    private static int rebaseEdit(UndoableEdit edit, int fromLine, int delta) {
        if (edit instanceof RebaseableCompoundEdit compound) {
            int unrebased = 0;
            for (UndoableEdit child : compound.children())
                unrebased += rebaseEdit(child, fromLine, delta);
            return unrebased;
        }
        if (edit instanceof RebasableUndoEdit rebasable)
            return rebasable.rebaseLines(fromLine, delta) ? 0 : 1;
        // A record kind that cannot be rebased (a fold snapshot whose saved
        // geometry encodes whole-buffer layout) or a foreign compound edit
        // whose children cannot be enumerated.
        return 1;
    }
}
