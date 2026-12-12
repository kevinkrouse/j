/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import java.util.List;
import java.util.function.IntFunction;
import javax.swing.undo.CompoundEdit;

/** Shared structural operations over a mode's own reader spans; never invokes a language runtime. */
public abstract class DelimitedSexpEditing implements StructuralEditing {
    public enum Role { SPACE, COMMENT, OPEN, CLOSE, ATOM, STRING, CHARACTER, PREFIX, OTHER }

    public interface Lexeme {
        int start();
        int end();
        Role role();
        boolean complete();
    }

    public interface Datum {
        int start();
        int end();
        int open();
        int close();
        boolean vector();
        boolean dot();
        boolean complete();
        List<? extends Datum> children();
    }

    public interface Reader {
        String source();
        List<? extends Datum> roots();
        List<? extends Lexeme> tokens();
        boolean hasError(int begin, int end);
        default boolean isDiscarded(int offset) { return false; }
        default boolean cutsDiscardedDatum(int begin, int end) { return false; }
    }

    record Change(int start, int end, String text, int caret, int anchor) {
        Change(int start, int end, String text, int caret) { this(start, end, text, caret, -1); }
    }
    record Context(Datum form, List<? extends Datum> siblings, int index) {}

    protected abstract Reader snapshot(Buffer buffer);
    protected abstract Reader parse(String source);
    protected boolean bracketCollections() { return false; }
    protected int escapeEnd(String source, int slash, int limit) {
        int next = slash + 1;
        return next >= limit ? limit : Math.min(limit, next + Character.charCount(source.codePointAt(next)));
    }
    protected boolean canJoinStrings(String source, int leftClose, int rightOpen) { return true; }

    /**
     * Characters that send an unselected single-character deletion to the
     * reader: delimiters, quotes, prefixes and comment starts. Never a
     * backslash or {@code #}, whose meaning depends on the token around them.
     * Null keeps every deletion on the reader.
     */
    protected String structuralDeletionChars() { return null; }

    /**
     * Whether an unselected single-character deletion provably edits ordinary
     * text, which the reader-backed path could only decline: no line break,
     * no structural character at the target or after the caret, and the
     * target's token does not start with {@code #}, as character literals do.
     */
    private boolean ordinaryDeletion(Position dot, boolean backward) {
        String structural = structuralDeletionChars();
        if (structural == null)
            return false;
        String line = dot.getLine().getText();
        int caret = dot.getOffset();
        int target = backward ? caret - 1 : caret;
        if (target < 0 || target >= line.length() || structural.indexOf(line.charAt(target)) >= 0
                || caret < line.length() && structural.indexOf(line.charAt(caret)) >= 0)
            return false;
        int start = target;
        while (start > 0 && !Character.isWhitespace(line.charAt(start - 1))
                && structural.indexOf(line.charAt(start - 1)) < 0)
            --start;
        int end = target;
        while (end < line.length() && !Character.isWhitespace(line.charAt(end))
                && structural.indexOf(line.charAt(end)) < 0)
            ++end;
        // A # may start a dispatch or end a ,@ or ,. prefix, and a \ may escape a
        // delimiter: either makes the target's token the reader's to decide. A
        // token that is dots once the target is gone is a lone-dot too.
        if (line.lastIndexOf('#', end - 1) >= start || line.lastIndexOf('\\', end - 1) >= start)
            return false;
        for (int i = start; i < end; i++)
            if (i != target && line.charAt(i) == '.')
                return false;
        return true;
    }

    @Override
    public boolean supports(Operation operation) {
        return switch (operation) {
            case WRAP_BRACKETS -> bracketCollections();
            case WRAP_BRACES -> false;
            case ELEMENTS -> true;
            case FORWARD_SEXP, BACKWARD_SEXP, MARK_SEXP, DOWN_LIST, BACKWARD_UP_LIST, CONTAINING_FORM,
                    DELETE_BACKWARD, DELETE_FORWARD, WRAP_SELECTION, SLURP_FORWARD, SLURP_BACKWARD,
                    BARF_FORWARD, BARF_BACKWARD, RAISE_SEXP, SPLICE_SEXP, SPLICE_KILLING_FORWARD,
                    SPLICE_KILLING_BACKWARD, SPLIT_SEXP, JOIN_SEXP, WRAP_PARENS, WRAP_QUOTES,
                    DRAG_SEXP_FORWARD, DRAG_SEXP_BACKWARD, INSERT_AT_HEAD, INSERT_AT_TAIL -> true;
        };
    }

