/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class ReadlineCommandsTest {
    private static final class Interpreter extends CommandInterpreterBuffer {
        void prompt(String text) {
            setText(text);
            Line line = getFirstLine();
            setEndOfOutput(new Position(line, text.indexOf('>') + 2));
        }
    }

    @Test
    void commonInterpreterUsesItsOwnOutputBoundary() {
        EditorHarness h = EditorHarness.create();
        Interpreter buffer = new Interpreter();
        try {
            buffer.prompt("CL-USER> one two");
            h.showBuffer(buffer);
            Editor editor = h.editor();
            editor.setDot(buffer.getFirstLine(), buffer.getFirstLine().length());
            ReadlineCommands.killWord(editor);
            assertEquals("CL-USER> one ", buffer.getFirstLine().getText());
            ReadlineCommands.beginningOfLine(editor);
            assertEquals(9, editor.getDotOffset());
            ReadlineCommands.killLine(editor);
            assertEquals("CL-USER> ", buffer.getFirstLine().getText());
            editor.setDot(buffer.getFirstLine(), 2);
            ReadlineCommands.killLine(editor);
            assertEquals("CL-USER> ", buffer.getFirstLine().getText());
        } finally {
            h.close();
            buffer.dispose();
        }
    }
}
