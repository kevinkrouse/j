/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Macro;
import org.junit.jupiter.api.Test;

/** Alt Q and Vim's CTRL-V put a closer in where typed pairs would swallow it. */
final class ClojureQuotedInsertTest {
    private static EditorHarness simple(String text, int caret) {
        EditorHarness h = EditorHarness.create(text).mode(ClojureMode.create(91201));
        h.cursor(0, caret).editor().moveCaretToDotCol();
        return h;
    }

    private static EditorHarness vim(String text, int caret) {
        EditorHarness h = EditorHarness.create().mode(ClojureMode.create(91202)).vim().value(text);
        h.cursor(0, caret);
        return h;
    }

    @Test
    void aSwallowedCloserSaysHowToInsertItAnyway() {
        EditorHarness h = simple("(foo (bar baz)", 9);
        try {
            h.keys(")");
            h.assertText("(foo (bar baz)\n");
            assertEquals("A closer already waits here; Alt Q ) inserts one anyway"
                    + " (see Alt X help structural-editing#quoted-insert)", h.status());
        } finally {
            h.close();
        }
    }

    @Test
    void altQPutsTheCloserInWhereOneWaits() {
        EditorHarness h = simple("(foo (bar baz)", 9);
        try {
            h.keys("<A-q>)");
            h.assertText("(foo (bar) baz)\n");
            h.assertCursorAt(0, 10);
            h.editor().executeCommand("undo");
            h.assertText("(foo (bar baz)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void altQInsertsRatherThanTypingOverTheCloserUnderTheCaret() {
        EditorHarness h = simple("(foo (bar)", 9);
        try {
            h.keys("<A-q>)");
            h.assertText("(foo (bar))\n");
            h.assertCursorAt(0, 10);
        } finally {
            h.close();
        }
    }

    @Test
    void altQOpenerGetsNoGeneratedCloser() {
        EditorHarness h = simple("(foo bar)", 4);
        try {
            h.keys("<A-q>[");
            h.assertText("(foo[ bar)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void altQTabInsertsATabAndEscapeCancels() {
        EditorHarness h = simple("(foo)", 4);
        try {
            h.keys("<A-q><Tab>");
            h.assertText("(foo\t)\n");
            h.keys("<A-q><Esc>");
            assertEquals("Quoted insert cancelled", h.status());
            h.keys(")");
            // The cancelled quote is gone: ) types over the closer as usual.
            h.assertText("(foo\t)\n");
            h.assertCursorAt(0, 6);
        } finally {
            h.close();
        }
    }

    @Test
    void aMacroReplaysTheQuotedCloserLiterally() throws Exception {
        EditorHarness h = simple("(a (b c)\n(a (b c)", 5);
        Field field = Macro.class.getDeclaredField("macro");
        field.setAccessible(true);
        Object saved = field.get(null);
        boolean recording = Editor.isRecordingMacro();
        try {
            field.set(null, null);
            Editor.setRecordingMacro(false);
            h.editor().executeCommand("startMacro");
            h.keys("<A-q>)");
            h.editor().executeCommand("endMacro");
            h.assertText("(a (b) c)\n(a (b c)\n");
            h.cursor(1, 5).editor().moveCaretToDotCol();
            h.editor().executeCommand("playbackMacro");
            h.assertText("(a (b) c)\n(a (b) c)\n");
        } finally {
            field.set(null, saved);
            Editor.setRecordingMacro(recording);
            h.close();
        }
    }

    @Test
    void vimHintNamesCtrlVAndTheHelpCommand() {
        EditorHarness h = vim("(foo (bar baz)", 9);
        try {
            h.keys("i)");
            h.assertText("(foo (bar baz)\n");
            assertEquals("A closer already waits here; Ctrl-V ) inserts one anyway"
                    + " (see :help structural-editing#quoted-insert)", h.status());
        } finally {
            h.close();
        }
    }

    @Test
    void vimCtrlVAndCtrlQInsertTheCloserAndDotRepeatsIt() {
        EditorHarness h = vim("(foo (bar baz)", 9);
        try {
            h.keys("i<C-v>)<Esc>");
            h.assertText("(foo (bar) baz)\n");
            h.keys(".");
            h.assertText("(foo (bar)) baz)\n");
            h.cursor(0, 0).keys("i<C-q>]<Esc>");
            h.assertText("](foo (bar)) baz)\n");
            h.keys("u");
            h.assertText("(foo (bar)) baz)\n");
        } finally {
            h.close();
        }
    }
}
