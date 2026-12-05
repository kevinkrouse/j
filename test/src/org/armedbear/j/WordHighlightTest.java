/*
 * WordHighlightTest.java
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.armedbear.j.mode.text.PlainTextMode;
import org.armedbear.j.ScrollMarks.Kind;
import org.armedbear.j.ScrollMarks.Mark;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The occurrences of the word the caret rests on: whole words, case
 * sensitively, on every line; kept when the caret moves within them; gone
 * after an edit. Not a search: n and N never see them.
 */
public class WordHighlightTest {
    private EditorHarness h;

    @AfterEach
    public void tearDown() {
        if (h != null)
            h.close();
    }

    private EditorHarness text(String value) {
        tearDown();
        h = EditorHarness.create();
        h.value(value).cursor(0, 0);
        return h;
    }

    @Test
    public void everyWholeWordOccurrenceOnEveryLine() {
        text("foo bar foo\nbaz\nbar foo");
        h.cursor(0, 0).wordHighlight();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
        assertEquals("", h.wordHighlightMatches(1));
        assertEquals("4-7", h.wordHighlightMatches(2));
    }

    @Test
    public void nothingUnderTheCaretHighlightsNothing() {
        text("foo bar foo");
        h.cursor(0, 3).wordHighlight();
        assertEquals("", h.wordHighlightMatches(0));
        // Past the end of the line, and on the last space.
        h.cursor(0, 7).wordHighlight();
        assertEquals("", h.wordHighlightMatches(0));
        h.cursor(0, 11).wordHighlight();
        assertEquals("", h.wordHighlightMatches(0));
    }

    @Test
    public void matchingIsCaseSensitive() {
        text("foo Foo foo");
        h.cursor(0, 0).wordHighlight();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
    }

    @Test
    public void wholeWordsOnly() {
        text("foo foobar foo");
        h.cursor(0, 0).wordHighlight();
        assertEquals("0-3 11-14", h.wordHighlightMatches(0));
    }

    @Test
    public void movingWithinTheWordKeepsTheHighlights() {
        text("foo bar foo");
        h.cursor(0, 0).wordHighlight();
        // Inside the same word: no recompute, nothing cleared.
        h.cursor(0, 1);
        h.editor().wordHighlightObserve();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
        // Onto another occurrence of it: the same.
        h.cursor(0, 9);
        h.editor().wordHighlightObserve();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
    }

    @Test
    public void movingToAnotherWordClearsUntilTheNextLook() {
        text("foo bar foo");
        h.cursor(0, 0).wordHighlight();
        h.cursor(0, 4);
        h.editor().wordHighlightObserve();
        assertEquals("", h.wordHighlightMatches(0));
        h.wordHighlight();
        assertEquals("4-7", h.wordHighlightMatches(0));
    }

    @Test
    public void anEditClearsThem() {
        text("foo bar foo");
        h.cursor(0, 0).wordHighlight();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
        h.buffer().withWriteLock(
                () -> h.buffer().insertChars(new Position(h.buffer().getLine(0), 0), "x"));
        // The published matches know the text moved out from under them.
        assertEquals("", h.wordHighlightMatches(0));
        // A fresh look reads the new text.
        h.cursor(0, 10);
        h.wordHighlight();
        assertEquals("9-12", h.wordHighlightMatches(0));
    }

    @Test
    public void replacingTheTextClearsThem() {
        text("foo bar foo");
        h.cursor(0, 0).wordHighlight();
        h.value("foo baz");
        assertEquals("", h.wordHighlightMatches(0));
    }

    @Test
    public void anotherBufferShowsNothingUntilTheNextLook() {
        text("foo bar foo");
        h.cursor(0, 0).wordHighlight();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
        // The old matches cannot paint on the new buffer, even before the
        // caret's next move is noticed.
        final Buffer other = new Buffer(File.getInstance(
                new java.io.File(System.getProperty("java.io.tmpdir"), "j-harness-other.txt").getPath()));
        other.setMode(PlainTextMode.getMode());
        other.setFormatter(other.getMode().getFormatter(other));
        other.setText("foo foo");
        h.showBuffer(other);
        assertNull(h.editor().getWordHighlightMatches(other.getLine(0)));
    }

