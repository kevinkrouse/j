/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

/** Literal validation stays in the reader; decoding reads its spans without copying the snapshot. */
final class ClojureStrings {
    private ClojureStrings() {}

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
