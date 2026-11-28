/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.armedbear.j.extension.clojure.NreplSession.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class NreplToolingReplacementTest {
    private static final Map<String, Object> OPERATIONS = Map.of("clone", Map.of(), "describe", Map.of(),
            "eval", Map.of(), "load-file", Map.of(), "stdin", Map.of(), "interrupt", Map.of(), "close", Map.of());

    private static Reply result(Request request) throws Exception {
        return request.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static void await(CompletionStage<?> stage) throws Exception {
        stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static IOException failed(CompletionStage<?> stage) {
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
        return assertInstanceOf(IOException.class, failure.getCause());
    }

    private static NreplSession connected(FakeNreplServer server, Consumer<Event> events) throws Exception {
        NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(), events);
        try {
            return session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
        catch (Exception failure) {
            shutdown(session);
            throw failure;
        }
    }

    private static void shutdown(NreplSession session) throws Exception {
        session.close();
        session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
    }

    private static Event event(ArrayBlockingQueue<Event> events, Predicate<Event> predicate) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (true) {
            Event event = events.poll(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            assertNotNull(event, "Expected nREPL event did not arrive");
            if (predicate.test(event))
                return event;
        }
    }

    private static Map<String, Object> describeReply(Map<String, Object> request) {
        return FakeNreplServer.reply(request, Map.of("ops", OPERATIONS,
                "aux", Map.of("current-ns", "user"), "status", List.of("done")));
    }

    /** A namespace setup the server never finishes, then the replacement it forces. */
    private static Map<String, Object> stuckSetup(FakeNreplServer server, NreplSession session, Request[] stuck) throws Exception {
        stuck[0] = session.evalNamespaceSetup(new Evaluation("(require 'app.slow)", "user", null, 1, 0));
        Map<String, Object> request = server.next("eval");
        assertEquals(FakeNreplServer.TOOL, request.get("session"));
        assertEquals(FakeNreplServer.TOOL, stuck[0].sessionId());
        await(session.replaceTooling(FakeNreplServer.TOOL));
        Map<String, Object> clone = server.next();
        assertEquals("clone", clone.get("op"));
        assertFalse(clone.containsKey("session"), "The replacement is a fresh clone");
        Map<String, Object> describe = server.next();
        assertEquals("describe", describe.get("op"));
        assertEquals(FakeNreplServer.tool(2), describe.get("session"));
        assertEquals(FakeNreplServer.tool(2), session.sessionId(Role.TOOLING).orElseThrow());
        return request;
    }

    @Test
    void retiredRequestsLateMessagesSettleOnlyTheirOwnRequest() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, events::add);
            try {
                Request[] stuck = new Request[1];
                Map<String, Object> stuckRequest = stuckSetup(server, session, stuck);
                assertEquals("start-tool", session.namespace(Role.TOOLING).orElseThrow());

                Request fresh = session.eval(Role.TOOLING, new Evaluation(":fresh"));
                Map<String, Object> freshRequest = server.next("eval");
                assertEquals(FakeNreplServer.tool(2), freshRequest.get("session"));
                assertEquals(FakeNreplServer.tool(2), fresh.sessionId());
                assertTrue(session.busy(Role.TOOLING));

                server.send(FakeNreplServer.reply(stuckRequest, Map.of("status", List.of("need-input"))));
                Event needInput = event(events, e -> e.kind() == Kind.NEED_INPUT);
                assertEquals(stuck[0].id(), needInput.requestId());
                assertEquals(FakeNreplServer.TOOL, needInput.sessionId());
                assertEquals(Role.TOOLING, needInput.role());
                assertEquals(ToolingInput.NONE, session.toolingInput(stuck[0].id()));
                assertFalse(session.inputWaiting(Role.TOOLING), "The replacement is not waiting for input");

                server.send(Map.of("session", FakeNreplServer.TOOL, "err", "late diagnostic\n"));
                Event err = event(events, e -> e.kind() == Kind.ERR);
                assertEquals(Role.TOOLING, err.role());
                assertEquals(FakeNreplServer.TOOL, err.sessionId());

                server.send(FakeNreplServer.reply(stuckRequest, Map.of("err", "Syntax error\n", "value", ":late",
                        "ns", "app.slow", "status", List.of("done"))));
                Reply late = result(stuck[0]);
                assertEquals(":late", late.value());
                assertTrue(((String) late.data().get("err")).contains("Syntax error"));
                assertEquals(ToolingInput.NONE, session.toolingInput(stuck[0].id()));
                assertFalse(fresh.result().toCompletableFuture().isDone());
                assertEquals("start-tool", session.namespace(Role.TOOLING).orElseThrow());
                assertEquals(FakeNreplServer.tool(2), session.sessionId(Role.TOOLING).orElseThrow());

                server.send(FakeNreplServer.reply(freshRequest, Map.of("value", ":fresh", "status", List.of("done"))));
                Reply reply = result(fresh);
                assertEquals(":fresh", reply.value());
                assertFalse(reply.data().containsKey("err"), "The retired request's stderr stays its own");
                assertFalse(session.busy(Role.TOOLING));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void olderStdinAckCannotConsumeTheNextReadsRecovery() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            try (NreplSession session = connected(server, events::add)) {
                session.eval(Role.USER, new Evaluation("(repeatedly 2 read-line)"));
                Map<String, Object> eval = server.next("eval");
                Map<String, Object> need = FakeNreplServer.reply(eval, Map.of("status", List.of("need-input")));
                server.send(need);
                event(events, e -> e.kind() == Kind.NEED_INPUT);
                Request first = session.stdin(Role.USER, "a\n");
                Map<String, Object> a = server.next("stdin");
                server.send(need);
                event(events, e -> e.kind() == Kind.NEED_INPUT);
                Request second = session.stdin(Role.USER, "b\n");
                Map<String, Object> b = server.next("stdin");
                server.send(FakeNreplServer.reply(a, Map.of("status", List.of("done"))));
                server.send(FakeNreplServer.reply(b, Map.of("status", List.of("error", "done"))));
                result(first);
                assertTrue(result(second).error());
                assertTrue(session.inputWaiting(Role.USER));
            }
        }
    }

    @Test
    void malformedLateValueFailsOnlyTheRetiredRequest() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server, ignored -> {})) {
            Request[] pending = new Request[1];
            Map<String, Object> old = stuckSetup(server, session, pending);
            server.send(FakeNreplServer.reply(old, Map.of("value", 42L, "status", List.of("done"))));
            failed(pending[0].result());
            Request user = session.eval(Role.USER, new Evaluation(":live"));
            server.send(FakeNreplServer.reply(server.next("eval"), Map.of("value", ":live", "status", List.of("done"))));
            assertEquals(":live", result(user).value());
        }
    }

    @Test
    void unansweredReplacementDescribeDisablesToolingButLeavesUserConnected() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = NreplSession.connect(server.endpoint(), Duration.ofSeconds(2),
                        new NreplJournal(), ignored -> {})) {
            await(session.ready());
            server.answerDescribe = false;
            Request stuck = session.evalNamespaceSetup(new Evaluation("(ns app.slow)"));
            server.next("eval");
            CompletionStage<Void> replacement = session.replaceTooling(stuck.sessionId());
            Map<String, Object> describe = server.next("describe");
            IOException timeout = failed(replacement);
            assertTrue(timeout.getMessage().contains("timed out"), timeout.getMessage());
            assertTrue(timeout.getMessage().contains("reconnect"), timeout.getMessage());
            server.send(describeReply(describe));
            Request user = session.eval(Role.USER, new Evaluation(":still-here"));
            Map<String, Object> eval = server.next();
            assertEquals(FakeNreplServer.USER, eval.get("session"));
            server.send(FakeNreplServer.reply(eval, Map.of("value", ":still-here", "status", List.of("done"))));
            assertEquals(":still-here", result(user).value());
            assertEquals(timeout.getMessage(), failed(session.toolingReady()).getMessage());
        }
    }

    @Test
    void retiredLoadDescribeCannotReclassifyTheUserSession() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server, ignored -> {})) {
            server.answerDescribe = false;
            Request load = session.loadFile(Role.TOOLING, "(ns old)", "old.clj", "old.clj");
            server.send(FakeNreplServer.reply(server.next("load-file"), Map.of("status", List.of("done"))));
            result(load);
            Map<String, Object> old = server.next("describe");
            CompletionStage<Void> replaced = session.replaceTooling(FakeNreplServer.TOOL);
            server.send(describeReply(server.next("describe")));
            await(replaced);
            Request marker = session.eval(Role.USER, new Evaluation(":marker"));
            Map<String, Object> user = server.next("eval");
            server.send(FakeNreplServer.reply(old, Map.of("ops", Map.of("cljs-eval", Map.of()),
                    "status", List.of("done"))));
            server.send(FakeNreplServer.reply(user, Map.of("status", List.of("done"))));
            result(marker);
            assertFalse(session.capabilities().contains("cljs-eval"));
            assertEquals(Dialect.CLJ, session.dialect(Role.USER));
        }
    }

    @Test
    void setupRequestingStdinRetiresWithoutDisturbingTheUserRead() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                ClojureRuntime runtime = new ClojureRuntime(task -> {}, 100)) {
            runtime.setSetupCancelWait(Duration.ofMillis(25));
            NreplSession session = runtime.connect("proj", server.endpoint());
            await(session.ready());
            Request read = session.eval(Role.USER, new Evaluation("(read-line)"));
            Map<String, Object> user = server.next("eval");
            server.send(FakeNreplServer.reply(user, Map.of("status", List.of("need-input"))));

            NamespaceSetup gate = runtime.namespaceSetup("proj", session).orElseThrow();
            CompletionStage<Void> waiting = gate.ensure("app.slow", "(ns app.slow)", false);
            Map<String, Object> setup = server.next("eval");
            server.send(FakeNreplServer.reply(setup, Map.of("status", List.of("need-input"))));
            Map<String, Object> interrupt = server.next();
            assertEquals("interrupt", interrupt.get("op"));
            assertEquals(setup.get("id"), interrupt.get("interrupt-id"));
            server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("error", "done"))));
            assertInstanceOf(NamespaceSetup.SetupCancelled.class, failed(waiting));
            assertEquals(FakeNreplServer.tool(2), server.next("describe").get("session"));
            await(session.toolingReady());

            Request probe = session.eval(Role.TOOLING, new Evaluation(":fresh"));
            Map<String, Object> fresh = server.next("eval");
            server.send(FakeNreplServer.reply(setup, Map.of("status", List.of("need-input"))));
            server.send(FakeNreplServer.reply(fresh, Map.of("value", ":fresh", "status", List.of("done"))));
            assertEquals(":fresh", result(probe).value()); // the retired input event has been processed
            assertTrue(session.inputWaiting(Role.USER));
            Request answer = session.stdin(Role.USER, "answer\n");
            Map<String, Object> stdin = server.next();
            assertEquals("stdin", stdin.get("op"), "late need-input must not send another interrupt");
            assertEquals(FakeNreplServer.USER, stdin.get("session"));
            server.send(FakeNreplServer.reply(stdin, Map.of("status", List.of("done"))));
            server.send(FakeNreplServer.reply(user, Map.of("value", "\"answer\"", "status", List.of("done"))));
            result(answer);
            assertEquals("\"answer\"", result(read).value());
        }
    }

    @Test
    void interruptByIdReachesTheRetiredSessionItWasSentOn() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = connected(server, ignored -> {});
            try {
                Request[] stuck = new Request[1];
                Map<String, Object> stuckRequest = stuckSetup(server, session, stuck);
                assertFalse(session.busy(Role.TOOLING), "A retired request does not occupy the replacement");

                Request interrupt = session.interrupt(Role.TOOLING, stuck[0].id());
                Map<String, Object> interruptRequest = server.next("interrupt");
                assertEquals(FakeNreplServer.TOOL, interruptRequest.get("session"));
                assertEquals(FakeNreplServer.TOOL, interrupt.sessionId());
                assertEquals(stuck[0].id(), interruptRequest.get("interrupt-id"));
                server.send(FakeNreplServer.reply(interruptRequest, Map.of("status", List.of("done"))));
                result(interrupt);
                server.send(FakeNreplServer.reply(stuckRequest, Map.of("status", List.of("interrupted", "done"))));
                assertTrue(result(stuck[0]).interrupted());

                // Without a known target, an interrupt goes to the current session.
                Request idle = session.interrupt(Role.TOOLING, null);
                assertEquals(FakeNreplServer.tool(2), server.next("interrupt").get("session"));
                assertEquals(FakeNreplServer.tool(2), idle.sessionId());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void staleIdAnswersTheCurrentToolingReadyWithoutCloning() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = connected(server, ignored -> {});
            try {
                stuckSetup(server, session, new Request[1]);
                CompletionStage<Void> current = session.toolingReady();
                assertSame(current, session.replaceTooling(FakeNreplServer.TOOL));
                assertSame(current, session.replaceTooling(null));
                await(current);
                session.eval(Role.USER, new Evaluation(":marker"));
                Map<String, Object> next = server.next();
                assertEquals("eval", next.get("op"), "A stale replacement sends no clone");
                assertEquals(FakeNreplServer.USER, next.get("session"));
            }
            finally { shutdown(session); }
            failed(session.toolingReady());
        }
    }

    @Test
    void secondStuckSessionStopsCloningAndToolingFailsFast() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = connected(server, ignored -> {});
            try {
                stuckSetup(server, session, new Request[1]);
                Request secondStuck = session.evalNamespaceSetup(new Evaluation("(require 'app.other)"));
                assertEquals(FakeNreplServer.tool(2), server.next("eval").get("session"));

                IOException stop = failed(session.replaceTooling(FakeNreplServer.tool(2)));
                assertTrue(stop.getMessage().contains("also stuck"), stop.getMessage());
                assertTrue(stop.getMessage().contains("cljConnect"), stop.getMessage());
                assertEquals(stop.getMessage(), failed(session.toolingReady()).getMessage());
                assertEquals(stop.getMessage(), failed(session.replaceTooling(FakeNreplServer.tool(2))).getMessage());

                Request tooling = session.eval(Role.TOOLING, new Evaluation(":refused"));
                assertNull(tooling.sessionId());
                assertEquals(stop.getMessage(), failed(tooling.result()).getMessage());
                Request setup = session.evalNamespaceSetup(new Evaluation("(require 'app.third)"));
                assertEquals(stop.getMessage(), failed(setup.result()).getMessage());
                assertFalse(secondStuck.result().toCompletableFuture().isDone());
                failed(session.stdin(Role.TOOLING, "late\n").result());

                // The user session and connection stay healthy, and no third clone went out.
                Request user = session.eval(Role.USER, new Evaluation(":user"));
                Map<String, Object> next = server.next();
                assertEquals("eval", next.get("op"));
                assertEquals(FakeNreplServer.USER, next.get("session"));
                server.send(FakeNreplServer.reply(next, Map.of("value", ":user", "status", List.of("done"))));
                assertEquals(":user", result(user).value());
                assertEquals(State.READY, session.state());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void busyTracksOnlyTheUserSessionsEvalsAndLoads() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = connected(server, ignored -> {});
            try {
                assertFalse(session.busy(Role.USER));
                Request tooling = session.eval(Role.TOOLING, new Evaluation(":tool"));
                Map<String, Object> toolingRequest = server.next("eval");
                Request interrupt = session.interrupt(Role.USER, null);
                Map<String, Object> interruptRequest = server.next("interrupt");
                assertFalse(session.busy(Role.USER), "Tooling evals and control messages are not user work");
                server.send(FakeNreplServer.reply(interruptRequest, Map.of("status", List.of("done"))));
                result(interrupt);

                Request eval = session.eval(Role.USER, new Evaluation(":user"));
                Map<String, Object> evalRequest = server.next("eval");
                assertTrue(session.busy(Role.USER));
                server.send(FakeNreplServer.reply(evalRequest, Map.of("value", ":user", "status", List.of("done"))));
                result(eval);
                assertFalse(session.busy(Role.USER));

                Request load = session.loadFile(Role.USER, "(ns app.core)", "/tmp/core.clj", "core.clj");
                Map<String, Object> loadRequest = server.next("load-file");
                assertTrue(session.busy(Role.USER));
                server.send(FakeNreplServer.reply(loadRequest, Map.of("value", "nil", "status", List.of("done"))));
                result(load);
                assertFalse(session.busy(Role.USER));

                server.send(FakeNreplServer.reply(toolingRequest, Map.of("status", List.of("done"))));
                result(tooling);
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void toolingReadyWaitsForTheHandshakeAndForTheReplacementsCloneAndDescribe() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(), ignored -> {});
            try {
                CompletionStage<Void> initial = session.toolingReady();
                Map<String, Object> first = server.next("clone"), second = server.next("clone");
                server.send(FakeNreplServer.reply(first, Map.of("new-session", FakeNreplServer.USER, "status", List.of("done"))));
                server.send(FakeNreplServer.reply(second, Map.of("new-session", FakeNreplServer.TOOL, "status", List.of("done"))));
                Map<String, Object> describeOne = server.next("describe"), describeTwo = server.next("describe");
                server.send(describeReply(describeOne));
                assertFalse(initial.toCompletableFuture().isDone());
                server.send(describeReply(describeTwo));
                await(initial);
                await(session.ready());

                CompletionStage<Void> replacement = session.replaceTooling(FakeNreplServer.TOOL);
                assertNotSame(initial, replacement);
                assertSame(replacement, session.toolingReady());
                Map<String, Object> clone = server.next("clone");
                assertFalse(clone.containsKey("session"));
                assertFalse(replacement.toCompletableFuture().isDone());
                IOException starting = failed(session.eval(Role.TOOLING, new Evaluation(":early")).result());
                assertTrue(starting.getMessage().contains("starting"), starting.getMessage());
                failed(session.evalNamespaceSetup(new Evaluation("(require 'app.early)")).result());

                server.send(FakeNreplServer.reply(clone, Map.of("new-session", FakeNreplServer.tool(2), "status", List.of("done"))));
                Map<String, Object> describe = server.next("describe");
                assertEquals(FakeNreplServer.tool(2), describe.get("session"));
                assertFalse(replacement.toCompletableFuture().isDone());
                server.send(describeReply(describe));
                await(replacement);

                Request tooling = session.eval(Role.TOOLING, new Evaluation(":ready"));
                assertEquals(FakeNreplServer.tool(2), server.next("eval").get("session"));
                assertEquals(FakeNreplServer.tool(2), tooling.sessionId());
            }
            finally { shutdown(session); }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failedReplacementCloneMakesToolingUnavailable(boolean malformed) throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(), ignored -> {});
            try {
                Map<String, Object> first = server.next("clone"), second = server.next("clone");
                server.send(FakeNreplServer.reply(first, Map.of("new-session", FakeNreplServer.USER, "status", List.of("done"))));
                server.send(FakeNreplServer.reply(second, Map.of("new-session", FakeNreplServer.TOOL, "status", List.of("done"))));
                server.send(describeReply(server.next("describe")));
                server.send(describeReply(server.next("describe")));
                await(session.ready());

                CompletionStage<Void> replacement = session.replaceTooling(FakeNreplServer.TOOL);
                Map<String, Object> clone = server.next("clone");
                server.send(FakeNreplServer.reply(clone, malformed ? Map.of("new-session", 42L, "status", List.of("done"))
                        : Map.of("status", List.of("error", "done"))));
                IOException unavailable = failed(replacement);
                assertTrue(unavailable.getMessage().contains("cljConnect"), unavailable.getMessage());
                failed(session.toolingReady());
                failed(session.eval(Role.TOOLING, new Evaluation(":refused")).result());
                assertEquals(State.READY, session.state());
            }
            finally { shutdown(session); }
        }
    }
}
