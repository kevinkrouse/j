/*
 * VimStructure.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.vim;

import java.util.List;
import java.util.function.Function;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.StructuralEditing;
import org.armedbear.j.StructuralEditing.Element;
import org.armedbear.j.StructuralEditing.ElementKind;
import org.armedbear.j.StructuralEditing.Level;
import org.armedbear.j.StructuralEditing.Structure;

/**
 * vim-sexp's element motions and text objects, over the mode's reader.
 *
 * An element is a datum directly inside a form, or at the top level, with its
 * reader prefixes: {@code 'x}, {@code #_x} and {@code (a b)} are one element
 * each. The motions stay among the elements of the form around the caret;
 * a caret on a form's delimiter is on that form, an element of the form
 * outside it.
 *
 * <p>Where the reader has nothing to say -- a comment, the inside of a
 * string, a REPL transcript line, a mode without an element reader -- the
 * element motions are the WORD motions and the top-level ones the section
 * motions, as ( and ) are sentences there. A reader whose view is stale or
 * broken refuses instead.
 */
final class VimStructure {
    private VimStructure() {}

    /** A motion's result: where to go, or to run the core motion instead. */
    private record Moved(Position to, boolean fallback) {}

    private static final Moved FALLBACK = new Moved(null, true);
    private static final Moved REFUSED = new Moved(null, false);

    // ------------------------------------------------------------ motions

    /**
     * W B E gE -- to the next or previous element head or tail, bounded by the
     * enclosing form. A W with no element after the caret's goes to that
     * element's tail, and a gE with none before to its head, as vim-sexp's do;
     * under an operator that tail is taken, so {@code dW} on the last element
     * deletes it.
     */
    static Position moveByElements(MotionContext ctx, Position from) {
        final Moved moved = move(ctx.editor.getBuffer(), from, s -> {
            if (inLiteral(s))
                return FALLBACK;
            final Located here = locate(s);
            return here == null ? REFUSED : new Moved(step(ctx, s, here.children, s.caret()), false);
        });
        return moved.fallback ? VimMotions.moveByWords(ctx, from) : moved.to;
    }

    /**
     * [[ ]] -- to the previous or next top-level form head, by the reader
     * rather than by the first column: two forms on one line are two forms.
     */
    static Position moveByTopLevelForms(MotionContext ctx, Position from) {
        final Moved moved = move(ctx.editor.getBuffer(), from, s -> {
            if (inLiteral(s))
                return FALLBACK;
            final List<Level> levels = s.levels();
            return new Moved(step(ctx, s, levels.get(levels.size() - 1).children(), s.caret()), false);
        });
        return moved.fallback ? VimMotions.moveBySection(ctx, from) : moved.to;
    }

    private static Position step(MotionContext ctx, Structure s, List<Element> children, int caret) {
        final boolean forward = ctx.arg("forward");
        final boolean tail = ctx.arg("wordEnd");
        int c = caret;
        boolean boundedTail = false;
        for (int n = 0; n < ctx.count; n++) {
            final int j;
            if (forward && !tail)
                j = firstStartAfter(children, c);
            else if (forward)
                // Past the whole character the caret is on: c + 1 is still
                // inside a surrogate pair, whose element is the caret's own.
                j = firstEndAfter(children, c + width(s, c));
            else if (!tail)
                j = firstStartAfter(children, c - 1) - 1;
            else
                j = firstEndAfter(children, c) - 1;
            if (j >= 0 && j < children.size()) {
                final Element e = children.get(j);
                if (!e.complete())
                    return null;
                c = tail ? e.end() - 1 : e.start();
                continue;
            }
            // Out of elements: W stops on its element's tail, gE on its head.
            final int i = indexAt(children, c);
            if (i >= 0 && forward != tail) {
                final Element e = children.get(i);
                if (!e.complete())
                    return null;
                if (forward) {
                    // On a form's closer there is nothing to take.
                    if (ctx.forOperator && !(e.kind() == ElementKind.FORM && c == e.end() - 1))
                        boundedTail = true;
                    c = e.end() - 1;
                } else {
                    c = e.start();
                }
            }
            break;
        }
        if (boundedTail)
            return s.position().apply(c + 1);
        // An inclusive operator with nowhere to go -- E on a form's last
        // element, gE on its first -- still takes the caret's own character,
        // as vim-sexp's do; never a delimiter of the form the caret is on.
        if (c == caret && tail && ctx.forOperator) {
            final int i = indexAt(children, c);
            if (i >= 0 && children.get(i).complete() && children.get(i).kind() != ElementKind.FORM)
                return s.position().apply(c);
            return null;
        }
        return c == caret ? null : on(s, c, tail);
    }

