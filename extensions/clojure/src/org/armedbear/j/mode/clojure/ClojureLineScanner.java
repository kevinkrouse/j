/*
 * ClojureLineScanner.java
 *
 * Copyright (C) 2026 Kevin Krouse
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
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */

package org.armedbear.j.mode.clojure;

import static org.armedbear.j.mode.clojure.ClojureLexicon.isDigit;
import static org.armedbear.j.mode.clojure.ClojureLexicon.isNumberTerminating;
import static org.armedbear.j.mode.clojure.ClojureLexicon.isTerminating;
import static org.armedbear.j.mode.clojure.ClojureLexicon.isWhitespace;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.armedbear.j.LexicalContext;

final class ClojureLineScanner {
    static final int STRING = 1;
    static final int REGEX = 2;
    static final int ESCAPED = 4;

    record Span(int start, int end, ClojureTokenRole role, ClojureTokenState state) {}

    record Result(int nextState, List<Span> spans) {}

    private ClojureLineScanner() {}

    static Result scan(String text, int flags) {
        List<Span> spans = new ArrayList<>();
        int nextState = run(text, flags, text.length(), spans, null, null);
        return new Result(nextState & 7, List.copyOf(spans));
    }

    /** Carry literal state to the next line without allocating token spans. */
    static int nextLineState(String text, int flags) {
        return run(text, flags, text.length(), null, null, null) & 7;
    }

    static LexicalContext[] contexts(String text, int flags, int end) {
        int limit = Math.max(0, Math.min(end, text.length()));
        LexicalContext[] contexts = new LexicalContext[limit + 1];
        Arrays.fill(contexts, LexicalContext.NEUTRAL);
        run(text, flags, limit, null, contexts, null);
        return contexts;
    }

    static LexicalContext contextAt(String text, int flags, int end) {
        int limit = Math.max(0, Math.min(end, text.length()));
        return switch (run(text, flags, limit, null, null, null) >>> 3) {
            case 1 -> LexicalContext.STRING;
            case 2 -> LexicalContext.COMMENT;
            case 3 -> LexicalContext.OPAQUE;
            default -> LexicalContext.NEUTRAL;
        };
    }

    static char[] mask(String text, int flags) {
        char[] mask = text.toCharArray();
        run(text, flags, text.length(), null, null, mask);
        return mask;
    }

