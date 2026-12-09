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

    public static void slurpForward(Editor editor) { edit(editor, SLURP_FORWARD); }
    public static void slurpBackward(Editor editor) { edit(editor, SLURP_BACKWARD); }
    public static void barfForward(Editor editor) { edit(editor, BARF_FORWARD); }
    public static void barfBackward(Editor editor) { edit(editor, BARF_BACKWARD); }
    public static void raiseSexp(Editor editor) { edit(editor, RAISE_SEXP); }
    public static void spliceSexp(Editor editor) { edit(editor, SPLICE_SEXP); }
    public static void spliceKillingForward(Editor editor) { edit(editor, SPLICE_KILLING_FORWARD); }
    public static void spliceKillingBackward(Editor editor) { edit(editor, SPLICE_KILLING_BACKWARD); }
    public static void splitSexp(Editor editor) { edit(editor, SPLIT_SEXP); }
    public static void joinSexp(Editor editor) { edit(editor, JOIN_SEXP); }
    public static void wrapParens(Editor editor) { edit(editor, WRAP_PARENS); }
    public static void wrapBrackets(Editor editor) { edit(editor, WRAP_BRACKETS); }
    public static void wrapBraces(Editor editor) { edit(editor, WRAP_BRACES); }
    public static void wrapQuotes(Editor editor) { edit(editor, WRAP_QUOTES); }

    public static void structuralBackspace(Editor editor) {
        if (supportsEdit(editor, DELETE_BACKWARD))
            EditCommands.backspace(editor);
    }

    public static void structuralDelete(Editor editor) {
        if (supportsEdit(editor, DELETE_FORWARD))
            EditCommands.delete(editor);
    }

    private static boolean supportsEdit(Editor editor, StructuralEditing.Operation operation) {
        Buffer buffer = editor.getBuffer();
        if (buffer.getEditInputPolicy().allowsAssists() && buffer.getMode().getStructuralEditing().supports(operation))
            return true;
        editor.status(operation + " is not supported in this " + buffer.getMode().getDisplayName() + " input");
        return false;
    }

    private static void edit(Editor editor, StructuralEditing.Operation operation) {
        if (!supportsEdit(editor, operation) || !editor.checkReadOnly())
            return;
        Buffer buffer = editor.getBuffer();
        buffer.withWriteLock(() -> {
            if (editor.checkEditAllowed())
                buffer.getMode().getStructuralEditing().edit(editor, operation);
        });
    }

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
            Region.restore(editor, editor.getMark(), target);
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
        return query(buffer, position, operation, 1);
    }

    public static Position moveBySexp(Buffer buffer, Position position, boolean forward, int count) {
        return query(buffer, position, forward ? FORWARD_SEXP : BACKWARD_SEXP, count);
    }

    private static Position query(Buffer buffer, Position position, StructuralEditing.Operation operation, int count) {
        try {
            buffer.lockRead();
        }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
        try {
            StructuralEditing backend = buffer.getMode().getStructuralEditing();
            if (!backend.supports(operation) || !buffer.contains(position.getLine()))
                return null;
            Position target = position;
            for (int i = 0; i < count; i++) {
                Position next = backend.move(buffer, target, operation);
                if (next == null || next.equals(target))
                    break;
                target = next;
            }
            return target == position ? null : target;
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

    static boolean delete(Editor editor, boolean backward, boolean protectStructure) {
        if (!editor.getBuffer().getEditInputPolicy().allowsAssists())
            return false;
        StructuralEditing backend = editor.getMode().getStructuralEditing();
        if (!backend.supports(backward ? DELETE_BACKWARD : DELETE_FORWARD))
            return false;
        if (!backward && editor.getMark() == null
                && editor.getDotOffset() == editor.getDotLine().length()
                && editor.getDisplay().getAbsoluteCaretCol() > editor.getBuffer()
                        .getCol(editor.getDotLine(), editor.getDotLine().length()))
            return false;
        return !editor.checkEditAllowed() || backend.delete(editor, backward, protectStructure);
    }

    static boolean wrapSelection(Editor editor, char opener, char closer) {
        if (!editor.getBuffer().getEditInputPolicy().allowsAssists())
            return false;
        StructuralEditing backend = editor.getMode().getStructuralEditing();
        return backend.supports(WRAP_SELECTION) && backend.wrapSelection(editor, opener, closer);
    }
}
