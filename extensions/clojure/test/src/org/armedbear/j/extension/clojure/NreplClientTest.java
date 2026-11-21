/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

public class NreplClientTest {
    private static NreplClient.Handle ready(NreplClient client, String key, FakeNreplServer server) throws Exception {
        NreplClient.Handle handle = client.connect(key, server.endpoint(), ignored -> {});
        handle.session().ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
        return handle;
    }

    @Test
    void connectSettlesReadyAndTracksByProjectKey() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(); NreplClient client = new NreplClient()) {
            NreplClient.Handle handle = ready(client, "proj-a", server);
            assertEquals("proj-a", handle.projectKey());
            assertEquals(server.endpoint(), handle.endpoint());
            assertSame(handle, client.session("proj-a").orElseThrow());
            assertTrue(client.isConnected("proj-a"));
            assertFalse(client.isConnected("proj-b"));
        }
    }

    @Test
    void connectingSameKeyReplacesAndClosesThePreviousConnection() throws Exception {
        try (FakeNreplServer first = new FakeNreplServer();
             FakeNreplServer second = new FakeNreplServer();
             NreplClient client = new NreplClient()) {
            NreplClient.Handle old = ready(client, "proj", first);
            NreplClient.Handle fresh = ready(client, "proj", second);
            assertNotSame(old, fresh);
            assertSame(fresh, client.session("proj").orElseThrow());
            old.session().closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(NreplSession.State.CLOSED, old.session().state());
            assertEquals(NreplSession.State.READY, fresh.session().state());
        }
    }

    @Test
    void disconnectClosesAndRemovesOnlyThatProject() throws Exception {
        try (FakeNreplServer a = new FakeNreplServer();
             FakeNreplServer b = new FakeNreplServer();
             NreplClient client = new NreplClient()) {
            NreplClient.Handle first = ready(client, "a", a);
            NreplClient.Handle second = ready(client, "b", b);
            client.disconnect("a");
            first.session().closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(NreplSession.State.CLOSED, first.session().state());
            assertFalse(client.session("a").isPresent());
            assertTrue(client.isConnected("b"));
            assertSame(second, client.session("b").orElseThrow());
        }
    }

    @Test
    void disconnectUnknownKeyIsHarmless() throws Exception {
        try (NreplClient client = new NreplClient()) {
            client.disconnect("never-connected");
            assertFalse(client.session("never-connected").isPresent());
        }
    }

    @Test
    void closeClosesEveryConnection() throws Exception {
        NreplClient.Handle first;
        NreplClient.Handle second;
        try (FakeNreplServer a = new FakeNreplServer();
             FakeNreplServer b = new FakeNreplServer();
             NreplClient client = new NreplClient()) {
            first = ready(client, "a", a);
            second = ready(client, "b", b);
            client.close();
            first.session().closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
            second.session().closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(NreplSession.State.CLOSED, first.session().state());
            assertEquals(NreplSession.State.CLOSED, second.session().state());
            assertFalse(client.session("a").isPresent());
            assertFalse(client.session("b").isPresent());
        }
    }

    @Test
    void concurrentConnectDisconnectCloseNeverLeaksOrReturnsWrongHandle() throws Throwable {
        try (FakeNreplServer server = new FakeNreplServer(); NreplClient client = new NreplClient()) {
            java.util.List<NreplClient.Handle> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
            java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicInteger afterCloseRejections = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
            // Worker failures are recorded, not just thrown: a dead worker thread
            // would otherwise satisfy the isAlive() check below.
            Runnable churn = () -> {
                try {
                    while (!stop.get()) {
                        NreplClient.Handle h = client.connect("k", server.endpoint(), ignored -> {});
                        if (h == null || !"k".equals(h.projectKey()))
                            throw new AssertionError("bad handle: " + h);
                        seen.add(h);
                        Thread.sleep(2);
                    }
                    // One guaranteed post-close attempt so the rejection path runs.
                    try {
                        client.connect("k", server.endpoint(), ignored -> {});
                    }
                    catch (IllegalStateException closed) {
                        afterCloseRejections.incrementAndGet();
                    }
                }
                catch (IllegalStateException closed) {
                    afterCloseRejections.incrementAndGet();
                }
                catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            };
            // Only this thread disconnects, so live handles are still in the map
            // when close() runs: a put-after-clear would leak one that never
            // reaches CLOSED, which the loop below catches.
            Runnable churnAndDisconnect = () -> {
                try {
                    while (!stop.get()) {
                        NreplClient.Handle h = client.connect("k", server.endpoint(), ignored -> {});
                        if (h == null || !"k".equals(h.projectKey()))
                            throw new AssertionError("bad handle: " + h);
                        seen.add(h);
                        client.disconnect("k");
                        Thread.sleep(2);
                    }
                }
                catch (IllegalStateException closed) {
                    afterCloseRejections.incrementAndGet();
                }
                catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            };
            Thread a = new Thread(churnAndDisconnect);
            Thread b = new Thread(churn);
            a.start();
            b.start();
            Thread.sleep(300);
            client.close();
            stop.set(true);
            a.join(5000);
            b.join(5000);
            if (failure.get() != null)
                throw failure.get();
            assertFalse(a.isAlive() || b.isAlive(), "churn threads stopped");
            // Every handle ever handed out must reach CLOSED: no session leaks.
            for (NreplClient.Handle h : seen) {
                try {
                    h.session().closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                }
                catch (Exception timeout) {
                    throw new AssertionError("handle never closed: " + h.projectKey(), timeout);
                }
            }
            assertFalse(client.session("k").isPresent(), "no connection survives close");
            assertTrue(afterCloseRejections.get() > 0, "connect-after-close ran under contention");
        }
    }

    @Test
    void connectAfterCloseIsRejected() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer(); NreplClient client = new NreplClient()) {
            client.close();
            assertThrows(IllegalStateException.class, () -> client.connect("a", server.endpoint(), ignored -> {}));
        }
    }
}
