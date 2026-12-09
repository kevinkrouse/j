/*
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.armedbear.j.mode.java.JavaMode;
import org.armedbear.j.mode.lisp.LispMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class IndentTextRevisionTest {
    @Test
    public void clearingBlankIndentationInvalidatesSnapshotsAndUndoAdvancesAgain() {
        String original = "class A {\n    \n}";
        EditorHarness h = EditorHarness.create(original).mode(JavaMode.getMode());
        try {
            h.buffer().setProperty(Property.RESTRICT_CARET, false);
            assertEquals(original, h.buffer().getText());
            long before = h.buffer().getTextRevision();
            h.cursor(1, 0);
            IndentCommands.indentLine(h.editor());
            assertEquals("class A {\n\n}", h.buffer().getText());
            long indented = h.buffer().getTextRevision();
            assertTrue(indented > before);
            h.keys("<C-z>");
            assertEquals(original, h.buffer().getText());
            assertTrue(h.buffer().getTextRevision() > indented);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void regionIncludesLastLineOnlyWhenEndpointSelectsItsText() {
        for (int endOffset = 0; endOffset <= 3; endOffset += 3) {
            EditorHarness h = EditorHarness.create("class A {\nint x;\n  }").mode(JavaMode.getMode());
            try {
                h.cursor(0, 0);
                h.editor().setMark(h.editor().getDot().copy());
                h.cursor(2, endOffset);
                IndentCommands.indentRegion(h.editor());
                assertEquals("class A {\n    int x;\n" + (endOffset == 0 ? "  }" : "}"),
                        h.buffer().getText(), "selection endpoint " + endOffset);
                assertEquals(endOffset == 0 ? 0 : 1, h.offset());
                h.keys("<C-z>");
                assertEquals("class A {\nint x;\n  }", h.buffer().getText());
            }
            finally {
                h.close();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"v%", "v%o"})
    public void visualIndentIncludesAndKeepsTheClosingDelimiterSelected(String selection) {
        String original = "(foo bar\n)\n(next)\n";
        String indented = "(foo bar\n     )";
        EditorHarness h = EditorHarness.create(original).mode(LispMode.getMode()).vim();
        try {
            h.buffer().setProperty(Property.USE_TABS, false);
            h.keys(selection);
            IndentCommands.indentRegion(h.editor());
            h.assertText(indented + "\n(next)\n");
            assertEquals(indented, Region.ofSelection(h.editor()).toString());
            h.keys("<Esc>u");
            h.assertText(original);
        } finally {
            h.close();
        }
    }
}
