/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.KeyEvent;
import org.armedbear.j.Buffer;
import org.armedbear.j.CompletionRequest;
import org.armedbear.j.Constants;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.KeyMapping;
import org.armedbear.j.Line;
import org.armedbear.j.ModeList;
import org.armedbear.j.extension.clojure.ClojureCompletionContext;
import org.armedbear.j.extension.clojure.ClojureReplBuffer;
import org.junit.jupiter.api.Test;

/** Reader prefix capture and the boundary between live REPL code and protected input. */
class ClojureCompletionCaptureTest {

    /** A file-backed buffer that never autosaves; the harness's own buffer gets this for free. */
    private static final class Scratch extends Buffer {
        Scratch(File file) {
            super(file);
            autosaveEnabled = false;
        }
    }

    private static Buffer sourceBuffer(String name, String text) {
        Buffer buffer = new Scratch(File.getInstance(
                new java.io.File(System.getProperty("java.io.tmpdir"), "j-clj-completion-" + name).getPath()));
        buffer.setMode(ClojureMode.create(90601));
        buffer.setText(text);
        return buffer;
    }

    private static void caret(Editor editor, Buffer buffer, int lineIndex, int offset) {
        Line line = buffer.getFirstLine();
        for (int i = 0; i < lineIndex; i++)
            line = line.next();
        editor.moveDotTo(line, offset);
    }

    private static CompletionRequest capture(EditorHarness h, Buffer buffer) {
        return buffer.getMode().getCompletionRequest(h.editor());
    }

    @Test
    void unfinishedMembersCompleteAtPointWithoutMakingInvalidDataReadable() {
        for (String prefix : java.util.List.of("str/", "Integer/", "java.lang.Integer/")) {
            String source = "(" + prefix + ")";
            var index = ClojureReader.parse(source);
            assertTrue(index.tokenAt(1).isInvalid());
            assertEquals(prefix, ClojureCompletionCapture.prefix(index, 1 + prefix.length()));
        }
        for (String source : java.util.List.of("#_[(str/)]", "; str/", "\"str/\"", "(#tag/)", "(1/)", "(-1/)", "(a/b/)")) {
            int at = source.lastIndexOf('/') + 1;
            assertEquals("", ClojureCompletionCapture.prefix(ClojureReader.parse(source), at), source);
        }
    }

