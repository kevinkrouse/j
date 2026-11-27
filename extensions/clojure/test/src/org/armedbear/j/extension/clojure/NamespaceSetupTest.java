/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The namespace setup gate and ordered source queue of one connection
 * generation against a fake nREPL server: tooling bootstrap with an explicit
 * {@code :ns "user"}, shared waiters, existence rechecks before reusing
 * evidence and their failure modes, serialized setups, failure without
 * readiness, explicit retry, waiting for the handshake, eval reservations,
 * the dialect refusal, invalidation and submission order, and tracked file
 * loads: their dispatch gate, the setups they hold back, the evidence a
 * successful load leaves for a recheck and the evidence a failed one drops.
 */
public class NamespaceSetupTest {
    private static final String NS = "(ns app.core)";
    private static final String EDITED = "(ns app.core (:require [clojure.string :as str]))";
    private static final String CHECK = "(clojure.core/some? (clojure.core/find-ns (quote app.core)))";

    private static String check(String namespace) {
        return "(clojure.core/some? (clojure.core/find-ns (quote " + namespace + ")))";
    }

    private static boolean isDone(CompletionStage<?> stage) {
        return stage.toCompletableFuture().isDone();
    }

    private static NreplSession connected(FakeNreplServer server) throws Exception {
        NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(), ignored -> {});
        session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
        return session;
    }

    /** The next eval the server sees, asserted to be a tooling request with an explicit user namespace. */
    private static Map<String, Object> tooling(FakeNreplServer server, String code) throws Exception {
        Map<String, Object> eval = server.next("eval");
        assertEquals(code, eval.get("code"));
        assertEquals(FakeNreplServer.TOOL, eval.get("session"), "setup runs on the tooling session");
        assertEquals("user", eval.get("ns"), "tooling requests name their namespace explicitly");
        return eval;
    }

    private static void done(FakeNreplServer server, Map<String, Object> request, String value) throws Exception {
        server.send(FakeNreplServer.reply(request, value == null ? Map.of("status", List.of("done"))
                : Map.of("value", value, "status", List.of("done"))));
    }

    private static void failed(FakeNreplServer server, Map<String, Object> request) throws Exception {
        server.send(FakeNreplServer.reply(request, Map.of("ex", "class clojure.lang.Compiler$CompilerException",
                "status", List.of("eval-error"))));
        server.send(FakeNreplServer.reply(request, Map.of("status", List.of("done"))));
    }

    private static void interrupted(FakeNreplServer server, Map<String, Object> request) throws Exception {
        server.send(FakeNreplServer.reply(request, Map.of("status", List.of("interrupted"))));
        server.send(FakeNreplServer.reply(request, Map.of("status", List.of("done"))));
    }

    /** Proves nothing else was sent first: the next eval the server sees is this marker. */
    private static void assertNextIsMarker(FakeNreplServer server, NreplSession session) throws Exception {
        NreplSession.Request marker = session.eval(NreplSession.Role.USER, new NreplSession.Evaluation(":marker"));
        Map<String, Object> next = server.next("eval");
        assertEquals(":marker", next.get("code"), "no other request may precede the marker");
        done(server, next, null);
        marker.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    /** Dependent dispatches run on the completing thread, possibly after a waiter wakes. */
    private static void awaitSize(List<?> list, int size) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (list.size() < size) {
            if (System.nanoTime() >= deadline)
                fail("Timed out waiting for " + size + " items: " + list);
            Thread.sleep(1);
        }
    }

    private static void await(CompletionStage<Void> stage) throws Exception {
        stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static Throwable failure(CompletionStage<Void> stage) throws Exception {
        try {
            stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
        catch (ExecutionException expected) {
            return expected.getCause();
        }
        return fail("setup should have failed");
    }

    private static void completeHandshake(FakeNreplServer server) throws Exception {
        Map<String, Object> userClone = server.next("clone");
        Map<String, Object> toolClone = server.next("clone");
        server.send(FakeNreplServer.reply(userClone,
                Map.of("new-session", FakeNreplServer.USER, "status", List.of("done"))));
        server.send(FakeNreplServer.reply(toolClone,
                Map.of("new-session", FakeNreplServer.TOOL, "status", List.of("done"))));
        Map<String, Object> ops = new HashMap<>();
        for (String operation : server.operations)
            ops.put(operation, Map.of());
        for (int i = 0; i < 2; ++i) {
            Map<String, Object> describe = server.next("describe");
            String namespace = FakeNreplServer.USER.equals(describe.get("session")) ? "start-user" : "start-tool";
            server.send(FakeNreplServer.reply(describe, Map.of("ops", ops,
                    "aux", Map.of("current-ns", namespace), "status", List.of("done"))));
        }
    }

    /** A gate whose namespace already has READY evidence for {@link #NS}. */
    private static NamespaceSetup ready(FakeNreplServer server, NreplSession session) throws Exception {
        NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
        CompletionStage<Void> bootstrap = setup.ensure("app.core", NS, false);
        done(server, tooling(server, NS), "nil");
        await(bootstrap);
        return setup;
    }

    @Test
    void concurrentEnsuresShareOneBootstrapAndTheQueueKeepsSubmissionOrder() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> first = setup.ensure("app.core", NS, false);
            CompletionStage<Void> second = setup.ensure("app.core", NS, false);
            List<String> order = new CopyOnWriteArrayList<>();
            setup.submit(first, ready -> order.add("first"), failure -> order.add("first failed"));
            // A later item with no prerequisite still waits for the earlier one.
            setup.submit(CompletableFuture.completedFuture(null), ready -> order.add("second"),
                    failure -> order.add("second failed"));
            setup.submit(second, ready -> order.add("third"), failure -> order.add("third failed"));
            Map<String, Object> bootstrap = tooling(server, NS);
            assertTrue(order.isEmpty(), "nothing dispatches before the earlier prerequisite: " + order);
            done(server, bootstrap, "nil");
            await(first);
            await(second);
            awaitSize(order, 3);
            assertEquals(List.of("first", "second", "third"), order);
            assertNextIsMarker(server, session);
        }
    }

    @Test
    void submitDispatchReceivesTheValueThePrerequisiteCaptured() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletableFuture<String> captured = new CompletableFuture<>();
            List<String> seen = new CopyOnWriteArrayList<>();
            setup.submit(captured, seen::add, failure -> seen.add("failed"));
            assertTrue(seen.isEmpty());
            captured.complete("start-user");
            assertEquals(List.of("start-user"), seen, "dispatch gets the namespace captured when ready");
        }
    }

    @Test
    void readyEvidenceIsRecheckedForExistenceNotBootstrappedAgain() throws Exception {
        String refer = "(ns app.core\n  (:refer-clojure :exclude [map]))";
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> bootstrap = setup.ensure("app.core", refer, false);
            done(server, tooling(server, refer), "nil");
            await(bootstrap);
            // An excluded core var must not be read as missing setup: the
            // evidence is the successful ns form, rechecked for existence.
            for (int i = 0; i < 2; ++i) {
                CompletionStage<Void> again = setup.ensure("app.core", refer, false);
                done(server, tooling(server, CHECK), "true");
                await(again);
            }
            assertNextIsMarker(server, session);
        }
    }

    @Test
    void missingNamespaceAfterReadyDropsTheEvidenceAndBootstrapsAgain() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            CompletionStage<Void> again = setup.ensure("app.core", NS, false);
            done(server, tooling(server, CHECK), "false");
            done(server, tooling(server, NS), "nil");
            await(again);
            // The rerun produced fresh evidence: the next request only rechecks.
            CompletionStage<Void> third = setup.ensure("app.core", NS, false);
            done(server, tooling(server, CHECK), "true");
            await(third);
        }
    }

    @Test
    void failedExistenceCheckFailsTheSetupInsteadOfRerunningIt() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            CompletionStage<Void> again = setup.ensure("app.core", NS, false);
            failed(server, tooling(server, CHECK));
            Throwable failure = failure(again);
            assertInstanceOf(NamespaceSetup.SetupFailure.class, failure);
            assertTrue(failure.getMessage().contains("existence check failed"), failure.getMessage());
            // Only a successful false means missing: nothing was rerun.
            assertNextIsMarker(server, session);
            // The failure is not readiness: the next request reruns the initializer.
            CompletionStage<Void> retry = setup.ensure("app.core", NS, false);
            done(server, tooling(server, NS), "nil");
            await(retry);
        }
    }

    @Test
    void interruptedExistenceCheckFailsTheSetupInsteadOfRerunningIt() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            CompletionStage<Void> again = setup.ensure("app.core", NS, false);
            interrupted(server, tooling(server, CHECK));
            Throwable failure = failure(again);
            assertInstanceOf(NamespaceSetup.SetupFailure.class, failure);
            assertTrue(failure.getMessage().contains("interrupted"), failure.getMessage());
            assertNextIsMarker(server, session);
        }
    }

    @Test
    void anomalousExistenceAnswerIsNeitherMissingNorPresent() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            CompletionStage<Void> nil = setup.ensure("app.core", NS, false);
            done(server, tooling(server, CHECK), "nil");
            Throwable failure = failure(nil);
            assertInstanceOf(NamespaceSetup.SetupFailure.class, failure);
            assertTrue(failure.getMessage().contains("'nil'"), failure.getMessage());
            assertNextIsMarker(server, session);
            // A successful reply without any value is anomalous too.
            setup = ready(server, session);
            CompletionStage<Void> empty = setup.ensure("app.core", NS, false);
            done(server, tooling(server, CHECK), null);
            assertTrue(failure(empty).getMessage().contains("no value"), failure(empty).getMessage());
            assertNextIsMarker(server, session);
        }
    }

    @Test
    void changedNsFormBootstrapsAgainAndSerializesBehindThePendingSetup() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> original = setup.ensure("app.core", NS, false);
            CompletionStage<Void> changed = setup.ensure("app.core", EDITED, false);
            Map<String, Object> first = tooling(server, NS);
            // The changed form waits for the pending setup: the marker, sent
            // directly, arrives before it.
            assertNextIsMarker(server, session);
            done(server, first, "nil");
            await(original);
            done(server, tooling(server, EDITED), "nil");
            await(changed);
        }
    }

    @Test
    void racingChangedFormsLeaveTheGateOnTheFormThatRanLast() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            // Hold the chain on another namespace while racing threads enqueue.
            CompletionStage<Void> head = setup.ensure("app.head", "(ns app.head)", false);
            Map<String, Object> blocking = tooling(server, "(ns app.head)");
            int count = 16;
            CompletableFuture<Void> start = new CompletableFuture<>();
            List<Thread> threads = new java.util.ArrayList<>();
            List<CompletionStage<Void>> outcomes = new CopyOnWriteArrayList<>();
            for (int i = 0; i < count; ++i) {
                String form = "(ns app.core (:n " + i + "))";
                threads.add(Thread.ofVirtual().start(() -> {
                    start.join();
                    outcomes.add(setup.ensure("app.core", form, false));
                }));
            }
            start.complete(null);
            for (Thread thread : threads)
                thread.join(5000);
            done(server, blocking, "nil");
            await(head);
            String last = null;
            for (int i = 0; i < count; ++i) {
                Map<String, Object> bootstrap = server.next("eval");
                last = (String) bootstrap.get("code");
                done(server, bootstrap, "nil");
            }
            for (CompletionStage<Void> outcome : outcomes)
                await(outcome); // Writing done does not mean the client has observed it.
            // The gate's current record is the one the chain ran last, so its
            // evidence describes the namespace as it is: only a recheck runs.
            CompletionStage<Void> again = setup.ensure("app.core", last, false);
            done(server, tooling(server, CHECK), "true");
            await(again);
        }
    }

    @Test
    void setupsForDifferentNamespacesRunOneAtATime() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> core = setup.ensure("app.core", NS, false);
            CompletionStage<Void> util = setup.ensure("app.util", "(ns app.util)", false);
            Map<String, Object> first = tooling(server, NS);
            assertNextIsMarker(server, session);
            done(server, first, "nil");
            done(server, tooling(server, "(ns app.util)"), "nil");
            await(core);
            await(util);
        }
    }

    @Test
    void failedBootstrapFailsWaitersAndANewRequestRerunsIt() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> first = setup.ensure("app.core", NS, false);
            CompletionStage<Void> shared = setup.ensure("app.core", NS, false);
            List<String> order = new CopyOnWriteArrayList<>();
            setup.submit(first, ready -> order.add("eval"), failure -> order.add("failed: " + failure.getMessage()));
            setup.submit(CompletableFuture.completedFuture(null), ready -> order.add("later"), failure -> order.add("x"));
            failed(server, tooling(server, NS));
            Throwable failure = failure(first);
            assertInstanceOf(NamespaceSetup.SetupFailure.class, failure, "the server ran setup and reported failure");
            assertTrue(failure.getMessage().contains("CompilerException"), failure.getMessage());
            assertNotNull(failure(shared), "a shared waiter fails with its setup");
            awaitSize(order, 2);
            assertEquals(2, order.size(), order.toString());
            assertTrue(order.get(0).startsWith("failed: "), "the failed item is not dispatched: " + order);
            assertEquals("later", order.get(1), "a failed prerequisite lets later items proceed");
            // Failure is not readiness, and existence cannot clear it: the
            // next request reruns the initializer rather than probing.
            CompletionStage<Void> retry = setup.ensure("app.core", NS, false);
            done(server, tooling(server, NS), "nil");
            await(retry);
        }
    }

    @Test
    void setupFailureCarriesTheServersStderrDiagnostic() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> pending = setup.ensure("app.core", EDITED, false);
            Map<String, Object> bootstrap = tooling(server, EDITED);
            // A failed require arrives as separate err, ex and done messages.
            server.send(FakeNreplServer.reply(bootstrap, Map.of("err",
                    "Reflection warning: field x can't be resolved.\nWARNING: abs already refers to core/abs.\n"
                            + "Syntax error (FileNotFoundException) compiling at (app/core.clj:1:1).\n"
                            + "Could not locate clojure/strin__init.class on classpath.\n")));
            server.send(FakeNreplServer.reply(bootstrap, Map.of("ex", "class clojure.lang.Compiler$CompilerException",
                    "root-ex", "class java.io.FileNotFoundException", "status", List.of("eval-error"))));
            server.send(FakeNreplServer.reply(bootstrap, Map.of("status", List.of("done"))));
            Throwable failure = failure(pending);
            assertInstanceOf(NamespaceSetup.SetupFailure.class, failure);
            assertTrue(failure.getMessage().contains("Could not locate clojure/strin__init.class"),
                    "stderr names the failing require before the exception class: " + failure.getMessage());
        }
    }

    @Test
    void interruptedBootstrapIsASetupFailure() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> pending = setup.ensure("app.core", NS, false);
            interrupted(server, tooling(server, NS));
            Throwable failure = failure(pending);
            assertInstanceOf(NamespaceSetup.SetupFailure.class, failure);
            assertTrue(failure.getMessage().contains("interrupted"), failure.getMessage());
        }
    }

    @Test
    void anExistingNamespaceWithoutEvidenceIsStillBootstrapped() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            // Say in-ns or a failed require already created app.core: find-ns
            // would succeed, but without evidence the first setup never asks;
            // it runs the complete ns form.
            CompletionStage<Void> first = setup.ensure("app.core", NS, false);
            done(server, tooling(server, NS), "nil");
            await(first);
        }
    }

    @Test
    void explicitEnsureRerunsTheInitializerEvenWhenReady() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            CompletionStage<Void> explicit = setup.ensure("app.core", NS, true);
            done(server, tooling(server, NS), "nil");
            await(explicit);
        }
    }

    @Test
    void explicitEnsureNeverJoinsAPendingExistenceCheck() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            CompletionStage<Void> probe = setup.ensure("app.core", NS, false);
            Map<String, Object> check = tooling(server, CHECK);
            CompletionStage<Void> explicit = setup.ensure("app.core", NS, true);
            done(server, check, "true");
            await(probe);
            // The probe proved existence only; the explicit rerun still runs.
            Map<String, Object> rerun = tooling(server, NS);
            assertFalse(explicit.toCompletableFuture().isDone(), "no rerun is reported before it runs");
            failed(server, rerun);
            assertInstanceOf(NamespaceSetup.SetupFailure.class, failure(explicit),
                    "the explicit outcome is the initializer's own");
        }
    }

    @Test
    void duplicateExplicitEnsuresInFlightShareOneRun() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            CompletionStage<Void> first = setup.ensure("app.core", NS, true);
            Map<String, Object> rerun = tooling(server, NS);
            CompletionStage<Void> second = setup.ensure("app.core", NS, true);
            CompletionStage<Void> automatic = setup.ensure("app.core", NS, false);
            done(server, rerun, "nil");
            await(first);
            await(second);
            await(automatic);
            assertNextIsMarker(server, session);
        }
    }

    @Test
    void setupWaitsForTheHandshakeInsteadOfFailingWhileConnecting() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false);
                NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(), ignored -> {})) {
            assertEquals(NreplSession.State.CONNECTING, session.state());
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> original = setup.ensure("app.core", NS, false);
            CompletionStage<Void> changed = setup.ensure("app.core", EDITED, false);
            assertFalse(original.toCompletableFuture().isDone(), "a connecting session is not a failure");
            completeHandshake(server);
            // Both setups run in invocation order after the handshake.
            done(server, tooling(server, NS), "nil");
            await(original);
            done(server, tooling(server, EDITED), "nil");
            await(changed);
        }
    }

    @Test
    void failedHandshakeFailsSetupWaitersWithoutASetupFailure() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false);
                NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(), ignored -> {})) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> first = setup.ensure("app.core", NS, false);
            CompletionStage<Void> second = setup.ensure("app.util", "(ns app.util)", true);
            server.next("clone");
            server.disconnect();
            Throwable failure = failure(first);
            assertFalse(failure instanceof NamespaceSetup.SetupFailure, "no setup ran: " + failure);
            assertFalse(failure(second) instanceof NamespaceSetup.SetupFailure);
        }
    }

    @Test
    void changedSetupWaitsForAnEarlierEvalStillInTheDispatchQueue() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            List<Runnable> edt = new CopyOnWriteArrayList<>();
            NamespaceSetup setup = new NamespaceSetup(session, edt::add);
            CompletableFuture<Void> evalA = new CompletableFuture<>();
            CompletableFuture<Void> evalB = new CompletableFuture<>();
            List<String> sent = new CopyOnWriteArrayList<>();
            CompletionStage<Void> a = setup.ensureForEval("app.core", NS, evalA);
            setup.submit(a, ready -> sent.add("A"), failure -> evalA.complete(null));
            // B is requested with a changed ns form before A leaves the EDT queue.
            CompletionStage<Void> b = setup.ensureForEval("app.core", EDITED, evalB);
            setup.submit(b, ready -> sent.add("B"), failure -> evalB.complete(null));
            done(server, tooling(server, NS), "nil");
            await(a);
            awaitSize(edt, 1);
            assertTrue(sent.isEmpty(), "A has not been dispatched yet");
            assertNextIsMarker(server, session);
            // A dispatches; its eval is still running, so B's setup still waits.
            edt.remove(0).run();
            assertEquals(List.of("A"), sent);
            assertNextIsMarker(server, session);
            assertFalse(b.toCompletableFuture().isDone());
            evalA.complete(null);
            done(server, tooling(server, EDITED), "nil");
            await(b);
            awaitSize(edt, 1);
            edt.remove(0).run();
            assertEquals(List.of("A", "B"), sent);
        }
    }

    @Test
    void explicitInitializerWaitsForEarlierReservationsButNotLaterOnes() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            CompletableFuture<Void> earlier = new CompletableFuture<>();
            CompletionStage<Void> reserved = setup.ensureForEval("app.core", NS, earlier);
            done(server, tooling(server, CHECK), "true");
            await(reserved);
            CompletionStage<Void> explicit = setup.ensure("app.core", NS, true);
            // A later reservation joins the pending rerun and is never awaited by it.
            CompletableFuture<Void> later = new CompletableFuture<>();
            CompletionStage<Void> joined = setup.ensureForEval("app.core", NS, later);
            assertNextIsMarker(server, session);
            earlier.complete(null);
            done(server, tooling(server, NS), "nil");
            await(explicit);
            await(joined);
            assertFalse(later.isDone());
        }
    }

    @Test
    void anEnsureNeverWaitsForItsOwnReservationEvenAfterAMissingCheck() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            CompletableFuture<Void> own = new CompletableFuture<>();
            CompletionStage<Void> pending = setup.ensureForEval("app.core", NS, own);
            done(server, tooling(server, CHECK), "false");
            // The fallback initializer runs although the caller's own eval has not.
            done(server, tooling(server, NS), "nil");
            await(pending);
            assertFalse(own.isDone());
        }
    }

    @Test
    void manyEvalsSharingOneSlowSetupAllHoldTheNextChangedSetup() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            int count = 200;
            List<CompletableFuture<Void>> evals = new java.util.ArrayList<>();
            List<CompletionStage<Void>> waiters = new java.util.ArrayList<>();
            for (int i = 0; i < count; ++i) {
                CompletableFuture<Void> eval = new CompletableFuture<>();
                evals.add(eval);
                waiters.add(setup.ensureForEval("app.core", NS, eval));
            }
            // Every equal request shares the one pending bootstrap.
            Map<String, Object> bootstrap = tooling(server, NS);
            CompletionStage<Void> changed = setup.ensure("app.core", EDITED, false);
            done(server, bootstrap, "nil");
            for (CompletionStage<Void> waiter : waiters)
                await(waiter);
            assertNextIsMarker(server, session);
            // The changed form waits for every reservation, not just the first.
            for (int i = 0; i < count - 1; ++i)
                evals.get(i).complete(null);
            assertNextIsMarker(server, session);
            assertFalse(changed.toCompletableFuture().isDone());
            evals.get(count - 1).complete(null);
            done(server, tooling(server, EDITED), "nil");
            await(changed);
        }
    }

    @Test
    void finishedReservationsNoLongerHoldLaterSetups() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletableFuture<Void> eval = new CompletableFuture<>();
            CompletionStage<Void> first = setup.ensureForEval("app.core", NS, eval);
            done(server, tooling(server, NS), "nil");
            await(first);
            // A failed eval releases its reservation just like a successful one.
            eval.completeExceptionally(new RuntimeException("eval failed"));
            CompletionStage<Void> changed = setup.ensure("app.core", EDITED, false);
            done(server, tooling(server, EDITED), "nil");
            await(changed);
        }
    }

    @Test
    void invalidationFailsWaitersAndALateReplyCompletesNothing() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup old = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> pending = old.ensure("app.core", NS, false);
            Map<String, Object> bootstrap = tooling(server, NS);
            old.invalidate();
            assertTrue(failure(pending).getMessage().contains("replaced or closed"), failure(pending).getMessage());
            // The old generation's late success revives nothing.
            done(server, bootstrap, "nil");
            assertNextIsMarker(server, session);
            assertTrue(pending.toCompletableFuture().isCompletedExceptionally());
            assertTrue(failure(old.ensure("app.core", NS, false)).getMessage().contains("replaced or closed"));
            // A new generation starts without evidence and bootstraps again.
            NamespaceSetup fresh = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> again = fresh.ensure("app.core", NS, false);
            done(server, tooling(server, NS), "nil");
            await(again);
        }
    }

    @Test
    void invalidationFailsSupersededFingerprintsWithoutAnyReply() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> original = setup.ensure("app.core", NS, false);
            tooling(server, NS);
            // Two newer fingerprints supersede the in-flight one in the gate.
            CompletionStage<Void> changed = setup.ensure("app.core", EDITED, false);
            CompletionStage<Void> latest = setup.ensure("app.core", "(ns app.core (:require x))", false);
            setup.invalidate();
            for (CompletionStage<Void> stage : List.of(original, changed, latest))
                assertTrue(failure(stage).getMessage().contains("replaced or closed"), failure(stage).getMessage());
        }
    }

    @Test
    void disconnectFailsPendingSetup() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            ClojureRuntime runtime = new ClojureRuntime(console -> {}, 100);
            try {
                NreplSession session = runtime.connect("proj", server.endpoint());
                session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NamespaceSetup setup = runtime.namespaceSetup("proj", session).orElseThrow();
                CompletionStage<Void> pending = setup.ensure("app.core", NS, false);
                tooling(server, NS);
                runtime.disconnect("proj");
                assertTrue(failure(pending).getMessage().contains("replaced or closed"), failure(pending).getMessage());
                assertTrue(runtime.namespaceSetup("proj", session).isEmpty());
            }
            finally {
                runtime.close();
            }
        }
    }

    @Test
    void reconnectGivesTheNewGenerationItsOwnGate() throws Exception {
        try (FakeNreplServer first = new FakeNreplServer();
                FakeNreplServer second = new FakeNreplServer()) {
            ClojureRuntime runtime = new ClojureRuntime(console -> {}, 100);
            try {
                NreplSession old = runtime.connect("proj", first.endpoint());
                old.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NamespaceSetup oldSetup = runtime.namespaceSetup("proj", old).orElseThrow();
                CompletionStage<Void> ready = oldSetup.ensure("app.core", NS, false);
                done(first, tooling(first, NS), "nil");
                await(ready);
                CompletionStage<Void> pending = oldSetup.ensure("app.core", "(ns app.core (:require x))", false);
                tooling(first, "(ns app.core (:require x))");
                NreplSession fresh = runtime.connect("proj", second.endpoint());
                fresh.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertTrue(failure(pending).getMessage().contains("replaced or closed"));
                assertTrue(runtime.namespaceSetup("proj", old).isEmpty(), "the old gate is not reachable");
                NamespaceSetup freshSetup = runtime.namespaceSetup("proj", fresh).orElseThrow();
                assertNotSame(oldSetup, freshSetup);
                // No evidence carries over: the new generation bootstraps.
                CompletionStage<Void> again = freshSetup.ensure("app.core", NS, false);
                done(second, tooling(second, NS), "nil");
                await(again);
            }
            finally {
                runtime.close();
            }
        }
    }

    @Test
    void unverifiedUserDialectRefusesSetupBeforeSendingAnything() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            session.setRuntimeProfile(RuntimeProfile.SWITCH_CAPABLE);
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            Throwable refused = failure(setup.ensure("app.core", NS, false));
            assertFalse(refused instanceof NamespaceSetup.SetupFailure, "a refusal never reached the evaluator");
            assertTrue(refused.getMessage().contains("cljVerifySession"), refused.getMessage());
            assertTrue(refused.getMessage().contains("cljSetSessionDialect"), refused.getMessage());
            assertNextIsMarker(server, session);
        }
    }

    @Test
    void dialectChangeBetweenEvidenceAndRecheckRefusesTheRecheck() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            session.setRuntimeProfile(RuntimeProfile.SWITCH_CAPABLE);
            Throwable refused = failure(setup.ensure("app.core", NS, false));
            assertFalse(refused instanceof NamespaceSetup.SetupFailure);
            assertTrue(refused.getMessage().contains("cljSetSessionDialect"), refused.getMessage());
            assertNextIsMarker(server, session);
        }
    }

    @Test
    void submitDispatchesThroughTheDispatcherOnly() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            List<Runnable> scheduled = new CopyOnWriteArrayList<>();
            NamespaceSetup setup = new NamespaceSetup(session, scheduled::add);
            List<String> order = new CopyOnWriteArrayList<>();
            setup.submit(CompletableFuture.completedFuture(null), ready -> order.add("a"), failure -> order.add("x"));
            setup.submit(CompletableFuture.completedFuture(null), ready -> order.add("b"), failure -> order.add("y"));
            assertTrue(order.isEmpty());
            assertEquals(1, scheduled.size(), "the second item waits for the first one's turn");
            scheduled.remove(0).run();
            assertEquals(1, scheduled.size());
            scheduled.remove(0).run();
            assertEquals(List.of("a", "b"), order);
        }
    }

    @Test
    void laterSetupForAnotherNamespaceWaitsForAnEarlierLoad() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            CompletableFuture<Boolean> loaded = new CompletableFuture<>();
            CompletionStage<Void> gate = setup.beforeLoad(Map.of("app.util", "(ns app.util)"), loaded);
            await(gate);
            CompletionStage<Void> core = setup.ensure("app.core", NS, false);
            // The load may still change app.core: no check is sent before it settles.
            assertNextIsMarker(server, session);
            assertFalse(isDone(core));
            loaded.complete(true);
            // The load did not declare app.core, so its own evidence is only rechecked.
            done(server, tooling(server, CHECK), "true");
            await(core);
        }
    }

    @Test
    void loadWithoutReliableDeclarationsHoldsLaterSetupsAndKeepsOtherEvidence() throws Exception {
        for (boolean succeeded : new boolean[] {true, false}) {
            try (FakeNreplServer server = new FakeNreplServer();
                    NreplSession session = connected(server)) {
                NamespaceSetup setup = ready(server, session);
                CompletableFuture<Boolean> loaded = new CompletableFuture<>();
                await(setup.beforeLoad(Map.of(), loaded));
                CompletionStage<Void> core = setup.ensure("app.core", NS, false);
                assertNextIsMarker(server, session);
                assertFalse(isDone(core));
                loaded.complete(succeeded);
                // The load declared nothing, so app.core keeps its evidence
                // whatever the outcome: rechecked, not bootstrapped.
                done(server, tooling(server, CHECK), "true");
                await(core);
            }
        }
    }

    @Test
    void successfulLoadIsRecheckedNotBootstrappedAndMatchingRequestsShareTheCheck() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            List<String> order = new CopyOnWriteArrayList<>();
            CompletableFuture<Boolean> loaded = new CompletableFuture<>();
            CompletionStage<Void> gate = setup.beforeLoad(Map.of("app.core", NS), loaded);
            setup.submit(gate, ready -> order.add("load"), failure -> {
                order.add("load skipped");
                loaded.complete(false);
            });
            CompletionStage<Void> first = setup.ensure("app.core", NS, false);
            setup.submit(first, ready -> order.add("eval"), failure -> order.add("eval failed"));
            CompletionStage<Void> second = setup.ensure("app.core", NS, false);
            // The load dispatches, needing no separate bootstrap, and nothing
            // goes to the tooling session while it runs.
            assertEquals(List.of("load"), order);
            assertNextIsMarker(server, session);
            assertFalse(isDone(first));
            loaded.complete(true);
            // A load is evidence, never proof: one shared existence check runs.
            done(server, tooling(server, CHECK), "true");
            await(first);
            await(second);
            awaitSize(order, 2);
            assertEquals(List.of("load", "eval"), order);
            assertNextIsMarker(server, session);
        }
    }

    @Test
    void loadEvidenceForAMissingNamespaceIsDroppedAndBootstrapped() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletableFuture<Boolean> loaded = new CompletableFuture<>();
            await(setup.beforeLoad(Map.of("app.core", NS), loaded));
            loaded.complete(true);
            CompletionStage<Void> core = setup.ensure("app.core", NS, false);
            done(server, tooling(server, CHECK), "false");
            done(server, tooling(server, NS), "nil");
            await(core);
        }
    }

    @Test
    void failedLoadIsNoReadinessAndDropsEarlierEvidence() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = ready(server, session);
            CompletableFuture<Boolean> loaded = new CompletableFuture<>();
            await(setup.beforeLoad(Map.of("app.core", NS), loaded));
            loaded.complete(false);
            // The failed load may have left app.core half defined: the ns form reruns.
            CompletionStage<Void> core = setup.ensure("app.core", NS, false);
            done(server, tooling(server, NS), "nil");
            await(core);
            // An outcome that completes exceptionally counts as a failure too.
            CompletableFuture<Boolean> broken = new CompletableFuture<>();
            await(setup.beforeLoad(Map.of("app.core", NS), broken));
            broken.completeExceptionally(new RuntimeException("load refused"));
            CompletionStage<Void> again = setup.ensure("app.core", NS, false);
            done(server, tooling(server, NS), "nil");
            await(again);
        }
    }

    @Test
    void loadDeclaringTwoNamespacesLeavesEachIndependentlyRecheckable() throws Exception {
        String a = "(ns app.a)";
        String b = "(ns app.b (:require app.a))";
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletableFuture<Boolean> loaded = new CompletableFuture<>();
            await(setup.beforeLoad(Map.of("app.a", a, "app.b", b), loaded));
            loaded.complete(true);
            // A missing app.b drops only its own evidence.
            CompletionStage<Void> second = setup.ensure("app.b", b, false);
            done(server, tooling(server, check("app.b")), "false");
            done(server, tooling(server, b), "nil");
            await(second);
            // app.a is credited with its own form, not app.b's.
            CompletionStage<Void> first = setup.ensure("app.a", a, false);
            done(server, tooling(server, check("app.a")), "true");
            await(first);
            CompletionStage<Void> notCredited = setup.ensure("app.a", "(ns app.a (:require app.b))", false);
            done(server, tooling(server, "(ns app.a (:require app.b))"), "nil");
            await(notCredited);
        }
    }

    @Test
    void queuedLoadsOpenOneAtATimeAndLaterSetupsWaitForTheLastOne() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletableFuture<Boolean> firstLoaded = new CompletableFuture<>();
            CompletableFuture<Boolean> secondLoaded = new CompletableFuture<>();
            CompletionStage<Void> firstGate = setup.beforeLoad(Map.of("app.core", NS), firstLoaded);
            CompletionStage<Void> secondGate = setup.beforeLoad(Map.of(), secondLoaded);
            CompletionStage<Void> core = setup.ensure("app.core", NS, false);
            assertTrue(isDone(firstGate));
            assertFalse(isDone(secondGate), "a later load waits for the earlier one's outcome");
            firstLoaded.complete(false);
            assertTrue(isDone(secondGate), "a failed load still ends its turn");
            assertNextIsMarker(server, session);
            assertFalse(isDone(core), "the setup waits for every earlier load");
            secondLoaded.complete(true);
            done(server, tooling(server, NS), "nil");
            await(core);
        }
    }

    @Test
    void loadWaitsForAPendingPreLoadSetupThatLaterRequestsDoNotShare() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> before = setup.ensure("app.core", NS, false);
            Map<String, Object> bootstrap = tooling(server, NS);
            CompletableFuture<Boolean> loaded = new CompletableFuture<>();
            CompletionStage<Void> gate = setup.beforeLoad(Map.of("app.core", NS), loaded);
            CompletionStage<Void> after = setup.ensure("app.core", NS, false);
            assertFalse(isDone(gate), "the load never runs under the earlier setup");
            done(server, bootstrap, "nil");
            await(before);
            await(gate);
            // The pre-load setup answered for the namespace before the load.
            assertNextIsMarker(server, session);
            assertFalse(isDone(after));
            loaded.complete(true);
            done(server, tooling(server, CHECK), "true");
            await(after);
        }
    }

    @Test
    void explicitInitializationAfterALoadRunsTheNsForm() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletableFuture<Boolean> loaded = new CompletableFuture<>();
            await(setup.beforeLoad(Map.of("app.core", NS), loaded));
            CompletionStage<Void> explicit = setup.ensure("app.core", NS, true);
            CompletionStage<Void> automatic = setup.ensure("app.core", NS, false);
            assertNextIsMarker(server, session);
            loaded.complete(true);
            // The explicit rerun runs the ns form over the load's evidence,
            // and the automatic request shares it.
            done(server, tooling(server, NS), "nil");
            await(explicit);
            await(automatic);
            assertNextIsMarker(server, session);
            CompletionStage<Void> later = setup.ensure("app.core", NS, false);
            done(server, tooling(server, CHECK), "true");
            await(later);
        }
    }

    @Test
    void invalidationFailsLoadGatesAndQueuedSetupsAndIgnoresLateOutcomes() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletableFuture<Boolean> firstLoaded = new CompletableFuture<>();
            await(setup.beforeLoad(Map.of("app.core", NS), firstLoaded));
            CompletableFuture<Boolean> secondLoaded = new CompletableFuture<>();
            CompletionStage<Void> secondGate = setup.beforeLoad(Map.of(), secondLoaded);
            CompletionStage<Void> core = setup.ensure("app.core", NS, false);
            setup.invalidate();
            assertTrue(failure(secondGate).getMessage().contains("replaced or closed"));
            assertTrue(failure(core).getMessage().contains("replaced or closed"));
            // Outcomes from the dead generation settle nothing and send nothing.
            firstLoaded.complete(true);
            secondLoaded.complete(false);
            assertNextIsMarker(server, session);
            CompletionStage<Void> refused = setup.beforeLoad(Map.of(), new CompletableFuture<>());
            assertTrue(failure(refused).getMessage().contains("replaced or closed"));
        }
    }

    @Test
    void loadGateWaitsForTheHandshake() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false);
                NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(), ignored -> {})) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            CompletionStage<Void> gate = setup.beforeLoad(Map.of("app.core", NS), new CompletableFuture<>());
            assertFalse(isDone(gate), "a connecting session is not a failure");
            completeHandshake(server);
            await(gate);
        }
    }

    @Test
    void failedHandshakeFailsTheLoadGateAndTheSetupsBehindIt() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false);
                NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(), ignored -> {})) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            // The outcome never settles: a failed gate ends the load's turn by itself.
            CompletionStage<Void> gate = setup.beforeLoad(Map.of("app.core", NS), new CompletableFuture<>());
            CompletionStage<Void> core = setup.ensure("app.core", NS, false);
            server.next("clone");
            server.disconnect();
            assertFalse(failure(gate) instanceof NamespaceSetup.SetupFailure, "no load ran");
            assertFalse(failure(core) instanceof NamespaceSetup.SetupFailure, "no setup ran");
        }
    }

    @Test
    void racingLoadReservationsOpenOneAtATimeAndCreditInChainOrder() throws Exception {
        record Reserved(String form, CompletionStage<Void> gate, CompletableFuture<Boolean> outcome) {}
        try (FakeNreplServer server = new FakeNreplServer();
                NreplSession session = connected(server)) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run);
            // Hold the chain on another namespace while racing threads reserve.
            CompletionStage<Void> head = setup.ensure("app.head", "(ns app.head)", false);
            Map<String, Object> blocking = tooling(server, "(ns app.head)");
            int count = 16;
            CompletableFuture<Void> start = new CompletableFuture<>();
            List<Thread> threads = new java.util.ArrayList<>();
            List<Reserved> reserved = new CopyOnWriteArrayList<>();
            for (int i = 0; i < count; ++i) {
                String form = "(ns app.core (:n " + i + "))";
                threads.add(Thread.ofVirtual().start(() -> {
                    start.join();
                    CompletableFuture<Boolean> outcome = new CompletableFuture<>();
                    reserved.add(new Reserved(form, setup.beforeLoad(Map.of("app.core", form), outcome), outcome));
                }));
            }
            start.complete(null);
            for (Thread thread : threads)
                thread.join(5000);
            assertEquals(count, reserved.size());
            for (Reserved load : reserved)
                assertFalse(isDone(load.gate()), "no load runs under the earlier setup");
            done(server, blocking, "nil");
            await(head);
            List<Reserved> remaining = new java.util.ArrayList<>(reserved);
            String last = null;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!remaining.isEmpty()) {
                List<Reserved> open = remaining.stream().filter(load -> isDone(load.gate())).toList();
                if (open.isEmpty()) {
                    // The first gate opens on the thread that settled the head setup.
                    if (System.nanoTime() >= deadline)
                        fail("no load gate opened");
                    Thread.sleep(1);
                    continue;
                }
                assertEquals(1, open.size(), "exactly one unsettled load may dispatch");
                last = open.get(0).form();
                remaining.remove(open.get(0));
                open.get(0).outcome().complete(true);
            }
            assertNextIsMarker(server, session);
            // The load that ran last left its form as the evidence.
            CompletionStage<Void> again = setup.ensure("app.core", last, false);
            done(server, tooling(server, CHECK), "true");
            await(again);
        }
    }
}
