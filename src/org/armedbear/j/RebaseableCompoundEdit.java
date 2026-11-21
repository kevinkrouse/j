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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.swing.undo.CompoundEdit;
import javax.swing.undo.UndoableEdit;

/**
 * A compound edit that keeps its own list of children so the undo traversal
 * can reach them. Swing's {@link CompoundEdit} stores children only in a
 * protected field that the module system does not open for reflection, so a
 * protected buffer that must rebase nested records needs a subclass that
 * exposes them.
 *
 * <p>{@link Buffer#beginCompoundEdit} creates these, so every compound edit a
 * protected buffer accumulates is enumerable by
 * {@link UndoManager#rebasePending}. A foreign {@code CompoundEdit} created
 * elsewhere (an incremental-find wrapper, say) cannot be enumerated and is
 * treated as non-rebaseable by the traversal.
 */
public final class RebaseableCompoundEdit extends CompoundEdit {
    /**
     * The child edits, in order. Reads Swing's own storage rather than a
     * parallel list: when {@code addEdit} hands a record to an open inner
     * compound, that record lives only in the inner compound, so the
     * rebase traversal reaches it once, not twice.
     */
    public List<UndoableEdit> children() {
        return Collections.unmodifiableList(new ArrayList<>(edits));
    }
}
