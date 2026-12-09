/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.armedbear.j.mode.clojure.ClojureReplFormatter.*;
import static org.junit.jupiter.api.Assertions.*;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.armedbear.j.extension.clojure.ClojureReplBuffer;
import org.armedbear.j.extension.clojure.NreplSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ClojureReplPresentationTest {
    private static ClojureReplBuffer repl(int cap) {
        ClojureReplBuffer repl = new ClojureReplBuffer("presentation-test", cap);
        repl.setMode(ClojureReplMode.create(90620));
        return repl;
    }

    private static NreplSession.Event event(NreplSession.Kind kind, String text) {
        return new NreplSession.Event("connection", "session", "request", NreplSession.Role.USER, kind, text, false);
    }

    private static void assertFace(ClojureReplBuffer repl, Line line, String token, int face) {
        int start = line.getText().indexOf(token);
        assertTrue(start >= 0, "missing " + token + " in " + line.getText());
        int end = start + token.length();
        var segments = repl.getFormatter().formatLine(line);
        int offset = 0;
        int painted = 0;
        for (int i = 0; i < segments.size(); i++) {
            var segment = segments.getSegment(i);
            int next = offset + segment.length();
            int overlap = Math.min(next, end) - Math.max(offset, start);
            if (overlap > 0) {
                assertEquals(face, segment.getFormat(), token);
                painted += overlap;
            }
            offset = next;
        }
        assertEquals(token.length(), painted, token);
    }

    @Test
    void committedSourceKeepsPromptAndMultilineSyntaxButStdinStaysPlain() {
        ClojureReplBuffer repl = repl(30);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Line prompt = repl.promptLine();
            int origin = repl.promptOrigin();
            h.editor().insertString("[:key 42 \"first\nsecond\" :after]\n");
            Line continuation = prompt.next();
            repl.commitInputAsTranscript();

            assertFace(repl, prompt, prompt.getText().substring(0, origin), PROMPT);
            assertFace(repl, prompt, ":key", KEYWORD);
            assertFace(repl, prompt, "42", NUMBER);
            assertFace(repl, continuation, "second", STRING);
            assertFace(repl, continuation, ":after", KEYWORD);
            assertTrue(repl.getFormatter().isPairingOpaqueLine(continuation));

            Line tail = continuation.next();
            repl.handleEvent(event(NreplSession.Kind.OUT, ":tail 17\n"));
            assertFace(repl, tail, ":tail 17", OUTPUT);

            repl.setPendingEvalId("request");
            repl.handleEvent(event(NreplSession.Kind.NEED_INPUT, "input> "));
            Line stdin = repl.promptLine();
            h.editor().insertString(":raw 23");
            assertFace(repl, stdin, "input> :raw 23", OUTPUT);
            repl.commitInputAsTranscript();
            assertFace(repl, stdin, "input> :raw 23", OUTPUT);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRetiredStdinDraftKeepsItsPlainTextAndTabColumns(boolean reconnect) {
        ClojureReplBuffer repl = repl(30);
        repl.setTabWidth(8);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.setPendingEvalId("request");
            repl.handleEvent(event(NreplSession.Kind.NEED_INPUT, "input> "));
            Line stdin = repl.promptLine();
            h.editor().insertString("\t:raw 23");
            assertPlainStdin(repl, stdin);

            if (reconnect)
                repl.sessionReplaced();
            else
                repl.handleEvent(event(NreplSession.Kind.DONE, ""));
            assertNotSame(stdin, repl.promptLine());
            assertPlainStdin(repl, stdin);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    private static void assertPlainStdin(ClojureReplBuffer repl, Line line) {
        var segments = repl.getFormatter().formatLine(line);
        StringBuilder rendered = new StringBuilder();
        for (int i = 0; i < segments.size(); i++) {
            var segment = segments.getSegment(i);
            assertEquals(OUTPUT, segment.getFormat(), segment.getText());
            rendered.append(segment.getText());
        }
        assertEquals("input>  :raw 23", rendered.toString());
        assertEquals("input> \t:raw 23", line.getText(), "tabs must survive as input, not spaces");
    }

    @Test
    void valuesAreStyledSeparatelyFromPartialStdoutAndStderr() {
        ClojureReplBuffer repl = repl(30);
        try {
            repl.handleEvent(event(NreplSession.Kind.OUT, ":plain 123"));
            repl.handleEvent(event(NreplSession.Kind.VALUE, "{:key [42 \"a\nb\" true]}\n"));
            repl.handleEvent(event(NreplSession.Kind.ERR, ":error 321\n"));

            Line out = repl.getFirstLine();
            assertEquals(":plain 123", out.getText());
            assertFace(repl, out, ":plain 123", OUTPUT);
            Line value = out.next();
            assertFace(repl, value, ":key", KEYWORD);
            assertFace(repl, value, "42", NUMBER);
            Line continuation = value.next();
            assertFace(repl, continuation, "b\"", STRING);
            assertFace(repl, continuation, "true", CONSTANT);
            Line err = continuation.next();
            assertEquals(":error 321", err.getText());
            assertFace(repl, err, ":error 321", OUTPUT);
        } finally {
            repl.dispose();
        }
    }

    @Test
    void trimPreservesTheNewFirstLinesOwnStyle() {
        ClojureReplBuffer repl = repl(3);
        try {
            repl.showPrompt("user");
            Line prompt = repl.promptLine();
            repl.handleEvent(event(NreplSession.Kind.VALUE, "\"start\nmiddle\nend\"\n"));
            assertSame(prompt, repl.lastLine());
            assertEquals("middle", repl.getFirstLine().getText());
            assertFace(repl, repl.getFirstLine(), "middle", STRING);

            repl.handleEvent(event(NreplSession.Kind.OUT, ":after 42\nmore\n"));
            assertSame(prompt, repl.lastLine());
            assertEquals(":after 42", repl.getFirstLine().getText());
            assertFace(repl, repl.getFirstLine(), ":after 42", OUTPUT);
        } finally {
            repl.dispose();
        }
    }
}