    private static int run(String text, int flags, int limit, List<Span> spans,
            LexicalContext[] contexts, char[] mask) {
        ClojureSource source = spans == null ? null : ClojureSource.of(text);
        ClojureLexicon lexical = spans == null ? null : ClojureLexicon.of(source);
        int literal = (flags & REGEX) != 0 ? REGEX : flags & STRING;
        boolean escaped = literal != 0 && (flags & ESCAPED) != 0;
        LexicalContext boundary = literal == 0 ? LexicalContext.NEUTRAL : LexicalContext.STRING;
        if (contexts != null && literal != 0)
            contexts[0] = LexicalContext.STRING;
        int pos = 0;
        while (pos < limit) {
            int start = pos;
            char c = text.charAt(pos);
            ClojureTokenRole role;
            ClojureTokenState state = ClojureTokenState.COMPLETE;
            if (literal != 0 || c == '"'
                    || (c == '#' && pos + 1 < limit && text.charAt(pos + 1) == '"')) {
                int contextStart = start + 1;
                if (literal == 0) {
                    literal = c == '#' ? REGEX : STRING;
                    pos += c == '#' ? 2 : 1;
                    contextStart = pos;
                }
                role = literal == REGEX ? ClojureTokenRole.REGEX : ClojureTokenRole.STRING;
                boolean closed = false;
                if (escaped && pos < limit) {
                    ++pos;
                    escaped = false;
                }
                while (pos < limit) {
                    c = text.charAt(pos);
                    if (c == '\\') {
                        if (literal == REGEX || spans == null) {
                            pos = Math.min(pos + 2, limit);
                        }
                        else {
                            int after = lexical.checkStringEscape(pos, false);
                            if (after < 0) {
                                state = ClojureTokenState.INVALID;
                                ++pos;
                            }
                            else {
                                pos = Math.min(after, limit);
                            }
                        }
                    }
                    else if (c == '"') {
                        ++pos;
                        closed = true;
                        break;
                    }
                    else {
                        ++pos;
                    }
                }
                if (contexts != null) {
                    Arrays.fill(contexts, contextStart, pos + 1, LexicalContext.STRING);
                    if (closed)
                        contexts[pos] = LexicalContext.NEUTRAL;
                }
                if (mask != null)
                    Arrays.fill(mask, start, pos, 'X');
                if (closed)
                    literal = 0;
                else
                    state = ClojureTokenState.PROVISIONAL;
            }
            else if (c == '\\') {
                ++pos;
                if (pos < text.length()) {
                    // A bounded context query must still locate the token's real end.
                    ++pos;
                    while (pos < text.length() && !isTerminating(text.charAt(pos)))
                        ++pos;
                    if (spans != null)
                        state = lexical.characterState(start + 1, pos, false);
                }
                else {
                    state = ClojureTokenState.PROVISIONAL;
                }
                role = ClojureTokenRole.CHARACTER;
                if (contexts != null) {
                    Arrays.fill(contexts, start + 1, Math.min(pos, limit) + 1,
                            LexicalContext.OPAQUE);
                    if (pos > start + 1 && pos <= limit)
                        contexts[pos] = LexicalContext.NEUTRAL;
                }
                if (mask != null)
                    Arrays.fill(mask, start, pos, 'X');
            }
            else if (c == ';' || (c == '#' && pos + 1 < text.length() && text.charAt(pos + 1) == '!')) {
                while (pos < limit && text.charAt(pos) != '\n' && text.charAt(pos) != '\r')
                    ++pos;
                role = ClojureTokenRole.COMMENT;
                if (contexts != null)
                    Arrays.fill(contexts, start + 1, pos + 1, LexicalContext.COMMENT);
                if (mask != null)
                    Arrays.fill(mask, start, pos, ' ');
            }
            else if (isWhitespace(c)) {
                do {
                    ++pos;
                } while (pos < limit && isWhitespace(text.charAt(pos)));
                role = ClojureTokenRole.WHITESPACE;
            }
            else if (c == '(' || c == '[' || c == '{') {
                ++pos;
                role = ClojureTokenRole.OPEN;
            }
            else if (c == ')' || c == ']' || c == '}') {
                ++pos;
                role = ClojureTokenRole.CLOSE;
            }
            else if (c == '\'' || c == '`' || c == '@' || c == '^' || c == '~') {
                ++pos;
                switch (c) {
                    case '\'': role = ClojureTokenRole.QUOTE; break;
                    case '`': role = ClojureTokenRole.SYNTAX_QUOTE; break;
                    case '@': role = ClojureTokenRole.DEREF; break;
                    case '^': role = ClojureTokenRole.METADATA; break;
                    default:
                        if (pos < limit && text.charAt(pos) == '@') {
                            ++pos;
                            role = ClojureTokenRole.UNQUOTE_SPLICING;
                        }
                        else {
                            role = ClojureTokenRole.UNQUOTE;
                        }
                }
            }
            else if (c == '#') {
                ++pos;
                if (pos == limit) {
                    role = ClojureTokenRole.INVALID;
                    state = ClojureTokenState.PROVISIONAL;
                }
                else {
                    char dispatch = text.charAt(pos);
                    switch (dispatch) {
                        case '(':
                            role = ClojureTokenRole.ANONYMOUS_FUNCTION;
                            break;
                        case '{':
                            role = ClojureTokenRole.SET_LITERAL;
                            break;
                        case '_':
                            ++pos;
                            role = ClojureTokenRole.DISCARD;
                            break;
                        case '\'':
                            ++pos;
                            role = ClojureTokenRole.VAR_QUOTE;
                            break;
                        case '^':
                            ++pos;
                            role = ClojureTokenRole.METADATA;
                            break;
                        case '?':
                            ++pos;
                            if (pos < limit && text.charAt(pos) == '@') {
                                ++pos;
                                role = ClojureTokenRole.READER_CONDITION_SPLICE;
                            }
                            else {
                                role = ClojureTokenRole.READER_CONDITION;
                            }
                            break;
                        case ':': {
                            ++pos;
                            boolean auto = pos < limit && text.charAt(pos) == ':';
                            if (auto)
                                ++pos;
                            int nameStart = pos;
                            while (pos < limit && !isTerminating(text.charAt(pos)))
                                ++pos;
                            role = auto ? ClojureTokenRole.AUTO_NAMESPACED_MAP
                                    : ClojureTokenRole.NAMESPACED_MAP;
                            if (spans != null) {
                                if (pos == nameStart) {
                                    if (!auto)
                                        state = pos == text.length() ? ClojureTokenState.PROVISIONAL
                                                : ClojureTokenState.INVALID;
                                }
                                else if (isReaderMacroStart(text.charAt(nameStart))
                                        || atomRole(source, lexical, nameStart, pos) != ClojureTokenRole.SYMBOL) {
                                    state = ClojureTokenState.INVALID;
                                }
                            }
                            break;
                        }
                        case '#':
                            ++pos;
                            while (pos < limit && !isTerminating(text.charAt(pos)))
                                ++pos;
                            if (spans == null) {
                                role = ClojureTokenRole.NUMBER;
                            }
                            else if (source.contentEquals(start, pos, "##Inf")
                                    || source.contentEquals(start, pos, "##-Inf")
                                    || source.contentEquals(start, pos, "##NaN")) {
                                role = ClojureTokenRole.NUMBER;
                            }
                            else {
                                role = ClojureTokenRole.INVALID;
                                state = pos == text.length() && isSymbolicNumericPrefix(source, start, pos)
                                        ? ClojureTokenState.PROVISIONAL : ClojureTokenState.INVALID;
                            }
                            break;
                        default: {
                            if (spans == null && pos < limit && isWhitespace(text.charAt(pos))) {
                                role = ClojureTokenRole.INVALID;
                                break;
                            }
                            int nameStart = pos;
                            while (nameStart < limit && isWhitespace(text.charAt(nameStart))
                                    && text.charAt(nameStart) != '\n' && text.charAt(nameStart) != '\r')
                                ++nameStart;
                            int nameEnd = nameStart;
                            while (nameEnd < limit && !isTerminating(text.charAt(nameEnd)))
                                ++nameEnd;
                            boolean symbolStart = nameEnd > nameStart
                                    && !isReaderMacroStart(text.charAt(nameStart))
                                    && text.charAt(nameStart) != '=' && text.charAt(nameStart) != '<';
                            ClojureTokenRole nameRole = spans == null && nameStart == start + 1
                                    ? ClojureTokenRole.SYMBOL : symbolStart
                                    ? atomRole(source, lexical, nameStart, nameEnd) : ClojureTokenRole.INVALID;
                            if (nameRole == ClojureTokenRole.SYMBOL
                                    || nameRole == ClojureTokenRole.QUALIFIED_SYMBOL) {
                                pos = nameEnd;
                                role = ClojureTokenRole.TAG;
                            }
                            else if (symbolStart && nameEnd == text.length()
                                    && !lexical.isDigitLed(nameStart, nameEnd)
                                    && lexical.awaitsName(nameStart, nameEnd, false)) {
                                pos = nameEnd;
                                role = ClojureTokenRole.TAG;
                                state = ClojureTokenState.PROVISIONAL;
                            }
                            else {
                                if (nameStart == start + 1)
                                    pos = Math.max(pos, nameEnd);
                                role = ClojureTokenRole.INVALID;
                                state = nameStart == text.length() ? ClojureTokenState.PROVISIONAL
                                        : ClojureTokenState.INVALID;
                            }
                            break;
                        }
                    }
                }
            }
            else {
                boolean number = isDigit(c) || ((c == '+' || c == '-')
                        && pos + 1 < limit && isDigit(text.charAt(pos + 1)));
                ++pos;
                while (pos < limit && !(number ? isNumberTerminating(text.charAt(pos))
                        : isTerminating(text.charAt(pos))))
                    ++pos;
                role = ClojureTokenRole.SYMBOL;
                if (spans != null) {
                    if (c == ':') {
                        role = ClojureTokenRole.KEYWORD;
                        if (!lexical.isValidKeyword(start, pos)) {
                            state = pos == text.length() && (pos - start == 1
                                    || (pos - start == 2 && text.charAt(start + 1) == ':')
                                    || lexical.awaitsName(start, pos, true))
                                    ? ClojureTokenState.PROVISIONAL : ClojureTokenState.INVALID;
                        }
                    }
                    else if (c == '%' && lexical.isArgLiteral(start + 1, pos)) {
                        role = ClojureTokenRole.ARG;
                    }
                    else {
                        role = atomRole(source, lexical, start, pos);
                        if (role == ClojureTokenRole.INVALID) {
                            state = ClojureTokenState.INVALID;
                            if (pos == text.length()) {
                                if (lexical.isDigitLed(start, pos)) {
                                    if (lexical.isIncompleteNumber(start, pos)) {
                                        role = ClojureTokenRole.NUMBER;
                                        state = ClojureTokenState.PROVISIONAL;
                                    }
                                }
                                else if (lexical.awaitsName(start, pos, false)) {
                                    role = ClojureTokenRole.SYMBOL;
                                    state = ClojureTokenState.PROVISIONAL;
                                }
                            }
                        }
                    }
                }
            }
            boundary = switch (role) {
                case STRING, REGEX -> literal == 0 ? LexicalContext.NEUTRAL : LexicalContext.STRING;
                case COMMENT -> LexicalContext.COMMENT;
                case CHARACTER -> pos > limit || pos == start + 1
                        ? LexicalContext.OPAQUE : LexicalContext.NEUTRAL;
                default -> LexicalContext.NEUTRAL;
            };
            if (spans != null)
                spans.add(new Span(start, pos, role, state));
        }
        // A physical newline consumes any trailing escape before the next line.
        return literal | (boundary.ordinal() << 3);
    }

    private static ClojureTokenRole atomRole(ClojureSource source, ClojureLexicon lexical,
            int start, int end) {
        if (source.contentEquals(start, end, "nil"))
            return ClojureTokenRole.NIL;
        if (source.contentEquals(start, end, "true") || source.contentEquals(start, end, "false"))
            return ClojureTokenRole.BOOLEAN;
        if (lexical.isNumeric(start, end))
            return ClojureTokenRole.NUMBER;
        if (lexical.isDigitLed(start, end) || !lexical.isValidSymbol(start, end))
            return ClojureTokenRole.INVALID;
        return lexical.isQualified(start, end) ? ClojureTokenRole.QUALIFIED_SYMBOL : ClojureTokenRole.SYMBOL;
    }

    private static boolean isReaderMacroStart(char c) {
        return c == '\'' || c == '`' || c == '~' || c == '@' || c == '^'
                || c == '#' || c == ':';
    }

    private static boolean isSymbolicNumericPrefix(ClojureSource source, int start, int end) {
        int length = end - start;
        return source.regionMatches(start, "##Inf", 0, length)
                || source.regionMatches(start, "##-Inf", 0, length)
                || source.regionMatches(start, "##NaN", 0, length);
    }
}
