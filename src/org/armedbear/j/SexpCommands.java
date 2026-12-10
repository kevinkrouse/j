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
    public static void raiseSexp(String args) { edit(Editor.currentEditor(), RAISE_SEXP, args); }
    public static void spliceSexp(Editor editor) { edit(editor, SPLICE_SEXP); }
    public static void spliceKillingForward(Editor editor) { edit(editor, SPLICE_KILLING_FORWARD); }
    public static void spliceKillingBackward(Editor editor) { edit(editor, SPLICE_KILLING_BACKWARD); }
    public static void splitSexp(Editor editor) { edit(editor, SPLIT_SEXP); }
    public static void joinSexp(Editor editor) { edit(editor, JOIN_SEXP); }
    public static void wrapParens(Editor editor) { edit(editor, WRAP_PARENS); }
    public static void wrapParens(String args) { edit(Editor.currentEditor(), WRAP_PARENS, args); }
    public static void wrapBrackets(Editor editor) { edit(editor, WRAP_BRACKETS); }
    public static void wrapBrackets(String args) { edit(Editor.currentEditor(), WRAP_BRACKETS, args); }
    public static void wrapBraces(Editor editor) { edit(editor, WRAP_BRACES); }
    public static void wrapBraces(String args) { edit(Editor.currentEditor(), WRAP_BRACES, args); }
    public static void wrapQuotes(Editor editor) { edit(editor, WRAP_QUOTES); }
    public static void dragSexpForward(Editor editor) { edit(editor, DRAG_SEXP_FORWARD); }
    public static void dragSexpForward(String args) { edit(Editor.currentEditor(), DRAG_SEXP_FORWARD, args); }
    public static void dragSexpBackward(Editor editor) { edit(editor, DRAG_SEXP_BACKWARD); }
    public static void dragSexpBackward(String args) { edit(Editor.currentEditor(), DRAG_SEXP_BACKWARD, args); }
    public static void insertAtHead(Editor editor) { edit(editor, INSERT_AT_HEAD); }
    public static void insertAtTail(Editor editor) { edit(editor, INSERT_AT_TAIL); }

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
        edit(editor, operation, null);
    }

    private static void edit(Editor editor, StructuralEditing.Operation operation, String args) {
        if (!supportsEdit(editor, operation) || !editor.checkReadOnly())
            return;
        Buffer buffer = editor.getBuffer();
        buffer.withWriteLock(() -> {
            if (editor.checkEditAllowed())
                buffer.getMode().getStructuralEditing().edit(editor, operation, args);
        });
    }

    /**
     * Grows the selection to the form at or beside the caret, or to the one enclosing it
     * when a form is already selected. Where the mode has a reader, the form is the
     * reader's; elsewhere the caret's word, then the bracket contents around it, then the
     * bracketed group. A form that owns its lines is selected as whole lines.
     */
    public static void expandSelection(Editor editor) {
        final Position dot = editor.getDot();
        if (dot == null)
            return;
        final Buffer buffer = editor.getBuffer();
        final Position mark = editor.getMark();
        final StructuralEditing.Selection form =
                expandReaderSelection(buffer, dot, mark);
        final Position[] pair = form != null
                ? new Position[] { form.begin(), form.end() }
                : expandBracketSelection(editor, dot, mark);
        if (pair == null) {
            editor.status("No form to select");
            return;
        }
        Position begin = pair[0], end = pair[1];
        if (!begin.isBefore(end)) {
            editor.status("No form to select");
            return;
        }
        Position[] lines = wholeLines(buffer, begin, end);
        if (lines != null) {
            begin = lines[0];
            end = lines[1];
        }
        editor.beginMotion();
        // Keep the caret on the end it had, so a further use grows from there.
        if (mark != null && mark.isBefore(dot))
            Region.restore(editor, begin, end);
        else
            Region.restore(editor, end, begin);
        editor.updateDotLine();
        editor.moveCaretToDotCol();
        if (editor.getDotLine() != editor.getMarkLine())
            editor.setUpdateFlag(REPAINT);
    }

    /** The reader's form to select, or null where the mode has no reader or none fits. */
    private static StructuralEditing.Selection expandReaderSelection(Buffer buffer, Position dot, Position mark) {
        StructuralEditing backend = buffer.getMode().getStructuralEditing();
        if (!backend.supports(StructuralEditing.Operation.CONTAINING_FORM))
            return null;
        try {
            buffer.lockRead();
        }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
        try {
            return backend.expandSelection(buffer, dot, mark);
        }
        catch (UnsupportedOperationException unsupported) {
            return null;
        }
        finally {
            buffer.unlockRead();
        }
    }

    /**
     * The bracket fallback: the caret's word, then the contents of the brackets around
     * the selection, then the bracketed group, each use one step further out.
     */
    private static Position[] expandBracketSelection(Editor editor, Position dot, Position mark) {
        if (mark == null || mark.equals(dot)) {
            Position[] word = wordAt(editor, dot);
            if (word != null)
                return word;
            mark = dot;
        }
        final Position start = mark.isBefore(dot) ? mark : dot;
        final Position end = mark.isBefore(dot) ? dot : mark;
        // The innermost group: the nearest of the openers left unmatched before the selection.
        java.util.List<Position> openers = new java.util.ArrayList<>();
        for (char bracket : new char[] { '(', '[', '{' }) {
            Position candidate = CaretCommands.findUnmatched(editor, start, bracket, false);
            if (candidate != null)
                openers.add(candidate);
        }
        openers.sort((a, b) -> a.isBefore(b) ? 1 : -1);
        for (Position opener : openers) {
            Position closer = CaretCommands.findMatchInternal(editor, opener, 0);
            if (closer == null)
                continue;
            Position contents = opener.copy();
            contents.next();
            if (!contents.isAfter(start) && !closer.isBefore(end)
                    && (contents.isBefore(start) || closer.isAfter(end)))
                return new Position[] { contents, closer.copy() };
            Position after = closer.copy();
            after.next();
            // A group that is the selection already grows nowhere: try the next opener out.
            if (opener.isBefore(start) && after.isAfter(end))
                return new Position[] { opener.copy(), after };
        }
        return null;
    }

    /** The identifier at the caret, as the mode spells identifiers, or null. */
    private static Position[] wordAt(Editor editor, Position dot) {
        final Mode mode = editor.getMode();
        final String text = dot.getLine().getText();
        int begin = dot.getOffset(), end = begin;
        if (end >= text.length() || !mode.isIdentifierPart(text.charAt(end)))
            return null;
        while (begin > 0 && mode.isIdentifierPart(text.charAt(begin - 1)))
            --begin;
        while (end < text.length() && mode.isIdentifierPart(text.charAt(end)))
            ++end;
        return new Position[] { new Position(dot.getLine(), begin), new Position(dot.getLine(), end) };
    }

    /**
     * The whole lines a form owns: its own lines, when nothing but whitespace precedes it
     * and nothing but whitespace or a comment follows its closer. Null when the form is
     * on one line or shares a line with code.
     */
    private static Position[] wholeLines(Buffer buffer, Position begin, Position end) {
        if (begin.getLine() == end.getLine())
            return null;
        if (!begin.getLine().substring(0, begin.getOffset()).trim().isEmpty())
            return null;
        String after = end.getLine().substring(end.getOffset()).trim();
        if (!after.isEmpty() && !after.startsWith(";"))
            return null;
        Position first = new Position(begin.getLine(), 0);
        Position last = end.getNextLine() != null
                ? new Position(end.getNextLine(), 0)
                : new Position(end.getLine(), end.getLine().length());
        return new Position[] { first, last };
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
