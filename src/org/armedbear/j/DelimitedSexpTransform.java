/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.armedbear.j.DelimitedSexpEditing.*;

import java.util.List;
import org.armedbear.j.StructuralEditing.Args;
import org.armedbear.j.StructuralEditing.Operation;

final class DelimitedSexpTransform {
    private DelimitedSexpTransform() {}

    static Change plan(DelimitedSexpEditing mode, Reader reader, int at, Operation operation, Args args) {
        if (reader.isDiscarded(at) || role(lexemeAt(reader, at)) == Role.COMMENT)
            return null;
        if (operation == Operation.JOIN_SEXP)
            return join(mode, reader, at);
        Lexeme token = lexemeAt(reader, at);
        if (operation == Operation.SPLIT_SEXP && role(token) == Role.STRING && token.start() < at) {
            Datum string = current(reader, at);
            if (string == null || string.start() != token.start() || !mode.escapeBoundary(reader, token, at))
                return null;
            String source = reader.source();
            return new Change(token.start(), token.end(), source.substring(token.start(), at) + "\" \""
                    + source.substring(at, token.end()), at + 2);
        }
        if (!args.form() && (operation == Operation.DRAG_SEXP_FORWARD || operation == Operation.DRAG_SEXP_BACKWARD))
            return dragElement(reader, at, operation == Operation.DRAG_SEXP_FORWARD);
        // The killing splices splice the enclosing form and cut at the caret, so the caret
        // may sit on a child's opener: select the parent there, not the child under it.
        // A form-scoped operation takes the form whose opener the caret is on as itself.
        Context context = collection(reader, at, operation != Operation.SPLIT_SEXP
                && operation != Operation.SPLICE_KILLING_FORWARD && operation != Operation.SPLICE_KILLING_BACKWARD
                && (args.form() || operation != Operation.RAISE_SEXP));
        if (context == null || !context.form().complete())
            return null;
        Datum form = context.form();
        return switch (operation) {
            case SLURP_FORWARD -> slurp(reader, context, at, true);
            case SLURP_BACKWARD -> slurp(reader, context, at, false);
            case BARF_FORWARD -> barf(reader, form, at, true);
            case BARF_BACKWARD -> barf(reader, form, at, false);
            case RAISE_SEXP -> {
                // With form, the enclosing form itself is raised over its parent; the caret
                // may sit on its opener, where the parent is what collection found.
                Datum keep = args.form() ? form : current(reader, at);
                Datum outer = args.form() ? parent(reader, context) : form;
                if (outer == null || keep == null || keep == outer || !keep.complete() || keep.dot()
                        || prefixed(reader, outer))
                    yield null;
                // The caret goes to the head of the raised form, as vim-sexp's does.
                yield replaceWith(reader, outer, keep.start(), keep.end(), args.form() ? keep.start() : at);
            }
            // With form, the enclosing form moves among its parent's children.
            case DRAG_SEXP_FORWARD, DRAG_SEXP_BACKWARD -> swap(reader, context.siblings(), context.form(),
                    context.index(), operation == Operation.DRAG_SEXP_FORWARD);
            case SPLICE_SEXP, SPLICE_KILLING_FORWARD, SPLICE_KILLING_BACKWARD -> {
                int begin = form.open() + 1, end = form.close();
                if (prefixed(reader, form))
                    yield null;
                if (operation != Operation.SPLICE_SEXP) {
                    if (!betweenChildren(reader, form, at))
                        yield null;
                    if (operation == Operation.SPLICE_KILLING_FORWARD)
                        end = at;
                    else
                        begin = at;
                }
                yield replaceWith(reader, form, skipHorizontal(reader.source(), begin, end),
                        trimHorizontal(reader.source(), begin, end), at);
            }
            case SPLIT_SEXP -> split(reader, form, at);
            case INSERT_AT_HEAD, INSERT_AT_TAIL -> insertAt(reader, form, operation == Operation.INSERT_AT_HEAD);
            default -> throw new UnsupportedOperationException(operation.toString());
        };
    }

    /**
     * The caret just inside the enclosing form's opener or closer. At the head, a space
     * separates the opener from an element that follows it, so typing lands clear of it.
     */
    private static Change insertAt(Reader reader, Datum form, boolean head) {
        if (!head)
            return new Change(form.close(), form.close(), "", form.close());
        int after = form.open() + 1;
        String space = after < form.close() && !Character.isWhitespace(reader.source().charAt(after)) ? " " : "";
        // The caret sits between the opener and the space, so typing lands before it.
        return new Change(after, after, space, after);
    }

