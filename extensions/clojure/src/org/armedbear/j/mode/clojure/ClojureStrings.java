/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

/** Literal validation stays in the reader; decoding reads its spans without copying the snapshot. */
final class ClojureStrings {
    private ClojureStrings() {}

    static String encodeSourceLiteral(String source) {
        StringBuilder encoded = new StringBuilder(source.length() + 2).append('"');
        for (int i = 0; i < source.length(); ++i) {
            char c = source.charAt(i);
            switch (c) {
                case '\\' -> encoded.append("\\\\");
                case '"' -> encoded.append("\\\"");
                case '\b' -> encoded.append("\\b");
                case '\f' -> encoded.append("\\f");
                case '\r' -> encoded.append("\\r");
                default -> {
                    if (Character.isISOControl(c) && c != '\n' && c != '\t') {
                        encoded.append("\\u");
                        for (int shift = 12; shift >= 0; shift -= 4)
                            encoded.append(Character.forDigit(c >>> shift & 15, 16));
                    } else {
                        encoded.append(c);
                    }
                }
            }
        }
        return encoded.append('"').toString();
    }

    static boolean escapeBoundaries(ClojureToken token, int begin, int end) {
        ClojureSource source = token.source();
        int limit = token.end() - 1;
        for (int i = token.start() + 1; i < limit;) {
            if (source.charAt(i) != '\\') {
                ++i;
                continue;
            }
            int finish = i + 2;
            char escaped = source.charAt(i + 1);
            if (escaped == 'u') {
                finish = i + 6;
            } else if (ClojureLexicon.isOctalDigit(escaped)) {
                while (finish < Math.min(i + 4, limit) && ClojureLexicon.isOctalDigit(source.charAt(finish)))
                    ++finish;
            }
            if (begin > i && begin < finish || end > i && end < finish)
                return false;
            i = finish;
        }
        return true;
    }

    static String decodeLiteral(ClojureToken token) {
        ClojureSource source = token.source();
        int begin = token.start() + 1;
        int end = token.end() - 1;
        int plain = begin;
        StringBuilder decoded = null;
        for (int i = begin; i < end; ++i) {
            if (source.charAt(i) != '\\')
                continue;
            if (decoded == null)
                decoded = new StringBuilder(end - begin);
            source.appendTo(decoded, plain, i);
            char escaped = source.charAt(++i);
            switch (escaped) {
                case 'b' -> decoded.append('\b');
                case 'f' -> decoded.append('\f');
                case 'n' -> decoded.append('\n');
                case 'r' -> decoded.append('\r');
                case 't' -> decoded.append('\t');
                case '"' -> decoded.append('"');
                case '\\' -> decoded.append('\\');
                case 'u' -> {
                    int value = 0;
                    for (int digit = 0; digit < 4; ++digit)
                        value = value * 16 + Character.digit(source.charAt(++i), 16);
                    decoded.append((char) value);
                }
                default -> {
                    if (!ClojureLexicon.isOctalDigit(escaped))
                        throw new IllegalArgumentException("Invalid string escape at " + i);
                    int value = escaped - '0';
                    for (int digit = 1; digit < 3 && i + 1 < end
                            && ClojureLexicon.isOctalDigit(source.charAt(i + 1)); ++digit)
                        value = value * 8 + source.charAt(++i) - '0';
                    decoded.append((char) value);
                }
            }
            plain = i + 1;
        }
        if (decoded == null)
            return source.text(begin, end);
        return source.appendTo(decoded, plain, end).toString();
    }

    static char decodeCharacter(ClojureToken token) {
        ClojureSource source = token.source();
        int begin = token.start() + 1;
        int end = token.end();
        if (end - begin == 1)
            return source.charAt(begin);
        if (source.contentEquals(begin, end, "newline")) return '\n';
        if (source.contentEquals(begin, end, "return")) return '\r';
        if (source.contentEquals(begin, end, "space")) return ' ';
        if (source.contentEquals(begin, end, "tab")) return '\t';
        if (source.contentEquals(begin, end, "formfeed")) return '\f';
        if (source.contentEquals(begin, end, "backspace")) return '\b';
        int radix = source.charAt(begin) == 'u' ? 16 : 8;
        int value = 0;
        for (int i = begin + 1; i < end; ++i)
            value = value * radix + Character.digit(source.charAt(i), radix);
        return (char) value;
    }
}
