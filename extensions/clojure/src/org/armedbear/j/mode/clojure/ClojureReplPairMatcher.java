/*
 * Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later.
 */
package org.armedbear.j.mode.clojure;

import java.util.Arrays;
import org.armedbear.j.Buffer;
import org.armedbear.j.DelimiterDepths;
import org.armedbear.j.Editor;
import org.armedbear.j.Line;
import org.armedbear.j.PairMatcher;
import org.armedbear.j.Position;
import org.armedbear.j.extension.clojure.ClojureReplBuffer;

/** Matches delimiters only in the current editable Clojure input. */
final class ClojureReplPairMatcher implements PairMatcher {
    static final ClojureReplPairMatcher INSTANCE = new ClojureReplPairMatcher();

    private ClojureReplPairMatcher() {}

    @Override
    public Pair pairAt(Editor editor, Position pos, int numLines) {
        if (!(editor.getBuffer() instanceof ClojureReplBuffer repl) || pos == null
                || repl.inputMode() != ClojureReplBuffer.InputMode.CODE)
            return null;
        ClojureReplSourceView view = repl.sourceView();
        int offset = sourceOffset(repl, view, pos);
        if (offset < 0 || offset >= view.index().length())
            return null;
        ClojureIndex index = view.index();
        ClojureToken token = index.tokenAt(offset);
        if (token == null)
            return null;
        int other = -1;
        if (token.role() == ClojureTokenRole.OPEN || token.role() == ClojureTokenRole.CLOSE) {
            ClojureForm form = index.formAt(offset);
            if (form == null || form.open() == null || form.close() == null)
                return null;
            ClojureToken open = form.open();
            ClojureToken close = form.close();
            if (!matches(open.delimiter(), close.delimiter()))
                return null;
            if (offset == open.start())
                other = close.start();
            else if (offset == close.start())
                other = open.start();
        } else if (token.role() == ClojureTokenRole.STRING || token.role() == ClojureTokenRole.REGEX) {
            int open = token.start() + (token.role() == ClojureTokenRole.REGEX ? 1 : 0);
            int close = token.end() - 1;
            if (token.state() != ClojureTokenState.PROVISIONAL && open < close
                    && index.source().charAt(close) == '"') {
                if (offset == open)
                    other = close;
                else if (offset == close)
                    other = open;
            }
        }
        if (other < 0)
            return null;
        Position match = physicalPosition(repl, other);
        if (match == null || (numLines > 0 && Math.abs(match.lineNumber() - pos.lineNumber()) > numLines))
            return null;
        return new Pair(new Delimiter(pos.copy(), 1), new Delimiter(match, 1));
    }

    @Override
    public Position findMatch(Editor editor, Position pos) {
        if (!(editor.getBuffer() instanceof ClojureReplBuffer repl) || pos == null
                || repl.inputMode() != ClojureReplBuffer.InputMode.CODE)
            return null;
        ClojureReplSourceView view = repl.sourceView();
        int lineIndex = repl.sourceLineIndexOf(pos.getLine());
        if (view == null || lineIndex < 0)
            return null;
        int first = lineIndex == 0 ? repl.promptOrigin() : 0;
        if (pos.getOffset() < first)
            return null;
        for (int i = Math.max(first, pos.getOffset()); i < pos.getLine().length(); i++) {
            if ("()[]{}".indexOf(pos.getLine().charAt(i)) < 0)
                continue;
            int sourceOffset = view.sourceOffset(lineIndex, i - first);
            ClojureToken token = view.index().tokenAt(sourceOffset);
            if (token == null || (token.role() != ClojureTokenRole.OPEN && token.role() != ClojureTokenRole.CLOSE))
                continue;
            Pair pair = pairAt(editor, new Position(pos.getLine(), i), 0);
            return pair == null ? null : pair.match().pos();
        }
        return null;
    }

    @Override
    public int scan(Buffer buffer, Line line, int depth, int[] levels) {
        if (levels != null)
            Arrays.fill(levels, DelimiterDepths.NONE);
        if (!(buffer instanceof ClojureReplBuffer repl)
                || repl.inputMode() != ClojureReplBuffer.InputMode.CODE)
            return 0;
        int sourceLine = repl.sourceLineIndexOf(line);
        ClojureReplSourceView view = repl.sourceView();
        if (sourceLine < 0 || view == null)
            return 0;
        int first = sourceLine == 0 ? repl.promptOrigin() : 0;
        char[] mask = ClojureLineScanner.mask(view.line(sourceLine), view.lineState(sourceLine));
        for (int i = 0; i < mask.length; i++) {
            int level = DelimiterDepths.NONE;
            if ("([{".indexOf(mask[i]) >= 0)
                level = ++depth;
            else if (")]}".indexOf(mask[i]) >= 0)
                level = depth > 0 ? depth-- : DelimiterDepths.UNMATCHED;
            if (levels != null)
                levels[first + i] = level;
        }
        return depth;
    }

    static int sourceOffset(ClojureReplBuffer repl, ClojureReplSourceView view, Position pos) {
        if (view == null)
            return -1;
        int line = repl.sourceLineIndexOf(pos.getLine());
        if (line < 0)
            return -1;
        int offset = pos.getOffset() - (line == 0 ? repl.promptOrigin() : 0);
        if (offset < 0 || offset > view.line(line).length())
            return -1;
        return view.sourceOffset(line, offset);
    }

    /** Use current line lengths: wrapping maps the new selection after replacing the old text. */
    static Position physicalPosition(ClojureReplBuffer repl, int offset) {
        int origin = repl.promptOrigin();
        for (Line line = repl.promptLine(); line != null; line = line.next()) {
            int length = line.length() - origin;
            if (offset <= length)
                return new Position(line, offset + origin);
            offset -= length + 1;
            origin = 0;
        }
        return null;
    }

    private static boolean matches(char open, char close) {
        return open == '(' && close == ')' || open == '[' && close == ']' || open == '{' && close == '}';
    }
}
