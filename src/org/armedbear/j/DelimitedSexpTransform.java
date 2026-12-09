/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.armedbear.j.DelimitedSexpEditing.*;

import java.util.List;
import org.armedbear.j.StructuralEditing.Operation;

final class DelimitedSexpTransform {
    private DelimitedSexpTransform() {}

    static Change plan(DelimitedSexpEditing mode, Reader reader, int at, Operation operation) {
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
        // The killing splices splice the enclosing form and cut at the caret, so the caret
        // may sit on a child's opener: select the parent there, not the child under it.
        Context context = collection(reader, at, operation != Operation.RAISE_SEXP
                && operation != Operation.SPLIT_SEXP
                && operation != Operation.SPLICE_KILLING_FORWARD && operation != Operation.SPLICE_KILLING_BACKWARD);
        if (context == null || !context.form().complete())
            return null;
        Datum form = context.form();
        return switch (operation) {
            case SLURP_FORWARD -> slurp(reader.source(), context, at, true);
            case SLURP_BACKWARD -> slurp(reader.source(), context, at, false);
            case BARF_FORWARD -> barf(reader.source(), form, at, true);
            case BARF_BACKWARD -> barf(reader.source(), form, at, false);
            case RAISE_SEXP -> {
                Datum keep = current(reader, at);
                if (keep == null || keep == form || !keep.complete() || keep.dot() || prefixed(reader, form))
                    yield null;
                yield replaceWith(reader, form, keep.start(), keep.end(), at);
            }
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
            default -> throw new UnsupportedOperationException(operation.toString());
        };
    }

    private static Change slurp(String s, Context context, int at, boolean forward) {
        Datum form = context.form();
        int i = context.index() + (forward ? 1 : -1);
        if (i < 0 || i >= context.siblings().size())
            return null;
        Datum neighbor = context.siblings().get(i);
        if (!neighbor.complete() || neighbor.dot())
            return null;
        if (forward) {
            int start = form.close(), end = neighbor.end();
            String gap = start > form.open() + 1 ? separator(s, start - 1, start + 1) : "";
            return new Change(start, end, gap + s.substring(start + 1, end) + s.charAt(start), at);
        }
        int start = neighbor.start(), end = form.open() + 1;
        String open = s.substring(form.start(), end);
        String gap = end < form.close() ? separator(s, form.start() - 1, end) : "";
        return new Change(start, end, open + s.substring(start, form.start()) + gap,
                at < end ? start + at - form.start() : at + gap.length());
    }

    private static Change barf(String s, Datum form, int at, boolean forward) {
        List<? extends Datum> children = form.children();
        if (children.isEmpty())
            return null;
        if (forward) {
            Datum last = children.getLast();
            int gap = children.size() == 1 ? form.open() + 1 : children.get(children.size() - 2).end();
            int start = whitespace(s, gap, last.start()) ? gap : last.start();
            int close = form.close();
            String outside = !Character.isWhitespace(s.charAt(start)) ? " " : "";
            String suffix = separator(s, close - 1, close + 1);
            int caret = at == close ? start : at < start ? at : at + 1 + outside.length();
            return new Change(start, close + 1, s.charAt(close) + outside + s.substring(start, close) + suffix, caret);
        }
        Datum first = children.getFirst();
        int next = children.size() == 1 ? form.close() : children.get(1).start();
        int end = whitespace(s, first.end(), next) ? next : first.end();
        int openEnd = form.open() + 1;
        String before = separator(s, form.start() - 1, openEnd);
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
        String left = start < end ? separator(s, outer.start() - 1, start) : separator(s, outer.start() - 1, outer.end());
        String right = start < end ? separator(s, end - 1, outer.end()) : "";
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
            String gap = a.open() + 1 < a.close() && b.open() + 1 < b.close() ? separator(s, a.close() - 1, b.open() + 1) : "";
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

    private static String separator(String s, int left, int right) {
        return left >= 0 && right < s.length() && constituent(s.charAt(left)) && constituent(s.charAt(right)) ? " " : "";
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
