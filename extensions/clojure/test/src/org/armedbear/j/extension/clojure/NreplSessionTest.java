/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.armedbear.j.extension.clojure.NreplSession.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import org.armedbear.j.extension.clojure.NreplConnection.Endpoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class NreplSessionTest {
    private static Reply result(Request request) throws Exception {
        return request.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static NreplSession connected(FakeNreplServer server, NreplJournal journal, Consumer<Event> events) throws Exception {
        NreplSession session = NreplSession.connect(server.endpoint(), journal, events);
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

    private static IOException failed(CompletionStage<?> stage) {
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
        return assertInstanceOf(IOException.class, failure.getCause());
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void independentClonesDiscoverMapOrListCapabilitiesAndTargetNamespaces(boolean listOperations) throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.listOperations = listOperations;
            NreplSession session = connected(server, new NreplJournal(), ignored -> {});
            try {
                assertEquals(State.READY, session.state());
                assertEquals(server.operations, session.capabilities());
                assertNotEquals(session.sessionId(Role.USER), session.sessionId(Role.TOOLING));
                assertEquals("start-user", session.namespace(Role.USER).orElseThrow());
                assertEquals("start-tool", session.namespace(Role.TOOLING).orElseThrow());
            }
            finally { shutdown(session); }
            server.awaitDisconnected();
            assertEquals(Set.of(FakeNreplServer.USER, FakeNreplServer.TOOL), server.closedSessions());
        }
    }

    @Test
    void interleavedRepliesAndLateOrphanOutputKeepTheirOwnersWithoutRecompletingResults() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplJournal journal = new NreplJournal();
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, journal, events::add);
            try {
                Request user = session.eval(Role.USER, new Evaluation(":user"));
                Request tool = session.eval(Role.TOOLING, new Evaluation(":tool"));
                assertNotEquals(user.id(), tool.id());
                AtomicInteger userTerminals = new AtomicInteger(), toolTerminals = new AtomicInteger();
                CountDownLatch terminal = new CountDownLatch(2);
                user.result().whenComplete((reply, error) -> { userTerminals.incrementAndGet(); terminal.countDown(); });
                tool.result().whenComplete((reply, error) -> { toolTerminals.incrementAndGet(); terminal.countDown(); });
                Map<String, Object> userRequest = server.next("eval"), toolRequest = server.next("eval");
                assertEquals(user.id(), userRequest.get("id"));
                assertEquals(tool.id(), toolRequest.get("id"));
                server.send(FakeNreplServer.reply(userRequest, Map.of("value", ":user", "ns", "user-next")));
                server.send(FakeNreplServer.reply(toolRequest,
                        Map.of("value", ":tool", "ns", "tool-next", "status", List.of("done"))));
                assertEquals(":tool", result(tool).value());
                assertFalse(user.result().toCompletableFuture().isDone());
                server.send(FakeNreplServer.reply(userRequest, Map.of("status", List.of("done"))));
                assertEquals(":user", result(user).value());
                assertTrue(terminal.await(5, TimeUnit.SECONDS));
                server.send(FakeNreplServer.reply(userRequest, Map.of("value", ":duplicate", "status", List.of("done"))));
                server.send(FakeNreplServer.reply(userRequest, Map.of("out", "late")));
                assertEquals(Role.USER, event(events, e -> e.kind() == Kind.OUT && e.text().equals("late")).role());
                server.send(Map.of("id", "unknown", "session", FakeNreplServer.TOOL, "out", "background"));
                assertEquals(Role.TOOLING, event(events, e -> e.kind() == Kind.OUT && e.text().equals("background")).role());
                server.send(Map.of("session", FakeNreplServer.USER, "err", "without-id"));
                assertEquals(Role.USER, event(events, e -> e.kind() == Kind.ERR && e.text().equals("without-id")).role());
                server.send(Map.of("out", "orphan"));
                assertNull(event(events, e -> e.kind() == Kind.OUT && e.text().equals("orphan")).role());
                assertEquals(1, userTerminals.get());
                assertEquals(1, toolTerminals.get());
                assertEquals(":user", result(user).value());
                assertEquals("user-next", session.namespace(Role.USER).orElseThrow());
                // Tooling evals always name their namespace, so a reply never moves the tooling session's.
                assertEquals("start-tool", session.namespace(Role.TOOLING).orElseThrow());
                assertTrue(journal.readAfter(0, 100).entries().stream()
                        .anyMatch(e -> e.kind() == NreplJournal.Kind.OUT && e.text().contains("orphan")));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void conflictingIdAndSessionCannotCompleteOrChangeTheOtherSessionsRequest() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, new NreplJournal(), events::add);
            try {
                Request user = session.eval(Role.USER, new Evaluation(":user"));
                Map<String, Object> request = server.next("eval");
                server.send(Map.of("id", user.id(), "session", FakeNreplServer.TOOL, "value", ":wrong",
                        "ns", "wrong", "out", "contradiction", "status", List.of("done")));
                assertEquals(Role.TOOLING, event(events, e -> e.kind() == Kind.OUT && e.text().equals("contradiction")).role());
                assertFalse(user.result().toCompletableFuture().isDone());
                assertEquals("start-tool", session.namespace(Role.TOOLING).orElseThrow());
                server.send(FakeNreplServer.reply(request, Map.of("value", ":right", "status", List.of("done"))));
                assertEquals(":right", result(user).value());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void unknownNamespaceStaysUnknownAndExplicitEvalNamespaceNeverBecomesPersistent() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.namespaceMetadata = false;
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, new NreplJournal(), events::add);
            try {
                assertTrue(session.namespace(Role.USER).isEmpty());
                assertTrue(session.namespace(Role.TOOLING).isEmpty());
                Request persistent = session.eval(Role.USER, new Evaluation("(ns app)"));
                Map<String, Object> first = server.next("eval");
                server.send(FakeNreplServer.reply(first, Map.of("ns", "app", "value", "nil", "status", List.of("done"))));
                result(persistent);
                Request temporary = session.eval(Role.USER, new Evaluation(":x", "other", null, 1, 0));
                Map<String, Object> second = server.next("eval");
                server.send(FakeNreplServer.reply(second, Map.of("ns", "other", "value", ":x", "status", List.of("done"))));
                result(temporary);
                Event observation = event(events, e -> e.kind() == Kind.NAMESPACE && temporary.id().equals(e.requestId()));
                assertEquals("other", observation.text());
                assertFalse(observation.persistentNamespace());
                assertEquals("app", session.namespace(Role.USER).orElseThrow());
                assertTrue(session.namespace(Role.TOOLING).isEmpty());
                events.clear();
                Request load = session.loadFile(Role.USER, "(ns loaded)", "loaded.clj", "loaded.clj");
                assertTrue(session.namespace(Role.USER).isEmpty());
                Map<String, Object> file = server.next("load-file");
                server.namespaceMetadata = true;
                server.send(FakeNreplServer.reply(file, Map.of("value", "nil", "ns", "not-persistent", "status", List.of("done"))));
                result(load);
                Event refreshed = event(events, e -> e.kind() == Kind.NAMESPACE && e.role() == Role.USER);
                assertTrue(refreshed.persistentNamespace());
                assertEquals("start-user", session.namespace(Role.USER).orElseThrow());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void staleReplyOrPostLoadDescribeNeverOverwritesANewerPersistentNamespace() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, new NreplJournal(), events::add);
            try {
                server.answerDescribe = false;
                // An unscoped eval still running when a load is sent: its late
                // namespace describes the session before the load, not after.
                Request before = session.eval(Role.USER, new Evaluation("(in-ns 'before)"));
                Map<String, Object> early = server.next("eval");
                Request load = session.loadFile(Role.USER, "(ns loaded)", "loaded.clj", "loaded.clj");
                Map<String, Object> file = server.next("load-file");
                server.send(FakeNreplServer.reply(early, Map.of("ns", "before", "value", "nil", "status", List.of("done"))));
                result(before);
                assertTrue(session.namespace(Role.USER).isEmpty(), "a reply dispatched before the load is stale");
                server.send(FakeNreplServer.reply(file, Map.of("value", "nil", "status", List.of("done"))));
                result(load);
                Map<String, Object> describe = server.next("describe");
                // An unscoped switch sent after the load answers before the describe does.
                Request switched = session.eval(Role.USER, new Evaluation("(in-ns 'after)"));
                Map<String, Object> later = server.next("eval");
                server.send(FakeNreplServer.reply(later, Map.of("ns", "after", "value", "nil", "status", List.of("done"))));
                result(switched);
                assertEquals("after", session.namespace(Role.USER).orElseThrow());
                events.clear();
                server.send(FakeNreplServer.reply(describe, Map.of("ops", Map.of(),
                        "aux", Map.of("current-ns", "loaded"), "status", List.of("done"))));
                Event stale = event(events, e -> e.kind() == Kind.NAMESPACE && describe.get("id").equals(e.requestId()));
                assertFalse(stale.persistentNamespace());
                assertEquals("after", session.namespace(Role.USER).orElseThrow());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void toolingEvalsNameTheirNamespaceExplicitly() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = connected(server, new NreplJournal(), ignored -> {});
            try {
                Request plain = session.eval(Role.TOOLING, new Evaluation("(ns-name *ns*)"));
                Map<String, Object> eval = server.next("eval");
                assertEquals("user", eval.get("ns"), "never the namespace a previous tooling request left");
                server.send(FakeNreplServer.reply(eval, Map.of("ns", "user", "value", "user", "status", List.of("done"))));
                result(plain);
                Request scoped = session.eval(Role.TOOLING, new Evaluation("1", "app.core", null, 1, 0));
                Map<String, Object> named = server.next("eval");
                assertEquals("app.core", named.get("ns"));
                server.send(FakeNreplServer.reply(named, Map.of("value", "1", "status", List.of("done"))));
                result(scoped);
                Request user = session.eval(Role.USER, new Evaluation("(in-ns 'x)"));
                Map<String, Object> unscoped = server.next("eval");
                assertFalse(unscoped.containsKey("ns"), "direct user input stays unscoped");
                server.send(FakeNreplServer.reply(unscoped, Map.of("ns", "x", "value", "nil", "status", List.of("done"))));
                result(user);
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void rejectedInputPreservesTheBlockedEvaluationForRetry() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, new NreplJournal(), events::add);
            try {
                Request eval = session.eval(Role.USER, new Evaluation("(read-line)"));
                Map<String, Object> original = server.next("eval");
                server.send(FakeNreplServer.reply(original, Map.of("status", List.of("need-input"))));
                event(events, e -> e.kind() == Kind.NEED_INPUT);
                failed(session.stdin(Role.USER, "\ud83d").result());
                assertEquals(State.READY, session.state());
                assertTrue(session.inputWaiting(Role.USER));
                assertFalse(eval.result().toCompletableFuture().isDone());
                Request retry = session.stdin(Role.USER, "\n");
                server.send(FakeNreplServer.reply(server.next("stdin"), Map.of("status", List.of("done"))));
                result(retry);
                server.send(FakeNreplServer.reply(original, Map.of("value", "\"\"", "status", List.of("done"))));
                assertEquals("\"\"", result(eval).value());
                assertFalse(session.inputWaiting(Role.USER));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void aLateRejectedInputAckCannotRestoreAFinishedEvaluation() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, new NreplJournal(), events::add);
            try {
                Request eval = session.eval(Role.USER, new Evaluation("(read-line)"));
                Map<String, Object> original = server.next("eval");
                server.send(FakeNreplServer.reply(original, Map.of("status", List.of("need-input"))));
                event(events, e -> e.kind() == Kind.NEED_INPUT);
                Request input = session.stdin(Role.USER, "\n");
                Map<String, Object> inputWire = server.next("stdin");
                server.send(FakeNreplServer.reply(original, Map.of("status", List.of("done"))));
                result(eval);
                server.send(FakeNreplServer.reply(inputWire, Map.of("status", List.of("error", "done"))));
                assertTrue(result(input).error());
                assertFalse(session.inputWaiting(Role.USER));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void stdinAcksAndInterruptAcksNeverCompleteTheOriginalEvaluation() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, new NreplJournal(), events::add);
            try {
                Request eval = session.eval(Role.USER, new Evaluation("(read-line)"));
                Map<String, Object> original = server.next("eval");
                server.send(FakeNreplServer.reply(original, Map.of("status", List.of("need-input"))));
                event(events, e -> e.kind() == Kind.NEED_INPUT && eval.id().equals(e.requestId()));
                assertTrue(session.inputWaiting(Role.USER));
                assertFalse(session.inputWaiting(Role.TOOLING));
                Request stdin = session.stdin(Role.USER, "\n");
                assertNotEquals(eval.id(), stdin.id());
                assertFalse(session.inputWaiting(Role.USER));
                Map<String, Object> input = server.next("stdin");
                assertEquals("\n", input.get("stdin"));
                server.send(FakeNreplServer.reply(original, Map.of("status", List.of("need-input"))));
                server.send(FakeNreplServer.reply(input, Map.of("status", List.of("done"))));
                result(stdin);
                event(events, e -> e.kind() == Kind.NEED_INPUT && eval.id().equals(e.requestId()));
                assertTrue(session.inputWaiting(Role.USER));
                assertFalse(eval.result().toCompletableFuture().isDone());
                Request eof = session.stdin(Role.USER, "");
                Map<String, Object> eofInput = server.next("stdin");
                assertEquals("", eofInput.get("stdin"));
                server.send(FakeNreplServer.reply(eofInput, Map.of("status", List.of("done"))));
                result(eof);
                Request interrupt = session.interrupt(Role.USER, eval.id());
                assertNotEquals(interrupt.id(), eval.id());
                Map<String, Object> interruptRequest = server.next("interrupt");
                assertEquals(eval.id(), interruptRequest.get("interrupt-id"));
                server.send(FakeNreplServer.reply(interruptRequest, Map.of("status", List.of("done"))));
                result(interrupt);
                assertFalse(eval.result().toCompletableFuture().isDone());
                server.send(FakeNreplServer.reply(original, Map.of("status", List.of("interrupted", "done"))));
                assertTrue(result(eval).interrupted());
                assertFalse(session.inputWaiting(Role.USER));
            }
            finally { shutdown(session); }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ex", "root-ex"})
    void errorsRemainPendingUntilDoneAndAreNotRenderedTwice(String exceptionField) throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            List<Event> events = Collections.synchronizedList(new ArrayList<>());
            NreplSession session = connected(server, new NreplJournal(), events::add);
            try {
                Request eval = session.eval(Role.USER, new Evaluation("(throw ...)"));
                Map<String, Object> request = server.next("eval");
                server.send(FakeNreplServer.reply(request,
                        Map.of(exceptionField, "java.lang.Exception", "err", "stacktrace", "status", List.of("eval-error"))));
                Request barrier = session.eval(Role.TOOLING, new Evaluation(":barrier"));
                Map<String, Object> other = server.next("eval");
                server.send(FakeNreplServer.reply(other, Map.of("status", List.of("done"))));
                result(barrier);
                assertFalse(eval.result().toCompletableFuture().isDone());
                server.send(FakeNreplServer.reply(request, Map.of("status", List.of("done"))));
                Reply reply = result(eval);
                assertTrue(reply.error());
                assertEquals("java.lang.Exception", reply.exception());
                assertEquals(1, events.stream().filter(e -> e.kind() == Kind.ERROR && eval.id().equals(e.requestId())).count());
                assertEquals(1, events.stream().filter(e -> e.kind() == Kind.DONE && eval.id().equals(e.requestId())).count());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void missingOperationsFailIndividuallyWithoutClosingOtherCapabilities() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "close");
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, new NreplJournal(), events::add);
            events.clear();
            try {
                failed(session.loadFile(Role.USER, ":x", "x.clj", "x.clj").result());
                failed(session.stdin(Role.USER, "input").result());
                assertEquals(State.READY, session.state());
                Request eval = session.eval(Role.USER, new Evaluation(":supported"));
                Map<String, Object> request = server.next("eval");
                server.send(FakeNreplServer.reply(request, Map.of("value", ":supported", "status", List.of("done"))));
                assertEquals(":supported", result(eval).value());
                assertTrue(events.stream().noneMatch(e -> e.kind() == Kind.NAMESPACE));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void fragmentedUnicodeAndConsecutiveMessagesAreDecodedThroughTheActualSocket() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, new NreplJournal(), events::add);
            try {
                Request eval = session.eval(Role.USER, new Evaluation(":unicode"));
                Map<String, Object> request = server.next("eval");
                ByteArrayOutputStream frames = new ByteArrayOutputStream();
                Bencode.write(frames, FakeNreplServer.reply(request, Map.of("out", "é中😀")));
                Bencode.write(frames, FakeNreplServer.reply(request, Map.of("value", "\"dé😀\"", "status", List.of("done"))));
                server.raw(frames.toByteArray(), true);
                assertEquals("\"dé😀\"", result(eval).value());
                assertEquals("é中😀", event(events, e -> e.kind() == Kind.OUT && eval.id().equals(e.requestId())).text());
            }
            finally { shutdown(session); }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"i1e", "d2:idi1ee", "d6:status4:donee", "d3:outi1ee", "d1:ai1e1:ai2ee"})
    void malformedProtocolFailsEveryPendingRequestAndClearsInputWait(String malformed) throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, new NreplJournal(), events::add);
            try {
                Request user = session.eval(Role.USER, new Evaluation("(read-line)"));
                Request tool = session.eval(Role.TOOLING, new Evaluation(":pending"));
                Map<String, Object> waiting = server.next("eval");
                server.next("eval");
                server.send(FakeNreplServer.reply(waiting, Map.of("status", List.of("need-input"))));
                event(events, e -> e.kind() == Kind.NEED_INPUT);
                assertTrue(session.inputWaiting(Role.USER));
                server.raw(malformed.getBytes(StandardCharsets.UTF_8), false);
                session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                failed(user.result());
                failed(tool.result());
                assertFalse(session.inputWaiting(Role.USER));
                assertEquals(State.CLOSED, session.state());
                failed(session.eval(Role.USER, new Evaluation(":after-close")).result());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void eofMidFrameCompletesEachPendingFutureExactlyOnce() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = connected(server, new NreplJournal(), ignored -> {});
            try {
                Request eval = session.eval(Role.USER, new Evaluation(":pending"));
                AtomicInteger completions = new AtomicInteger();
                CountDownLatch completed = new CountDownLatch(1);
                eval.result().whenComplete((reply, error) -> { completions.incrementAndGet(); completed.countDown(); });
                server.next("eval");
                server.raw("d3:out9:abc".getBytes(StandardCharsets.US_ASCII), false);
                server.disconnect();
                failed(eval.result());
                assertTrue(completed.await(5, TimeUnit.SECONDS));
                session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                session.close();
                assertEquals(1, completions.get());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void handshakeTimeoutAndCloseAreNonblockingOnTheEdt() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            CompletableFuture<NreplSession> returned = new CompletableFuture<>();
            SwingUtilities.invokeLater(() -> returned.complete(NreplSession.connect(server.endpoint(),
                    Duration.ofSeconds(10), new NreplJournal(), ignored -> {})));
            NreplSession session = returned.get(2, TimeUnit.SECONDS);
            try {
                server.next("clone");
                assertFalse(session.ready().toCompletableFuture().isDone());
                CompletableFuture<Void> heartbeat = new CompletableFuture<>();
                SwingUtilities.invokeLater(() -> { session.close(); heartbeat.complete(null); });
                heartbeat.get(2, TimeUnit.SECONDS);
                session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                failed(session.ready());
            }
            finally { shutdown(session); }
        }
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            NreplSession timed = NreplSession.connect(server.endpoint(), Duration.ofMillis(200), new NreplJournal(), ignored -> {});
            try {
                failed(timed.ready());
                timed.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                assertEquals(State.CLOSED, timed.state());
            }
            finally { shutdown(timed); }
        }
    }

    @Test
    void handshakeTimeoutStillReleasesClonesReportedDuringCleanup() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            NreplSession session = NreplSession.connect(server.endpoint(), Duration.ofMillis(200), new NreplJournal(), ignored -> {});
            try {
                Map<String, Object> first = server.next("clone"), second = server.next("clone");
                failed(session.ready());
                server.send(FakeNreplServer.reply(first, Map.of("new-session", "late-first", "status", List.of("done"))));
                server.send(FakeNreplServer.reply(second, Map.of("new-session", "late-second", "status", List.of("done"))));
                session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                assertEquals(Set.of("late-first", "late-second"), server.closedSessions());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void closeLearnsAndReleasesCloneIdsWhichWereStillInFlight() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(), ignored -> {});
            try {
                Map<String, Object> first = server.next("clone"), second = server.next("clone");
                session.close();
                server.send(FakeNreplServer.reply(first, Map.of("new-session", "first-clone", "status", List.of("done"))));
                server.send(FakeNreplServer.reply(second, Map.of("new-session", "second-clone", "status", List.of("done"))));
                session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                failed(session.ready());
                assertEquals(Set.of("first-clone", "second-clone"), server.closedSessions());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void unresponsiveCloseStillTerminatesAndFailsPendingWork() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.acknowledgeClose = false;
            NreplSession session = connected(server, new NreplJournal(), ignored -> {});
            Request eval = session.eval(Role.USER, new Evaluation(":pending"));
            server.next("eval");
            session.close();
            session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
            failed(eval.result());
            server.awaitDisconnected();
            assertEquals(State.CLOSED, session.state());
            assertEquals(Set.of(FakeNreplServer.USER, FakeNreplServer.TOOL), server.closedSessions());
        }
    }

    @Test
    void failedDescriptionCleansUpTheClonesAndFailsReady() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(), ignored -> {});
            try {
                Map<String, Object> first = server.next("clone"), second = server.next("clone");
                server.send(FakeNreplServer.reply(first, Map.of("new-session", "first", "status", List.of("done"))));
                server.send(FakeNreplServer.reply(second, Map.of("new-session", "second", "status", List.of("done"))));
                Map<String, Object> description = server.next("describe");
                server.send(FakeNreplServer.reply(description, Map.of("status", List.of("error", "done"))));
                failed(session.ready());
                session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                assertEquals(Set.of("first", "second"), server.closedSessions());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void pendingWorkIsBoundedAndClosingSettlesEveryAcceptedOrRejectedRequest() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = connected(server, new NreplJournal(), ignored -> {});
            try {
                List<Request> requests = new ArrayList<>();
                int rejected = 0;
                for (int i = 0; i < 256; ++i) {
                    Request request = session.eval(Role.USER, new Evaluation(":pending"));
                    requests.add(request);
                    if (request.result().toCompletableFuture().isCompletedExceptionally())
                        ++rejected;
                }
                assertTrue(rejected > 0, "Unbounded pending requests");
                assertTrue(rejected < requests.size(), "No request was accepted");
                session.close();
                session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                for (Request request : requests)
                    failed(request.result());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void listenerFailuresCannotKillTheReaderOrLeaveCloseUnsettled() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplJournal journal = new NreplJournal();
            AtomicInteger done = new AtomicInteger();
            NreplSession session = connected(server, journal, e -> {
                if (e.kind() == Kind.DONE)
                    done.incrementAndGet();
                if (e.kind() == Kind.VALUE || e.kind() == Kind.DISCONNECTED)
                    throw new AssertionError("listener failure");
            });
            try {
                Request first = session.eval(Role.USER, new Evaluation(":first"));
                server.send(FakeNreplServer.reply(server.next("eval"), Map.of("value", ":first", "status", List.of("done"))));
                assertEquals(":first", result(first).value());
                Request second = session.eval(Role.TOOLING, new Evaluation(":second"));
                server.send(FakeNreplServer.reply(server.next("eval"), Map.of("value", ":second", "status", List.of("done"))));
                assertEquals(":second", result(second).value());
                assertEquals(2, done.get());
                assertTrue(journal.readAfter(0, 100).entries().stream().anyMatch(e -> e.kind() == NreplJournal.Kind.DIAGNOSTIC));
            }
            finally { shutdown(session); }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void millionFrameOutputBurstStaysBoundedAndDoesNotLoseTerminalCompletion(boolean tracing) throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplJournal journal = new NreplJournal(new NreplJournal.Limits(4096, 32, 128));
            journal.setTracing(tracing);
            AtomicLong outputs = new AtomicLong();
            CountDownLatch late = new CountDownLatch(1);
            NreplSession session = connected(server, journal, e -> {
                if (e.kind() == Kind.OUT) {
                    outputs.incrementAndGet();
                    if (e.text().equals("late"))
                        late.countDown();
                }
            });
            ExecutorService sender = Executors.newVirtualThreadPerTaskExecutor();
            try {
                Request eval = session.eval(Role.USER, new Evaluation(":burst"));
                AtomicInteger terminals = new AtomicInteger();
                CountDownLatch terminal = new CountDownLatch(1);
                eval.result().whenComplete((reply, error) -> { terminals.incrementAndGet(); terminal.countDown(); });
                Map<String, Object> request = server.next("eval");
                Future<?> sent = sender.submit(() -> {
                    server.burst(FakeNreplServer.reply(request, Map.of("out", "x")), 1_000_000,
                            FakeNreplServer.reply(request, Map.of("value", ":end", "status", List.of("done"))));
                    return null;
                });
                assertEquals(":end", eval.result().toCompletableFuture().get(30, TimeUnit.SECONDS).value());
                sent.get(30, TimeUnit.SECONDS);
                assertTrue(terminal.await(5, TimeUnit.SECONDS));
                assertEquals(1_000_000, outputs.get());
                assertEquals(1, terminals.get());
                assertTrue(journal.retainedBytes() <= 4096);
                assertTrue(journal.size() <= 32);
                assertTrue(journal.readAfter(0, 100).dropped() > 0);
                server.send(FakeNreplServer.reply(request, Map.of("out", "late", "status", List.of("done"))));
                assertTrue(late.await(5, TimeUnit.SECONDS));
                assertEquals(1_000_001, outputs.get());
                assertEquals(1, terminals.get());
                assertEquals(":end", result(eval).value());
            }
            finally { sender.shutdownNow(); shutdown(session); }
        }
    }

    @Test
    void aReplacementConnectionHasNewIdsAndNoOldPendingCallbackOwnership() throws Exception {
        try (FakeNreplServer firstServer = new FakeNreplServer(); FakeNreplServer nextServer = new FakeNreplServer()) {
            NreplSession first = connected(firstServer, new NreplJournal(), ignored -> {});
            NreplSession replacement = null;
            try {
                Request old = first.eval(Role.USER, new Evaluation(":old"));
                firstServer.next("eval");
                shutdown(first);
                failed(old.result());
                replacement = connected(nextServer, new NreplJournal(), ignored -> {});
                assertNotEquals(first.connectionId(), replacement.connectionId());
                Request current = replacement.eval(Role.USER, new Evaluation(":current"));
                assertNotEquals(old.id(), current.id());
                nextServer.send(FakeNreplServer.reply(nextServer.next("eval"), Map.of("value", ":current", "status", List.of("done"))));
                assertEquals(":current", result(current).value());
                assertEquals(State.CLOSED, first.state());
            }
            finally { shutdown(first); if (replacement != null) shutdown(replacement); }
        }
    }

    @Test
    void namespaceSetupReplyKeepsOnlyItsOwnStderrFromSeparateErrExAndDoneMessages() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, new NreplJournal(), events::add);
            try {
                Request other = session.eval(Role.TOOLING, new Evaluation(":other", "user", null, 1, 0));
                Request setup = session.evalNamespaceSetup(
                        new Evaluation("(ns app.core (:require [missing.lib]))", "user", null, 1, 0));
                Map<String, Object> otherRequest = server.next("eval"), setupRequest = server.next("eval");
                assertEquals(setup.id(), setupRequest.get("id"));
                assertEquals(FakeNreplServer.TOOL, setupRequest.get("session"));
                assertEquals("user", setupRequest.get("ns"));
                // Unrelated stderr, interleaved: another tooling request's and an uncorrelated stream.
                server.send(FakeNreplServer.reply(otherRequest, Map.of("err", "unrelated warning\n")));
                server.send(Map.of("session", FakeNreplServer.TOOL, "err", "background noise\n"));
                // nREPL reports a failed require as err chunks, then ex, then done.
                String execution = "Execution error (FileNotFoundException) at app.core/eval1 (REPL:1).\n";
                String locate = "Could not locate missing/lib__init.class, missing/lib.clj or missing/lib.cljc"
                        + " on classpath.\n";
                server.send(FakeNreplServer.reply(setupRequest, Map.of("err", execution)));
                server.send(FakeNreplServer.reply(setupRequest, Map.of("err", locate)));
                server.send(FakeNreplServer.reply(setupRequest, Map.of("ex", "class java.io.FileNotFoundException",
                        "root-ex", "class java.io.FileNotFoundException", "status", List.of("eval-error"))));
                assertFalse(setup.result().toCompletableFuture().isDone(), "only done completes the setup");
                server.send(FakeNreplServer.reply(setupRequest, Map.of("status", List.of("done"))));
                Reply reply = result(setup);
                assertTrue(reply.error());
                assertEquals("class java.io.FileNotFoundException", reply.exception());
                assertEquals(execution + locate, reply.data().get("err"));
                // The stream still reaches the REPL as before; the reply keeps a copy.
                assertEquals(Role.TOOLING, event(events, e -> e.kind() == Kind.ERR && e.text().equals(locate)).role());
                // A late chunk after done changes nothing; other requests keep no stderr.
                server.send(FakeNreplServer.reply(setupRequest, Map.of("err", "late\n")));
                server.send(FakeNreplServer.reply(otherRequest, Map.of("value", ":other", "status", List.of("done"))));
                assertFalse(result(other).data().containsKey("err"), result(other).data().toString());
                assertEquals(execution + locate, result(setup).data().get("err"));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void namespaceSetupStderrIsBoundedToItsTailAndAbsentWhenSilent() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = connected(server, new NreplJournal(), ignored -> {});
            try {
                Request quiet = session.evalNamespaceSetup(new Evaluation("(ns app.quiet)", "user", null, 1, 0));
                server.send(FakeNreplServer.reply(server.next("eval"), Map.of("value", "nil", "status", List.of("done"))));
                assertFalse(result(quiet).data().containsKey("err"));
                Request exact = session.evalNamespaceSetup(new Evaluation("(ns app.exact)", "user", null, 1, 0));
                String full = "e".repeat(SETUP_STDERR_LIMIT);
                Map<String, Object> exactRequest = server.next("eval");
                server.send(FakeNreplServer.reply(exactRequest, Map.of("err", full)));
                server.send(FakeNreplServer.reply(exactRequest, Map.of("status", List.of("done"))));
                assertEquals(full, result(exact).data().get("err"), "a stream within the limit is kept whole");
                Request noisy = session.evalNamespaceSetup(new Evaluation("(ns app.noisy)", "user", null, 1, 0));
                Map<String, Object> request = server.next("eval");
                StringBuilder stream = new StringBuilder();
                // One oversized chunk, then many small ones, then the explanation.
                String chunk = "Reflection warning, app/noisy.clj:1:1 - call to method can't be resolved.\n";
                String big = "x".repeat(3 * SETUP_STDERR_LIMIT);
                server.send(FakeNreplServer.reply(request, Map.of("err", big)));
                stream.append(big);
                for (int i = 0; i < 200; ++i) {
                    server.send(FakeNreplServer.reply(request, Map.of("err", chunk)));
                    stream.append(chunk);
                }
                String cause = "Syntax error compiling at (app/noisy.clj:3:1).\nUnable to resolve symbol: oops\n";
                server.send(FakeNreplServer.reply(request, Map.of("err", cause)));
                stream.append(cause);
                server.send(FakeNreplServer.reply(request, Map.of("ex", "class clojure.lang.Compiler$CompilerException",
                        "status", List.of("eval-error"))));
                server.send(FakeNreplServer.reply(request, Map.of("status", List.of("done"))));
                String err = (String) result(noisy).data().get("err");
                assertEquals("\u2026" + stream.substring(stream.length() - SETUP_STDERR_LIMIT), err);
                assertTrue(err.endsWith(cause));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void portZeroAndInvalidSourceCoordinatesAreRejectedBeforeAnyConnection() {
        assertThrows(IllegalArgumentException.class, () -> new Endpoint("localhost", 0));
        assertThrows(IllegalArgumentException.class, () -> new Endpoint("localhost", 65536));
        assertThrows(IllegalArgumentException.class, () -> new Evaluation(":x", null, null, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Evaluation(":x", null, null, 1, -1));
    }
}
