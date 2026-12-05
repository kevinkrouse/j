/*
 * WordHighlighter.java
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

import java.util.List;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Every whole-word occurrence of the word a window's caret rests on, painted
 * behind the text and marked in its scroll bar once the caret has been still
 * a moment. Not a search: it never becomes the last one, so n and N stay
 * wherever they were. An edit cancels and clears until the caret moves
 * again; moving within the highlighted word, or onto another occurrence of
 * it, asks nothing again.
 */
final class WordHighlighter {
    // VS Code delays 50 ms; a touch longer keeps fast caret motion from painting at all.
    private static final int DEBOUNCE_MILLIS = 100;

    private final Editor editor;
    private Timer timer;

    // Published now; word null for nothing.
    private Buffer buffer;
    private Line firstLine;
    private Mode mode;
    private String word;
    private Search search;
    private int modCount;
    // Not always the published one, when a clear lands after a buffer switch.
    private Buffer followed;

    // By value: motion mutates the caret and mark in place, so they are never held.
    private record Seen(
            Buffer buffer, Line firstLine, Mode mode,
            Line dotLine, int dotOffset, Line markLine, int markOffset,
            boolean column, int modCount, boolean enabled) {}

    private static final Seen NOTHING =
            new Seen(null, null, null, null, -1, null, -1, false, -1, false);
    private Seen seen = NOTHING;

    // So a cancellation queued by an edit on another thread cannot stop newer work.
    private long generation;
    // The buffer's revision when the timer was armed: an edit since means the
    // word may be gone before the timer fires.
    private int scheduledModCount;

    WordHighlighter(Editor editor) {
        this.editor = editor;
    }

    /** The caret, buffer, mode or preference may have changed: called on the EDT. */
    void onCommand() {
        final Seen was = seen;
        final Seen now = snapshot();
        seen = now;
        if (!now.enabled || now.dotLine == null) {
            clear();
            return;
        }
        if (now.buffer == was.buffer && now.modCount != was.modCount) {
            // An edit, here or in another window: clear and wait for the
            // caret to move.
            clear();
            return;
        }
        if (now.equals(was))
            return;
        if (now.buffer != was.buffer || now.firstLine != was.firstLine) {
            clear();
            schedule();
            return;
        }
        // Within the highlighted word, or onto another occurrence: keep, ask
        // nothing. Only while the mode still delimits words the same way.
        if (word != null && mode == now.mode && word.equals(wordAt()))
            return;
        clear();
        schedule();
    }

    private Seen snapshot() {
        final Buffer buffer = editor.getBuffer();
        final Position dot = editor.getDot();
        final Position mark = editor.getMark();
        return new Seen(
                buffer,
                buffer == null ? null : buffer.getFirstLine(),
                buffer == null ? null : buffer.getMode(),
                dot == null ? null : dot.getLine(),
                dot == null ? -1 : dot.getOffset(),
                mark == null ? null : mark.getLine(),
                mark == null ? -1 : mark.getOffset(),
                editor.isColumnSelection(),
                buffer == null ? -1 : buffer.getModCount(),
                buffer != null && buffer.getBooleanProperty(Property.HIGHLIGHT_WORD));
    }

    /** The published matches on a line, or null. */
    int[] matches(Line line) {
        if (word == null || search == null)
            return null;
        if (editor.getBuffer() != buffer || !buffer.getBooleanProperty(Property.HIGHLIGHT_WORD))
            return null;
        if (buffer.getModCount() != modCount || buffer.getFirstLine() != firstLine)
            return null;
        return search.matchesOnLine(mode, line);
    }

    /** The published matches for every line, for the scroll bar, or null. */
    SearchMatcher matcher() {
        if (word == null || search == null)
            return null;
        if (editor.getBuffer() != buffer || !buffer.getBooleanProperty(Property.HIGHLIGHT_WORD))
            return null;
        if (buffer.getModCount() != modCount || buffer.getFirstLine() != firstLine)
            return null;
        // The published search and mode, not the fields: a caret move can
        // clear or republish between this call and the matcher's use.
        final Search matcherSearch = search;
        final Mode matcherMode = mode;
        return new SearchMatcher(List.of(buffer, firstLine, matcherMode, word),
                line -> matcherSearch.matchesOnLine(matcherMode, line));
    }

    /** Whether the debounce is armed: for tests. */
    boolean isPending() {
        return timer != null && timer.isRunning();
    }

    /** Stops a pending computation: for tests. */
    void cancelPending() {
        if (timer != null)
            timer.stop();
    }

    /** Computes now: for tests. */
    void highlightNow() {
        onCommand();
        if (timer != null)
            timer.stop();
        // A forced look is not stale by definition.
        final Buffer buffer = editor.getBuffer();
        scheduledModCount = buffer == null ? -1 : buffer.getModCount();
        compute();
    }

    void dispose() {
        if (timer != null)
            timer.stop();
        dropFollower();
        word = null;
        search = null;
    }

