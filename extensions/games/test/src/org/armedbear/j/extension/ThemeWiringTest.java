/*
 * ThemeWiringTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.extension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Font;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import org.armedbear.j.DefaultTheme;
import org.junit.jupiter.api.Test;

/**
 * The games extension's ThemeProvider, end to end: the jar's
 * META-INF/services entry is found by ServiceLoader, the gen-class loads
 * its Clojure namespace, and DefaultTheme answers SudokuMode's faces from
 * it -- the colors that used to live in DefaultTheme's own switch.
 */
public class ThemeWiringTest {
    // Where `bb extensions` wrote j-games.jar and the Clojure jars beside it.
    private static Path gamesExtensionDir() {
        return Paths.get("build", "lib", "extensions", "games").toAbsolutePath();
    }

    private static void loadGames() {
        if (Extensions.loadedNames().contains("games")) {
            return;
        }
        Path dir = gamesExtensionDir();
        assertTrue(Files.isDirectory(dir), "run `bb extensions` first: " + dir);
        Extensions.loadFrom(dir, Collections.<String>emptySet());
    }

    @Test
    public void sudokuFacesComeFromTheProvider() {
        loadGames();
        // The exact colors DefaultTheme's deleted SudokuMode branch had.
        assertEquals(new Color(0x0550ae), DefaultTheme.getColor("SudokuMode", "given", false));
        assertEquals(new Color(0x79c0ff), DefaultTheme.getColor("SudokuMode", "given", true));
        assertEquals(new Color(0xd32f2f), DefaultTheme.getColor("SudokuMode", "digit1", false));
        assertEquals(new Color(0xef5350), DefaultTheme.getColor("SudokuMode", "digit1", true));
        assertEquals(new Color(0xbf9300), DefaultTheme.getColor("SudokuMode", "digit3", false));
        assertEquals(new Color(0x9e9e9e), DefaultTheme.getColor("SudokuMode", "digit9", true));
        assertEquals(new Color(0x6e7781), DefaultTheme.getColor("SudokuMode", "note", false));
        assertEquals(Font.BOLD, DefaultTheme.getStyle("SudokuMode", "given"));
        // A thing the provider does not answer still falls through to the
        // built-ins every mode has (the conflict face's fallback to the
        // shared escapeError style is FormatTable's link chain, not here).
        assertEquals(new Color(0x006600), DefaultTheme.getColor("SudokuMode", "comment", false));
    }
}
