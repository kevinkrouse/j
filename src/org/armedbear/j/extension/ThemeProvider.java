/*
 * ThemeProvider.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.extension;

import java.awt.Color;

/**
 * Built-in default styles for one mode, the last fallback under the user's
 * preferences and the active theme. An extension declares one in
 * META-INF/services/org.armedbear.j.extension.ThemeProvider, and core never
 * learns what the mode's colors are: DefaultTheme consults the registered
 * providers ahead of its own per-mode defaults.
 *
 * <p>A provider is plain data over strings: no state, no lifecycle. The
 * first provider registered for a mode name answers; a second is refused
 * and logged, the way a duplicate mode name is.
 */
public interface ThemeProvider {
    /**
     * The mode name this provider answers, exactly as its FormatTable was
     * built with it: "SudokuMode", "MinesweeperMode".
     */
    String modeName();

    /**
     * The default color for thing, or null if this mode has none. dark
     * picks the variant for text on a dark background.
     */
    Color getColor(String thing, boolean dark);

    /**
     * The default TextStyle bits for thing (Font/TextStyle), or -1 for
     * none.
     */
    default int getStyle(String thing) {
        return -1;
    }

    /**
     * The name thing links to by default, or null.
     */
    default String getLink(String thing) {
        return null;
    }
}
