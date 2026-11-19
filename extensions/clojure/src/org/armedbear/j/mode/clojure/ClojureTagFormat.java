/*
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */
package org.armedbear.j.mode.clojure;

import java.io.IOException;
import java.io.Writer;

/** Preserve control characters without turning one tag into several physical records. */
final class ClojureTagFormat {
    private static final String HEX = "0123456789abcdef";

    private ClojureTagFormat() {}

    private static boolean escaped(char c) {
        return c == '\\' || Character.isISOControl(c);
    }

    private static char suffix(char c) {
        return switch (c) {
            case '\\' -> '\\';
            case '\0' -> '0';
            case '\n' -> 'n';
            case '\r' -> 'r';
            case '\t' -> 't';
            default -> 'u';
        };
    }

    static void writeField(Writer writer, String value) throws IOException {
        int from = 0;
        for (int i = 0; i < value.length(); ++i) {
            char c = value.charAt(i);
            if (!escaped(c))
                continue;
            writer.write(value, from, i - from);
            writer.write('\\');
            char suffix = suffix(c);
            writer.write(suffix);
            if (suffix == 'u')
                for (int shift = 12; shift >= 0; shift -= 4)
                    writer.write(HEX.charAt((c >>> shift) & 15));
            from = i + 1;
        }
        writer.write(value, from, value.length() - from);
    }

    static String display(String value) {
        int first = 0;
        while (first < value.length() && !escaped(value.charAt(first)))
            ++first;
        if (first == value.length())
            return value;
        StringBuilder text = new StringBuilder(value.length() + 8);
        text.append(value, 0, first);
        for (int i = first; i < value.length(); ++i) {
            char c = value.charAt(i);
            if (escaped(c)) {
                text.append('\\');
                char suffix = suffix(c);
                text.append(suffix);
                if (suffix == 'u')
                    for (int shift = 12; shift >= 0; shift -= 4)
                        text.append(HEX.charAt((c >>> shift) & 15));
            } else
                text.append(c);
        }
        return text.toString();
    }

    static String readField(String value) {
        int first = value.indexOf('\\');
        if (first < 0)
            return value;
        StringBuilder text = new StringBuilder(value.length());
        text.append(value, 0, first);
        for (int i = first; i < value.length(); ++i) {
            char c = value.charAt(i);
            if (c != '\\') {
                text.append(c);
                continue;
            }
            if (++i == value.length())
                return null;
            switch (value.charAt(i)) {
                case '\\' -> text.append('\\');
                case '0' -> text.append('\0');
                case 'n' -> text.append('\n');
                case 'r' -> text.append('\r');
                case 't' -> text.append('\t');
                case 'u' -> {
                    if (i + 4 >= value.length())
                        return null;
                    int decoded = 0;
                    for (int digit = 0; digit < 4; ++digit) {
                        int hex = Character.digit(value.charAt(++i), 16);
                        if (hex < 0)
                            return null;
                        decoded = decoded * 16 + hex;
                    }
                    text.append((char) decoded);
                }
                default -> { return null; }
            }
        }
        return text.toString();
    }
}
