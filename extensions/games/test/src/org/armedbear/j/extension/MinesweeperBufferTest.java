/*
 * MinesweeperBufferTest.java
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
 * along with this program; if not, write the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */

package org.armedbear.j.extension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.armedbear.j.Buffer;
import org.armedbear.j.Command;
import org.armedbear.j.CommandTable;
import org.armedbear.j.Directories;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Formatter;
import org.armedbear.j.InputHandler;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.extension.Extensions;
import org.armedbear.j.transients.TransientPopup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The Minesweeper buffer end to end: the :minesweeper command opens a
 * read-only board, keys driven through the mode keymap play it, a loss
 * ends the game without recording a best time, and a win records one.
 * The mines are read off the buffer's own game map (reflectively -- the
 * extension's Clojure classes are off the test classpath), so the win
 * and loss paths are driven for sure, not by luck.
 */
public class MinesweeperBufferTest {
    private EditorHarness h;

    @BeforeEach
    public void setUp() {
        // Load once and leave it loaded: ModeList outlives
        // Extensions.shutdown, so a second loadFrom would log "taken".
        if (!Extensions.loadedNames().contains("games")) {
            Path dir = Paths.get("build", "lib", "extensions", "games").toAbsolutePath();
            assertTrue(java.nio.file.Files.isDirectory(dir), "run `bb extensions` first: " + dir);
            Extensions.loadFrom(dir, Collections.<String>emptySet());
        }
        h = EditorHarness.create("scratch\n");
        deleteSaveFile();
    }

    @AfterEach
    public void tearDown() {
        Buffer buf = gameBuffer();
        if (buf != null) {
            stubProgressPrompt(buf, null);
        }
        killGameBuffers();
        deleteSaveFile();
        h.close();
    }

    private static java.nio.file.Path saveFile() {
        return Directories.getStateDirectory().toPath().resolve("games/minesweeper/game.edn");
    }

    private static java.nio.file.Path bestFile() {
        return Directories.getStateDirectory().toPath().resolve("games/minesweeper/best.edn");
    }

