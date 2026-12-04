/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OwnedClojureProcessTest {
    private static final Duration READY = Duration.ofSeconds(30);

    private static List<String> launcher(String... args) {
        List<String> argv = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), FakeLaunchServer.class.getName()));
        argv.addAll(List.of(args));
        return argv;
    }

    private static NreplConnection.Endpoint ready(OwnedClojureProcess process) throws Exception {
        return process.ready().toCompletableFuture().get(READY.toSeconds(), TimeUnit.SECONDS);
    }

    private static String pong(int port) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 2000);
            socket.setSoTimeout(5000);
            InputStream in = socket.getInputStream();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static boolean refused(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 500);
            return false;
        } catch (IOException expected) {
            return true;
        }
    }

    private static void assertStopped(List<ProcessHandle> tree) {
        for (ProcessHandle handle : tree)
            assertFalse(handle.isAlive(), "process " + handle.pid() + " survived close");
    }

    @Test
    void floodingServerStaysResponsiveAndIsDrainedInBoundedChunks(@TempDir Path directory) throws Exception {
        Path portFile = directory.resolve(".nrepl-port");
        AtomicLong total = new AtomicLong();
        AtomicInteger largest = new AtomicInteger();
        // The console's own queue, with its EDT drain held back as a lagging EDT would.
        List<Runnable> held = new java.util.concurrent.CopyOnWriteArrayList<>();
        List<Long> dropped = new ArrayList<>();
        List<Integer> batches = new ArrayList<>();
        AtomicLong batchChars = new AtomicLong();
        var queue = new BoundedCoalescer<String>(held::add, 100, 400_000, String::length, chunk -> true,
                (lost, batch) -> {
                    dropped.add(lost);
                    batches.add(batch.size());
                    batchChars.set(batch.stream().mapToLong(String::length).sum());
                });
        OwnedClojureProcess process = OwnedClojureProcess.start(launcher("serve", portFile.toString(), "flood", "quiet"),
                directory, portFile, READY, chunk -> {
                    total.addAndGet(chunk.length());
                    largest.accumulateAndGet(chunk.replace("[stderr] ", "").length(), Math::max);
                    queue.accept(chunk);
                });
        List<ProcessHandle> tree;
        int port;
        try {
            port = ready(process).port();
            // Far beyond any pipe's capacity, while the server keeps answering. A drain that
            // slept per chunk, or waited for a quiet pipe, could not move 32 MB this fast.
            long start = System.nanoTime();
            long until = start + TimeUnit.SECONDS.toNanos(20);
            while (total.get() < 32L * 1024 * 1024 && System.nanoTime() < until)
                assertEquals("pong", pong(port));
            long elapsed = System.nanoTime() - start;
            assertTrue(total.get() >= 32L * 1024 * 1024, "drained only " + total.get() + " chars");
            assertTrue(elapsed < TimeUnit.SECONDS.toNanos(10), "throttled drain: " + elapsed / 1_000_000 + " ms");
            assertEquals("pong", pong(port));
            assertTrue(largest.get() <= OwnedClojureProcess.READ_CHUNK, "read batch of " + largest.get());
            tree = process.tree();
        } finally {
            process.close();
        }
        assertEquals(1, held.size(), "one scheduled drain, however many chunks");
        held.get(0).run();
        assertTrue(batches.get(0) <= 100 && batchChars.get() <= 400_000 + OwnedClojureProcess.READ_CHUNK * 2,
                "the queue stayed bounded: " + batches + " items, " + batchChars + " chars");
        assertTrue(dropped.get(0) > 0, "older chunks were dropped rather than queued");
        assertStopped(tree);
        assertTrue(refused(port), "the owned port is released");
        assertFalse(Files.exists(portFile), "the port file this launch wrote is removed");
    }

    @Test
    void childServerIsOwnedAndStoppedWithItsLauncher(@TempDir Path directory) throws Exception {
        Path portFile = directory.resolve(".nrepl-port");
        StringBuilder output = new StringBuilder();
        OwnedClojureProcess process = OwnedClojureProcess.start(launcher("spawn", "serve", portFile.toString(), "quiet", "silent"),
                directory, portFile, READY, chunk -> {
                    synchronized (output) {
                        output.append(chunk);
                    }
                });
        List<ProcessHandle> tree;
        int port;
        try {
            port = ready(process).port();
            assertEquals("pong", pong(port));
            tree = process.tree();
            assertTrue(tree.size() >= 2, "launcher and its child server are tracked: " + tree);
        } finally {
            process.close();
        }
        assertStopped(tree);
        assertTrue(refused(port));
        synchronized (output) {
            assertTrue(output.toString().contains("[stderr] child="), output.toString());
        }
    }

    @Test
    void aServerOrphanedByItsWrapperIsStillStopped(@TempDir Path directory) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(OwnedClojureProcess.ownsProcessGroups() && Files.isExecutable(Path.of("/bin/sh")),
                "a wrapper's orphans are owned only through process groups");
        Path portFile = directory.resolve(".nrepl-port");
        int port;
        try (OwnedClojureProcess process = OwnedClojureProcess.start(launcher("orphan", portFile.toString()), directory,
                portFile, READY, chunk -> {})) {
            port = ready(process).port();
            assertEquals("pong", pong(port));
            assertTrue(process.tree().stream().noneMatch(h -> commandLine(h).contains(" serve ")),
                    "precondition: the server is not a visible descendant");
        }
        assertTrue(refused(port), "the orphaned server was stopped with its process group");
        assertTrue(ProcessHandle.allProcesses().noneMatch(h -> commandLine(h).contains(portFile.toString())));
    }

    @Test
    void aFailingSinkNeverStopsTheDrain(@TempDir Path directory) throws Exception {
        Path portFile = directory.resolve(".nrepl-port");
        try (OwnedClojureProcess process = OwnedClojureProcess.start(launcher("serve", portFile.toString(), "flood", "quiet"),
                directory, portFile, READY, chunk -> {
                    throw new IllegalStateException("console retired");
                })) {
            int port = ready(process).port();
            // Well past the time a blocked writer would fill both pipes.
            for (int i = 0; i < 50; i++)
                assertEquals("pong", pong(port));
            Thread.sleep(500);
            assertEquals("pong", pong(port));
        }
    }

    private static String commandLine(ProcessHandle handle) {
        return handle.info().commandLine().orElse("");
    }

    @Test
    void anAnnouncementWorksWithoutAPortFile(@TempDir Path directory) throws Exception {
        try (OwnedClojureProcess process = OwnedClojureProcess.start(launcher("serve", "-", "quiet", "announce"),
                directory, null, READY, chunk -> {})) {
            assertEquals("pong", pong(ready(process).port()));
        }
    }

    @Test
    void aStalePortFileIsNeverTrusted(@TempDir Path directory) throws Exception {
        Path portFile = directory.resolve(".nrepl-port");
        try (ServerSocket other = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            // A live listener on the stale port: only freshness can tell it apart.
            Files.writeString(portFile, Integer.toString(other.getLocalPort()));
            OwnedClojureProcess process = OwnedClojureProcess.start(launcher("silent"), directory, portFile,
                    Duration.ofMillis(1500), chunk -> {});
            try {
                ExecutionException failure = assertThrows(ExecutionException.class, () -> ready(process));
                assertTrue(failure.getCause().getMessage().contains("not ready"), failure.getCause().getMessage());
            } finally {
                process.close();
            }
            assertEquals(Integer.toString(other.getLocalPort()), Files.readString(portFile),
                    "a port file this launch did not write is left alone");
        }
    }

    @Test
    void aFailedLaunchReportsItsStatusAndOutput(@TempDir Path directory) throws Exception {
        try (OwnedClojureProcess process = OwnedClojureProcess.start(launcher("fail"), directory,
                directory.resolve(".nrepl-port"), READY, chunk -> {})) {
            ExecutionException failure = assertThrows(ExecutionException.class, () -> ready(process));
            String message = failure.getCause().getMessage();
            assertTrue(message.contains("status 3") && message.contains("boom: no such alias"), message);
        }
    }

    @Test
    void launcherAnnouncementsAreRecognized() {
        assertEquals(Optional.of(41237), OwnedClojureProcess.announcedPort(
                "nREPL server started on port 41237 on host 127.0.0.1 - nrepl://127.0.0.1:41237"));
        assertEquals(Optional.of(9000), OwnedClojureProcess.announcedPort("shadow-cljs - nREPL server started on port 9000"));
        assertEquals(Optional.of(1667), OwnedClojureProcess.announcedPort("Started nREPL server at localhost:1667"));
        assertEquals(Optional.empty(), OwnedClojureProcess.announcedPort("Started server on port 80"));
        assertEquals(Optional.empty(), OwnedClojureProcess.announcedPort("nREPL server started on port 70000"));
    }
}