    @Override
    public final boolean sexpSentenceMotions() { return true; }

    @Override
    public final Structure structure(Buffer buffer, Position position) {
        Reader reader = snapshot(buffer);
        if (reader == null)
            return null;
        String source = reader.source();
        int at = buffer.getAbsoluteOffset(position);
        if (at < 0 || at > source.length())
            return null;
        // The collections around the caret, outermost first, as collection() finds the innermost.
        java.util.ArrayList<Datum> path = new java.util.ArrayList<>();
        for (List<? extends Datum> siblings = reader.roots(); !siblings.isEmpty();) {
            int i = after(siblings, at);
            if (i == siblings.size())
                break;
            Datum form = siblings.get(i);
            if (form.open() < 0 || element(reader, form).innerStart() > at)
                break;
            path.add(form);
            siblings = form.children();
        }
        if (!path.isEmpty() && (!path.getLast().complete() || reader.hasError(path.getLast().start(), path.getLast().end())))
            return null;
        java.util.ArrayList<Level> levels = new java.util.ArrayList<>(path.size() + 1);
        for (int i = path.size() - 1; i >= 0; i--) {
            Datum form = path.get(i);
            levels.add(Level.lazy(element(reader, form), () -> elements(reader, form.children())));
        }
        levels.add(Level.lazy(null, () -> elements(reader, reader.roots())));
        Lexeme token = lexemeAt(reader, at);
        Element literal = null;
        if (role(token) == Role.STRING)
            literal = new Element(token.start(), token.start(), token.start() + 1,
                    token.complete() ? token.end() - 1 : token.end(), token.end(), ElementKind.STRING, token.complete());
        else if (role(token) == Role.COMMENT) {
            int end = token.end();
            while (end > token.start() && (source.charAt(end - 1) == '\n' || source.charAt(end - 1) == '\r'))
                --end;
            literal = new Element(token.start(), token.start(), token.start(), end, end, ElementKind.COMMENT, token.complete());
        }
        return new Structure(at, literal, List.copyOf(levels), buffer::getPosition,
                p -> p >= 0 && p < source.length() && Character.isWhitespace(source.charAt(p)));
    }

    private static List<Element> elements(Reader reader, List<? extends Datum> datums) {
        java.util.ArrayList<Element> elements = new java.util.ArrayList<>(datums.size());
        for (Datum datum : datums)
            elements.add(element(reader, datum));
        return elements;
    }

    private static Element element(Reader reader, Datum datum) {
        if (datum.open() >= 0) {
            Lexeme opener = lexemeAt(reader, datum.open());
            int inner = opener == null ? datum.open() + 1 : opener.end();
            return new Element(datum.start(), datum.open(), inner, datum.complete() ? datum.close() : datum.end(),
                    datum.end(), ElementKind.FORM, datum.complete());
        }
        Lexeme last = lexemeAt(reader, datum.end() - 1);
        int open = last == null ? datum.start() : Math.max(datum.start(), last.start());
        if (role(last) == Role.STRING)
            return new Element(datum.start(), open, open + 1, last.complete() ? datum.end() - 1 : datum.end(),
                    datum.end(), ElementKind.STRING, datum.complete());
        return new Element(datum.start(), open, open, datum.end(), datum.end(), ElementKind.ATOM, datum.complete());
    }

