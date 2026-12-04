/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The runtime's owned launches: one per project, replaced, restarted and stopped with its connection. */
class ClojureRuntimeLaunchTest {
    private static final Duration WAIT = Duration.ofSeconds(30);

    private static ClojureLaunchPlan relay(Path directory, Path source) throws Exception {
        Path portFile = directory.resolve(".nrepl-port");
        List<String> argv = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), FakeLaunchServer.class.getName(),
                "report-from", source.toString(), portFile.toString()));
        return new ClojureLaunchPlan("clj", argv, directory, portFile, EndpointSource.GENERIC, "Target: fake relay");
    }

    private static List<ProcessHandle> launchers(Path source) {
        return ProcessHandle.current().descendants()
                .filter(p -> p.info().arguments().map(a -> List.of(a).contains(source.toString())).orElse(false))
                .toList();
    }

    private static void awaitGone(List<ProcessHandle> processes) throws Exception {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (processes.stream().anyMatch(ProcessHandle::isAlive)) {
            assertTrue(System.nanoTime() < deadline, "owned process survived: " + processes);
            Thread.sleep(20);
        }
    }

    private static NreplSession connected(java.util.concurrent.CompletionStage<NreplSession> stage) throws Exception {
        return stage.toCompletableFuture().get(WAIT.toSeconds(), TimeUnit.SECONDS);
    }

    private static long running(String marker) {
        // Process listings need command lines; without them a wait for exit would pass vacuously.
        org.junit.jupiter.api.Assumptions.assumeTrue(ProcessHandle.current().info().commandLine().isPresent());
        return ProcessHandle.allProcesses().filter(p -> p.info().commandLine().orElse("").contains(marker)).count();
    }

    @Test
    void disconnectingAStartingLaunchStopsItsTree(@TempDir Path directory) throws Exception {
        String marker = directory.resolve("starting").toString();
        List<String> argv = List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), FakeLaunchServer.class.getName(), "spawn", "silent", marker);
        var plan = new ClojureLaunchPlan("clj", argv, directory, directory.resolve(".nrepl-port"), EndpointSource.GENERIC,
                "Target: never ready");
        try (var runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200)) {
            String key = ProjectDiscovery.key(directory);
            var stage = runtime.launch(plan, WAIT);
            long deadline = System.nanoTime() + WAIT.toNanos();
            while (running(marker) < 2) {
                assertTrue(System.nanoTime() < deadline, "the launcher and its child never started");
                Thread.sleep(20);
            }
            SwingUtilities.invokeAndWait(() -> runtime.disconnect(key));
            Throwable cancelled = assertThrows(Exception.class, () -> connected(stage));
            while (cancelled instanceof ExecutionException || cancelled instanceof java.util.concurrent.CompletionException)
                cancelled = cancelled.getCause();
            assertInstanceOf(java.util.concurrent.CancellationException.class, cancelled);
            while (running(marker) > 0) {
                assertTrue(System.nanoTime() < deadline, "a starting launch outlived its disconnect");
                Thread.sleep(20);
            }
            assertTrue(runtime.ownedPlan(key).isEmpty() && runtime.processConsole(key).isEmpty());
        }
    }

    @Test
    void aTimedOutOverrideReportsItsExactCommandAndStops(@TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("deps.edn"), "{}");
        String marker = directory.resolve("override").toString();
        String command = "'" + Path.of(System.getProperty("java.home"), "bin", "java") + "' -cp '"
                + System.getProperty("java.class.path") + "' " + FakeLaunchServer.class.getName() + " silent '" + marker + "'";
        var plan = ClojureLaunchPlan.discover(directory, key -> null, null, "clj", command).plan("command");
        try (var runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200)) {
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> connected(runtime.launch(plan, Duration.ofSeconds(2))));
            String message = failure.getCause().getMessage();
            assertTrue(message.startsWith("Server was not ready within 2 seconds"), message);
            assertTrue(message.contains("Command: " + command), message);
            String key = ProjectDiscovery.key(directory);
            long deadline = System.nanoTime() + WAIT.toNanos();
            while (running(marker) > 0 || runtime.ownedRunning(key)) {
                assertTrue(System.nanoTime() < deadline, "a timed-out launch outlived its failure");
                Thread.sleep(20);
            }
            assertSame(plan, runtime.ownedPlan(key).orElseThrow(), "cljRestart can retry the timed-out target");
        }
    }

    @Test
    void aServerThatNeverHandshakesIsStoppedWithItsChildren(@TempDir Path directory) throws Exception {
        Path portFile = directory.resolve(".nrepl-port");
        // The child answers "pong", not nREPL: the connection fails, and the launch with it.
        List<String> argv = List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), FakeLaunchServer.class.getName(), "spawn", "serve",
                portFile.toString(), "quiet", "silent");
        var plan = new ClojureLaunchPlan("clj", argv, directory, portFile, EndpointSource.GENERIC, "Target: not nREPL");
        try (var runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200)) {
            String key = ProjectDiscovery.key(directory);
            assertThrows(ExecutionException.class, () -> connected(runtime.launch(plan, WAIT)));
            long deadline = System.nanoTime() + WAIT.toNanos();
            while (runtime.ownedRunning(key) || running(portFile.toString()) > 0) {
                assertTrue(System.nanoTime() < deadline, "a spawned server outlived its failed launch");
                Thread.sleep(20);
            }
            assertSame(plan, runtime.ownedPlan(key).orElseThrow(), "cljRestart can try the same target again");
        }
    }

    @Test
    void launchOwnsTheServerUntilDisconnect(@TempDir Path directory) throws Exception {
        Path source = directory.resolve("port-source");
        try (var server = new FakeNreplServer(); var runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200)) {
            Files.writeString(source, Integer.toString(server.endpoint().port()));
            ClojureLaunchPlan plan = relay(directory, source);
            String key = ProjectDiscovery.key(directory);
            NreplSession session = connected(runtime.launch(plan, WAIT));
            assertTrue(runtime.isCurrent(key, session));
            assertEquals(server.endpoint().port(), session.endpoint().port());
            assertSame(plan, runtime.ownedPlan(key).orElseThrow());
            assertTrue(runtime.processConsole(key).isPresent(), "cljShowProcess has the launcher's console");
            List<ProcessHandle> owned = launchers(source);
            assertEquals(1, owned.size(), "one launcher per project");
            SwingUtilities.invokeAndWait(() -> runtime.disconnect(key));
            awaitGone(owned);
            assertTrue(runtime.ownedPlan(key).isEmpty());
            assertFalse(runtime.isConnected(key));
            // Removal ends the background close, just after the processes exit.
            long deadline = System.nanoTime() + WAIT.toNanos();
            while (Files.exists(plan.portFile()) && System.nanoTime() < deadline)
                Thread.sleep(20);
            assertFalse(Files.exists(plan.portFile()), "the launch's own port file is removed");
        }
    }

    @Test
    void restartReplacesTheProcessAndTheConnection(@TempDir Path directory) throws Exception {
        Path source = directory.resolve("port-source");
        try (var first = new FakeNreplServer(); var second = new FakeNreplServer();
                var runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200)) {
            Files.writeString(source, Integer.toString(first.endpoint().port()));
            ClojureLaunchPlan plan = relay(directory, source);
            String key = ProjectDiscovery.key(directory);
            NreplSession old = connected(runtime.launch(plan, WAIT));
            List<ProcessHandle> before = launchers(source);
            Files.writeString(source, Integer.toString(second.endpoint().port()));
            var restarting = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletionStage<NreplSession>>();
            SwingUtilities.invokeAndWait(() -> restarting.set(runtime.launch(runtime.ownedPlan(key).orElseThrow(), WAIT)));
            NreplSession fresh = connected(restarting.get());
            awaitGone(before);
            assertNotSame(old, fresh);
            assertEquals(second.endpoint().port(), fresh.endpoint().port(), "a new generation on the new server");
            assertEquals(NreplSession.State.CLOSED, old.state());
            assertTrue(runtime.isCurrent(key, fresh));
            assertEquals(1, launchers(source).size());
        }
    }

    @Test
    void connectingElsewhereStopsTheOwnedProcessAndAttachedRuntimesAreNotOwned(@TempDir Path directory)
            throws Exception {
        Path source = directory.resolve("port-source");
        try (var owned = new FakeNreplServer(); var attached = new FakeNreplServer();
                var runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200)) {
            Files.writeString(source, Integer.toString(owned.endpoint().port()));
            String key = ProjectDiscovery.key(directory);
            connected(runtime.launch(relay(directory, source), WAIT));
            List<ProcessHandle> processes = launchers(source);
            SwingUtilities.invokeAndWait(() -> runtime.connect(key, attached.endpoint()));
            awaitGone(processes);
            assertTrue(runtime.ownedPlan(key).isEmpty(), "an attached server is never restarted or stopped");
            runtime.session(key).orElseThrow().ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            SwingUtilities.invokeAndWait(() -> runtime.disconnect(key));
        }
    }

    @Test
    void aFailedLaunchKeepsItsOutputAndReportsWhy(@TempDir Path directory) throws Exception {
        try (var runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200)) {
            List<String> argv = List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path"), FakeLaunchServer.class.getName(), "fail");
            var plan = new ClojureLaunchPlan("clj", argv, directory, directory.resolve(".nrepl-port"),
                    EndpointSource.GENERIC, "Target: failing launcher");
            ExecutionException failure = assertThrows(ExecutionException.class, () -> connected(runtime.launch(plan, WAIT)));
            String message = failure.getCause().getMessage();
            assertTrue(message.contains("Target: failing launcher") && message.contains("status 3")
                    && message.contains("boom: no such alias"), message);
            assertTrue(runtime.processConsole(ProjectDiscovery.key(directory)).isPresent());
        }
    }
}
