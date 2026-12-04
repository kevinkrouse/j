/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.armedbear.j.Constants.REPAINT;
import static org.armedbear.j.StructuralEditing.Operation.*;

public final class SexpCommands {
    private SexpCommands() {}

    public static void forwardSexp(Editor editor) { move(editor, FORWARD_SEXP); }
    public static void backwardSexp(Editor editor) { move(editor, BACKWARD_SEXP); }
    public static void markSexp(Editor editor) { move(editor, MARK_SEXP); }
    public static void downList(Editor editor) { move(editor, DOWN_LIST); }
    public static void backwardUpList(Editor editor) { move(editor, BACKWARD_UP_LIST); }

    private static void move(Editor editor, StructuralEditing.Operation operation) {
        if (editor == null || editor.getDot() == null)
            return;
        Buffer buffer = editor.getBuffer();
        StructuralEditing backend = buffer.getMode().getStructuralEditing();
        if (!backend.supports(operation)) {
            editor.status(operation + " is not supported in " + buffer.getMode().getDisplayName());
            return;
        }
        long revision = buffer.getTextRevision();
        Position target = query(buffer, editor.getDot(), operation);
        if (target == null || revision != buffer.getTextRevision() || editor.getBuffer() != buffer) {
            editor.status("No complete form for " + operation);
            return;
        }
        if (operation == MARK_SEXP) {
            editor.addUndo(SimpleEdit.MOVE);
            editor.setMarkAtDot();
            editor.getDot().moveTo(target);
            editor.moveCaretToDotCol();
            editor.setUpdateFlag(REPAINT);
        } else {
            editor.moveDotTo(target);
        }
    }

    public static Position findContainingForm(Buffer buffer, Position position) {
        return buffer == null || position == null ? null : query(buffer, position, CONTAINING_FORM);
    }

    public static Position findContainingForm(Position position) {
        return findContainingForm(owningBuffer(position), position);
    }

    private static Position query(Buffer buffer, Position position, StructuralEditing.Operation operation) {
        try {
            buffer.lockRead();
        }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
        try {
            StructuralEditing backend = buffer.getMode().getStructuralEditing();
            return backend.supports(operation) && buffer.contains(position.getLine())
                    ? backend.move(buffer, position, operation) : null;
        }
        finally {
            buffer.unlockRead();
        }
    }

    private static Buffer owningBuffer(Position position) {
        if (position == null || position.getLine() == null)
            return null;
        // A Lisp mark contains only a Position; the active editor need not own its lines.
        Line first = position.getLine();
        while (first.previous() != null)
            first = first.previous();
        for (Editor editor : Editor.getEditorList()) {
            Buffer buffer = editor.getBuffer();
            if (buffer != null && buffer.getFirstLine() == first)
                return buffer;
        }
        for (Buffer buffer : Editor.getBufferList())
            if (buffer.getFirstLine() == first)
                return buffer;
        return null;
    }

    static boolean delete(Editor editor, boolean backward) {
        if (!editor.getBuffer().getEditInputPolicy().allowsAssists())
            return false;
        StructuralEditing backend = editor.getMode().getStructuralEditing();
        if (!backend.supports(backward ? DELETE_BACKWARD : DELETE_FORWARD))
            return false;
        if (!backward && editor.getMark() == null
                && editor.getDotOffset() == editor.getDotLine().length()
                && editor.getDisplay().getCaretCol() > editor.getBuffer()
                        .getCol(editor.getDotLine(), editor.getDotLine().length()))
            return false;
        return backend.delete(editor, backward);
    }

    static boolean wrapSelection(Editor editor, char opener, char closer) {
        if (!editor.getBuffer().getEditInputPolicy().allowsAssists())
            return false;
        StructuralEditing backend = editor.getMode().getStructuralEditing();
        return backend.supports(WRAP_SELECTION) && backend.wrapSelection(editor, opener, closer);
    }
}
