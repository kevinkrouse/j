/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * Owns one project's nREPL connection together with its two bounded consoles.
 * Session events route to the output console on the protocol thread and are
 * coalesced onto the EDT; the messages console is fed by draining the journal's
 * trace and diagnostics, so tracing never blocks the reader.
 */
public final class ClojureRuntime implements AutoCloseable {
    static final int DEFAULT_LINE_CAP = 5000;
    private static final long PUMP_INTERVAL_MILLIS = 250;
    private static final long CLOSE_DEADLINE_MILLIS = 1000;

    private static final class Connection {
        final NreplClient.Handle handle;
        final NreplJournal journal;
        final ClojureConsole output;
        final ClojureConsole messages;
        final ClojureReplBuffer repl;
        volatile long messagesCursor;

        Connection(NreplClient.Handle handle, NreplJournal journal, ClojureConsole output, ClojureConsole messages,
                ClojureReplBuffer repl) {
            this.handle = handle;
            this.journal = journal;
            this.output = output;
            this.messages = messages;
            this.repl = repl;
        }
    }

    private final NreplClient client = new NreplClient();
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    private final Consumer<Runnable> consoleScheduler;
    private final int lineCap;
    private volatile ScheduledExecutorService pump;

    public ClojureRuntime() {
        this(SwingUtilities::invokeLater, DEFAULT_LINE_CAP);
    }

    ClojureRuntime(Consumer<Runnable> consoleScheduler, int lineCap) {
        this.consoleScheduler = consoleScheduler;
        this.lineCap = lineCap;
    }

    /** Connects {@code projectKey}, replacing any existing connection and its consoles. */
    public NreplClient.Handle connect(String projectKey, NreplConnection.Endpoint endpoint) {
        NreplJournal journal = new NreplJournal();
        ClojureConsole output = new ClojureConsole("Clojure Output [" + projectKey + "]", lineCap, consoleScheduler);
        ClojureConsole messages = new ClojureConsole("Clojure Messages [" + projectKey + "]", lineCap, consoleScheduler);
        ClojureReplBuffer repl = new ClojureReplBuffer(projectKey);
        output.setProjectKey(projectKey);
        messages.setProjectKey(projectKey);
        NreplClient.Handle handle = client.connect(projectKey, endpoint, journal,
                event -> {
                    route(output, event);
                    routeRepl(repl, event);
                });
        // Once the user session is ready, open the live input so the REPL is
        // usable without waiting for a first evaluation's DONE.
        handle.session().ready().whenComplete((s, failure) -> {
            if (failure == null)
                consoleScheduler.accept(() -> {
                    if (!repl.hasLiveInput() && !repl.isEvaluating())
                        repl.showPrompt("user");
                });
        });
        Connection previous = connections.put(projectKey, new Connection(handle, journal, output, messages, repl));
        if (previous != null)
            kill(previous);
        return handle;
    }

    /**
     * Route a session event to the interactive REPL buffer on the EDT. The
     * buffer owns its eval activity and input-wait state: output appends as
     * transcript above the live input, {@code need-input} switches the input
     * area to raw stdin, and {@code done} clears the evaluating state and
     * shows the next prompt. Tooling-session traffic never reaches the REPL.
     */
    private void routeRepl(ClojureReplBuffer repl, NreplSession.Event event) {
        if (event.role() == NreplSession.Role.TOOLING)
            return;
        consoleScheduler.accept(() -> repl.handleEvent(event));
    }

    /** Whether {@code handle} is still the live connection for {@code projectKey}. */
    public boolean isCurrent(String projectKey, NreplClient.Handle handle) {
        Connection connection = connections.get(projectKey);
        return connection != null && connection.handle == handle;
    }

    public Optional<ClojureConsole> outputConsole(String projectKey) {
        return Optional.ofNullable(connections.get(projectKey)).map(c -> c.output);
    }

    public Optional<ClojureConsole> messagesConsole(String projectKey) {
        return Optional.ofNullable(connections.get(projectKey)).map(c -> c.messages);
    }

    /** The interactive REPL buffer for {@code projectKey}, if connected. */
    public Optional<ClojureReplBuffer> replConsole(String projectKey) {
        return Optional.ofNullable(connections.get(projectKey)).map(c -> c.repl);
    }

    /** The nREPL session for {@code projectKey}, if connected. */
    public Optional<NreplSession> session(String projectKey) {
        return Optional.ofNullable(connections.get(projectKey)).map(c -> c.handle.session());
    }

