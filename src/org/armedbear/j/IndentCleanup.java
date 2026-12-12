/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.armedbear.j.util.Utilities;

/**
 * What indenting a range does besides indenting, by preference.
 *
 * <p>indentRemovesExtraWhitespace takes out trailing whitespace, whitespace just
 * inside brackets and blank lines past two in a row, and keeps runs of spaces
 * between elements, which are usually alignment. In modes with reader forms a
 * closer also moves up to the element before it, and an opener that ends its
 * line takes up the element after it, as vim-sexp's cleanup does; elsewhere a
 * closer alone on its line is layout. indentAlignsComments lines up the
 * end-of-line comments of each block of lines.
 *
 * <p>Both go by the mode's lexical contexts, so strings and block comments are
 * never changed; IndentCommands runs them only where the mode says those
 * contexts cover every literal. They run under the buffer's write lock,
 * inside the indent's compound edit, and the positions they are given keep
 * to their text.
 */
final class IndentCleanup {
    /** The blank lines in a row that stay, as vim-sexp's g:sexp_cleanup_keep_empty_lines=2. */
    private static final int KEPT_BLANK_LINES = 2;

    private final Editor editor;
    private final Buffer buffer;
    private final Mode mode;
    /** The mode's bracket pairs; quotes, which open and close alike, are not brackets. */
    private final PairTable pairs;
    private final List<Position> follow;
    private final Line uncertainFrom;
    /** Each line's contexts from the formatter in one pass, or null where it cannot say in bulk. */
    private final Map<Line, LexicalContext[]> contexts = new HashMap<>();

    /** A span of whitespace to take out, half open. */
    private record Span(Line startLine, int startOffset, Line endLine, int endOffset) {
        Position start() {
            return new Position(startLine, startOffset);
        }

        Position end() {
            return new Position(endLine, endOffset);
        }
    }

    private static final Comparator<Span> BY_START = Comparator
            .comparingInt((Span s) -> s.startLine.lineNumber())
            .thenComparingInt(Span::startOffset);

    IndentCleanup(Editor editor, List<Position> follow, Line last) {
        this.editor = editor;
        this.buffer = editor.getBuffer();
        this.mode = buffer.getMode();
        this.pairs = PairTable.forPairs(mode.getReaderPairs());
        this.follow = follow;
        this.uncertainFrom = mode.translatesUnicodeEscapes() ? firstUnicodeEscape(last) : null;
    }

    private Line firstUnicodeEscape(Line last) {
        for (Line line = buffer.getFirstLine(); line != null; line = line.next()) {
            final String text = line.getText();
            for (int i = text.indexOf("\\u"); i >= 0; i = text.indexOf("\\u", i + 2)) {
                if (escaped(text, i))
                    continue;
                int digit = i + 2;
                while (digit < text.length() && text.charAt(digit) == 'u')
                    ++digit;
                if (digit + 4 <= text.length() && java.util.HexFormat.isHexDigit(text.charAt(digit))
                        && java.util.HexFormat.isHexDigit(text.charAt(digit + 1))
                        && java.util.HexFormat.isHexDigit(text.charAt(digit + 2))
                        && java.util.HexFormat.isHexDigit(text.charAt(digit + 3)))
                    return line;
            }
            if (line == last)
                break;
        }
        return null;
    }

    private boolean hasReliableContexts(Line first) {
        return uncertainFrom == null || first.lineNumber() < uncertainFrom.lineNumber();
    }

    // ------------------------------------------------------------ whitespace

    /**
     * Takes out the extra whitespace of first..last, and returns the range's
     * last line, which a closer moving up may have joined to the one before.
     */
    Line removeExtraWhitespace(Line first, Line last) {
        contexts.clear();
        if (buffer.needsRenumbering())
            buffer.renumber();
        if (!hasReliableContexts(first))
            return last;
        final boolean joins = mode.getStructuralEditing().supports(StructuralEditing.Operation.CONTAINING_FORM);
        final int top = first.lineNumber();
        final int bottom = last.lineNumber();
        final List<Span> spans = new ArrayList<>();
        final List<Line> blanks = new ArrayList<>();
        for (Line line = first; line != null && line != uncertainFrom && line.lineNumber() <= bottom; line = line.next()) {
            trailing(line, spans);
            insideBrackets(line, top, bottom, joins, spans);
            if (line.isBlank() && context(line, 0) == LexicalContext.NEUTRAL) {
                blanks.add(line);
            } else {
                blankRun(blanks, spans);
                blanks.clear();
            }
        }
        blankRun(blanks, spans);
        return apply(merge(spans), last);
    }

