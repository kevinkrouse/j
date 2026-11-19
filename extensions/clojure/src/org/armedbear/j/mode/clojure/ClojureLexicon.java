/*
 * ClojureLexicon.java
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
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j.mode.clojure;

/**
 * Shared lexical recognition keeps the reader and highlighting from drifting.
 */
public final class ClojureLexicon {
    /** Sentinel: the escape ran out of input mid-way (reader PROVISIONAL). */
    public static final int EOF_TRUNCATED = -2;

    private final ClojureSource src;
    private final int end;

    public ClojureLexicon(ClojureSource source, int end) {
        this.src = source;
        this.end = end;
    }

    static int unqualifiedStart(String text, int start, int end) {
        for (int offset = start; offset < end; offset++)
            if (text.charAt(offset) == '/')
                return offset == start && end == start + 1 ? start : offset + 1;
        return start;
    }

    public static ClojureLexicon of(ClojureSource source) {
        return new ClojureLexicon(source, source.length());
    }

    /** Commas are whitespace in Clojure. */
    public static boolean isWhitespace(char c) {
        return c == ',' || Character.isWhitespace(c);
    }

    /**
     * {@code '}, {@code #} and {@code %} are non-terminating macros:
     * they continue a symbol, unlike the other reader macros.
     */
    public static boolean isTerminating(char c) {
        switch (c) {
            case '"':
            case ';':
            case '@':
            case '^':
            case '`':
            case '~':
            case '(':
            case ')':
            case '[':
            case ']':
            case '{':
            case '}':
            case '\\':
                return true;
            default:
                return isWhitespace(c);
        }
    }

    /** A number stops at every macro character, terminating or not: {@code 1'x} is 1 then a quote. */
    public static boolean isNumberTerminating(char c) {
        return c == '\'' || c == '#' || c == '%' || isTerminating(c);
    }

