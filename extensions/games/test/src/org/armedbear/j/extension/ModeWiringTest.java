/*
 * ModeWiringTest.java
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import org.armedbear.j.Command;
import org.armedbear.j.CommandTable;
import org.armedbear.j.KeyMap;
import org.armedbear.j.KeyMapping;
import org.armedbear.j.Mode;
import org.armedbear.j.ModeList;
import org.armedbear.j.extension.Extensions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The games extension's registration, end to end: the jar is loaded, its
 * commands are in the command table, and the Sudoku mode is in the mode
 * list with a keymap that binds the game's keys. Proves the gen-class
 * bridge -- ServiceLoader, registerCommand, ModeProvider -- against the
 * real extension machinery, with no display involved.
 */
public class ModeWiringTest {
    // Where `bb extensions` wrote j-games.jar and the Clojure jars beside it.
    private static Path gamesExtensionDir() {
        return Paths.get("build", "lib", "extensions", "games").toAbsolutePath();
    }

    // Load once and leave it loaded: ModeList outlives Extensions.shutdown,
    // so a second loadFrom would log "Sudoku is taken".
    private static void loadGames() {
        if (Extensions.loadedNames().contains("games")) {
            return;
        }
        Path dir = gamesExtensionDir();
        assertTrue(Files.isDirectory(dir), "run `bb extensions` first: " + dir);
        Extensions.loadFrom(dir, Collections.<String>emptySet());
    }

    @Test
    public void theExtensionLoadsAndRegistersTheSudokuCommand() {
        loadGames();
        assertTrue(Extensions.loadedNames().contains("games"), "games loaded");
        Command sudoku = CommandTable.getCommand("sudoku");
        assertNotNull(sudoku, "sudoku registered");
        assertTrue(sudoku.takesNoArgument(), "sudoku takes no argument");
        assertTrue(sudoku.takesArgument(), "sudoku takes a difficulty");
        for (String name : new String[] {
            "sudokuSetCell",
            "sudokuErase",
            "sudokuNew",
            "sudokuUndo",
            "sudokuRedo",
            "sudokuLeft",
            "sudokuRight",
            "sudokuUp",
            "sudokuDown",
            "sudokuHelp" }) {
            assertNotNull(CommandTable.getCommand(name), name + " registered");
        }
    }

    @Test
    public void theSudokuModeRegistersUnderItsName() {
        loadGames();
        Mode mode = ModeList.getInstance().getModeFromModeName("Sudoku");
        assertNotNull(mode, "Sudoku mode registered");
        assertEquals("Sudoku", mode.getDisplayName());
        // One generic class for every game's mode; the display name and
        // keymap come from the game's spec.
        assertEquals("GameMode", mode.getClass().getSimpleName());
    }

    @Test
    public void theKeyMapBindsTheGamesKeys() {
        loadGames();
        Mode mode = ModeList.getInstance().getModeFromModeName("Sudoku");
        assertNotNull(mode);
        KeyMap km = mode.getKeyMap();
        assertNotNull(km);
        for (char c : "hjkl0nur?".toCharArray()) {
            assertNotNull(km.lookup(c, 0, 0), "key " + c + " bound");
        }
        for (char d = '1'; d <= '9'; d++) {
            KeyMapping m = km.lookup(d, 0, 0);
            assertNotNull(m, "digit " + d + " bound");
            assertEquals("sudokuSetCell(\"" + d + "\")", m.getCommand(), "digit " + d + " carries its argument");
        }
        // Arrows and erase keys are bound by key code.
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_UP, 0), "Up bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_DOWN, 0), "Down bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_LEFT, 0), "Left bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_RIGHT, 0), "Right bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_SPACE, 0), "Space bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_BACK_SPACE, 0), "Backspace bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_DELETE, 0), "Delete bound");
    }

    @Test
    public void theExtensionRegistersTheMinesweeperCommands() {
        loadGames();
        Command ms = CommandTable.getCommand("minesweeper");
        assertNotNull(ms, "minesweeper registered");
        assertTrue(ms.takesNoArgument(), "minesweeper takes no argument");
        assertTrue(ms.takesArgument(), "minesweeper takes a difficulty");
        for (String name : new String[] {
            "minesweeperReveal",
            "minesweeperFlag",
            "minesweeperChord",
            "minesweeperNew",
            "minesweeperLeft",
            "minesweeperRight",
            "minesweeperUp",
            "minesweeperDown",
            "minesweeperHelp" }) {
            assertNotNull(CommandTable.getCommand(name), name + " registered");
        }
    }

    @Test
    public void theMinesweeperModeRegistersUnderItsName() {
        loadGames();
        Mode mode = ModeList.getInstance().getModeFromModeName("Minesweeper");
        assertNotNull(mode, "Minesweeper mode registered");
        assertEquals("Minesweeper", mode.getDisplayName());
        assertEquals("GameMode", mode.getClass().getSimpleName());
    }

    @Test
    public void theMinesweeperKeyMapBindsItsKeys() {
        loadGames();
        Mode mode = ModeList.getInstance().getModeFromModeName("Minesweeper");
        assertNotNull(mode);
        KeyMap km = mode.getKeyMap();
        assertNotNull(km);
        for (char c : "hjklfcn?".toCharArray()) {
            assertNotNull(km.lookup(c, 0, 0), "key " + c + " bound");
        }
        // There is no undo in minesweeper: a reveal is the bet.
        assertEquals(null, km.lookup('u', 0, 0), "u is not bound");
        assertEquals(null, km.lookup('r', 0, 0), "r is not bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_UP, 0), "Up bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_DOWN, 0), "Down bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_LEFT, 0), "Left bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_RIGHT, 0), "Right bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_SPACE, 0), "Space bound");
        assertNotNull(km.lookup((char) 0, java.awt.event.KeyEvent.VK_ENTER, 0), "Enter bound");
    }
}