    @Override
    public StructuralEditing.Selection expandSelection(Buffer buffer, Position dot, Position mark) {
        Reader reader = snapshot(buffer);
        if (reader == null)
            throw new UnsupportedOperationException("No reader view of the buffer");
        int at = buffer.getAbsoluteOffset(dot);
        if (mark == null || mark.equals(dot)) {
            // First use: the form whose opener or prefix the caret is on, else the form
            // just closed before the caret, else the innermost form containing it, else
            // the top-level form after it.
            Context context = collection(reader, at, true);
            Datum form = context != null && context.form().open() >= at ? context.form() : null;
            if (form == null) {
                List<? extends Datum> siblings = context == null ? reader.roots() : context.form().children();
                int next = after(siblings, at);
                Datum before = next > 0 ? siblings.get(next - 1) : null;
                form = before != null && before.end() == at && before.open() >= 0 ? before
                        : context != null ? context.form() : next < siblings.size() ? siblings.get(next) : null;
            }
            if (form == null || !form.complete())
                return null;
            return new StructuralEditing.Selection(buffer.getPosition(form.start()), buffer.getPosition(form.end()));
        }
        // Grow to the form enclosing the whole selection, climbing until one covers it.
        // A selection grown to whole lines reaches past its form's closer, so the
        // outermost form still containing its start is the fallback. A form that opens
        // at the selection's start is the next one out, so the climb starts there.
        int begin = buffer.getAbsoluteOffset(mark.isBefore(dot) ? mark : dot);
        int end = buffer.getAbsoluteOffset(mark.isBefore(dot) ? dot : mark);
        StructuralEditing.Selection best = null;
        for (Context context = collection(reader, begin, true); context != null;
                context = collection(reader, context.form().start(), false)) {
            Datum form = context.form();
            if (!form.complete())
                return null; // an unclosed form reaches end of file: refuse rather than select it
            if (form.start() <= begin && form.end() >= end
                    && (form.start() < begin || form.end() > end))
                return new StructuralEditing.Selection(buffer.getPosition(form.start()),
                        buffer.getPosition(form.end()));
            best = new StructuralEditing.Selection(buffer.getPosition(form.start()),
                    buffer.getPosition(form.end()));
        }
        return best != null && !(buffer.getAbsoluteOffset(best.begin()) == begin
                && buffer.getAbsoluteOffset(best.end()) == end) ? best : null;
    }

    @Override
    public Position move(Buffer buffer, Position position, Operation operation) {
        Reader reader = snapshot(buffer);
        if (reader == null)
            return null;
        int at = buffer.getAbsoluteOffset(position);
        Context context = collection(reader, at, false);
        List<? extends Datum> siblings = context == null ? reader.roots() : context.form().children();
        int next = after(siblings, at);
        Datum target = switch (operation) {
            case CONTAINING_FORM, BACKWARD_UP_LIST -> context == null ? null : context.form();
            case BACKWARD_SEXP -> next < siblings.size() && siblings.get(next).start() < at ? siblings.get(next)
                    : next > 0 ? siblings.get(next - 1) : null;
            case FORWARD_SEXP, MARK_SEXP -> next < siblings.size() ? siblings.get(next) : null;
            case DOWN_LIST -> {
                Datum list = null;
                for (int i = next; i < siblings.size(); i++) {
                    Datum candidate = siblings.get(i);
                    if (candidate.open() >= at) {
                        list = candidate;
                        break;
                    }
                }
                yield list;
            }
            default -> throw new UnsupportedOperationException(operation.toString());
        };
        if (target == null || !target.complete() || reader.hasError(Math.min(at, target.start()), Math.max(at, target.end())))
            return null;
        int to = switch (operation) {
            case FORWARD_SEXP, MARK_SEXP -> target.end();
            case DOWN_LIST -> target.children().isEmpty() ? target.close() : target.children().getFirst().start();
            default -> target.start();
        };
        return to == at ? null : buffer.getPosition(to);
    }