    public static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    public static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9')
                || (c >= 'a' && c <= 'f')
                || (c >= 'A' && c <= 'F');
    }

    public static boolean isOctalDigit(char c) {
        return c >= '0' && c <= '7';
    }

    /** The value of a base-36 digit; -1 if not alphanumeric. */
    public static int digitValue(char c) {
        if (c >= '0' && c <= '9')
            return c - '0';
        if (c >= 'a' && c <= 'z')
            return c - 'a' + 10;
        if (c >= 'A' && c <= 'Z')
            return c - 'A' + 10;
        return -1;
    }

    private char at(int i) {
        return src.charAt(i);
    }

    /**
     * The arg suffix after {@code %}: empty, {@code &}, or
     * {@code [1-9][0-9]*} that fits an int.
     */
    public boolean isArgLiteral(int i, int tokEnd) {
        if (i == tokEnd)
            return true;
        char c = at(i);
        if (c == '&')
            return tokEnd - i == 1;
        if (c < '1' || c > '9')
            return false;
        long value = c - '0';
        for (int k = i + 1; k < tokEnd; ++k) {
            char d = at(k);
            if (!isDigit(d))
                return false;
            value = value * 10 + (d - '0');
            if (value > Integer.MAX_VALUE)
                return false;
        }
        return true;
    }

    /**
     * Clojure 1.12's {@code [:]?([\D&&[^/]].*\/)?(/|[\D&&[^/]][^/]*)}
     * plus post-checks, or an array-class form such as {@code Name/1}.
     */
    public boolean isValidSymbol(int b, int tokEnd) {
        int ns = symbolNamespaceLength(b, tokEnd);
        if (ns >= 0)
            return symbolPostChecks(b, b, ns, tokEnd);
        return isArraySymbol(b, tokEnd);
    }

    /**
     * The optional leading {@code :} is greedy: try the body after it
     * first ({@code :1} is valid, {@code :a/1} is not).
     */
    public boolean isValidKeyword(int b, int tokEnd) {
        int ns = symbolNamespaceLength(b + 1, tokEnd);
        if (ns >= 0)
            return symbolPostChecks(b, b + 1, ns, tokEnd);
        ns = symbolNamespaceLength(b, tokEnd);
        return ns >= 0 && symbolPostChecks(b, b, ns, tokEnd);
    }

    /**
     * Namespace length through its slash, 0 without one, or -1 for no
     * match. The name cannot contain a slash, so use the last slash.
     */
    private int symbolNamespaceLength(int b, int e) {
        if (b >= e)
            return -1;
        int slash = e - 1;
        while (slash >= b && at(slash) != '/')
            --slash;
        if (slash < b)
            return isDigit(at(b)) ? -1 : 0;
        if (slash == e - 1) {
            // The name is `/`: alone, or after a namespace ending in `/`.
            if (e - b == 1)
                return 0;
            return e - b >= 3 && at(e - 2) == '/' && isNamespaceStart(at(b))
                    ? e - 1 - b : -1;
        }
        return isNamespaceStart(at(b)) && !isDigit(at(slash + 1))
                ? slash + 1 - b : -1;
    }

    private boolean symbolPostChecks(int b, int body, int nsLength, int e) {
        if (nsLength >= 2 && at(body + nsLength - 2) == ':')
            return false;
        if (at(e - 1) == ':')
            return false;
        return !hasDoubleColon(b + 1, e);
    }

    private boolean hasDoubleColon(int from, int e) {
        for (int i = from; i + 1 < e; ++i)
            if (at(i) == ':' && at(i + 1) == ':')
                return true;
        return false;
    }

    /** {@code ([\D&&[^/:]].*)/([1-9])}: an array-class symbol such as {@code String/1}. */
    private boolean isArraySymbol(int b, int e) {
        if (e - b < 3 || at(e - 2) != '/')
            return false;
        char dims = at(e - 1);
        char c = at(b);
        return dims >= '1' && dims <= '9' && isNamespaceStart(c) && c != ':';
    }

    private static boolean isNamespaceStart(char c) {
        return !isDigit(c) && c != '/';
    }

    /**
     * Only a trailing namespace separator is append-repairable
     * ({@code foo/}, {@code :foo/}).
     */
    public boolean awaitsName(int b, int e, boolean keyword) {
        if (e - b < 2 || at(e - 1) != '/')
            return false;
        int body = b;
        if (keyword && e - (b + 1) >= 2 && isNamespaceStart(at(b + 1)))
            body = b + 1;
        if (e - body < 2 || !isNamespaceStart(at(body)))
            return false;
        if (at(e - 2) == ':')
            return false; // the namespace would end in `:/`
        return !hasDoubleColon(b + 1, e);
    }

    /** Qualified iff the first {@code /} is neither first nor last code unit. */
    public boolean isQualified(int b, int e) {
        for (int i = b; i < e; ++i) {
            if (at(i) == '/')
                return i > b && i < e - 1;
        }
        return false;
    }

    public boolean isDigitLed(int b, int e) {
        int i = b;
        if (i < e - 1 && (at(i) == '+' || at(i) == '-'))
            ++i;
        return i < e && isDigit(at(i));
    }

    public boolean isNumeric(int b, int e) {
        if (b >= e)
            return false;
        int i = b;
        if (at(i) == '+' || at(i) == '-')
            ++i;
        if (i >= e)
            return false;
        if (isHexLiteral(i, e))
            return true;
        if (isRadixLiteral(i, e))
            return true;
        if (isRatioLiteral(i, e))
            return true;
        return isDecimalLiteral(i, e);
    }

    /** {@code 0x}/{@code 0X} hex digits, optional trailing {@code N}. */
    private boolean isHexLiteral(int i, int e) {
        if (i + 2 >= e || at(i) != '0')
            return false;
        char x = at(i + 1);
        if (x != 'x' && x != 'X')
            return false;
        int j = i + 2;
        if (j >= e || !isHexDigit(at(j)))
            return false;
        while (j < e && isHexDigit(at(j)))
            ++j;
        if (j == e)
            return true;
        return j == e - 1 && at(j) == 'N';
    }

    /** {@code [1-9]\d? r digits}: an arbitrary-radix literal with no suffix. */
    private boolean isRadixLiteral(int i, int e) {
        char c0 = at(i);
        if (c0 < '1' || c0 > '9')
            return false;
        int rEnd = i + 1;
        if (rEnd < e && isDigit(at(rEnd)))
            ++rEnd;
        if (rEnd >= e || (at(rEnd) != 'r' && at(rEnd) != 'R'))
            return false;
        int radix = 0;
        for (int k = i; k < rEnd; ++k)
            radix = radix * 10 + (at(k) - '0');
        if (radix < 2 || radix > 36)
            return false;
        int j = rEnd + 1;
        if (j >= e)
            return false;
        for (; j < e; ++j) {
            int d = digitValue(at(j));
            if (d < 0 || d >= radix)
                return false;
        }
        return true;
    }

    /** {@code [+-]?\d+/\d+}: a ratio, no suffix, nonzero denominator. */
    private boolean isRatioLiteral(int i, int e) {
        if (i >= e || !isDigit(at(i)))
            return false;
        int j = i;
        while (j < e && isDigit(at(j)))
            ++j;
        if (j >= e || at(j) != '/')
            return false;
        int k = j + 1;
        if (k >= e)
            return false;
        boolean nonzero = false;
        while (k < e && isDigit(at(k))) {
            if (at(k) != '0')
                nonzero = true;
            ++k;
        }
        return k == e && nonzero;
    }

    /**
     * A decimal int or float with optional exponent and {@code N}/{@code M}
     * suffix. A bare integer with a leading zero is octal; a dot,
     * exponent or {@code M} forces decimal.
     */
    private boolean isDecimalLiteral(int i, int e) {
        int p = i;
        int intDigits = 0;
        while (p < e && isDigit(at(p))) {
            ++p;
            ++intDigits;
        }
        boolean hasDot = false;
        if (p < e && at(p) == '.') {
            hasDot = true;
            ++p;
            while (p < e && isDigit(at(p)))
                ++p;
        }
        // `.5` is a symbol: the reader takes the number path only when a digit comes first.
        if (intDigits == 0)
            return false;
        boolean hasExp = false;
        boolean hasBigDecimal = false;
        if (p < e && (at(p) == 'e' || at(p) == 'E')) {
            hasExp = true;
            ++p;
            if (p < e && (at(p) == '+' || at(p) == '-'))
                ++p;
            int expDigits = 0;
            while (p < e && isDigit(at(p))) {
                ++p;
                ++expDigits;
            }
            if (expDigits == 0)
                return false;
        }
        if (p < e) {
            char s = at(p);
            if (s == 'M') {
                hasBigDecimal = true;
                ++p;
            }
            else if (s == 'N') {
                if (hasDot || hasExp)
                    return false;
                ++p;
            }
            else {
                return false;
            }
        }
        if (p != e)
            return false;
        if (!hasDot && !hasExp && !hasBigDecimal
                && intDigits > 1 && at(i) == '0') {
            for (int k = i; k < i + intDigits; ++k)
                if (!isOctalDigit(at(k)))
                    return false;
        }
        return true;
    }

    /**
     * Append-repairable numeric tails; callers decide whether the span is at EOF.
     */
    public boolean isIncompleteNumber(int b, int e) {
        int i = b;
        if (at(i) == '+' || at(i) == '-')
            ++i;
        if (e - i == 2 && at(i) == '0'
                && (at(i + 1) == 'x' || at(i + 1) == 'X'))
            return true;
        int j = i;
        while (j < e && isDigit(at(j)))
            ++j;
        if (j == e - 1) {
            char marker = at(j);
            if (marker == '/')
                return true;
            if ((marker == 'r' || marker == 'R') && j - i <= 2 && at(i) != '0') {
                int radix = 0;
                for (int k = i; k < j; ++k)
                    radix = radix * 10 + (at(k) - '0');
                return radix >= 2 && radix <= 36;
            }
        }
        if (j < e && at(j) == '.') {
            ++j;
            while (j < e && isDigit(at(j)))
                ++j;
        }
        if (j < e && (at(j) == 'e' || at(j) == 'E')) {
            ++j;
            if (j < e && (at(j) == '+' || at(j) == '-'))
                ++j;
            return j == e;
        }
        return false;
    }

    /**
     * Returns the offset after the escape, {@link #EOF_TRUNCATED} for
     * incomplete input, or -1 for a bounded error. Only {@code endOfInput}
     * allows truncation; a line boundary is not EOF.
     */
    public int checkStringEscape(int pos, boolean endOfInput) {
        int j = pos + 1; // the character after the backslash
        if (j >= end)
            return endOfInput ? EOF_TRUNCATED : -1;
        char c = at(j);
        switch (c) {
            case 't':
            case 'r':
            case 'n':
            case '\\':
            case '"':
            case 'b':
            case 'f':
                return j + 1;
            case 'u':
                return checkHexEscape(j + 1, endOfInput);
            default:
                if (isOctalDigit(c))
                    return checkOctalEscape(j, endOfInput);
                return -1;
        }
    }

    /** {@code \\uXXXX}: exactly four hex digits. */
    private int checkHexEscape(int j, boolean endOfInput) {
        for (int k = 0; k < 4; ++k) {
            if (j + k >= end)
                return endOfInput ? EOF_TRUNCATED : -1;
            if (!isHexDigit(at(j + k)))
                return -1;
        }
        return j + 4;
    }

    /** Octal string escape: one to three octal digits, value at most 0377. */
    private int checkOctalEscape(int j, boolean endOfInput) {
        int value = 0;
        int k = j;
        int digits = 0;
        while (k < end && digits < 3 && isOctalDigit(at(k))) {
            value = value * 8 + (at(k) - '0');
            ++k;
            ++digits;
        }
        if (digits < 3 && k < end && !isNumberTerminating(at(k)))
            return -1;
        return value > 0377 ? -1 : k;
    }

    private static final String[] NAMED_CHARS = {
        "newline", "return", "space", "tab", "formfeed", "backspace",
    };

    /**
     * Partial names and Unicode escapes are PROVISIONAL only at the
     * window's end when {@code endOfInput} is true.
     */
    public ClojureTokenState characterState(int b, int e, boolean endOfInput) {
        char c = at(b);
        if (e - b == 1)
            return Character.isSurrogate(c) ? ClojureTokenState.INVALID : ClojureTokenState.COMPLETE;
        if (isCharName(b, e))
            return ClojureTokenState.COMPLETE;
        if (c == 'u')
            return unicodeCharacterState(b + 1, e, endOfInput && e == end);
        if (c == 'o')
            return octalCharacterState(b + 1, e);
        return endOfInput && e == end && isCharNamePrefix(b, e)
                ? ClojureTokenState.PROVISIONAL
                : ClojureTokenState.INVALID;
    }

    /** {@code \\uXXXX}: exactly four hex digits outside the surrogate range. */
    private ClojureTokenState unicodeCharacterState(int i, int e, boolean endOfInput) {
        if (e - i > 4)
            return ClojureTokenState.INVALID;
        int value = 0;
        for (int k = i; k < e; ++k) {
            char c = at(k);
            if (!isHexDigit(c))
                return ClojureTokenState.INVALID;
            value = value * 16 + Character.digit(c, 16);
        }
        if (e - i < 4)
            return endOfInput ? ClojureTokenState.PROVISIONAL : ClojureTokenState.INVALID;
        return value >= 0xD800 && value <= 0xDFFF
                ? ClojureTokenState.INVALID
                : ClojureTokenState.COMPLETE;
    }

    /** {@code \o}: one to three octal digits valued at most 0377. */
    private ClojureTokenState octalCharacterState(int i, int e) {
        if (e - i > 3)
            return ClojureTokenState.INVALID;
        int value = 0;
        for (int k = i; k < e; ++k) {
            char c = at(k);
            if (!isOctalDigit(c))
                return ClojureTokenState.INVALID;
            value = value * 8 + (c - '0');
        }
        return value <= 0377 ? ClojureTokenState.COMPLETE : ClojureTokenState.INVALID;
    }

    private boolean isCharName(int b, int e) {
        for (String name : NAMED_CHARS)
            if (src.contentEquals(b, e, name))
                return true;
        return false;
    }

    private boolean isCharNamePrefix(int b, int e) {
        for (String name : NAMED_CHARS)
            if (name.length() > e - b && src.regionMatches(b, name, 0, e - b))
                return true;
        return false;
    }

    /**
     * Single non-surrogate characters and unfinished names can still grow.
     */
    public boolean isCharRunProvisional(int b, int e) {
        if (b >= e)
            return true;
        return isCharNamePrefix(b, e) || (e - b == 1 && !Character.isSurrogate(at(b)));
    }
}