    /** How many source characters the one at offset takes: two for a surrogate pair. */
    private static int width(Structure s, int offset) {
        final Position p = s.position().apply(offset);
        final String text = p.getLine().getText();
        final int at = p.getOffset();
        return text != null && at < text.length() ? Character.charCount(text.codePointAt(at)) : 1;
    }

    /** The caret position for an offset: an element's tail is its last character. */
    private static Position on(Structure s, int offset, boolean tail) {
        if (!tail)
            return s.position().apply(offset);
        final Position after = s.position().apply(offset + 1);
        return new Position(after.getLine(), CodePoints.previous(after.getLine(), after.getOffset()));
    }

    // ------------------------------------------------------- text objects

    /**
     * [e ]e -- the element before or after the caret's, or [count] of them.
     * Without an operator they select it, entering Visual mode.
     */
    static VimRange adjacentElement(MotionContext ctx, Position from, boolean inner) {
        final boolean forward = ctx.arg("forward");
        return select(ctx.editor.getBuffer(), from, s -> {
            final Located here = locate(s);
            if (here == null || here.children.isEmpty())
                return null;
            final List<Element> children = here.children;
            final int c = s.caret();
            int j;
            if (here.index >= 0)
                j = here.index + (forward ? 1 : -1);
            else
                j = forward ? firstStartAfter(children, c) : firstEndAfter(children, c) - 1;
            // On the blanks after the last element there is none after it,
            // as vim-sexp's: it refuses.
            if (here.index < 0 && j == children.size())
                return null;
            if (j < 0 || j >= children.size())
                j = here.index >= 0 ? here.index : 0;
            final int k = clamp(j + (forward ? 1L : -1L) * (ctx.count - 1), children.size());
            // An unclosed form's provisional end can run to the end of the
            // buffer: an operator must not take that.
            for (int i = Math.min(j, k); i <= Math.max(j, k); i++)
                if (!children.get(i).complete())
                    return null;
            return span(s, children, Math.min(j, k), Math.max(j, k));
        });
    }

    /**
     * if af -- the enclosing form without or with its delimiters, never its
     * surroundings; [count] forms out. On a delimiter, that form; outside any
     * form, the element at the caret.
     */
    static VimRange form(MotionContext ctx, Position from, boolean inner) {
        return select(ctx.editor.getBuffer(), from, s -> {
            final Located here = locate(s);
            if (here == null)
                return null;
            Structure within = s;
            final Element on = here.index >= 0 ? here.children.get(here.index) : null;
            if (on != null && on.kind() == ElementKind.FORM
                    && (s.caret() < on.innerStart() || s.caret() >= on.innerEnd()))
                within = structure(ctx.editor.getBuffer(), s.position().apply(on.innerStart()));
            if (within == null)
                return null;
            final List<Level> levels = within.levels();
            if (levels.size() == 1)
                return current(s, here);
            return formRange(ctx, within, levels.get(Math.min(ctx.count, levels.size() - 1) - 1), inner, false);
        });
    }

    /** iF aF -- the top-level form the caret is in. */
    static VimRange topLevelForm(MotionContext ctx, Position from, boolean inner) {
        return select(ctx.editor.getBuffer(), from, s -> {
            final List<Level> levels = s.levels();
            if (levels.size() > 1)
                return formRange(ctx, s, levels.get(levels.size() - 2), inner, true);
            final Located here = locate(s);
            if (here == null)
                return null;
            final Element on = here.index >= 0 ? here.children.get(here.index) : null;
            if (on == null || on.kind() != ElementKind.FORM)
                return current(s, here);
            final Structure within = structure(ctx.editor.getBuffer(), s.position().apply(on.innerStart()));
            return within == null ? null : formRange(ctx, within, within.levels().get(0), inner, true);
        });
    }

    /** Whether the reader speaks for the position, so that == takes forms there rather than lines. */
    static boolean formsAt(Buffer buffer, Position at) {
        return structural(buffer, at);
    }

    /**
     * == and =- on a top-level comment: the comment's own line. A comment is
     * no element, so the form queries would take the next form instead.
     */
    static VimRange topLevelComment(MotionContext ctx, Position from) {
        return select(ctx.editor.getBuffer(), from, s -> {
            final Element literal = s.literal();
            if (literal == null || literal.kind() != ElementKind.COMMENT || s.levels().size() > 1)
                return null;
            return VimRange.lines(s.position().apply(literal.start()).getLine(),
                    s.position().apply(literal.end() - 1).getLine());
        });
    }

