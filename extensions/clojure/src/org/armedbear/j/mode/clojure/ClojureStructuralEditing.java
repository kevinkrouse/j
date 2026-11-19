/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import javax.swing.undo.CompoundEdit;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.SimpleEdit;
import org.armedbear.j.StructuralEditing;

final class ClojureStructuralEditing implements StructuralEditing {
    static final ClojureStructuralEditing INSTANCE = new ClojureStructuralEditing();
    private ClojureStructuralEditing() {}

    @Override
    public boolean supports(Operation operation) {
        return switch (operation) {
            case FORWARD_SEXP, BACKWARD_SEXP, MARK_SEXP, DOWN_LIST, BACKWARD_UP_LIST,
                    CONTAINING_FORM, DELETE_BACKWARD, DELETE_FORWARD, WRAP_SELECTION -> true;
            default -> false;
        };
    }

    private static ClojureIndexProvider.Snapshot snapshot(Buffer buffer) {
        if (!(buffer.getFormatter() instanceof ClojureFormatter formatter))
            return null;
        ClojureIndexProvider.Snapshot snapshot = formatter.index();
        return snapshot != null && snapshot.buffer() == buffer && snapshot.isCurrent() ? snapshot : null;
    }

    @Override
    public Position move(Buffer buffer, Position position, Operation operation) {
        ClojureIndexProvider.Snapshot snapshot = snapshot(buffer);
        if (snapshot == null)
            return null;
        int target = snapshot.index().logicalForms().move(buffer.getAbsoluteOffset(position), operation);
        return target < 0 || !snapshot.isCurrent() ? null : buffer.getPosition(target);
    }

    @Override
    public boolean delete(Editor editor, boolean backward) {
        Buffer buffer = editor.getBuffer();
        Position mark = editor.getMark();
        if (mark != null && mark.equals(editor.getDot()))
            return false;
        if (mark != null && editor.isColumnSelection())
            return refuse(editor, "Character-safe deletion does not support column selections");
        ClojureIndexProvider.Snapshot snapshot = snapshot(buffer);
        if (snapshot == null)
            return refuse(editor, "Reader context is unavailable; deletion refused");
        ClojureIndex index = snapshot.index();
        int caret = buffer.getAbsoluteOffset(editor.getDot());
        if (caret < 0)
            return refuse(editor, "Caret is outside the reader snapshot");
        int begin, end;
        if (mark != null) {
            int anchor = buffer.getAbsoluteOffset(mark);
            if (anchor < 0)
                return refuse(editor, "Selection is outside the reader snapshot");
            begin = Math.min(anchor, caret);
            end = Math.max(anchor, caret);
            ClojureToken first = index.tokenAt(begin), last = index.tokenAt(end);
            int extendedBegin = characterInterior(first, begin) ? first.start() : begin;
            int extendedEnd = characterInterior(last, end) ? last.end() : end;
            if (extendedBegin == begin && extendedEnd == end)
                return false;
            begin = extendedBegin;
            end = extendedEnd;
        } else {
            int target = backward ? caret - 1 : caret;
            ClojureToken token = target < 0 ? null : index.tokenAt(target);
            if (token == null || token.role() != ClojureTokenRole.CHARACTER
                    || target != token.start() && token.end() - token.start() != 2)
                return false;
            begin = token.start();
            end = token.end();
        }
        if (!snapshot.isCurrent())
            return refuse(editor, "Reader context changed; deletion refused");
        CompoundEdit compound = editor.beginCompoundEdit();
        try {
            editor.addUndo(SimpleEdit.MOVE);
            editor.deleteRegion(buffer.getPosition(begin), buffer.getPosition(end));
        }
        finally { editor.endCompoundEdit(compound); }
        return true;
    }

    private static boolean characterInterior(ClojureToken token, int offset) {
        return token != null && token.role() == ClojureTokenRole.CHARACTER && token.containsOffset(offset);
    }

    @Override
    public boolean wrapSelection(Editor editor, char opener, char closer) {
        if (editor.getMark() != null && editor.getMark().equals(editor.getDot()))
            return false;
        if (editor.getMark() == null || editor.isColumnSelection())
            return refuse(editor, "Wrapping requires a non-column selection");
        Buffer buffer = editor.getBuffer();
        ClojureIndexProvider.Snapshot snapshot = snapshot(buffer);
        if (snapshot == null)
            return refuse(editor, "Reader context is unavailable; wrapping refused");
        int caret = buffer.getAbsoluteOffset(editor.getDot()), anchor = buffer.getAbsoluteOffset(editor.getMark());
        int begin = Math.min(caret, anchor), end = Math.max(caret, anchor);
        ClojureWrapping.Result result = ClojureWrapping.prepare(snapshot.index(), begin, end, opener, closer);
        if (result == null || !snapshot.isCurrent())
            return refuse(editor, "Selection is not a complete reader or literal boundary");
        boolean forward = anchor < caret;
        CompoundEdit compound = editor.beginCompoundEdit();
        try {
            editor.addUndo(SimpleEdit.MOVE);
            editor.deleteRegion(buffer.getPosition(begin), buffer.getPosition(end));
            editor.insertString(result.text());
            int contentBegin = begin + result.prefixLength(), contentEnd = contentBegin + result.contentLength();
            editor.getDot().moveTo(buffer.getPosition(forward ? contentEnd : contentBegin));
            editor.setMarkAtDot();
            editor.getMark().moveTo(buffer.getPosition(forward ? contentBegin : contentEnd));
            editor.moveCaretToDotCol();
            editor.setUpdateFlag(org.armedbear.j.Constants.REPAINT);
        }
        finally { editor.endCompoundEdit(compound); }
        return true;
    }

    static boolean delimiter(Buffer buffer, Line line, int offset, char delimiter) {
        if (line == null || offset < 0 || offset >= line.length())
            return false;
        try {
            buffer.lockRead();
        }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            ClojureIndexProvider.Snapshot snapshot = snapshot(buffer);
            if (snapshot == null)
                return false;
            int absolute = offset;
            for (Line current = buffer.getFirstLine(); current != line; current = current.next()) {
                if (current == null)
                    return false;
                absolute += current.length() + 1;
            }
            ClojureToken token = snapshot.index().tokenAt(absolute);
            if (token == null || snapshot.index().source().charAt(absolute) != delimiter)
                return false;
            if (token.role() == ClojureTokenRole.OPEN || token.role() == ClojureTokenRole.CLOSE)
                return token.delimiter() == delimiter;
            if (delimiter != '"' || token.isInvalid()
                    || token.role() != ClojureTokenRole.STRING && token.role() != ClojureTokenRole.REGEX)
                return false;
            int opening = token.start() + (token.role() == ClojureTokenRole.REGEX ? 1 : 0);
            return absolute == opening || !token.isProvisional() && absolute == token.end() - 1;
        }
        finally { buffer.unlockRead(); }
    }

    private static boolean refuse(Editor editor, String reason) {
        editor.status(reason);
        return true;
    }
}
