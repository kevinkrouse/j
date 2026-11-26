/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.ModeList;
import org.armedbear.j.Position;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureModes;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Multi-project isolation: two projects on two fake nREPL servers sharing one
 * {@link ClojureRuntime}. A command for an unconnected project never touches
 * the connected project's server; reconnecting one project leaves the other's
 * session and consoles untouched while failing the first project's pending
 * callbacks exactly once; an editor switch during a connect completes the
 * connect for its own project only; stdin never crosses projects or sessions;
 * disconnecting one project leaves the other's output routing alive.
 *
 * <p>Assertions stay on flags, buffer state, submitted sources and server
 * request logs, never on prompt text.
 */
public class ClojureRuntimeIsolationTest {

    /**
     * Two Clojure projects (each a {@code deps.edn} directory with one source
     * file) sharing one runtime and one editor. The harness buffer belongs to
     * project A; project B's buffer is switched in and out like any file.
     */
    private static final class Projects implements AutoCloseable {
        final ClojureRuntime runtime;
        final EditorHarness harness;
        final Buffer bufferA;
        final Buffer bufferB;
        final String keyA;
        final String keyB;
        private final Field field;
        private final Object previous;

        Projects(Path dirA, Path dirB) throws Exception {
            ModeList modes = Editor.getModeList();
            if (modes.getModeFromModeName(ClojureReplMode.NAME) == null)
                modes.register(new ClojureModes());
            String source = "(defn f []\n  (work))\n";
            for (Path dir : List.of(dirA, dirB)) {
                Files.createDirectories(dir.resolve("src"));
                Files.writeString(dir.resolve("deps.edn"), "{}");
            }
            Path fileA = dirA.resolve("src/a.clj");
            Path fileB = dirB.resolve("src/b.clj");
            Files.writeString(fileA, source);
            Files.writeString(fileB, source);
            runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200);
            field = ClojureExtension.class.getDeclaredField("runtime");
            field.setAccessible(true);
            previous = field.get(null);
            field.set(null, runtime);
            harness = EditorHarness.create(source).mode(ClojureMode.create(90810));
            bufferA = harness.buffer();
            bufferA.setFile(File.getInstance(fileA.toString()));
            bufferB = new Buffer(File.getInstance(fileB.toString()));
            bufferB.setText(source);
            bufferB.setMode(ClojureMode.create(90811));
            keyA = ClojureCommands.projectKeyFor(harness.editor()).orElseThrow();
            show(bufferB);
            keyB = ClojureCommands.projectKeyFor(harness.editor()).orElseThrow();
            assertNotEquals(keyA, keyB, "the two project directories must yield distinct keys");
            show(bufferA);
        }

        void show(Buffer buffer) throws Exception {
            SwingUtilities.invokeAndWait(() -> harness.showBuffer(buffer));
        }

        void caret(Buffer buffer, int line, int offset) throws Exception {
            SwingUtilities.invokeAndWait(() -> {
                harness.editor().setMark(null);
                harness.editor().setDot(buffer.getLine(line), offset);
            });
        }

        void run(Runnable command) throws Exception {
            SwingUtilities.invokeAndWait(command);
        }

        String status() throws Exception {
            String[] status = new String[1];
            SwingUtilities.invokeAndWait(() -> status[0] = harness.status());
            return status[0];
        }

        /** Types text into the REPL's live prompt without submitting it. */
        void type(ClojureReplBuffer repl, String text) throws Exception {
            SwingUtilities.invokeAndWait(() -> {
                repl.withWriteLock(() -> repl.insertString(
                        new Position(repl.promptLine(), repl.promptOrigin()), text));
                harness.editor().setDot(repl.promptLine(), repl.promptOrigin() + text.length());
            });
        }

        /** Submits the REPL's live input through the real replEnter command. */
        void submit(ClojureReplBuffer repl) throws Exception {
            SwingUtilities.invokeAndWait(() -> {
                String input = repl.currentInputSource();
                harness.editor().setDot(repl.promptLine(),
                        repl.promptOrigin() + (input == null ? 0 : input.length()));
                harness.editor().executeCommand("replEnter");
            });
        }