    /** The whitespace a line ends with, unless a string or block comment goes on past it. */
    private void trailing(Line line, List<Span> spans) {
        final String text = line.getText();
        final int end = codeEnd(text, text.length());
        if (end == text.length())
            return;
        final LexicalContext at = context(line, end);
        final boolean removable = at == LexicalContext.NEUTRAL
                || at == LexicalContext.COMMENT
                        && (line.next() == null || context(line.next(), 0) != LexicalContext.COMMENT);
        if (removable)
            spans.add(new Span(line, end, line, text.length()));
    }

    /** The whitespace after each opener and before each closer on the line. */
    private void insideBrackets(Line line, int top, int bottom, boolean joins, List<Span> spans) {
        final String text = line.getText();
        final int length = text.length();
        for (int i = 0; i < length; i++) {
            final char c = text.charAt(i);
            final boolean opener = pairs.isOpener(c) && pairs.closerFor(c) != c;
            if (!opener && !(pairs.isCloser(c) && !pairs.isOpener(c)))
                continue;
            if (context(line, i) != LexicalContext.NEUTRAL || escaped(text, i))
                continue;
            if (opener) {
                int j = i + 1;
                while (j < length && blank(text.charAt(j)))
                    ++j;
                if (j < length) {
                    if (j > i + 1 && commentStart(line) != j)
                        spans.add(new Span(line, i + 1, line, j));
                } else if (joins) {
                    joinAfter(line, i + 1, bottom, spans);
                }
            } else {
                final int j = codeEnd(text, i);
                if (j > 0) {
                    if (j < i)
                        spans.add(new Span(line, j, line, i));
                } else if (joins) {
                    joinBefore(line, i, top, spans);
                }
            }
        }
    }

    /** An opener ending its line: the whitespace down to the next element, unless that is a comment. */
    private void joinAfter(Line line, int from, int bottom, List<Span> spans) {
        for (Line next = line.next(); next != null && next.lineNumber() <= bottom; next = next.next()) {
            if (next.isBlank()) {
                if (context(next, 0) != LexicalContext.NEUTRAL)
                    return;
                continue;
            }
            final String text = next.getText();
            int f = 0;
            while (blank(text.charAt(f)))
                ++f;
            if (context(next, f) == LexicalContext.NEUTRAL && commentStart(next) != f)
                spans.add(new Span(line, from, next, f));
            return;
        }
    }

    /** A closer starting its line: the whitespace up from the element before, unless that ends in a comment. */
    private void joinBefore(Line line, int closer, int top, List<Span> spans) {
        for (Line previous = line.previous(); previous != null && previous.lineNumber() >= top;
                previous = previous.previous()) {
            if (previous.isBlank()) {
                if (context(previous, 0) != LexicalContext.NEUTRAL)
                    return;
                continue;
            }
            final String text = previous.getText();
            if (!escaped(text, text.length()) && context(previous, text.length()) == LexicalContext.NEUTRAL)
                spans.add(new Span(previous, codeEnd(text, text.length()), line, closer));
            return;
        }
    }

    /** Blank lines past the first two of a run, with any whitespace they hold. */
    private static void blankRun(List<Line> blanks, List<Span> spans) {
        if (blanks.size() <= KEPT_BLANK_LINES)
            return;
        final Line kept = blanks.get(KEPT_BLANK_LINES - 1);
        final Line lastBlank = blanks.get(blanks.size() - 1);
        spans.add(new Span(kept, kept.length(), lastBlank, lastBlank.length()));
    }

    /** The spans in order, overlapping or touching ones made one. */
    private static List<Span> merge(List<Span> spans) {
        spans.sort(BY_START);
        final List<Span> merged = new ArrayList<>();
        for (Span span : spans) {
            if (!merged.isEmpty()) {
                final Span previous = merged.get(merged.size() - 1);
                if (!previous.end().isBefore(span.start())) {
                    if (previous.end().isBefore(span.end()))
                        merged.set(merged.size() - 1,
                                new Span(previous.startLine, previous.startOffset, span.endLine, span.endOffset));
                    continue;
                }
            }
            merged.add(span);
        }
        return merged;
    }

