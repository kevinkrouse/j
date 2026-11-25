/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.armedbear.j.ReadlineCommands;
import org.junit.jupiter.api.Test;

public class ClojureReplReadlineTest {
    private static ClojureReplBuffer show(EditorHarness h) {
        ClojureReplBuffer repl = new ClojureReplBuffer("readline-test");
        repl.setMode(ClojureReplMode.create(90501));
        h.showBuffer(repl);
        repl.showPrompt("user");
        return repl;
    }

    @Test
    void navigationStopsAfterPromptAndUsesPhysicalContinuationLines() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            Editor editor = h.editor();
            editor.insertString("first\n  second");
            ReadlineCommands.beginningOfLine(editor);
            assertEquals(0, editor.getDotOffset());
            ReadlineCommands.endOfLine(editor);
            assertEquals("  second".length(), editor.getDotOffset());
            editor.setDot(repl.promptLine(), repl.promptLine().length());
            ReadlineCommands.beginningOfLine(editor);
            assertEquals(repl.promptOrigin(), editor.getDotOffset());
            ReadlineCommands.endOfLine(editor);
            assertEquals(repl.promptLine().length(), editor.getDotOffset());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void killLinePreservesPromptAndNewlineAndCanBeUndone() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            Editor editor = h.editor();
            editor.insertString("first second\nnext");
            editor.setDot(repl.promptLine(), repl.promptOrigin() + 6);
            ReadlineCommands.killLine(editor);
            assertEquals("first \nnext", repl.currentInputSource());
            repl.undo();
            assertEquals("first second\nnext", repl.currentInputSource());
            editor.setDot(repl.promptLine(), repl.promptOrigin() - 1);
            ReadlineCommands.killLine(editor);
            assertEquals("first second\nnext", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void killWordUsesWhitespaceBoundariesAndNeverCrossesPromptOrLines() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            Editor editor = h.editor();
            editor.insertString("alpha foo-bar   ");
            ReadlineCommands.killWord(editor);
            assertEquals("alpha ", repl.currentInputSource());
            ReadlineCommands.killWord(editor);
            assertEquals("", repl.currentInputSource());
            ReadlineCommands.killWord(editor);
            assertEquals("user=> ", repl.promptLine().getText());
            repl.undo();
            assertEquals("alpha ", repl.currentInputSource());
            editor.setMark(null);
            editor.setDot(repl.promptLine(), repl.promptLine().length());
            editor.insertString("\nword");
            Line continuation = editor.getDotLine();
            editor.setDot(continuation, 0);
            ReadlineCommands.killWord(editor);
            assertEquals("alpha \nword", repl.currentInputSource());
            editor.setDot(continuation, continuation.length());
            ReadlineCommands.killWord(editor);
            assertEquals("alpha \n", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void shortcutsAlsoWorkInRawStdin() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("r");
            repl.handleEvent(new NreplSession.Event("c", "s", "r", NreplSession.Role.USER,
                    NreplSession.Kind.NEED_INPUT, "input> ", false));
            h.editor().insertString("hello world");
            ReadlineCommands.killWord(h.editor());
            assertEquals("hello ", repl.currentInputSource());
            ReadlineCommands.beginningOfLine(h.editor());
            assertEquals(repl.promptOrigin(), h.editor().getDotOffset());
            ReadlineCommands.killLine(h.editor());
            assertEquals("", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void vimInsertUsesReadlineButNormalCtrlAStillIncrements() {
        EditorHarness h = EditorHarness.create().vim();
        ClojureReplBuffer repl = show(h);
        try {
            repl.setProperty(org.armedbear.j.Property.EDIT_MODE, "vim");
            h.showBuffer(repl);
            h.editor().setDot(repl.promptLine(), repl.promptOrigin());
            h.keys("iabc def<C-w>");
            assertEquals("abc ", repl.currentInputSource());
            h.keys("<C-a><C-k>41<Esc>");
            assertEquals("41", repl.currentInputSource());
            h.editor().setDot(repl.promptLine(), repl.promptOrigin());
            h.keys("<C-a>");
            assertEquals("42", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void vimRepeatReplaysInsertModeKillWord() {
        EditorHarness h = EditorHarness.create().vim();
        ClojureReplBuffer repl = show(h);
        try {
            repl.setProperty(org.armedbear.j.Property.EDIT_MODE, "vim");
            h.showBuffer(repl);
            h.editor().setDot(repl.promptLine(), repl.promptOrigin());
            h.keys("iabc def<C-w><Esc>");
            assertEquals("abc ", repl.currentInputSource());
            h.editor().setDot(repl.promptLine(), repl.promptLine().length());
            h.keys(".");
            assertEquals("abc abc ", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }
}