    /**
     * Swaps the element at or beside the caret with its next or previous sibling, at top
     * level among the top-level forms. The caret on a form's opener or prefix takes that
     * form as the element. A discarded datum is no element: one under the caret refuses.
     */
    private static Change dragElement(Reader reader, int at, boolean forward) {
        // The caret on the discard itself: the discarded span covers the prefix's end.
        if (reader.isDiscarded(at + 1))
            return null;
        Context context = collection(reader, at, false);
        if (context != null && !context.form().complete())
            return null;
        List<? extends Datum> siblings = context == null ? reader.roots() : context.form().children();
        Datum moved = current(reader, at);
        // No datum at the caret: no element to drag, not a search for one.
        return moved == null ? null : swap(reader, siblings, moved, siblings.indexOf(moved), forward);
    }

    /**
     * Swaps the moved datum with its next or previous sibling, keeping the text between
     * them where it is and putting the caret at the head of the moved text.
     */
    private static Change swap(Reader reader, List<? extends Datum> siblings, Datum moved, int index,
            boolean forward) {
        String s = reader.source();
        int other = forward ? index + 1 : index - 1;
        if (moved == null || index < 0 || !moved.complete() || moved.dot() || other < 0 || other >= siblings.size())
            return null;
        Datum sibling = siblings.get(other);
        if (!sibling.complete() || sibling.dot())
            return null;
        Datum first = forward ? moved : sibling, second = forward ? sibling : moved;
        String gap = s.substring(first.end(), second.start());
        String left = separator(reader, first.start() - 1, second.start());
        // The swap puts the elements' inner edges together: where the gap was empty, the
        // boundary must separate them so they do not lex as one token. A gap holding a
        // discard or comment keeps its text, but its own edges need the same check.
        String middle = gap.isEmpty() ? separator(reader, second.end() - 1, first.start())
                : separator(reader, second.end() - 1, first.end()) + gap
                        + separator(reader, second.start() - 1, first.start());
        String right = separator(reader, first.end() - 1, second.end());
        String text = left + s.substring(second.start(), second.end()) + middle
                + s.substring(first.start(), first.end()) + right;
        // The caret follows the moved text: at its head, after the sibling and the gap
        // when it moved forward, just after the left separator when it moved back.
        int caret = forward ? first.start() + left.length() + (second.end() - second.start()) + middle.length()
                : first.start() + left.length();
        return new Change(first.start(), second.end(), text, caret);
    }

    /** The form enclosing a form, or null at top level. */
    private static Datum parent(Reader reader, Context context) {
        Context outer = collection(reader, context.form().start(), false);
        return outer == null ? null : outer.form();
    }

    private static Change slurp(Reader reader, Context context, int at, boolean forward) {
        String s = reader.source();
        Datum form = context.form();
        int i = context.index() + (forward ? 1 : -1);
        if (i < 0 || i >= context.siblings().size())
            return null;
        Datum neighbor = context.siblings().get(i);
        if (!neighbor.complete() || neighbor.dot())
            return null;
        if (forward) {
            int start = form.close(), end = neighbor.end();
            String gap = start > form.open() + 1 ? separator(reader, start - 1, start + 1) : "";
            return new Change(start, end, gap + s.substring(start + 1, end) + s.charAt(start), at);
        }
        int start = neighbor.start(), end = form.open() + 1;
        String open = s.substring(form.start(), end);
        String gap = end < form.close() ? separator(reader, form.start() - 1, end) : "";
        return new Change(start, end, open + s.substring(start, form.start()) + gap,
                at < end ? start + at - form.start() : at + gap.length());
    }

    private static Change barf(Reader reader, Datum form, int at, boolean forward) {
        String s = reader.source();
        List<? extends Datum> children = form.children();
        if (children.isEmpty())
            return null;
        if (forward) {
            Datum last = children.getLast();
            int gap = children.size() == 1 ? form.open() + 1 : children.get(children.size() - 2).end();
            int start = whitespace(s, gap, last.start()) ? gap : last.start();
            int close = form.close();
            String outside = !Character.isWhitespace(s.charAt(start)) ? " " : "";
            String suffix = separator(reader, close - 1, close + 1);
            int caret = at == close ? start : at < start ? at : at + 1 + outside.length();
            return new Change(start, close + 1, s.charAt(close) + outside + s.substring(start, close) + suffix, caret);
        }
        Datum first = children.getFirst();
        int next = children.size() == 1 ? form.close() : children.get(1).start();
        int end = whitespace(s, first.end(), next) ? next : first.end();
        int openEnd = form.open() + 1;
        String before = separator(reader, form.start() - 1, openEnd);
        String between = Character.isWhitespace(s.charAt(end - 1)) ? "" : " ";
        String emitted = s.substring(openEnd, end);
        String opener = s.substring(form.start(), openEnd);
        int caret = at < openEnd ? at + before.length() + emitted.length() + between.length()
                : at < end ? form.start() + before.length() + at - openEnd : at + before.length() + between.length();
        return new Change(form.start(), end, before + emitted + between + opener, caret);
    }

