/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import javax.swing.undo.CompoundEdit;
import org.armedbear.j.Buffer;
import org.armedbear.j.EditCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.SimpleEdit;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;

/**
 * A transcript write splices output lines above the live input without an
 * undo record, so every pending undo record that describes the input must be
 * rebased by the inserted line count: its saved line numbers and its saved
 * whole-buffer line counts, in both its undo and its redo state, including
 * records nested inside compound edits. Each test here types one kind of
 * edit (so one kind of undo record is pending), lets asynchronous output
 * shift the input down, and checks that undo still applies to exactly the
 * right text. A trim of old transcript lines shifts the input back up, the
 * same rebase with a negative delta.
 */
public class ClojureReplUndoRebaseTest {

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

    /** The protected prompt text, read from the buffer rather than assumed. */
    private static String prompt(ClojureReplBuffer repl) {
        return repl.promptLine().getText().substring(0, repl.promptOrigin());
    }

    private static ClojureReplBuffer newRepl() {
        ClojureReplBuffer repl = new ClojureReplBuffer("undorebaseproj");
        repl.setMode(ClojureReplMode.create(90540));
        return repl;
    }

    @Test
    void typedCharacterUndoAppliesToRebasedLine() {
        // insertChar records an UndoLineEdit; consecutive typing on one line
        // merges into it by its saved line number. That number, and the
        // saved states, must move down with the input: typing after the
        // write still joins the same record, and undo restores the line
        // where the input now is.
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(+ 1\n  2)");
            Line second = repl.promptLine().next();
            editor.setDot(second, 2);
            editor.moveCaretToDotCol();
            editor.insertChar('x');
            editor.insertChar('y');
            repl.transcriptWrite("out1\nout2\n");
            editor.insertChar('z');
            assertEquals("(+ 1\n  xyz2)", repl.currentInputSource());
            repl.undo();
            assertEquals("(+ 1\n  2)", repl.currentInputSource(),
                    "undo removed exactly the characters typed on the moved line");
            repl.undo();
            assertEquals("", repl.currentInputSource(),
                    "the earlier insert undoes next");
            assertEquals("out1\nout2\n" + prompt(repl), text(repl),
                    "the transcript is untouched by the undos");
            repl.redo();
            repl.redo();
            assertEquals("(+ 1\n  xyz2)", repl.currentInputSource(),
                    "redo replays both records at the moved lines");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void backspaceUndoRestoresDeletedCharAfterTranscriptWrite() {
        // Backspace records an UndoLineEdit whose pre-state holds the longer
        // line text at the pre-write line number.
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(+ 1 2)");
            editor.setDot(repl.promptLine(), repl.promptOrigin() + 6);
            editor.moveCaretToDotCol();
            EditCommands.backspace(editor);
            assertEquals("(+ 1 )", repl.currentInputSource());
            repl.transcriptWrite("out\n");
            repl.undo();
            assertEquals("(+ 1 2)", repl.currentInputSource(),
                    "undo restored the deleted character on the moved line");
            assertTrue(text(repl).startsWith("out\n" + prompt(repl) + "(+ 1 2)"),
                    "transcript intact: " + text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void deleteRegionUndoRestoresDeletedTextAfterTranscriptWrite() {
        // A region deletion records an UndoDeleteRegion with saved line
        // numbers on both sides of the deleted text.
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(+ 1 2)");
            Line input = repl.promptLine();
            int origin = repl.promptOrigin();
            editor.deleteRegion(new Position(input, origin + 6), new Position(input, origin + 7));
            assertEquals("(+ 1 2", repl.currentInputSource());
            repl.transcriptWrite("out1\nout2\n");
            repl.undo();
            assertEquals("(+ 1 2)", repl.currentInputSource(),
                    "undo restored the deleted region on the moved line");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void replNewlineUndoRemovesSeparatorAfterTranscriptWrite() {
        // replNewline records a compound edit wrapping the line-separator
        // insert (and its indentation): the nested separator record's saved
        // line number must be rebased too.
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
            editor.executeCommand("replNewline");
            String afterNewline = repl.currentInputSource();
            assertTrue(afterNewline.startsWith("(let [x 1\n"),
                    "newline inserted: " + afterNewline);
            repl.transcriptWrite("out1\nout2\n");
            repl.undo();
            assertEquals("(let [x 1", repl.currentInputSource(),
                    "undo removed the inserted separator");
            assertEquals("out1\nout2\n" + prompt(repl) + "(let [x 1", text(repl),
                    "transcript intact: " + text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void caretMoveUndoLandsOnRebasedLineAfterTranscriptWrite() {
        // A MOVE record saves the dot and mark line numbers; both must move
        // down so undo returns the caret to the same input line, not the
        // stale pre-write number (which now names a transcript line).
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(+ 1 2\n   42)");
            Line second = repl.promptLine().next();
            editor.setDot(second, 3);
            editor.setMark(new Position(second, 5));
            editor.addUndo(SimpleEdit.MOVE);
            editor.setDot(repl.promptLine(), repl.promptOrigin() + 2);
            editor.setMark(null);
            repl.transcriptWrite("out1\nout2\n");
            repl.undo();
            assertSame(second, editor.getDotLine(),
                    "undo returned the caret to the same input line");
            assertEquals(3, editor.getDotOffset());
            Position mark = editor.getMark();
            assertNotNull(mark, "the saved mark was restored");
            assertSame(second, mark.getLine());
            assertEquals(5, mark.getOffset());
            assertEquals("(+ 1 2\n   42)", repl.currentInputSource(),
                    "undoing a move changes no text");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void multilinePasteUndoRedoAfterTranscriptWrite() {
        // A paste-like multi-line insert grouped as one compound edit: undo
        // removes exactly the pasted lines and redo restores them, with the
        // transcript between them untouched.
        ClojureReplBuffer repl = newRepl();
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            CompoundEdit paste = editor.beginCompoundEdit();
            try {
                editor.insertString("(do\n");
                editor.insertString("  1\n  2)");
            } finally {
                editor.endCompoundEdit(paste);
            }
            assertEquals("(do\n  1\n  2)", repl.currentInputSource());
            repl.transcriptWrite("a\nb\nc\n");
            repl.undo();
            assertEquals("", repl.currentInputSource(),
                    "undo removed exactly the pasted lines");
            assertEquals("a\nb\nc\n" + prompt(repl), text(repl),
                    "transcript untouched by the undo: " + text(repl));
            repl.redo();
            assertEquals("(do\n  1\n  2)", repl.currentInputSource(),
                    "redo restored exactly the pasted lines");
            assertEquals("a\nb\nc\n" + prompt(repl) + "(do\n  1\n  2)", text(repl),
                    "transcript untouched by the redo: " + text(repl));
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void undoAfterTrimShiftsRecordsUp() {
        // Output arriving and trimming lines above the input rebases the
        // pending records by a negative delta: undo must still remove only
        // the typed text, not text that shifted into the saved positions.
        ClojureReplBuffer repl = new ClojureReplBuffer("undotrimproj", 10);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(+ 1 2\n   42)");
            repl.transcriptWrite("banner\n");
            StringBuilder flood = new StringBuilder();
            for (int i = 0; i < 12; i++)
                flood.append("out ").append(i).append('\n');
            repl.transcriptWrite(flood.toString());
            // The trim removed transcript above the prompt; the input is
            // still live and intact.
            assertTrue(repl.hasLiveInput());
            assertEquals("(+ 1 2\n   42)", repl.currentInputSource());
            repl.undo();
            assertEquals("", repl.currentInputSource(),
                    "undo removed exactly the typed input after the trim");
            assertTrue(repl.hasLiveInput(), "the prompt is still live");
            assertEquals(prompt(repl), repl.promptLine().getText(),
                    "the prompt line holds only the prompt");
            assertSame(repl.lastLine(), repl.promptLine(), "the prompt is the last line");
            String t = text(repl);
            assertTrue(t.contains("out 11"), "the newest output survived: " + t);
            assertFalse(t.contains("out 0\n"), "the trimmed lines are gone: " + t);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void secondWindowCaretAndSelectionSurviveTranscriptWrite() {
        // A second window showing the same REPL keeps a valid caret and
        // selection across the transcript write: both still name the same
        // live input line, now at its new number, and the input stays
        // editable from there.
        ClojureReplBuffer repl = newRepl();
        EditorHarness first = EditorHarness.create();
        EditorHarness second = EditorHarness.create();
        try {
            first.showBuffer(repl);
            second.showBuffer(repl);
            repl.showPrompt("user");
            Editor a = first.editor();
            a.setDot(repl.promptLine(), repl.promptOrigin());
            a.insertString("(+ 1 2\n   42)");
            Editor b = second.editor();
            Line inputSecondLine = repl.promptLine().next();
            b.setDot(inputSecondLine, 3);
            b.setMark(new Position(inputSecondLine, 5));
            repl.renumber();
            int numberBefore = inputSecondLine.lineNumber();
            repl.transcriptWrite("out1\nout2\n");
            assertSame(inputSecondLine, b.getDotLine(),
                    "the second window's caret still names the live input line");
            assertEquals(numberBefore + 2, b.getDotLine().lineNumber(),
                    "the caret's line moved down with the input");
            assertEquals(3, b.getDotOffset(), "the caret column is unchanged");
            Position mark = b.getMark();
            assertNotNull(mark, "the selection survived the write");
            assertSame(inputSecondLine, mark.getLine());
            assertEquals(5, mark.getOffset());
            assertTrue(b.checkEditAllowed(b.getDotLine(), 3, b.getDotLine(), 3),
                    "the caret sits in the editable input");
            assertEquals("(+ 1 2\n   42)", repl.currentInputSource(),
                    "the input text is unchanged");
        } finally {
            first.close();
            second.close();
            repl.dispose();
        }
    }
}
