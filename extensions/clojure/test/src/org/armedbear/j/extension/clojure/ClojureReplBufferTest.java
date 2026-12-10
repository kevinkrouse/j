/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.armedbear.j.ModeList;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.mode.clojure.ClojureModes;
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
    void constructorKeepsReplModeAndSkipsInitialize() {
        // Register the extension's modes in the singleton the way
        // Extensions.load does, so the constructor's getMode() resolves.
        ModeList modes = Editor.getModeList();
        if (modes.getModeFromModeName(ClojureReplMode.NAME) == null)
            modes.register(new ClojureModes());
        // Constructed without setMode: the constructor must assign the REPL
        // mode itself and mark the buffer initialized. A fileless buffer left
        // uninitialized would be clobbered to Plain Text by
        // Buffer.initialize() on activation, losing the REPL keymap (Enter
        // would insert a newline instead of submitting).
        ClojureReplBuffer repl = new ClojureReplBuffer("modeproj");
        try {
            assertInstanceOf(ClojureReplMode.class, repl.getMode(),
                    "constructor assigns the REPL mode");
            assertTrue(repl.initialized(),
                    "buffer marked initialized so initialize() cannot clobber the mode");
        } finally {
            repl.dispose();
        }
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
    void rawStdinTurnsOffLanguageAssists() {
        ClojureReplBuffer repl = newRepl();
        try {
            repl.showPrompt("user");
            assertTrue(repl.getEditInputPolicy().allowsAssists(), "code input gets assists");
            // The real flow: the code input was committed on submit, the
            // eval is tracked, and NEED_INPUT arrives for that request.
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("r");
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.NEED_INPUT, "input> ", false));
            assertEquals(ClojureReplBuffer.InputMode.RAW_STDIN, repl.inputMode());
            assertFalse(repl.getEditInputPolicy().allowsAssists(),
                    "raw stdin gets no completion, pairing, indentation or structural editing");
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
            repl.setEvaluating(true);
            repl.setPendingEvalId("r");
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
    void trimMovesCaretOffRemovedLine() {
        // A tiny cap so the next write trims. The caret sits on a transcript
        // line that the trim unlinks; Region.deleteLines adjusts every editor
        // except the current one, so the buffer must fix the current caret
        // itself or it dangles on a detached Line: the caret freezes, its
        // line number goes stale, and the next edit writes into dead text.
        ClojureReplBuffer repl = new ClojureReplBuffer("trimproj", 10);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 20; i++)
                sb.append("out ").append(i).append('\n');
            repl.transcriptWrite(sb.toString());
            // The caret on the second line: with trim=1 that line is unlinked.
            Line victim = repl.getFirstLine().next();
            editor.setDot(victim, 2);
            repl.transcriptWrite("more output\n");
            Line dotLine = editor.getDotLine();
            boolean linked = false;
            for (Line l = repl.getFirstLine(); l != null; l = l.next())
                if (l == dotLine) {
                    linked = true;
                    break;
                }
            assertTrue(linked, "caret moved off the trimmed line into the live buffer");
            assertEquals(0, editor.getDotLineNumber(),
                    "caret line number is current, not stale");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void transcriptWriteScrollsToShowPrompt() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            // A flood of output larger than the visible window.
            StringBuilder flood = new StringBuilder();
            for (int i = 0; i < 200; i++)
                flood.append("output line ").append(i).append('\n');
            repl.transcriptWrite(flood.toString());
            // The view must have scrolled so the last line (the prompt) is
            // the bottom of the window: the newest output and the prompt are
            // visible, not stranded below the fold.
            Line last = repl.lastLine();
            assertEquals(last, editor.getDisplay().getBottomLine(),
                    "view scrolled to show the prompt after output");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void newPromptPlacesCaretColumnAtPromptEnd() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            // Type a form that ends well past the prompt width.
            editor.insertString("(println \"hi\")");
            int typedCol = editor.getDotCol();
            assertTrue(typedCol > 7, "form ends past the prompt: " + typedCol);
            // The new prompt after eval: the caret must land at the prompt
            // end's column, not stay at the column where Enter was pressed.
            repl.commitInputAsTranscript();
            repl.showPrompt("user");
            int dotCol = editor.getDotCol();
            int caretCol = editor.getDisplay().getAbsoluteCaretCol();
            assertEquals(7, dotCol, "dot at prompt end");
            assertEquals(dotCol, caretCol,
                    "display caret column synced to the dot, not left at " + typedCol);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void lateNeedInputFromAbandonedEvalIsIgnored() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(half-typed");
            // A late NEED_INPUT from an eval abandoned by relink (its
            // pendingEvalId cleared) must not re-point the prompt: that
            // would freeze the half-typed code as transcript without
            // committing it, leaving undo able to edit protected text.
            repl.handleEvent(new NreplSession.Event("c", "s", "abandoned-1",
                    NreplSession.Role.USER, NreplSession.Kind.NEED_INPUT, "stdin> ", false));
            assertTrue(repl.hasLiveInput(), "live input survives a late NEED_INPUT");
            assertEquals(ClojureReplBuffer.InputMode.CODE, repl.inputMode(),
                    "mode stays CODE");
            assertTrue(text(repl).contains("(half-typed"),
                    "half-typed input not frozen into transcript: " + text(repl));
            assertFalse(text(repl).contains("stdin>"),
                    "no raw prompt stacked: " + text(repl));
        } finally {
            h.close();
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
            editor.executeCommand("replEnter");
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
    void expandSelectionOnTheTranscriptGrowsThroughItsBrackets() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.transcriptWrite("{:a [1 2]}\n");
            Editor editor = h.editor();
            // Printed data has no reader view: the word, then each bracket's contents and group.
            editor.setDot(repl.getFirstLine(), 5);
            for (String expected : new String[] {"1", "1 2", "[1 2]", ":a [1 2]", "{:a [1 2]}"}) {
                editor.executeCommand("expandSelection");
                assertEquals(expected, org.armedbear.j.Region.ofSelection(editor).toString());
            }
            assertEquals("{:a [1 2]}\nuser=> ", text(repl), "the transcript is unchanged");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void forceDeleteAcrossTranscriptBoundaryRefused() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(+ 1 2)");
            repl.transcriptWrite("out\n");
            repl.renumber();
            Line transcript = repl.getFirstLine();
            Line input = repl.promptLine();
            // A plain (non-Vim) selection from the protected transcript
            // across the live prompt: force deletion refuses the whole span
            // and must leave the selection itself intact for the user to fix.
            editor.setMark(new Position(transcript, 0));
            editor.setDot(input, input.length());
            String before = text(repl);
            editor.executeCommand("forceDelete");
            assertEquals(before, text(repl), "crossing selection not deleted");
            assertEquals(transcript, editor.getMarkLine(), "mark stays on the transcript");
            assertEquals(0, editor.getMarkOffset());
            assertEquals(input, editor.getDotLine(), "dot stays at the input end");
            assertEquals(input.length(), editor.getDotOffset());
            // Repeated invocation stays refused: the intact selection hits
            // the same boundary check, so nothing is deleted a second time.
            editor.executeCommand("forceDelete");
            assertEquals(before, text(repl), "repeated force deletion still refused");
            assertEquals(transcript, editor.getMarkLine(), "mark still intact after repeat");
            assertEquals(0, editor.getMarkOffset());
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
            editor.executeCommand("replPreviousInput");
            assertEquals("(def a 1)", repl.currentInputSource(),
                    "live input replaced by recall");
            // The prompt is intact.
            String t = text(repl);
            assertTrue(t.startsWith("user=> (def a 1)"), "prompt intact: " + t);
            // Recall next restores the stashed live input.
            editor.executeCommand("replNextInput");
            assertEquals("(+ 9 9)", repl.currentInputSource(),
                    "stashed live input restored");
            editor.executeCommand("shellPreviousInput");
            assertEquals("(def a 1)", repl.currentInputSource());
            editor.executeCommand("shellNextInput");
            assertEquals("(+ 9 9)", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void historyRecallReplacesAColumnSelectionAsOneUndoStep() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.addHistory("(def value 1)");
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(first\n  second\n  third)");
            Line second = repl.promptLine().next();
            editor.setDot(second, 2);
            editor.setMark(new Position(second.next(), 4));
            editor.setColumnSelection(true);
            editor.executeCommand("replPreviousInput");
            assertEquals("(def value 1)", repl.currentInputSource());
            repl.undo();
            assertEquals("(first\n  second\n  third)", repl.currentInputSource());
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
    void showRestoredSnapsCaretIntoLiveInput() throws Exception {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            repl.showPrompt("user");
            // A fresh view restores the caret to offset 0, inside the
            // protected prompt. The REPL must snap it into the live input,
            // or the first keystroke is refused and Enter finds no input.
            h.showBufferRestored(repl);
            Editor editor = h.editor();
            Position dot = editor.getDot();
            assertTrue(dot.getOffset() >= repl.promptOrigin()
                            || dot.getLine() != repl.promptLine(),
                    "caret snapped into live input, offset=" + dot.getOffset());
            // Typing now lands in the input.
            javax.swing.SwingUtilities.invokeAndWait(() -> h.keys("(+ 1 2)"));
            assertTrue(text(repl).contains("(+ 1 2)"),
                    "typing works after restore: " + text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void killMidEvalThenRelinkKeepsTheEvalAlive() throws Exception {
        ClojureReplBuffer repl = newRepl();
        try {
            repl.showPrompt("user");
            repl.relink(); // into the buffer list, as cljShowRepl leaves it
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("r");
            // The user kills the buffer mid-eval (kill-buffer, not the runtime's
            // retire), then reopens it with cljShowRepl while the eval runs.
            repl.kill();
            repl.relink();
            javax.swing.SwingUtilities.invokeAndWait(() -> {});
            assertTrue(repl.isEvaluating(), "the running eval is not abandoned");
            assertFalse(repl.hasLiveInput(), "no code prompt opens over a running eval");
            // The eval then reads stdin: its NEED_INPUT must still be honored,
            // or the server blocks forever and the next submit hangs.
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.NEED_INPUT, "stdin> ", false));
            assertEquals(ClojureReplBuffer.InputMode.RAW_STDIN, repl.inputMode());
            assertTrue(repl.hasLiveInput(), "the raw-stdin prompt opens");
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.DONE, null, false));
            assertFalse(repl.isEvaluating());
            assertEquals(ClojureReplBuffer.InputMode.CODE, repl.inputMode());
            assertTrue(text(repl).endsWith("??=> "),
                    "one code prompt after DONE, its namespace still unknown: " + text(repl));
        } finally {
            repl.dispose();
        }
    }

    @Test
    void promptShowsAnExplicitUnknownNamespaceBeforeAnyObservation() {
        ClojureReplBuffer repl = newRepl();
        try {
            assertNull(repl.currentNamespace(), "no namespace before server metadata");
            repl.showPrompt(repl.currentNamespace());
            assertEquals("??=> ", text(repl), "never a hard-coded user prompt");
            assertEquals(5, repl.promptOrigin());
            repl.commitInputAsTranscript();
            repl.observeDialect(Dialect.CLJ);
            repl.showPrompt(repl.currentNamespace());
            assertEquals("?? [clj]=> ", repl.promptLine().getText());
        } finally {
            repl.dispose();
        }
    }

    @Test
    void persistentNamespaceEventUpdatesTheNextPrompt() {
        ClojureReplBuffer repl = newRepl();
        try {
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.NAMESPACE, "demo.core", true));
            assertEquals("demo.core", repl.currentNamespace());
            // An explicit-namespace eval reports its own ns; it never moves the session.
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.NAMESPACE, "other", false));
            assertEquals("demo.core", repl.currentNamespace());
            repl.setPendingEvalId("r");
            repl.setEvaluating(true);
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.DONE, null, false));
            assertEquals("demo.core=> ", repl.promptLine().getText());
        } finally {
            repl.dispose();
        }
    }

    @Test
    void sessionReplacedResetsTheNamespaceToUnknown() {
        ClojureReplBuffer repl = newRepl();
        try {
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.NAMESPACE, "demo.core", true));
            repl.sessionReplaced();
            assertNull(repl.currentNamespace(), "the old session's namespace is not carried over");
            repl.showPrompt(repl.currentNamespace());
            assertEquals("??=> ", repl.promptLine().getText());
        } finally {
            repl.dispose();
        }
    }

    @Test
    void submitAndDoneReReadTheSessionNamespaceWithoutAnEvent() throws Exception {
        java.lang.reflect.Field field = ClojureExtension.class.getDeclaredField("runtime");
        field.setAccessible(true);
        Object previous = field.get(null);
        // Queued deliveries are never drained: the buffer sees no NAMESPACE
        // event, so only the re-read can tell it what the session learned.
        java.util.List<Runnable> undelivered = new java.util.ArrayList<>();
        try (FakeNreplServer server = new FakeNreplServer();
             ClojureRuntime runtime = new ClojureRuntime(undelivered::add, 100)) {
            field.set(null, runtime);
            NreplSession session = runtime.connect("ns-reread", server.endpoint());
            session.ready().toCompletableFuture().get(5, java.util.concurrent.TimeUnit.SECONDS);
            ClojureReplBuffer repl = runtime.replConsole("ns-reread").orElseThrow();
            repl.setMode(ClojureReplMode.create(90520));
            assertNull(repl.currentNamespace());
            // Submission re-reads the handshake's current-ns.
            repl.setEvaluating(true);
            repl.setPendingEvalId("r1");
            assertEquals("start-user", repl.currentNamespace());
            // The session learns a namespace from an eval reply; DONE re-reads it.
            NreplSession.Request eval = session.eval(NreplSession.Role.USER,
                    new NreplSession.Evaluation("(in-ns 'demo)"));
            server.send(FakeNreplServer.reply(server.next("eval"),
                    java.util.Map.of("ns", "demo", "value", "#namespace[demo]", "status", List.of("done"))));
            eval.result().toCompletableFuture().get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("start-user", repl.currentNamespace(), "no event delivered yet");
            repl.handleEvent(new NreplSession.Event("c", "s", "r1",
                    NreplSession.Role.USER, NreplSession.Kind.DONE, null, false));
            assertEquals("demo", repl.currentNamespace());
            assertTrue(repl.promptLine().getText().startsWith("demo"), repl.promptLine().getText());
            // A load clears the session namespace without an event; the
            // completion re-read makes the next prompt unknown.
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("r2");
            session.loadFile(NreplSession.Role.USER, "(ns elsewhere)", "/tmp/elsewhere.clj", "elsewhere.clj");
            server.next("load-file");
            assertEquals("demo", repl.currentNamespace());
            repl.handleEvent(new NreplSession.Event("c", "s", "r2",
                    NreplSession.Role.USER, NreplSession.Kind.DONE, null, false));
            assertNull(repl.currentNamespace(), "unknown until authoritative metadata arrives");
            assertTrue(repl.promptLine().getText().startsWith("??"), repl.promptLine().getText());
        } finally {
            field.set(null, previous);
        }
    }

    @Test
    void relinkOfAnIdleReplWithoutInputShowsAPrompt() throws Exception {
        ClojureReplBuffer repl = newRepl();
        try {
            assertFalse(repl.hasLiveInput());
            repl.relink();
            javax.swing.SwingUtilities.invokeAndWait(() -> {});
            assertTrue(repl.hasLiveInput(), "an idle REPL comes back editable");
        } finally {
            repl.dispose();
        }
    }

    @Test
    void outputDuringAnEvalIsCappedAndScrolled() {
        ClojureReplBuffer repl = new ClojureReplBuffer("capproj", 20);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            // Submitted: no live input while the eval prints.
            repl.commitInputAsTranscript();
            for (int i = 0; i < 500; i++)
                repl.transcriptWrite("line " + i + "\n");
            assertTrue(repl.getLineCount() <= 20, "cap enforced during the eval: " + repl.getLineCount());
            assertTrue(text(repl).contains("line 499"), "the newest output is kept");
            assertEquals(repl.lastLine(), h.editor().getDisplay().getBottomLine(),
                    "the view follows the output while the eval runs");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void trimNeverUnlinksThePromptWhenInputFillsTheCap() {
        ClojureReplBuffer repl = new ClojureReplBuffer("bigproj", 5);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.transcriptWrite("banner\n");
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            // A paste longer than the cap, then async output.
            editor.insertString("(do\n 1\n 2\n 3\n 4\n 5\n 6)");
            repl.transcriptWrite("out\n");
            Line prompt = repl.promptLine();
            boolean linked = false;
            for (Line l = repl.getFirstLine(); l != null; l = l.next())
                linked |= l == prompt;
            assertTrue(linked, "the prompt line is still in the buffer");
            assertTrue(prompt.getText().startsWith("user=> "), "prompt text intact: " + prompt.getText());
            assertEquals("(do\n 1\n 2\n 3\n 4\n 5\n 6)", repl.currentInputSource(), "input untouched");
            assertTrue(editor.checkEditAllowed(prompt, 7, prompt, 7), "the input is still editable");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void stampAndShiftCannotChangeProtectedTranscriptOrPrompt() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.transcriptWrite("transcript\n");
            Editor editor = h.editor();
            editor.setDot(repl.getFirstLine(), 0);
            String before = text(repl);
            org.armedbear.j.EditCommands.stamp(editor);
            assertEquals(before, text(repl));
            org.armedbear.j.Lines.shift(editor, repl.promptLine(), repl.promptLine(), 2);
            assertEquals(before, text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void movingInputAcrossProtectedPromptIsAtomic() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), 7);
            editor.insertString("(do\n  42)");
            repl.renumber();
            String before = text(repl);
            assertFalse(org.armedbear.j.Lines.moveLines(editor, 2, 2, 0));
            assertEquals(before, text(repl));
            assertEquals("(do\n  42)", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void vimNormalModeDoesNotTypeQOrClearInputOnEscape() throws Exception {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create().vim();
        try {
            repl.setProperty(org.armedbear.j.Property.EDIT_MODE, "vim");
            h.showBuffer(repl);
            repl.showPrompt("user");
            h.editor().setDot(repl.promptLine(), 7);
            h.editor().insertString("(+ 1 2)");
            String before = text(repl);
            javax.swing.SwingUtilities.invokeAndWait(() -> h.keys("qa<Esc>"));
            assertEquals(before, text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void vimCharacterwiseIndentCannotShiftThePrompt() throws Exception {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create().vim();
        try {
            repl.setProperty(org.armedbear.j.Property.EDIT_MODE, "vim");
            h.showBuffer(repl);
            repl.showPrompt("user");
            h.editor().setDot(repl.promptLine(), 7);
            h.editor().insertString("abc");
            h.editor().setDot(repl.promptLine(), 7);
            String before = text(repl);
            javax.swing.SwingUtilities.invokeAndWait(() -> h.keys("v>"));
            assertEquals(before, text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void expansionCannotReplaceTextInTheTranscript() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.transcriptWrite("foobar foo\n");
            Editor editor = h.editor();
            editor.setDot(repl.getFirstLine(), 10);
            String before = text(repl);
            org.armedbear.j.Expansion.expand();
            assertEquals(before, text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void repeatedNeedInputPreservesThePendingRawInput() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("eval");
            NreplSession.Event need = new NreplSession.Event("c", "s", "eval",
                    NreplSession.Role.USER, NreplSession.Kind.NEED_INPUT, "stdin> ", false);
            repl.handleEvent(need);
            h.editor().setDot(repl.promptLine(), repl.promptOrigin());
            h.editor().insertString("unfinished");
            Line prompt = repl.promptLine();
            repl.handleEvent(need);
            assertSame(prompt, repl.promptLine());
            assertEquals("unfinished", repl.currentInputSource());
            assertTrue(repl.isEvaluating());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void rawEnterFromTranscriptCannotSubmitOrDiscardLiveInput() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("eval");
            repl.handleEvent(new NreplSession.Event("c", "s", "eval",
                    NreplSession.Role.USER, NreplSession.Kind.NEED_INPUT, "stdin> ", false));
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("unfinished");
            String before = text(repl);
            editor.setDot(repl.getFirstLine(), 0);
            editor.executeCommand("replEnter");
            assertEquals(before, text(repl));
            assertEquals("unfinished", repl.currentInputSource());
            assertTrue(repl.isEvaluating());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void directSeparatorAndNumberEditsCannotMutateTranscript() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.transcriptWrite("version 41\n");
            Editor editor = h.editor();
            Line transcript = repl.getFirstLine();
            editor.setDot(transcript, 8);
            String before = text(repl);
            org.armedbear.j.EditCommands.insertLineSeparator(editor);
            assertEquals(before, text(repl));
            org.armedbear.j.NumberCommands.add(editor, transcript, 8, -1, 1, false);
            assertEquals(before, text(repl));
            editor.setDot(transcript, transcript.length());
            org.armedbear.j.EditCommands.deleteLineSeparator(editor);
            assertEquals(before, text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void twoEditorsShareRawInputBoundaryDuringEvaluation() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness first = EditorHarness.create();
        EditorHarness second = EditorHarness.create();
        try {
            first.showBuffer(repl);
            second.showBuffer(repl);
            repl.showPrompt("user");
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("eval");
            repl.handleEvent(new NreplSession.Event("c", "s", "eval",
                    NreplSession.Role.USER, NreplSession.Kind.NEED_INPUT, "stdin> ", false));
            Editor a = first.editor();
            Editor b = second.editor();
            a.setDot(repl.promptLine(), repl.promptOrigin());
            a.insertString("\"(");
            b.setDot(repl.promptLine(), repl.promptLine().length());
            b.insertString("\t");
            assertEquals("\"(\t", repl.currentInputSource());
            String before = text(repl);
            a.setDot(repl.getFirstLine(), 0);
            a.setMark(new Position(repl.promptLine(), repl.promptOrigin() + 1));
            a.insertString("replacement");
            assertEquals(before, text(repl));
            assertEquals("\"(\t", repl.currentInputSource());
            assertTrue(repl.isEvaluating());
        } finally {
            first.close();
            second.close();
            repl.dispose();
        }
    }

    @Test
    void numericChangeRejectsMixedSelectionBeforeEditingAnyLine() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.transcriptWrite("version 41\n");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(inc 1)");
            String before = text(repl);
            editor.setMark(new Position(repl.getFirstLine(), 0));
            org.armedbear.j.NumberCommands.incrementNumber();
            assertEquals(before, text(repl));
            repl.undo();
            assertEquals("", repl.currentInputSource(), "rejection must not add an undo entry");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void vimRefusedCaseChangeAndLinewisePutPreserveRedo() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create().vim();
        try {
            repl.setProperty(Property.EDIT_MODE, "vim");
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("abc");
            repl.undo();
            assertTrue(repl.canRedo());
            editor.setDot(repl.promptLine(), 0);
            h.keys("~");
            assertTrue(repl.canRedo(), "refused case change must not discard redo");
            org.armedbear.j.vim.VimRegisters.getInstance().yanked((char) 0, "line\n",
                    org.armedbear.j.vim.VimRegisters.Type.LINEWISE);
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            h.keys("P");
            assertTrue(repl.canRedo(), "refused linewise put must not discard redo");
            assertEquals("user=> ", text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void vimVisualPutAcrossPromptPreservesRegisterAndInput() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create().vim();
        try {
            repl.setProperty(Property.EDIT_MODE, "vim");
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("abc");
            org.armedbear.j.vim.VimRegisters registers = org.armedbear.j.vim.VimRegisters.getInstance();
            registers.yanked((char) 0, "keep", org.armedbear.j.vim.VimRegisters.Type.CHARWISE);
            editor.setDot(repl.promptLine(), repl.promptOrigin() + 1);
            String before = text(repl);
            h.keys("v0p");
            assertEquals(before, text(repl));
            assertEquals("keep", registers.get(org.armedbear.j.vim.VimRegisters.UNNAMED).text());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void refusedProgrammaticRangeKeepsCaretInEditableInput() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("abc");
            int caret = editor.getDotOffset();
            editor.deleteRegion(new Position(repl.promptLine(), 0),
                    new Position(repl.promptLine(), repl.promptOrigin() + 1));
            assertEquals(caret, editor.getDotOffset());
            assertNull(editor.getMark());
            assertEquals("abc", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void vimJoinWorksAtTheFirstInputLine() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create().vim();
        try {
            repl.setProperty(Property.EDIT_MODE, "vim");
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("first\nsecond");
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            h.keys("J");
            assertEquals("first second", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void vimCountedInsertCanReplayConsecutiveNewlines() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create().vim();
        try {
            repl.setProperty(Property.EDIT_MODE, "vim");
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(do");
            repl.getMode().getKeyMap().mapKey(java.awt.event.KeyEvent.VK_ENTER, 0, "newline");
            editor.setDot(repl.promptLine(), repl.promptLine().length() - 1);
            h.keys("3a<Enter><Esc>");
            assertEquals("(do\n\n\n", repl.currentInputSource(), "status: " + h.status());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void vimCodeReplayDoesNotInterpretControlDAsRawInputAction() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create().vim();
        org.armedbear.j.KeyMap rawMap = null;
        try {
            repl.setProperty(Property.EDIT_MODE, "vim");
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            h.keys("A<C-d>x<Esc>");
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("eval");
            repl.handleEvent(new NreplSession.Event("c", "s", "eval",
                    NreplSession.Role.USER, NreplSession.Kind.NEED_INPUT, "stdin> ", false));
            // A visible edit substitutes for the raw EOF command, so the
            // assertion detects whether replay used the raw-only binding.
            rawMap = repl.getMode().getInsertKeyMap(repl);
            rawMap.mapKey(java.awt.event.KeyEvent.VK_D, java.awt.event.KeyEvent.CTRL_MASK, "newline");
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            h.keys(".");
            assertEquals("x", repl.currentInputSource());
        } finally {
            if (rawMap != null)
                rawMap.mapKey(java.awt.event.KeyEvent.VK_D, java.awt.event.KeyEvent.CTRL_MASK, "replEof");
            h.close();
            repl.dispose();
        }
    }

    @Test
    void refusedJoinDoesNotMoveCaretOrDiscardRedo() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.transcriptWrite("transcript\n");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("input");
            repl.undo();
            assertTrue(repl.canRedo());
            Line transcript = repl.getFirstLine();
            editor.setDot(transcript, 2);
            String before = text(repl);
            org.armedbear.j.Lines.join(editor, 1, false);
            assertEquals(before, text(repl));
            assertSame(transcript, editor.getDotLine());
            assertEquals(2, editor.getDotOffset());
            assertTrue(repl.canRedo());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void incompleteCodeNewlineIndentsButMultilineStringDoesNot() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.setProperty(Property.USE_TABS, false);
            repl.setProperty(Property.RESTRICT_CARET, true);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(let [x 1");
            editor.executeCommand("replEnter");
            assertEquals("(let [x 1\n             ", repl.currentInputSource());
            repl.undo();
            assertEquals("(let [x 1", repl.currentInputSource());
            editor.setMark(null);
            editor.setDot(repl.promptLine(), repl.promptLine().length());
            editor.insertString(" \"text");
            editor.executeCommand("replEnter");
            assertEquals("(let [x 1 \"text\n", repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void replKeysDriveClojureCodeInputThroughGenericCommands() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.setProperty(Property.USE_TABS, false);
            repl.setProperty(Property.RESTRICT_CARET, true);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(let [x 1");
            // Enter (replEnter) on an incomplete form inserts a local newline
            // indented through the source view.
            h.keys("<Enter>");
            String first = "(let [x 1\n";
            String afterEnter = repl.currentInputSource();
            assertTrue(afterEnter.startsWith(first), "local newline: " + afterEnter);
            String indent = afterEnter.substring(first.length());
            assertFalse(indent.isEmpty(), "continuation line indented");
            assertTrue(indent.isBlank(), "indentation only: '" + indent + "'");
            assertTrue(repl.history().isEmpty(), "incomplete input not submitted");
            // Tab (replTab) reindents an unindented continuation line.
            Line continuation = repl.promptLine().next();
            editor.insertString("y");
            editor.setDot(continuation, 0);
            editor.setMark(new Position(continuation, indent.length()));
            editor.deleteRegion();
            editor.setMark(null);
            assertEquals(first + "y", repl.currentInputSource());
            editor.setDot(continuation, 0);
            h.keys("<Tab>");
            assertEquals(first + indent + "y", repl.currentInputSource());
            editor.setDot(continuation, 0);
            editor.setMark(new Position(continuation, indent.length()));
            editor.deleteRegion();
            editor.setMark(null);
            editor.setDot(continuation, 0);
            editor.executeCommand("shellTab");
            assertEquals(first + indent + "y", repl.currentInputSource());
            // Ctrl-J (replNewline) never submits, even a complete form.
            editor.setDot(continuation, continuation.length());
            editor.insertString("] x)");
            String complete = repl.currentInputSource();
            h.keys("<C-j>");
            assertTrue(repl.currentInputSource().startsWith(complete + "\n"),
                    "Ctrl-J inserts a newline: " + repl.currentInputSource());
            assertTrue(repl.history().isEmpty(), "Ctrl-J does not submit");
            repl.undo();
            assertEquals(complete, repl.currentInputSource());
            // Enter on the complete form at the end of input submits it.
            editor.setMark(null);
            editor.setDot(repl.lastLine(), repl.lastLine().length());
            h.keys("<Enter>");
            assertEquals(List.of(complete), repl.history());
            assertTrue(text(repl).contains("(not connected)"), "submitted: " + text(repl));
            assertEquals("", repl.currentInputSource(), "a fresh prompt is live");
            // Ctrl-P / Ctrl-N (replPreviousInput / replNextInput) recall history.
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(+ 9 9)");
            h.keys("<C-p>");
            assertEquals(complete, repl.currentInputSource());
            h.keys("<C-n>");
            assertEquals("(+ 9 9)", repl.currentInputSource());
            // Ctrl-D (replEof) outside raw stdin reports instead of editing.
            String before = text(repl);
            h.keys("<C-d>");
            assertEquals("Not waiting for input", h.status());
            assertEquals(before, text(repl));
            // Ctrl-Alt-C (replInterrupt) reaches the session interrupt.
            h.keys("<C-A-c>");
            assertEquals("Not connected", h.status());
            assertEquals(before, text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void replCommandsKeepRawStdinSemantics() {
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.addHistory("(def a 1)");
            repl.showPrompt("user");
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("eval");
            repl.handleEvent(new NreplSession.Event("c", "s", "eval",
                    NreplSession.Role.USER, NreplSession.Kind.NEED_INPUT, "stdin> ", false));
            assertEquals(ClojureReplBuffer.InputMode.RAW_STDIN, repl.inputMode());
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            // Tab is a literal tab in raw stdin, never a reindent.
            editor.executeCommand("replTab");
            assertEquals("\t", repl.currentInputSource());
            // History recall does not apply to runtime input.
            editor.executeCommand("replPreviousInput");
            assertEquals("Raw input: no history recall", h.status());
            assertEquals("\t", repl.currentInputSource());
            // EOF requires an empty raw input.
            editor.executeCommand("replEof");
            assertEquals("Clear input before sending EOF", h.status());
            assertEquals("\t", repl.currentInputSource());
            repl.undo();
            assertEquals("", repl.currentInputSource());
            // Without a session neither EOF nor the raw line is sent, and the
            // raw prompt stays live.
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.executeCommand("replEof");
            assertEquals("Not connected", h.status());
            assertTrue(repl.hasLiveInput());
            assertEquals(ClojureReplBuffer.InputMode.RAW_STDIN, repl.inputMode());
            editor.insertString("line");
            editor.executeCommand("replEnter");
            assertEquals("Not connected", h.status());
            assertEquals("line", repl.currentInputSource());
            assertTrue(repl.isEvaluating());
        } finally {
            h.close();
            repl.dispose();
        }
    }
}
