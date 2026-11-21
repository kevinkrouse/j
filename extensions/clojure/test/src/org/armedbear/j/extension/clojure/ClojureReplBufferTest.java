/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;

/**
 * Exercises the protected interactive REPL: the live input boundary, the
 * transcript-write path that inserts output above the input while rebasing
 * the pending undo records, the edit policy that confines edits to the live
 * input, and history recall.
 */
public class ClojureReplBufferTest {

    private static String text(Buffer buffer) {
        StringBuilder sb = new StringBuilder();
        Line line = buffer.getFirstLine();
        while (line != null) {
            sb.append(line.getText());
            if (line.next() != null)
                sb.append('\n');
            line = line.next();
        }
        return sb.toString();
    }

    private static ClojureReplBuffer newRepl() {
        ClojureReplBuffer repl = new ClojureReplBuffer("testproj");
        repl.setMode(ClojureReplMode.create(90500));
        return repl;
    }

    @Test
    void showPromptCreatesLiveEditableInput() {
        ClojureReplBuffer repl = newRepl();
        try {
            repl.showPrompt("user");
            assertTrue(repl.hasLiveInput());
            assertEquals(7, repl.promptOrigin(), "user=> is 7 columns");
            assertEquals("user=> ", text(repl));
        } finally {
            repl.dispose();
        }
    }

