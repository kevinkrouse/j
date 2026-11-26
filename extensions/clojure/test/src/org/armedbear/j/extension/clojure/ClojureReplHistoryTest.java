/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.armedbear.j.Property;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;

/**
 * Input history: each entry is the prompt-free source exactly as submitted,
 * continuation whitespace included, and recall reproduces it verbatim through
 * the REPL's input-replacement path, whatever the prompt width or the output
 * that arrived in between. Resubmitting a recalled entry sends exactly the
 * committed source.
 */
public class ClojureReplHistoryTest {

    /** A multiline entry whose string literal spans lines and keeps its indentation. */
    private static final String MULTILINE_STRING_ENTRY =
            "(str \"alpha\n   beta  \n\tgamma\"\n     :tail)";

    private static ClojureReplBuffer show(EditorHarness h, int port) {
        ClojureReplBuffer repl = new ClojureReplBuffer("history-test");
        repl.setMode(ClojureReplMode.create(port));
        repl.setProperty(Property.USE_TABS, false);
        repl.setProperty(Property.RESTRICT_CARET, true);
        h.showBuffer(repl);
        repl.showPrompt("user");
        return repl;
    }

    /** Type {@code source} into the live input and press Enter at its end. */
    private static void typeAndSubmit(EditorHarness h, ClojureReplBuffer repl, String source) {
        Editor editor = h.editor();
        editor.setMark(null);
        editor.setDot(repl.promptLine(), repl.promptOrigin());
        editor.insertString(source);
        editor.setDot(repl.lastLine(), repl.lastLine().length());
        editor.moveCaretToDotCol();
        editor.executeCommand("replEnter");
    }

