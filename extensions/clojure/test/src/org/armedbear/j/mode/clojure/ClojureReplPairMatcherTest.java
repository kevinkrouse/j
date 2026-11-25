/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import org.armedbear.j.DelimiterDepths;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.armedbear.j.PairMatcher;
import org.armedbear.j.Position;
import org.armedbear.j.extension.clojure.ClojureReplBuffer;
import org.junit.jupiter.api.Test;

public class ClojureReplPairMatcherTest {
    @Test
    void matchesOnlyEditableReaderDelimitersAcrossLines() {
        ClojureReplBuffer repl = new ClojureReplBuffer("pair-test");
        ClojureReplMode mode = ClojureReplMode.create(90512);
        repl.setMode(mode);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.transcriptWrite("(old)\n");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(let [x \"(\n]\" ]\n (+ x 1))");
            Line prompt = repl.promptLine();
            Line continuation = prompt.next();
            Line last = continuation.next();
            PairMatcher matcher = mode.getPairMatcher();
            PairMatcher.Pair outer = matcher.pairAt(editor, new Position(prompt, repl.promptOrigin()), 0);
            assertNotNull(outer);
            assertSame(last, outer.match().pos().getLine());
            assertEquals(last.length() - 1, outer.match().pos().getOffset());
            PairMatcher.Pair reverse = matcher.pairAt(editor, new Position(last, last.length() - 1), 0);
            assertNotNull(reverse);
            assertSame(prompt, reverse.match().pos().getLine());
            assertEquals(repl.promptOrigin(), reverse.match().pos().getOffset());
            int vector = prompt.getText().indexOf('[');
            PairMatcher.Pair inner = matcher.pairAt(editor, new Position(prompt, vector), 0);
            assertNotNull(inner);
            assertSame(continuation, inner.match().pos().getLine());
            assertEquals(continuation.getText().lastIndexOf(']'), inner.match().pos().getOffset());
            PairMatcher.Pair quotes = matcher.pairAt(editor, new Position(prompt, prompt.getText().indexOf('\"')), 0);
            assertNotNull(quotes);
            assertSame(continuation, quotes.match().pos().getLine());
            assertEquals(1, quotes.match().pos().getOffset());
            assertNull(matcher.pairAt(editor, new Position(prompt, repl.promptOrigin()), 1), "line-distance limit");
            assertNull(matcher.pairAt(editor, new Position(continuation, 0), 0), "bracket in multiline string");
            assertNull(matcher.findMatch(editor, new Position(prompt, 0)), "prompt");
            assertNull(matcher.pairAt(editor, new Position(repl.getFirstLine(), 0), 0), "transcript");
            int[] levels = new int[continuation.length()];
            matcher.scan(repl, continuation, 2, levels);
            assertEquals(DelimiterDepths.NONE, levels[0]);
            assertEquals(2, levels[continuation.getText().lastIndexOf(']')]);
            repl.setInputMode(ClojureReplBuffer.InputMode.RAW_STDIN);
            assertNull(matcher.pairAt(editor, new Position(prompt, repl.promptOrigin()), 0), "raw input");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void escapedQuoteAtEndOfIncompleteStringIsNotAClosingQuote() {
        ClojureReplBuffer repl = new ClojureReplBuffer("incomplete-string");
        ClojureReplMode mode = ClojureReplMode.create(90513);
        repl.setMode(mode);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("\"abc\\\"");
            assertNull(mode.getPairMatcher().pairAt(editor,
                    new Position(repl.promptLine(), repl.promptOrigin()), 0));
        } finally {
            h.close();
            repl.dispose();
        }
    }
}