    /**
     * Visual = -- the selection grown to take whole the elements it takes part
     * of, among the children of the innermost form holding both its ends, as
     * vim-sexp's does; null to take the selection as it is.
     */
    static VimRange wholeElements(Editor editor, VimRange range) {
        final Buffer buffer = editor.getBuffer();
        if (range.isEmpty() || !structural(buffer, range.start))
            return null;
        // The last character the range takes; a line's end stands for its newline.
        final Position end;
        if (range.linewise)
            end = new Position(range.last, range.last.length());
        else if (range.end.getOffset() > 0)
            end = new Position(range.end.getLine(), range.end.getOffset() - 1);
        else if (range.end.getLine().previous() != null)
            end = new Position(range.end.getLine().previous(), range.end.getLine().previous().length());
        else
            return null;
        return read(buffer, () -> {
            final Structure s = structure(buffer, range.start);
            final Structure e = structure(buffer, end);
            if (s == null || e == null)
                return null;
            final int a = s.caret();
            final Level level = holding(s, a, e.caret());
            Line first = range.start.getLine();
            Line last = range.lastLine();
            for (Element child : level.children()) {
                if (child.start() <= a && a < child.end())
                    first = s.position().apply(child.start()).getLine();
                if (child.start() <= e.caret() && e.caret() < child.end())
                    last = s.position().apply(child.end()).getLine();
            }
            return VimRange.lines(first, last);
        });
    }

    /** is as -- the string or regex literal at the caret, without or with its quotes. */
    static VimRange string(MotionContext ctx, Position from, boolean inner) {
        return select(ctx.editor.getBuffer(), from, s -> {
            final Element literal = s.literal();
            if (literal == null || literal.kind() != ElementKind.STRING || !literal.complete())
                return null;
            if (!inner)
                return range(s, literal.open(), literal.end());
            if (literal.innerStart() == literal.innerEnd() && !ctx.forOperator)
                return null;
            return range(s, literal.innerStart(), literal.innerEnd());
        });
    }

    /**
     * ie ae -- the element at the caret, or [count] of them: a comment or a
     * string, a form when on one of its delimiters, a prefixed datum when on
     * a prefix, else the atom. ae takes the whitespace a deletion should. In
     * Visual mode ae takes whole the elements the selection touches, at the
     * innermost level holding both its ends, and after an ae grows by one.
     */
    static VimRange element(MotionContext ctx, Position from, boolean inner) {
        final Buffer buffer = ctx.editor.getBuffer();
        return select(buffer, from, s -> {
            final Element literal = s.literal();
            if (literal != null && literal.kind() == ElementKind.COMMENT) {
                int end = literal.end();
                if (!inner) {
                    int after = end;
                    while (s.space().test(after))
                        ++after;
                    if (after == end || !beside(s, literal.start() - 1) || !beside(s, after))
                        end = after;
                    else
                        end = after - 1; // Leave a separator between the surviving tokens.
                }
                return range(s, literal.start(), end);
            }
            final Located here = locate(s);
            if (here == null || here.children.isEmpty())
                return null;
            Level level = here.level;
            List<Element> children = here.children;
            final int c = s.caret();
            int first = -1;
            int last = -1;
            final Position mark = ctx.editor.getMark();
            final boolean extending = mark != null && ctx.state.isElementSelection(mark, from);
            if (!inner && !ctx.forOperator && ctx.state.getMode().isVisual() && mark != null
                    && (!mark.equals(from) || extending)) {
                final Structure other = structure(buffer, mark);
                if (other != null) {
                    final int start = Math.min(c, other.caret());
                    final int end = Math.max(c, other.caret()) + 1;
                    final Level holding = holding(s, start, end - 1);
                    final List<Element> elements = holding.children();
                    final int a = firstEndAfter(elements, start);
                    final int b = firstStartAfter(elements, end - 1) - 1;
                    if (a <= b) {
                        level = holding;
                        children = elements;
                        first = a;
                        // A selection ae made grows by [count] elements; any
                        // other first takes whole the elements it touches.
                        last = clamp(b + (long) ctx.count - (extending ? 0 : 1), children.size());
                    }
                }
            }
            if (first < 0) {
                first = here.index >= 0 ? here.index : firstStartAfter(children, c);
                // On the blanks after the last element there is none to
                // take, as vim-sexp's: it refuses.
                if (first == children.size())
                    return null;
                last = clamp(first + (long) ctx.count - 1, children.size());
            }
            for (int i = first; i <= last; i++)
                if (!children.get(i).complete())
                    return null;
            return inner ? span(s, children, first, last) : outer(buffer, s, level, children, first, last);
        });
    }