    private void compute() {
        final Buffer buffer = editor.getBuffer();
        if (buffer == null || !buffer.getBooleanProperty(Property.HIGHLIGHT_WORD)) {
            clear();
            return;
        }
        final String word;
        boolean stale;
        try {
            buffer.lockRead();
        }
        catch (InterruptedException e) {
            Log.error(e);
            return;
        }
        try {
            // An edit since the timer was armed, from this window or
            // another -- including one that held this lock while the
            // timer waited for it: the word may be gone. Wait for the
            // caret to move. Publish under the same lock, so nothing can
            // edit between the check and the follower's registration.
            stale = buffer.getModCount() != scheduledModCount;
            word = stale ? null : wordAt();
            if (word != null && !word.isEmpty())
                // Literal, case sensitive, whole words, as hlsearch matches them.
                publish(buffer, word, new Search(word, false, true));
        }
        finally {
            buffer.unlockRead();
        }
        if (stale || word == null || word.isEmpty())
            clear();
        else
            editor.repaintDisplay();
    }

    private void publish(Buffer buffer, String word, Search search) {
        this.buffer = buffer;
        this.firstLine = buffer.getFirstLine();
        this.mode = buffer.getMode();
        this.word = word;
        this.search = search;
        this.modCount = buffer.getModCount();
        ++generation;
        addFollower(buffer);
    }

    private void clear() {
        // A pending computation goes even with nothing published: an edit
        // during the debounce must cancel it, not wait to be late.
        if (timer != null)
            timer.stop();
        if (word == null)
            return;
        word = null;
        search = null;
        ++generation;
        dropFollower();
        editor.repaintDisplay();
    }

    private void schedule() {
        if (timer == null) {
            timer = new Timer(DEBOUNCE_MILLIS, e -> compute());
            timer.setRepeats(false);
        }
        final Buffer buffer = editor.getBuffer();
        scheduledModCount = buffer == null ? -1 : buffer.getModCount();
        timer.restart();
    }

    /**
     * The mode's identifier at the caret, or, when the selection is inside
     * one line and one word, that word: a double-click parks the caret just
     * past the word's end, where no identifier is. Null when there is none,
     * or the selection is more than one word.
     */
    private String wordAt() {
        final Mode mode = editor.getBuffer().getMode();
        final Position dot = editor.getDot();
        if (dot == null || dot.getLine() == null)
            return null;
        final Line dotLine = dot.getLine();
        final Position mark = editor.getMark();
        if (editor.isColumnSelection())
            return null;
        if (mark != null) {
            final Line markLine = mark.getLine();
            if (markLine == null || markLine != dotLine)
                return null;
            final int begin = Math.min(dot.getOffset(), mark.getOffset());
            int end = Math.max(dot.getOffset(), mark.getOffset());
            if (begin == end)
                return identifierAt(mode, dotLine, dot.getOffset());
            // Vim's visual selection takes in the character under the
            // caret: v3l on "foo bar" reaches the space, not just foo.
            final InputHandler inputHandler = editor.getInputHandler();
            if (inputHandler != null && inputHandler.isVisualSelection())
                ++end;
            // Inside the selection's last character: the end is exclusive.
            return containedIdentifier(mode, dotLine, end - 1, begin, end);
        }
        return identifierAt(mode, dotLine, dot.getOffset());
    }

    // Some modes' getIdentifier reads past the end for a trailing character
    // (Lisp's '#'); a word cannot start there anyway.
    private static String identifierAt(Mode mode, Line line, int offset) {
        try {
            return mode.getIdentifier(line, offset);
        }
        catch (IndexOutOfBoundsException e) {
            return null;
        }
    }

    // The identifier at offset only if it holds the selection, as a double-click's does.
    private static String containedIdentifier(
            Mode mode, Line line, int offset, int begin, int end) {
        final String text = line.getText();
        final String word = identifierAt(mode, line, offset);
        if (word == null || text == null)
            return null;
        // getIdentifier scans back to the word's start without saying where
        // it is; the occurrence covering offset is the last one before it.
        final int start = text.lastIndexOf(word, offset);
        if (start < 0 || start > begin || start + word.length() < end)
            return null;
        return word;
    }

    // One instance per publication: a callback from a detached registration
    // must not cancel what replaced it.
    private Edits edits;

    private final class Edits implements Buffer.Follower {
        private final long born;

        Edits(long born) {
            this.born = born;
        }

        @Override
        public void textChanged() {
            edited(born);
        }

        @Override
        public void reloaded() {
            edited(born);
        }

        @Override
        public void vcsChecked() {}
    }

    private void edited(long born) {
        if (SwingUtilities.isEventDispatchThread()) {
            editedNow(born);
            return;
        }
        SwingUtilities.invokeLater(() -> editedNow(born));
    }

    // Only if nothing newer was published or dropped since the edit. The
    // caret and mark are still mid-edit here -- the delete has not cleared
    // the selection, a reload has not restored the caret -- so seen is left
    // at its pre-edit state: the next observation sees the modCount move
    // and waits for the caret, rather than mistaking the edit's own caret
    // and mark updates for navigation.
    private void editedNow(long born) {
        if (born != generation)
            return;
        clear();
    }

    private void addFollower(Buffer buffer) {
        dropFollower();
        edits = new Edits(generation);
        buffer.addFollower(edits);
        followed = buffer;
    }

    private void dropFollower() {
        if (followed != null) {
            followed.removeFollower(edits);
            followed = null;
            edits = null;
        }
    }
}