    private static Change replaceWith(Reader reader, Datum outer, int start, int end, int at) {
        String s = reader.source();
        start = Math.min(start, end);
        String left = separator(reader, outer.start() - 1, start < end ? start : outer.end());
        String right = start < end ? separator(reader, end - 1, outer.end()) : "";
        Lexeme last = start < end ? lexemeAt(reader, end - 1) : null;
        // A forward splice can cut the newline that terminated an owned line comment.
        if (role(last) == Role.COMMENT && !s.startsWith("#|", last.start())
                && outer.end() < s.length() && s.charAt(outer.end()) != '\n')
            right = "\n";
        return new Change(outer.start(), outer.end(), left + s.substring(start, end) + right,
                outer.start() + left.length() + Math.clamp(at - start, 0, end - start));
    }

    private static Change split(Reader reader, Datum form, int at) {
        if (prefixed(reader, form) || !betweenChildren(reader, form, at))
            return null;
        String s = reader.source();
        int left = trimHorizontal(s, form.open() + 1, at), right = skipHorizontal(s, at, form.close());
        String middle = s.charAt(form.close()) + " " + s.substring(form.start(), form.open() + 1);
        return new Change(left, right, middle, left + 2);
    }

    private static Change join(DelimitedSexpEditing mode, Reader reader, int at) {
        Context context = collection(reader, at, false);
        List<? extends Datum> siblings = context == null ? reader.roots() : context.form().children();
        int right = after(siblings, at);
        if (right == 0 || right == siblings.size())
            return null;
        Datum a = siblings.get(right - 1), b = siblings.get(right);
        String s = reader.source();
        if (b.start() < at || !a.complete() || !b.complete() || a.dot() || b.dot() || !whitespace(s, a.end(), b.start()))
            return null;
        if (a.open() >= 0 && b.open() >= 0) {
            if (prefixed(reader, a) || prefixed(reader, b) || a.vector() != b.vector()
                    || a.open() - a.start() != b.open() - b.start()
                    || !s.regionMatches(a.start(), s, b.start(), a.open() - a.start() + 1))
                return null;
            String gap = a.open() + 1 < a.close() && b.open() + 1 < b.close() ? separator(reader, a.close() - 1, b.open() + 1) : "";
            return new Change(a.close(), b.open() + 1, gap, a.close());
        }
        Lexeme first = lexemeAt(reader, a.start()), second = lexemeAt(reader, b.start());
        if (first == null || second == null || first.end() != a.end() || second.end() != b.end() || first.role() != second.role())
            return null;
        if (first.role() == Role.STRING)
            return mode.canJoinStrings(s, a.end() - 1, b.start())
                    ? new Change(a.end() - 1, b.start() + 1, "", a.end() - 1) : null;
        if (first.role() != Role.ATOM)
            return null;
        String merged = s.substring(a.start(), a.end()) + s.substring(b.start(), b.end());
        Reader candidate = mode.parse(merged);
        if (candidate.tokens().size() != 1 || candidate.tokens().getFirst().role() != Role.ATOM || candidate.hasError(0, merged.length()))
            return null;
        return new Change(a.start(), b.end(), merged, a.end());
    }

    private static boolean betweenChildren(Reader reader, Datum form, int at) {
        if (at <= form.open() || at > form.close() || !boundary(reader, at))
            return false;
        List<? extends Datum> children = form.children();
        int i = after(children, at);
        return i == children.size() || children.get(i).start() >= at;
    }

    private static boolean prefixed(Reader reader, Datum form) {
        return lexemeAt(reader, form.open()).start() != form.start();
    }

    private static String separator(Reader reader, int left, int right) {
        String source = reader.source();
        if (left < 0 || right >= source.length() || !constituent(source.charAt(right)))
            return "";
        if (constituent(source.charAt(left)))
            return " ";
        // Even a space, quote or parenthesis can end a symbol or character
        // literal. Unlike a real delimiter it doesn't separate the next token.
        Role role = role(lexemeAt(reader, left));
        return role == Role.ATOM || role == Role.CHARACTER ? " " : "";
    }

    private static boolean constituent(char c) { return !Character.isWhitespace(c) && "()\"".indexOf(c) < 0; }

    private static boolean whitespace(String s, int from, int to) {
        for (int i = from; i < to; i++)
            if (!Character.isWhitespace(s.charAt(i)))
                return false;
        return true;
    }

    private static int skipHorizontal(String s, int first, int last) {
        while (first < last && (s.charAt(first) == ' ' || s.charAt(first) == '\t'))
            ++first;
        return first;
    }

    private static int trimHorizontal(String s, int first, int last) {
        while (last > first && (s.charAt(last - 1) == ' ' || s.charAt(last - 1) == '\t'))
            --last;
        return last;
    }
}
