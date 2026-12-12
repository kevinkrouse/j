/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.lang.reflect.Field;
import java.util.List;
import org.armedbear.j.Buffer;
import org.armedbear.j.Display;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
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

    /** Runs body with no macro recorded yet, restoring j's macro state after. */
    private static void withFreshMacro(ThrowingRunnable body) throws Exception {
        Field field = Macro.class.getDeclaredField("macro");
        field.setAccessible(true);
        Object saved = field.get(null);
        boolean recording = Editor.isRecordingMacro();
        try {
            field.set(null, null);
            Editor.setRecordingMacro(false);
            body.run();
        } finally {
            field.set(null, saved);
            Editor.setRecordingMacro(recording);
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    /** The kinds of the entries the recorded macro holds. */
    private static List<String> macroEntries() throws Exception {
        Field field = Macro.class.getDeclaredField("macro");
        field.setAccessible(true);
        Field list = Macro.class.getDeclaredField("list");
        list.setAccessible(true);
        return ((List<?>) list.get(field.get(null))).stream()
                .map(entry -> entry instanceof String s ? s : entry.getClass().getSimpleName()).toList();
    }

    private static void pressed(EditorHarness h, int keyCode, char c, int modifiersEx) {
        h.editor().getDispatcher().keyPressed(
                new KeyEvent(h.editor().getDisplay(), KeyEvent.KEY_PRESSED, 0, modifiersEx, keyCode, c));
    }

    private static void typed(EditorHarness h, char c, int modifiersEx) {
        h.editor().getDispatcher().keyTyped(
                new KeyEvent(h.editor().getDisplay(), KeyEvent.KEY_TYPED, 0, modifiersEx, KeyEvent.VK_UNDEFINED, c));
    }

    /** What typing ) does at a place with no quote armed. */
    private static String plainCloser(String text, int line, int caret) {
        EditorHarness h = simple(text, 0);
        try {
            h.cursor(line, caret).editor().moveCaretToDotCol();
            h.keys(")");
            return h.text();
        } finally {
            h.close();
        }
    }

    @Test
    void altQRefusesABufferMadeReadOnlyAfterArming() {
        EditorHarness h = simple("(foo (bar baz)", 9);
        try {
            h.keys("<A-q>");
            h.buffer().setForceReadOnly(true);
            h.keys(")");
            h.assertText("(foo (bar baz)\n");
        } finally {
            h.buffer().setForceReadOnly(false);
            h.close();
        }
    }

    @Test
    void aQuotedCloserMacroRefusesAReadOnlyBuffer() throws Exception {
        EditorHarness h = simple("(a (b c)\n(a (b c)", 5);
        try {
            withFreshMacro(() -> {
                h.editor().executeCommand("startMacro");
                h.keys("<A-q>)");
                h.editor().executeCommand("endMacro");
                h.cursor(1, 5).editor().moveCaretToDotCol();
                h.buffer().setForceReadOnly(true);
                h.editor().executeCommand("playbackMacro");
                h.assertText("(a (b) c)\n(a (b c)\n");
            });
        } finally {
            h.buffer().setForceReadOnly(false);
            h.close();
        }
    }

    @Test
    void quotedInsertFromTheAltXPromptRecordsOnlyTheLiteral() throws Exception {
        // The bare prompt, and a binding that names the command.
        for (String invocation : List.of("executeCommand", "executeCommand quotedInsert")) {
            EditorHarness h = simple("(a (b c)\n(a (b c)", 5);
            try {
                withFreshMacro(() -> {
                    h.editor().executeCommand("startMacro");
                    // What Alt X records; the prompt's own command runs unrecorded.
                    Macro.record(h.editor(), invocation);
                    h.editor().executeCommand("quotedInsert");
                    h.keys(")");
                    h.editor().executeCommand("endMacro");
                    assertEquals(List.of("Literal"), macroEntries(), invocation);
                    h.cursor(1, 5).editor().moveCaretToDotCol();
                    h.editor().executeCommand("playbackMacro");
                    h.assertText("(a (b) c)\n(a (b) c)\n");
                });
            } finally {
                h.close();
            }
        }
    }

    @Test
    void altGrDeadKeysComposeAndCapsLockWaitForTheCharacter() {
        final int altGr = InputEvent.ALT_GRAPH_DOWN_MASK;
        final int windowsAltGr = InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK | altGr;
        EditorHarness h = simple("(foo (bar baz)", 9);
        try {
            // Linux: AltGr is a key of its own, before the key it shifts.
            h.keys("<A-q>");
            pressed(h, KeyEvent.VK_ALT_GRAPH, KeyEvent.CHAR_UNDEFINED, altGr);
            pressed(h, KeyEvent.VK_9, ')', altGr);
            typed(h, ')', altGr);
            h.assertText("(foo (bar) baz)\n");
            // Windows: AltGr comes as Ctrl and Alt on the key itself.
            h.keys("<A-q>");
            pressed(h, KeyEvent.VK_9, ')', windowsAltGr);
            typed(h, ')', windowsAltGr);
            h.assertText("(foo (bar)) baz)\n");
            for (int lead : new int[] {KeyEvent.VK_DEAD_DIAERESIS, KeyEvent.VK_COMPOSE, KeyEvent.VK_CAPS_LOCK}) {
                h.keys("<A-q>");
                pressed(h, lead, KeyEvent.CHAR_UNDEFINED, 0);
                typed(h, ']', 0);
            }
            h.assertText("(foo (bar))]]] baz)\n");
            // A chord that is not a character still cancels.
            h.keys("<A-q><C-s>");
            assertEquals("Quoted insert cancelled", h.status());
        } finally {
            h.close();
        }
    }

    @Test
    void quotedShiftedKeyWaitsForItsTypedCharacter() {
        for (boolean vim : new boolean[] {false, true}) {
            EditorHarness h = vim ? vim("", 0) : simple("", 0);
            try {
                h.keys(vim ? "i<A-q>" : "<A-q>");
                pressed(h, KeyEvent.VK_9, KeyEvent.CHAR_UNDEFINED, InputEvent.SHIFT_DOWN_MASK);
                typed(h, '(', InputEvent.SHIFT_DOWN_MASK);
                h.assertText("(\n");
            } finally {
                h.close();
            }
        }
    }

    @Test
    void aNonCharacterKeyCancelsTheVimQuote() {
        EditorHarness h = vim("", 0);
        try {
            h.keys("i<A-q>");
            pressed(h, KeyEvent.VK_PAUSE, KeyEvent.CHAR_UNDEFINED, 0);
            h.keys("(");
            h.assertText("()\n");
        } finally {
            h.close();
        }
    }

    @Test
    void jMacroReplaysAQuotedVimInsertOnceWithoutPairing() throws Exception {
        EditorHarness h = vim("", 0);
        try {
            withFreshMacro(() -> {
                h.keys("i");
                h.editor().executeCommand("startMacro");
                h.keys("a<A-q>(b");
                h.editor().executeCommand("endMacro");
                h.assertText("a(b\n");
                h.editor().executeCommand("playbackMacro");
                h.assertText("a(ba(b\n");
            });
        } finally {
            h.close();
        }
    }

    @Test
    void aCommandAClickOrAnotherBufferEndsTheQuote() {
        final String text = "(foo (bar baz)\n(foo (bar baz)";
        EditorHarness h = simple(text, 9);
        try {
            // A command run from a menu, the sidebar or a prompt.
            h.keys("<A-q>");
            h.editor().executeCommand("down");
            h.keys(")");
            assertEquals(plainCloser(text, 1, 9), h.text());

            h.text(text).cursor(0, 9).editor().moveCaretToDotCol();
            h.keys("<A-q>");
            Display display = h.editor().getDisplay();
            h.editor().getDispatcher().mousePressed(new MouseEvent(display, MouseEvent.MOUSE_PRESSED, 0, 0,
                    Display.getGutterWidth(h.buffer()) + 2, 2, 1, false, MouseEvent.BUTTON1));
            h.cursor(0, 9).editor().moveCaretToDotCol();
            h.keys(")");
            assertEquals(plainCloser(text, 0, 9), h.text());

            h.text(text).cursor(0, 9).editor().moveCaretToDotCol();
            h.keys("<A-q>");
            Buffer other = new Buffer(File.getInstance(System.getProperty("java.io.tmpdir") + "/j-quoted-other.clj"));
            other.setMode(h.buffer().getMode());
            other.setText("(foo (bar baz)\n");
            Buffer original = h.buffer();
            h.showBuffer(other);
            h.editor().setDot(other.getFirstLine(), 9);
            h.editor().moveCaretToDotCol();
            h.keys(")");
            assertEquals("(foo (bar baz)", other.getText(), "the key in the other buffer is an ordinary closer");
            h.showBuffer(original);
            h.cursor(0, 9).editor().moveCaretToDotCol();
            h.keys(")");
            assertEquals(plainCloser(text, 0, 9), h.text(), "and nothing is left armed on the way back");
        } finally {
            h.close();
        }
    }

    @Test
    void vimAltQInInsertModeIsCtrlVAndDotRepeatsIt() {
        EditorHarness h = vim("(foo (bar baz)", 9);
        try {
            h.keys("i<A-q>)<Esc>");
            h.assertText("(foo (bar) baz)\n");
            assertEquals("NORMAL", h.vimState().getMode().name());
            h.keys(".");
            h.assertText("(foo (bar)) baz)\n");
            // AltGr leads up to the character here too.
            final int windowsAltGr = InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK | InputEvent.ALT_GRAPH_DOWN_MASK;
            h.cursor(0, 0).keys("i<A-q>");
            pressed(h, KeyEvent.VK_8, ']', windowsAltGr);
            typed(h, ']', windowsAltGr);
            h.keys("<Esc>");
            h.assertText("](foo (bar)) baz)\n");
        } finally {
            h.close();
        }
    }

    // After CTRL-V or CTRL-Q an AltGr key leads up to its character, as
    // after Alt Q: the chorded press is not a binding of its own.
    @Test
    void vimCtrlVAndCtrlQWaitForAnAltGrCharacter() {
        final int altGr = InputEvent.ALT_GRAPH_DOWN_MASK;
        final int windowsAltGr = InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK | altGr;
        EditorHarness h = vim("(foo (bar baz)", 9);
        try {
            h.keys("i<C-v>");
            pressed(h, KeyEvent.VK_9, ')', windowsAltGr);
            typed(h, ')', windowsAltGr);
            h.keys("<Esc>");
            h.assertText("(foo (bar) baz)\n");
            h.cursor(0, 0).keys("i<C-q>");
            pressed(h, KeyEvent.VK_ALT_GRAPH, KeyEvent.CHAR_UNDEFINED, altGr);
            pressed(h, KeyEvent.VK_8, ']', altGr);
            typed(h, ']', altGr);
            h.keys("<Esc>");
            h.assertText("](foo (bar) baz)\n");
        } finally {
            h.close();
        }
    }

    // As vim's CTRL-V Tab: a tab, not the Tab command, and '.' types it again.
    @Test
    void vimQuotedTabIsATabAndDotRepeatsIt() {
        for (String quote : new String[] {"<A-q>", "<C-v>"}) {
            EditorHarness h = vim("  (foo)", 6);
            try {
                h.keys("i" + quote + "<Tab><Esc>");
                h.assertText("  (foo\t)\n");
                h.keys(".");
                h.assertText("  (foo\t\t)\n");
            } finally {
                h.close();
            }
        }
    }

    // A command run another way, or a click, ends a Vim quote as it does
    // Alt Q's: the closer typed after it is the ordinary one, swallowed.
    @Test
    void vimACommandOrAClickEndsTheQuote() {
        final String text = "(foo (bar baz)\n(foo (bar baz)";
        for (String quote : new String[] {"<A-q>", "<C-v>"}) {
            EditorHarness h = vim(text, 9);
            try {
                h.keys("i" + quote);
                h.editor().executeCommand("down");
                h.keys(")<Esc>");
                h.assertText(text + "\n");

                h.cursor(0, 9).keys("i" + quote);
                Display display = h.editor().getDisplay();
                h.editor().getDispatcher().mousePressed(new MouseEvent(display, MouseEvent.MOUSE_PRESSED, 0, 0,
                        Display.getGutterWidth(h.buffer()) + 2, 2, 1, false, MouseEvent.BUTTON1));
                h.cursor(0, 9);
                h.keys(")<Esc>");
                h.assertText(text + "\n");
            } finally {
                h.close();
            }
        }
    }

    @Test
    void vimAltQOutsideInsertModeRefusesAndNamesCtrlV() {
        EditorHarness h = vim("abc", 0);
        try {
            h.keys("<A-q>");
            assertTrue(h.status().contains("Ctrl-V"), h.status());
            h.keys("x");
            h.assertText("bc\n");
        } finally {
            h.close();
        }
    }
}