    private static boolean beside(Structure s, int offset) {
        if (offset < 0 || s.space().test(offset))
            return false;
        final Position p = s.position().apply(offset);
        return p != null && p.getOffset() < p.getLine().length();
    }

    private static int keepLineComment(Buffer buffer, Structure s, int lead, int start) {
        final Structure before = structure(buffer, s.position().apply(lead - 1));
        final Element comment = before == null ? null : before.literal();
        if (comment == null || comment.kind() != ElementKind.COMMENT || comment.end() >= start)
            return lead;
        final Position head = s.position().apply(comment.start());
        return head.getLine().charAt(head.getOffset()) == ';' ? comment.end() + 1 : lead;
    }

    /**
     * The whitespace ae takes, vim-sexp's: up to the next element, and back
     * to the opener as well for a form's first element; for the last, back to
     * the element before and on to the closer. At the top level lines are
     * never joined: only blanks on the element's own line go with it.
     */
    private static VimRange outer(Buffer buffer, Structure s, Level level, List<Element> children, int first, int last) {
        final Element a = children.get(first);
        final Element b = children.get(last);
        final boolean previous = first > 0;
        final boolean next = last + 1 < children.size();
        int start = a.start();
        int end = b.end();
        if (level.form() != null) {
            final int before = previous ? children.get(first - 1).end() : level.form().innerStart();
            final int after = next ? children.get(last + 1).start() : level.form().innerEnd();
            int lead = start;
            while (lead > before && s.space().test(lead - 1))
                --lead;
            int trail = end;
            while (trail < after && s.space().test(trail))
                ++trail;
            if (!next || !previous)
                start = lead < start && lead > before ? keepLineComment(buffer, s, lead, start) : lead;
            end = trail;
            return range(s, start, end);
        }
        final Position tail = s.position().apply(end);
        final int blanksAfter = blanks(tail.getLine().getText(), tail.getOffset(), 1);
        int trail = end;
        while (s.space().test(trail) && (!next || trail < children.get(last + 1).start()))
            ++trail;
        if (next && trail - end <= blanksAfter && trail == children.get(last + 1).start())
            return range(s, start, trail);
        if (blanksAfter > 0)
            return range(s, start, end + Math.min(blanksAfter, trail - end));
        // The blanks counted in source offsets, so a REPL prompt's own space
        // is never taken: they go with the element only where a non-blank
        // source character precedes them on the element's line, which also
        // leaves the indentation of an element that starts its line alone.
        final Position head = s.position().apply(start);
        int lead = start;
        while (lead > 0 && s.space().test(lead - 1))
            --lead;
        if (lead > 0 && s.position().apply(lead - 1).getLine() == head.getLine())
            start = lead;
        return range(s, start, end);
    }

    /** How many blanks run from offset in the given direction on the line. */
    private static int blanks(String text, int offset, int direction) {
        int n = 0;
        for (int i = direction > 0 ? offset : offset - 1; i >= 0 && i < text.length(); i += direction) {
            final char ch = text.charAt(i);
            if (ch != ' ' && ch != '\t' && ch != ',')
                break;
            ++n;
        }
        return n;
    }

    /** A form's span; aF's with its reader prefixes, so {@code daF} leaves no quote to take the next datum. */
    private static VimRange formRange(MotionContext ctx, Structure s, Level level, boolean inner, boolean prefixes) {
        final Element form = level.form();
        if (!form.complete())
            return null;
        if (!inner)
            return range(s, prefixes ? form.start() : form.open(), form.end());
        final List<Element> children = level.children();
        if (children.isEmpty())
            return ctx.forOperator ? range(s, form.innerStart(), form.innerStart()) : null;
        return span(s, children, 0, children.size() - 1);
    }

    /**
     * The element at the caret, or the next one, or on the blanks after the
     * last that one, as vim-sexp's == takes it; at the top level, if and iF
     * take it whole.
     */
    private static VimRange current(Structure s, Located here) {
        final List<Element> children = here.children;
        int i = here.index >= 0 ? here.index : firstStartAfter(children, s.caret());
        if (i == children.size())
            i = children.size() - 1;
        if (i < 0 || !children.get(i).complete())
            return null;
        return span(s, children, i, i);
    }

