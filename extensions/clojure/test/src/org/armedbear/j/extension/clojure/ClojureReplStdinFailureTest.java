/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;

public class ClojureReplStdinFailureTest {
    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline)
                fail("Timed out waiting for REPL state");
            SwingUtilities.invokeAndWait(() -> {});
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    @Test
    void rejectedStdinRestoresInputAndAllowsRetry() throws Exception {
        Field field = ClojureExtension.class.getDeclaredField("runtime");
        field.setAccessible(true);
        Object previous = field.get(null);
        LinkedBlockingQueue<Runnable> deliveries = new LinkedBlockingQueue<>();
        try (FakeNreplServer server = new FakeNreplServer();
             ClojureRuntime runtime = new ClojureRuntime(deliveries::add, 100)) {
            field.set(null, runtime);
            NreplSession session = runtime.connect("stdin-retry", server.endpoint());
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            ClojureReplBuffer repl = runtime.replConsole("stdin-retry").orElseThrow();
            repl.setMode(ClojureReplMode.create(90510));
            EditorHarness h = EditorHarness.create();
            try {
                h.showBuffer(repl);
                NreplSession.Request eval = session.eval(NreplSession.Role.USER,
                        new NreplSession.Evaluation("(read-line)"));
                Map<String, Object> evalRequest = server.next("eval");
                repl.setEvaluating(true);
                repl.setPendingEvalId(eval.id());
                server.send(FakeNreplServer.reply(evalRequest, Map.of("status", List.of("need-input"))));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!repl.hasLiveInput()) {
                    long remaining = deadline - System.nanoTime();
                    assertTrue(remaining > 0, "missing need-input event");
                    Runnable task = deliveries.poll(remaining, TimeUnit.NANOSECONDS);
                    assertNotNull(task, "missing queued nREPL event");
                    SwingUtilities.invokeAndWait(task);
                }
                Editor editor = h.editor();
                SwingUtilities.invokeAndWait(() -> {
                    editor.setDot(repl.promptLine(), repl.promptOrigin());
                    editor.insertString("unfinished");
                    editor.executeCommand("replEnter");
                });
                Map<String, Object> input = server.next("stdin");
                assertEquals("unfinished\n", input.get("stdin"));
                server.send(FakeNreplServer.reply(input, Map.of("status", List.of("error", "done"))));
                await(() -> repl.hasLiveInput() && "unfinished".equals(repl.currentInputSource()));
                assertTrue(repl.isEvaluating());
                assertTrue(session.inputWaiting(NreplSession.Role.USER));
                SwingUtilities.invokeAndWait(() -> editor.executeCommand("replEnter"));
                Map<String, Object> retry = server.next("stdin");
                assertEquals("unfinished\n", retry.get("stdin"));
                server.send(FakeNreplServer.reply(retry, Map.of("status", List.of("done"))));
                server.send(FakeNreplServer.reply(evalRequest, Map.of("value", "\"unfinished\"", "status", List.of("done"))));
                eval.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
            } finally {
                h.close();
            }
        } finally {
            field.set(null, previous);
        }
    }
}