    private static void pump(LinkedBlockingQueue<Runnable> deliveries, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            long remaining = deadline - System.nanoTime();
            assertTrue(remaining > 0, "timed out waiting for REPL state");
            Runnable task = deliveries.poll(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)),
                    TimeUnit.NANOSECONDS);
            SwingUtilities.invokeAndWait(task != null ? task : () -> {});
        }
    }

    @Test
    void multilineStringEntryRoundTripsThroughRecall() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, 90541);
        try {
            typeAndSubmit(h, repl, MULTILINE_STRING_ENTRY);
            assertEquals(List.of(MULTILINE_STRING_ENTRY), repl.history(),
                    "the entry is stored exactly as submitted, nothing trimmed");
            assertTrue(repl.hasLiveInput(), "a fresh prompt is live");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(pending)");
            editor.executeCommand("replPreviousInput");
            assertEquals(MULTILINE_STRING_ENTRY, repl.currentInputSource(),
                    "recall reproduces the entry's lines verbatim");
            // The continuation lines carry no padding: the buffer holds the
            // string's lines exactly as the user typed them.
            Line first = repl.promptLine();
            assertEquals("   beta  ", first.next().getText());
            assertEquals("\tgamma\"", first.next().next().getText());
            assertEquals("     :tail)", first.next().next().next().getText());
            // Recall is one undoable edit: undo restores the replaced input.
            repl.undo();
            assertEquals("(pending)", repl.currentInputSource(),
                    "one undo reverses the whole recall");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void recallWorksAfterPromptWidthChanges() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, 90542);
        try {
            int narrowOrigin = repl.promptOrigin();
            typeAndSubmit(h, repl, "(def a 1)");
            // The session switches to a long namespace between submits; the
            // next prompt is wider than the one the entries were typed at.
            repl.handleEvent(new NreplSession.Event("c", "s", "r",
                    NreplSession.Role.USER, NreplSession.Kind.NAMESPACE,
                    "demo.a.much.longer.namespace", true));
            typeAndSubmit(h, repl, MULTILINE_STRING_ENTRY);
            assertEquals(List.of("(def a 1)", MULTILINE_STRING_ENTRY), repl.history());
            assertTrue(repl.hasLiveInput());
            assertNotEquals(narrowOrigin, repl.promptOrigin(),
                    "the prompt width changed between submits");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.executeCommand("replPreviousInput");
            assertEquals(MULTILINE_STRING_ENTRY, repl.currentInputSource(),
                    "the whitespace is left alone when the prompt width changed");
            editor.executeCommand("replPreviousInput");
            assertEquals("(def a 1)", repl.currentInputSource(),
                    "the entry typed at the narrower prompt recalls unchanged");
            editor.executeCommand("replNextInput");
            assertEquals(MULTILINE_STRING_ENTRY, repl.currentInputSource());
            editor.executeCommand("replNextInput");
            assertEquals("", repl.currentInputSource(), "the stashed empty input is restored");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void recallAfterOutputArrivedStillWalksEntries() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h, 90543);
        try {
            typeAndSubmit(h, repl, "(def a 1)");
            repl.transcriptWrite("late output\n");
            typeAndSubmit(h, repl, "(def b\n  2)");
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(half");
            // Asynchronous output arrives above the live input mid-session.
            repl.transcriptWrite("future says hi\nand more\n");
            assertEquals("(half", repl.currentInputSource());
            editor.executeCommand("replPreviousInput");
            assertEquals("(def b\n  2)", repl.currentInputSource());
            // More output between recalls moves the recalled input down.
            repl.transcriptWrite("tick\n");
            editor.executeCommand("replPreviousInput");
            assertEquals("(def a 1)", repl.currentInputSource());
            editor.executeCommand("replPreviousInput");
            assertEquals("(def a 1)", repl.currentInputSource(), "no earlier than the oldest");
            assertEquals("No earlier input", h.status());
            editor.executeCommand("replNextInput");
            assertEquals("(def b\n  2)", repl.currentInputSource());
            editor.executeCommand("replNextInput");
            assertEquals("(half", repl.currentInputSource(),
                    "the stashed live input is restored after the output");
            String t = String.join("\n", linesOf(repl));
            assertTrue(t.contains("future says hi\nand more\ntick\n"),
                    "the transcript above the input is intact: " + t);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    private static List<String> linesOf(ClojureReplBuffer repl) {
        java.util.ArrayList<String> lines = new java.util.ArrayList<>();
        for (Line l = repl.getFirstLine(); l != null; l = l.next())
            lines.add(l.getText());
        return lines;
    }

    /**
     * Against a live session: a multiline entry with a string is sent
     * verbatim, the namespace switch widens the prompt, and resubmitting the
     * recalled entry sends exactly the committed source again.
     */
    @Test
    void resubmittingRecalledEntrySendsExactCommittedSource() throws Exception {
        Field field = ClojureExtension.class.getDeclaredField("runtime");
        field.setAccessible(true);
        Object previous = field.get(null);
        LinkedBlockingQueue<Runnable> deliveries = new LinkedBlockingQueue<>();
        try (FakeNreplServer server = new FakeNreplServer();
             ClojureRuntime runtime = new ClojureRuntime(deliveries::add, 100)) {
            field.set(null, runtime);
            NreplSession session = runtime.connect("history-resubmit", server.endpoint());
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            ClojureReplBuffer repl = runtime.replConsole("history-resubmit").orElseThrow();
            repl.setMode(ClojureReplMode.create(90544));
            repl.setProperty(Property.USE_TABS, false);
            repl.setProperty(Property.RESTRICT_CARET, true);
            EditorHarness h = EditorHarness.create();
            try {
                SwingUtilities.invokeAndWait(() -> h.showBuffer(repl));
                pump(deliveries, repl::hasLiveInput);
                int firstOrigin = repl.promptOrigin();
                SwingUtilities.invokeAndWait(() -> typeAndSubmit(h, repl, MULTILINE_STRING_ENTRY));
                Map<String, Object> eval = server.next("eval");
                assertEquals(MULTILINE_STRING_ENTRY, eval.get("code"),
                        "the first submission is sent verbatim");
                // The reply moves the session to a longer namespace.
                server.send(FakeNreplServer.reply(eval, Map.of("ns", "demo.a.much.longer.namespace",
                        "value", "\"alpha\"", "status", List.of("done"))));
                pump(deliveries, () -> !repl.isEvaluating() && repl.hasLiveInput());
                assertNotEquals(firstOrigin, repl.promptOrigin(),
                        "the prompt width changed between submits");
                assertEquals(List.of(MULTILINE_STRING_ENTRY), repl.history());
                Editor editor = h.editor();
                SwingUtilities.invokeAndWait(() -> {
                    editor.setDot(repl.promptLine(), repl.promptOrigin());
                    editor.executeCommand("replPreviousInput");
                });
                assertEquals(MULTILINE_STRING_ENTRY, repl.currentInputSource(),
                        "recall reproduces the committed source");
                SwingUtilities.invokeAndWait(() -> {
                    editor.setMark(null);
                    editor.setDot(repl.lastLine(), repl.lastLine().length());
                    editor.moveCaretToDotCol();
                    editor.executeCommand("replEnter");
                });
                Map<String, Object> resubmit = server.next("eval");
                assertEquals(MULTILINE_STRING_ENTRY, resubmit.get("code"),
                        "the resubmitted entry is exactly the committed source");
                server.send(FakeNreplServer.reply(resubmit, Map.of("value", "\"alpha\"",
                        "status", List.of("done"))));
                pump(deliveries, () -> !repl.isEvaluating() && repl.hasLiveInput());
                assertEquals(List.of(MULTILINE_STRING_ENTRY), repl.history(),
                        "the identical resubmission collapses into one entry");
                server.assertHealthy();
            } finally {
                h.close();
            }
        } finally {
            field.set(null, previous);
        }
    }
}
