/*
 * TodoHighlightTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j;

import static org.armedbear.j.Constants.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Color;
import org.junit.jupiter.api.Test;

/**
 * The TODO-style annotations a comment highlights: a keyword at a word
 * boundary followed by a colon, colored by its severity; a bare keyword
 * in prose is not colored, and neither is a keyword in a string.
 */
public class TodoHighlightTest {

    private static String runs(int modeId, String text) {
        return EditorHarness.runs(Editor.getModeList().getMode(modeId), text);
    }

    @Test
    public void aLineCommentKeywordIsColored() {
        assertEquals("comment(// )todoInfo(TODO:)comment( fix)", runs(JAVA_MODE, "// TODO: fix\n"));
    }

    @Test
    public void severitiesFollowTheKeywordList() {
        // FIXME:ERROR, BUG:ERROR, HACK:WARN, XXX:WARN, the rest INFO.
        assertEquals("comment(// )todoError(FIXME:)comment( x)", runs(JAVA_MODE, "// FIXME: x\n"));
        assertEquals("comment(// )todoError(BUG:)comment( x)", runs(JAVA_MODE, "// BUG: x\n"));
        assertEquals("comment(// )todoWarn(HACK:)comment( x)", runs(JAVA_MODE, "// HACK: x\n"));
        assertEquals("comment(// )todoWarn(XXX:)comment( x)", runs(JAVA_MODE, "// XXX: x\n"));
        assertEquals("comment(// )todoInfo(NOTE:)comment( x)", runs(JAVA_MODE, "// NOTE: x\n"));
        assertEquals("comment(// )todoInfo(INFO:)comment( x)", runs(JAVA_MODE, "// INFO: x\n"));
    }

    @Test
    public void aBareKeywordInProseIsNotColored() {
        assertEquals("comment(// see the NOTE and a TODO list)", runs(JAVA_MODE, "// see the NOTE and a TODO list\n"));
    }

    @Test
    public void aKeywordNeedsAWordBoundaryBeforeIt() {
        assertEquals("comment(// NOTODO: x)", runs(JAVA_MODE, "// NOTODO: x\n"));
    }

    @Test
    public void aKeywordIsCaseSensitive() {
        assertEquals("comment(// todo: fix)", runs(JAVA_MODE, "// todo: fix\n"));
    }

    @Test
    public void aKeywordInAStringIsNotColored() {
        assertEquals(
            "identifier(String) identifier(s) operator(=) string(\"TODO: fix\");",
            runs(JAVA_MODE, "String s = \"TODO: fix\";\n"));
    }

    @Test
    public void aBlockCommentKeywordIsColored() {
        assertEquals("comment(/* )todoInfo(TODO:)comment( fix */)", runs(JAVA_MODE, "/* TODO: fix */\n"));
    }

    @Test
    public void aBlockCommentContinuedAcrossLinesColorsEachLine() {
        assertEquals(
            "comment(/* )todoInfo(TODO:)comment( fix)\ncomment(more */)",
            runs(JAVA_MODE, "/* TODO: fix\nmore */\n"));
    }

    @Test
    public void twoKeywordsOnOneLineAreBothColored() {
        assertEquals(
            "comment(// )todoInfo(TODO:)comment( and )todoWarn(HACK:)comment( x)",
            runs(JAVA_MODE, "// TODO: and HACK: x\n"));
    }

    @Test
    public void aKeywordInAnXmlCommentIsColored() {
        assertEquals("comment(<!-- )todoInfo(TODO:)comment( fix -->)", runs(XML_MODE, "<!-- TODO: fix -->\n"));
    }

    @Test
    public void aKeywordInAnHtmlCommentIsColored() {
        assertEquals("comment(<!-- )todoInfo(TODO:)comment( fix -->)", runs(HTML_MODE, "<!-- TODO: fix -->\n"));
    }

    @Test
    public void aKeywordInAPythonCommentIsColored() {
        assertEquals("comment(# )todoInfo(TODO:)comment( fix)", runs(PYTHON_MODE, "# TODO: fix\n"));
    }

    @Test
    public void aKeywordInALispCommentIsColored() {
        assertEquals("comment(;; )todoInfo(TODO:)comment( fix)", runs(LISP_MODE, ";; TODO: fix\n"));
    }

    @Test
    public void aKeywordInAMakefileCommentIsColored() {
        assertEquals("comment(# )todoInfo(TODO:)comment( fix)", runs(MAKEFILE_MODE, "# TODO: fix\n"));
    }

    @Test
    public void aKeywordInAMarkdownCommentIsColored() {
        assertEquals("comment(<!-- )todoInfo(TODO:)comment( fix -->)", runs(MARKDOWN_MODE, "<!-- TODO: fix -->\n"));
    }

    // The severity formats are registered with no fallback, so a theme's
    // color.comment preference does not reach them: only color.todoError
    // does, or DefaultTheme's.
    @Test
    public void aCommentColorPreferenceDoesNotOverrideASeverityColor() {
        Editor.preferences().setProperty("color.comment", "1 1 1");
        try {
            EditorHarness h = EditorHarness.create("// TODO: fix\n").mode(Editor.getModeList().getMode(JAVA_MODE));
            try {
                FormatTable table = h.buffer().getFormatter().getFormatTable();
                // Asking for the severities registers them if the mode
                // has not named them itself.
                final int errorFormat = table.todoSeverityFormats()[TodoKeywords.ERROR];
                FormatTableEntry comment = null;
                for (FormatTableEntry entry : table.getEntries())
                    if (entry.getName().equals("comment"))
                        comment = entry;
                assertEquals(new Color(1, 1, 1), comment.getColor());
                FormatTable plain = new FormatTable("JavaMode");
                plain.addEntryFromPrefs(0, "todoError");
                assertEquals(plain.lookup(0).getColor(), table.lookup(errorFormat).getColor());
            }
            finally {
                h.close();
            }
        }
        finally {
            Editor.preferences().removeProperty("color.comment");
        }
    }
}