    @Test
    void symbolKeywordAndQualifiedNamePrefixesAreCapturedWithTheirContext() {
        String text = "(ns demo.core)\n(def plain abc)\n(def qualified my.ns/na)\n(def kw :keyw)\n"
                + "(def uni ünïcode)\n";
        Buffer buffer = sourceBuffer("demo.clj", text);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(buffer);
            caret(h.editor(), buffer, 1, 14); // after "abc"
            CompletionRequest plain = capture(h, buffer);
            assertEquals("abc", plain.prefix());
            assertEquals(14, plain.caretOffset() - lineStart(buffer, 1));
            assertTrue(plain.source().startsWith("(ns demo.core)"));

            caret(h.editor(), buffer, 2, 23); // after "my.ns/na"
            assertEquals("my.ns/na", capture(h, buffer).prefix());

            caret(h.editor(), buffer, 3, 13); // after ":keyw"
            assertEquals(":keyw", capture(h, buffer).prefix());

            caret(h.editor(), buffer, 4, 16); // after "ünïcode"
            assertEquals("ünïcode", capture(h, buffer).prefix());
        }
        finally {
            h.close();
            buffer.dispose();
        }
    }

    private static int lineStart(Buffer buffer, int lineIndex) {
        int offset = 0;
        Line line = buffer.getFirstLine();
        for (int i = 0; i < lineIndex; i++) {
            offset += line.length() + 1;
            line = line.next();
        }
        return offset;
    }

    @Test
    void nonCodeCaretPositionsCaptureNothing() {
        String text = "(ns demo.core)\n(def s \"ab\") ; trailing comment\n(def c \\n)\n(def d #_(xy z))\n(def n 12)\n";
        Buffer buffer = sourceBuffer("demo.clj", text);
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(buffer);
            ((ClojureFormatter) buffer.getFormatter()).index(); // published index rejects non-code immediately
            caret(h.editor(), buffer, 1, 9); // inside the string, between "a" and "b"
            assertNull(capture(h, buffer), "a string interior is not a completion point");
            caret(h.editor(), buffer, 1, 11); // just after the closing quote
            assertNull(capture(h, buffer), "a string literal is not a completion point");
            caret(h.editor(), buffer, 1, 31); // at the end of the comment
            assertNull(capture(h, buffer), "comment text is not a completion point");
            caret(h.editor(), buffer, 2, 9); // after the char literal \n
            assertNull(capture(h, buffer), "a character literal is not a completion point");
            caret(h.editor(), buffer, 3, 14); // after "z" inside the discarded form
            assertNull(capture(h, buffer), "a discarded form is not a completion point");
            caret(h.editor(), buffer, 4, 9); // after the number 12
            assertNull(capture(h, buffer), "a number is not a completion point");
        }
        finally {
            h.close();
            buffer.dispose();
        }
    }

    @Test
    void replCodeInputCapturesWithItsProjectAndSuppressesEveryOtherRegion() {
        ModeList modes = Editor.getModeList();
        if (modes.getModeFromModeName(ClojureReplMode.NAME) == null)
            modes.register(new ClojureModes());
        ClojureReplBuffer repl = new ClojureReplBuffer("testproj");
        repl.setMode(ClojureReplMode.create(90500));
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("str");
            CompletionRequest request = repl.getMode().getCompletionRequest(editor);
            assertEquals("str", request.prefix());
            assertEquals("testproj", request.context().get(ClojureCompletionContext.PROJECT));
            assertEquals(java.util.Map.of(ClojureCompletionContext.PROJECT, "testproj"), request.context());

            repl.setInputMode(ClojureReplBuffer.InputMode.RAW_STDIN);
            assertNull(repl.getMode().getCompletionRequest(editor), "raw stdin is runtime input, not code");
            repl.setInputMode(ClojureReplBuffer.InputMode.CODE);

            repl.transcriptWrite("out1\n");
            editor.setDot(repl.getFirstLine(), 0); // the transcript, above the prompt
            assertNull(repl.getMode().getCompletionRequest(editor), "transcript text is not completion input");
        }
        finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void replDiscardedInputCapturesNothing() {
        ModeList modes = Editor.getModeList();
        if (modes.getModeFromModeName(ClojureReplMode.NAME) == null)
            modes.register(new ClojureModes());
        ClojureReplBuffer repl = new ClojureReplBuffer("testproj");
        repl.setMode(ClojureReplMode.create(90500));
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("#_abc");
            assertNull(repl.getMode().getCompletionRequest(editor));
        }
        finally {
            h.close();
            repl.dispose();
        }
    }


    @Test
    void ctrlSpaceCompletesInBothModesWithoutDisturbingOtherBindings() {
        EditorHarness h = EditorHarness.create();
        try {
            ClojureMode source = ClojureMode.create(90601);
            KeyMapping complete = source.getKeyMap().lookup((char) 0, KeyEvent.VK_SPACE, Constants.CTRL_MASK);
            assertNotNull(complete, "Ctrl-Space completes in source");
            assertEquals("completeAtPoint", complete.getCommand());
            assertEquals("forwardSexp",
                    source.getKeyMap().lookup((char) 0, KeyEvent.VK_F, Constants.CTRL_MASK | Constants.ALT_MASK)
                            .getCommand(),
                    "the structural navigation bindings stay in place");

            ClojureReplMode repl = ClojureReplMode.create(90500);
            assertEquals("completeAtPoint",
                    repl.getKeyMap().lookup((char) 0, KeyEvent.VK_SPACE, Constants.CTRL_MASK).getCommand());
            assertEquals("completeAtPoint",
                    repl.getInsertKeyMap().lookup((char) 0, KeyEvent.VK_SPACE, Constants.CTRL_MASK).getCommand());
            assertEquals("replEnter", repl.getKeyMap().lookup((char) 0, KeyEvent.VK_ENTER, 0).getCommand(),
                    "submitting input keeps its binding");
        }
        finally {
            h.close();
        }
    }
}
