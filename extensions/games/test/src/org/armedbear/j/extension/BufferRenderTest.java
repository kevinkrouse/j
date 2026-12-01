/*
 * BufferRenderTest.java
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
 * The Sudoku buffer end to end: the :sudoku command opens a read-only
 * buffer holding the board as text, the caret sits on the cursor cell, and
 * keys driven through the mode keymap play the game. This is the seam the
 * pure tests cannot reach -- the gen-class Buffer subclass, setText, the
 * formatter, and the keymap actually dispatching.
 */
public class BufferRenderTest {
    private EditorHarness h;

    @BeforeEach
    public void setUp() {
        // Load once and leave it loaded: ModeList outlives
        // Extensions.shutdown, so a second loadFrom would log
        // "Sudoku is taken".
        if (!Extensions.loadedNames().contains("games")) {
            Path dir = Paths.get("build", "lib", "extensions", "games").toAbsolutePath();
            assertTrue(java.nio.file.Files.isDirectory(dir), "run `bb extensions` first: " + dir);
            Extensions.loadFrom(dir, Collections.<String>emptySet());
        }
        h = EditorHarness.create("scratch\n");
        // The save file lives in the scratch home and outlives a test;
        // each one starts with no game in progress.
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
        return Directories.getStateDirectory().toPath().resolve("games/sudoku/game.edn");
    }