    /**
     * Deletes the spans from the last back, so the earlier ones stay where they
     * were found. A protected buffer's transcript is left alone.
     */
    private Line apply(List<Span> spans, Line last) {
        Line end = last;
        boolean joined = false;
        for (int i = spans.size(); i-- > 0;) {
            final Span span = spans.get(i);
            if (buffer.needsRenumbering())
                buffer.renumber();
            final Position start = span.start();
            final Position stop = span.end();
            if (!buffer.getEditInputPolicy().allowsEdit(start, stop))
                continue;
            for (Position p : follow)
                followDeletion(p, start, stop);
            final Region region = new Region(buffer, start, stop);
            editor.getDot().moveTo(start);
            editor.addUndoDeleteRegion(region);
            region.delete();
            if (span.startLine != span.endLine) {
                joined = true;
                if (span.endLine == end)
                    end = span.startLine;
            } else {
                Editor.updateInAllEditors(span.startLine);
            }
        }
        if (joined)
            buffer.repaint();
        return end;
    }

    private static void followDeletion(Position p, Position start, Position end) {
        if (p.getLine() == end.getLine() && p.getOffset() >= end.getOffset())
            p.moveTo(start.getLine(), start.getOffset() + p.getOffset() - end.getOffset());
        else if (!p.isBefore(start) && p.isBefore(end))
            p.moveTo(start);
    }

    // ------------------------------------------------------------ comments

    /**
     * Gives the end-of-line comments of each group in first..last one
     * column, two spaces after the group's longest code line. A blank line
     * ends a group. Only lines from a group's first comment to its last set
     * the column, as vim-sexp's groups do, so a docstring above them does not;
     * a line that would push the column past wrapCol ends the group and
     * counts for neither side. Full-line comments neither move nor count.
     */
    void alignComments(Line first, Line last) {
        if (uncertainFrom != null && buffer.needsRenumbering())
            buffer.renumber();
        if (!hasReliableContexts(first))
            return;
        contexts.clear();
        final List<Line> block = new ArrayList<>();
        for (Line line = first; line != null && line != uncertainFrom; line = line.next()) {
            if (line.isBlank()) {
                alignBlock(block);
                block.clear();
            } else {
                block.add(line);
            }
            if (line == last)
                break;
        }
        alignBlock(block);
    }

    private void alignBlock(List<Line> block) {
        final int size = block.size();
        final int[] comments = new int[size];
        final int[] codeEnds = new int[size];
        final int[] widths = new int[size];
        for (int i = 0; i < size; i++) {
            final Line line = block.get(i);
            final String text = line.getText();
            final int comment = commentStart(line);
            final int code = codeEnd(text, comment < 0 ? text.length() : comment);
            widths[i] = code == 0 || !hasCode(line, code) ? -1 : buffer.getCol(line, code);
            // A line of comments alone neither sets the column nor moves.
            comments[i] = widths[i] < 0 ? -1 : comment;
            codeEnds[i] = code;
        }
        final int wrap = buffer.getIntegerProperty(Property.WRAP_COL);
        int first = -1;
        int last = -1;
        int widest = -1;
        // The widest uncommented line since the group's last comment: it
        // counts only once another comment follows it.
        int pending = -1;
        for (int i = 0; i < size; i++) {
            if (widths[i] < 0)
                continue;
            final boolean commented = comments[i] >= 0;
            if (first >= 0 && wrap > 0 && Math.max(widest, Math.max(pending, widths[i])) + 2 >= wrap) {
                alignGroup(block, comments, codeEnds, first, last, widest + 2);
                first = -1;
            }
            if (first < 0) {
                if (commented) {
                    first = last = i;
                    widest = widths[i];
                    pending = -1;
                }
            } else if (commented) {
                last = i;
                widest = Math.max(widest, Math.max(pending, widths[i]));
                pending = -1;
            } else {
                pending = Math.max(pending, widths[i]);
            }
        }
        if (first >= 0)
            alignGroup(block, comments, codeEnds, first, last, widest + 2);
    }

