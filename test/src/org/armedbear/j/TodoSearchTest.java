/*
 * TodoSearchTest.java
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The comment-aware keyword scan listTodos runs, the in-buffer jumps, and
 * the regex a find's pattern is built from: the three must agree on what
 * a todo is.
 */
public class TodoSearchTest {

    private static final String KEYWORDS = "TODO,FIXME:ERROR,BUG:ERROR,HACK:WARN,XXX:WARN,NOTE,INFO";

    private static boolean matches(int modeId, String text) {
        Mode mode = Editor.getModeList().getMode(modeId);
        return TodoSearch.lineMatches(new TextLine(text), mode, KEYWORDS);
    }

    @Test
    public void aKeywordInACommentMatches() {
        assertTrue(matches(JAVA_MODE, "// TODO: fix"));
        assertTrue(matches(PYTHON_MODE, "# FIXME: fix"));
        assertTrue(matches(XML_MODE, "<!-- NOTE: fix -->"));
    }

    @Test
    public void aKeywordOutsideACommentDoesNotMatch() {
        assertFalse(matches(JAVA_MODE, "String s = \"TODO: fix\";"));
        assertFalse(matches(JAVA_MODE, "int TODO_VAR = 2;"));
        assertFalse(matches(JAVA_MODE, "x = 1; // fine"));
    }

    @Test
    public void htmlProseDoesNotMatch() {
        // The mode's formatter cannot answer in bulk; the comment markers
        // say: a keyword outside <!-- --> is prose, as in the preference
        // docs describing the keyword itself.
        assertFalse(matches(HTML_MODE, "case-sensitively: <code>TODO:</code> matches"));
        assertFalse(matches(HTML_MODE, "<p>FIXME: not a comment</p>"));
        assertTrue(matches(HTML_MODE, "<!-- TODO: fix -->"));
        assertTrue(matches(HTML_MODE, "<p>x</p> <!-- FIXME: y --> <p>z</p>"));
    }

    @Test
    public void aLineCommentMarkerMatchesToTheEndOfTheLine() {
        // A mode whose formatter cannot answer and whose comment runs to
        // the end of the line, from the marker alone.
        assertTrue(matches(RUBY_MODE, "# TODO: fix"));
        assertTrue(matches(MAKEFILE_MODE, "\t# TODO: fix"));
        assertTrue(matches(RUBY_MODE, "x = 1 # TODO: after the marker, all comment"));
        assertFalse(matches(RUBY_MODE, "x = 1 # no keyword here"));
    }

    @Test
    public void aModeThatCannotSayAcceptsTheMatch() {
        // Plain text has no comments and no answer: the locator keeps it.
        assertTrue(matches(PLAIN_TEXT_MODE, "TODO: fix"));
    }

    @Test
    public void theRegexFindsWhatTheScanFinds() {
        // The find's pattern lands the caret on the keyword: every line
        // the matcher matches, the regex finds, and vice versa.
        final String regex = TodoKeywords.regex(KEYWORDS);
        final Search search = new Search(regex, false, false);
        search.setRegularExpression(true);
        search.setREFromPattern();
        final String[] lines = {
            "// TODO: fix",
            "String s = \"TODO: fix\";",
            "x = 1; // fine",
            "// see the TODO",
            "// FIXME: a NOTE: b", };
        for (String line : lines) {
            final boolean byRegex = search.find(line);
            final boolean byScan = TodoKeywords.scan(line, 0, line.length(), KEYWORDS) != null;
            assertEquals(byRegex, byScan, line);
        }
    }

    @Test
    public void nextTodoWalksTheHitsAndWraps() {
        EditorHarness h =
                EditorHarness.create("// TODO: a\nx\n// NOTE: b\n").mode(Editor.getModeList().getMode(JAVA_MODE));
        try {
            Editor editor = h.editor();
            h.cursor(0, 0);
            TodoSearch.nextTodo(editor);
            h.assertCursorAt(0, 3);
            TodoSearch.nextTodo(editor);
            h.assertCursorAt(2, 3);
            TodoSearch.nextTodo(editor);
            h.assertCursorAt(0, 3);
            assertEquals("Wrapped to the first todo", editor.getLastStatus());
            TodoSearch.previousTodo(editor);
            h.assertCursorAt(2, 3);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void nextTodoSkipsAKeywordOutsideAComment() {
        EditorHarness h = EditorHarness.create("String s = \"TODO: fix\";\n// TODO: real\n")
                .mode(Editor.getModeList().getMode(JAVA_MODE));
        try {
            Editor editor = h.editor();
            h.cursor(0, 0);
            TodoSearch.nextTodo(editor);
            h.assertCursorAt(1, 3);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void noTodosSaysSo() {
        EditorHarness h = EditorHarness.create("x = 1;\n").mode(Editor.getModeList().getMode(JAVA_MODE));
        try {
            TodoSearch.nextTodo(h.editor());
            assertEquals("No todos", h.editor().getLastStatus());
        }
        finally {
            h.close();
        }
    }
}
