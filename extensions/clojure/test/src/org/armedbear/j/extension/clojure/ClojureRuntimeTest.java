/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.junit.jupiter.api.Test;

public class ClojureRuntimeTest {
    private static final class Deferred {
        final ClojureRuntime runtime;
        final List<Runnable> drains = new ArrayList<>();
        Deferred() {
            runtime = new ClojureRuntime(drains::add, 100);
        }
        void drainAll() {
            while (!drains.isEmpty())
                drains.remove(0).run();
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
    void sessionEventsRouteToTheOutputConsole() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplSession session = d.runtime.connect("proj", server.endpoint());
                session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NreplSession.Request eval = session.eval(NreplSession.Role.USER,
                        new NreplSession.Evaluation("(println \"hi\")"));
                server.send(FakeNreplServer.reply(server.next("eval"),
                        Map.of("out", "hi\n", "value", "nil", "status", List.of("done"))));
                eval.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                d.drainAll();
                String rendered = text(d.runtime.outputConsole("proj").orElseThrow());
                assertTrue(rendered.contains("hi"), "stdout routed: " + rendered);
                assertTrue(rendered.contains("nil"), "value routed: " + rendered);
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void journalTraceAndDiagnosticsPumpToTheMessagesConsole() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplSession session = d.runtime.connect("proj", server.endpoint());
                session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NreplJournal journal = d.runtime.journal("proj").orElseThrow();
                journal.setTracing(true);
                journal.trace("conn-1", true, Map.of("op", "eval", "code", "(+ 1 2)"));
                journal.diagnostic("conn-1", "something noteworthy");
                d.runtime.pumpMessages("proj");
                d.drainAll();
                String rendered = text(d.runtime.messagesConsole("proj").orElseThrow());
                assertTrue(rendered.contains("TRACE"), "trace routed: " + rendered);
                assertTrue(rendered.contains("eval"), "trace content: " + rendered);
                assertTrue(rendered.contains("something noteworthy"), "diagnostic routed: " + rendered);
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void repeatedPumpsDoNotReplayAlreadyDeliveredMessages() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplSession session = d.runtime.connect("proj", server.endpoint());
                session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                d.runtime.journal("proj").orElseThrow().diagnostic("c", "only-once");
                d.runtime.pumpMessages("proj");
                d.runtime.pumpMessages("proj");
                d.drainAll();
                String rendered = text(d.runtime.messagesConsole("proj").orElseThrow());
                assertEquals(1, occurrences(rendered, "only-once"), "cursor prevents replay: " + rendered);
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void disconnectRemovesConsolesAndClosesConnection() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplSession session = d.runtime.connect("proj", server.endpoint());
                session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                d.runtime.disconnect("proj");
                session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                assertFalse(d.runtime.isConnected("proj"));
                assertFalse(d.runtime.outputConsole("proj").isPresent());
                assertFalse(d.runtime.messagesConsole("proj").isPresent());
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void reconnectKeepsBuffersClosesOldSessionAndResetsMessageCursor() throws Exception {
        try (FakeNreplServer first = new FakeNreplServer(); FakeNreplServer second = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplSession old = d.runtime.connect("proj", first.endpoint());
                old.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                d.runtime.journal("proj").orElseThrow().diagnostic("c", "old-message");
                d.runtime.pumpMessages("proj");
                d.drainAll();
                ClojureConsole output = d.runtime.outputConsole("proj").orElseThrow();
                ClojureConsole messages = d.runtime.messagesConsole("proj").orElseThrow();
                messages.relink(); // in the buffer list, so a wrongful retire would be observable
                NreplSession fresh = d.runtime.connect("proj", second.endpoint());
                fresh.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                old.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                assertEquals(NreplSession.State.CLOSED, old.state(), "the replaced session is closed");
                assertEquals(NreplSession.State.READY, fresh.state());
                assertTrue(d.runtime.isCurrent("proj", fresh));
                assertFalse(d.runtime.isCurrent("proj", old));
                d.drainAll();
                assertSame(output, d.runtime.outputConsole("proj").orElseThrow(), "the output console is kept");
                assertSame(messages, d.runtime.messagesConsole("proj").orElseThrow(), "the messages console is kept");
                assertTrue(Editor.getBufferList().contains(messages), "the kept console is not retired");
                assertFalse(text(output).contains("disconnected"),
                        "the old session's close does not leak into the kept console: " + text(output));
                d.runtime.journal("proj").orElseThrow().diagnostic("c", "fresh-message");
                d.runtime.pumpMessages("proj");
                d.drainAll();
                String rendered = text(messages);
                assertTrue(rendered.contains("fresh-message"), "the new journal is pumped from its start: " + rendered);
                assertEquals(1, occurrences(rendered, "old-message"), "the old journal is not replayed: " + rendered);
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void reconnectFromTheReplKeepsItsTranscriptHistoryAndAbandonsTheOldEval() throws Exception {
        try (FakeNreplServer first = new FakeNreplServer(); FakeNreplServer second = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplSession old = d.runtime.connect("proj", first.endpoint());
                old.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                d.drainAll();
                ClojureReplBuffer repl = d.runtime.replConsole("proj").orElseThrow();
                repl.relink();
                repl.addHistory("(def a 1)");
                repl.transcriptWrite("earlier output\n");
                // An eval in flight on the old session when the user reconnects.
                repl.commitInputAsTranscript();
                repl.setEvaluating(true);
                repl.setPendingEvalId("old-eval");
                NreplSession fresh = d.runtime.connect("proj", second.endpoint());
                fresh.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                old.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                d.drainAll();
                assertSame(repl, d.runtime.replConsole("proj").orElseThrow(), "the same REPL buffer is kept");
                assertTrue(Editor.getBufferList().contains(repl), "the REPL is not retired by a reconnect");
                assertEquals(List.of("(def a 1)"), repl.history(), "history survives");
                assertTrue(text(repl).contains("earlier output"), "transcript survives: " + text(repl));
                assertFalse(repl.isEvaluating(), "the old session's eval can never finish; it is abandoned");
                assertTrue(repl.hasLiveInput(), "the new session's prompt is shown");
                assertFalse(text(repl).contains("(disconnected"),
                        "the old session's DISCONNECTED does not reach the kept REPL: " + text(repl));
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void disconnectClosesAndRemovesOnlyThatProject() throws Exception {
        try (FakeNreplServer a = new FakeNreplServer(); FakeNreplServer b = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplSession first = d.runtime.connect("a", a.endpoint());
                NreplSession second = d.runtime.connect("b", b.endpoint());
                first.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                second.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                d.runtime.disconnect("a");
                first.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                assertFalse(d.runtime.session("a").isPresent());
                assertTrue(d.runtime.isConnected("b"));
                assertSame(second, d.runtime.session("b").orElseThrow());
                d.runtime.disconnect("never-connected"); // harmless
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void closeClosesEverySessionAndRejectsLaterConnects() throws Exception {
        try (FakeNreplServer a = new FakeNreplServer(); FakeNreplServer b = new FakeNreplServer()) {
            Deferred d = new Deferred();
            NreplSession first = d.runtime.connect("a", a.endpoint());
            NreplSession second = d.runtime.connect("b", b.endpoint());
            first.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            second.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            d.runtime.close();
            first.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
            second.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertFalse(d.runtime.session("a").isPresent());
            assertFalse(d.runtime.session("b").isPresent());
            assertThrows(IllegalStateException.class, () -> d.runtime.connect("a", a.endpoint()));
        }
    }

    @Test
    void concurrentConnectDisconnectCloseNeverLeaksASession() throws Throwable {
        try (FakeNreplServer server = new FakeNreplServer()) {
            // Buffer teardown is scheduled from both churn threads; a no-op
            // scheduler keeps that off Deferred's unsynchronized list.
            ClojureRuntime runtime = new ClojureRuntime(task -> {}, 100);
            List<NreplSession> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
            java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
            // Worker failures are recorded, not just thrown: a dead worker thread
            // would otherwise satisfy the isAlive() check below.
            java.util.function.Function<Boolean, Runnable> churn = disconnect -> () -> {
                try {
                    while (!stop.get()) {
                        seen.add(runtime.connect("k", server.endpoint()));
                        if (disconnect)
                            runtime.disconnect("k");
                        Thread.sleep(2);
                    }
                }
                catch (IllegalStateException closed) {
                    // Connect after close: the expected way out.
                }
                catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            };
            Thread a = new Thread(churn.apply(true));
            Thread b = new Thread(churn.apply(false));
            a.start();
            b.start();
            Thread.sleep(300);
            runtime.close();
            stop.set(true);
            a.join(5000);
            b.join(5000);
            if (failure.get() != null)
                throw failure.get();
            assertFalse(a.isAlive() || b.isAlive(), "churn threads stopped");
            // Every session ever handed out must reach CLOSED: a put-after-close
            // would leak one that never does.
            for (NreplSession s : seen)
                s.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertFalse(runtime.session("k").isPresent(), "no connection survives close");
        }
    }

    @Test
    void replBufferReceivesRoutedEventsAndIsRetiredOnDisconnect() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplSession session = d.runtime.connect("proj", server.endpoint());
                session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                ClojureReplBuffer repl = d.runtime.replConsole("proj").orElseThrow();
                repl.showPrompt("user");
                NreplSession.Request eval = session.eval(NreplSession.Role.USER,
                        new NreplSession.Evaluation("(println \"hi\")"));
                server.send(FakeNreplServer.reply(server.next("eval"),
                        Map.of("out", "hi\n", "value", "nil", "status", List.of("done"))));
                eval.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                d.drainAll();
                String rendered = text(repl);
                assertTrue(rendered.contains("hi"), "stdout routed to repl: " + rendered);
                assertTrue(rendered.contains("nil"), "value routed to repl: " + rendered);
                // The done event cleared evaluating and re-showed the prompt.
                assertFalse(repl.isEvaluating());
                assertTrue(repl.hasLiveInput());
                // Disconnect retires the repl buffer.
                repl.relink();
                d.runtime.disconnect("proj");
                session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                d.drainAll();
                assertFalse(Editor.getBufferList().contains(repl),
                        "the repl buffer is retired on disconnect");
                repl.transcriptWrite("late\n");
                assertFalse(text(repl).contains("late"),
                        "the retired repl drops late writes");
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void toolingInputIsInterruptedInItsOwnSession() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplSession session = d.runtime.connect("proj", server.endpoint());
                session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NreplSession.Request eval = session.eval(NreplSession.Role.TOOLING,
                        new NreplSession.Evaluation("(read-line)"));
                Map<String, Object> original = server.next("eval");
                server.send(FakeNreplServer.reply(original, Map.of("status", List.of("need-input"))));
                Map<String, Object> interrupt = server.next("interrupt");
                assertEquals(FakeNreplServer.TOOL, interrupt.get("session"));
                assertEquals(eval.id(), interrupt.get("interrupt-id"));
                server.send(FakeNreplServer.reply(original, Map.of("status", List.of("interrupted", "done"))));
                server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("done"))));
                assertTrue(eval.result().toCompletableFuture().get(5, TimeUnit.SECONDS).interrupted());
                d.drainAll();
                assertTrue(text(d.runtime.replConsole("proj").orElseThrow()).contains("tooling requested input"));
                assertEquals(NreplSession.State.READY, session.state());
            } finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void rejectedToolingInterruptClosesConnectionRatherThanLeavingEvalStuck() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplSession session = d.runtime.connect("proj", server.endpoint());
                session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NreplSession.Request eval = session.eval(NreplSession.Role.TOOLING,
                        new NreplSession.Evaluation("(read-line)"));
                Map<String, Object> original = server.next("eval");
                server.send(FakeNreplServer.reply(original, Map.of("status", List.of("need-input"))));
                Map<String, Object> interrupt = server.next("interrupt");
                server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("error", "done"))));
                assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> eval.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertEquals(NreplSession.State.CLOSED, session.state());
            } finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void ignoredToolingInterruptEventuallyClosesConnection() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplSession session = d.runtime.connect("proj", server.endpoint());
                session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NreplSession.Request eval = session.eval(NreplSession.Role.TOOLING,
                        new NreplSession.Evaluation("(read-line)"));
                Map<String, Object> original = server.next("eval");
                server.send(FakeNreplServer.reply(original, Map.of("status", List.of("need-input"))));
                Map<String, Object> interrupt = server.next("interrupt");
                server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("done"))));
                assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> eval.result().toCompletableFuture().get(10, TimeUnit.SECONDS));
                assertEquals(NreplSession.State.CLOSED, session.state());
            } finally {
                d.runtime.close();
            }
        }
    }

    private static int occurrences(String haystack, String needle) {
        int count = 0;
        for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + needle.length()))
            ++count;
        return count;
    }
}
