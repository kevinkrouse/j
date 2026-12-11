/*
 * SchemeFormatter.java
 *
 * Copyright (C) 1998-2002 Peter Graves
 * Copyright (C) 2012-2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j.mode.scheme;

import static org.armedbear.j.Constants.*;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.armedbear.j.Buffer;
import org.armedbear.j.FormatTable;
import org.armedbear.j.Formatter;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.LexicalCursor;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegment;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.util.Utilities;

public final class SchemeFormatter extends Formatter {
    // Formats.
    private static final int SCHEME_FORMAT_TEXT = 0;
    static final int SCHEME_FORMAT_COMMENT = 1;
    static final int SCHEME_FORMAT_STRING = 2;
    private static final int SCHEME_FORMAT_KEYWORD = 3;
    private static final int SCHEME_FORMAT_FUNCTION = 4;
    private static final int SCHEME_FORMAT_NUMBER = 5;

    // A |…| identifier, whose text is literal; it may span lines.
    static final int STATE_BAR = STATE_LAST + 1;

    private StringBuilder sb = new StringBuilder();
    private int tokStart;
    private record Structure(long revision, SchemeForms forms) {}
    private static final Structure CLOSED = new Structure(-1, null);
    private final AtomicReference<Structure> structure = new AtomicReference<>();
    private final Object structureLock = new Object();

    public SchemeFormatter(Buffer buffer) {
        this.buffer = buffer;
    }

    SchemeForms structuralForms() {
        try {
            buffer.lockRead();
        }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
        try {
            synchronized (structureLock) {
                Structure current = structure.get();
                if (current == CLOSED || buffer.getFormatter() != this)
                    return null;
                long revision = buffer.getTextRevision();
                if (current != null && current.revision() == revision)
                    return current.forms();
                SchemeForms forms = new SchemeForms(buffer.getText());
                return structure.compareAndSet(current, new Structure(revision, forms)) ? forms : null;
            }
        }
        finally {
            buffer.unlockRead();
        }
    }

    @Override
    public void dispose() {
        // Disposal cannot wait for a scan holding the buffer's read lock.
        structure.set(CLOSED);
    }

    private void endToken(int state) {
        if (sb.length() > 0) {
            int format = -1;
            switch (state) {
                case STATE_NEUTRAL:
                    break;
                case STATE_QUOTE:
                case STATE_BAR:
                    format = SCHEME_FORMAT_STRING;
                    break;
                case STATE_IDENTIFIER:
                    break;
                case STATE_COMMENT:
                    format = SCHEME_FORMAT_COMMENT;
                    break;
                case STATE_NUMBER:
                case STATE_HEXNUMBER:
                    format = SCHEME_FORMAT_NUMBER;
                    break;
            }
            addSegment(sb.toString(), format);
            tokStart += sb.length();
            sb.setLength(0);
        }
    }

    private void parseLine(String text, int state) {
        int depth = SchemeLexical.commentDepth(state);
        if (depth > 0)
            state = STATE_COMMENT;
        text = Utilities.detab(text, buffer.getTabWidth());
        clearSegmentList();
        sb.setLength(0);
        int i = 0;
        tokStart = 0;
        final int limit = text.length();
        // Skip whitespace at start of line.
        while (i < limit) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                sb.append(c);
                ++i;
            } else {
                endToken(state);
                break;
            }
        }
        while (i < limit) {
            char c = text.charAt(i);
            // Comment first: Scheme block comments have no escapes, so a
            // backslash inside one is literal and can't hide the |# closer.
            if (state == STATE_COMMENT) {
                int delta = SchemeLexical.blockDelta(text, i);
                if (delta != 0) {
                    sb.append(text, i, i + 2);
                    depth += delta;
                    i += 2;
                    if (depth == 0) {
                        endToken(state);
                        state = STATE_NEUTRAL;
                    }
                    continue;
                }
                sb.append(c);
                ++i;
                continue;
            }
            if (state != STATE_QUOTE && state != STATE_BAR && SchemeLexical.pair(text, i, '#', '\\')) {
                endToken(state);
                int end = SchemeLexical.characterEnd(text, i);
                addSegment(text.substring(i, end), SCHEME_FORMAT_STRING);
                i = end;
                state = STATE_NEUTRAL;
                continue;
            }
            if (state != STATE_QUOTE && state != STATE_BAR && SchemeLexical.pair(text, i, '#', ';')) {
                endToken(state);
                addSegment("#;", SCHEME_FORMAT_TEXT);
                state = STATE_NEUTRAL;
                i += 2;
                continue;
            }
            // Outside a comment, a backslash escapes the next character.
            if (c == '\\' && i < limit - 1) {
                int end = SchemeLexical.escapedEnd(text, i);
                sb.append(text, i, end);
                i = end;
                continue;
            }
            if (state == STATE_QUOTE || state == STATE_BAR) {
                sb.append(c);
                if (c == (state == STATE_QUOTE ? '"' : '|')) {
                    endToken(state);
                    state = STATE_NEUTRAL;
                }
                ++i;
                continue;
            }
            // Reaching here, we're not in a quoted string or identifier.
            if (c == '"' || c == '|') {
                endToken(state);
                sb.append(c);
                state = c == '"' ? STATE_QUOTE : STATE_BAR;
                ++i;
                continue;
            }
            if (c == ';') {
                endToken(state);
                state = STATE_COMMENT;
                sb.append(text.substring(i));
                endToken(state);
                return;
            }
            if (c == '#' && i < limit - 1) {
                if (SchemeLexical.blockDelta(text, i) == 1) {
                    endToken(state);
                    state = STATE_COMMENT;
                    depth = 1;
                    sb.append("#|");
                    i += 2;
                    continue;
                }
            }
            if (state == STATE_IDENTIFIER) {
                if (getLanguageMode().isIdentifierPart(c))
                    sb.append(c);
                else {
                    endToken(state);
                    sb.append(c);
                    state = STATE_NEUTRAL;
                }
                ++i;
                continue;
            }
            if (state == STATE_NUMBER) {
                if (Character.isDigit(c))
                    sb.append(c);
                else if (c == 'u' || c == 'U' || c == 'l' || c == 'L')
                    sb.append(c); // Valid suffix.
                else if (sb.length() == 1 && (c == 'x' || c == 'X')) {
                    sb.append(c);
                    state = STATE_HEXNUMBER;
                } else {
                    endToken(state);
                    sb.append(c);
                    if (Character.isJavaIdentifierStart(c))
                        state = STATE_IDENTIFIER;
                    else
                        state = STATE_NEUTRAL;
                }
                ++i;
                continue;
            }
            if (state == STATE_HEXNUMBER) {
                if (Character.isDigit(c))
                    sb.append(c);
                else if ((c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))
                    sb.append(c);
                else if (c == 'u' || c == 'U' || c == 'l' || c == 'L')
                    sb.append(c); // Valid suffix.
                else {
                    endToken(state);
                    sb.append(c);
                    if (Character.isJavaIdentifierStart(c))
                        state = STATE_IDENTIFIER;
                    else
                        state = STATE_NEUTRAL;
                }
                ++i;
                continue;
            }
            if (state == STATE_NEUTRAL) {
                if (getLanguageMode().isIdentifierStart(c)) {
                    endToken(state);
                    sb.append(c);
                    state = STATE_IDENTIFIER;
                } else if (Character.isDigit(c)) {
                    endToken(state);
                    sb.append(c);
                    state = STATE_NUMBER;
                } else // Still neutral...
                    sb.append(c);
            }
            ++i;
        }
        endToken(state);
    }

    @Override
    public LineSegmentList formatLine(Line line) {
        if (line == null) {
            clearSegmentList();
            addSegment("", SCHEME_FORMAT_TEXT);
            return segmentList;
        }
        parseLine(line.getText(), line.flags());
        final int size = segmentList.size();
        for (int i = 0; i < size; i++) {
            LineSegment segment = segmentList.getSegment(i);
            if (segment.getFormat() >= 0)
                continue;
            String token = segment.getText();
            if (isKeyword(token))
                segment.setFormat(SCHEME_FORMAT_KEYWORD);
            else {
                boolean isFunction = false;
                if (i >= 2) {
                    LineSegment prevSegment = segmentList.getSegment(i - 2);
                    String prevToken = prevSegment.getText();
                    String trim = prevToken.trim();
                    if (trim.equals("define"))
                        isFunction = true;
                }
                segment.setFormat(isFunction ? SCHEME_FORMAT_FUNCTION : SCHEME_FORMAT_TEXT);
            }
        }
        return segmentList;
    }

    @Override
    public boolean parseBuffer() {
        int state = STATE_NEUTRAL;
        Line line = buffer.getFirstLine();
        boolean changed = false;
        while (line != null) {
            int oldflags = line.flags();
            if (state != oldflags) {
                line.setFlags(state);
                changed = true;
            }
            // The cursor is the single source of transitions; parseBuffer
            // takes the carried comment/quote bits from endState instead of
            // a second copy of the rules. Both a string and a block comment
            // carry across lines, so neither bit is cleared between lines.
            Cursor cursor = new Cursor(line, state, line.length(), null);
            cursor.run();
            state = cursor.endState;
            line = line.next();
        }
        buffer.setNeedsParsing(false);
        return changed;
    }

    // Total characters scanned by lexical queries since the last reset.
    // The guard reads it through the real mode.lexicalContexts /
    // lexicalContext entry points: a bulk query secretly looping point
    // queries would accumulate O(len^2) here and blow the linear bound.
    long scanSteps;

    @Override
    public Optional<LexicalContext> lexicalContextAt(Line line, int offset) {
        final int upto = Math.min(offset, line.length());
        Cursor cursor = new Cursor(line, line.flags(), upto, null);
        LexicalContext ctx = cursor.run();
        scanSteps += cursor.steps;
        return Optional.of(ctx);
    }

    @Override
    public Optional<LexicalContext[]> lexicalContexts(Line line, int end) {
        final int upto = Math.min(end, line.length());
        final LexicalContext[] out = new LexicalContext[upto + 1];
        Cursor cursor = new Cursor(line, line.flags(), upto, out);
        cursor.run();
        scanSteps += cursor.steps;
        return Optional.of(out);
    }

    /** Point and bulk contexts use the same transitions as highlighting and typed spans. */
    static final class Cursor extends LexicalCursor {
        private int state;
        private int depth;
        int endState;
        long steps;

        Cursor(Line line, int enteringState, int upto, LexicalContext[] out) {
            super(line, upto, out);
            depth = SchemeLexical.commentDepth(enteringState);
            state = depth > 0 ? STATE_COMMENT : enteringState;
        }

        LexicalContext run() {
            while (i <= upto) {
                final LexicalContext ctx = toContext(state);
                if (out != null)
                    out[i] = ctx;
                if (i == upto) {
                    endState = depth > 0 ? SchemeLexical.commentState(depth) : state;
                    return ctx;
                }
                steps++;
                final char c = text.charAt(i);
                // Comment first: no escapes inside a block comment, so a
                // backslash can't hide the |# closer (#| \|# closes at |#).
                if (state == STATE_COMMENT) {
                    int delta = SchemeLexical.blockDelta(text, i);
                    if (delta != 0) {
                        if (inside(2, ctx)) {
                            endState = SchemeLexical.commentState(depth);
                            return ctx;
                        }
                        i += 2;
                        depth += delta;
                        state = depth == 0 ? STATE_NEUTRAL : STATE_COMMENT;
                    } else
                        ++i;
                    continue;
                }
                if (state == STATE_NEUTRAL && SchemeLexical.pair(text, i, '#', '\\')) {
                    int end = SchemeLexical.characterEnd(text, i);
                    if (inside(end - i, LexicalContext.STRING)) {
                        endState = state;
                        return LexicalContext.STRING;
                    }
                    i = end;
                    continue;
                }
                if (state == STATE_NEUTRAL && SchemeLexical.pair(text, i, '#', ';')) {
                    if (inside(2, ctx)) {
                        endState = state;
                        return ctx;
                    }
                    i += 2;
                    continue;
                }
                // Outside a comment, \ escapes the next char: \" doesn't
                // open a string, \; doesn't start a comment.
                if (c == '\\' && i < limit - 1) {
                    int end = SchemeLexical.escapedEnd(text, i);
                    if (inside(end - i, ctx)) {
                        endState = state;
                        return ctx;
                    }
                    i = end;
                    continue;
                }
                if (state == STATE_QUOTE || state == STATE_BAR) {
                    if (c == (state == STATE_QUOTE ? '"' : '|'))
                        state = STATE_NEUTRAL;
                    ++i;
                    continue;
                }
                // Neutral.
                if (c == '"') {
                    state = STATE_QUOTE;
                    ++i;
                    continue;
                }
                if (c == ';') {
                    // The caret on the ';' is before the comment; after it,
                    // COMMENT. It doesn't carry, so endState stays NEUTRAL.
                    if (out != null)
                        for (int j = i + 1; j <= upto; j++)
                            out[j] = LexicalContext.COMMENT;
                    endState = STATE_NEUTRAL;
                    return LexicalContext.COMMENT;
                }
                if (SchemeLexical.blockDelta(text, i) == 1) {
                    if (inside(2, ctx)) {
                        endState = state;
                        return ctx;
                    }
                    state = STATE_COMMENT;
                    depth = 1;
                    i += 2;
                    continue;
                }
                if (c == '|') {
                    state = STATE_BAR;
                    ++i;
                    continue;
                }
                ++i;
            }
            endState = depth > 0 ? SchemeLexical.commentState(depth) : state;
            return toContext(state);
        }
    }

    private static LexicalContext toContext(int state) {
        if (state == STATE_COMMENT)
            return LexicalContext.COMMENT;
        if (state == STATE_QUOTE || state == STATE_BAR)
            return LexicalContext.STRING;
        return LexicalContext.NEUTRAL;
    }

    @Override
    public FormatTable getFormatTable() {
        if (formatTable == null) {
            formatTable = new FormatTable("SchemeMode");
            formatTable.addEntryFromPrefs(SCHEME_FORMAT_TEXT, "text");
            formatTable.addEntryFromPrefs(SCHEME_FORMAT_COMMENT, "comment");
            formatTable.addEntryFromPrefs(SCHEME_FORMAT_STRING, "string");
            formatTable.addEntryFromPrefs(SCHEME_FORMAT_KEYWORD, "keyword");
            formatTable.addEntryFromPrefs(SCHEME_FORMAT_FUNCTION, "function");
            formatTable.addEntryFromPrefs(SCHEME_FORMAT_NUMBER, "number");
        }
        return formatTable;
    }
}
