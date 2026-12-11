/*
 * LispFormatter.java
 *
 * Copyright (C) 1998-2005 Peter Graves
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

package org.armedbear.j.mode.lisp;

import static org.armedbear.j.Constants.*;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.armedbear.j.Buffer;
import org.armedbear.j.FormatTable;
import org.armedbear.j.Formatter;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.LexicalCursor;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegment;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.Position;

public final class LispFormatter extends Formatter {
    // States.
    private static final int STATE_OPEN_PAREN = STATE_LAST + 1;
    private static final int STATE_CLOSE_PAREN = STATE_LAST + 2;
    private static final int STATE_CAR = STATE_LAST + 3;
    private static final int STATE_DEFUN = STATE_LAST + 4;
    private static final int STATE_DEFINITION = STATE_LAST + 5;
    private static final int STATE_NAME = STATE_LAST + 6;
    private static final int STATE_SUBSTITUTION = STATE_LAST + 7;
    private static final int STATE_SECONDARY_KEYWORD = STATE_LAST + 8;
    private static final int STATE_PUNCTUATION = STATE_LAST + 9;
    private static final int STATE_ARGLIST = STATE_LAST + 10;
    // A |…| bar symbol, whose text is literal; it may span lines.
    static final int STATE_BAR = STATE_LAST + 11;

    // Formats.
    private static final int LISP_FORMAT_TEXT = 0;
    static final int LISP_FORMAT_COMMENT = 1;
    static final int LISP_FORMAT_STRING = 2;
    private static final int LISP_FORMAT_KEYWORD = 3;
    private static final int LISP_FORMAT_DEFUN = 4;
    private static final int LISP_FORMAT_NAME = 5;
    private static final int LISP_FORMAT_PARENTHESIS = 6;
    private static final int LISP_FORMAT_PUNCTUATION = 7;
    private static final int LISP_FORMAT_SUBSTITUTION = 8;
    private static final int LISP_FORMAT_SECONDARY_KEYWORD = 9;

    private static final Pattern condRE = Pattern.compile("\\([ \t]*cond[ \t]*\\(\\(");

    private static final Pattern dolistRE = Pattern.compile("\\([ \t]*dolist[ \t]*\\(");

    // Matches e.g. "(do () ((endp list1))".
    private static final Pattern doRE = Pattern.compile("\\([ \t]*do\\*?[ \t]*\\(.*\\)[ \t]\\(\\(");

    private static final Pattern letOrDoRE = Pattern.compile("\\([ \t]*(let|do)\\*?[ \t]*\\(\\(");

    private LispStructuralReader structuralForms;
    private long structuralRevision;

    public LispFormatter(Buffer buffer) {
        this.buffer = buffer;
    }

    synchronized LispStructuralReader structuralForms() {
        if (buffer.getFormatter() != this)
            return null;
        long revision = buffer.getTextRevision();
        if (structuralForms == null || structuralRevision != revision) {
            structuralForms = new LispStructuralReader(buffer.getText());
            structuralRevision = revision;
        }
        return structuralForms;
    }

    /**
     * The context at {@code offset}, walking the line from its entering
     * flags. A string, a {@code |…|} bar symbol (read as STRING, as its
     * text is literal) and a block comment persist across lines; the pending
     * opener used for highlighting reads as NEUTRAL for pairing.
     * {@code #| |#} block comments nest, their depth carried in the line
     * flags. A {@code ;} makes the rest of the line COMMENT.
     */
    @Override
    public Optional<LexicalContext> lexicalContextAt(Line line, int offset) {
        final int upto = Math.min(offset, line.length());
        return Optional.of(new Cursor(line, upto, null).run());
    }

    /**
     * One forward pass recording the context at every offset to
     * {@code end}. A block comment's `#|` opener or `|#` closer is two
     * characters: the caret between them carries the state before the
     * marker, as the per-offset scan answers.
     */
    @Override
    public Optional<LexicalContext[]> lexicalContexts(Line line, int end) {
        final int upto = Math.min(end, line.length());
        final LexicalContext[] out = new LexicalContext[upto + 1];
        new Cursor(line, upto, out).run();
        return Optional.of(out);
    }

    /**
     * The single source of Lisp lexical transitions, walking the line from
     * its entering flags to {@code upto}. With an output array it records
     * the context at every offset (bulk); without one it stops at
     * {@code upto} and returns the context there, never allocating the
     * prefix. {@code steps} counts token advances so a test can assert
     * the walk stays linear in the line's length.
     */
    static final class Cursor extends LexicalCursor {
        private int state;
        private int depth;
        long steps;

        Cursor(Line line, int upto, LexicalContext[] out) {
            this(line, line.flags(), upto, out);
        }

        Cursor(Line line, int enteringState, int upto, LexicalContext[] out) {
            super(line, upto, out);
            depth = commentDepth(enteringState);
            state = depth > 0 ? STATE_COMMENT : enteringState;
        }

        /** The state the line leaves to the next, with the comment depth. */
        int endState() {
            return depth > 0 ? commentState(depth) : state;
        }

        LexicalContext run() {
            while (i <= upto) {
                final LexicalContext ctx = toContext(state);
                if (out != null)
                    out[i] = ctx;
                if (i == upto)
                    return ctx;
                steps++;
                final char c = text.charAt(i);
                if (state == STATE_COMMENT) {
                    final int delta = blockDelta(text, i);
                    if (delta != 0) {
                        if (inside(2, ctx))
                            return ctx;
                        depth += delta;
                        if (depth == 0)
                            state = STATE_NEUTRAL;
                        i += 2;
                    } else
                        ++i;
                } else if (c == '\\') {
                    if (state == STATE_OPEN_PAREN)
                        state = STATE_NEUTRAL;
                    if (inside(2, ctx))
                        return ctx;
                    i += 2;
                } else if (state == STATE_QUOTE) {
                    if (c == '"')
                        state = STATE_NEUTRAL;
                    ++i;
                } else if (state == STATE_BAR) {
                    if (c == '|')
                        state = STATE_NEUTRAL;
                    ++i;
                } else if (c == '"') {
                    state = STATE_QUOTE;
                    ++i;
                } else if (blockDelta(text, i) == 1) {
                    if (inside(2, ctx))
                        return ctx;
                    state = STATE_COMMENT;
                    depth = 1;
                    i += 2; // skip '|'
                } else if (c == '|') {
                    state = STATE_BAR;
                    ++i;
                } else if (c == ';') {
                    // The caret on the ';' is before the comment; after it, COMMENT.
                    if (out != null) {
                        for (int j = i + 1; j <= upto; j++)
                            out[j] = LexicalContext.COMMENT;
                        return null;
                    }
                    return LexicalContext.COMMENT;
                } else {
                    if (!Character.isWhitespace(c))
                        state = c == '(' ? STATE_OPEN_PAREN : STATE_NEUTRAL;
                    ++i;
                }
            }
            return toContext(state);
        }
    }

    private static LexicalContext toContext(int state) {
        switch (state) {
            case STATE_QUOTE:
            case STATE_BAR:
                return LexicalContext.STRING;
            case STATE_COMMENT:
                return LexicalContext.COMMENT;
            default:
                return LexicalContext.NEUTRAL;
        }
    }

    /** 1 at a block comment's {@code #|}, -1 at its {@code |#}, else 0. */
    private static int blockDelta(String text, int i) {
        if (i + 1 >= text.length())
            return 0;
        final char c = text.charAt(i);
        final char next = text.charAt(i + 1);
        return c == '#' && next == '|' ? 1 : c == '|' && next == '#' ? -1 : 0;
    }

    // A block comment's line flags hold its depth above STATE_MASK.
    private static int commentDepth(int flags) {
        return (flags & STATE_MASK) == STATE_COMMENT ? (flags >>> 8) + 1 : 0;
    }

    private static int commentState(int depth) {
        return (depth - 1) << 8 | STATE_COMMENT;
    }

    private Line currentLine;
    private int tokenBegin = 0;

    private void endToken(String text, int tokenEnd, int state) {
        if (tokenEnd - tokenBegin > 0) {
            int format = LISP_FORMAT_TEXT;
            switch (state) {
                case STATE_NEUTRAL:
                case STATE_ARGLIST:
                    break;
                case STATE_QUOTE:
                case STATE_BAR:
                    format = LISP_FORMAT_STRING;
                    break;
                case STATE_OPEN_PAREN:
                case STATE_CLOSE_PAREN:
                    format = LISP_FORMAT_PARENTHESIS;
                    break;
                case STATE_CAR:
                    break;
                case STATE_DEFUN: {
                    String token = text.substring(tokenBegin, tokenEnd).trim();
                    if (isKeyword(token)) {
                        if (isDefiner(token))
                            format = LISP_FORMAT_DEFUN;
                        else
                            format = LISP_FORMAT_KEYWORD;
                    }
                    break;
                }
                case STATE_NAME:
                    format = LISP_FORMAT_NAME;
                    break;
                case STATE_DEFINITION:
                case STATE_IDENTIFIER:
                    break;
                case STATE_SECONDARY_KEYWORD:
                    format = LISP_FORMAT_SECONDARY_KEYWORD;
                    break;
                case STATE_SUBSTITUTION:
                    format = LISP_FORMAT_SUBSTITUTION;
                    break;
                case STATE_COMMENT:
                    format = LISP_FORMAT_COMMENT;
                    break;
                case STATE_PUNCTUATION:
                    format = LISP_FORMAT_PUNCTUATION;
            }
            addSegment(text, tokenBegin, tokenEnd, format);
            tokenBegin = tokenEnd;
        }
    }

    private static final boolean isDefiner(String s) {
        if (s.length() >= 5 && s.startsWith("def")) {
            String translated = LispMode.translateDefiner(s);
            if (translated != null) {
                // Exclude DEFCONSTANT, DEFPARAMETER, DEFVAR.
                if (translated.equals("defconstant"))
                    return false;
                if (translated.equals("defparameter"))
                    return false;
                if (translated.equals("defvar"))
                    return false;
                return true;
            }
        }
        return false;
    }

    // Returns true if token at specified offset in detabbed text from line is
    // in functional position, based on context.
    private static final boolean isPositionFunctional(
            final String text, // Detabbed text.
            final int offset, // Offset of token in detabbed text.
            final Line line) // Line (which may contain tab characters).
    {
        if (offset >= 1 && text.charAt(offset - 1) == '(') {
            if (offset >= 2 && text.charAt(offset - 2) == '(') {
                // Token is preceded by "((".
                if (countLeadingSpaces(text) == offset - 2) {
                    // First non-whitespace text on line.
                    Position pos = LispMode.findContainingSexp(new Position(line, 0));
                    if (pos != null) {
                        // Skip '('.
                        pos.skip();
                        String s = parseToken(pos).toLowerCase(Locale.ROOT);
                        if (s.equals("cond"))
                            return true;
                        // Check for end-test form after DO/DO*.
                        if (s.equals("do") || s.equals("do*"))
                            return true;
                    }
                }
                Matcher m = condRE.matcher(text);
                if (m.find() && m.end() == offset) {
                    return true;
                }
                m = doRE.matcher(text);
                if (m.find() && m.end() == offset)
                    return true;
                return false;
            }
            // Text is preceded by single '('.
            if (countLeadingSpaces(text) == offset - 1) {
                // First non-whitespace on line.
                Position pos = LispMode.findContainingSexp(new Position(line, 0));
                if (pos != null) {
                    if (pos.lookingAt("((")) {
                        Matcher m = letOrDoRE.matcher(pos.getLine().getText());
                        if (m.find() && m.end() == pos.getOffset() + 2)
                            return false;
                    } else {
                        // Skip '('.
                        pos.skip();
                        String s = parseToken(pos).toLowerCase(Locale.ROOT);
                        if (s.equals("case"))
                            return false;
                        if (s.equals("ccase"))
                            return false;
                        if (s.equals("ecase"))
                            return false;
                        if (s.equals("typecase"))
                            return false;
                        if (s.equals("ctypecase"))
                            return false;
                        if (s.equals("etypecase"))
                            return false;
                    }
                }
            } else {
                // Not first non-whitespace on line.
                if (text.startsWith("(defknown "))
                    return false;
                Matcher m = dolistRE.matcher(text);
                if (m.find() && m.end() == offset)
                    return false;
            }
        }
        return true;
    }

    // Returns next whitespace-delimited token starting at (or after) pos.
    // Same line only. Never returns null.
    private static final String parseToken(Position pos) {
        final Line line = pos.getLine();
        final int limit = line.length();
        int begin = pos.getOffset();
        while (begin < limit && Character.isWhitespace(line.charAt(begin)))
            ++begin;
        if (begin == limit)
            return "";
        int end = begin + 1;
        while (end < limit && !Character.isWhitespace(line.charAt(end)))
            ++end;
        return line.getText().substring(begin, end);
    }

    private static final int countLeadingSpaces(String s) {
        final int limit = s.length();
        for (int i = 0; i < limit; i++) {
            if (s.charAt(i) != ' ')
                return i;
        }
        return limit;
    }

    private void parseLine(Line line) {
        currentLine = line;
        tokenBegin = 0;
        final String text = getDetabbedText(line);
        int state = line.flags();
        int depth = commentDepth(state);
        if (depth > 0)
            state = STATE_COMMENT;
        clearSegmentList();
        final int limit = text.length();
        int i = 0;
        while (i < limit) {
            char c = text.charAt(i);
            if (state == STATE_COMMENT) {
                final int delta = blockDelta(text, i);
                if (delta != 0) {
                    i += 2;
                    depth += delta;
                    if (depth == 0) {
                        endToken(text, i, state);
                        state = STATE_NEUTRAL;
                    }
                    continue;
                }
                ++i;
                continue;
            }
            if (c == '\\' && i < limit - 1) {
                i += 2;
                continue;
            }
            if (state == STATE_QUOTE || state == STATE_BAR) {
                if (c == (state == STATE_QUOTE ? '"' : '|')) {
                    endToken(text, i + 1, state);
                    state = STATE_NEUTRAL;
                }
                ++i;
                continue;
            }
            // Reaching here, we're not in a comment, string or bar symbol.
            if (c == '"' || c == '|') {
                endToken(text, i, state);
                state = c == '"' ? STATE_QUOTE : STATE_BAR;
                ++i;
                continue;
            }
            if (c == ';') {
                endToken(text, i, state);
                endToken(text, limit, STATE_COMMENT);
                return;
            }
            if (c == '#' && i < limit - 1) {
                endToken(text, i, state);
                c = text.charAt(i + 1);
                if (c == '|') {
                    state = STATE_COMMENT;
                    depth = 1;
                    i += 2;
                    continue;
                }
                if (c == '\'') {
                    i += 2;
                    continue;
                }
                if (c == ':') {
                    // Uninterned symbol.
                    i += 2;
                    continue;
                }
                state = STATE_NEUTRAL;
                ++i;
                continue;
            }
            if (c == '\'') {
                endToken(text, i, state);
                state = STATE_NEUTRAL;
                i = skipQuotedObject(text, ++i, state);
                continue;
            }
            if (c == '`') {
                // Backquote.
                endToken(text, i, state);
                state = STATE_PUNCTUATION;
                ++i;
                endToken(text, i, state);
                state = STATE_NEUTRAL;
                continue;
            }
            if (c == ',') {
                endToken(text, i, state);
                state = STATE_PUNCTUATION;
                ++i;
                if (i < limit) {
                    c = text.charAt(i);
                    if (c == '@' || c == '.')
                        ++i;
                }
                endToken(text, i, state);
                state = STATE_SUBSTITUTION;
                continue;
            }
            if (state == STATE_ARGLIST) {
                if (c == '(') {
                    endToken(text, i, state);
                    ++i;
                    endToken(text, i, STATE_OPEN_PAREN);
                    continue;
                }
            }
            if (c == '(') {
                endToken(text, i, state);
                state = STATE_OPEN_PAREN;
                ++i;
                continue;
            }
            if (c == ')') {
                endToken(text, i, state);
                state = STATE_CLOSE_PAREN;
                ++i;
                continue;
            }
            if (state == STATE_OPEN_PAREN) {
                if (c == ':' || c == '&') {
                    endToken(text, i, state);
                    state = STATE_SECONDARY_KEYWORD;
                } else if (!Character.isWhitespace(c)) {
                    endToken(text, i, state);
                    if (isPositionFunctional(text, i, currentLine))
                        state = STATE_DEFUN;
                    else
                        state = STATE_CAR;
                }
                ++i;
                continue;
            }
            if (state == STATE_CLOSE_PAREN) {
                if (c != ')') {
                    endToken(text, i, state);
                    state = STATE_NEUTRAL;
                }
                ++i;
                continue;
            }
            if (state == STATE_CAR) {
                if (Character.isWhitespace(c)) {
                    endToken(text, i, state);
                    state = STATE_NEUTRAL;
                }
                ++i;
                continue;
            }
            if (state == STATE_DEFUN) {
                if (Character.isWhitespace(c)) {
                    endToken(text, i, state);
                    LineSegment s = segmentList.getLastSegment();
                    if (s != null) {
                        String translated = LispMode.translateDefiner(s.getText());
                        if (translated != null && isDefiner(translated)) {
                            state = STATE_DEFINITION;
                            ++i;
                            continue;
                        }
                    }
                    state = STATE_NEUTRAL;
                }
                ++i;
                continue;
            }
            if (state == STATE_NAME) {
                if (!getLanguageMode().isIdentifierPart(c) && c != ':') {
                    endToken(text, i, state);
                    state = STATE_ARGLIST;
                }
                ++i;
                continue;
            }
            if (state == STATE_IDENTIFIER) {
                if (!getLanguageMode().isIdentifierPart(c) && c != ':') {
                    endToken(text, i, state);
                    state = STATE_NEUTRAL;
                }
                ++i;
                continue;
            }
            if (state == STATE_SECONDARY_KEYWORD || state == STATE_SUBSTITUTION) {
                if (!getLanguageMode().isIdentifierPart(c)) {
                    endToken(text, i, state);
                    state = STATE_NEUTRAL;
                }
                ++i;
                continue;
            }
            if (state == STATE_DEFINITION) {
                if (getLanguageMode().isIdentifierStart(c))
                    state = STATE_NAME;
                ++i;
                continue;
            }
            if (state == STATE_NEUTRAL || state == STATE_ARGLIST) {
                if (c == ':' || c == '&') {
                    endToken(text, i, state);
                    state = STATE_SECONDARY_KEYWORD;
                } else if (getLanguageMode().isIdentifierStart(c)) {
                    endToken(text, i, state);
                    state = STATE_IDENTIFIER;
                } else // Still neutral...
                    ;
            }
            ++i;
        }
        endToken(text, i, state);
    }

    @Override
    public LineSegmentList formatLine(Line line) {
        if (line == null) {
            clearSegmentList();
            addSegment("", LISP_FORMAT_TEXT);
            return segmentList;
        }
        parseLine(line);
        return segmentList;
    }

    @Override
    public boolean parseBuffer() {
        // The cursor is the single source of transitions: each line enters
        // with the state the one before leaves. A pending opener carries
        // the functional position for highlighting, not a lexical context.
        int state = STATE_NEUTRAL;
        boolean changed = false;
        for (Line line = buffer.getFirstLine(); line != null; line = line.next()) {
            if (line.flags() != state) {
                line.setFlags(state);
                changed = true;
            }
            final Cursor cursor = new Cursor(line, state, line.length(), null);
            cursor.run();
            state = cursor.endState();
        }
        buffer.setNeedsParsing(false);
        return changed;
    }

    private int skipQuotedObject(String text, int i, int state) {
        int count = 0;
        final int limit = text.length();
        // Skip whitespace after quote character.
        while (i < limit && Character.isWhitespace(text.charAt(i)))
            ++i;
        while (i < limit) {
            switch (text.charAt(i)) {
                case ' ':
                case '\t':
                    return i;
                case '(':
                    endToken(text, i, state);
                    ++count;
                    ++i;
                    endToken(text, i, STATE_OPEN_PAREN);
                    break;
                case ')':
                    endToken(text, i, state);
                    ++i;
                    endToken(text, i, STATE_CLOSE_PAREN);
                    if (--count <= 0)
                        return i;
                    break;
                case '\\':
                    ++i;
                    if (i < limit)
                        ++i;
                    break;
                case ';':
                case ',':
                case '"':
                case '|':
                    return i;
                case '#':
                    if (blockDelta(text, i) == 1)
                        return i;
                    ++i;
                    break;
                case ':':
                    if (i > 0) {
                        char c = text.charAt(i - 1);
                        if (!getLanguageMode().isIdentifierPart(c) && c != ':')
                            return i;
                    }
                    ++i;
                    break;
                default:
                    ++i;
                    break;
            }
        }
        return i;
    }

    @Override
    public FormatTable getFormatTable() {
        if (formatTable == null) {
            formatTable = new FormatTable("LispMode");
            formatTable.addEntryFromPrefs(LISP_FORMAT_TEXT, "text");
            formatTable.addEntryFromPrefs(LISP_FORMAT_COMMENT, "comment");
            formatTable.addEntryFromPrefs(LISP_FORMAT_STRING, "string");
            formatTable.addEntryFromPrefs(LISP_FORMAT_KEYWORD, "keyword");
            formatTable.addEntryFromPrefs(LISP_FORMAT_DEFUN, "keyword");
            formatTable.addEntryFromPrefs(LISP_FORMAT_NAME, "function");
            formatTable.addEntryFromPrefs(LISP_FORMAT_PARENTHESIS, "parenthesis", "text");
            formatTable.addEntryFromPrefs(LISP_FORMAT_PUNCTUATION, "punctuation", "text");
            formatTable.addEntryFromPrefs(LISP_FORMAT_SUBSTITUTION, "substitution", "text");
            formatTable.addEntryFromPrefs(LISP_FORMAT_SECONDARY_KEYWORD, "secondaryKeyword", "text");
        }
        return formatTable;
    }
}
