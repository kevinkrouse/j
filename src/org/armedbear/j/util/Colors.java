/*
 * Colors.java
 *
 * Copyright (C) 1998-2005 Peter Graves
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.util;

import java.awt.Color;
import java.util.StringTokenizer;

/** Colors as j's preferences and themes write them: names, "r g b" and hex. */
public final class Colors {
    private Colors() {}

    /**
     * A color as preferences write one: a name (black, white, yellow, blue,
     * red, gray, green), "#rgb", "#rgba", "#rrggbb" or "#rrggbbaa", or three
     * numbers 0-255 for red, green and blue. Returns null for anything else,
     * and says nothing about it, so it can be asked of any text.
     */
    public static Color parseColor(String s) {
        if (s == null)
            return null;
        s = s.trim();
        switch (s) {
            case "black":
                return Color.black;
            case "white":
                return Color.white;
            case "yellow":
                return Color.yellow;
            case "blue":
                return Color.blue;
            case "red":
                return Color.red;
            case "gray":
                return Color.gray;
            case "green":
                return Color.green;
        }
        if (s.startsWith("#"))
            return parseHexColor(s);
        final StringTokenizer st = new StringTokenizer(s);
        if (st.countTokens() != 3)
            return null;
        final int[] rgb = new int[3];
        for (int i = 0; i < 3; i++) {
            try {
                rgb[i] = Integer.parseInt(st.nextToken());
            }
            catch (NumberFormatException e) {
                return null;
            }
            if (rgb[i] < 0 || rgb[i] > 255)
                return null;
        }
        return new Color(rgb[0], rgb[1], rgb[2]);
    }

    /**
     * "#rgb", "#rgba", "#rrggbb" or "#rrggbbaa", as CSS writes them; null for
     * anything else. In the short forms each digit is doubled, so "#f80" is
     * "#ff8800".
     */
    public static Color parseHexColor(String s) {
        final int nibbles = s.length() - 1;
        if (nibbles != 3 && nibbles != 4 && nibbles != 6 && nibbles != 8 || s.charAt(0) != '#')
            return null;
        final int[] d = new int[nibbles];
        for (int i = 0; i < nibbles; i++) {
            d[i] = Character.digit(s.charAt(i + 1), 16);
            if (d[i] < 0)
                return null;
        }
        int r;
        int g;
        int b;
        int a = 255;
        if (nibbles == 3 || nibbles == 4) {
            r = d[0] << 4 | d[0];
            g = d[1] << 4 | d[1];
            b = d[2] << 4 | d[2];
            if (nibbles == 4)
                a = d[3] << 4 | d[3];
        } else {
            r = d[0] << 4 | d[1];
            g = d[2] << 4 | d[3];
            b = d[4] << 4 | d[5];
            if (nibbles == 8)
                a = d[6] << 4 | d[7];
        }
        return new Color(r, g, b, a);
    }
}
