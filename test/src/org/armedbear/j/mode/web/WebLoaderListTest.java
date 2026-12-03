/*
 * WebLoaderListTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.mode.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.Line;
import org.junit.jupiter.api.Test;

/** Lists, and lists in a list's items. */
public class WebLoaderListTest {
    @Test
    public void aListInAnItemRunsOnWithoutBlankLines() {
        assertEquals(
            List.of(
                "Contents",
                "",
                "  \u2022 Modes",
                "      \u2022 Lisp Mode",
                "      \u2022 XML Mode",
                "  \u2022 Version Control",
                "",
                "after"),
            lines(
                "<h2>Contents</h2><ul><li>Modes<ul><li>Lisp Mode</li><li>XML Mode</li></ul></li>"
                        + "<li>Version Control</li></ul><p>after"));
    }

    private static List<String> lines(String html) {
        final List<String> lines = new ArrayList<>();
        for (Line line = new WebLoader(new StringReader(html)).load().getFirstLine(); line != null; line = line.next())
            lines.add(line.getText());
        return lines;
    }
}