        @Override
        public void close() throws Exception {
            try {
                harness.close();
                runtime.close();
            } finally {
                field.set(null, previous);
            }
        }
    }

    private static void await(BooleanSupplier condition, String what) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline)
                fail("Timed out waiting for " + what);
            SwingUtilities.invokeAndWait(() -> {});
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    private static String text(Buffer buffer) {
        StringBuilder sb = new StringBuilder();
        var line = buffer.getFirstLine();
        while (line != null) {
            sb.append(line.getText());
            if (line.next() != null)
                sb.append('\n');
            line = line.next();
        }
        return sb.toString();
    }

    @Test
    void commandForUnconnectedProjectBReportsNotConnectedAndSendsNothingToProjectA(@TempDir Path root)
            throws Exception {
        try (FakeNreplServer serverA = new FakeNreplServer();
             FakeNreplServer serverB = new FakeNreplServer();
             Projects p = new Projects(root.resolve("a"), root.resolve("b"))) {
            NreplSession sessionA = p.runtime.connect(p.keyA, serverA.endpoint());
            sessionA.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertFalse(p.runtime.isConnected(p.keyB), "project B was never connected");
            p.show(p.bufferB);
            p.caret(p.bufferB, 1, 3);
            p.run(ClojureSourceCommands::evalDefn);
            assertTrue(p.status().contains("Not connected"), p.status());
            // Nothing crossed into A's server: the next eval A's server sees is this marker.
            NreplSession.Request marker = sessionA.eval(NreplSession.Role.USER,
                    new NreplSession.Evaluation(":marker"));
            Map<String, Object> eval = serverA.next("eval");
            assertEquals(":marker", eval.get("code"),
                    "a command for unconnected B must not reach A's server");
            serverA.send(FakeNreplServer.reply(eval, Map.of("status", List.of("done"))));
            marker.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertFalse(p.runtime.isConnected(p.keyB), "the refused command did not connect B");
        }
    }

    @Test
    void reconnectingProjectAWhileBConnectedLeavesBUntouchedAndFailsApendingCallbacksOnce(@TempDir Path root)
            throws Exception {
        try (FakeNreplServer first = new FakeNreplServer();
             FakeNreplServer second = new FakeNreplServer();
             FakeNreplServer serverB = new FakeNreplServer();
             Projects p = new Projects(root.resolve("a"), root.resolve("b"))) {
            NreplSession a = p.runtime.connect(p.keyA, first.endpoint());
            NreplSession b = p.runtime.connect(p.keyB, serverB.endpoint());
            a.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            b.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            ClojureConsole bOutput = p.runtime.outputConsole(p.keyB).orElseThrow();
            ClojureReplBuffer bRepl = p.runtime.replConsole(p.keyB).orElseThrow();
            String bTextBefore = text(bOutput);
            // Two evals in flight on A when the user reconnects it.
            NreplSession.Request userEval = a.eval(NreplSession.Role.USER,
                    new NreplSession.Evaluation("(user-eval)"));
            NreplSession.Request toolEval = a.eval(NreplSession.Role.TOOLING,
                    new NreplSession.Evaluation("(tooling-eval)"));
            first.next("eval");
            first.next("eval"); // held: no response, both stay pending
            AtomicInteger userTerminal = new AtomicInteger();
            AtomicInteger toolTerminal = new AtomicInteger();
            userEval.result().whenComplete((reply, failure) -> userTerminal.incrementAndGet());
            toolEval.result().whenComplete((reply, failure) -> toolTerminal.incrementAndGet());
            NreplSession fresh = p.runtime.connect(p.keyA, second.endpoint());
            fresh.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            a.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class,
                    () -> userEval.result().toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertThrows(ExecutionException.class,
                    () -> toolEval.result().toCompletableFuture().get(4, TimeUnit.SECONDS));
            p.run(() -> {});
            assertEquals(1, userTerminal.get(), "the user callback got exactly one terminal outcome");
            assertEquals(1, toolTerminal.get(), "the tooling callback got exactly one terminal outcome");
            assertFalse(p.runtime.isCurrent(p.keyA, a));
            assertTrue(p.runtime.isCurrent(p.keyA, fresh));
            // B is untouched by A's reconnect: same session, same consoles, no new text.
            assertSame(b, p.runtime.session(p.keyB).orElseThrow());
            assertEquals(NreplSession.State.READY, b.state());
            assertTrue(p.runtime.isCurrent(p.keyB, b));
            assertSame(bOutput, p.runtime.outputConsole(p.keyB).orElseThrow());
            assertSame(bRepl, p.runtime.replConsole(p.keyB).orElseThrow());
            assertEquals(bTextBefore, text(bOutput), "B's output console is untouched");
            assertFalse(text(bOutput).contains("disconnected"), "A's reconnect does not reach B: " + text(bOutput));
            serverB.assertHealthy();
            // B is still fully usable: its eval routes to B's own server.
            NreplSession.Request probe = b.eval(NreplSession.Role.USER,
                    new NreplSession.Evaluation("(probe)"));
            Map<String, Object> probeRequest = serverB.next("eval");
            assertEquals("(probe)", probeRequest.get("code"));
            serverB.send(FakeNreplServer.reply(probeRequest,
                    Map.of("out", "ok\n", "value", "ok", "status", List.of("done"))));
            probe.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
            await(() -> text(bOutput).contains("ok"), "B's output routing alive after A's reconnect");
        }
    }

    @Test
    void editorSwitchToProjectBBufferDuringAConnectCompletesAOnly(@TempDir Path root) throws Exception {
        try (FakeNreplServer serverA = new FakeNreplServer(false);
             FakeNreplServer serverB = new FakeNreplServer();
             Projects p = new Projects(root.resolve("a"), root.resolve("b"))) {
            NreplSession a = p.runtime.connect(p.keyA, serverA.endpoint());
            assertEquals(NreplSession.State.CONNECTING, a.state());
            // The user switches to a project-B buffer while A's handshake is in flight.
            p.show(p.bufferB);
            Map<String, Object> userClone = serverA.next("clone");
            Map<String, Object> toolClone = serverA.next("clone");
            serverA.send(FakeNreplServer.reply(userClone,
                    Map.of("new-session", FakeNreplServer.USER, "status", List.of("done"))));
            serverA.send(FakeNreplServer.reply(toolClone,
                    Map.of("new-session", FakeNreplServer.TOOL, "status", List.of("done"))));
            for (int i = 0; i < 2; ++i) {
                Map<String, Object> describe = serverA.next("describe");
                Map<String, Object> ops = new HashMap<>();
                for (String operation : serverA.operations)
                    ops.put(operation, Map.of());
                String namespace = FakeNreplServer.USER.equals(describe.get("session"))
                        ? "start-user" : "start-tool";
                serverA.send(FakeNreplServer.reply(describe, Map.of("ops", ops,
                        "aux", Map.of("current-ns", namespace), "status", List.of("done"))));
            }
            a.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            // A's connect completed for A only.
            assertEquals(NreplSession.State.READY, a.state());
            assertTrue(p.runtime.isCurrent(p.keyA, a));
            assertTrue(p.runtime.isConnected(p.keyA));
            assertTrue(p.runtime.outputConsole(p.keyA).isPresent());
            assertTrue(p.runtime.replConsole(p.keyA).isPresent());
            // B stays unconnected: the switch never started or redirected a connect.
            assertFalse(p.runtime.isConnected(p.keyB));
            assertTrue(p.runtime.session(p.keyB).isEmpty());
            assertTrue(p.runtime.outputConsole(p.keyB).isEmpty());
            // The editor stayed on B's buffer.
            p.run(() -> assertEquals(p.bufferB, p.harness.editor().getBuffer()));
        }
    }

    @Test
    void stdinNeverCrossesProjects(@TempDir Path root) throws Exception {
        try (FakeNreplServer serverA = new FakeNreplServer();
             FakeNreplServer serverB = new FakeNreplServer();
             Projects p = new Projects(root.resolve("a"), root.resolve("b"))) {
            NreplSession a = p.runtime.connect(p.keyA, serverA.endpoint());
            NreplSession b = p.runtime.connect(p.keyB, serverB.endpoint());
            a.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            b.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            ClojureReplBuffer replA = p.runtime.replConsole(p.keyA).orElseThrow();
            ClojureReplBuffer replB = p.runtime.replConsole(p.keyB).orElseThrow();
            replA.setMode(ClojureReplMode.create(90812));
            replB.setMode(ClojureReplMode.create(90813));
            // A's user session blocks on (read-line).
            NreplSession.Request evalA = a.eval(NreplSession.Role.USER,
                    new NreplSession.Evaluation("(read-line)"));
            Map<String, Object> evalARequest = serverA.next("eval");
            p.run(() -> {
                replA.setEvaluating(true);
                replA.setPendingEvalId(evalA.id());
            });
            serverA.send(FakeNreplServer.reply(evalARequest, Map.of("status", List.of("need-input"))));
            await(() -> replA.hasLiveInput()
                    && replA.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN, "A's raw stdin prompt");
            assertTrue(a.inputWaiting(NreplSession.Role.USER));
            // Half-type A's answer without submitting it.
            p.show(replA);
            p.type(replA, "a-input");
            // B's REPL blocks on its own (read-line) and submits its own input.
            NreplSession.Request evalB = b.eval(NreplSession.Role.USER,
                    new NreplSession.Evaluation("(read-line)"));
            Map<String, Object> evalBRequest = serverB.next("eval");
            p.show(replB);
            await(() -> replB.hasLiveInput(), "B's ready prompt");
            p.run(() -> {
                replB.setEvaluating(true);
                replB.setPendingEvalId(evalB.id());
            });
            serverB.send(FakeNreplServer.reply(evalBRequest, Map.of("status", List.of("need-input"))));
            await(() -> replB.hasLiveInput()
                    && replB.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN, "B's raw stdin prompt");
            p.type(replB, "b-input");
            p.submit(replB);
            Map<String, Object> stdinB = serverB.next("stdin");
            assertEquals("b-input\n", stdinB.get("stdin"), "B's server receives B's input");
            assertEquals(FakeNreplServer.USER, stdinB.get("session"));
            // A's input wait is untouched by B's submission.
            assertTrue(a.inputWaiting(NreplSession.Role.USER), "A still waits for its own stdin");
            assertEquals(ClojureReplBuffer.InputMode.RAW_STDIN, replA.inputMode());
            assertTrue(replA.hasLiveInput());
            assertEquals("a-input", replA.currentInputSource());
            assertEquals(evalA.id(), replA.pendingEvalId());
            // A's own stdin ack completes A only.
            p.show(replA);
            p.submit(replA);
            Map<String, Object> stdinA = serverA.next("stdin");
            assertEquals("a-input\n", stdinA.get("stdin"), "A's server receives A's input");
            assertEquals(FakeNreplServer.USER, stdinA.get("session"));
            serverA.send(FakeNreplServer.reply(stdinA, Map.of("status", List.of("done"))));
            serverA.send(FakeNreplServer.reply(evalARequest,
                    Map.of("value", "\"a-input\"", "status", List.of("done"))));
            await(() -> !replA.isEvaluating() && replA.hasLiveInput(), "A's eval completed");
            assertFalse(a.inputWaiting(NreplSession.Role.USER));
            // B is untouched by A's completion: its own stdin is still unacknowledged
            // (its wait was consumed by B's input, not A's) and its eval still runs.
            assertFalse(b.inputWaiting(NreplSession.Role.USER), "B's wait was consumed by B's own input");
            assertTrue(replB.isEvaluating());
            assertEquals(evalB.id(), replB.pendingEvalId());
            assertFalse(evalB.result().toCompletableFuture().isDone(), "A's ack never completes B");
            // Finish B on its own server.
            serverB.send(FakeNreplServer.reply(stdinB, Map.of("status", List.of("done"))));
            serverB.send(FakeNreplServer.reply(evalBRequest,
                    Map.of("value", "\"b-input\"", "status", List.of("done"))));
            await(() -> !replB.isEvaluating(), "B's eval completed");
            evalA.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
            evalB.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void disconnectingProjectALeavesProjectBOutputRoutingAlive(@TempDir Path root) throws Exception {
        try (FakeNreplServer serverA = new FakeNreplServer();
             FakeNreplServer serverB = new FakeNreplServer();
             Projects p = new Projects(root.resolve("a"), root.resolve("b"))) {
            NreplSession a = p.runtime.connect(p.keyA, serverA.endpoint());
            NreplSession b = p.runtime.connect(p.keyB, serverB.endpoint());
            a.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            b.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            ClojureConsole bOutput = p.runtime.outputConsole(p.keyB).orElseThrow();
            p.runtime.disconnect(p.keyA);
            a.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertFalse(p.runtime.isConnected(p.keyA));
            assertTrue(p.runtime.session(p.keyA).isEmpty());
            assertTrue(p.runtime.outputConsole(p.keyA).isEmpty());
            // B's output routing is alive after A's disconnect.
            NreplSession.Request evalB = b.eval(NreplSession.Role.USER,
                    new NreplSession.Evaluation("(println \"b-after\")"));
            Map<String, Object> evalBRequest = serverB.next("eval");
            serverB.send(FakeNreplServer.reply(evalBRequest,
                    Map.of("out", "b-after\n", "value", "nil", "status", List.of("done"))));
            evalB.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
            await(() -> text(bOutput).contains("b-after"), "B's output routed after A disconnected");
            assertTrue(p.runtime.isCurrent(p.keyB, b));
            assertEquals(NreplSession.State.READY, b.state());
            serverA.assertHealthy();
            serverB.assertHealthy();
        }
    }
}
