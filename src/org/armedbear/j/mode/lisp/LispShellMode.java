/*
 * LispShellMode.java
 *
 * Copyright (C) 2002-2006 Peter Graves
 * Copyright (C) 2012-2026 Kevin Krouse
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

package org.armedbear.j.mode.lisp;

import static org.armedbear.j.Constants.*;

import java.awt.AWTEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.undo.CompoundEdit;
import org.armedbear.j.Buffer;
import org.armedbear.j.ClipboardCommands;
import org.armedbear.j.Debug;
import org.armedbear.j.Display;
import org.armedbear.j.Editor;
import org.armedbear.j.Formatter;
import org.armedbear.j.KeyMap;
import org.armedbear.j.Line;
import org.armedbear.j.Menu;
import org.armedbear.j.Mode;
import org.armedbear.j.MotionCommands;
import org.armedbear.j.Platform;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.ReadlineCommands;
import org.armedbear.j.SystemBuffer;
import org.armedbear.j.SystemSelection;
import org.armedbear.j.Tagger;

public final class LispShellMode extends LispMode implements Mode {
    private static final LispShellMode mode = new LispShellMode();
    private final KeyMap insertKeyMap = new KeyMap();

    protected LispShellMode() {
        super(LISP_SHELL_MODE, LISP_SHELL_MODE_NAME);
        ReadlineCommands.bind(insertKeyMap);
        setProperty(Property.VERTICAL_RULE, 0);
        setProperty(Property.SHOW_LINE_NUMBERS, false);
        setProperty(Property.SHOW_CHANGE_MARKS, false);
        setProperty(Property.HIGHLIGHT_BRACKETS, true);
        setProperty(Property.INDENT_SIZE, 2);
    }

    public static final Mode getMode() {
        return mode;
    }

    @Override
    public Formatter getFormatter(Buffer buffer) {
        return new LispShellFormatter(buffer);
    }

    @Override
    public boolean isInQuote(Buffer buffer, Position pos) {
        buffer.refreshParse();
        // LispShellFormatter does not answer the lexical query, so this
        // mode keeps the legacy scan directly rather than the adapter.
        return legacyIsInQuote(pos.getLine(), pos.getOffset());
    }

    @Override
    public boolean isInComment(Buffer buffer, Position pos) {
        buffer.refreshParse();
        return legacyIsInComment(pos.getLine(), pos.getOffset());
    }

    @Override
    protected void setKeyMapDefaults(KeyMap km) {
        ReadlineCommands.bind(km);
        km.mapKey(KeyEvent.VK_HOME, 0, "shellHome");
        km.mapKey(KeyEvent.VK_BACK_SPACE, 0, "shellBackspace");
        km.mapKey(KeyEvent.VK_ESCAPE, 0, "shellEscape");
        km.mapKey(KeyEvent.VK_P, CTRL_MASK, "shellPreviousInput");
        km.mapKey(KeyEvent.VK_N, CTRL_MASK, "shellNextInput");
        km.mapKey(KeyEvent.VK_P, CTRL_MASK | ALT_MASK, "shellPreviousPrompt");
        km.mapKey(KeyEvent.VK_N, CTRL_MASK | ALT_MASK, "shellNextPrompt");
        km.mapKey(KeyEvent.VK_ENTER, 0, "lispShellEnter");
        km.mapKey(KeyEvent.VK_ENTER, ALT_MASK, "newlineAndIndent");
        km.mapKey(KeyEvent.VK_R, CTRL_MASK, "resetLisp");
        km.mapKey(KeyEvent.VK_TAB, 0, "indentLineOrRegion");
        // No ) binding: a typed ) pairs like any other. electricCloseParen,
        // which sends a complete form as soon as its ) is typed, stays
        // opt-in through map-key-for-mode.
        if (!Platform.isPlatformWindows())
            km.mapKey(KeyEvent.VK_C, CTRL_MASK | ALT_MASK, "shellInterrupt");
        km.mapKey(KeyEvent.VK_F9, CTRL_MASK, "recompile");
        km.mapKey(KeyEvent.VK_F1, ALT_MASK, "hyperspec");
        km.mapKey(KeyEvent.VK_M, CTRL_MASK, "lispFindMatchingChar");
        km.mapKey(KeyEvent.VK_M, CTRL_MASK | SHIFT_MASK, "lispSelectSyntax");
        km.mapKey(KeyEvent.VK_D, CTRL_MASK | ALT_MASK, "describe");
        km.mapKey(VK_MOUSE_2, 0, "mouseCopyToInput");
    }

    @Override
    public KeyMap getInsertKeyMap() {
        return insertKeyMap;
    }

    @Override
    public void populateModeMenu(Editor editor, Menu menu) {
        menu.add(editor, "Reset Lisp", 'L', "resetLisp", true);
        menu.addSeparator();
        menu.add(editor, "Previous Input", 'P', "shellPreviousInput", true);
        menu.add(editor, "Next Input", 'N', "shellNextInput", true);
        menu.add(editor, "Goto Previous Prompt", 'R', "shellPreviousPrompt", true);
        menu.add(editor, "Goto Next Prompt", 'T', "shellNextPrompt", true);
    }

    @Override
    public boolean isTaggable() {
        return false;
    }

    @Override
    public Tagger getTagger(SystemBuffer buffer) {
        return null;
    }

    @Override
    public boolean acceptsLinePaste(Editor editor) {
        // XXX: Why is this block needed?
        /*
        if (editor.getBuffer() instanceof LispShellBuffer) {
            Position pos = ((LispShellBuffer)editor.getBuffer()).getEndOfOutput();
            if (pos != null)
                pos.getLine().setFlags(STATE_INPUT);
        }
        */
        return false;
    }

    public static void enter() {
        final Editor editor = Editor.currentEditor();
        final Buffer buffer = editor.getBuffer();
        if (buffer.getMode() != mode) {
            Debug.bug();
            return;
        }
        if (buffer instanceof LispShellBuffer lispShellBuffer)
            lispShellBuffer.enter();
        else
            Debug.bug();
    }

    public static void electricCloseParen() {
        final Editor editor = Editor.currentEditor();
        final Buffer buffer = editor.getBuffer();
        if (buffer.getMode() != mode) {
            Debug.bug();
            return;
        }
        if (buffer instanceof LispShellBuffer lispShellBuffer)
            lispShellBuffer.electricCloseParen();
        else
            Debug.bug();
    }

    public static void resetLisp() {
        final Editor editor = Editor.currentEditor();
        final Buffer buffer = editor.getBuffer();
        if (buffer.getMode() != mode) {
            Debug.bug();
            return;
        }
        if (buffer instanceof LispShellBuffer lispShellBuffer)
            lispShellBuffer.resetLisp();
        else
            Debug.bug();
    }

    public static void describe() {
        describe(null);
    }

    public static void describe(String s) {
        final Editor editor = Editor.currentEditor();
        final Buffer buffer = editor.getBuffer();
        if (buffer.getMode() != mode) {
            Debug.bug();
            return;
        }
        if (!(buffer instanceof LispShellBuffer lisp)) {
            Debug.bug();
            return;
        }
        if (s == null) {
            if (editor.getDot() == null)
                return;
            s = editor.getSelectionOnCurrentLine();
            if (s == null) {
                s = getArgumentForDescribe(lisp, editor.getDot());
                if (s == null) {
                    if (editor.getDot().equals(buffer.getEnd()))
                        s = "*";
                }
            }
        }
        if (s == null || s.length() == 0)
            return;
        lisp.describe(s, editor);
    }

    public static String getArgumentForDescribe(LispShellBuffer lisp, Position pos) {
        final Line line = pos.getLine();
        int offset = pos.getOffset();
        String s = line.getText();
        String prompt = null;
        Pattern promptRE = lisp.getPromptRE();
        if (promptRE != null) {
            Matcher matcher = promptRE.matcher(s);
            if (matcher.find()) {
                int end = matcher.end();
                prompt = s.substring(0, end);
                s = s.substring(end);
                offset -= end;
                if (offset < 0)
                    return null;
            }
        }
        // s is now the text of the line minus the prompt (if any).
        final int limit = s.length();
        if (limit == 0)
            return null;
        if (offset == limit)
            --offset;
        while (s.charAt(offset) == ' ') {
            if (offset > 0)
                --offset;
            else
                break;
        }
        char c = s.charAt(offset);
        if (c == '(' || c == ')')
            return null;
        if (c != ' ') {
            // Backtrack to find start of token.
            while (offset > 0) {
                --offset;
                c = s.charAt(offset);
                if (c == '(' || c == ')')
                    return null;
                if (c == ' ') {
                    ++offset;
                    break;
                }
            }
        }
        // Now we're looking at the first character of the token, if there
        // is one.
        c = s.charAt(offset);
        if (c == ' ')
            return null;
        StringBuilder sb = new StringBuilder();
        sb.append(c);
        while (++offset < limit) {
            c = s.charAt(offset);
            if (c == '(' || c == ')')
                return null;
            if (c != ' ')
                sb.append(c);
            else
                break;
        }
        if (prompt != null && line == lisp.getEnd().getLine()) {
            // Remove the token.
            line.setText(prompt);
        }
        return sb.toString();
    }

    public static void mouseCopyToInput() {
        final Editor editor = Editor.currentEditor();
        final Buffer buffer = editor.getBuffer();
        if (!(buffer instanceof LispShellBuffer lisp)) {
            Debug.bug();
            return;
        }
        final Display display = editor.getDisplay();
        final AWTEvent e = editor.getDispatcher().getLastEvent();
        if (e instanceof MouseEvent mouseEvent) {
            Position pos = display.positionFromPoint(mouseEvent.getPoint());
            if (pos != null) {
                Line endLine = buffer.getEnd().getLine();
                if (pos.getLine() == endLine) {
                    SystemSelection.pastePrimarySelection();
                } else {
                    int offset = pos.getOffset();
                    String s = pos.getLine().getText();
                    Pattern promptRE = lisp.getPromptRE();
                    if (promptRE != null) {
                        Matcher matcher = promptRE.matcher(s);
                        if (matcher.find()) {
                            final int endIndex = matcher.regionEnd();
                            s = s.substring(endIndex);
                            offset -= endIndex;
                        }
                    }
                    s = s.trim();
                    final int length = s.length();
                    if (length > 0) {
                        if (s.charAt(0) == '(' && s.charAt(length - 1) == ')')
                            ; // A list.
                        else if (s.indexOf(' ') < 0)
                            ; // An atom.
                        else {
                            // We want the whitespace-delimited string around
                            // the location of the mouse click.
                            if (offset >= 0) {
                                if (offset > length)
                                    offset = length - 1;
                                int start = offset;
                                int end = offset;
                                while (start > 0 && s.charAt(start - 1) != ' ')
                                    --start;
                                while (end < length && s.charAt(end) != ' ')
                                    ++end;
                                if (start < 0)
                                    start = 0;
                                if (end > length)
                                    end = length;
                                s = s.substring(start, end);
                            }
                        }
                        CompoundEdit compoundEdit = editor.beginCompoundEdit();
                        if (editor.getDotLine() != endLine)
                            MotionCommands.eob(editor);
                        ClipboardCommands.paste(editor, s);
                        editor.endCompoundEdit(compoundEdit);
                    }
                }
            }
        }
    }
}
