/*
 * CommandTableTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.mode.lisp.LispMode;
import org.junit.jupiter.api.Test;

public class CommandTableTest {
    // Every key in j's own key maps runs a command the table has.
    @Test
    public void everyBoundCommandIsInTheTable() {
        List<String> missing = new ArrayList<>();
        check(KeyMap.getGlobalKeyMap(), "global", missing);
        for (ModeListEntry entry : Editor.getModeList()) {
            Mode mode = entry.getMode(true);
            if (mode != null)
                check(mode.getKeyMap(), entry.getDisplayName(), missing);
        }
        assertEquals(List.of(), missing);
    }

    private static void check(KeyMap keyMap, String where, List<String> missing) {
        for (KeyMapping mapping : keyMap.getMappings()) {
            if (mapping.getCommand() instanceof String name && !name.startsWith("(")) {
                String[] command = Editor.parseCommand(name);
                if (command != null && CommandTable.getCommand(command[0]) == null)
                    missing.add(where + ": " + name);
            }
        }
    }

    @Test
    public void everyCommandInTheTableCanRun() {
        for (String name : CommandTable.getCompletionsForPrefix(""))
            assertTrue(CommandTable.getCommand(name).isRunnable(), name);
    }

    @Test
    public void aCommandRunsTheFormItHas() throws Exception {
        EditorHarness h = EditorHarness.create("abc\n");
        try {
            assertTrue(h.editor().execute("insertString", "x"));
            assertEquals("xabc\n", h.text());
            assertThrows(NoSuchMethodException.class, () -> h.editor().execute("insertString", null));
            assertThrows(NoSuchMethodException.class, () -> h.editor().execute("noSuchCommand", null));
            assertFalse(CommandTable.getCommand("bol").run(h.editor(), "unexpected"));
        }
        finally {
            h.close();
        }
    }

    @Test
    public void summariesComeFromTheDocs() {
        assertEquals("Moves to the beginning of the buffer.", CommandTable.getSummary("bob"));
        assertEquals(CommandTable.getSummary("bob"), CommandTable.getSummary("BOB"));
        assertEquals(null, CommandTable.getSummary("noSuchCommand"));
    }

    @Test
    public void finderCommandsAreDocumented() {
        for (String name : new String[] {
            "findFileInProject",
            "findAction",
            "dirProjectDir",
            "rescanProject",
            "recentFiles",
            "switchBuffer",
            "findBookmark",
            "jumps",
            "changeList",
            "olderChange",
            "newerChange",
            "findDefinitionAtDot" })
            assertTrue(CommandTable.getSummary(name) != null, name);
    }

    @Test
    public void argumentForms() {
        assertTrue(CommandTable.getCommand("bob").takesNoArgument());
        assertFalse(CommandTable.getCommand("bob").takesArgument());
        assertFalse(CommandTable.getCommand("replaceChar").takesNoArgument());
        assertTrue(CommandTable.getCommand("replaceChar").takesArgument());
    }

    // A command given an argument runs in the editor it was given, not the current one.
    @Test
    public void anArgumentFormRunsInTheEditorItIsGiven() throws Exception {
        String[][] cases = {
            {"wrapParens", "form", "0", "(one)", "((one))"},
            {"dragSexpForward", "form", "0", "(one) (two)", "(two) (one)"},
            {"raiseSexp", "form", "1", "((one))", "(one)"},
            {"insertRegister", "a", "0", "(one)", "x(one)"},
            {"ir", "a", "0", "(one)", "x(one)"},
        };
        for (String[] c : cases) {
            EditorHarness given = EditorHarness.create(c[3]).mode(LispMode.getMode());
            EditorHarness current = EditorHarness.create("(other)").mode(LispMode.getMode());
            try {
                Registers.setText("a", "x");
                given.cursor(0, Integer.parseInt(c[2]));
                assertTrue(given.editor().execute(c[0], c[1]), c[0]);
                given.assertText(c[4] + "\n");
                current.assertText("(other)\n");
            } finally {
                current.close();
                given.close();
            }
        }
    }

    @Test
    public void abbreviationsRunButAreNotListed() {
        assertTrue(CommandTable.getCommand("ir") != null);
        assertFalse(CommandTable.getCommands().stream().anyMatch(c -> c.getName().equals("ir")));
        assertTrue(CommandTable.getCommands().stream().anyMatch(c -> c.getName().equals("insertRegister")));
    }

    @Test
    public void tempBufferQuitStillRunsAsClosePanel() {
        assertTrue(CommandTable.getCommand("tempBufferQuit") != null);
        assertFalse(CommandTable.getCommands().stream().anyMatch(c -> c.getName().equals("tempBufferQuit")));
        assertTrue(CommandTable.getCommands().stream().anyMatch(c -> c.getName().equals("closePanel")));
    }
}
