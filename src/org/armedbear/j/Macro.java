/*
 * Macro.java
 *
 * Copyright (C) 1998-2005 Peter Graves
 * Copyright (C) 2013-2026 Kevin Krouse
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

import static org.armedbear.j.Constants.*;

import java.util.ArrayList;
import java.util.Set;
import javax.swing.undo.CompoundEdit;
import org.armedbear.j.extension.ScriptFunction;

public final class Macro {
    private static Macro macro;

    public static synchronized void recordMacro() {
        if (Editor.isRecordingMacro())
            Editor.setRecordingMacro(false);
        else {
            final Editor editor = Editor.currentEditor();
            if (macro != null && !macro.isEmpty()) {
                if (!editor.confirm("Record Macro", "Overwrite existing keyboard macro?"))
                    return;
            }
            macro = new Macro(editor);
            Editor.setRecordingMacro(true);
        }
    }

    public static synchronized void startMacro() {
        if (Editor.isRecordingMacro()) {
            MessageDialog.showMessageDialog(
                Editor.currentEditor(),
                "Command ignored (already recording a macro)",
                "Start Macro");
        } else {
            final Editor editor = Editor.currentEditor();
            if (macro != null && !macro.isEmpty()) {
                if (!editor.confirm("Start Macro", "Overwrite existing keyboard macro?"))
                    return;
            }
            macro = new Macro(editor);
            Editor.setRecordingMacro(true);
        }
    }

    public static synchronized void endMacro() {
        if (Editor.isRecordingMacro()) {
            Editor.setRecordingMacro(false);
        } else {
            MessageDialog
                    .showMessageDialog(Editor.currentEditor(), "Command ignored (not recording a macro)", "End Macro");
        }
    }

    public static synchronized void playbackMacro() {
        final Editor editor = Editor.currentEditor();
        if (Editor.isRecordingMacro()) {
            MessageDialog.showMessageDialog(
                editor,
                "Command ignored (playbackMacro is not allowed while recording a macro)",
                "Record Macro");
            return;
        }
        if (macro == null || macro.isEmpty()) {
            editor.status("No keyboard macro defined");
            return;
        }
        macro.playback();
    }

    private final Editor editor;
    private ArrayList<Object> list = new ArrayList<>();

    private Macro(Editor editor) {
        this.editor = editor;
    }

    public Editor getEditor() {
        return editor;
    }

    private synchronized boolean isEmpty() {
        return list.isEmpty();
    }

    // These commands record the resolved action, not the key or prompt that invoked it.
    private static final Set<String> SELF_RECORDING = Set.of("completeAtPoint", "forceBackspace", "forceDelete",
            "quotedInsert");

    /** The Alt-X prompt entry awaiting the force deletion it runs, or null. */
    private String promptEntry;

    public static synchronized void record(Editor editor, Object command) {
        String name = commandName(command);
        if (name != null && SELF_RECORDING.contains(name)) {
            if (macro != null && macro.getEditor() == editor)
                macro.promptEntry = null;
            return;
        }
        if (command == "recordMacro" || command == "playbackMacro" || command == "startMacro" || command == "endMacro")
            return;
        if (macro != null && macro.getEditor() == editor) {
            macro.record(command);
            // An Alt-X prompt with no argument is still open: the command it runs is not
            // recorded, so a force deletion it runs folds the prompt into itself.
            macro.promptEntry = "executeCommand".equals(name) && argument(command) == null ? "executeCommand" : null;
        }
    }

    static synchronized void recordForceDeletion(Editor editor, boolean backward) {
        if (macro == null || macro.getEditor() != editor || editor.isRecordingScriptBinding())
            return;
        // Fold the prompt into the deletion only when it is the one running it: an open
        // Alt-X prompt (nothing recorded since) or a binding that spells the command as an
        // argument. An earlier, unrelated Alt-X step stays in the macro.
        if (macro.promptEntry != null || macro.runsCommand("forceBackspace", "forceDelete")) {
            macro.list.removeLast();
            macro.promptEntry = null;
        }
        macro.record(backward ? "forceBackspace" : "forceDelete");
    }

    /** Whether the last entry is an Alt-X binding that runs one of these commands. */
    private boolean runsCommand(String... names) {
        if (list.isEmpty() || !(list.getLast() instanceof String binding))
            return false;
        String argument = argument(binding);
        if (!"executeCommand".equals(commandName(binding)) || argument == null)
            return false;
        String runs = commandName(argument);
        return runs != null && Set.of(names).contains(runs);
    }

    /** The argument a recorded binding carries, or null. */
    private static String argument(Object command) {
        if (!(command instanceof String string))
            return null;
        String[] parsed = Editor.parseCommand(string);
        return parsed == null ? null : parsed[1];
    }

    /** The command a recorded binding runs, resolved as the editor resolves it, or null. */
    private static String commandName(Object command) {
        if (command instanceof Command c)
            return c.getName();
        if (!(command instanceof String string))
            return null;
        String[] parsed = Editor.parseCommand(string);
        Command resolved = parsed == null ? null : CommandTable.getCommand(parsed[0]);
        return resolved == null ? null : resolved.getName();
    }

    public static synchronized void record(Editor editor, char c) {
        if (macro != null && macro.getEditor() == editor) {
            macro.record(c);
            macro.promptEntry = null;
        }
    }

    private synchronized void record(Object command) {
        list.add(command);
    }

    private synchronized void record(char c) {
        list.add(c);
    }

    /** A character quotedInsert put in as itself, so playback skips pairing too. */
    private record Literal(char c) {}

    public static synchronized void recordLiteral(Editor editor, char c) {
        if (macro == null || macro.getEditor() != editor)
            return;
        // As for a force deletion: the Alt-X prompt or binding that armed the quote
        // folds into the literal, so playback neither reopens the prompt nor re-arms.
        if (macro.promptEntry != null || macro.runsCommand("quotedInsert")) {
            macro.list.removeLast();
            macro.promptEntry = null;
        }
        macro.list.add(new Literal(c));
    }

    private synchronized void playback() {
        final Editor editor = Editor.currentEditor();
        final Buffer buffer = editor.getBuffer();
        buffer.withWriteLock(() -> {
            CompoundEdit compoundEdit = buffer.beginCompoundEdit();
            for (Object object : list) {
                // As after each handled event, a delimiter an earlier action typed stops being provisional.
                final long provisional = buffer.provisionalDelimiterRevision();
                editor.setCurrentCommand(COMMAND_NOTHING);
                if (object instanceof String string) {
                    editor.executeCommand(string);
                } else if (object instanceof ScriptFunction scriptFunction) {
                    scriptFunction.invoke();
                } else if (object instanceof Character c) {
                    EditCommands.insertNormalChar(editor, c.charValue());
                } else if (object instanceof Literal literal) {
                    EditCommands.insertLiteral(editor, literal.c());
                } else if (object instanceof CompletionCommands.PrefixReplacement replacement) {
                    replacement.apply(editor);
                }
                editor.setLastCommand(editor.getCurrentCommand());
                if (provisional >= 0)
                    buffer.clearProvisionalDelimiterAtRevision(provisional);
            }
            buffer.endCompoundEdit(compoundEdit);
        });
    }
}