    private static VimRange span(Structure s, List<Element> children, int first, int last) {
        return range(s, children.get(first).start(), children.get(last).end());
    }

    private static VimRange range(Structure s, int start, int end) {
        return new VimRange(s.position().apply(start), s.position().apply(end));
    }

    // ------------------------------------------------------------ helpers

    /** The children the caret walks among, and the one it is on, or -1 between them. */
    private record Located(Level level, List<Element> children, int index) {}

    /** On a form's closer the caret is on that form, an element of the form outside it. */
    private static Located locate(Structure s) {
        final List<Level> levels = s.levels();
        Level level = levels.get(0);
        if (level.form() != null && s.caret() >= level.form().innerEnd())
            level = levels.get(1);
        final List<Element> children = level.children();
        return new Located(level, children, indexAt(children, s.caret()));
    }

    /**
     * Whether the element motions should be the WORD motions here: in a
     * comment, inside a string or on a line the reader does not own. True too
     * when the mode has no element reader, which is what makes {@code cW} and
     * {@code dW} keep their word rules there.
     */
    static boolean wordsAt(Editor editor, Position at) {
        final Buffer buffer = editor.getBuffer();
        if (!structural(buffer, at))
            return true;
        final Boolean literal = read(buffer, () -> {
            final Structure s = structure(buffer, at);
            return s != null && inLiteral(s);
        });
        return literal != null && literal;
    }

    private static boolean inLiteral(Structure s) {
        final Element literal = s.literal();
        if (literal == null)
            return false;
        return literal.kind() == ElementKind.COMMENT
                || s.caret() >= literal.innerStart() && s.caret() < literal.innerEnd();
    }

    private static boolean structural(Buffer buffer, Position at) {
        return buffer.getEditInputPolicy().allowsAssists()
                && !buffer.getFormatter().isPairingOpaqueLine(at.getLine())
                && buffer.getMode().getStructuralEditing().supports(StructuralEditing.Operation.ELEMENTS);
    }

    /** A motion's query: the core motion where the reader has nothing to say. */
    private static Moved move(Buffer buffer, Position at, Function<Structure, Moved> body) {
        if (!structural(buffer, at))
            return FALLBACK;
        final Moved moved = read(buffer, () -> {
            final Structure s = structure(buffer, at);
            return s == null ? REFUSED : body.apply(s);
        });
        return moved == null ? REFUSED : moved;
    }

    /** A text object's query: nothing where the reader has nothing to say. */
    private static VimRange select(Buffer buffer, Position at, Function<Structure, VimRange> body) {
        if (!structural(buffer, at))
            return null;
        return read(buffer, () -> {
            final Structure s = structure(buffer, at);
            return s == null ? null : body.apply(s);
        });
    }

    private static Structure structure(Buffer buffer, Position at) {
        return buffer.contains(at.getLine()) ? buffer.getMode().getStructuralEditing().structure(buffer, at) : null;
    }

    private static <T> T read(Buffer buffer, java.util.function.Supplier<T> body) {
        try {
            buffer.lockRead();
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        try {
            return body.get();
        }
        finally {
            buffer.unlockRead();
        }
    }

    /** An index clamped to a list's, in long so that a huge count cannot overflow first. */
    private static int clamp(long index, int size) {
        return (int) Math.max(0, Math.min(size - 1, index));
    }

    /** The innermost level whose inside holds offsets a to b, the top level at worst. */
    private static Level holding(Structure s, int a, int b) {
        final List<Level> levels = s.levels();
        for (Level level : levels) {
            final Element form = level.form();
            if (form == null || form.innerStart() <= a && b < form.innerEnd())
                return level;
        }
        return levels.get(levels.size() - 1);
    }

    /** The first child starting after offset, or size. */
    private static int firstStartAfter(List<Element> children, int offset) {
        int low = 0, high = children.size();
        while (low < high) {
            final int mid = (low + high) >>> 1;
            if (children.get(mid).start() <= offset)
                low = mid + 1;
            else
                high = mid;
        }
        return low;
    }

    /** The first child ending after offset, or size. */
    private static int firstEndAfter(List<Element> children, int offset) {
        int low = 0, high = children.size();
        while (low < high) {
            final int mid = (low + high) >>> 1;
            if (children.get(mid).end() <= offset)
                low = mid + 1;
            else
                high = mid;
        }
        return low;
    }

    /** The child the offset is in, or -1. */
    private static int indexAt(List<Element> children, int offset) {
        final int i = firstEndAfter(children, offset);
        return i < children.size() && children.get(i).start() <= offset ? i : -1;
    }
}
