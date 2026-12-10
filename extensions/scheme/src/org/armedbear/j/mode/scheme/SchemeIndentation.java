/* Copyright (C) 1998-2005 Peter Graves
 * Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.scheme;

import static org.armedbear.j.Constants.*;

import org.armedbear.j.Buffer;
import org.armedbear.j.Line;
import org.armedbear.j.Mode;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.util.Utilities;

/**
 * Scheme's line indentation, ported from LispMode's engine: the line's model
 * supplies the comment and string cases; otherwise the head of the
 * containing list decides — a special form indents its body by the indent
 * size, a call aligns under its first argument when that shares the
 * head's line, anything else goes one column past the delimiter.
 *
 * <p>The walks read the formatter's masked text (see
 * {@link SchemeSyntaxIterator}), so parentheses in strings, character
 * literals and comments never count.
 */
final class SchemeIndentation {
    private SchemeIndentation() {}

    private static final String[] specials = new String[] {
        "begin",
        "case",
        "case-lambda",
        "delay",
        "delay-force",
        "guard",
        "lambda",
        "let",
        "let*",
        "let-syntax",
        "let-values",
        "let*-values",
        "letrec",
        "letrec*",
        "letrec-syntax",
        "parameterize",
        "syntax-rules",
        "unless",
        "when" };

    /**
     * The scope a command indents under: a line starting inside a string
     * (unless indentStrings is set) or inside a block comment keeps the
     * indentation it has, as its text belongs to that string or comment.
     */
    static Mode.IndentationScope scope(Buffer buffer) {
        return new Mode.IndentationScope() {
            @Override
            public boolean preserve(Line line) {
                return isLiteral(line, buffer);
            }

            @Override
            public int getCorrectIndentation(Line line, Buffer requested) {
                return isLiteral(line, requested)
                        ? requested.getIndentation(line)
                        : SchemeIndentation.getCorrectIndentation(line, requested);
            }
        };
    }

    private static boolean isLiteral(Line line, Buffer buffer) {
        if (SchemeLexical.commentDepth(line.flags()) > 0)
            return true;
        return line.flags() == STATE_QUOTE && !buffer.getBooleanProperty(Property.INDENT_STRINGS);
    }

    static int getCorrectIndentation(Line line, Buffer buffer) {
        final Line model = findModel(line);
        if (model == null)
            return 0;
        final int modelIndent = buffer.getIndentation(model);
        final String modelTrim = model.trim();
        if (line.flags() == STATE_QUOTE) {
            // Inside a string: under its opening quote if preferred, else
            // flush left, as the string's text is the line's.
            if (!buffer.getBooleanProperty(Property.INDENT_STRINGS))
                return 0;
            int index = findLastUnescapedQuote(model);
            return index < 0 ? modelIndent : buffer.getCol(model, index + 1);
        }
        if (modelTrim.length() == 0)
            return 0;
        if (modelTrim.charAt(0) == ';')
            return modelIndent;
        final int indentSize = buffer.getIndentSize();
        final Position here = new Position(line, 0);
        final Position pos = findContainingSexp(here);
        if (pos == null) // Top level.
            return 0;
        if (isQuoted(pos)) // '( `( ,( ,@( #'( : data, one past the delimiter.
            return buffer.getCol(pos) + 1;
        final Position posFirst = downList(pos);
        if (posFirst == null)
            return buffer.getCol(pos) + 1;
        if (posFirst.equals(here))
            return buffer.getCol(pos) + 1;
        final char firstChar = posFirst.getChar();
        if (firstChar == '(' || firstChar == '[' || firstChar == ',') {
            // First element of containing sexp is a list or an unquote.
            return buffer.getCol(posFirst);
        }
        final String token = gatherToken(posFirst);
        if (token.equals("do")) {
            Position p1 = forwardSexp(posFirst);
            if (p1 != null) {
                // Skip whitespace to get to opening '(' of variable list.
                p1.skipWhitespace();
                // Skip past variable list, then past the end test clause.
                Position p2 = forwardSexp(p1);
                if (p2 != null) {
                    p2 = forwardSexp(p2);
                    // Make sure line numbers are right for isBefore().
                    if (buffer.needsRenumbering())
                        buffer.renumber();
                    if (p2 != null && here.isBefore(p2)) {
                        // The end test clause: under the variable list.
                        return buffer.getCol(p1);
                    }
                }
            }
            return buffer.getCol(pos) + indentSize;
        }
        if (token.startsWith("def") || Utilities.isOneOf(token, specials) || token.startsWith("with-"))
            return buffer.getCol(pos) + indentSize;
        // Not special. Indent under the second element of the containing
        // list, if the second element is on the same line as the first.
        final Position posSecond = forwardSexp(posFirst);
        if (posSecond != null) {
            posSecond.skipWhitespace();
            if (posSecond.getChar() != ';' && posSecond.getLine() == pos.getLine())
                return buffer.getCol(posSecond);
        }
        return buffer.getCol(pos) + 1;
    }