    @Override
    public final void edit(Editor editor, Operation operation, String args) {
        Buffer buffer = editor.getBuffer();
        Reader reader = snapshot(buffer);
        if (reader == null) {
            editor.status("Reader context unavailable; structural edit refused");
            return;
        }
        int at = buffer.getAbsoluteOffset(editor.getDot());
        Args words = Args.parse(args);
        switch (operation) {
            case WRAP_PARENS -> wrap(editor, reader, at, '(', ')', words);
            case WRAP_BRACKETS -> wrap(editor, reader, at, '[', ']', words);
            case WRAP_QUOTES -> wrap(editor, reader, at, '"', '"', words);
            default -> {
                if (editor.getMark() != null) {
                    editor.status("Clear the selection before changing the enclosing form");
                    return;
                }
                Change change = DelimitedSexpTransform.plan(this, reader, at, operation, words);
                if (!validChange(reader, change)) {
                    editor.status(operation + " needs complete, compatible reader forms");
                    return;
                }
                apply(editor, change);
            }
        }
    }

    @Override
    public final boolean wrapSelection(Editor editor, char opener, char closer) {
        if (editor.getMark() == null || editor.getMark().equals(editor.getDot()))
            return false;
        if (opener != '(' && opener != '"' && (opener != '[' || !bracketCollections()))
            return false;
        Reader reader = snapshot(editor.getBuffer());
        if (reader == null)
            editor.status("Reader context unavailable; wrapping refused");
        else
            wrap(editor, reader, editor.getBuffer().getAbsoluteOffset(editor.getDot()), opener, closer, Args.NONE);
        return true;
    }

    private void wrap(Editor editor, Reader reader, int at, char opener, char closer, Args words) {
        Region selection = Region.ofSelection(editor);
        if (editor.getMark() != null && selection == null) {
            editor.status("Wrapping requires a contiguous selection");
            return;
        }
        Buffer buffer = editor.getBuffer();
        boolean forward = selection != null && buffer.getAbsoluteOffset(editor.getMark()) <= at;
        int start, end;
        if (selection != null) {
            // The selection takes precedence over the form argument.
            start = buffer.getAbsoluteOffset(selection.getBegin());
            end = buffer.getAbsoluteOffset(selection.getEnd());
        } else {
            // With form, the enclosing form is wrapped; the caret may sit on its opener.
            Context scope = words.form() ? collection(reader, at, true) : null;
            Datum form = words.form() ? scope == null ? null : scope.form()
                    : reader.isDiscarded(at) || role(lexemeAt(reader, at)) == Role.COMMENT ? null
                            : current(reader, at);
            if (form == null || !form.complete()) {
                editor.status("No complete reader form to wrap");
                return;
            }
            start = form.start();
            end = form.end();
        }
        Change change = wrapPlan(reader, selection != null, words.any() ? words.tail() : forward,
                words.insert() && !words.tail() && end > start, words.insert(), start, end, opener, closer);
        if (!validChange(reader, change)) {
            editor.status("Wrapping requires complete forms or a selection within one literal");
            return;
        }
        apply(editor, change);
    }

    private Change wrapPlan(Reader reader, boolean selected, boolean caretAfterCloser,
            boolean headSpace, boolean insert, int start, int end, char opener, char closer) {
        if (start >= end || reader.cutsDiscardedDatum(start, end))
            return null;
        String source = reader.source();
        Lexeme first = lexemeAt(reader, start), last = lexemeAt(reader, end - 1);
        String left = String.valueOf(opener), right = String.valueOf(closer);
        String text = source.substring(start, end);
        if (selected && first == last && first != null && first.role() == Role.COMMENT) {
            boolean block = source.startsWith("#|", first.start());
            if (!first.complete() || start < first.start() + (block ? 2 : 1) || block && end > first.end() - 2)
                return null;
        } else if (selected && first == last && role(first) == Role.STRING && first.start() < start && end < first.end()) {
            if (!escapeBoundary(reader, first, start) || !escapeBoundary(reader, first, end))
                return null;
            if (opener == '"')
                left = right = "\\\"";
        } else {
            if (selected && !completeSelection(reader, start, end))
                return null;
            if (opener == '"')
                text = text.replace("\\", "\\\\").replace("\"", "\\\"");
        }
        // At the head, insert readies the caret for typing: a space follows the opener,
        // and the caret sits between the opener and that space.
        String space = headSpace ? " " : "";
        int inside = start + left.length() + space.length(), outside = inside + text.length();
        // insert readies the caret for typing, so the selection is consumed: only the caret remains.
        // The anchor is the inner end the caret is not on, so the wrapped text stays selected.
        return new Change(start, end, left + space + text + right,
                caretAfterCloser ? outside : start + left.length(),
                !selected || insert ? -1 : caretAfterCloser ? inside : outside);
    }

