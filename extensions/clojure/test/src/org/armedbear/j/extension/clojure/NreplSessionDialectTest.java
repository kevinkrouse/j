/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.armedbear.j.extension.clojure.NreplSession.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

/** Per-session dialect classification, overrides, invalidation, the JVM sessions' CLJS gate and the CLJS route. */
public class NreplSessionDialectTest {
    private static final List<String> PIGGIEBACK_MIDDLEWARE =
            List.of("#'nrepl.middleware.session/session", "#'cider.piggieback/wrap-cljs-repl");

    private static Reply result(Request request) throws Exception {
        return request.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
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

    private static NreplSession ready(NreplSession session) throws Exception {
        try {
            return session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
        catch (Exception failure) {
            shutdown(session);
            throw failure;
        }
    }

    private static NreplSession connect(FakeNreplServer server, RuntimeProfile profile, EndpointSource source,
            ArrayBlockingQueue<Event> events) {
        return NreplSession.connect(server.endpoint(), Duration.ofSeconds(5), profile, source,
                new NreplJournal(), events::add);
    }

    /** Connects to a server advertising ls-middleware and answers that inspection with {@code middleware}. */
    private static NreplSession connectWithMiddleware(FakeNreplServer server, RuntimeProfile profile,
            List<String> middleware, ArrayBlockingQueue<Event> events) throws Exception {
        NreplSession session = connect(server, profile, EndpointSource.GENERIC, events);
        Map<String, Object> inspection = server.next("ls-middleware");
        // The inspection is a non-evaluating op on the tooling session, never the user's.
        assertEquals(FakeNreplServer.TOOL, inspection.get("session"));
        server.send(FakeNreplServer.reply(inspection, Map.of("middleware", middleware, "status", List.of("done"))));
        return ready(session);
    }

    private static void shutdown(NreplSession session) throws Exception {
        session.close();
        session.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
    }

    private static Set<String> operations(String... extra) {
        Set<String> operations = new HashSet<>(Set.of("clone", "describe", "eval", "load-file", "stdin", "interrupt", "close"));
        operations.addAll(List.of(extra));
        return Set.copyOf(operations);
    }

    /** Evaluates on {@code role} and answers with {@code value}; returns the request the server saw. */
    private static Map<String, Object> answer(FakeNreplServer server, Request request, String value) throws Exception {
        Map<String, Object> seen = server.next("eval");
        assertEquals(request.id(), seen.get("id"));
        server.send(FakeNreplServer.reply(seen, Map.of("value", value, "status", List.of("done"))));
        result(request);
        return seen;
    }

    private static Evaluation source(String code, String file) {
        return new Evaluation(code, null, file, 1, 0);
    }

    @Test
    void anAutoEndpointWithoutSignalsIsCljOnlyAndNeverInvalidated() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.GENERIC, events));
            try {
                Event classified = event(events, e -> e.kind() == Kind.DIALECT && e.role() == Role.USER);
                assertEquals("clj", classified.text());
                assertEquals(FakeNreplServer.USER, classified.sessionId());
                assertEquals(Dialect.CLJ, session.dialect(Role.USER));
                assertEquals(Dialect.CLJ, session.dialect(Role.TOOLING));
                assertEquals(Optional.empty(), session.verifySession(Role.USER));
                for (int i = 0; i < 2; ++i) {
                    Request eval = session.evalSource(Role.USER, source("(f)", "src/app/core.clj"));
                    assertEquals(Dialect.CLJ, eval.dialect());
                    answer(server, eval, "1");
                    assertEquals(Dialect.CLJ, session.dialect(Role.USER));
                }
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void piggiebackWithNoOpsAndNoLsMiddlewareIsCljUntilACljsSignatureDowngradesIt() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.GENERIC, events));
            try {
                assertEquals(Dialect.CLJ, session.dialect(Role.USER));
                events.clear();
                // A REPL eval that switched evaluators answers with a CLJS-printed value.
                answer(server, session.eval(Role.USER, new Evaluation("(cider.piggieback/cljs-repl env)")),
                        "#object[cljs.core.Atom {:val 1}]");
                assertEquals("unknown", event(events, e -> e.kind() == Kind.DIALECT).text());
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER));
                assertEquals(Dialect.CLJ, session.dialect(Role.TOOLING), "Only the observed session is downgraded");
                IOException blocked = failed(session.evalSource(Role.USER, source("(f)", "a.clj")).result());
                assertTrue(blocked.getMessage().contains("cljVerifySession"), blocked.getMessage());
                assertTrue(blocked.getMessage().contains("cljSetSessionDialect"), blocked.getMessage());
                // Direct REPL interaction and interrupt stay available.
                answer(server, session.eval(Role.USER, new Evaluation(":still-direct")), ":still-direct");
                session.interrupt(Role.USER, null);
                assertEquals(FakeNreplServer.USER, server.next("interrupt").get("session"));
                // The profile override corrects the endpoint without reconnecting.
                String connection = session.connectionId();
                session.setRuntimeProfile(RuntimeProfile.SWITCH_CAPABLE);
                assertEquals(connection, session.connectionId());
                assertEquals(State.READY, session.state());
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER));
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.TOOLING));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void piggiebackNamedByLsMiddlewareIsSwitchCapableAndBlocksOnlyAutomaticRouting() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("ls-middleware");
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connectWithMiddleware(server, RuntimeProfile.AUTO, PIGGIEBACK_MIDDLEWARE, events);
            try {
                assertEquals("unknown", event(events, e -> e.kind() == Kind.DIALECT && e.role() == Role.USER).text());
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER));
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.TOOLING));
                IOException blocked = failed(session.loadFileSource(Role.USER, "(ns a)", "/p/a.clj", "a.clj").result());
                assertTrue(blocked.getMessage().contains("cljVerifySession"), blocked.getMessage());
                assertTrue(blocked.getMessage().contains("cljSetSessionDialect"), blocked.getMessage());
                String reason = session.verifySession(Role.USER).orElseThrow();
                assertTrue(reason.contains("cljSetSessionDialect"), reason);
                answer(server, session.eval(Role.USER, new Evaluation(":direct")), ":direct");
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void lsMiddlewareWithoutCljsMiddlewareStaysCljOnly() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("ls-middleware");
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = connectWithMiddleware(server, RuntimeProfile.AUTO,
                    List.of("#'nrepl.middleware.session/session", "#'cider.nrepl/wrap-complete"), events);
            try {
                assertEquals(Dialect.CLJ, session.dialect(Role.USER));
                assertEquals(Dialect.CLJ, session.dialect(Role.TOOLING));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void knownCljsOperationsInDescribeMakeTheEndpointSwitchCapable() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("cljs-eval");
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.GENERIC,
                    new ArrayBlockingQueue<>(100)));
            try {
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void aLaterDescribeMergesCapabilitiesAndReclassifiesOnANewCljsSignal() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.GENERIC, events));
            try {
                assertEquals(Dialect.CLJ, session.dialect(Role.USER));
                events.clear();
                Request load = session.loadFile(Role.USER, "(ns a)", "/p/a.clj", "a.clj");
                Map<String, Object> seen = server.next("load-file");
                // The post-load describe advertises a CLJS operation and omits earlier ones.
                server.operations = Set.of("clone", "describe", "cljs-eval");
                server.send(FakeNreplServer.reply(seen, Map.of("status", List.of("done"))));
                result(load);
                assertEquals("unknown", event(events, e -> e.kind() == Kind.DIALECT && e.role() == Role.USER).text());
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER));
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.TOOLING));
                assertTrue(session.capabilities().containsAll(Set.of("cljs-eval", "eval", "load-file")),
                        session.capabilities().toString());
                answer(server, session.eval(Role.USER, new Evaluation(":still-advertised")), ":still-advertised");
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void aShadowPortFileEndpointIsSwitchCapableByConstruction() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.SHADOW_PORT_FILE,
                    new ArrayBlockingQueue<>(100)));
            try {
                assertEquals(EndpointSource.SHADOW_PORT_FILE, session.endpointSource());
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER));
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.TOOLING));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void theProfileOverridesEverySignalAndReclassifiesWithoutReconnecting() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("ls-middleware");
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            // The connect option wins over piggieback middleware, but ls-middleware is still
            // inspected so returning to auto needs no reconnect.
            NreplSession session = connectWithMiddleware(server, RuntimeProfile.CLJ, PIGGIEBACK_MIDDLEWARE, events);
            try {
                assertEquals(RuntimeProfile.CLJ, session.runtimeProfile());
                assertEquals(Dialect.CLJ, session.dialect(Role.USER));
                events.clear();
                session.setRuntimeProfile(RuntimeProfile.AUTO);
                assertEquals("unknown", event(events, e -> e.kind() == Kind.DIALECT && e.role() == Role.USER).text());
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER));
                session.declareSessionDialect(Role.USER, Dialect.CLJS);
                // Staying switch-capable keeps the session's declaration.
                session.setRuntimeProfile(RuntimeProfile.SWITCH_CAPABLE);
                assertEquals(Dialect.CLJS, session.dialect(Role.USER));
                session.setRuntimeProfile(RuntimeProfile.CLJ);
                assertEquals(Dialect.CLJ, session.dialect(Role.USER));
                assertEquals(Dialect.CLJ, session.dialect(Role.TOOLING));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void aDeclarationLastsUntilTheNextRequestThatCouldSwitchTheEvaluator() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = ready(connect(server, RuntimeProfile.SWITCH_CAPABLE, EndpointSource.GENERIC, events));
            try {
                assertThrows(IllegalArgumentException.class, () -> session.declareSessionDialect(Role.USER, Dialect.UNKNOWN));
                session.declareSessionDialect(Role.USER, Dialect.CLJ);
                session.declareSessionDialect(Role.TOOLING, Dialect.CLJ);
                assertEquals(Optional.empty(), session.verifySession(Role.USER));
                events.clear();
                Request eval = session.evalSource(Role.USER, source("(comment-child)", "src/app/core.cljc"));
                assertEquals(Dialect.CLJ, eval.dialect(), "The request records the dialect it was routed under");
                // Invalidated at dispatch, before any reply, and only for the user session.
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER));
                assertEquals(Dialect.CLJ, session.dialect(Role.TOOLING));
                assertEquals("unknown", event(events, e -> e.kind() == Kind.DIALECT && e.role() == Role.USER).text());
                answer(server, eval, "nil");
                failed(session.evalSource(Role.USER, source("(f)", "src/app/core.clj")).result());
                // A direct REPL eval and a load invalidate the same way.
                session.declareSessionDialect(Role.USER, Dialect.CLJ);
                answer(server, session.eval(Role.USER, new Evaluation("(shadow/repl :app)")), "nil");
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER));
                session.declareSessionDialect(Role.USER, Dialect.CLJ);
                Request load = session.loadFileSource(Role.USER, "(ns a)", "/p/a.clj", "a.clj");
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER));
                Map<String, Object> seen = server.next("load-file");
                server.send(FakeNreplServer.reply(seen, Map.of("status", List.of("done"))));
                result(load);
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void aRuntimeActionThatRunsNoCodeKeepsTheDeclaration() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = java.util.Set.of("clone", "describe", "eval", "close", "cider/refresh", "cider/refresh-clear");
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = ready(connect(server, RuntimeProfile.SWITCH_CAPABLE, EndpointSource.GENERIC, events));
            try {
                session.declareSessionDialect(Role.USER, Dialect.CLJ);
                Request clear = session.runtimeAction("cider/refresh-clear", Map.of(), null, false);
                assertEquals(Dialect.CLJ, session.dialect(Role.USER), "clearing a reload tracker cannot switch the evaluator");
                server.send(FakeNreplServer.reply(server.next("cider/refresh-clear"), Map.of("status", List.of("done"))));
                result(clear);
                Request refresh = session.runtimeAction("cider/refresh", Map.of(), null);
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER), "a reload runs code, so it invalidates");
                server.send(FakeNreplServer.reply(server.next("cider/refresh"), Map.of("status", List.of("done"))));
                result(refresh);
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void aCljsSignatureNeverOverridesACljsDeclaration() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.GENERIC,
                    new ArrayBlockingQueue<>(100)));
            try {
                session.declareSessionDialect(Role.USER, Dialect.CLJS);
                Request eval = session.eval(Role.USER, new Evaluation("(throw (js/Error.))"));
                Map<String, Object> seen = server.next("eval");
                server.send(FakeNreplServer.reply(seen, Map.of("ex", "cljs.core/ExceptionInfo", "status", List.of("eval-error", "done"))));
                assertTrue(result(eval).error());
                assertEquals(Dialect.CLJS, session.dialect(Role.USER));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void cljsSourceIsRefusedEvenExplicitlyWhileCljcAndPlainReplInputProceed() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.GENERIC,
                    new ArrayBlockingQueue<>(100)));
            try {
                for (Request refused : List.of(
                        session.evalSource(Role.USER, source("(f)", "src/app/ui.cljs")),
                        session.eval(Role.USER, source("(f)", "src/app/UI.CLJS")),
                        session.loadFile(Role.USER, "(ns ui)", "/p/src/app/ui.cljs", null),
                        session.loadFileSource(Role.USER, "(ns ui)", null, "ui.cljs"),
                        session.eval(Role.TOOLING, source("(f)", "ui.cljs")))) {
                    IOException failure = failed(refused.result());
                    assertTrue(failure.getMessage().contains("CLJS session"), failure.getMessage());
                }
                // A .cljs suffix never makes the user session a CLJS session, even one declared CLJS.
                session.declareSessionDialect(Role.USER, Dialect.CLJS);
                failed(session.evalSource(Role.USER, source("(f)", "ui.cljs")).result());
                // .cljc routing requires the CLJ runtime.
                failed(session.evalSource(Role.USER, source("(f)", "shared.cljc")).result());
                session.declareSessionDialect(Role.USER, Dialect.CLJ);
                Request cljc = session.evalSource(Role.USER, source("(f)", "shared.cljc"));
                // No refused request reached the server: the first eval it sees is the .cljc one.
                Map<String, Object> seen = answer(server, cljc, "1");
                assertEquals("shared.cljc", seen.get("file"));
                answer(server, session.eval(Role.USER, new Evaluation("(+ 1 1)")), "2");
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void classificationVerificationAndDeclarationNeverEvaluateInTheUserSession() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("ls-middleware");
            NreplSession session = connectWithMiddleware(server, RuntimeProfile.AUTO, PIGGIEBACK_MIDDLEWARE,
                    new ArrayBlockingQueue<>(100));
            try {
                session.verifySession(Role.USER);
                session.declareSessionDialect(Role.USER, Dialect.CLJ);
                session.setRuntimeProfile(RuntimeProfile.CLJ);
                session.setRuntimeProfile(RuntimeProfile.SWITCH_CAPABLE);
                session.verifySession(Role.USER);
                // Had any check evaluated a probe (shifting *1/*2/*3 or *e), it would precede the marker.
                Request marker = session.eval(Role.USER, new Evaluation(":marker"));
                Map<String, Object> first = answer(server, marker, ":marker");
                assertEquals(":marker", first.get("code"));
                assertEquals(FakeNreplServer.USER, first.get("session"));
            }
            finally { shutdown(session); }
        }
    }

    /** A namespace setup request as the server saw it: tooling session, explicit namespace. */
    private static Map<String, Object> setupSeen(FakeNreplServer server, Request request, String code) throws Exception {
        Map<String, Object> seen = server.next("eval");
        assertEquals(request.id(), seen.get("id"));
        assertEquals(code, seen.get("code"));
        assertEquals(FakeNreplServer.TOOL, seen.get("session"), "setup runs on the tooling session");
        assertEquals("user", seen.get("ns"), "setup names its namespace explicitly");
        return seen;
    }

    @Test
    void namespaceSetupIsGatedOnTheUsersDialectAtEachDispatchAndLeavesItsEvidence() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = ready(connect(server, RuntimeProfile.SWITCH_CAPABLE, EndpointSource.GENERIC,
                    new ArrayBlockingQueue<>(100)));
            try {
                Evaluation ns = new Evaluation("(ns app.core)", "user", null, 1, 0);
                IOException unverified = failed(session.evalNamespaceSetup(ns).result());
                assertTrue(unverified.getMessage().contains("cljVerifySession"), unverified.getMessage());
                assertTrue(unverified.getMessage().contains("cljSetSessionDialect"), unverified.getMessage());
                // The user's declaration admits setup although the tooling session, which no
                // command declares, stays unclassified on a switch-capable endpoint.
                session.declareSessionDialect(Role.USER, Dialect.CLJ);
                for (int i = 0; i < 2; ++i) {
                    Request setup = session.evalNamespaceSetup(ns);
                    assertEquals(Dialect.CLJ, setup.dialect(), "setup records the user dialect it was gated under");
                    Map<String, Object> seen = setupSeen(server, setup, "(ns app.core)");
                    server.send(FakeNreplServer.reply(seen, Map.of("value", "nil", "ns", "user", "status", List.of("done"))));
                    assertFalse(result(setup).error());
                    // A tooling request neither spends nor moves the user's evidence or namespace.
                    assertEquals(Dialect.CLJ, session.dialect(Role.USER));
                    assertTrue(session.dialectDeclared(Role.USER));
                    assertEquals(Dialect.UNKNOWN, session.dialect(Role.TOOLING));
                    assertEquals("start-user", session.namespace(Role.USER).orElseThrow());
                    assertEquals("start-tool", session.namespace(Role.TOOLING).orElseThrow());
                }
                // Direct REPL input between two setups could switch the evaluator: it spends
                // the declaration at dispatch, so the next setup is refused before sending.
                answer(server, session.eval(Role.USER, new Evaluation("(shadow/repl :app)")), "nil");
                assertEquals(Dialect.UNKNOWN, session.dialect(Role.USER));
                IOException switched = failed(session.evalNamespaceSetup(ns).result());
                assertTrue(switched.getMessage().contains("cljSetSessionDialect"), switched.getMessage());
                // Direct REPL input bypasses the gate while UNKNOWN, and the refused setup
                // reached no session: the marker is the next eval the server sees.
                Request marker = session.eval(Role.USER, new Evaluation(":marker"));
                assertEquals(":marker", answer(server, marker, ":marker").get("code"));
                // A CLJ profile reclassifies both sessions; a namespace-less evaluation
                // still names one explicitly.
                session.setRuntimeProfile(RuntimeProfile.CLJ);
                Request setup = session.evalNamespaceSetup(new Evaluation("(ns app.util)"));
                Map<String, Object> seen = setupSeen(server, setup, "(ns app.util)");
                server.send(FakeNreplServer.reply(seen, Map.of("value", "nil", "status", List.of("done"))));
                assertFalse(result(setup).error());
                // .cljs source never runs on the JVM sessions, whatever the dialect.
                IOException cljs = failed(session.evalNamespaceSetup(
                        new Evaluation("(ns ui)", "user", "src/ui.cljs", 1, 0)).result());
                assertTrue(cljs.getMessage().contains("CLJS session"), cljs.getMessage());
            }
            finally { shutdown(session); }
        }
    }

    private static Request evalCljs(NreplSession session, Evaluation evaluation) {
        return session.evalCljs(session.cljsSelection(), evaluation);
    }

    /** Selects build :app, answering shadow's confirmation as shadow-cljs 3.6 does; returns its session's ID. */
    private static String selectApp(FakeNreplServer server, NreplSession session) throws Exception {
        CompletionStage<String> selected = session.selectCljsBuild(":app");
        Map<String, Object> select = server.next("eval");
        assertEquals("(shadow.cljs.devtools.api/nrepl-select :app)", select.get("code"));
        String id = (String) select.get("session");
        assertNotEquals(FakeNreplServer.USER, id, "the user session never switches to CLJS");
        assertNotEquals(FakeNreplServer.TOOL, id);
        server.send(FakeNreplServer.reply(select, Map.of("out", "To quit, type: :cljs/quit\n")));
        server.send(FakeNreplServer.reply(select, Map.of("value", "[:selected :app]", "ns", "cljs.user",
                "status", List.of("done"))));
        assertEquals("app", selected.toCompletableFuture().get(5, TimeUnit.SECONDS));
        return id;
    }

    @Test
    void aSelectedCljsBuildEvaluatesOnItsOwnCloneAndNeverOnTheUserSession() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("shadow-remote-init");
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.SHADOW_PORT_FILE, events));
            try {
                session.declareSessionDialect(Role.USER, Dialect.CLJ);
                String cljs = selectApp(server, session);
                assertEquals(Optional.of("app"), session.cljsBuild());
                assertEquals(Optional.of(cljs), session.cljsSessionId());
                events.clear();
                Request eval = evalCljs(session, new Evaluation("(+ 40 2)", "app.shared", "src/app/shared.cljc", 3, 0));
                assertEquals(Dialect.CLJS, eval.dialect());
                assertEquals(cljs, eval.sessionId());
                Map<String, Object> seen = server.next("eval");
                assertEquals(cljs, seen.get("session"));
                assertEquals("app.shared", seen.get("ns"));
                server.send(FakeNreplServer.reply(seen, Map.of("value", "42", "ns", "app.shared", "status", List.of("done"))));
                assertEquals("42", result(eval).value());
                assertEquals(Role.USER, event(events, e -> e.kind() == Kind.VALUE).role(), "values show in the REPL");
                // The user session keeps its namespace, its declaration and its dialect.
                assertEquals("start-user", session.namespace(Role.USER).orElseThrow());
                assertEquals(Dialect.CLJ, session.dialect(Role.USER));
                assertTrue(session.dialectDeclared(Role.USER));
                // The same .cljc source routed to the JVM reaches the user session; .cljs never does.
                Request jvm = session.evalSource(Role.USER, source("(f)", "src/app/shared.cljc"));
                assertEquals(FakeNreplServer.USER, answer(server, jvm, "1").get("session"));
                session.declareSessionDialect(Role.USER, Dialect.CLJ);
                IOException refused = failed(session.evalSource(Role.USER, source("(f)", "src/app/ui.cljs")).result());
                assertTrue(refused.getMessage().contains("CLJS session"), refused.getMessage());
                Request load = session.loadFileCljs(session.cljsSelection(), "(ns app.ui)", "/p/src/app/ui.cljs", "ui.cljs");
                Map<String, Object> loaded = server.next("load-file");
                assertEquals(cljs, loaded.get("session"));
                assertEquals("/p/src/app/ui.cljs", loaded.get("file-path"));
                server.send(FakeNreplServer.reply(loaded, Map.of("value", "nil", "status", List.of("done"))));
                assertFalse(result(load).error());
                assertEquals("start-user", session.namespace(Role.USER).orElseThrow());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void shadowStderrWithoutAValueFailsButStderrWithAValueSucceeds() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("shadow-remote-init");
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.SHADOW_PORT_FILE,
                    new ArrayBlockingQueue<>(100)));
            try {
                selectApp(server, session);
                for (var example : Map.of(
                        "[line 1, col 4] Unexpected EOF\nwhile reading input\n", "[line 1, col 4] Unexpected EOF",
                        "------ ERROR ------\n\nSyntax error compiling form\n------\n", "Syntax error compiling form",
                        "Timeout while waiting for result.\n", "Timeout while waiting for result.").entrySet()) {
                    Request request = evalCljs(session, new Evaluation("(f)"));
                    var seen = server.next("eval");
                    server.send(FakeNreplServer.reply(seen, Map.of("err", example.getKey())));
                    server.send(FakeNreplServer.reply(seen, Map.of("status", List.of("done"))));
                    Reply reply = result(request);
                    assertTrue(reply.error());
                    assertEquals(example.getValue(), reply.exception());
                    assertNull(reply.value());
                }
                for (String value : List.of("nil", "42")) {
                    Request request = evalCljs(session, new Evaluation(value));
                    var seen = server.next("eval");
                    server.send(FakeNreplServer.reply(seen, Map.of("err", "A warning on stderr\n", "value", value,
                            "printed-value", 1L)));
                    server.send(FakeNreplServer.reply(seen, Map.of("status", List.of("done"))));
                    Reply reply = result(request);
                    assertFalse(reply.error(), reply.exception());
                    assertEquals(value, reply.value());
                }
                Request region = evalCljs(session, new Evaluation("41 ("));
                var seen = server.next("eval");
                server.send(FakeNreplServer.reply(seen, Map.of("value", "41", "ns", "cljs.user")));
                String diagnostic = "[line 1, col 5] Unexpected EOF while reading list.";
                server.send(FakeNreplServer.reply(seen, Map.of("err", diagnostic)));
                server.send(FakeNreplServer.reply(seen, Map.of("status", List.of("done"))));
                Reply reply = result(region);
                assertTrue(reply.error());
                assertEquals(diagnostic, reply.exception());

                Request compile = evalCljs(session, new Evaluation("(if true 1 2 3)"));
                seen = server.next("eval");
                String compilerError = "Too many arguments to if";
                server.send(FakeNreplServer.reply(seen, Map.of("err", "------ REPL Error while processing --------\n"
                        + "(if true 1 2 3)\nError in phase :compile-syntax-check\n" + compilerError + "\n")));
                server.send(FakeNreplServer.reply(seen, Map.of("value", "nil", "printed-value", 1L, "ns", "cljs.user")));
                server.send(FakeNreplServer.reply(seen, Map.of("status", List.of("done"))));
                Reply compiled = result(compile);
                assertTrue(compiled.error());
                assertEquals(compilerError, compiled.exception());
                assertNull(compiled.value());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void discardSuppressesBothQueuedAndNotYetPublishedValues() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("shadow-remote-init");
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            CountDownLatch inNamespace = new CountDownLatch(1);
            CountDownLatch resume = new CountDownLatch(1);
            NreplSession session = ready(NreplSession.connect(server.endpoint(), Duration.ofSeconds(5),
                    RuntimeProfile.AUTO, EndpointSource.SHADOW_PORT_FILE, new NreplJournal(), event -> {
                        if (event.kind() == Kind.NAMESPACE && event.text().equals("pause.here")) {
                            inNamespace.countDown();
                            try {
                                resume.await(5, TimeUnit.SECONDS);
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        events.add(event);
                    }));
            try {
                selectApp(server, session);
                var repl = new ClojureReplBuffer("discard-race");
                Request request = evalCljs(session, new Evaluation("1 2 3"));
                var seen = server.next("eval");
                server.send(FakeNreplServer.reply(seen, Map.of("value", "FIRST-VALUE")));
                Event first = event(events, e -> e.kind() == Kind.VALUE);
                SwingUtilities.invokeAndWait(() -> repl.handleEvent(first));
                server.send(FakeNreplServer.reply(seen, Map.of("value", "QUEUED-VALUE")));
                Event queued = event(events, e -> e.kind() == Kind.VALUE);
                server.send(FakeNreplServer.reply(seen, Map.of("value", "LATE-VALUE", "ns", "pause.here",
                        "status", List.of("done"))));
                assertTrue(inNamespace.await(5, TimeUnit.SECONDS), "value response never reached publication");
                assertTrue(request.discard());
                resume.countDown();
                result(request);
                SwingUtilities.invokeAndWait(() -> repl.handleEvent(queued));
                assertTrue(repl.getText().lines().anyMatch("FIRST-VALUE"::equals));
                assertFalse(repl.getText().lines().anyMatch("QUEUED-VALUE"::equals));
                assertFalse(events.stream().anyMatch(e -> e.kind() == Kind.VALUE));
            } finally {
                resume.countDown();
                shutdown(session);
            }
        }
    }

    @Test
    void shadowCljsErrorsFailTheRequestAndLeavingTheBuildEndsTheSelection() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("shadow-remote-init");
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.SHADOW_PORT_FILE,
                    new ArrayBlockingQueue<>(100)));
            try {
                selectApp(server, session);
                // shadow-cljs reports a runtime exception as a value, never as an nREPL error.
                Request thrown = evalCljs(session, new Evaluation("(throw (js/Error. \"boom\"))"));
                Map<String, Object> seen = server.next("eval");
                server.send(FakeNreplServer.reply(seen, Map.of("err", "\nExecution error (Error) at (<cljs repl>:1).\nboom\n")));
                server.send(FakeNreplServer.reply(seen, Map.of("value", ":repl/exception!", "ns", "cljs.user")));
                server.send(FakeNreplServer.reply(seen, Map.of("status", List.of("done"))));
                Reply exception = result(thrown);
                assertTrue(exception.error());
                assertEquals("boom", exception.exception());
                assertNull(exception.value());
                Request unanswered = evalCljs(session, new Evaluation("(+ 1 1)"));
                seen = server.next("eval");
                server.send(FakeNreplServer.reply(seen, Map.of("err", "No available JS runtime.\n"
                        + "See https://shadow-cljs.github.io/docs/UsersGuide.html#repl-troubleshooting")));
                server.send(FakeNreplServer.reply(seen, Map.of("value", "nil", "ns", "cljs.user", "status", List.of("done"))));
                Reply noRuntime = result(unanswered);
                assertTrue(noRuntime.error());
                assertTrue(noRuntime.exception().contains("No available JS runtime"), noRuntime.exception());
                Request keyword = evalCljs(session, new Evaluation("(identity :cljs/quit)"));
                answer(server, keyword, ":cljs/quit");
                assertEquals(":cljs/quit", result(keyword).value());
                assertEquals(Optional.of("app"), session.cljsBuild());

                // The build's worker exited: shadow-cljs put the session back in JVM Clojure.
                Request exited = evalCljs(session, new Evaluation("(+ 1 1)"));
                seen = server.next("eval");
                server.send(FakeNreplServer.reply(seen, Map.of("err",
                        "The worker for this REPL has exited. You are now in CLJ again.\n")));
                server.send(FakeNreplServer.reply(seen, Map.of("value", "nil", "ns", "shadow.user", "status", List.of("done"))));
                Reply exit = result(exited);
                assertTrue(exit.error());
                assertNull(exit.value());
                assertTrue(exit.exception().contains("cljSelectCljsBuild"), exit.exception());
                assertEquals(Optional.empty(), session.cljsBuild());
                IOException refused = failed(evalCljs(session, new Evaluation("(+ 1 1)")).result());
                assertTrue(refused.getMessage().contains("cljSelectCljsBuild"), refused.getMessage());
                Request marker = session.eval(Role.USER, new Evaluation(":marker"));
                assertEquals(":marker", answer(server, marker, ":marker").get("code"), "the refusal sent nothing");
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void reselectingABuildDiscardsTheOldSessionsLateResultAndRoutesToTheNewOne() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("shadow-remote-init");
            ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(100);
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.SHADOW_PORT_FILE, events));
            try {
                String old = selectApp(server, session);
                Request inFlight = evalCljs(session, new Evaluation("(slow)"));
                Map<String, Object> seen = server.next("eval");
                assertEquals(old, seen.get("session"));
                String fresh = selectApp(server, session);
                assertNotEquals(old, fresh);
                events.clear();
                server.send(FakeNreplServer.reply(seen, Map.of("value", "1", "status", List.of("done"))));
                IOException stale = failed(inFlight.result());
                assertTrue(stale.getMessage().contains("discarded"), stale.getMessage());
                assertTrue(events.stream().noneMatch(e -> e.kind() == Kind.VALUE), "a stale value never reaches the REPL");
                Request next = evalCljs(session, new Evaluation("(fast)"));
                assertEquals(fresh, answer(server, next, "2").get("session"));
            }
            finally { shutdown(session); }
        }
    }

    private static void awaitClosed(FakeNreplServer server, String session) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!server.closedSessions().contains(session)) {
            assertTrue(System.nanoTime() < deadline, "session " + session + " was never closed");
            Thread.sleep(5);
        }
    }

    @Test
    void aReplacedCljsSessionIsClosedOnTheServerOnceItsRequestsDrain() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("shadow-remote-init");
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.SHADOW_PORT_FILE,
                    new ArrayBlockingQueue<>(100)));
            try {
                String idle = selectApp(server, session);
                String busy = selectApp(server, session);
                awaitClosed(server, idle);
                Request inFlight = evalCljs(session, new Evaluation("(slow)"));
                Map<String, Object> seen = server.next("eval");
                assertEquals(busy, seen.get("session"));
                String current = selectApp(server, session);
                // Its eval is still due: closing now would lose the reply that settles it.
                server.assertQuiet(100);
                assertFalse(server.closedSessions().contains(busy));
                server.send(FakeNreplServer.reply(seen, Map.of("value", "1", "status", List.of("done"))));
                failed(inFlight.result());
                awaitClosed(server, busy);
                assertFalse(server.closedSessions().contains(current), "the selected session stays open");
                assertEquals(current, answer(server, evalCljs(session, new Evaluation("(fast)")), "2").get("session"));
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void aCljsBuildNeedsAShadowCljsEndpointAndARunningWatch() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.GENERIC,
                    new ArrayBlockingQueue<>(100)));
            try {
                IOException none = failed(evalCljs(session, new Evaluation("1")).result());
                assertTrue(none.getMessage().contains("cljSelectCljsBuild"), none.getMessage());
                IOException generic = failed(session.selectCljsBuild("app"));
                assertTrue(generic.getMessage().contains("not shadow-cljs's"), generic.getMessage());
                assertEquals(Optional.empty(), session.cljsSessionId(), "nothing was cloned");
                assertThrows(IllegalArgumentException.class, () -> session.selectCljsBuild("two words"));
            }
            finally { shutdown(session); }
        }
        try (FakeNreplServer server = new FakeNreplServer()) {
            server.operations = operations("shadow-remote-init");
            NreplSession session = ready(connect(server, RuntimeProfile.AUTO, EndpointSource.SHADOW_PORT_FILE,
                    new ArrayBlockingQueue<>(100)));
            try {
                CompletionStage<String> selected = session.selectCljsBuild("app");
                Map<String, Object> select = server.next("eval");
                server.send(FakeNreplServer.reply(select, Map.of("err", "Execution error (ExceptionInfo) at "
                        + "shadow.cljs.devtools.server.nrepl-impl/repl-init (nrepl_impl.clj:30).\n"
                        + "watch for build not running\n")));
                server.send(FakeNreplServer.reply(select, Map.of("ex", "class clojure.lang.ExceptionInfo",
                        "status", List.of("eval-error"))));
                server.send(FakeNreplServer.reply(select, Map.of("status", List.of("done"))));
                IOException watch = failed(selected);
                assertTrue(watch.getMessage().endsWith(": watch for build not running"), watch.getMessage());
                assertEquals(Optional.empty(), session.cljsBuild());
                IOException refused = failed(evalCljs(session, new Evaluation("1")).result());
                assertTrue(refused.getMessage().contains("cljSelectCljsBuild"), refused.getMessage());
            }
            finally { shutdown(session); }
        }
    }

    @Test
    void userInputParsesOnlyDeclarableDialectsAndKnownProfiles() {
        assertEquals(Optional.of(Dialect.CLJ), Dialect.parse(" CLJ "));
        assertEquals(Optional.of(Dialect.CLJS), Dialect.parse("cljs"));
        assertEquals(Optional.empty(), Dialect.parse("unknown"));
        assertEquals(Optional.empty(), Dialect.parse(null));
        assertEquals(Optional.of(RuntimeProfile.AUTO), RuntimeProfile.parse("auto"));
        assertEquals(Optional.of(RuntimeProfile.CLJ), RuntimeProfile.parse("clj"));
        assertEquals(Optional.of(RuntimeProfile.SWITCH_CAPABLE), RuntimeProfile.parse("Switch-Capable"));
        assertEquals(Optional.empty(), RuntimeProfile.parse("cljs"));
        assertFalse(EndpointSource.GENERIC.switchCapableByConstruction());
        for (EndpointSource source : List.of(EndpointSource.SHADOW_PORT_FILE, EndpointSource.SHADOW_LAUNCH,
                EndpointSource.FIGWHEEL_LAUNCH))
            assertTrue(source.switchCapableByConstruction());
    }
}