    private static java.nio.file.Path bestFile() {
        return Directories.getStateDirectory().toPath().resolve("games/sudoku/best.edn");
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

    // The harness's close() only drops its own buffer; the game buffer the
    // command made would otherwise outlive the test and its caret. The
    // editor must not be left showing a buffer that is no longer in the
    // list: the next makeNext would assert on it.
    private void killGameBuffers() {
        java.util.List<Buffer> doomed = new java.util.ArrayList<>();
        for (Buffer b : Editor.getBufferList()) {
            if (b.getClass().getSimpleName().equals("SudokuBuffer")) {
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
            if (b.getClass().getSimpleName().equals("SudokuBuffer")) {
                return b;
            }
        }
        return null;
    }

    /** Runs :sudoku and shows the buffer, as activating it would but for the frame. */
    private Buffer openGame(String argument) {
        Command sudoku = CommandTable.getCommand("sudoku");
        assertNotNull(sudoku);
        sudoku.run(h.editor(), argument);
        Buffer buf = gameBuffer();
        assertNotNull(buf, "the command made a SudokuBuffer");
        // The progress prompt is a dialog; tests answer it directly.
        // openGame says yes; a test that wants no re-stubs after.
        stubProgressPrompt(buf, (e, q) -> true);
        h.showBuffer(buf);
        int[] start = firstEmptyCell(buf);
        cursorRow = start[0];
        cursorCol = start[1];
        return buf;
    }

    /** The status line without its trailing clock (and best-time note):
     *  the clock ticks, so tests match the part that does not move. */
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

    @Test
    public void theCommandOpensAReadOnlyBoard() {
        Buffer buf = openGame(null);
        assertEquals("Sudoku", buf.getMode().getDisplayName());
        assertTrue(buf.isReadOnly(), "the board is read-only");
        String[] lines = textOf(buf).split("\n", -1);
        assertEquals(32, lines.length, "title + 31 board lines");
        assertEquals("Sudoku easy", lines[0]);
        assertTrue(lines[1].startsWith("\u250c\u2500\u2500"), "box-drawing top");
        assertEquals(37, lines[2].length(), "a cell row is 37 columns");
    }

    @Test
    public void theCaretSitsOnTheCursorCell() {
        Buffer buf = openGame(null);
        // The cursor starts on the first blank cell.
        h.assertCursorAt(caretLine(cursorRow), caretCol(cursorCol));
        assertEquals("Sudoku easy - 0 moves", statusNoClock());
    }

    @Test
    public void aStrayLetterCannotWriteToTheBoard() {
        Buffer buf = openGame(null);
        String before = textOf(buf);
        h.keys("x");
        assertEquals(before, textOf(buf), "an unmapped key is dropped by the read-only guard");
    }

    // The game's cursor, mirrored so moveTo knows which keys to press.
    private int cursorRow = 4;
    private int cursorCol = 4;

    /** Where the caret sits for the game cursor at (row, col): the
     *  center of the cell's 3x3 mini-grid. */
    private static int caretLine(int row) {
        return 3 + 10 * (row / 3) + 3 * (row % 3);
    }

    private static int caretCol(int col) {
        return 2 + 12 * (col / 3) + 4 * (col % 3);
    }

    /** The nine characters of cell (r, c)'s mini-grid, row-major. */
    private static String cellBlock(Buffer buf, int r, int c) {
        String[] lines = textOf(buf).split("\n", -1);
        int line = caretLine(r);
        int col = caretCol(c);
        StringBuilder sb = new StringBuilder();
        for (int dl = -1; dl <= 1; dl++) {
            sb.append(lines[line + dl], col - 1, col + 2);
        }
        return sb.toString();
    }

    /** Whether cell (r, c) holds no digit and no marks. */
    private static boolean cellIsEmpty(Buffer buf, int r, int c) {
        return cellBlock(buf, r, c).equals("\u00b7\u00b7\u00b7\u00b7\u00b7\u00b7\u00b7\u00b7\u00b7");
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

    /** The first empty cell on the board, read off the rendered text. */
    private static int[] firstEmptyCell(Buffer buf) {
        for (int r = 0; r < 9; r++) {
            for (int c = 0; c < 9; c++) {
                if (cellIsEmpty(buf, r, c)) {
                    return new int[] { r, c };
                }
            }
        }
        throw new AssertionError("no empty cell on a fresh board");
    }

    @Test
    public void digitsEnterAndEraseAtTheCursor() {
        Buffer buf = openGame(null);
        int[] cell = firstEmptyCell(buf);
        moveTo(cell[0], cell[1]);
        String before = textOf(buf);
        h.keys("5");
        assertEquals("    5    ", cellBlock(buf, cell[0], cell[1]), "the digit is on the board");
        h.keys("0");
        assertEquals(before, textOf(buf), "erase puts the blank back");
    }

    @Test
    public void movementKeysMoveTheCaretCellByCell() {
        openGame(null);
        h.assertCursorAt(caretLine(cursorRow), caretCol(cursorCol));
        // Moves wrap within the grid, so the expected cell is computed,
        // not assumed to be one step over.
        int r = cursorRow;
        int c = cursorCol;
        h.keys("l");
        c = (c + 1) % 9;
        h.assertCursorAt(caretLine(r), caretCol(c));
        h.keys("h");
        h.assertCursorAt(caretLine(r), caretCol(cursorCol));
        h.keys("j");
        r = (r + 1) % 9;
        h.assertCursorAt(caretLine(r), caretCol(cursorCol));
        h.keys("k");
        h.assertCursorAt(caretLine(cursorRow), caretCol(cursorCol));
    }

    @Test
    public void undoAndRedoWalkTheMoveHistory() {
        Buffer buf = openGame(null);
        int[] cell = firstEmptyCell(buf);
        moveTo(cell[0], cell[1]);
        String empty = textOf(buf);
        h.keys("5");
        String filled = textOf(buf);
        assertFalse(empty.equals(filled), "the digit landed");
        h.keys("u");
        assertEquals(empty, textOf(buf), "u undoes the move");
        h.keys("r");
        assertEquals(filled, textOf(buf), "r redoes it");
    }

    @Test
    public void noteModeTogglesPencilMarksInsteadOfCommitting() {
        Buffer buf = openGame(null);
        int[] cell = firstEmptyCell(buf);
        moveTo(cell[0], cell[1]);
        h.keys("N");
        assertTrue(statusNoClock().endsWith("notes"), "the status says note mode is on");
        h.keys("5");
        // A lone mark shows as its digit at the position it names --
        // 5 sits in the middle of the cell's 3x3, on dots.
        assertEquals(
            "\u00b7\u00b7\u00b7\u00b75\u00b7\u00b7\u00b7\u00b7",
            cellBlock(buf, cell[0], cell[1]),
            "the mark is drawn");
        assertEquals("Sudoku easy - 0 moves - notes [5]", statusNoClock(), "a note is not a move");
        h.keys("7");
        // Every candidate stays visible at its own position: no ? collapse.
        assertEquals(
            "\u00b7\u00b7\u00b7\u00b75\u00b77\u00b7\u00b7",
            cellBlock(buf, cell[0], cell[1]),
            "both marks are drawn");
        assertEquals("Sudoku easy - 0 moves - notes [5 7]", statusNoClock(), "the status shows both");
        h.keys("N");
        assertFalse(statusNoClock().endsWith("notes"), "note mode is off again");
        h.keys("0");
        assertTrue(cellIsEmpty(buf, cell[0], cell[1]), "erase cleared the marks");
    }

    @Test
    public void hintRevealsTheCursorCell() {
        Buffer buf = openGame(null);
        int[] cell = firstEmptyCell(buf);
        moveTo(cell[0], cell[1]);
        h.keys("H");
        String shown = cellBlock(buf, cell[0], cell[1]);
        assertTrue(shown.chars().anyMatch(ch -> ch >= '1' && ch <= '9'), "the cell now shows a digit");
        assertEquals("Sudoku easy - 1 moves", statusNoClock(), "a hint is a move");
        String filled = textOf(buf);
        h.keys("H");
        assertEquals(filled, textOf(buf), "hinting an already-revealed cell does nothing");
        assertEquals("Sudoku easy - 1 moves", statusNoClock(), "and is not another move");
    }

    @Test
    public void autoClearErasesTheSameDigitFromPeers() throws Exception {
        Buffer buf = openGame(null);
        // Three empty cells in one row: fill two with 5, a conflict.
        // An easy board has 41 empties, so some row has at least three.
        int[] a = null;
        int[] b = null;
        for (int r = 0; r < 9 && a == null; r++) {
            int[] e = emptyCellsInRow(buf, r);
            if (e.length >= 3) {
                a = new int[] { r, e[0] };
                b = new int[] { r, e[1] };
            }
        }
        assertNotNull(a, "some row has three empty cells");
        moveTo(a[0], a[1]);
        h.keys("5");
        moveTo(b[0], b[1]);
        h.keys("5");
        // The extension's classes are off the test classpath (its own
        // loader owns them), so reach the setter reflectively, through
        // the loaded class.
        buf.getClass().getMethod("setAutoClear", Boolean.class).invoke(buf, Boolean.TRUE);
        int[] c = nextEmptyCellInRow(buf, b[0], b[1] + 1);
        moveTo(c[0], c[1]);
        h.keys("5");
        assertEquals("    5    ", cellBlock(buf, c[0], c[1]), "the new digit stands");
        assertTrue(cellIsEmpty(buf, a[0], a[1]), "the first peer was erased");
        assertTrue(cellIsEmpty(buf, b[0], b[1]), "the second peer was erased");
        assertEquals("Sudoku easy - 3 moves", statusNoClock(), "auto-clear is still one move");
    }

    /** The columns of row r0's empty cells. */
    private static int[] emptyCellsInRow(Buffer buf, int r0) {
        java.util.List<Integer> cols = new java.util.ArrayList<>();
        for (int c = 0; c < 9; c++)
            if (cellIsEmpty(buf, r0, c))
                cols.add(c);
        return cols.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The first empty cell at or after column c0 in row r0. */
    private static int[] nextEmptyCellInRow(Buffer buf, int r0, int c0) {
        for (int c : emptyCellsInRow(buf, r0))
            if (c >= c0)
                return new int[] { r0, c };
        throw new AssertionError("no empty cell left in row " + r0);
    }

    @Test
    public void aMoveSavesTheGameAndTheNextCommandResumesIt() {
        Buffer buf = openGame(null);
        int[] cell = firstEmptyCell(buf);
        moveTo(cell[0], cell[1]);
        h.keys("5");
        // A restart: the buffer goes away, the save file does not.
        killGameBuffers();
        Buffer resumed = openGame(null);
        assertEquals("    5    ", cellBlock(resumed, cell[0], cell[1]), "the saved digit is back");
        assertEquals("Sudoku easy - 1 moves", statusNoClock(), "with its move count");
        // The saved cursor comes back too: it sat on the cell just played.
        cursorRow = cell[0];
        cursorCol = cell[1];
        h.assertCursorAt(caretLine(cell[0]), caretCol(cell[1]));
    }

    @Test
    public void aCorruptSaveFileStartsAFreshGame() throws Exception {
        java.nio.file.Files.createDirectories(saveFile().getParent());
        // Unterminated: the reader itself throws, not just the validator.
        java.nio.file.Files.writeString(saveFile(), "{:version 1 :game {[");
        openGame(null);
        assertEquals("Sudoku easy - 0 moves", statusNoClock(), "the junk save is ignored");
        assertFalse(java.nio.file.Files.exists(saveFile()), "the fresh game's save replaced the junk");
    }

    @Test
    public void aDifficultyArgumentWithProgressAsksFirst() {
        Buffer buf = openGame(null);
        int[] cell = firstEmptyCell(buf);
        moveTo(cell[0], cell[1]);
        h.keys("5");
        stubProgressPrompt(buf, (e, q) -> false);
        CommandTable.getCommand("sudoku").run(h.editor(), "hard");
        assertEquals("Sudoku easy - 1 moves", statusNoClock(), "declining keeps the easy game");
        stubProgressPrompt(buf, (e, q) -> true);
        CommandTable.getCommand("sudoku").run(h.editor(), "hard");
        assertEquals("Sudoku hard - 0 moves", statusNoClock(), "accepting deals a hard board");
    }

    @Test
    public void startingANewGameWithProgressAsksFirst() {
        Buffer buf = openGame(null);
        int[] cell = firstEmptyCell(buf);
        moveTo(cell[0], cell[1]);
        h.keys("5");
        stubProgressPrompt(buf, (e, q) -> false);
        h.keys("n");
        assertEquals("    5    ", cellBlock(buf, cell[0], cell[1]), "declining keeps the board");
        assertEquals("Sudoku easy - 1 moves", statusNoClock());
        stubProgressPrompt(buf, (e, q) -> true);
        h.keys("n");
        assertEquals("Sudoku easy - 0 moves", statusNoClock(), "accepting starts fresh");
    }

    @Test
    public void solvingTheBoardRecordsABestTime() {
        Buffer buf = openGame(null);
        // Hint every cell: givens and already-correct cells are no-ops,
        // and every empty one takes its solution digit, so the sweep
        // finishes the board.
        for (int r = 0; r < 9; r++) {
            for (int c = 0; c < 9; c++) {
                moveTo(r, c);
                h.keys("H");
            }
        }
        assertTrue(h.status().contains("solved!"), "the board is solved");
        assertTrue(h.status().contains("new best!"), "the first finish is a new best");
        assertTrue(java.nio.file.Files.exists(bestFile()), "the best time is on file");
        // The save file is gone: a solved game is nothing to resume.
        assertFalse(java.nio.file.Files.exists(saveFile()));
    }

    @Test
    public void theClockRunsWhileTheGameIsOpen() {
        openGame(null);
        // The status ends in the clock; a fresh game reads zero or a
        // second in, depending on when the ticker last fired.
        assertTrue(h.status().matches(".* - \\d+:\\d{2}$"), "the status carries a clock: " + h.status());
    }

    @Test
    public void nStartsAFreshGame() {
        Buffer buf = openGame(null);
        int[] cell = firstEmptyCell(buf);
        moveTo(cell[0], cell[1]);
        h.keys("5");
        h.keys("n");
        assertEquals("Sudoku easy - 0 moves", statusNoClock(), "the move count resets");
    }

    @Test
    public void aNewGameLeavesNoteMode() {
        openGame(null);
        h.keys("N");
        assertTrue(statusNoClock().endsWith("notes"), "note mode is on");
        h.keys("n");
        assertFalse(statusNoClock().endsWith("notes"), "the fresh board is played with digits");
        h.keys("N");
        assertTrue(statusNoClock().endsWith("notes"), "and note mode can be entered again");
    }

    @Test
    public void theDifficultyArgumentNamesTheGame() {
        Buffer buf = openGame("hard");
        assertTrue(textOf(buf).startsWith("Sudoku hard"), "the title carries the difficulty");
        assertEquals("Sudoku hard - 0 moves", statusNoClock());
    }

    @Test
    public void theFormatterColorsTheBoardAndTheBufferAsksForABlockCaret() {
        Buffer buf = openGame(null);
        Formatter formatter = buf.getFormatter();
        assertEquals("SudokuMode", formatter.getFormatTable().getModeName());
        // A cell row formats into more than one run: borders and digits differ.
        Line row = lineAt(buf, 3);
        LineSegmentList segments = formatter.formatLine(row);
        assertTrue(segments.size() > 1, "a cell row has several styled runs");
        // The cursor cell (cell 40: line 16, column 18) is marked
        // :cursor in the render map; the block caret, not a format
        // background, is what shows it.
        assertEquals(InputHandler.CaretShape.BLOCK, buf.getCaretShape(), "the buffer forces a block caret");
    }

    @Test
    public void helpOpensATransientPopup() {
        openGame(null);
        Command help = CommandTable.getCommand("sudokuHelp");
        assertNotNull(help);
        help.run(h.editor(), null);
        TransientPopup popup = TransientPopup.getOpen();
        assertNotNull(popup, "the help popup is open");
        assertEquals("Sudoku", popup.getTransient().title());
        popup.close(true);
        assertEquals(null, TransientPopup.getOpen(), "and closes again");
    }

    private static Line lineAt(Buffer b, int n) {
        Line line = b.getFirstLine();
        for (int i = 0; i < n && line != null; i++) {
            line = line.next();
        }
        return line;
    }
}