    private static Line findModel(Line line) {
        Line model = line.previous();
        if (SchemeLexical.commentDepth(line.flags()) > 0 || line.flags() == STATE_QUOTE) {
            // Any non-blank line is an acceptable model.
            while (model != null && model.isBlank())
                model = model.previous();
        } else {
            while (model != null && !isAcceptableModel(model))
                model = model.previous();
        }
        return model;
    }

    private static boolean isAcceptableModel(Line model) {
        String trim = model.trim();
        return trim.length() > 0 && trim.charAt(0) != ';';
    }

    private static int findLastUnescapedQuote(Line line) {
        for (int i = line.length(); i-- > 0;) {
            if (line.charAt(i) == '"') {
                if (i == 0 || line.charAt(i - 1) != '\\')
                    return i;
            }
        }
        return -1;
    }

    /** Whether the '(' at pos follows a quote, quasiquote or unquote prefix. */
    private static boolean isQuoted(Position pos) {
        final Line line = pos.getLine();
        int i = pos.getOffset();
        if (i > 0 && line.charAt(i - 1) == '@')
            --i;
        return i > 0 && "'`,".indexOf(line.charAt(i - 1)) >= 0;
    }

    private static Position findContainingSexp(Position start) {
        final Cursor c = new Cursor(start);
        int parenCount = 0;
        while (c.prev()) {
            switch (c.get()) {
                case ')':
                case ']':
                    ++parenCount;
                    break;
                case '(':
                case '[':
                    if (parenCount == 0)
                        return c.position(); // Found unmatched opener.
                    --parenCount;
                    break;
                default:
                    break;
            }
        }
        return null;
    }

    /** The first element of the list opening at start; null if it has none. */
    private static Position downList(Position start) {
        final Cursor c = new Cursor(start);
        final char open = c.get();
        if (open != '(' && open != '[' || !c.next())
            return null;
        c.skipBlank();
        final char ch = c.get();
        return ch == ')' || ch == ']' || c.atEnd() ? null : c.position();
    }

    /** Just past the element at or after start; null at the list's end. */
    private static Position forwardSexp(Position start) {
        final Cursor c = new Cursor(start);
        c.skipBlank();
        char ch = c.get();
        if (ch == ')' || ch == ']' || c.atEnd())
            return null; // "Containing expression ends prematurely."
        if (ch == '(' || ch == '[') {
            int parenCount = 1;
            while (parenCount > 0) {
                if (!c.next())
                    return null;
                ch = c.get();
                if (ch == '(' || ch == '[')
                    ++parenCount;
                else if (ch == ')' || ch == ']')
                    --parenCount;
            }
            return c.next() ? c.position() : null;
        }
        // An atom or string: masked string text is neither blank nor a delimiter.
        while (true) {
            if (!c.next())
                return null;
            ch = c.get();
            if (ch <= ' ' || ch == '(' || ch == ')' || ch == '[' || ch == ']')
                return c.position();
        }
    }

    private static String gatherToken(Position start) {
        final Position pos = start.copy();
        final StringBuilder sb = new StringBuilder();
        while (true) {
            char c = pos.getChar();
            if (Character.isWhitespace(c))
                break;
            sb.append(c);
            if (!pos.next())
                break;
        }
        return sb.toString();
    }

    /**
     * Walks the buffer a character at a time over the masked text: comment
     * text is blank, string text is 'X'; a line's end reads as a newline.
     */
    private static final class Cursor {
        // Started at no position, so strings are always masked.
        private final SchemeSyntaxIterator mask = new SchemeSyntaxIterator(null);
        private Line line;
        private int offset;
        private char[] chars;

        Cursor(Position pos) {
            line = pos.getLine();
            offset = pos.getOffset();
            chars = mask.hideSyntacticWhitespace(line);
        }

        char get() {
            return offset < chars.length ? chars[offset] : '\n';
        }

        boolean atEnd() {
            return offset >= chars.length && line.next() == null;
        }

        Position position() {
            return new Position(line, offset);
        }

        boolean next() {
            if (offset < chars.length) {
                ++offset;
                return true;
            }
            if (line.next() == null)
                return false;
            load(line.next());
            offset = 0;
            return true;
        }

        boolean prev() {
            if (offset > 0) {
                --offset;
                return true;
            }
            if (line.previous() == null)
                return false;
            load(line.previous());
            offset = chars.length;
            return true;
        }

        /** Past blanks and what comments leave visible: ';' and the '#' of '#|'. */
        void skipBlank() {
            while (true) {
                char ch = get();
                boolean blank = ch <= ' ' || ch == ';'
                        || ch == '#' && SchemeLexical.blockDelta(line.getText(), offset) == 1;
                if (!blank || !next())
                    return;
            }
        }

        private void load(Line l) {
            line = l;
            chars = mask.hideSyntacticWhitespace(l);
        }
    }
}
