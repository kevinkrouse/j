/*
 * RebaseableCompoundEdit.java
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

import javax.swing.undo.CompoundEdit;
import javax.swing.undo.UndoableEdit;

/** A compound edit rebases its children using Swing's protected edit list. */
public final class RebaseableCompoundEdit extends CompoundEdit implements RebasableUndoEdit {

    @Override
    public boolean rebaseLines(int fromLine, int delta) {
        boolean rebased = true;
        for (UndoableEdit edit : edits) {
            if (edit instanceof UndoBoundary)
                continue;
            if (edit instanceof RebasableUndoEdit rebasable) {
                if (!rebasable.rebaseLines(fromLine, delta))
                    rebased = false;
            } else {
                rebased = false;
            }
        }
        return rebased;
    }
}
