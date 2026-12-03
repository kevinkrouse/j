/*
 * WebLoaderTableTest.java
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.LineSequence;
import org.junit.jupiter.api.Test;

/** Tables, laid out so that their columns line up. */
public class WebLoaderTableTest {
    @Test
    public void columnsLineUpWhateverTheRowBeforeThem() {
        assertEquals(
            List.of("Class       What it does", "Startup     Starts j.", "EditorPane  The split layout."),
            texts(
                "<table border=\"1\">" + "<tr><th align=\"left\">Class</th><th align=\"left\">What it does</th></tr>"
                        + "<tr><td><code>Startup</code></td><td>Starts j.</td></tr>"
                        + "<tr><td><code>EditorPane</code></td><td>The split layout.</td></tr>" + "</table>"));
    }

    @Test
    public void aLongCellWrapsInsideItsColumnAndThePage() {
        final String words = "word ".repeat(30).strip();
        final List<String> text =
                texts("<table><tr><td>a</td><td>" + words + "</td></tr><tr><td>bb</td><td>x</td></tr></table>");
        assertEquals(3, text.size(), text.toString());
        for (String line : text)
            assertTrue(line.length() <= 80, line);
        assertTrue(text.get(0).startsWith("a   word"), text.get(0));
        // The wrapped line starts in the column, not under the first one.
        assertEquals(4, text.get(1).indexOf("word"), text.get(1));
        assertEquals(words, text.get(0).substring(4) + " " + text.get(1).substring(4));
        assertEquals("bb  x", text.get(2));
    }

    @Test
    public void refsInAndAfterATableFindTheirText() {
        final WebLoader loader = new WebLoader(new StringReader("<p>before<table>" + "<tr><td>one</td><td>1</td></tr>"
                + "<tr><td>longer</td><td><a name=\"here\"></a>two</td></tr>"
                + "</table><p><a name=\"after\"></a>after"));
        final LineSequence lines = loader.load();
        assertTrue(textAt(lines, loader.getRefs().get("here")).startsWith("two"));
        assertTrue(textAt(lines, loader.getRefs().get("after")).startsWith("after"));
    }

    @Test
    public void aCellSpanningColumnsLeavesTheRowsBelowLinedUp() {
        final List<String> text = texts(
            "<table>" + "<tr><td colspan=\"2\">A heading longer than both columns</td></tr>"
                    + "<tr><td>a</td><td>b</td></tr>" + "<tr><td>ccc</td><td>d</td></tr>" + "</table>");
        assertEquals("A heading longer than both columns", text.get(0));
        assertEquals(text.get(1).indexOf('b'), text.get(2).indexOf('d'), text.toString());
    }

    @Test
    public void aTableInACellLinesUpInsideIt() {
        assertEquals(
            List.of("outer  x    1", "       yyy  2"),
            texts(
                "<table><tr><td>outer</td><td>"
                        + "<table><tr><td>x</td><td>1</td></tr><tr><td>yyy</td><td>2</td></tr></table>"
                        + "</td></tr></table>"));
    }

    @Test
    public void headerCellsAreBoldAndTheOthersAreNot() {
        final LineSequence lines =
                new WebLoader(new StringReader("<table><tr><th>Head</th><td>data</td></tr><tr><th>Row<td>cell</table>"))
                        .load();
        assertTrue(bold(lines, "Head"));
        assertFalse(bold(lines, "data"));
        // A header cell with no </th> ends at the next cell.
        assertTrue(bold(lines, "Row"));
        assertFalse(bold(lines, "cell"));
    }

    @Test
    public void aNumberedItemInACellWrapsUnderItsText() {
        final List<String> text = texts(
            "<table><tr><td>x</td><td><ol><li>" + "word ".repeat(20).strip() + "</li></ol></td></tr></table>");
        assertEquals(2, text.size(), text.toString());
        assertTrue(text.get(0).startsWith("x   1. word"), text.get(0));
        assertEquals(7, text.get(1).indexOf("word"), text.get(1));
    }

    private static List<String> texts(String html) {
        final List<String> texts = new ArrayList<>();
        for (Line line = new WebLoader(new StringReader(html)).load().getFirstLine(); line != null; line = line.next())
            if (!line.getText().isBlank())
                texts.add(line.getText());
        return texts;
    }

    // The text from offset, as refs count: each line and its separator.
    private static String textAt(LineSequence lines, int offset) {
        int at = 0;
        for (Line line = lines.getFirstLine(); line != null; line = line.next()) {
            if (offset <= at + line.length())
                return line.getText().substring(offset - at);
            at += line.length() + 1;
        }
        throw new AssertionError("offset " + offset + " is past the end");
    }

    private static boolean bold(LineSequence lines, String text) {
        for (Line line = lines.getFirstLine(); line != null; line = line.next()) {
            final LineSegmentList segments = ((WebLine) line).getSegmentList();
            for (int i = 0; segments != null && i < segments.size(); i++) {
                if (segments.getSegment(i).getText().strip().equals(text))
                    return (segments.getSegment(i).getFormat() & WebConstants.FORMAT_BOLD) != 0;
            }
        }
        throw new AssertionError(text + " is not on the page");
    }
}
