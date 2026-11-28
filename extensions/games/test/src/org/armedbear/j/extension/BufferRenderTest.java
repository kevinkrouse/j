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
    }

    @AfterEach
    public void tearDown() {
        killGameBuffers();
        h.close();
    }

    // The harness's close() only drops its own buffer; the game buffer the
    // command made would otherwise outlive the test and its caret.
    private static void killGameBuffers() {
        java.util.List<Buffer> doomed = new java.util.ArrayList<>();
        for (Buffer b : Editor.getBufferList()) {
            if (b.getClass().getSimpleName().equals("SudokuBuffer")) {
                doomed.add(b);
            }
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
        h.showBuffer(buf);
        int[] start = firstEmptyCell(buf);
        cursorRow = start[0];
        cursorCol = start[1];
        return buf;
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
        assertEquals(14, lines.length, "title + 13 board lines");
        assertEquals("Sudoku easy", lines[0]);
        assertTrue(lines[1].startsWith("\u250c\u2500\u2500\u2500"), "box-drawing top");
        assertEquals(25, lines[2].length(), "a cell row is 25 columns");
    }

    @Test
    public void theCaretSitsOnTheCursorCell() {
        Buffer buf = openGame(null);
        // The cursor starts on the first blank cell.
        h.assertCursorAt(caretLine(cursorRow), caretCol(cursorCol));
        assertEquals("Sudoku easy - 0 moves", h.status());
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

    /** Where the caret sits for the game cursor at (row, col). */
    private static int caretLine(int row) {
        return 2 + 4 * (row / 3) + row % 3;
    }

    private static int caretCol(int col) {
        return 2 + 2 * col + 2 * (col / 3);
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
        String[] lines = textOf(buf).split("\n", -1);
        for (int r = 0; r < 9; r++) {
            String line = lines[2 + 4 * (r / 3) + r % 3];
            for (int c = 0; c < 9; c++) {
                if (line.charAt(2 + 2 * c + 2 * (c / 3)) == '\u00b7') {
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
        String[] after = textOf(buf).split("\n", -1);
        assertEquals('5', after[caretLine(cell[0])].charAt(caretCol(cell[1])), "the digit is on the board");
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
        assertTrue(h.status().endsWith("notes"), "the status says note mode is on");
        h.keys("5");
        String[] after = textOf(buf).split("\n", -1);
        // A lone mark shows as its digit in the cell; the status line
        // reads out the cursor cell's full set.
        assertEquals('5', after[caretLine(cell[0])].charAt(caretCol(cell[1])), "the mark is drawn");
        assertEquals("Sudoku easy - 0 moves - notes [5]", h.status(), "a note is not a move");
        h.keys("7");
        assertEquals(
            '?',
            textOf(buf).split("\n", -1)[caretLine(cell[0])].charAt(caretCol(cell[1])),
            "two marks collapse to ?");
        assertEquals("Sudoku easy - 0 moves - notes [5 7]", h.status(), "the status shows both");
        h.keys("N");
        assertFalse(h.status().endsWith("notes"), "note mode is off again");
        h.keys("0");
        String[] cleared = textOf(buf).split("\n", -1);
        assertEquals('\u00b7', cleared[caretLine(cell[0])].charAt(caretCol(cell[1])), "erase cleared the marks");
    }

    @Test
    public void nStartsAFreshGame() {
        Buffer buf = openGame(null);
        int[] cell = firstEmptyCell(buf);
        moveTo(cell[0], cell[1]);
        h.keys("5");
        h.keys("n");
        assertEquals("Sudoku easy - 0 moves", h.status(), "the move count resets");
    }

    @Test
    public void theDifficultyArgumentNamesTheGame() {
        Buffer buf = openGame("hard");
        assertTrue(textOf(buf).startsWith("Sudoku hard"), "the title carries the difficulty");
        assertEquals("Sudoku hard - 0 moves", h.status());
    }

    @Test
    public void theFormatterColorsTheBoardAndTheBufferAsksForABlockCaret() {
        Buffer buf = openGame(null);
        Formatter formatter = buf.getFormatter();
        assertEquals("SudokuMode", formatter.getFormatTable().getModeName());
        // A cell row formats into more than one run: borders and digits differ.
        Line row = lineAt(buf, 2);
        LineSegmentList segments = formatter.formatLine(row);
        assertTrue(segments.size() > 1, "a cell row has several styled runs");
        // The cursor cell (centre, cell 40: line 7, column 12) is marked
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