    private static boolean completeSelection(Reader reader, int start, int end) {
        Context scope = collection(reader, start, false);
        Datum parent = scope == null ? null : scope.form();
        if (parent != null && end > parent.close())
            return false;
        List<? extends Datum> children = parent == null ? reader.roots() : parent.children();
        int i = after(children, start);
        if (i == children.size() || children.get(i).start() >= end)
            return false;
        for (; i < children.size() && children.get(i).start() < end; i++) {
            Datum child = children.get(i);
            if (child.start() < start || child.end() > end || child.dot() || !child.complete())
                return false;
        }
        return boundary(reader, start) && boundary(reader, end);
    }

    final boolean escapeBoundary(Reader reader, Lexeme quote, int at) {
        if (!quote.complete() || at <= quote.start() || at >= quote.end())
            return false;
        String source = reader.source();
        for (int p = quote.start() + 1; p < at;) {
            if (source.charAt(p) == '\\')
                p = escapeEnd(source, p, quote.end() - 1);
            else
                p += Character.charCount(source.codePointAt(p));
            if (p > at)
                return false;
        }
        return true;
    }

    @Override
    public final boolean delete(Editor editor, boolean backward, boolean protectStructure) {
        // Replacing a selection is ordinary text editing here: only the selected characters change.
        if (!protectStructure)
            return false;
        if (editor.getMark() == null && ordinaryDeletion(editor.getDot(), backward))
            return false;
        Reader reader = snapshot(editor.getBuffer());
        if (reader == null) {
            editor.status("Reader context unavailable; deletion refused");
            return true;
        }
        return DelimitedSexpDeletion.delete(this, editor, reader, backward);
    }

    /** Whether applying {@code change} keeps every reader token it touches intact. */
    boolean validChange(Reader reader, Change change) {
        if (change == null)
            return false;
        int start = change.start(), end = change.end();
        List<? extends Datum> roots = reader.roots();
        Lexeme before = lexemeAt(reader, start - 1), after = lexemeAt(reader, end);
        int scopeStart = before != null && before.role() != Role.SPACE ? before.start() : start;
        int scopeEnd = after != null && after.role() != Role.SPACE ? after.end() : end;
        for (int i = after(roots, start - 1); i < roots.size(); i++) {
            Datum root = roots.get(i);
            if (root.start() > end)
                break;
            scopeStart = Math.min(scopeStart, root.start());
            scopeEnd = Math.max(scopeEnd, root.end());
        }
        if (reader.hasError(scopeStart, scopeEnd))
            return false;
        String source = reader.source();
        String candidate = new StringBuilder(scopeEnd - scopeStart - (end - start) + change.text().length())
                .append(source, scopeStart, start).append(change.text()).append(source, end, scopeEnd).toString();
        Reader revised = parse(candidate);
        int left = start - scopeStart, right = left + change.text().length();
        return !revised.hasError(0, candidate.length())
                && (before != after || role(before) != Role.COMMENT || !source.startsWith("#|", before.start())
                        || keepsComment(before, lexemeAt(revised, left - 1), scopeStart, change.text().length() - (end - start)))
                && keepsBoundary(before, start, lexemeAt(revised, left - 1), left, true)
                && keepsBoundary(after, end, lexemeAt(revised, right), right, false);
    }

    // A partial edit can close a nested block comment early and still parse as valid code.
    private static boolean keepsComment(Lexeme original, Lexeme revised, int scopeStart, int delta) {
        return role(revised) == Role.COMMENT && revised.complete()
                && revised.start() == original.start() - scopeStart && revised.end() == original.end() - scopeStart + delta;
    }