    @Test
    public void aSelectionInsideOneWordHighlightsIt() {
        // A double-click parks the caret just past the word's end.
        text("foo bar foo");
        h.editor().setMark(0, 0);
        h.cursor(0, 3);
        h.wordHighlight();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
    }

    @Test
    public void aSelectionOfMoreThanOneWordHighlightsNothing() {
        text("foo bar foo");
        h.editor().setMark(0, 0);
        h.cursor(0, 7);
        h.wordHighlight();
        assertEquals("", h.wordHighlightMatches(0));
        // And across lines.
        text("foo bar\nfoo bar");
        h.editor().setMark(1, 0);
        h.cursor(0, 0);
        h.wordHighlight();
        assertEquals("", h.wordHighlightMatches(0));
    }

    @Test
    public void thePreferenceTurnsItOff() {
        text("foo bar foo");
        h.buffer().setProperty(Property.HIGHLIGHT_WORD, false);
        h.cursor(0, 0).wordHighlight();
        assertEquals("", h.wordHighlightMatches(0));
        h.buffer().setProperty(Property.HIGHLIGHT_WORD, true);
        h.wordHighlight();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
    }

    @Test
    public void theseAreNotASearch() {
        text("foo bar foo");
        h.cursor(0, 0).wordHighlight();
        assertNull(h.editor().getLastSearch());
        assertEquals("", h.searchMatches(0));
    }

    @Test
    public void theyCoexistWithHlsearch() {
        tearDown();
        h = EditorHarness.create().vim();
        h.value("foo bar foo\nbar baz").cursor(0, 0);
        h.keys("/bar<CR>");
        // /bar left the caret on bar; back to foo for the word layer.
        h.cursor(0, 0).wordHighlight();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
        assertEquals("4-7", h.searchMatches(0));
        assertEquals("0-3", h.searchMatches(1));
        final List<Mark> marks = ScrollMarks.build(h.editor()).marks;
        assertTrue(marks.stream().anyMatch(m -> m.kind() == Kind.WORD));
        assertTrue(marks.stream().anyMatch(m -> m.kind() == Kind.SEARCH));
    }

    @Test
    public void theScrollBarMarksTheOccurrences() {
        text("foo bar foo\nbaz\nbar foo");
        h.cursor(0, 0).wordHighlight();
        final ScrollMarks marks = ScrollMarks.build(h.editor());
        final List<Mark> words = marks.marks.stream().filter(m -> m.kind() == Kind.WORD).toList();
        assertEquals(List.of(0, 2), words.stream().map(Mark::lineNumber).toList());
        assertEquals("Word (2 matches)", words.get(0).text());
        assertFalse(Kind.WORD.changeLane());
        // The marks hold until the word changes, and go when it does.
        assertFalse(ScrollMarks.stale(h.editor(), marks));
        h.cursor(0, 4);
        h.editor().wordHighlightObserve();
        assertTrue(ScrollMarks.stale(h.editor(), marks));
    }

    @Test
    public void aSlowWordScanNeverSuppressesTheSearchMarks() {
        text("foo bar foo\nbar baz");
        h.buffer().setProperty(Property.HIGHLIGHT_SEARCH_MATCHES, true);
        h.editor().setLastSearch(new Search("bar", false, false));
        h.cursor(0, 0).wordHighlight();
        // No budget for the word scan: its marks are dropped, the search's
        // are not.
        final ScrollMarks marks = ScrollMarks.build(h.editor(), null, 20_000_000, 20_000_000, 0);
        assertTrue(marks.wordTooSlow);
        assertFalse(marks.marks.stream().anyMatch(m -> m.kind() == Kind.WORD));
        assertTrue(marks.marks.stream().anyMatch(m -> m.kind() == Kind.SEARCH));
    }
}
