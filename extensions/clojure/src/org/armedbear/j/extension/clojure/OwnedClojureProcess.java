/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An nREPL server process the editor launched and owns, with every
 * descendant it starts. Both pipes are drained from launch to EOF in fixed
 * chunks, decoder state kept across reads, each chunk handed on at once, so
 * a flooding server never blocks on a full pipe and never accumulates.
 * Readiness is a port file written after launch or the launcher's own
 * announcement, both made only once the server listens; a port file left
 * over from an earlier run is never trusted. {@link #close} stops the whole tree,
 * gracefully first, then forcibly, and removes only a port file this launch
 * wrote.
 */
final class OwnedClojureProcess implements AutoCloseable {
    static final int READ_CHUNK = 4096;
    private static final int TAIL_LIMIT = 8192;
    private static final int LINE_LIMIT = 1024;
    private static final long POLL_MILLIS = 50;
    private static final Duration GRACE = Duration.ofSeconds(3);
    private static final Duration FORCE = Duration.ofSeconds(5);
    private static final Pattern ANNOUNCEMENT = Pattern.compile("(?i)nrepl server (?:started|running) on port (\\d+)"
            + "|nrepl server (?:started|running) at [^\\s:]*:(\\d+)|started nrepl server at [^\\s:]*:(\\d+)");

    private final Process process;
    private final Path portFile;
    private final PortFileState before;
    private final Consumer<String> output;
    private final CompletableFuture<NreplConnection.Endpoint> ready = new CompletableFuture<>();
    private final CompletableFuture<Integer> exited = new CompletableFuture<>();
    // Every process seen in the tree, kept after the launcher exits or a child is reparented.
    private final Map<Long, ProcessHandle> tree = new LinkedHashMap<>();
    private final ArrayDeque<String> tail = new ArrayDeque<>();
    private int tailLength;
    private final List<Thread> readers = new ArrayList<>();
    private volatile Integer announced;
    private volatile boolean closing;
    private boolean closed;
    // The launcher leads its own process group (see SETSID): every process it
    // starts, even one reparented after a wrapper exits, is signalled with it.
    private final boolean group;

    private record PortFileState(boolean exists, FileTime modified, String content) {
        static PortFileState of(Path file) {
            if (file == null || !Files.isRegularFile(file))
                return new PortFileState(false, null, null);
            try {
                return new PortFileState(true, Files.getLastModifiedTime(file), Files.readString(file).strip());
            } catch (IOException unreadable) {
                return new PortFileState(true, null, null);
            }
        }
    }

    private OwnedClojureProcess(Process process, Path portFile, PortFileState before, Consumer<String> output,
            boolean group) {
        this.process = process;
        this.portFile = portFile;
        this.before = before;
        this.output = output;
        this.group = group;
    }

    /**
     * Starts {@code argv} in {@code directory} with stdin closed. {@code portFile}
     * is where the launcher writes its port, or null to rely on its announcement.
     * Never call on the EDT: process creation can block.
     */
    static OwnedClojureProcess start(List<String> argv, Path directory, Path portFile, Duration timeout,
            Consumer<String> output) throws IOException {
        Objects.requireNonNull(output);
        if (argv.isEmpty())
            throw new IOException("Empty launch command");
        PortFileState before = PortFileState.of(portFile);
        // A new session makes the launcher a process group leader, so the whole
        // tree -- children that outlive an intermediate wrapper included -- can be
        // signalled as one group, as a terminal would.
        boolean grouped = ownsProcessGroups();
        List<String> command = grouped ? prepend(SETSID, argv) : argv;
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile())
                .redirectInput(ProcessBuilder.Redirect.from(nullDevice()));
        OwnedClojureProcess owned = new OwnedClojureProcess(builder.start(), portFile, before, output, grouped);
        owned.begin(timeout);
        return owned;
    }

    private static List<String> prepend(String first, List<String> rest) {
        List<String> all = new ArrayList<>(rest.size() + 1);
        all.add(first);
        all.addAll(rest);
        return all;
    }

    /** util-linux setsid, which execs in place when the caller is not a group leader, as a JVM child never is. */
    private static final String SETSID = findSetsid();

    private static String findSetsid() {
        if (!System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("linux"))
            return null;
        for (String candidate : List.of("/usr/bin/setsid", "/bin/setsid"))
            if (Files.isExecutable(Path.of(candidate)))
                return candidate;
        for (String dir : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator))
            if (!dir.isEmpty() && Files.isExecutable(Path.of(dir, "setsid")))
                return Path.of(dir, "setsid").toString();
        return null;
    }

    private static java.io.File nullDevice() {
        return new java.io.File(System.getProperty("os.name").startsWith("Windows") ? "NUL" : "/dev/null");
    }

    private void begin(Duration timeout) {
        synchronized (tree) {
            tree.put(process.pid(), process.toHandle());
        }
        Charset charset = Charset.defaultCharset();
        readers.add(drain(process.getInputStream(), charset, ""));
        readers.add(drain(process.getErrorStream(), charset, "[stderr] "));
        process.onExit().thenAccept(p -> exited.complete(p.exitValue()));
        Thread.ofVirtual().name("clojure-launch-watch-" + process.pid()).start(() -> watch(timeout));
    }

    long pid() { return process.pid(); }

    CompletionStage<NreplConnection.Endpoint> ready() { return ready.minimalCompletionStage(); }

    /** The launcher's exit code once it exits, however it exits. */
    CompletionStage<Integer> exited() { return exited.minimalCompletionStage(); }

    /** Snapshot of the tracked tree, launcher first. */
    List<ProcessHandle> tree() {
        synchronized (tree) {
            track();
            return List.copyOf(tree.values());
        }
    }

    private void track() {
        synchronized (tree) {
            for (ProcessHandle handle : List.copyOf(tree.values()))
                if (handle.isAlive())
                    handle.descendants().forEach(child -> tree.putIfAbsent(child.pid(), child));
        }
    }

    private void watch(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            while (!ready.isDone() && !closing) {
                track();
                Integer port = announced != null ? announced : freshPort();
                if (port != null) {
                    ready.complete(new NreplConnection.Endpoint("127.0.0.1", port));
                    break;
                }
                if (!process.isAlive()) {
                    // Let the readers deliver what the launcher said last.
                    joinReaders(Duration.ofMillis(500));
                    int code = process.exitValue();
                    fail(code == 0 && (hasLiveDescendants() || groupAlive())
                            ? "Launcher exited before its server was ready and left processes behind; "
                                    + "detaching launchers are not supported"
                            : "Launcher exited with status " + code + " before its server was ready");
                    return;
                }
                if (System.nanoTime() - deadline > 0) {
                    fail("Server was not ready within " + timeout.toSeconds() + " seconds");
                    return;
                }
                Thread.sleep(POLL_MILLIS);
            }
            // Keep tracking while running, so children reparented later stay owned.
            while (!closing && process.isAlive()) {
                track();
                Thread.sleep(250);
            }
            track();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            fail(failure.toString());
        }
    }

    private boolean hasLiveDescendants() {
        synchronized (tree) {
            return tree.values().stream().anyMatch(h -> h.pid() != process.pid() && h.isAlive());
        }
    }

    private void fail(String reason) {
        ready.completeExceptionally(new IOException(reason + tailText()));
    }

    private String tailText() {
        synchronized (tail) {
            if (tail.isEmpty())
                return "";
            StringBuilder text = new StringBuilder("\n--- launcher output ---\n");
            tail.forEach(text::append);
            return text.toString();
        }
    }

    /** The port in the port file, if this launch wrote it: absent before, or changed since. */
    private Integer freshPort() {
        if (portFile == null)
            return null;
        PortFileState now = PortFileState.of(portFile);
        if (!now.exists() || now.content() == null)
            return null;
        if (before.exists() && Objects.equals(before.modified(), now.modified())
                && Objects.equals(before.content(), now.content()))
            return null;
        return port(now.content()).orElse(null);
    }

    static Optional<Integer> port(String text) {
        try {
            int port = Integer.parseInt(text.strip());
            return port >= 1 && port <= 65535 ? Optional.of(port) : Optional.empty();
        } catch (NumberFormatException malformed) {
            return Optional.empty();
        }
    }

    /** The port a launcher announces on one output line: nREPL, Leiningen, shadow-cljs and Babashka spellings. */
    static Optional<Integer> announcedPort(String line) {
        Matcher m = ANNOUNCEMENT.matcher(line);
        if (!m.find())
            return Optional.empty();
        for (int group = 1; group <= m.groupCount(); group++)
            if (m.group(group) != null)
                return port(m.group(group));
        return Optional.empty();
    }

    private static boolean accepting(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 200);
            return true;
        } catch (IOException refused) {
            return false;
        }
    }

    private Thread drain(InputStream stream, Charset charset, String label) {
        return Thread.ofPlatform().daemon().name("clojure-launch-" + (label.isEmpty() ? "stdout" : "stderr") + "-"
                + process.pid()).start(() -> {
            char[] chunk = new char[READ_CHUNK];
            StringBuilder line = new StringBuilder();
            boolean lineStart = true;
            boolean delivering = true;
            try (Reader reader = new InputStreamReader(stream, charset)) {
                for (int n; (n = reader.read(chunk)) >= 0;) {
                    if (n == 0)
                        continue;
                    String text = new String(chunk, 0, n);
                    StringBuilder labeled = label.isEmpty() ? null : new StringBuilder(n + 16);
                    for (int i = 0; i < n; i++) {
                        char c = chunk[i];
                        if (labeled != null) {
                            if (lineStart)
                                labeled.append(label);
                            labeled.append(c);
                        }
                        lineStart = c == '\n';
                        if (c == '\n') {
                            announce(line);
                            line.setLength(0);
                        } else if (line.length() < LINE_LIMIT) {
                            line.append(c);
                        }
                    }
                    String delivered = labeled == null ? text : labeled.toString();
                    remember(delivered);
                    // A failing sink must never stop the drain: the pipe would fill
                    // and block the server. Its output is only kept for the tail then.
                    if (delivering) {
                        try {
                            output.accept(delivered);
                        } catch (RuntimeException sinkFailure) {
                            delivering = false;
                        }
                    }
                }
                announce(line);
            } catch (IOException closedDuringShutdown) {
                // The stream closes when the tree is stopped.
            }
        });
    }

    private void announce(CharSequence line) {
        if (announced == null && !line.isEmpty())
            announcedPort(line.toString()).ifPresent(port -> announced = port);
    }

    private void remember(String text) {
        synchronized (tail) {
            tail.addLast(text);
            tailLength += text.length();
            while (tailLength > TAIL_LIMIT && tail.size() > 1)
                tailLength -= tail.removeFirst().length();
        }
    }

    /**
     * Stops the tree: a graceful request to every tracked process, then a
     * forcible one after a grace period, each bounded. Readers are then
     * joined and a port file this launch wrote is removed. Safe to call
     * repeatedly and concurrently; blocks for at most several seconds.
     */
    @Override
    public void close() {
        synchronized (this) {
            if (closed)
                return;
            closed = true;
        }
        closing = true;
        ready.completeExceptionally(new IOException("Launch was stopped"));
        List<ProcessHandle> all = tree();
        // Children first, so a launcher cannot respawn them while it is told to stop.
        List<ProcessHandle> order = new ArrayList<>(all);
        java.util.Collections.reverse(order);
        order.forEach(ProcessHandle::destroy);
        signalGroup("TERM");
        if (!stopped(all, GRACE)) {
            for (ProcessHandle handle : tree())
                if (handle.isAlive())
                    handle.destroyForcibly();
            signalGroup("KILL");
            stopped(tree(), FORCE);
        }
        joinReaders(FORCE);
        closeQuietly(process.getInputStream());
        closeQuietly(process.getErrorStream());
        if (ready.isDone() && !ready.isCompletedExceptionally() && accepting(ready.join().port()))
            output.accept("[launch] port " + ready.join().port() + " still accepts connections after shutdown\n");
        removeOwnPortFile();
    }

    /** Whether every tracked process and the whole process group ended within {@code limit}. */
    private boolean stopped(List<ProcessHandle> handles, Duration limit) {
        long deadline = System.nanoTime() + limit.toNanos();
        if (!await(handles, limit))
            return false;
        try {
            while (groupAlive()) {
                if (System.nanoTime() - deadline > 0)
                    return false;
                Thread.sleep(POLL_MILLIS);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
        return true;
    }

    /**
     * Whether any process is left in the launcher's group. Once empty it is
     * never signalled again: its id could then be reused by an unrelated
     * session, so only a group still held by one of ours is ever signalled.
     */
    private boolean groupAlive() {
        if (!group || groupGone)
            return false;
        boolean alive = kill("0");
        if (!alive)
            groupGone = true;
        return alive;
    }

    private volatile boolean groupGone;

    /** Signals the launcher's process group while it still has members. */
    private void signalGroup(String signal) {
        if (groupAlive())
            kill(signal);
    }

    /** kill(1) on the launcher's process group; true when some member received the signal. */
    private boolean kill(String signal) {
        if (!group)
            return false;
        try {
            Process kill = new ProcessBuilder(KILL, "-" + signal, "--", "-" + process.pid())
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            return kill.waitFor(2, TimeUnit.SECONDS) && kill.exitValue() == 0;
        } catch (IOException failure) {
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static final String KILL = List.of("/usr/bin/kill", "/bin/kill").stream()
            .filter(path -> Files.isExecutable(Path.of(path))).findFirst().orElse(null);

    /**
     * Whether a launch owns its whole process group, children a wrapper
     * leaves behind included. Elsewhere only the descendants seen while the
     * launcher runs are owned.
     */
    static boolean ownsProcessGroups() {
        return SETSID != null && KILL != null;
    }

    private static boolean await(List<ProcessHandle> handles, Duration limit) {
        long deadline = System.nanoTime() + limit.toNanos();
        for (ProcessHandle handle : handles) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0)
                break;
            try {
                handle.onExit().get(remaining, TimeUnit.NANOSECONDS);
            } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException late) {
                break;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return handles.stream().noneMatch(ProcessHandle::isAlive);
    }

    private void joinReaders(Duration limit) {
        long deadline = System.nanoTime() + limit.toNanos();
        for (Thread reader : readers) {
            long remaining = Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
            try {
                reader.join(remaining);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void removeOwnPortFile() {
        Integer port = freshPort();
        if (port == null)
            return;
        NreplConnection.Endpoint endpoint = ready.isCompletedExceptionally() ? null : ready.join();
        if (endpoint == null || endpoint.port() == port) {
            try {
                Files.deleteIfExists(portFile);
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
        }
    }
}
