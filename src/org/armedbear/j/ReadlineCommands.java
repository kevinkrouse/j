/*
 * Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later.
 */
package org.armedbear.j;

import java.awt.event.KeyEvent;

/** Line-editing commands shared by command-interpreter REPLs. */
public final class ReadlineCommands {
    private ReadlineCommands() {}

    public static void bind(KeyMap keys) {
        keys.mapKey(KeyEvent.VK_A, KeyEvent.CTRL_MASK, "readlineBeginningOfLine");
        keys.mapKey(KeyEvent.VK_E, KeyEvent.CTRL_MASK, "readlineEndOfLine");
        keys.mapKey(KeyEvent.VK_K, KeyEvent.CTRL_MASK, "readlineKillLine");
        keys.mapKey(KeyEvent.VK_W, KeyEvent.CTRL_MASK, "readlineKillWord");
    }

    public static void beginningOfLine(Editor editor) {
        CommandInterpreterBuffer buffer = interpreter(editor);
        if (buffer == null || editor.getDot() == null)
            return;
        Line line = editor.getDotLine();
        Position input = buffer.getReadlineInputStart();
        int start = input != null && input.getLine() == line ? input.getOffset() : 0;
        editor.setMark(null);
        editor.setDot(line, Math.min(start, line.length()));
        editor.moveCaretToDotCol();
    }

    public static void endOfLine(Editor editor) {
        if (interpreter(editor) == null || editor.getDot() == null)
            return;
        Line line = editor.getDotLine();
        editor.setMark(null);
        editor.setDot(line, line.length());
        editor.moveCaretToDotCol();
    }

    public static void killLine(Editor editor) {
        CommandInterpreterBuffer buffer = interpreter(editor);
        if (buffer == null || editor.getDot() == null)
            return;
        Line line = editor.getDotLine();
        killRange(editor, buffer, line, editor.getDotOffset(), line.length());
    }

    public static void killWord(Editor editor) {
        CommandInterpreterBuffer buffer = interpreter(editor);
        if (buffer == null || editor.getDot() == null)
            return;
        Line line = editor.getDotLine();
        Position input = buffer.getReadlineInputStart();
        if (!inInput(input, line, editor.getDotOffset()))
            return;
        int end = editor.getDotOffset();
        int boundary = input.getLine() == line ? input.getOffset() : 0;
        int start = end;
        String text = line.getText();
        while (start > boundary) {
            int cp = text.codePointBefore(start);
            if (!Character.isWhitespace(cp))
                break;
            start -= Character.charCount(cp);
        }
        while (start > boundary) {
            int cp = text.codePointBefore(start);
            if (Character.isWhitespace(cp))
                break;
            start -= Character.charCount(cp);
        }
        killRange(editor, buffer, line, start, end);
    }

    private static void killRange(Editor editor, CommandInterpreterBuffer buffer, Line line, int start, int end) {
        if (start >= end || !editor.checkReadOnly())
            return;
        buffer.withWriteLock(() -> {
            Position input = buffer.getReadlineInputStart();
            if (!inInput(input, line, start) || !editor.checkEditAllowed(line, start, line, end))
                return;
            editor.setColumnSelection(false);
            editor.setDot(line, start);
            editor.setMark(new Position(line, end));
            ClipboardCommands.killRegion(editor);
        });
    }

    private static boolean inInput(Position input, Line line, int offset) {
        if (input == null)
            return false;
        if (input.getLine() == line)
            return offset >= input.getOffset();
        for (Line next = input.getLine().next(); next != null; next = next.next())
            if (next == line)
                return true;
        return false;
    }

    private static CommandInterpreterBuffer interpreter(Editor editor) {
        return editor.getBuffer() instanceof CommandInterpreterBuffer buffer ? buffer : null;
    }
}
