/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.armedbear.j.extension.clojure.NreplSession.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCandidate;
import org.armedbear.j.CompletionCandidate.Kind;
import org.armedbear.j.CompletionCommands;
import org.junit.jupiter.api.Test;

/** The completion wire contract: op selection, exact params, the namespace probe, cancellation. */
public class NreplCompletionProtocolTest {
    private static final String TOOLING = FakeNreplServer.TOOL;

    /** A token the test cancels by hand, replaying late subscriptions like the shared controller does. */
    private static final class Token implements CancellationToken {
        private final List<Runnable> callbacks = new CopyOnWriteArrayList<>();
        private volatile boolean cancelled;

        public boolean isCancelled() { return cancelled; }

        public AutoCloseable onCancel(Runnable action) {
            callbacks.add(action);
            if (cancelled)
                action.run();
            return () -> callbacks.remove(action);
        }

        void cancel() {
            cancelled = true;
            for (Runnable callback : callbacks)
                callback.run();
        }
    }

    private static final CancellationToken ACTIVE = new CancellationToken() {
        public boolean isCancelled() { return false; }
        public AutoCloseable onCancel(Runnable callback) { return () -> {}; }
    };

    private static NreplSession connected(FakeNreplServer server, ArrayBlockingQueue<Event> events) throws Exception {
        NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(),
                events == null ? ignored -> {} : events::add);
        NreplSession ready = session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
        drain(server); // the handshake's clone/describe requests are not the test's traffic
        return ready;
    }

    private static void shutdown(NreplSession session) throws Exception {
        session.close();
        session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
    }

    private static List<CompletionCandidate> value(CompletionStage<List<CompletionCandidate>> stage) throws Exception {
        return stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static Throwable failure(CompletionStage<List<CompletionCandidate>> stage) {
        try {
            value(stage);
            return fail("expected the stage to fail");
        }
        catch (ExecutionException error) {
            return error.getCause();
        }
        catch (CancellationException cancelled) {
            return cancelled;
        }
        catch (Exception other) {
            throw new AssertionError(other);
        }
    }

    private static Map<String, Object> candidate(String text, String type, String namespace) {
        return Map.of("candidate", text, "type", type, "ns", namespace);
    }

    @Test
    void documentationNegotiatesCiderAndLegacyAndReadsSplitMetadata() throws Exception {
        for (String op : List.of("cider/info", "info")) {
            try (FakeNreplServer server = new FakeNreplServer()) {
                var ops = new java.util.HashSet<>(server.operations);
                ops.addAll(List.of("lookup", "info", op));
                server.operations = Set.copyOf(ops);
                server.answerEvals = true;
                try (var session = connected(server, null)) {
                    var doc = session.documentation(TOOLING, "user", "m/map", ACTIVE);
                    var request = server.next(op);
                    assertEquals("user", request.get("ns"));
                    assertEquals(TOOLING, request.get("session"));
                    assertEquals("m/map", request.get(op.equals("info") ? "symbol" : "sym"));
                    server.send(FakeNreplServer.reply(request, Map.of("name", "map", "ns", "clojure.core")));
                    server.send(FakeNreplServer.reply(request, Map.of("arglists-str", "[f coll]", "doc", "Doc text.")));
                    server.send(FakeNreplServer.reply(request, Map.of("status", List.of("done"))));
                    assertEquals(new NreplSession.Documentation("clojure.core/map",
                                    "# clojure.core/map\n\n```clojure\n[f coll]\n```\n\nDoc text."),
                            doc.toCompletableFuture().get(5, TimeUnit.SECONDS));
                }
            }
        }
    }

    @Test
    void definitionsReadTopLevelAndNestedLocationsAndRefuseUnplacedVars() throws Exception {
        for (String op : List.of("cider/info", "info", "lookup")) {
            try (FakeNreplServer server = new FakeNreplServer()) {
                var ops = new java.util.HashSet<>(server.operations);
                ops.add(op);
                server.operations = Set.copyOf(ops);
                server.answerEvals = true;
                try (var session = connected(server, null)) {
                    var found = session.definition(TOOLING, "user", "m/map", ACTIVE);
                    var request = server.next(op);
                    assertEquals(TOOLING, request.get("session"));
                    Map<String, Object> location = Map.of("name", "map", "ns", "clojure.core",
                            "file", "jar:file:/m2/clojure.jar!/clojure/core.clj", "line", 2770L, "column", 1L);
                    // Bare lookup nests the metadata under info; the others stream it at the top level.
                    server.send(FakeNreplServer.reply(request, op.equals("lookup") ? Map.of("info", location) : location));
                    server.send(FakeNreplServer.reply(request, Map.of("status", List.of("done"))));
                    assertEquals(new NreplSession.Definition("clojure.core/map",
                                    "jar:file:/m2/clojure.jar!/clojure/core.clj", 2770, 1),
                            found.toCompletableFuture().get(5, TimeUnit.SECONDS));

                    var unplaced = session.definition(TOOLING, "user", "defined-at-the-repl", ACTIVE);
                    var second = server.next(op);
                    server.send(FakeNreplServer.reply(second, Map.of("name", "defined-at-the-repl", "ns", "user",
                            "line", "nope", "status", List.of("done"))));
                    var error = assertThrows(ExecutionException.class,
                            () -> unplaced.toCompletableFuture().get(5, TimeUnit.SECONDS));
                    assertInstanceOf(CompletionCommands.Unavailable.class, error.getCause());
                    assertEquals("No source location for user/defined-at-the-repl", error.getCause().getMessage());
                }
            }
        }
    }

    @Test
    void signaturesUseTheAdvertisedEldocSchemaAndToolingSession() throws Exception {
        for (String op : List.of("cider/eldoc", "eldoc")) {
            try (FakeNreplServer server = new FakeNreplServer()) {
                var ops = new java.util.HashSet<>(server.operations);
                ops.addAll(List.of("lookup", "eldoc", op));
                server.operations = Set.copyOf(ops);
                var events = new ArrayBlockingQueue<Event>(100);
                NreplSession session = connected(server, events);
                try {
                    events.clear();
                    var signature = session.signature(TOOLING, "app.core", "s/join", ACTIVE);
                    var probe = server.next();
                    assertEquals(List.of("eval", TOOLING, "app.core", "true"),
                            List.of(probe.get("op"), probe.get("session"), probe.get("ns"), probe.get("code")));
                    server.send(FakeNreplServer.reply(probe, Map.of("value", "true", "status", List.of("done"))));
                    var query = server.next();
                    assertEquals(List.of(op, TOOLING, "app.core", "s/join"),
                            List.of(query.get("op"), query.get("session"), query.get("ns"),
                                    query.get(op.equals("eldoc") ? "symbol" : "sym")));
                    server.send(FakeNreplServer.reply(query, Map.of("ns", "clojure.string", "name", "join")));
                    server.send(FakeNreplServer.reply(query, Map.of("eldoc", List.of(List.of("coll"),
                            List.of("separator", "coll")), "docstring", "Not a status hint.", "status", List.of("done"))));
                    assertEquals("clojure.string/join [coll] [separator coll]",
                            signature.toCompletableFuture().get(5, TimeUnit.SECONDS));
                    assertTrue(events.isEmpty(), events.toString());
                } finally {
                    shutdown(session);
                }
            }
        }
    }

    @Test
    void modernCiderOpProbesThenCompletesWithExactParams() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close",
                    "cider/complete", "complete", "completions");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "app.core");
            server.completionCandidates = List.of(candidate("my-var", "function", "clojure.core"), "my-other");
            NreplSession session = connected(server, null);
            try {
                assertEquals(List.of(new CompletionCandidate("my-var", Kind.METHOD, "nrepl"),
                        new CompletionCandidate("my-other", Kind.NONE, "nrepl")),
                        value(session.complete(TOOLING, "app.core", "my-", ACTIVE)));
                List<Map<String, Object>> requests = drain(server);
                assertEquals(List.of("eval", "cider/complete"), requests.stream().map(r -> r.get("op")).toList());
                Map<String, Object> probe = requests.get(0);
                assertEquals("true", probe.get("code"));
                assertEquals("app.core", probe.get("ns"));
                assertEquals(TOOLING, probe.get("session"));
                assertFalse(probe.containsKey("file"));
                Map<String, Object> completion = requests.get(1);
                assertEquals("my-", completion.get("prefix"));
                assertEquals("app.core", completion.get("ns"));
                assertEquals(TOOLING, completion.get("session"));
                assertFalse(completion.containsKey("symbol"), "modern op names the prefix, not a legacy symbol");
                assertFalse(completion.containsKey("context"));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void legacyCiderOpNamesSymbolForOldServers() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "complete", "completions");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "app.core");
            NreplSession session = connected(server, null);
            try {
                value(session.complete(TOOLING, "app.core", "my-", ACTIVE));
                List<Map<String, Object>> requests = drain(server);
                assertEquals(List.of("eval", "complete"), requests.stream().map(r -> r.get("op")).toList());
                Map<String, Object> completion = requests.get(1);
                assertEquals("my-", completion.get("symbol"));
                assertEquals("app.core", completion.get("ns"));
                assertEquals(TOOLING, completion.get("session"));
                assertFalse(completion.containsKey("prefix"), "legacy servers read symbol; oldest ignore unknown keys");
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void bareCompletionsAlwaysNamesNamespaceToPreventSilentUserFallback() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "app.core");
            server.completionCandidates = List.of("my-var");
            NreplSession session = connected(server, null);
            try {
                assertEquals(List.of(new CompletionCandidate("my-var", Kind.NONE, "nrepl")),
                        value(session.complete(TOOLING, "app.core", "my-", ACTIVE)));
                List<Map<String, Object>> requests = drain(server);
                assertEquals(List.of("eval", "completions"), requests.stream().map(r -> r.get("op")).toList());
                Map<String, Object> completion = requests.get(1);
                assertEquals("my-", completion.get("prefix"));
                assertEquals("app.core", completion.get("ns"), "omitting ns makes a bare server answer from user");
                assertEquals(TOOLING, completion.get("session"));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void missingNamespaceFailsWithoutAnyCompletionAndNeverCreatesTheNamespace() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            NreplSession session = connected(server, null);
            try {
                assertInstanceOf(MissingCompletionNamespace.class,
                        failure(session.complete(TOOLING, "absent.core", "my-", ACTIVE)));
                List<Map<String, Object>> requests = drain(server);
                assertEquals(List.of("eval"), requests.stream().map(r -> r.get("op")).toList());
                assertEquals("true", requests.get(0).get("code"), "the probe is a literal, never source");
                server.assertQuiet(200);
                assertFalse(server.namespaces.contains("absent.core"));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void partiallyInitializedNamespacePassesTheProbeAndCompletes() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "partial.core"); // exists, no members of its own
            NreplSession session = connected(server, null);
            try {
                assertEquals(List.of(), value(session.complete(TOOLING, "partial.core", "my-", ACTIVE)));
                List<Map<String, Object>> requests = drain(server);
                assertEquals(List.of("eval", "completions"), requests.stream().map(r -> r.get("op")).toList());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void probeFailureOtherThanNamespaceNotFoundIsNotMissing() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            NreplSession session = connected(server, null);
            try {
                CompletionStage<List<CompletionCandidate>> stage = session.complete(TOOLING, "app.core", "my-", ACTIVE);
                Map<String, Object> probe = server.next("eval");
                server.send(FakeNreplServer.reply(probe, Map.of("status", List.of("error", "done"), "ex", "boom")));
                IOException error = assertInstanceOf(IOException.class, failure(stage));
                assertFalse(error instanceof MissingCompletionNamespace);
                server.assertQuiet(200);
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void noAdvertisedCompletionOpReportsUnavailableWithoutSending() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.answerEvals = true;
            NreplSession session = connected(server, null);
            try {
                Throwable error = failure(session.complete(TOOLING, "app.core", "my-", ACTIVE));
                CompletionCommands.Unavailable unavailable = assertInstanceOf(CompletionCommands.Unavailable.class, error);
                assertEquals("Server does not advertise a completion operation", unavailable.getMessage());
                server.assertQuiet(200);
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void staleOrReplacedToolingSessionSendsNothing() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "app.core");
            NreplSession session = connected(server, null);
            try {
                assertEquals(List.of(), value(session.complete("gone", "app.core", "my-", ACTIVE)));
                server.assertQuiet(200);
                session.replaceTooling(TOOLING).toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertEquals(List.of(), value(session.complete(TOOLING, "app.core", "my-", ACTIVE)),
                        "the retired generation's ID must not complete on the replacement");
                server.assertQuiet(200);
                assertEquals(List.of(), value(session.complete(FakeNreplServer.tool(2), "app.core", "my-", ACTIVE)));
                assertEquals(List.of("eval", "completions"), drain(server).stream().map(r -> r.get("op")).toList());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void toolingReplacedAfterProbeNeverReceivesTheCompletion() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            NreplSession session = connected(server, null);
            try {
                CompletionStage<List<CompletionCandidate>> stage = session.complete(TOOLING, "app.core", "my-", ACTIVE);
                Map<String, Object> probe = server.next("eval");
                session.replaceTooling(TOOLING).toCompletableFuture().get(5, TimeUnit.SECONDS);
                server.send(FakeNreplServer.reply(probe, Map.of("value", "true", "status", List.of("done"))));
                assertEquals(List.of(), value(stage));
                server.assertQuiet(200);
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void unknownOrNonCljDialectNeverProbes() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            NreplSession session = connected(server, null);
            try {
                session.setRuntimeProfile(RuntimeProfile.SWITCH_CAPABLE); // both peers become UNKNOWN
                assertEquals(List.of(), value(session.complete(TOOLING, "app.core", "my-", ACTIVE)));
                session.declareSessionDialect(Role.TOOLING, Dialect.CLJS);
                session.declareSessionDialect(Role.USER, Dialect.CLJ);
                assertEquals(List.of(), value(session.complete(TOOLING, "app.core", "my-", ACTIVE)));
                server.assertQuiet(200);
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void literalProbeNeverInvalidatesADeclaredDialect() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "app.core");
            NreplSession session = connected(server, null);
            try {
                session.setRuntimeProfile(RuntimeProfile.SWITCH_CAPABLE);
                session.declareSessionDialect(Role.USER, Dialect.CLJ);
                session.declareSessionDialect(Role.TOOLING, Dialect.CLJ);
                value(session.complete(TOOLING, "app.core", "my-", ACTIVE));
                assertEquals(Dialect.CLJ, session.dialect(Role.TOOLING));
                assertTrue(session.dialectDeclared(Role.TOOLING), "a read-only probe keeps the declaration");
                assertEquals(Dialect.CLJ, session.dialect(Role.USER));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void dialectChangedDuringProbeBlocksCompletionDispatch() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            try (NreplSession session = connected(server, null)) {
                var stage = session.complete(TOOLING, "user", "my-", ACTIVE);
                var probe = server.next("eval");
                session.declareSessionDialect(Role.USER, Dialect.CLJS);
                server.send(FakeNreplServer.reply(probe, Map.of("value", "true", "status", List.of("done"))));
                assertEquals(List.of(), value(stage));
                server.assertQuiet(100);
            }
        }
    }

    @Test
    void streamedFailuresCannotReturnPartialCompletionCandidates() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            server.answerCompletions = false;
            try (NreplSession session = connected(server, null)) {
                for (String status : List.of("namespace-not-found", "interrupted")) {
                    var stage = session.complete(TOOLING, "user", "my-", ACTIVE);
                    var request = server.next("completions");
                    server.send(FakeNreplServer.reply(request, Map.of("status", List.of(status))));
                    server.send(FakeNreplServer.reply(request, Map.of("completions", List.of("my-stale"),
                            "status", List.of("done"))));
                    var error = failure(stage);
                    assertInstanceOf(IOException.class, error);
                    assertEquals(status.equals("namespace-not-found"), error instanceof MissingCompletionNamespace);
                }
            }
        }
    }

    @Test
    void unacknowledgedCancellationsCannotExhaustTheUserRequestSlots() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            try (NreplSession session = connected(server, null)) {
                for (int i = 0; i < 130; i++) {
                    Token token = new Token();
                    var stage = session.complete(TOOLING, "user", "my-", token);
                    server.next("eval");  // neither the probe nor its interrupt will receive done
                    token.cancel();
                    assertInstanceOf(CancellationException.class, failure(stage));
                }
                server.answerEvals = true;
                var user = session.eval(Role.USER, new Evaluation("true", null, null, 1, 0));
                assertEquals("true", user.result().toCompletableFuture().get(5, TimeUnit.SECONDS).value());
            }
        }
    }

    @Test
    void probeAndCompletionLeakNoEventsIntoTheUserRepl() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "app.core");
            server.completionCandidates = List.of("my-var");
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connected(server, events);
            try {
                events.clear(); // the handshake's own namespace and dialect events are not completion traffic
                Dialect before = session.dialect(Role.TOOLING);
                value(session.complete(TOOLING, "app.core", "my-", ACTIVE));
                assertEquals(2, drain(server).size());
                assertTrue(events.isEmpty(), "completion traffic must not emit events into the user REPL");
                assertEquals(before, session.dialect(Role.TOOLING), "a literal probe never reclassifies");
                assertEquals("start-tool", session.namespace(Role.TOOLING).orElseThrow(),
                        "an explicit :ns probe never moves the session's namespace");
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void cancellationDuringProbeInterruptsAndIgnoresLateReplies() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            NreplSession session = connected(server, null);
            try {
                Token token = new Token();
                CompletionStage<List<CompletionCandidate>> stage = session.complete(TOOLING, "app.core", "my-", token);
                Map<String, Object> probe = server.next("eval");
                token.cancel();
                assertInstanceOf(CancellationException.class, failure(stage));
                Map<String, Object> interrupt = server.next("interrupt");
                assertEquals(probe.get("id"), interrupt.get("interrupt-id"));
                server.send(FakeNreplServer.reply(probe, Map.of("value", "true", "status", List.of("done"))));
                server.assertQuiet(200);
                assertInstanceOf(CancellationException.class, failure(stage));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void cancellationDuringCompletionInterruptsAndIgnoresLateCandidates() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "app.core");
            server.answerCompletions = false;
            NreplSession session = connected(server, null);
            try {
                Token token = new Token();
                CompletionStage<List<CompletionCandidate>> stage = session.complete(TOOLING, "app.core", "my-", token);
                Map<String, Object> completion = server.next("completions");
                token.cancel();
                assertInstanceOf(CancellationException.class, failure(stage));
                Map<String, Object> interrupt = server.next("interrupt");
                assertEquals(completion.get("id"), interrupt.get("interrupt-id"));
                server.send(FakeNreplServer.reply(completion,
                        Map.of("completions", List.of("late"), "status", List.of("done"))));
                assertInstanceOf(CancellationException.class, failure(stage));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void disconnectWhileCompletionIsInFlightSettlesTheRequest() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "app.core");
            server.answerCompletions = false;
            NreplSession session = connected(server, null);
            try {
                CompletionStage<List<CompletionCandidate>> stage = session.complete(TOOLING, "app.core", "my-", ACTIVE);
                server.next("completions");
                server.disconnect();
                assertInstanceOf(IOException.class, failure(stage));
            }
            finally {
                session.close();
            }
        }
    }

    @Test
    void candidatesDedupInOrderAndAccumulateBounded() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "app.core");
            server.completionCandidates = List.of("b", candidate("a", "function", "clojure.core"), "b",
                    candidate("a", "var", "other.ns"), Map.of("type", "function"));
            NreplSession session = connected(server, null);
            try {
                List<CompletionCandidate> found = value(session.complete(TOOLING, "app.core", "", ACTIVE));
                assertEquals(List.of(new CompletionCandidate("b", Kind.NONE, "nrepl"),
                        new CompletionCandidate("a", Kind.METHOD, "nrepl")), found,
                        "first-seen wins, later duplicates drop");
                List<Object> flood = new ArrayList<>();
                for (int i = 0; i < COMPLETION_ITEMS_LIMIT + 999; ++i)
                    flood.add("c" + i);
                server.completionCandidates = flood;
                assertEquals(COMPLETION_ITEMS_LIMIT,
                        value(session.complete(TOOLING, "app.core", "c", ACTIVE)).size());
            }
            finally { shutdown(session); }
        }
    }

    /** Every non-handshake request the server saw since the last drain, in wire order. */
    private static List<Map<String, Object>> drain(FakeNreplServer server) throws Exception {
        List<Map<String, Object>> requests = new ArrayList<>();
        Map<String, Object> request;
        while ((request = server.poll(200)) != null)
            if (!request.get("op").equals("clone") && !request.get("op").equals("describe"))
                requests.add(request);
        return requests;
    }

    @Test
    void closedSessionCompletesNothing() throws Exception {
        FakeNreplServer server = new FakeNreplServer();
        server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
        NreplSession session = connected(server, null);
        String tooling = session.sessionId(Role.TOOLING).orElseThrow();
        shutdown(session);
        assertEquals(List.of(), value(session.complete(tooling, "app.core", "my-", ACTIVE)));
    }
}