    public boolean isConnected(String projectKey) {
        return client.isConnected(projectKey);
    }

    /** Reads the next journal batch into the messages console; safe to call repeatedly. */
    public void pumpMessages(String projectKey) {
        Connection connection = connections.get(projectKey);
        if (connection == null)
            return;
        // The pump thread and a showConsole call can both pump; serialize so the
        // cursor never moves backwards and batches never overlap.
        synchronized (connection) {
            // Drain until caught up, bounded so a flood cannot spin forever.
            for (int round = 0; round < 16; ++round) {
                NreplJournal.Batch batch = connection.journal.readAfter(connection.messagesCursor, 512);
                if (batch.dropped() > 0)
                    connection.messages.append("[" + batch.dropped() + " messages dropped]\n");
                for (NreplJournal.Entry entry : batch.entries())
                    connection.messages.append(format(entry) + "\n");
                connection.messagesCursor = batch.latestSequence();
                if (!batch.hasMore())
                    break;
            }
        }
    }

    void pumpAll() {
        for (String key : connections.keySet())
            pumpMessages(key);
    }

    /** Starts the background pump that keeps messages consoles current. Idempotent. */
    public void startPump() {
        if (pump != null)
            return;
        synchronized (this) {
            if (pump == null) {
                pump = Executors.newSingleThreadScheduledExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "clojure-messages-pump");
                    thread.setDaemon(true);
                    return thread;
                });
                pump.scheduleWithFixedDelay(this::pumpQuietly, PUMP_INTERVAL_MILLIS, PUMP_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
            }
        }
    }

    private void pumpQuietly() {
        try {
            pumpAll();
        }
        catch (RuntimeException failure) {
            // A pump failure must never kill the timer; the next tick retries.
        }
    }

    public void disconnect(String projectKey) {
        Connection connection = connections.remove(projectKey);
        client.disconnect(projectKey);
        if (connection != null)
            kill(connection);
    }

    private void route(ClojureConsole output, NreplSession.Event event) {
        // The output console is the user-facing stream. Tooling-session traffic
        // (the handshake's describe/clone, and any later tooling eval) must not
        // appear here. DISCONNECTED carries a null role and still gets through.
        if (event.role() == NreplSession.Role.TOOLING)
            return;
        switch (event.kind()) {
            case OUT:
                output.append(event.text());
                break;
            case ERR:
                output.append(event.text());
                break;
            case VALUE:
                output.append(event.text() + "\n");
                break;
            case ERROR:
                output.append("ERROR: " + event.text() + "\n");
                break;
            case NEED_INPUT:
                output.append("(waiting for input)\n");
                break;
            case NAMESPACE:
                output.append("(ns " + event.text() + ")\n");
                break;
            case DISCONNECTED:
                output.append("(disconnected: " + event.text() + ")\n");
                break;
            default:
                break;
        }
    }

    private static String format(NreplJournal.Entry entry) {
        String marker = entry.truncated() ? "… " : "";
        return entry.kind() + " " + marker + entry.text();
    }

    private void dispose(Connection connection) {
        connection.output.dispose();
        connection.messages.dispose();
        connection.repl.dispose();
    }

    /**
     * Tears a live connection's consoles down on the EDT: kill moves any editor
     * off the buffer and removes it from the list, so a console on screen does
     * not keep painting with a null formatter. Skipped during JVM shutdown,
     * where {@link #dispose} is used instead.
     */
    private void kill(Connection connection) {
        consoleScheduler.accept(() -> {
            connection.output.retire();
            connection.messages.retire();
            connection.repl.retire();
        });
    }

    @Override
    public void close() {
        ScheduledExecutorService timer = pump;
        if (timer != null)
            timer.shutdownNow();
        List<Connection> all = new java.util.ArrayList<>(connections.values());
        connections.clear();
        client.close();
        // client.close() only queues the nREPL close ops on the writer thread;
        // the JVM can halt before they flush, leaving sessions behind on a
        // long-running server. Give them a bounded window to settle cleanly.
        long deadline = System.currentTimeMillis() + CLOSE_DEADLINE_MILLIS;
        for (Connection connection : all) {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0)
                break;
            try {
                connection.handle.session().closed().toCompletableFuture().get(remaining, TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
            catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException settled) {
                // Settled or timed out; nothing left to do.
            }
        }
        for (Connection connection : all)
            dispose(connection);
    }
}