    /**
     * Whether any character before end is code. A block comment's opener
     * reads neutral at both its characters, the two just before the comment
     * text; its closer reads as comment text. So a line that is nothing but
     * comments has no code and does not set the alignment column.
     */
    private boolean hasCode(Line line, int end) {
        final String text = line.getText();
        final String start = mode.getCommentStart();
        final char lineComment = start != null && !start.isBlank() ? start.trim().charAt(0) : 0;
        for (int i = 0; i < end; i++) {
            if (blank(text.charAt(i)))
                continue;
            final LexicalContext at = context(line, i);
            if (at == LexicalContext.COMMENT)
                continue;
            if (at == LexicalContext.NEUTRAL && i + 1 < end && text.charAt(i + 1) != lineComment
                    && context(line, i + 1) == LexicalContext.NEUTRAL
                    && context(line, i + 2) == LexicalContext.COMMENT) {
                ++i; // The two characters of a block comment opener.
                continue;
            }
            return true;
        }
        return false;
    }

    private void alignGroup(List<Line> block, int[] comments, int[] codeEnds, int first, int last, int column) {
        for (int i = first; i <= last; i++) {
            if (comments[i] < 0)
                continue;
            final Line line = block.get(i);
            final String text = line.getText();
            final int code = codeEnds[i];
            final int pad = column - buffer.getCol(line, code);
            final String aligned = text.substring(0, code) + Utilities.spaces(pad) + text.substring(comments[i]);
            if (aligned.equals(text)
                    || !buffer.getEditInputPolicy().allowsEdit(new Position(line, code), new Position(line, text.length())))
                continue;
            final int delta = aligned.length() - text.length();
            for (Position p : follow) {
                if (p.getLine() != line)
                    continue;
                if (p.getOffset() >= comments[i])
                    p.setOffset(p.getOffset() + delta);
                else if (p.getOffset() > code)
                    p.setOffset(Math.min(p.getOffset(), code + pad));
            }
            editor.getDot().moveTo(line, 0);
            editor.addUndo(SimpleEdit.LINE_EDIT);
            line.setText(aligned);
            buffer.modified();
            Editor.updateInAllEditors(line);
        }
    }

    /**
     * Where the line's comment starts, or -1: the mode's line comment, outside
     * strings. A Lisp's {@code ;;} comment starts with one {@code ;} too, but
     * a lone {@code /} is not a Java comment: the contexts tell them apart.
     */
    private int commentStart(Line line) {
        final String start = mode.getCommentStart();
        if (mode.getCommentEnd() != null || start == null || start.isBlank())
            return -1;
        final String token = start.trim();
        final String text = line.getText();
        final char c = token.charAt(0);
        for (int i = text.indexOf(c); i >= 0; i = text.indexOf(c, i + 1)) {
            if (context(line, i) != LexicalContext.NEUTRAL)
                continue;
            if (context(line, i + 1) == LexicalContext.COMMENT
                    || text.startsWith(token, i) && context(line, i + token.length()) == LexicalContext.COMMENT)
                return i;
        }
        return -1;
    }

    // ------------------------------------------------------------ helpers

    /** The context entering offset on line, as pairing sees it. */
    private LexicalContext context(Line line, int offset) {
        final int at = Math.min(offset, line.length());
        if (!contexts.containsKey(line))
            contexts.put(line, mode.lexicalContexts(buffer, line, line.length()).orElse(null));
        final LexicalContext[] all = contexts.get(line);
        return all != null ? all[at] : mode.lexicalContext(buffer, new Position(line, at));
    }

    /** Where the code before offset ends, leaving out blanks but not one escaped by a backslash. */
    private static int codeEnd(String text, int offset) {
        int end = offset;
        while (end > 0 && blank(text.charAt(end - 1)))
            --end;
        return end < offset && escaped(text, end) ? end + 1 : end;
    }

    /** Whether an odd run of backslashes comes just before offset, making its character literal. */
    private static boolean escaped(String text, int offset) {
        int n = 0;
        for (int i = offset - 1; i >= 0 && text.charAt(i) == '\\'; i--)
            ++n;
        return (n & 1) == 1;
    }

    private static boolean blank(char c) {
        return c == ' ' || c == '\t';
    }
}
