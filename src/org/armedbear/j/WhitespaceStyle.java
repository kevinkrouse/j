/*
 * WhitespaceStyle.java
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

package org.armedbear.j;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The parsed whitespaceStyle property: which invisible characters the
 * display marks, and with what glyphs. Like nvim's listchars, but one
 * comma list: "tabs,space,trail", or "tabs:>,space:·,eol:$". A name with
 * no glyph takes its default; "none" or the empty string marks nothing.
 * Unknown names are ignored, as conceal ignores unknown kinds.
 *
 * <p>Immutable, and built once per distinct property string: the display
 * asks for the buffer's style on every line it paints, so parsing happens
 * once and the result lives in a static map keyed by the string, with
 * nothing to invalidate when prefs or a buffer's property change.
 */
public final class WhitespaceStyle {
    private final char tab;
    private final char tabFill;
    private final char space;
    private final char eol;
    private final char trail;

    private static final Map<String, WhitespaceStyle> cache = new HashMap<>();

    private WhitespaceStyle(char tab, char tabFill, char space, char eol, char trail) {
        this.tab = tab;
        this.tabFill = tabFill;
        this.space = space;
        this.eol = eol;
        this.trail = trail;
    }

    /**
     * The style {@code spec} names, from the cache. Null marks nothing:
     * "none", the empty string, or a list of nothing but unknown names.
     */
    public static synchronized WhitespaceStyle parse(String spec) {
        final String key = spec == null ? "" : spec.trim();
        if (cache.containsKey(key))
            return cache.get(key);
        final WhitespaceStyle style = build(key);
        cache.put(key, style);
        return style;
    }

    public static WhitespaceStyle forBuffer(Buffer buffer) {
        return parse(buffer.getStringProperty(Property.WHITESPACE_STYLE));
    }

    private static WhitespaceStyle build(String spec) {
        char tab = 0;
        char tabFill = 0;
        char space = 0;
        char eol = 0;
        char trail = 0;
        for (String entry : spec.split("[\\s,]+")) {
            final String name;
            final String value;
            final int colon = entry.indexOf(':');
            if (colon >= 0) {
                name = entry.substring(0, colon).toLowerCase(Locale.ROOT);
                value = entry.substring(colon + 1);
            } else {
                name = entry.toLowerCase(Locale.ROOT);
                value = "";
            }
            switch (name) {
                // "tab" is nvim's name for the same thing; both parse.
                case "tabs":
                case "tab":
                    tab = glyphAt(value, 0, '»');
                    tabFill = value.length() > 1 ? value.charAt(1) : 0;
                    break;
                case "space":
                    space = glyphAt(value, 0, '·');
                    break;
                case "eol":
                    eol = glyphAt(value, 0, '↵');
                    break;
                case "trail":
                    trail = glyphAt(value, 0, '·');
                    break;
                default:
                    break; // "none" and unknown names mark nothing.
            }
        }
        if (tab == 0 && space == 0 && eol == 0 && trail == 0)
            return null;
        return new WhitespaceStyle(tab, tabFill, space, eol, trail);
    }

    private static char glyphAt(String value, int index, char def) {
        return value.length() > index ? value.charAt(index) : def;
    }

    public char tab() {
        return tab;
    }

    public char tabFill() {
        return tabFill;
    }

    public char space() {
        return space;
    }

    public char eol() {
        return eol;
    }

    public char trail() {
        return trail;
    }

    // The kinds a mark can be, as the codes the display's classifier
    // returns: the cell knows its kind, so two kinds sharing a glyph
    // still fall back to their own ASCII marks.
    public static final int TAB = 1;
    public static final int FILL = 2;
    public static final int SPACE = 3;
    public static final int EOL = 4;
    public static final int TRAIL = 5;

    public char glyphFor(int kind) {
        switch (kind) {
            case TAB:
                return tab;
            case FILL:
                return tabFill;
            case SPACE:
                return space;
            case EOL:
                return eol;
            case TRAIL:
                return trail;
            default:
                return 0;
        }
    }

    /** The ASCII mark for a kind whose glyph the font lacks. */
    public char fallbackFor(int kind) {
        switch (kind) {
            case TAB:
                return '>';
            case FILL:
                return ' ';
            case SPACE:
                return '.';
            case EOL:
                return '$';
            case TRAIL:
                return '.';
            default:
                return 0;
        }
    }
}
