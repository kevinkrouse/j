/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class NreplConnectionTest {
    private static void shutdown(NreplConnection connection) throws Exception {
        connection.close();
        connection.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
    }

    @Test
    void arbitraryOperationsNeedNeitherAHandshakeNorClojureResultTypes() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            CountDownLatch orphan = new CountDownLatch(1);
            AtomicInteger matched = new AtomicInteger();
            NreplConnection connection = NreplConnection.connect(server.endpoint(), new NreplJournal(), message -> {
                if (!message.correlated() && "late".equals(message.fields().get("out")))
                    orphan.countDown();
            }, ignored -> {});
            try {
                connection.connected().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NreplConnection.Request request = connection.request(Map.of("op", "inspect-runtime"), message -> matched.incrementAndGet());
                Map<String, Object> wire = server.next("inspect-runtime");
                server.send(FakeNreplServer.reply(wire, Map.of("value", Map.of("runtime", "other-language"))));
                server.send(FakeNreplServer.reply(wire, Map.of("capabilities", List.of("one", "two"), "status", List.of("done"))));
                Map<String, Object> result = request.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertEquals(List.of("one", "two"), result.get("capabilities"));
                server.send(FakeNreplServer.reply(wire, Map.of("out", "late")));
                assertTrue(orphan.await(5, TimeUnit.SECONDS));
                assertEquals(2, matched.get());
                assertFalse(result.containsKey("value"));
            }
            finally { shutdown(connection); }
            assertEquals(Set.of(), server.closedSessions());
        }
    }

    @Test
    void closeCannotOvertakeOrOverlapAnInFlightMessageCallback() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            Semaphore release = new Semaphore(0);
            CountDownLatch entered = new CountDownLatch(1), terminated = new CountDownLatch(1);
            AtomicBoolean active = new AtomicBoolean(), overlap = new AtomicBoolean();
            NreplConnection connection = NreplConnection.connect(server.endpoint(), new NreplJournal(), message -> {
                if (message.fields().containsKey("out")) {
                    active.set(true);
                    entered.countDown();
                    release.acquireUninterruptibly();
                    active.set(false);
                }
            }, ignored -> {
                overlap.set(active.get());
                terminated.countDown();
            });
            try {
                connection.connected().toCompletableFuture().get(5, TimeUnit.SECONDS);
                connection.request(Map.of("op", "stream"), ignored -> {});
                server.send(FakeNreplServer.reply(server.next("stream"), Map.of("out", "first")));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                connection.close();
                server.awaitDisconnected();
                assertFalse(terminated.await(100, TimeUnit.MILLISECONDS));
                release.release();
                connection.closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                assertTrue(terminated.await(1, TimeUnit.SECONDS));
                assertFalse(overlap.get());
            }
            finally {
                release.release();
                shutdown(connection);
            }
        }
    }

    @Test
    void interruptAndStdinRemainAvailableWhenOrdinaryRequestsSaturate() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            NreplConnection connection = NreplConnection.connect(server.endpoint(), new NreplJournal(), ignored -> {}, ignored -> {});
            List<NreplConnection.Request> pending = new ArrayList<>();
            try {
                connection.connected().toCompletableFuture().get(5, TimeUnit.SECONDS);
                boolean saturated = false;
                for (int i = 0; i < 256; ++i) {
                    NreplConnection.Request request = connection.request(Map.of("op", "work"), ignored -> {});
                    if (request.result().toCompletableFuture().isCompletedExceptionally()) {
                        saturated = true;
                        break;
                    }
                    pending.add(request);
                }
                assertTrue(saturated);
                for (String operation : List.of("stdin", "interrupt")) {
                    NreplConnection.Request control = connection.request(Map.of("op", operation, "session", "opaque-session"), ignored -> {});
                    server.send(FakeNreplServer.reply(server.next(operation), Map.of("status", List.of("done"))));
                    assertEquals(List.of("done"), control.result().toCompletableFuture().get(5, TimeUnit.SECONDS).get("status"));
                }
            }
            finally { shutdown(connection); }
            for (NreplConnection.Request request : pending)
                assertTrue(request.result().toCompletableFuture().isCompletedExceptionally());
        }
    }

    @Test
    void cleanupOwnsArbitraryClonedSessionsRatherThanTwoLanguageRoles() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            NreplConnection connection = NreplConnection.connect(server.endpoint(), new NreplJournal(), ignored -> {}, ignored -> {});
            try {
                connection.connected().toCompletableFuture().get(5, TimeUnit.SECONDS);
                for (String id : List.of("alpha", "beta", "gamma")) {
                    NreplConnection.Request clone = connection.request(Map.of("op", "clone"), ignored -> {});
                    server.send(FakeNreplServer.reply(server.next("clone"), Map.of("new-session", id, "status", List.of("done"))));
                    clone.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                }
            }
            finally { shutdown(connection); }
            assertEquals(Set.of("alpha", "beta", "gamma"), server.closedSessions());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void invalidOutgoingDataDoesNotAbortOtherRequestsOrOwnedSessions(boolean oversized) throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(false)) {
            NreplConnection connection = NreplConnection.connect(server.endpoint(), new NreplJournal(), ignored -> {}, ignored -> {});
            try {
                connection.connected().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NreplConnection.Request clone = connection.request(Map.of("op", "clone"), ignored -> {});
                server.send(FakeNreplServer.reply(server.next("clone"), Map.of("new-session", "kept-session", "status", List.of("done"))));
                clone.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NreplConnection.Request active = connection.request(Map.of("op", "active"), ignored -> {});
                Map<String, Object> activeWire = server.next("active");
                String invalid = oversized ? "x".repeat(32 * 1024 * 1024) : "\ud83d";
                NreplConnection.Request rejected = connection.request(Map.of("op", "write", "source", invalid), ignored -> {});
                assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> rejected.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertEquals(NreplConnection.State.CONNECTED, connection.state());
                server.send(FakeNreplServer.reply(activeWire, Map.of("status", List.of("done"))));
                assertEquals(List.of("done"), active.result().toCompletableFuture().get(5, TimeUnit.SECONDS).get("status"));
                NreplConnection.Request later = connection.request(Map.of("op", "later"), ignored -> {});
                server.send(FakeNreplServer.reply(server.next("later"), Map.of("status", List.of("done"))));
                later.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
            finally { shutdown(connection); }
            assertEquals(Set.of("kept-session"), server.closedSessions());
        }
    }
}
