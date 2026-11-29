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
        // Every color DefaultTheme's deleted SudokuMode branch had, both
        // variants: the migration check is the whole table, not a sample --
        // a transposed light/dark pair must not pass silently.
        String[] faces = {
            "given", "note",
            "digit1", "digit2", "digit3", "digit4", "digit5",
            "digit6", "digit7", "digit8", "digit9",
        };
        int[] light = {
            0x0550ae, 0x6e7781,
            0xd32f2f, 0xf57c00, 0xbf9300, 0x2e7d32, 0x1976d2,
            0x6a1b9a, 0xd81b60, 0x8d6e63, 0x757575,
        };
        int[] dark = {
            0x79c0ff, 0x8b949e,
            0xef5350, 0xffa726, 0xffee58, 0x66bb6a, 0x42a5f5,
            0xce93d8, 0xf06292, 0xa1887f, 0x9e9e9e,
        };
        for (int i = 0; i < faces.length; i++) {
            assertEquals(
                new Color(light[i]), DefaultTheme.getColor("SudokuMode", faces[i], false),
                faces[i] + " on a light ground");
            assertEquals(
                new Color(dark[i]), DefaultTheme.getColor("SudokuMode", faces[i], true),
                faces[i] + " on a dark ground");
        }
        assertEquals(Font.BOLD, DefaultTheme.getStyle("SudokuMode", "given"));
        // A thing the provider does not answer still falls through to the
        // built-ins every mode has (the conflict face's fallback to the
        // shared escapeError style is FormatTable's link chain, not here).
        assertEquals(new Color(0x006600), DefaultTheme.getColor("SudokuMode", "comment", false));
    }
}