    private static boolean keepsBoundary(Lexeme original, int oldEdge, Lexeme revised, int newEdge, boolean left) {
        if (original == null || original.role() == Role.SPACE || (left ? original.end() : original.start()) != oldEdge)
            return true;
        return revised != null && revised.role() == original.role() && (left ? revised.end() : revised.start()) == newEdge
                && revised.end() - revised.start() == original.end() - original.start();
    }

    static void apply(Editor editor, Change change) {
        Buffer buffer = editor.getBuffer();
        apply(editor, buffer.getPosition(change.start()), buffer.getPosition(change.end()), change.text(),
                buffer::getPosition, change.caret(), change.anchor());
    }

    /**
     * Applies one structural edit as a single compound undo step, restoring the selection when
     * the edit has one. Shared by every reader backend: {@code resolve} turns an absolute offset
     * into a position in the buffer view the caller edits (a REPL input is a window on its buffer).
     * The caret and anchor describe the text after the edit, so they are resolved only once it
     * is applied: lines the edit removed no longer exist, and lines it created do not exist yet.
     */
    public static void apply(Editor editor, Position start, Position end, String text,
            IntFunction<Position> resolve, int caret, int anchor) {
        if (!editor.checkEditAllowed(start, end))
            return;
        // An edit that does not restore the selection is done with it, for gv to recover.
        if (anchor < 0)
            Region.consumeVisualSelection(editor);
        CompoundEdit compound = editor.beginCompoundEdit();
        try {
            editor.addUndo(SimpleEdit.MOVE);
            if (!start.equals(end))
                editor.deleteRegion(start, end);
            else {
                editor.setDot(start);
                editor.moveCaretToDotCol();
            }
            if (!text.isEmpty())
                editor.insertString(text);
            Position to = resolve.apply(caret);
            if (anchor >= 0)
                Region.restore(editor, resolve.apply(anchor), to);
            else
                editor.getDot().moveTo(to);
            editor.moveCaretToDotCol();
            editor.setUpdateFlag(Constants.REPAINT);
        } finally {
            editor.endCompoundEdit(compound);
        }
    }

    static boolean boundary(Reader reader, int offset) {
        Lexeme token = lexemeAt(reader, offset);
        return token == null || token.start() == offset || token.role() == Role.SPACE;
    }

    static Datum current(Reader reader, int at) {
        Context context = collection(reader, at, false);
        List<? extends Datum> siblings = context == null ? reader.roots() : context.form().children();
        int next = after(siblings, at);
        if (next > 0 && siblings.get(next - 1).end() == at && (next == siblings.size() || siblings.get(next).start() > at))
            return siblings.get(next - 1);
        return next < siblings.size() ? siblings.get(next) : context == null ? null : context.form();
    }

    static Context collection(Reader reader, int at, boolean onOpener) {
        Datum innermost = null;
        List<? extends Datum> parent = null;
        int child = -1;
        for (List<? extends Datum> siblings = reader.roots(); !siblings.isEmpty();) {
            int i = after(siblings, at);
            if (i == siblings.size())
                break;
            Datum form = siblings.get(i);
            if (form.open() < 0 || (onOpener ? form.start() : form.open() + 1) > at)
                break;
            innermost = form;
            parent = siblings;
            child = i;
            siblings = form.children();
        }
        return innermost == null ? null : new Context(innermost, parent, child);
    }

    static int after(List<? extends Datum> datums, int offset) {
        int low = 0, high = datums.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (datums.get(mid).end() <= offset)
                low = mid + 1;
            else
                high = mid;
        }
        return low;
    }

    static int tokenAfter(Reader reader, int offset) {
        List<? extends Lexeme> tokens = reader.tokens();
        int low = 0, high = tokens.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (tokens.get(mid).end() <= offset)
                low = mid + 1;
            else
                high = mid;
        }
        return low;
    }

    static Lexeme lexemeAt(Reader reader, int offset) {
        int index = tokenAfter(reader, offset);
        List<? extends Lexeme> tokens = reader.tokens();
        if (index == tokens.size())
            return null;
        Lexeme token = tokens.get(index);
        return token.start() <= offset ? token : null;
    }

    static Role role(Lexeme lexeme) { return lexeme == null ? Role.OTHER : lexeme.role(); }
}