    @Test
    void transcriptWriteAboveInputMovesInputDownAndPreservesCaret() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(+ 1 2\n   42)");
            repl.renumber();
            Line caretLineBefore = editor.getDotLine();
            int lineBefore = caretLineBefore.lineNumber();
            // Asynchronous output arrives above the input.
            repl.transcriptWrite("out1\nout2\n");
            // The caret stays on the same input line; that line moved down by 2.
            assertSame(caretLineBefore, editor.getDotLine(),
                    "caret stays on the same input line");
            assertEquals(lineBefore + 2, editor.getDotLine().lineNumber(),
                    "the input line moved down by the transcript height");
            assertEquals("(+ 1 2\n   42)", repl.currentInputSource(),
                    "input text unchanged");
            // The transcript is above the prompt.
            String t = text(repl);
            assertTrue(t.startsWith("out1\nout2\nuser=> "), "transcript above prompt: " + t);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void undoAfterTranscriptWriteRemovesOnlyTypedText() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            // insertString records its own undo entry.
            editor.insertString("(def x\n  42)");
            // Output arrives above the input.
            repl.transcriptWrite("banner\n");
            // Undo the typed input.
            repl.undo();
            // The typed text is gone; the transcript and prompt remain.
            String t = text(repl);
            assertEquals("banner\nuser=> ", t, "only the typed text was undone: " + t);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void redoAfterTranscriptWriteRestoresTypedText() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(def x\n  42)");
            repl.transcriptWrite("banner\n");
            repl.undo();
            repl.redo();
            String t = text(repl);
            assertEquals("banner\nuser=> (def x\n  42)", t,
                    "redo restored the typed text: " + t);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void editPolicyRejectsEditingTranscript() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.transcriptWrite("out\n");
            Editor editor = h.editor();
            // The transcript line is the first line; editing it must be refused.
            Line transcript = repl.getFirstLine();
            editor.setDot(transcript, 0);
            assertFalse(editor.checkEditAllowed(transcript, 0, transcript, 1),
                    "editing the transcript is refused");
            // The live input (at or after the prompt origin) is editable.
            assertTrue(editor.checkEditAllowed(repl.promptLine(), 7, repl.promptLine(), 7),
                    "editing the live input is allowed");
            // The prompt text itself (before the origin) is protected.
            assertFalse(editor.checkEditAllowed(repl.promptLine(), 0, repl.promptLine(), 0),
                    "editing the prompt text is refused");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void rawStdinSwitchesPolicyMode() {
        ClojureReplBuffer repl = newRepl();
        try {
            repl.showPrompt("user");
            assertEquals(org.armedbear.j.EditInputPolicy.Mode.CODE,
                    repl.getEditInputPolicy().mode());
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.NEED_INPUT, "input> ", false));
            assertEquals(ClojureReplBuffer.InputMode.RAW_STDIN, repl.inputMode());
            assertEquals(org.armedbear.j.EditInputPolicy.Mode.RAW_STDIN,
                    repl.getEditInputPolicy().mode());
            assertFalse(repl.getEditInputPolicy().allowsPairing());
            assertFalse(repl.getEditInputPolicy().allowsIndentation());
            assertFalse(repl.getEditInputPolicy().allowsCompletion());
        } finally {
            repl.dispose();
        }
    }

    @Test
    void doneEventRestoresCodeModeAndShowsPrompt() {
        ClojureReplBuffer repl = newRepl();
        try {
            repl.showPrompt("user");
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("r");
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.DONE, null, false));
            assertFalse(repl.isEvaluating());
            assertEquals(ClojureReplBuffer.InputMode.CODE, repl.inputMode());
            assertTrue(repl.hasLiveInput());
        } finally {
            repl.dispose();
        }
    }

    @Test
    void strayDoneWithNoTrackedEvalIsIgnored() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(half-typed");
            // An idle interrupt's DONE (no eval tracked) must not commit the
            // half-typed live input.
            repl.handleEvent(new NreplSession.Event("c", "s", "interrupt-1",
                    NreplSession.Role.USER, NreplSession.Kind.DONE, null, false));
            assertTrue(repl.hasLiveInput(), "live input survives a stray DONE");
            assertTrue(text(repl).contains("(half-typed"),
                    "half-typed input not frozen into transcript: " + text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void needInputCreatesLiveEditableRawStdin() {
        ClojureReplBuffer repl = newRepl();
        try {
            repl.showPrompt("user");
            repl.commitInputAsTranscript();
            // NEED_INPUT arrives with no live input: it must create one.
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.NEED_INPUT, "stdin> ", false));
            assertTrue(repl.hasLiveInput(), "raw stdin prompt is live input");
            assertEquals(7, repl.promptOrigin(), "stdin> is 7 columns");
            assertEquals(ClojureReplBuffer.InputMode.RAW_STDIN, repl.inputMode());
            String t = text(repl);
            assertTrue(t.endsWith("stdin> "), "raw prompt at end: " + t);
        } finally {
            repl.dispose();
        }
    }

    @Test
    void committedInputLineIsTerminatedSoOutputDoesNotGlue() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(+ 1 2)");
            repl.commitInputAsTranscript();
            // Output during evaluation appends on its own line.
            repl.transcriptWrite("3\n");
            String t = text(repl);
            assertEquals("user=> (+ 1 2)\n3\n", t, "output not glued to input: " + t);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void undoAfterSubmitIsDiscarded() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(def x 1)");
            repl.commitInputAsTranscript();
            // Undo after commit must not touch the committed transcript.
            repl.undo();
            String t = text(repl);
            assertEquals("user=> (def x 1)\n", t, "committed input survives undo: " + t);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void emptySubmitKeepsPrompt() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            // Enter on empty input: no commit, prompt stays live.
            ClojureReplCommands.enter();
            assertTrue(repl.hasLiveInput(), "empty submit keeps the live prompt");
            assertEquals("user=> ", text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void promptLineSurvivesUndoOfMultilineInput() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            // A multi-line insert whose undo replaces the prompt line with a copy.
            editor.insertString("(defn f\n  [x]\n  x)");
            Line promptBefore = repl.promptLine();
            repl.undo();
            // The prompt must still be live and editable. Undo replaced the
            // line with a copy, so the field re-anchors to the live line in
            // the buffer, not the detached original.
            assertTrue(repl.hasLiveInput(), "still has live input after undo");
            assertNotSame(promptBefore, repl.promptLine(),
                    "undo replaced the line; the field re-anchored to the copy");
            assertSame(repl.getLine(promptBefore.lineNumber()), repl.promptLine(),
                    "the field points at the live buffer line at the prompt's number");
            // The prompt line is still editable at the origin.
            assertTrue(editor.checkEditAllowed(repl.promptLine(), 7, repl.promptLine(), 7),
                    "prompt still editable after undo");
            // The prompt text is intact.
            String t = text(repl);
            assertTrue(t.startsWith("user=> "), "prompt intact after undo: " + t);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void promptLineSurvivesRedoOfMultilineInput() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(defn f\n  [x]\n  x)");
            repl.undo();
            repl.redo();
            assertTrue(repl.hasLiveInput(), "still has live input after redo");
            assertTrue(editor.checkEditAllowed(repl.promptLine(), 7, repl.promptLine(), 7),
                    "prompt still editable after redo");
            String t = text(repl);
            assertTrue(t.contains("(defn f"), "redo restored the input: " + t);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void commentRegionRefusedOnTranscript() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.transcriptWrite("out\n");
            Editor editor = h.editor();
            // The caret on the transcript line: F11 must not comment it.
            Line transcript = repl.getFirstLine();
            editor.setDot(transcript, 0);
            org.armedbear.j.IndentCommands.commentRegion(editor);
            assertEquals("out\nuser=> ", text(repl),
                    "transcript not commented: " + text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void historyRecallWalksBackAndForth() {
        ClojureReplBuffer repl = newRepl();
        try {
            repl.addHistory("(def a 1)");
            repl.addHistory("(def b 2)");
            repl.showPrompt("user");
            assertEquals("(def b 2)", repl.recallPrevious());
            assertEquals("(def a 1)", repl.recallPrevious());
            assertNull(repl.recallPrevious(), "no earlier than the oldest");
            assertEquals("(def b 2)", repl.recallNext());
            assertEquals("", repl.recallNext(), "the stashed live input is restored");
            assertNull(repl.recallNext(), "no later than the newest");
        } finally {
            repl.dispose();
        }
    }

    @Test
    void historyCollapsesConsecutiveDuplicates() {
        ClojureReplBuffer repl = newRepl();
        try {
            repl.addHistory("(+ 1 1)");
            repl.addHistory("(+ 1 1)");
            repl.addHistory("(+ 2 2)");
            assertEquals(2, repl.history().size());
        } finally {
            repl.dispose();
        }
    }

    @Test
    void recallReplacesLiveInputThroughEditor() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.addHistory("(def a 1)");
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(+ 9 9)");
            // Recall the previous input; the live text is replaced.
            ClojureReplCommands.previousInput();
            assertEquals("(def a 1)", repl.currentInputSource(),
                    "live input replaced by recall");
            // The prompt is intact.
            String t = text(repl);
            assertTrue(t.startsWith("user=> (def a 1)"), "prompt intact: " + t);
            // Recall next restores the stashed live input.
            ClojureReplCommands.nextInput();
            assertEquals("(+ 9 9)", repl.currentInputSource(),
                    "stashed live input restored");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void commitInputReturnsPromptFreeSource() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(+ 1\n   2)");
            String source = repl.commitInputAsTranscript();
            assertEquals("(+ 1\n   2)", source,
                    "prompt-free source with continuation verbatim");
            assertFalse(repl.hasLiveInput(), "no live input after commit");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void qIsTypedNotCloseInRepl() throws Exception {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            // q in the REPL types into the live input; it must not kill the
            // session the way it closes help and output.
            javax.swing.SwingUtilities.invokeAndWait(() -> h.keys("q"));
            assertTrue(Editor.getBufferList().contains(repl), "REPL survives q");
            assertTrue(repl.hasLiveInput(), "live input survives q");
            assertTrue(text(repl).contains("q"), "q typed into input: " + text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void escapeClearsInputNotClose() throws Exception {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(+ 1 2)");
            javax.swing.SwingUtilities.invokeAndWait(() -> h.keys("<Esc>"));
            assertTrue(Editor.getBufferList().contains(repl), "REPL survives Escape");
            assertTrue(repl.hasLiveInput(), "live input survives Escape");
            // The typed code is cleared back to the bare prompt.
            assertEquals("user=> ", text(repl), "input cleared by Escape: " + text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void relinkAfterKillRestoresLiveInput() throws Exception {
        ClojureReplBuffer repl = newRepl();
        try {
            repl.showPrompt("user");
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("r");
            // Killed mid-eval: no live input.
            repl.retire();
            assertFalse(repl.hasLiveInput(), "no live input while retired");
            repl.relink();
            // The deferred prompt restore lands on the EDT.
            javax.swing.SwingUtilities.invokeAndWait(() -> {});
            assertTrue(repl.hasLiveInput(), "live input restored after relink");
            assertFalse(repl.isEvaluating(), "abandoned eval cleared");
            // A late DONE for the abandoned eval must not double-commit.
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.DONE, null, false));
            assertTrue(repl.hasLiveInput(), "live input intact after late DONE");
        } finally {
            repl.dispose();
        }
    }
}