    private static void deleteSaveFile() {
        try {
            java.nio.file.Files.deleteIfExists(saveFile());
            java.nio.file.Files.deleteIfExists(bestFile());
        }
        catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Answers the progress prompt without a dialog: the extension's
     * confirm hook is a static BiPredicate, reached reflectively since
     * the extension's classes are off the test classpath.
     */
    private static void stubProgressPrompt(Buffer buf, java.util.function.BiPredicate<Object, Object> answer) {
        try {
            buf.getClass().getMethod("setConfirmProgress", java.util.function.BiPredicate.class).invoke(null, answer);
        }
        catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean isGameBuffer(Buffer b) {
        String name = b.getClass().getSimpleName();
        return name.equals("MinesweeperBuffer") || name.equals("SudokuBuffer");
    }

    private void killGameBuffers() {
        List<Buffer> doomed = new java.util.ArrayList<>();
        for (Buffer b : Editor.getBufferList()) {
            if (isGameBuffer(b)) {
                doomed.add(b);
            }
        }
        if (doomed.contains(h.editor().getBuffer())) {
            h.showBuffer(h.buffer());
        }
        for (Buffer b : doomed) {
            Editor.getBufferList().remove(b);
        }
    }

    private static Buffer gameBuffer() {
        for (Buffer b : Editor.getBufferList()) {
            if (b.getClass().getSimpleName().equals("MinesweeperBuffer")) {
                return b;
            }
        }
        return null;
    }

    /** Runs :minesweeper and shows the buffer. */
    private Buffer openGame(String argument) {
        Command cmd = CommandTable.getCommand("minesweeper");
        assertNotNull(cmd);
        cmd.run(h.editor(), argument);
        Buffer buf = gameBuffer();
        assertNotNull(buf, "the command made a MinesweeperBuffer");
        stubProgressPrompt(buf, (e, q) -> true);
        h.showBuffer(buf);
        return buf;
    }

    /** The status line without its trailing clock (and best-time note). */
    private String statusNoClock() {
        return h.status().replaceFirst(" - \\d+:\\d{2}( - (new best!|best \\d+:\\d{2}))?$", "");
    }

    private static String textOf(Buffer b) {
        StringBuilder sb = new StringBuilder();
        for (Line line = b.getFirstLine(); line != null; line = line.next()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line.getText());
        }
        return sb.toString();
    }

    // ---- the game map, read reflectively off the buffer ----
    // The extension's Clojure classes are off the test classpath, but
    // its maps are java.util.Map and its vectors java.util.List, so the
    // board is readable with plain reflection: keyword keys match on
    // their printed name.

    private static Object get(Map<?, ?> map, String key) {
        for (Map.Entry<?, ?> e : map.entrySet()) {
            if (String.valueOf(e.getKey()).equals(":" + key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static Map<?, ?> gameMap(Buffer buf) {
        try {
            return (Map<?, ?>) buf.getClass().getMethod("game").invoke(buf);
        }
        catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<?> boardOf(Buffer buf) {
        return (List<?>) get(gameMap(buf), "board");
    }

    private static boolean isMine(Buffer buf, int i) {
        return Boolean.TRUE.equals(get((Map<?, ?>) boardOf(buf).get(i), "mine?"));
    }

    // The game's cursor, mirrored so moveTo knows which keys to press.
    // A beginner game starts at the centre, cell 40.
    private int cursorRow = 4;
    private int cursorCol = 4;

    private static int caretLine(int row) {
        return 1 + row;
    }

    private static int caretCol(int col) {
        return 2 + 2 * col;
    }

    /** Presses the movement keys that take the game cursor to (r, c). */
    private void moveTo(int r, int c) {
        while (cursorRow < r) {
            h.keys("j");
            cursorRow++;
        }
        while (cursorRow > r) {
            h.keys("k");
            cursorRow--;
        }
        while (cursorCol < c) {
            h.keys("l");
            cursorCol++;
        }
        while (cursorCol > c) {
            h.keys("h");
            cursorCol--;
        }
    }

    private void revealAt(int r, int c) {
        moveTo(r, c);
        h.keys("<Space>");
    }

    private static char cellAt(Buffer buf, int r, int c) {
        return textOf(buf).split("\n", -1)[caretLine(r)].charAt(caretCol(c));
    }

    private static int countHidden(Buffer buf) {
        int n = 0;
        String text = textOf(buf);
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\u25a0') {
                n++;
            }
        }
        return n;
    }

    @Test
    public void theCommandOpensAReadOnlyBoard() {
        Buffer buf = openGame(null);
        assertEquals("Minesweeper", buf.getMode().getDisplayName());
        assertTrue(buf.isReadOnly(), "the board is read-only");
        String[] lines = textOf(buf).split("\n", -1);
        assertEquals(11, lines.length, "frame + 9 rows + frame");
        assertEquals(21, lines[0].length(), "a beginner frame is 21 columns");
        assertTrue(lines[0].startsWith("\u256d"), "rounded top-left corner");
        assertEquals("Minesweeper beginner - 10 flags", statusNoClock());
    }

    @Test
    public void theCaretSitsOnTheCursorCell() {
        openGame(null);
        h.assertCursorAt(caretLine(4), caretCol(4));
    }

    @Test
    public void aStrayLetterCannotWriteToTheBoard() {
        Buffer buf = openGame(null);
        String before = textOf(buf);
        h.keys("x");
        assertEquals(before, textOf(buf), "an unmapped key is dropped by the read-only guard");
    }

    @Test
    public void movementKeysMoveTheCaretCellByCell() {
        openGame(null);
        h.keys("l");
        cursorCol++;
        h.assertCursorAt(caretLine(cursorRow), caretCol(cursorCol));
        h.keys("h");
        cursorCol--;
        h.assertCursorAt(caretLine(cursorRow), caretCol(cursorCol));
        h.keys("j");
        cursorRow++;
        h.assertCursorAt(caretLine(cursorRow), caretCol(cursorCol));
    }

    @Test
    public void movementClampsAtTheEdges() {
        openGame(null);
        for (int i = 0; i < 20; i++) {
            h.keys("k");
        }
        cursorRow = 0;
        h.assertCursorAt(caretLine(0), caretCol(4));
        for (int i = 0; i < 20; i++) {
            h.keys("h");
        }
        cursorCol = 0;
        h.assertCursorAt(caretLine(0), caretCol(0));
    }

    @Test
    public void theFirstRevealNeverLosesAndOpensARegion() {
        Buffer buf = openGame(null);
        h.keys("<Space>");
        assertEquals("Minesweeper beginner - 10 flags", statusNoClock(), "no boom on the first reveal");
        char center = cellAt(buf, 4, 4);
        assertTrue(center != '\u25a0', "the clicked cell opened");
        assertTrue(countHidden(buf) < 81, "the reveal opened cells");
    }

    @Test
    public void flagsToggleAndCountDown() {
        Buffer buf = openGame(null);
        h.keys("f");
        assertEquals('F', cellAt(buf, 4, 4), "the cursor cell shows the flag");
        assertEquals("Minesweeper beginner - 9 flags", statusNoClock());
        h.keys("f");
        assertEquals('\u25a0', cellAt(buf, 4, 4), "the flag is off again");
        assertEquals("Minesweeper beginner - 10 flags", statusNoClock());
    }

    @Test
    public void aFlaggedCellRefusesToReveal() {
        Buffer buf = openGame(null);
        h.keys("f");
        h.keys("<Space>");
        assertEquals('F', cellAt(buf, 4, 4), "a flag is the player's claim, not a hint");
    }

    @Test
    public void steppingOnAMineEndsTheGameAndRecordsNothing() {
        Buffer buf = openGame(null);
        h.keys("<Space>"); // place the mines safely first
        int mine = -1;
        for (int i = 0; i < 81 && mine < 0; i++) {
            if (isMine(buf, i)) {
                mine = i;
            }
        }
        assertTrue(mine >= 0, "a beginner board has mines");
        revealAt(mine / 9, mine % 9);
        assertTrue(statusNoClock().endsWith(" - boom!"), "the status says boom: " + h.status());
        assertEquals('*', cellAt(buf, mine / 9, mine % 9), "the mine you stepped on shows");
        assertFalse(java.nio.file.Files.exists(bestFile()), "a loss records no best time");
        assertFalse(java.nio.file.Files.exists(saveFile()), "a dead game is nothing to resume");
        String dead = textOf(buf);
        h.keys("<Space>");
        assertEquals(dead, textOf(buf), "a dead board reveals nothing more");
    }

    @Test
    public void clearingTheBoardRecordsABestTime() {
        Buffer buf = openGame(null);
        h.keys("<Space>");
        for (int i = 0; i < 81; i++) {
            if (!isMine(buf, i)) {
                revealAt(i / 9, i % 9);
            }
        }
        assertTrue(statusNoClock().endsWith(" - cleared!"), "the board is cleared: " + h.status());
        assertTrue(h.status().contains("new best!"), "the first finish is a new best");
        assertTrue(java.nio.file.Files.exists(bestFile()), "the best time is on file");
        assertFalse(java.nio.file.Files.exists(saveFile()), "a cleared game is nothing to resume");
    }

    @Test
    public void aMoveSavesTheGameAndTheNextCommandResumesIt() {
        Buffer buf = openGame(null);
        h.keys("<Space>");
        String board = textOf(buf);
        killGameBuffers();
        Buffer resumed = openGame(null);
        assertEquals(board, textOf(resumed), "the saved board is back");
        assertEquals("Minesweeper beginner - 10 flags", statusNoClock());
        // The saved cursor comes back too: it sat on the cell just opened.
        h.assertCursorAt(caretLine(4), caretCol(4));
    }

    @Test
    public void aCorruptSaveFileStartsAFreshGame() throws Exception {
        java.nio.file.Files.createDirectories(saveFile().getParent());
        java.nio.file.Files.writeString(saveFile(), "{:version 1 :game {[");
        openGame(null);
        assertEquals("Minesweeper beginner - 10 flags", statusNoClock(), "the junk save is ignored");
        assertEquals(81, countHidden(gameBuffer()), "a fresh board is all hidden");
    }

    @Test
    public void aDifficultyArgumentWithProgressAsksFirst() {
        Buffer buf = openGame(null);
        h.keys("<Space>");
        stubProgressPrompt(buf, (e, q) -> false);
        CommandTable.getCommand("minesweeper").run(h.editor(), "expert");
        assertEquals("Minesweeper beginner - 10 flags", statusNoClock(), "declining keeps the beginner game");
        stubProgressPrompt(buf, (e, q) -> true);
        CommandTable.getCommand("minesweeper").run(h.editor(), "expert");
        assertEquals("Minesweeper expert - 99 flags", statusNoClock(), "accepting deals an expert board");
        assertEquals(18, textOf(buf).split("\n", -1).length, "expert is 16 rows plus the frame");
    }

    @Test
    public void startingANewGameWithProgressAsksFirst() {
        Buffer buf = openGame(null);
        h.keys("<Space>");
        stubProgressPrompt(buf, (e, q) -> false);
        h.keys("n");
        assertTrue(countHidden(buf) < 81, "declining keeps the board");
        stubProgressPrompt(buf, (e, q) -> true);
        h.keys("n");
        assertEquals(81, countHidden(buf), "accepting starts fresh");
    }

    @Test
    public void theClockStartsOnTheFirstReveal() throws Exception {
        openGame(null);
        // A board nobody has opened is not timed: the clock never
        // starts, so two seconds after opening it still reads zero.
        Thread.sleep(2100);
        assertTrue(h.status().endsWith(" - 0:00"), "no clock before the first move: " + h.status());
        h.keys("<Space>");
        // The reveal starts the clock; the ticker repaints once a second.
        String status = h.status();
        for (int i = 0; i < 40 && status.endsWith(" - 0:00"); i++) {
            Thread.sleep(100);
            status = h.status();
        }
        assertFalse(status.endsWith(" - 0:00"), "the clock runs after the first reveal: " + status);
    }

    @Test
    public void theFormatterColorsTheBoardAndTheBufferAsksForABlockCaret() {
        Buffer buf = openGame(null);
        h.keys("f"); // a flag is a styled run whatever the board holds
        Formatter formatter = buf.getFormatter();
        assertEquals("MinesweeperMode", formatter.getFormatTable().getModeName());
        Line frame = lineAt(buf, 0);
        assertEquals(1, formatter.formatLine(frame).size(), "the frame is one plain run");
        Line row = lineAt(buf, caretLine(4));
        LineSegmentList segments = formatter.formatLine(row);
        assertTrue(segments.size() > 1, "the flagged row has styled runs");
        assertEquals(InputHandler.CaretShape.BLOCK, buf.getCaretShape(), "the buffer forces a block caret");
    }

    @Test
    public void helpOpensATransientPopup() {
        openGame(null);
        Command help = CommandTable.getCommand("minesweeperHelp");
        assertNotNull(help);
        help.run(h.editor(), null);
        TransientPopup popup = TransientPopup.getOpen();
        assertNotNull(popup, "the help popup is open");
        assertEquals("Minesweeper", popup.getTransient().title());
        popup.close(true);
        assertEquals(null, TransientPopup.getOpen(), "and closes again");
    }

    @Test
    public void bothGamesCoexistAndRouteTheirKeys() {
        Buffer ms = openGame(null);
        Command sudoku = CommandTable.getCommand("sudoku");
        assertNotNull(sudoku);
        sudoku.run(h.editor(), null);
        Buffer sudokuBuf = null;
        for (Buffer b : Editor.getBufferList()) {
            if (b.getClass().getSimpleName().equals("SudokuBuffer")) {
                sudokuBuf = b;
            }
        }
        assertNotNull(sudokuBuf, "both game buffers are listed");
        // Keys go to the buffer on screen: minesweeper moves, sudoku does
        // not, and the other way round.
        h.showBuffer(ms);
        String msBefore = textOf(ms);
        String sudokuBefore = textOf(sudokuBuf);
        h.keys("f");
        assertFalse(msBefore.equals(textOf(ms)), "the flag landed on minesweeper");
        assertEquals(sudokuBefore, textOf(sudokuBuf), "sudoku was untouched");
        h.showBuffer(sudokuBuf);
        String msNow = textOf(ms);
        h.keys("5");
        assertFalse(sudokuBefore.equals(textOf(sudokuBuf)), "the digit landed on sudoku");
        assertEquals(msNow, textOf(ms), "minesweeper was untouched");
    }

    private static Line lineAt(Buffer b, int n) {
        Line line = b.getFirstLine();
        for (int i = 0; i < n && line != null; i++) {
            line = line.next();
        }
        return line;
    }
}
