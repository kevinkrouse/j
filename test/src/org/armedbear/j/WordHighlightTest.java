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
        // Inside the same word: no recompute, nothing cleared, nothing
        // scheduled: the keep path returns before the timer is armed.
        h.cursor(0, 1);
        h.editor().wordHighlightObserve();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
        // Onto another occurrence of it: the same.
        h.cursor(0, 9);
        h.editor().wordHighlightObserve();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
    }

    @Test
    public void movingToAnotherWordClearsUntilTheNextLook() throws Exception {
        text("foo bar foo");
        h.cursor(0, 0).wordHighlight();
        // Move, observe and assert in one EDT turn: the timer the move
        // arms cannot fire between them and publish bar early.
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            h.cursor(0, 4);
            h.editor().wordHighlightObserve();
            assertEquals("", h.wordHighlightMatches(0));
        });
        h.editor().wordHighlightCancel();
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

    // The one-shot timer stops itself as it fires, on the EDT, before its
    // action returns: once it reads as stopped, the computation is done.
    private void awaitTimer() throws Exception {
        final long deadline = System.currentTimeMillis() + 5_000;
        while (h.editor().wordHighlightPending()) {
            if (System.currentTimeMillis() > deadline)
                throw new AssertionError("the debounce never fired");
            Thread.sleep(5);
        }
        javax.swing.SwingUtilities.invokeAndWait(() -> {});
    }

    @Test
    public void theRealTimerPublishesAfterTheRest() throws Exception {
        text("foo bar foo");
        h.cursor(0, 0);
        h.editor().wordHighlightObserve();
        awaitTimer();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
    }

    @Test
    public void anEditDuringTheDebounceCancelsIt() throws Exception {
        text("foo bar foo");
        h.cursor(0, 4);
        h.editor().wordHighlightObserve();
        // An edit before the timer fires: the word it was going to look for
        // may be gone, so nothing publishes until the caret moves again.
        h.buffer().withWriteLock(
                () -> h.buffer().insertChars(new Position(h.buffer().getLine(0), 0), "barbar "));
        awaitTimer();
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
        // close() removes only the harness buffer; this one registered itself.
        Editor.getBufferList().remove(other);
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
    public void turningThePreferenceOffClearsWhatIsUp() {
        text("foo bar foo");
        h.cursor(0, 0).wordHighlight();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
        // Off, with the caret not moving: the next observation, from any
        // command, takes the highlights away.
        h.buffer().setProperty(Property.HIGHLIGHT_WORD, false);
        h.editor().wordHighlightObserve();
        assertEquals("", h.wordHighlightMatches(0));
    }

    @Test
    public void lispKeywordsAreWordsToo() {
        tearDown();
        h = EditorHarness.create().mode(org.armedbear.j.mode.lisp.LispMode.getMode());
        h.value("(:foo :bar :foo)\nfoo").cursor(0, 2);
        // The mode's own rules: on the f of :foo, the word is the whole
        // keyword, and a bare foo elsewhere is not it.
        h.wordHighlight();
        assertEquals("1-5 11-15", h.wordHighlightMatches(0));
        assertEquals("", h.wordHighlightMatches(1));
        // On the colon: the same word.
        h.cursor(0, 1);
        h.wordHighlight();
        assertEquals("1-5 11-15", h.wordHighlightMatches(0));
    }

    @Test
    public void aVimVisualSelectionTakesInItsLastCharacter() {
        tearDown();
        h = EditorHarness.create().vim();
        h.value("foo bar foo").cursor(0, 0);
        // v l: the selection is just f, still inside foo.
        h.keys("vl");
        h.wordHighlight();
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
        // v 3 l: the selection reaches the space after foo -- more than one
        // word, so nothing. (A fresh window: a second v would leave visual.)
        tearDown();
        h = EditorHarness.create().vim();
        h.value("foo bar foo").cursor(0, 0);
        h.keys("v3l");
        h.wordHighlight();
        assertEquals("", h.wordHighlightMatches(0));
    }

    @Test
    public void turningASelectionRectangularClearsThem() {
        text("foo bar foo");
        h.cursor(0, 0).wordHighlight();
        // The endpoints do not move when the shape changes, so the shape
        // itself must be observed.
        h.editor().setColumnSelection(true);
        h.editor().wordHighlightObserve();
        assertEquals("", h.wordHighlightMatches(0));
    }

    @Test
    public void anEditsOwnCaretUpdateIsNotNavigation() throws Exception {
        text("foo bar foo");
        h.cursor(0, 0).wordHighlight();
        // Select the f and delete it: the follower hears the text change
        // while the mark is still set, and the delete then moves the caret
        // and drops the mark. None of that is navigation: nothing may
        // schedule for the oo left behind.
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            h.editor().setMark(0, 0);
            h.cursor(0, 1);
            h.editor().deleteRegion();
            h.editor().wordHighlightObserve();
            assertEquals("", h.wordHighlightMatches(0));
            assertFalse(h.editor().wordHighlightPending());
        });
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
        // :nohlsearch hides the search's spans and marks; the word's stay.
        h.keys(":nohlsearch<CR>");
        assertEquals("", h.searchMatches(0));
        assertEquals("0-3 8-11", h.wordHighlightMatches(0));
        final List<Mark> after = ScrollMarks.build(h.editor()).marks;
        assertFalse(after.stream().anyMatch(m -> m.kind() == Kind.SEARCH));
        assertTrue(after.stream().anyMatch(m -> m.kind() == Kind.WORD));
        // n still walks the search, not the word: from the start of line 0
        // the next bar is the one on this line.
        h.cursor(0, 0);
        h.keys("n");
        assertEquals(0, h.editor().getDot().lineNumber());
        assertEquals(4, h.editor().getDot().getOffset());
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
