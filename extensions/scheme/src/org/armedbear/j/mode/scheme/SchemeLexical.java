/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.scheme;

import static org.armedbear.j.Constants.*;

final class SchemeLexical {
    private SchemeLexical() {}

    static boolean pair(String text, int offset, char first, char second) {
        return offset + 1 < text.length() && text.charAt(offset) == first && text.charAt(offset + 1) == second;
    }

    static int blockDelta(String text, int offset) {
        return pair(text, offset, '#', '|') ? 1 : pair(text, offset, '|', '#') ? -1 : 0;
    }

    static int commentDepth(int state) {
        return (state & STATE_MASK) == STATE_COMMENT ? (state >>> 8) + 1 : 0;
    }

    static int commentState(int depth) {
        return depth == 0 ? STATE_NEUTRAL : (depth - 1) << 8 | STATE_COMMENT;
    }

    static int escapedEnd(String text, int offset) {
        return Math.min(text.length(), offset + 2);
    }

    static boolean terminating(char c) {
        return Character.isWhitespace(c) || "()[]{}\";'`,|".indexOf(c) >= 0;
    }

    static int characterEnd(String text, int start) {
        int offset = start + 2;
        if (offset == text.length())
            return offset;
        int first = text.codePointAt(offset);
        offset += Character.charCount(first);
        if (first <= Character.MAX_VALUE && terminating((char) first))
            return offset;
        while (offset < text.length() && !terminating(text.charAt(offset))
                && !pair(text, offset, '#', '|') && !pair(text, offset, '#', ';'))
            ++offset;
        return offset;
    }

    static boolean completeCharacter(String text, int start, int end) {
        int body = start + 2;
        if (body >= end)
            return false;
        int codePoint = text.codePointAt(body);
        if (body + Character.charCount(codePoint) == end)
            return codePoint < 0xd800 || codePoint > 0xdfff;
        for (String name : NAMES)
            if (end - body == name.length() && text.regionMatches(true, body, name, 0, name.length()))
                return true;
        if (text.charAt(body) != 'x' && text.charAt(body) != 'X')
            return false;
        int value = 0;
        for (int i = body + 1; i < end; ++i) {
            int digit = Character.digit(text.charAt(i), 16);
            if (digit < 0 || value > (0x10ffff - digit) / 16)
                return false;
            value = value * 16 + digit;
        }
        return end > body + 1 && (value < 0xd800 || value > 0xdfff);
    }

    static int quotedEnd(String text, int start, char quote) {
        for (int offset = start + 1; offset < text.length();) {
            char c = text.charAt(offset);
            if (c == '\\')
                offset = escapedEnd(text, offset);
            else if (c == quote)
                return offset + 1;
            else
                ++offset;
        }
        return -1;
    }

    private static final String[] NAMES = {"space", "newline", "tab", "return", "alarm", "backspace", "delete", "escape", "null"};
}
