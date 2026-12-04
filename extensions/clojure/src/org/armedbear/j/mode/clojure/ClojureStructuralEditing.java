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
import org.armedbear.j.extension.clojure.ClojureReplBuffer;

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

    /** Offsets in the reader start at the prompt boundary, never at the start of the transcript. */
    private record Source(Buffer buffer, ClojureIndex index, ClojureIndexProvider.Snapshot file,
                          ClojureReplSourceView input) {
        static Source capture(Buffer buffer) {
            if (buffer instanceof ClojureReplBuffer repl) {
                if (!repl.hasLiveInput() || repl.inputMode() != ClojureReplBuffer.InputMode.CODE)
                    return null;
                var view = repl.sourceView();
                return view == null ? null : new Source(buffer, view.index(), null, view);
            }
            var file = snapshot(buffer);
            return file == null ? null : new Source(buffer, file.index(), file, null);
        }

        boolean isCurrent() {
            return file != null ? file.isCurrent() : ((ClojureReplBuffer) buffer).sourceView() == input;
        }

        int offset(Position pos) {
            return input == null ? buffer.getAbsoluteOffset(pos)
                    : ClojureReplPairMatcher.sourceOffset((ClojureReplBuffer) buffer, input, pos);
        }

        Position position(int offset) {
            return input == null ? buffer.getPosition(offset)
                    : ClojureReplPairMatcher.physicalPosition((ClojureReplBuffer) buffer, offset);
        }
    }

    static boolean insertCharacterLiteral(Editor editor, char c) {
        Position dot = editor.getDot();
        if ("()[]{}\"".indexOf(c) < 0 || dot.getOffset() == 0 || dot.getOffset() > dot.getLine().length()
                || dot.getLine().charAt(dot.getOffset() - 1) != '\\')
            return false;
        Source source = Source.capture(editor.getBuffer());
        int at = source == null ? -1 : source.offset(dot);
        ClojureToken token = at <= 0 ? null : source.index().tokenAt(at - 1);
        if (token == null || token.role() != ClojureTokenRole.CHARACTER || token.start() != at - 1)
            return false;
        editor.insertChar(c);
        return true;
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
        Source snapshot = Source.capture(buffer);
        if (snapshot == null)
            return refuse(editor, "Reader context is unavailable; deletion refused");
        ClojureIndex index = snapshot.index();
        int caret = snapshot.offset(editor.getDot());
        // Outside the REPL's live input: the core path applies the edit policy.
        if (caret < 0)
            return false;
        int begin, end;
        if (mark != null) {
            int anchor = snapshot.offset(mark);
            if (anchor < 0)
                return false;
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
            editor.deleteRegion(snapshot.position(begin), snapshot.position(end));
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
        Source snapshot = Source.capture(buffer);
        if (snapshot == null)
            return refuse(editor, "Reader context is unavailable; wrapping refused");
        int caret = snapshot.offset(editor.getDot()), anchor = snapshot.offset(editor.getMark());
        int begin = Math.min(caret, anchor), end = Math.max(caret, anchor);
        ClojureWrapping.Result result = ClojureWrapping.prepare(snapshot.index(), begin, end, opener, closer);
        if (result == null || !snapshot.isCurrent())
            return refuse(editor, "Selection is not a complete reader or literal boundary");
        boolean forward = anchor < caret;
        CompoundEdit compound = editor.beginCompoundEdit();
        try {
            editor.addUndo(SimpleEdit.MOVE);
            editor.deleteRegion(snapshot.position(begin), snapshot.position(end));
            editor.insertString(result.text());
            int contentBegin = begin + result.prefixLength(), contentEnd = contentBegin + result.contentLength();
            editor.getDot().moveTo(snapshot.position(forward ? contentEnd : contentBegin));
            editor.setMarkAtDot();
            editor.getMark().moveTo(snapshot.position(forward ? contentBegin : contentEnd));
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
            Source snapshot = Source.capture(buffer);
            if (snapshot == null)
                return false;
            int absolute = snapshot.offset(new Position(line, offset));
            if (absolute < 0 || absolute >= snapshot.index().length())
                return false;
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
