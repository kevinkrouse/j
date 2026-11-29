/*
 * ThemeProviderTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Color;
import java.awt.Font;
import java.util.List;
import org.armedbear.j.extension.ThemeProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * An extension's ThemeProvider as the built-in default for its mode:
 * consulted ahead of core's own per-mode branch, shadowing it, and gone
 * again after clearProviders.
 */
public class ThemeProviderTest {
    private static final String MODE = "ToyMode";

    // An extension loaded by another test class in this JVM registered its
    // providers too; restore the whole list after each test, not just drop
    // what this one added.
    private List<ThemeProvider> saved;

    @BeforeEach
    public void setUp() {
        saved = DefaultTheme.getProviders();
    }

    private static ThemeProvider provider(
            String mode,
            java.util.function.BiFunction<String, Boolean, Color> color,
            java.util.function.ToIntFunction<String> style,
            java.util.function.Function<String, String> link) {
        return new ThemeProvider() {
            @Override
            public String modeName() {
                return mode;
            }

            @Override
            public Color getColor(String thing, boolean dark) {
                return color.apply(thing, dark);
            }

            @Override
            public int getStyle(String thing) {
                return style.applyAsInt(thing);
            }

            @Override
            public String getLink(String thing) {
                return link.apply(thing);
            }
        };
    }

    /** Answers "toy" magenta (light) / salmon (dark), bold, linked to "toybase". */
    private static ThemeProvider toy() {
        return provider(
            MODE,
            (thing, dark) -> "toy".equals(thing) ? new Color(dark ? 0xffa07a : 0xff00ff) : null,
            thing -> "toy".equals(thing) ? Font.BOLD : -1,
            thing -> "toy".equals(thing) ? "toybase" : null);
    }

    @AfterEach
    public void tearDown() {
        DefaultTheme.setProviders(saved);
        Editor.preferences().removeProperty("color.toy");
        Editor.preferences().removeProperty("link.toy");
    }

    @Test
    public void providerAnswersForItsModeOnly() {
        DefaultTheme.register(toy());
        assertEquals(new Color(0xff00ff), DefaultTheme.getColor(MODE, "toy", false));
        assertEquals(new Color(0xffa07a), DefaultTheme.getColor(MODE, "toy", true));
        assertEquals(Font.BOLD, DefaultTheme.getStyle(MODE, "toy"));
        assertEquals("toybase", DefaultTheme.getLink(MODE, "toy"));
        // A thing the provider does not answer falls through to the built-ins.
        assertEquals(DefaultTheme.getColor(MODE, "comment", false), DefaultTheme.getColor(null, "comment", false));
        // Another mode never sees it.
        assertNull(DefaultTheme.getColor("OtherMode", "toy", false));
        assertEquals(-1, DefaultTheme.getStyle("OtherMode", "toy"));
        assertNull(DefaultTheme.getLink("OtherMode", "toy"));
    }

    @Test
    public void providerShadowsACoreBranch() {
        DefaultTheme.register(
            provider(
                "MarkdownMode",
                (thing, dark) -> "heading2".equals(thing) ? new Color(0x010203) : null,
                thing -> -1,
                thing -> null));
        assertEquals(new Color(0x010203), DefaultTheme.getColor("MarkdownMode", "heading2", false));
        // A thing the provider passes on still comes from core's branch.
        assertEquals(new Color(0x1a7f37), DefaultTheme.getColor("MarkdownMode", "heading3", false));
    }

    @Test
    public void firstProviderWinsAModeName() {
        DefaultTheme.register(toy());
        DefaultTheme.register(provider(MODE, (thing, dark) -> new Color(0x000000), thing -> -1, thing -> null));
        // The second registration is refused; the first still answers.
        assertEquals(new Color(0xff00ff), DefaultTheme.getColor(MODE, "toy", false));
    }

    @Test
    public void aProviderWithNoModeNameIsRefused() {
        // A null mode name would poison every later lookup: the scans call
        // modeName() on every registered provider.
        DefaultTheme.register(provider(null, (thing, dark) -> new Color(0x000000), thing -> -1, thing -> null));
        DefaultTheme.register(toy());
        assertEquals(new Color(0xff00ff), DefaultTheme.getColor(MODE, "toy", false));
    }

    @Test
    public void clearProvidersRestoresTheBuiltIns() {
        Color before = DefaultTheme.getColor("MarkdownMode", "heading2", false);
        DefaultTheme
                .register(provider("MarkdownMode", (thing, dark) -> new Color(0x010203), thing -> -1, thing -> null));
        DefaultTheme.clearProviders();
        assertEquals(before, DefaultTheme.getColor("MarkdownMode", "heading2", false));
    }

    @Test
    public void formatTableResolvesThroughAProvider() {
        DefaultTheme.register(toy());
        FormatTable table = new FormatTable(MODE);
        table.addEntryFromPrefs(0, "toy");
        FormatTableEntry e = table.lookup(0);
        assertEquals(new Color(0xff00ff), e.getColor());
        assertEquals(Font.BOLD, e.getStyle());
        assertEquals("default toy", e.getColorSource());
        // A preference still outranks the provider.
        Editor.preferences().setProperty("color.toy", "1 2 3");
        try {
            FormatTable again = new FormatTable(MODE);
            again.addEntryFromPrefs(0, "toy");
            assertEquals(new Color(1, 2, 3), again.lookup(0).getColor());
        }
        finally {
            Editor.preferences().removeProperty("color.toy");
        }
    }
}
