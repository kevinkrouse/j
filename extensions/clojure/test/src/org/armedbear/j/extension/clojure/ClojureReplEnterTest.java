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
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Menu;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;

/**
 * The REPL's explicit Enter rules, through real key events: Enter submits
 * only complete code with the caret at the end of input and no selection;
 * otherwise it edits locally. Ctrl-J is always a local newline, literal in
 * raw stdin, and is exposed in the REPL menu.
 */
public class ClojureReplEnterTest {

    private static ClojureReplBuffer show(EditorHarness h) {
        ClojureReplBuffer repl = new ClojureReplBuffer("enter-test");
        repl.setMode(ClojureReplMode.create(90530));
        repl.setProperty(Property.USE_TABS, false);
        repl.setProperty(Property.RESTRICT_CARET, true);
        h.showBuffer(repl);
        repl.showPrompt("user");
        h.editor().setDot(repl.promptLine(), repl.promptOrigin());
        return repl;
    }

    @Test
    void enterBeforeManualTrailingCloserStartsBodyLine() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            Editor editor = h.editor();
            int origin = repl.promptOrigin();
            editor.insertString("(defn f [x])");
            editor.setDot(repl.promptLine(), repl.promptLine().length() - 1);
            h.keys("<Enter>");
            assertTrue(repl.history().isEmpty(), "complete code with a closer after the caret is not submitted");
            assertFalse(repl.isEvaluating());
            assertEquals("(defn f [x]\n" + " ".repeat(origin + 2) + ")", repl.currentInputSource());
            assertSame(repl.promptLine().next(), editor.getDotLine());
            assertEquals(origin + 2, editor.getDotOffset(), "caret on the body line, before the closer");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void enterWithSelectionDoesNotSubmit() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            Editor editor = h.editor();
            int origin = repl.promptOrigin();
            editor.insertString("(+ 1 2)");
            // A selection ending at the end of complete input.
            editor.setMark(new Position(repl.promptLine(), origin + 3));
            editor.setDot(repl.promptLine(), repl.promptLine().length());
            h.keys("<Enter>");
            assertTrue(repl.history().isEmpty(), "Enter with a selection never submits");
            assertFalse(repl.isEvaluating());
            assertTrue(repl.hasLiveInput());
            // The selection is replaced by one local newline, as in a file buffer.
            String input = repl.currentInputSource();
            assertTrue(input.startsWith("(+ \n"), "selection replaced by a local newline: " + input);
            assertTrue(input.substring("(+ \n".length()).isBlank(), "only indentation follows: " + input);
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void controlJInRawStdinInsertsLiteralNewlineWithoutSending() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            repl.commitInputAsTranscript();
            repl.setEvaluating(true);
            repl.setPendingEvalId("r");
            repl.handleEvent(new NreplSession.Event("c", "s", "r", NreplSession.Role.USER,
                    NreplSession.Kind.NEED_INPUT, "input> ", false));
            assertEquals(ClojureReplBuffer.InputMode.RAW_STDIN, repl.inputMode());
            Editor editor = h.editor();
            editor.setDot(repl.promptLine(), repl.promptOrigin());
            editor.insertString("(let [x");
            h.keys("<C-j>");
            assertEquals("(let [x\n", repl.currentInputSource(), "literal newline, no indentation");
            assertTrue(repl.hasLiveInput(), "raw input still live, nothing sent");
            assertEquals(ClojureReplBuffer.InputMode.RAW_STDIN, repl.inputMode());
            assertEquals(0, editor.getDotOffset());
        } finally {
            h.close();
            repl.dispose();
        }
    }

    @Test
    void replMenuExposesNewline() {
        EditorHarness h = EditorHarness.create();
        ClojureReplBuffer repl = show(h);
        try {
            Menu menu = new Menu("Clojure REPL");
            ClojureMenus.populate(h.editor(), menu, false);
            JMenuItem newline = item(menu, "replNewline");
            assertNotNull(newline, "REPL menu has a Newline item");
            assertEquals("Newline", newline.getText());
            assertTrue(newline.isEnabled(), "enabled with live input");
            Menu source = new Menu("Clojure");
            ClojureMenus.populate(h.editor(), source, true);
            assertNull(item(source, "replNewline"), "source menu has no REPL Newline");
        } finally {
            h.close();
            repl.dispose();
        }
    }

    private static JMenuItem item(Menu menu, String command) {
        for (int i = 0; i < menu.getItemCount(); i++) {
            JMenuItem item = menu.getItem(i);
            if (item != null && command.equals(item.getActionCommand()))
                return item;
        }
        return null;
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

    /**
     * Against a live session: Enter before a closer and Enter with a
     * selection send nothing, the complete form at the end is sent exactly
     * once, and raw-stdin Ctrl-J joins lines into one stdin send.
     */
    @Test
    void completeFormAtEndSubmitsExactlyOnce() throws Exception {
        Field field = ClojureExtension.class.getDeclaredField("runtime");
        field.setAccessible(true);
        Object previous = field.get(null);
        LinkedBlockingQueue<Runnable> deliveries = new LinkedBlockingQueue<>();
        try (FakeNreplServer server = new FakeNreplServer();
             ClojureRuntime runtime = new ClojureRuntime(deliveries::add, 100)) {
            field.set(null, runtime);
            NreplSession session = runtime.connect("enter-once", server.endpoint());
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            ClojureReplBuffer repl = runtime.replConsole("enter-once").orElseThrow();
            repl.setMode(ClojureReplMode.create(90531));
            repl.setProperty(Property.RESTRICT_CARET, true);
            EditorHarness h = EditorHarness.create();
            try {
                SwingUtilities.invokeAndWait(() -> h.showBuffer(repl));
                pump(deliveries, repl::hasLiveInput);
                Editor editor = h.editor();
                SwingUtilities.invokeAndWait(() -> {
                    editor.setDot(repl.promptLine(), repl.promptOrigin());
                    editor.insertString("(+ 1 2)");
                    // Caret before the closer: a local body line.
                    editor.setDot(repl.promptLine(), repl.promptLine().length() - 1);
                    h.keys("<Enter>");
                    repl.undo();
                    // A selection: a local newline replacing it.
                    editor.setMark(new Position(repl.promptLine(), repl.promptOrigin()));
                    editor.setDot(repl.promptLine(), repl.promptLine().length());
                    h.keys("<Enter>");
                    repl.undo();
                    editor.setMark(null);
                });
                assertEquals("(+ 1 2)", repl.currentInputSource());
                assertTrue(repl.history().isEmpty());
                SwingUtilities.invokeAndWait(() -> {
                    editor.setDot(repl.lastLine(), repl.lastLine().length());
                    h.keys("<Enter>");
                });
                Map<String, Object> eval = server.next("eval");
                assertEquals("(+ 1 2)", eval.get("code"), "the first eval is the final submission");
                assertEquals(List.of("(+ 1 2)"), repl.history());
                // A marker eval queued behind it: a duplicate submission would
                // have reached the server first.
                NreplSession.Request marker = session.eval(NreplSession.Role.USER,
                        new NreplSession.Evaluation("(marker)"));
                Map<String, Object> next = server.next("eval");
                assertEquals("(marker)", next.get("code"), "no duplicate send");
                server.send(FakeNreplServer.reply(next, Map.of("status", List.of("done"))));
                marker.result().toCompletableFuture().get(5, TimeUnit.SECONDS);

                // The REPL eval asks for stdin; Ctrl-J joins two raw lines.
                server.send(FakeNreplServer.reply(eval, Map.of("status", List.of("need-input"))));
                pump(deliveries, () -> repl.hasLiveInput()
                        && repl.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN);
                SwingUtilities.invokeAndWait(() -> {
                    editor.setDot(repl.promptLine(), repl.promptOrigin());
                    editor.insertString("a");
                    h.keys("<C-j>");
                    editor.insertString("b");
                });
                assertEquals("a\nb", repl.currentInputSource(), "Ctrl-J sent nothing");
                SwingUtilities.invokeAndWait(() -> h.keys("<Enter>"));
                Map<String, Object> stdin = server.next("stdin");
                assertEquals("a\nb\n", stdin.get("stdin"), "one stdin send carries both lines");
                server.send(FakeNreplServer.reply(stdin, Map.of("status", List.of("done"))));
                server.send(FakeNreplServer.reply(eval, Map.of("value", "3", "status", List.of("done"))));
                pump(deliveries, () -> !repl.isEvaluating() && repl.hasLiveInput());
                server.assertHealthy();
            } finally {
                h.close();
            }
        } finally {
            field.set(null, previous);
        }
    }
}
