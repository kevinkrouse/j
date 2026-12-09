/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ForceDeletionTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void removesAWholeSupplementaryCharacter(boolean backward) {
        EditorHarness h = EditorHarness.create("a\uD83D\uDE00b");
        try {
            h.cursor(0, backward ? 3 : 1).editor().moveCaretToDotCol();
            h.editor().executeCommand(backward ? "forceBackspace" : "forceDelete");
            h.assertText("ab\n");
            h.assertCursorAt(0, 1);
        } finally {
            h.close();
        }
    }

    @Test
    void forceBackspaceKeepsTheShellPrompt() {
        EditorHarness h = EditorHarness.create();
        ShellBuffer shell = new ShellBuffer();
        try {
            shell.setText("$ ls");
            Line line = shell.getFirstLine();
            shell.setEndOfOutput(new Position(line, 2));
            h.showBuffer(shell);
            Editor editor = h.editor();
            editor.setDot(line, 2);
            editor.moveCaretToDotCol();
            editor.executeCommand("forceBackspace");
            assertEquals("$ ls", line.getText(), "the prompt survives");
            editor.setDot(line, 4);
            editor.moveCaretToDotCol();
            editor.executeCommand("forceBackspace");
            assertEquals("$ l", line.getText(), "the live input is still deleted");
        } finally {
            h.close();
            shell.dispose();
        }
    }
}
