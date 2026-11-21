/*
 * UndoLineEdit.java
 *
 * Copyright (C) 2002-2003 Peter Graves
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

import static org.armedbear.j.Constants.*;

import javax.swing.undo.AbstractUndoableEdit;
import javax.swing.undo.UndoableEdit;

public class UndoLineEdit extends AbstractUndoableEdit implements UndoableEdit, RebasableUndoEdit {
    private final Buffer buffer;
    private int changeLineNumber;
    private final State preState;
    private State postState;

    @Override
    public boolean rebaseLines(int fromLine, int delta) {
        if (changeLineNumber >= fromLine)
            changeLineNumber += delta;
        preState.rebaseLines(fromLine, delta);
        if (postState != null)
            postState.rebaseLines(fromLine, delta);
        return true;
    }

    public UndoLineEdit(Editor editor) {
        buffer = editor.getBuffer();
        changeLineNumber = editor.getDot().lineNumber();
        preState = new State(editor);
    }

    public UndoLineEdit(Buffer buffer, Line line) {
        this.buffer = buffer;
        changeLineNumber = line.lineNumber();
        preState = new State(buffer);
    }

    @Override
    public boolean addEdit(UndoableEdit edit) {
        if (edit instanceof UndoLineEdit e) {
            if (e.changeLineNumber == this.changeLineNumber)
                return true;
        }
        return false;
    }

    @Override
    public void undo() {
        super.undo();
        final Editor editor = Editor.currentEditor();
        Debug.assertTrue(editor.getBuffer() == buffer);
        // An edit made without the editor leaves the caret to an UndoMove
        // of its own. Until that runs the caret may be past the end of a
        // line already put back, so it is not this edit's to record.
        postState = preState.dotLineNumber < 0
            ? new State(buffer)
            : new State(editor);
        preState.restoreState(editor);
        editor.setUpdateFlag(REFRAME);

        if (postState.modificationCount != preState.modificationCount) {
            // Buffer was changed.
            buffer.invalidate();
            Sidebar.setUpdateFlagInAllFrames(
                SIDEBAR_MODIFIED_BUFFER_COUNT |
                    SIDEBAR_REPAINT_BUFFER_LIST
            );
            Sidebar.repaintBufferListInAllFrames();
        }
    }

    @Override
    public void redo() {
        super.redo();
        final Editor editor = Editor.currentEditor();
        Debug.assertTrue(editor.getBuffer() == buffer);
        postState.restoreState(editor);
        editor.setUpdateFlag(REFRAME);

        if (postState.modificationCount != preState.modificationCount) {
            // Buffer was changed.
            buffer.invalidate();
            Sidebar.setUpdateFlagInAllFrames(
                SIDEBAR_MODIFIED_BUFFER_COUNT |
                    SIDEBAR_REPAINT_BUFFER_LIST
            );
            Sidebar.repaintBufferListInAllFrames();
        }
    }

    private class State {
        int dotLineNumber;
        final int dotOffset;
        int markLineNumber;
        final int markOffset;
        final int absCaretCol;
        final boolean isColumnSelection;
        final int modificationCount;
        final boolean modified;
        final Line line;

        void rebaseLines(int fromLine, int delta) {
            if (dotLineNumber >= fromLine)
                dotLineNumber += delta;
            if (markLineNumber >= fromLine)
                markLineNumber += delta;
        }

        State(Editor editor) {
            final Line dotLine = editor.getDotLine();
            dotLineNumber = dotLine.lineNumber();
            final int length = dotLine.length();
            final int offset = editor.getDotOffset();
            if (offset > length)
                Debug.bug();
            dotOffset = offset > length ? length : offset;
            absCaretCol = editor.getAbsoluteCaretCol();
            Position mark = editor.getMark();
            if (mark != null) {
                markLineNumber = mark.lineNumber();
                markOffset = mark.getOffset();
            } else {
                markLineNumber = -1;
                markOffset = -1;
            }
            isColumnSelection = editor.isColumnSelection();
            final Buffer buffer = editor.getBuffer();
            modificationCount = buffer.getModCount();
            modified = buffer.isModified();
            line = buffer.getLine(changeLineNumber).copy();
        }

        State(Buffer buffer) {
            dotLineNumber = -1;
            dotOffset = -1;
            absCaretCol = -1;
            markLineNumber = -1;
            markOffset = -1;
            isColumnSelection = false;
            modificationCount = buffer.getModCount();
            modified = buffer.isModified();
            line = buffer.getLine(changeLineNumber).copy();
        }

        void restoreState(Editor editor) {
            Debug.assertTrue(editor.getBuffer() == buffer);
            Debug.assertTrue(changeLineNumber >= 0);

            if (!buffer.isWriteLocked())
                Debug.bug();
            Line changeLine = buffer.getLine(changeLineNumber);
            changeLine.copy(line);
            Editor.updateInAllEditors(changeLine);

            buffer.setModCount(modificationCount);

            boolean wasMarked = editor.getMark() != null;
            editor.updateDotLine();
            editor.setDot(dotLineNumber, dotOffset);
            if (dotOffset > editor.getDotLine().length()) {
                Debug.bug();
                editor.getDot().setOffset(editor.getDotLine().length());
            }
            if (markLineNumber >= 0) {
                editor.setMark(markLineNumber, markOffset);
                editor.setColumnSelection(isColumnSelection);
            } else
                editor.setMark(null);
            editor.updateDotLine();
            final Display display = editor.getDisplay();
            if (absCaretCol >= 0)
                display.setCaretCol(absCaretCol - display.getShift());
            if (wasMarked || editor.getMark() != null)
                display.setUpdateFlag(REPAINT);
        }
    }
}
