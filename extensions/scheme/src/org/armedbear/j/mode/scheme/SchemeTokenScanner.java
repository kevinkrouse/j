/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.scheme;

import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.DelimitedSexpEditing.Lexeme;
import org.armedbear.j.DelimitedSexpEditing.Role;

final class SchemeTokenScanner {
    enum Kind { SPACE, COMMENT, OPEN, CLOSE, PAIR_DELIMITER, ATOM, STRING, CHARACTER, PREFIX, DISCARD, UNSUPPORTED_PREFIX, INVALID }
    record Token(Kind kind, int start, int end, char delimiter, boolean complete) implements Lexeme {
        @Override
        public Role role() {
            return switch (kind) {
                case SPACE -> Role.SPACE;
                case COMMENT -> Role.COMMENT;
                case OPEN -> Role.OPEN;
                case CLOSE -> Role.CLOSE;
                case ATOM -> Role.ATOM;
                case STRING -> Role.STRING;
                case CHARACTER -> Role.CHARACTER;
                case PREFIX, DISCARD, UNSUPPORTED_PREFIX -> Role.PREFIX;
                case PAIR_DELIMITER, INVALID -> Role.OTHER;
            };
        }
    }

    private SchemeTokenScanner() {}

    static List<Token> scan(String source) {
        List<Token> tokens = new ArrayList<>();
        for (int offset = 0; offset < source.length();) {
            int start = offset;
            char c = source.charAt(offset);
            Kind kind;
            char delimiter = 0;
            boolean complete = true;
            if (Character.isWhitespace(c)) {
                while (++offset < source.length() && Character.isWhitespace(source.charAt(offset))) {}
                kind = Kind.SPACE;
            } else if (c == ';') {
                while (++offset < source.length() && source.charAt(offset) != '\n') {}
                kind = Kind.COMMENT;
            } else if (SchemeLexical.pair(source, offset, '#', '|')) {
                int depth = 1;
                offset += 2;
                while (offset < source.length() && depth != 0) {
                    int delta = SchemeLexical.blockDelta(source, offset);
                    depth += delta;
                    offset += delta == 0 ? 1 : 2;
                }
                kind = Kind.COMMENT;
                complete = depth == 0;
            } else if (SchemeLexical.pair(source, offset, '#', '\\')) {
                offset = SchemeLexical.characterEnd(source, start);
                complete = SchemeLexical.completeCharacter(source, start, offset);
                kind = Kind.CHARACTER;
            } else if (SchemeLexical.pair(source, offset, '#', ';')) {
                offset += 2;
                kind = Kind.DISCARD;
            } else if (c == '"') {
                offset = SchemeLexical.quotedEnd(source, start, '"');
                complete = offset >= 0;
                if (!complete)
                    offset = source.length();
                kind = Kind.STRING;
            } else if (c == '(' || c == '[' || SchemeLexical.pair(source, offset, '#', '(')) {
                offset += c == '#' ? 2 : 1;
                delimiter = c == '[' ? '[' : '(';
                kind = Kind.OPEN;
            } else if (c == ')' || c == ']') {
                ++offset;
                delimiter = c;
                kind = Kind.CLOSE;
            } else if (c == '\'' || c == '`' || c == ',') {
                ++offset;
                if (c == ',' && offset < source.length() && source.charAt(offset) == '@')
                    ++offset;
                kind = Kind.PREFIX;
            } else if (c == '|') {
                offset = SchemeLexical.quotedEnd(source, start, '|');
                if (offset < 0)
                    offset = source.length();
                kind = Kind.INVALID;
                complete = false;
            } else if (c == '{' || c == '}') {
                // Braces remain electric pairs even though the Scheme reader refuses them.
                ++offset;
                delimiter = c;
                kind = Kind.PAIR_DELIMITER;
                complete = false;
            } else if (c == '@') {
                ++offset;
                kind = Kind.INVALID;
                complete = false;
            } else {
                boolean trailingEscape = c == '\\' && offset + 1 == source.length();
                offset = c == '\\' ? SchemeLexical.escapedEnd(source, offset) : offset + 1;
                while (offset < source.length() && !SchemeLexical.terminating(source.charAt(offset))
                        && !SchemeLexical.pair(source, offset, '#', '|')
                        && !SchemeLexical.pair(source, offset, '#', ';')) {
                    trailingEscape = source.charAt(offset) == '\\' && offset + 1 == source.length();
                    offset = source.charAt(offset) == '\\' ? SchemeLexical.escapedEnd(source, offset) : offset + 1;
                }
                complete = !trailingEscape;
                kind = Kind.ATOM;
                if (c == '#' && !supportedDispatchAtom(source, start, offset)) {
                    complete = false;
                    kind = offset < source.length() && "([\"".indexOf(source.charAt(offset)) >= 0
                            ? Kind.UNSUPPORTED_PREFIX : Kind.INVALID;
                }
            }
            tokens.add(new Token(kind, start, offset, delimiter, complete));
        }
        return List.copyOf(tokens);
    }

    private static boolean supportedDispatchAtom(String source, int start, int end) {
        if ((end == start + 2 && "tf".indexOf(Character.toLowerCase(source.charAt(start + 1))) >= 0)
                || (end == start + 5 && source.regionMatches(true, start + 1, "true", 0, 4))
                || (end == start + 6 && source.regionMatches(true, start + 1, "false", 0, 5)))
            return true;
        int radix = 10, prefixes = 0, offset = start;
        boolean exactness = false, radixSeen = false;
        while (offset + 1 < end && source.charAt(offset) == '#' && prefixes++ < 2) {
            char prefix = Character.toLowerCase(source.charAt(offset + 1));
            if (prefix == 'e' || prefix == 'i') {
                if (exactness)
                    return false;
                exactness = true;
            } else {
                int value = switch (prefix) { case 'b' -> 2; case 'o' -> 8; case 'd' -> 10; case 'x' -> 16; default -> 0; };
                if (radixSeen || value == 0)
                    return false;
                radix = value;
                radixSeen = true;
            }
            offset += 2;
        }
        if (offset < end && (source.charAt(offset) == '+' || source.charAt(offset) == '-'))
            ++offset;
        boolean digit = false, fraction = false, decimal = false, exponent = false;
        for (; offset < end; ++offset) {
            char c = Character.toLowerCase(source.charAt(offset));
            if (Character.digit(c, radix) >= 0) {
                digit = true;
            } else if (c == '/' && digit && !fraction && !decimal && !exponent) {
                fraction = true;
                digit = false;
            } else if (c == '.' && radix == 10 && !fraction && !decimal && !exponent) {
                decimal = true;
            } else if ("esfdl".indexOf(c) >= 0 && radix == 10 && digit && !fraction && !exponent) {
                exponent = true;
                digit = false;
                if (offset + 1 < end && (source.charAt(offset + 1) == '+' || source.charAt(offset + 1) == '-'))
                    ++offset;
            } else {
                return false;
            }
        }
        return digit;
    }
}
