/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import org.armedbear.j.Constants;
import org.armedbear.j.DelimiterDepths;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.armedbear.j.PairMatcher;
import org.armedbear.j.Position;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;

/**
 * The physical transcript flags (Line.flags(), the command interpreter's
 * INPUT/OUTPUT/PROMPT contract) survive a multiline string in the live input,
 * prompt recovery after a submit, and pair matching at positions the source
 * view cannot resolve (transcript, prompt prefix, null positions). Temporary
 * lexer work must never replace the physical flags.
 */
public class ClojureReplFlagTest {

    private static ClojureReplBuffer newRepl(int port) {
        ClojureReplBuffer repl = new ClojureReplBuffer("flag-test");
        repl.setMode(ClojureReplMode.create(port));
        return repl;
    }

    @Test
    void multilineStringInputKeepsPhysicalFlags() {
        ClojureReplBuffer repl = newRepl(90600);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            // A multiline string: the continuation line sits inside the string,
            // so the source view carries a string state across the line break.
            editor.insertString("(str \"a\n  b\")");
            Line prompt = repl.promptLine();
            Line continuation = prompt.next();
            assertEquals(Constants.STATE_PROMPT, prompt.flags(),
                    "the prompt line keeps the PROMPT flag while a string spans lines");
            // j's line split copies the prompt line's flags onto the new
            // continuation line; the formatter must not rewrite either.
            assertEquals(Constants.STATE_PROMPT, continuation.flags(),
                    "the continuation line inherits the prompt flag at split time");
            // Running the formatter must not change any physical flag.
            assertFalse(repl.getFormatter().parseBuffer(),
                    "the REPL formatter never reparses the whole buffer");
            repl.getFormatter().formatLine(prompt);
            repl.getFormatter().formatLine(continuation);
            repl.renumber();
            assertEquals(Constants.STATE_PROMPT, prompt.flags(),
                    "formatting leaves the prompt flag alone");
            assertEquals(Constants.STATE_PROMPT, continuation.flags(),
                    "formatting leaves the continuation flag alone");
            // Async output above the input arrives as plain transcript.
            repl.transcriptWrite("out\n");
            Line transcript = repl.getFirstLine();
            assertNotSame(prompt, transcript);
            assertEquals(0, transcript.flags(),
                    "transcript output carries no input/prompt flag");
            // Committing freezes the input lines as INPUT transcript.
            repl.commitInputAsTranscript();
            assertEquals(Constants.STATE_INPUT, prompt.flags(),
                    "the committed prompt line becomes INPUT");
            assertEquals(Constants.STATE_INPUT, continuation.flags(),
                    "the committed continuation becomes INPUT");
            assertEquals(0, transcript.flags(), "the output line stays plain transcript");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void promptRecoveryRestoresThePromptFlag() {
        ClojureReplBuffer repl = newRepl(90601);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(+ 1 2)");
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("r");
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.DONE, null, false));
            // The recovered prompt is a fresh live input with the PROMPT flag.
            assertTrue(repl.hasLiveInput());
            assertEquals(Constants.STATE_PROMPT, repl.promptLine().flags(),
                    "the recovered prompt line carries the PROMPT flag");
            // The committed input above it keeps the INPUT flag; output stays plain.
            Line committed = repl.getFirstLine();
            assertEquals(Constants.STATE_INPUT, committed.flags(),
                    "committed input keeps the INPUT flag after the prompt returns");
            // Undo of the (empty) live input state must not strip the flag:
            // type, then undo, and the re-anchored prompt keeps PROMPT.
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(def x\n  42)");
            repl.undo();
            assertEquals(Constants.STATE_PROMPT, repl.promptLine().flags(),
                    "the re-anchored prompt keeps the PROMPT flag after undo");
            assertEquals(0, repl.getFirstLine().flags() == Constants.STATE_PROMPT
                    ? repl.getFirstLine().flags() : 0,
                    "transcript above the prompt is never flagged as prompt");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void matchingAtUnresolvablePositionsNeverTouchesFlags() {
        ClojureReplBuffer repl = newRepl(90602);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.transcriptWrite("(old)\n");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(let [x \"(\n]\" ]\n (+ x 1))");
            PairMatcher matcher = repl.getMode().getPairMatcher();
            assertNotNull(matcher);
            Line transcript = repl.getFirstLine();
            Line prompt = repl.promptLine();
            // A null position resolves to no match, never an exception.
            assertNull(matcher.pairAt(editor, null, 0), "null position");
            assertNull(matcher.findMatch(editor, null), "null position");
            // Transcript positions are outside the source view: no match.
            assertNull(matcher.pairAt(editor, new Position(transcript, 0), 0), "transcript");
            assertNull(matcher.findMatch(editor, new Position(transcript, 0)), "transcript");
            // The prompt prefix (before the origin) is not source: no match.
            assertNull(matcher.pairAt(editor, new Position(prompt, 0), 0), "prompt prefix");
            assertNull(matcher.findMatch(editor, new Position(prompt, 0)), "prompt prefix");
            // scan on a transcript line reports depth 0 and no levels; a null
            // levels array (the line-local null-iterator caller shape) is safe.
            assertEquals(0, matcher.scan(repl, transcript, 0, new int[transcript.length()]));
            assertEquals(0, matcher.scan(repl, transcript, 3, null),
                    "scan with no level array must not throw");
            int[] levels = new int[transcript.length()];
            matcher.scan(repl, transcript, 0, levels);
            for (int level : levels)
                assertEquals(DelimiterDepths.NONE, level,
                        "transcript depths stay NONE");
            // A bracket inside the multiline string still does not match.
            Line continuation = prompt.next();
            assertNull(matcher.pairAt(editor, new Position(continuation, 0), 0),
                    "bracket inside a multiline string");
            // None of the matching above replaced physical flags: the prompt
            // keeps PROMPT, the transcript keeps no flag.
            assertEquals(Constants.STATE_PROMPT, repl.promptLine().flags(),
                    "matching leaves the prompt flag intact");
            assertEquals(0, transcript.flags(),
                    "matching leaves the transcript flag intact");
            // Raw input disables matching entirely.
            repl.setInputMode(ClojureReplBuffer.InputMode.RAW_STDIN);
            assertNull(matcher.pairAt(editor, new Position(prompt, repl.promptOrigin()), 0),
                    "raw input never matches");
            assertEquals(0, matcher.scan(repl, prompt, 0, new int[prompt.length()]),
                    "raw input scan reports no depth");
            assertEquals(Constants.STATE_PROMPT, repl.promptLine().flags(),
                    "raw input mode leaves flags alone");
        } finally {
            h.close();
            repl.dispose();
        }
    }
}
