/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.armedbear.j.Editor;
import org.armedbear.j.mode.clojure.ClojureMode;

/**
 * Owns each project's nREPL session together with its output console, protocol
 * messages console and interactive REPL. Session events route to the output
 * console and the REPL on the protocol thread and are coalesced onto the EDT;
 * the messages console is fed by draining the journal's trace and diagnostics,
 * so tracing never blocks the reader. A reconnect replaces only the session:
 * the project's buffers, the REPL's transcript and history among them, stay.
 */
public final class ClojureRuntime implements AutoCloseable {
    static final int DEFAULT_LINE_CAP = 5000;
    private static final long PUMP_INTERVAL_MILLIS = 250;
    private static final long CLOSE_DEADLINE_MILLIS = 1000;
    private static final Duration HANDSHAKE_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration DEFAULT_SETUP_CANCEL_WAIT = Duration.ofSeconds(5);

    private static final class Connection {
        final NreplJournal journal;
        final ClojureConsole output;
        final ClojureConsole messages;
        final ClojureReplBuffer repl;
        // Guards the messages cursor and appends; user output uses the connection monitor.
        final Object drainLock = new Object();
        // Set right after registration: the session's events are gated on this
        // connection being current, so it must be in the map before any can arrive.
        volatile NreplSession session;
        // This generation's namespace setup gate and ordered source queue.
        volatile NamespaceSetup setup;
        long messagesCursor;

        Connection(NreplJournal journal, ClojureConsole output, ClojureConsole messages, ClojureReplBuffer repl) {
            this.journal = journal;
            this.output = output;
            this.messages = messages;
            this.repl = repl;
        }
    }

    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    // Launches include the startup interval, before there is a socket to disconnect.
    private final Map<String, ClojureLaunch> launches = new java.util.HashMap<>();
    private final Map<String, CompletableFuture<Void>> launchTails = new java.util.HashMap<>();
    private final Consumer<Runnable> consoleScheduler;
    private final int lineCap;
    // Null when nothing persists (tests, or no state directory): profiles then
    // live only on the session they were applied to.
    private final RuntimeProfileStore profiles;
    // Slow-setup timing for the namespace gates; daemon so a leaked runtime
    // never keeps the JVM up, and cancelled notices leave the queue at once.
    private final ScheduledExecutorService setupTimer = setupTimer();
    // Test seam: how long a cancelled setup gets to stop before retirement.
    private Duration setupCancelWait = DEFAULT_SETUP_CANCEL_WAIT;
    private volatile ScheduledExecutorService pump;
    private boolean closed;

    /** Test seam: the bounded wait for a cancelled setup to stop, used at the next connect. */
    synchronized void setSetupCancelWait(Duration cancelWait) {
        this.setupCancelWait = java.util.Objects.requireNonNull(cancelWait);
    }

    private static ScheduledExecutorService setupTimer() {
        java.util.concurrent.ScheduledThreadPoolExecutor timer = new java.util.concurrent.ScheduledThreadPoolExecutor(1,
                runnable -> {
                    Thread thread = new Thread(runnable, "clojure-setup-timer");
                    thread.setDaemon(true);
                    return thread;
                });
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }

    public ClojureRuntime() {
        this(SwingUtilities::invokeLater, DEFAULT_LINE_CAP, RuntimeProfileStore.standard().orElse(null));
    }

    ClojureRuntime(Consumer<Runnable> consoleScheduler, int lineCap) {
        this(consoleScheduler, lineCap, null);
    }

    ClojureRuntime(Consumer<Runnable> consoleScheduler, int lineCap, RuntimeProfileStore profiles) {
        this.consoleScheduler = consoleScheduler;
        this.lineCap = lineCap;
        this.profiles = profiles;
    }

    /** Connects with the endpoint's stored runtime profile and generic provenance. */
    public NreplSession connect(String projectKey, NreplConnection.Endpoint endpoint) {
        return connect(projectKey, endpoint, null, EndpointSource.GENERIC);
    }

    /**
     * Connects {@code projectKey}, replacing any existing session. The project's
     * consoles and REPL are reused, so a reconnect from inside the REPL keeps the
     * user there with transcript and history intact. Returns immediately;
     * readiness settles through {@code session.ready()}.
     *
     * <p>{@code profile} is the user's explicit choice for this connect; null
     * uses the profile stored for this project and endpoint, else
     * {@link RuntimeProfile#AUTO}. {@code source} is the endpoint's provenance:
     * a shadow port-file endpoint is switch-capable by construction. The
     * session classifies its dialect afresh on every (re)connect.
     * Called by the editor on its UI thread: replacement and REPL display
     * callbacks are serialized there. Protocol and journal threads are not.
     */
    public synchronized NreplSession connect(String projectKey, NreplConnection.Endpoint endpoint,
            RuntimeProfile profile, EndpointSource source) {
        ClojureLaunch owner = launches.get(projectKey);
        if (owner != null && (owner.stopped.isDone() || !sameEndpoint(endpoint, owner.endpoint))) {
            forgetLaunch(projectKey);
            owner = null;
        }
        NreplSession session = connectSession(projectKey, endpoint, profile, owner != null ? owner.plan.source() : source);
        if (owner != null)
            observeOwned(projectKey, owner, session);
        return session;
    }

    private static boolean sameEndpoint(NreplConnection.Endpoint a, NreplConnection.Endpoint b) {
        return a != null && b != null && a.port() == b.port() && (a.host().equalsIgnoreCase(b.host())
                || ClojureConnect.isLoopback(a.host()) && ClojureConnect.isLoopback(b.host()));
    }

    private NreplSession connectSession(String projectKey, NreplConnection.Endpoint endpoint,
            RuntimeProfile profile, EndpointSource source) {
        java.util.Objects.requireNonNull(projectKey);
        java.util.Objects.requireNonNull(endpoint);
        java.util.Objects.requireNonNull(source);
        RuntimeProfile effective = profile != null ? profile : storedProfile(projectKey, endpoint);
        if (closed)
            throw new IllegalStateException("Clojure runtime is closed");
        Connection previous = connections.get(projectKey);
        ClojureConsole output = previous != null ? previous.output
                : new ClojureConsole("Clojure Output [" + projectKey + "]", lineCap, consoleScheduler);
        ClojureConsole messages = previous != null ? previous.messages
                : new ClojureConsole("Clojure Messages [" + projectKey + "]", lineCap, consoleScheduler);
        ClojureReplBuffer repl = previous != null ? previous.repl : new ClojureReplBuffer(projectKey, lineCap);
        output.setProjectKey(projectKey);
        messages.setProjectKey(projectKey);
        // Tracing and the journal's bounds come from preferences at connect;
        // the switch gates only TRACE entries, never output or diagnostics.
        NreplJournal journal = new NreplJournal(new NreplJournal.Limits(ClojureMode.logMessagesMaxBytes(),
                ClojureMode.logMessagesMaxEntries(), ClojureMode.logMessagesMaxSnippetBytes()));
        journal.setTracing(ClojureMode.logMessages());
        Connection connection = new Connection(journal, output, messages, repl);
        // A superseded session's late events (its DONE, its DISCONNECTED on
        // close) must not reach buffers that now belong to the new session.
        BoundedCoalescer<NreplSession.Event> replQueue = new BoundedCoalescer<>(consoleScheduler,
                Math.max(1, lineCap / 2), (long) lineCap * ClojureConsole.MAX_LINE_LENGTH,
                ClojureRuntime::textLength, ClojureRuntime::droppable,
                (dropped, batch) -> {
                    if (connections.get(projectKey) == connection)
                        repl.handleBatch(dropped, batch);
                });
        // Fence both reused buffers. Wait for the old messages pump *before*
        // taking the output lock: USER replies can still finish during that wait.
        if (previous != null) {
            synchronized (previous.drainLock) {
                synchronized (previous) {
                    connections.put(projectKey, connection);
                }
            }
        } else {
            connections.put(projectKey, connection);
        }
        if (previous != null) {
            ClojureEldoc.routeChanged(this);
            retire(previous);
            consoleScheduler.accept(() -> {
                if (connections.get(projectKey) == connection)
                    repl.sessionReplaced();
            });
        }
        NreplSession session;
        try {
            session = NreplSession.connect(endpoint, HANDSHAKE_TIMEOUT, effective, source, journal, event -> {
                if (connections.get(projectKey) != connection)
                    return;
                if (event.kind() == NreplSession.Kind.DIALECT || event.role() == NreplSession.Role.USER
                        && event.kind() == NreplSession.Kind.NAMESPACE && event.persistentNamespace())
                    ClojureEldoc.routeChanged(this);
                if (event.role() == NreplSession.Role.TOOLING) {
                    if (event.kind() == NreplSession.Kind.NEED_INPUT)
                        cancelToolingInput(projectKey, connection, event);
                    return;
                }
                synchronized (connection) {
                    if (connections.get(projectKey) != connection)
                        return;
                    route(output, event);
                }
                replQueue.accept(event);
            });
        }
        catch (RuntimeException failure) {
            // Never leave a registered connection without a session.
            connections.remove(projectKey, connection);
            kill(connection);
            throw failure;
        }
        connection.session = session;
        NamespaceSetup setup = new NamespaceSetup(session, consoleScheduler, setupTimer,
                Duration.ofSeconds(ClojureMode.slowSetupSeconds()), setupCancelWait,
                notice -> setupNotice(projectKey, connection, notice));
        connection.setup = setup;
        // A connection the server drops fails its setup waiters at once.
        session.closed().whenComplete((ignored, failure) -> {
            setup.invalidate();
            ClojureEldoc.routeChanged(this);
        });
        // Once the user session is ready, open the live input so the REPL is
        // usable without waiting for a first evaluation's DONE.
        session.ready().whenComplete((s, failure) -> {
            if (failure == null)
                consoleScheduler.accept(() -> {
                    if (connections.get(projectKey) != connection)
                        return;
                    // The DIALECT and NAMESPACE events travel the coalesced
                    // event queue and may land after this; seed the
                    // classification and namespace from the session so the
                    // first prompt, or a prompt kept across a reconnect,
                    // shows them. The later events are then no-ops.
                    ClojureEldoc.routeChanged(this);
                    repl.observeDialect(s.dialect(NreplSession.Role.USER));
                    repl.refreshNamespace(s);
                    if (!repl.hasLiveInput() && !repl.isEvaluating())
                        // The handshake's describe reply observed the starting
                        // namespace (e.g. :init-ns); with no such metadata the
                        // prompt stays explicitly unknown, never "user".
                        repl.showPrompt(repl.currentNamespace());
                });
        });
        return session;
    }

    synchronized CompletionStage<NreplSession> launch(ClojureLaunchPlan plan, Duration timeout) {
        if (closed)
            throw new IllegalStateException("Clojure runtime is closed");
        String key = ProjectDiscovery.key(plan.directory());
        forgetLaunch(key);
        disconnectSession(key);
        ClojureConsole console = new ClojureConsole("Clojure Process [" + key + "]", lineCap, consoleScheduler);
        console.setProjectKey(key);
        ClojureLaunch launch = new ClojureLaunch(plan, console);
        launches.put(key, launch);
        var previous = launchTails.put(key, launch.stopped);
        launch.stopped.whenComplete((ignored, failure) -> {
            synchronized (this) {
                launchTails.remove(key, launch.stopped);
            }
        });
        launch.start(previous == null ? CompletableFuture.completedFuture(null) : previous, timeout,
                endpoint -> consoleScheduler.accept(() -> attachLaunch(key, launch, endpoint)));
        return launch.connected.minimalCompletionStage();
    }

    private synchronized void attachLaunch(String key, ClojureLaunch launch, NreplConnection.Endpoint endpoint) {
        if (closed || launches.get(key) != launch || launch.stopped.isDone() || connections.containsKey(key))
            return;
        try {
            observeOwned(key, launch, connectSession(key, endpoint, null, launch.plan.source()));
        } catch (RuntimeException failure) {
            launch.failed(failure);
        }
    }

    private void observeOwned(String key, ClojureLaunch launch, NreplSession session) {
        session.ready().whenComplete((ready, failure) -> consoleScheduler.accept(() -> {
            if (!isCurrent(key, session))
                return;
            if (failure == null)
                launch.connected.complete(ready);
            else
                launch.failed(failure);
        }));
        session.closed().whenComplete((ignored, failure) -> consoleScheduler.accept(() -> {
            if (isCurrent(key, session))
                launch.failed(new IOException("Owned nREPL disconnected"));
        }));
    }

    synchronized Optional<ClojureLaunchPlan> ownedPlan(String key) {
        return Optional.ofNullable(launches.get(key)).map(launch -> launch.plan);
    }

    /** Whether the project's owned launch is still starting or serving, not merely remembered after it ended. */
    synchronized boolean ownedRunning(String key) {
        ClojureLaunch launch = launches.get(key);
        return launch != null && !launch.stopped.isDone();
    }

    synchronized Optional<ClojureConsole> processConsole(String key) {
        return Optional.ofNullable(launches.get(key)).map(launch -> launch.console);
    }

    private void forgetLaunch(String key) {
        ClojureLaunch launch = launches.remove(key);
        if (launch != null) {
            launch.cancel();
            consoleScheduler.accept(launch.console::retire);
        }
    }

    /** A namespace setup notice, shown only while its connection is the project's current one. */
    private void setupNotice(String projectKey, Connection connection, String notice) {
        if (connections.get(projectKey) != connection)
            return;
        Editor editor = Editor.currentEditor();
        if (editor != null)
            editor.status(notice);
        connection.repl.transcriptWrite("(" + notice + ")\n");
    }

    private void cancelToolingInput(String projectKey, Connection connection, NreplSession.Event event) {
        NreplSession session = connection.session;
        if (session == null)
            return;
        String requestId = event.requestId();
        NreplSession.ToolingInput input = session.toolingInput(requestId);
        if (input == NreplSession.ToolingInput.NONE)
            return;
        connection.journal.diagnostic(event.connectionId(), "Tooling requested input; interrupting " + requestId);
        consoleScheduler.accept(() -> {
            if (connections.get(projectKey) == connection)
                connection.repl.transcriptWrite("(tooling requested input; cancelling request)\n");
        });
        if (input == NreplSession.ToolingInput.SETUP) {
            NamespaceSetup.Cancellation cancellation = connection.setup.cancel(requestId);
            cancellation.outcome().thenAccept(outcome -> {
                if (outcome == NamespaceSetup.CancelOutcome.RECONNECT_NEEDED)
                    consoleScheduler.accept(() -> setupNotice(projectKey, connection,
                            cancellation.namespace() + ": " + session.toolingUnavailable().getMessage()));
            });
            return;
        }
        session.interrupt(NreplSession.Role.TOOLING, requestId).result().whenComplete((reply, failure) -> {
            if (failure != null || reply.error())
                closeStuckTooling(projectKey, connection, session, requestId);
        });
        java.util.concurrent.CompletableFuture.delayedExecutor(5, TimeUnit.SECONDS)
                .execute(() -> closeStuckTooling(projectKey, connection, session, requestId));
    }

    private void closeStuckTooling(String projectKey, Connection connection, NreplSession session, String requestId) {
        if (connections.get(projectKey) == connection
                && session.toolingInput(requestId) == NreplSession.ToolingInput.OTHER) {
            connection.journal.diagnostic(session.connectionId(),
                    "Tooling input could not be cancelled; closing connection");
            consoleScheduler.accept(() -> {
                if (connections.get(projectKey) == connection)
                    connection.repl.transcriptWrite("(tooling input could not be cancelled; closing connection)\n");
            });
            session.close();
        }
    }

    /** Output frames may be dropped under a flood; control events (DONE above all) must survive. */
    private static boolean droppable(NreplSession.Event event) {
        return switch (event.kind()) {
            case OUT, ERR, VALUE, ERROR -> true;
            default -> false;
        };
    }

    private static long textLength(NreplSession.Event event) {
        return event.text() == null ? 0 : event.text().length();
    }

    /** Whether {@code session} is still the live session for {@code projectKey}. */
    public boolean isCurrent(String projectKey, NreplSession session) {
        Connection connection = connections.get(projectKey);
        return connection != null && connection.session == session;
    }

    /** The profile stored for this project and endpoint; {@link RuntimeProfile#AUTO} when none. */
    public RuntimeProfile storedProfile(String projectKey, NreplConnection.Endpoint endpoint) {
        RuntimeProfileStore store = profiles;
        return store == null ? RuntimeProfile.AUTO : store.get(projectKey, endpoint).orElse(RuntimeProfile.AUTO);
    }

    /** Records {@code profile} for this project and endpoint so later connects reuse it. */
    public void saveProfile(String projectKey, NreplConnection.Endpoint endpoint, RuntimeProfile profile)
            throws IOException {
        RuntimeProfileStore store = profiles;
        if (store != null)
            store.put(projectKey, endpoint, profile);
    }

    /**
     * Applies {@code profile} to the project's live session without
     * reconnecting, so {@code *1}, {@code *e} and session state survive, and
     * stores it for the session's endpoint. Empty when not connected.
     */
    public Optional<NreplSession> setRuntimeProfile(String projectKey, RuntimeProfile profile) throws IOException {
        Optional<NreplSession> session = session(projectKey);
        if (session.isEmpty())
            return session;
        session.get().setRuntimeProfile(profile);
        saveProfile(projectKey, session.get().endpoint(), profile);
        return session;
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
        return Optional.ofNullable(connections.get(projectKey)).map(c -> c.session);
    }

    boolean hasConnections() {
        return !connections.isEmpty();
    }

    /**
     * The namespace setup gate and source queue of {@code session}'s
     * generation; empty unless it is still the project's live session.
     */
    Optional<NamespaceSetup> namespaceSetup(String projectKey, NreplSession session) {
        Connection connection = connections.get(projectKey);
        if (connection == null || connection.session != session)
            return Optional.empty();
        return Optional.ofNullable(connection.setup).filter(setup -> setup.session() == session);
    }

    /** The protocol journal of {@code projectKey}'s current session, if connected. */
    public Optional<NreplJournal> journal(String projectKey) {
        return Optional.ofNullable(connections.get(projectKey)).map(c -> c.journal);
    }

    public boolean isConnected(String projectKey) {
        return session(projectKey).map(s -> s.state() != NreplSession.State.CLOSED).orElse(false);
    }

    /** Reads the next journal batch into the messages console; safe to call repeatedly. */
    public void pumpMessages(String projectKey) {
        Connection connection = connections.get(projectKey);
        if (connection == null)
            return;
        // The pump thread and a showConsole call can both pump; serialize so the
        // cursor never moves backwards and batches never overlap.
        synchronized (connection.drainLock) {
            if (connections.get(projectKey) != connection)
                return;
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

    public synchronized void disconnect(String projectKey) {
        forgetLaunch(projectKey);
        disconnectSession(projectKey);
    }

    private void disconnectSession(String projectKey) {
        Connection connection = connections.remove(projectKey);
        if (connection != null) {
            ClojureEldoc.routeChanged(this);
            retire(connection);
            kill(connection);
        }
    }

    /** Fails the generation's setup waiters, then closes its session. */
    private static void retire(Connection connection) {
        NamespaceSetup setup = connection.setup;
        if (setup != null)
            setup.invalidate();
        connection.session.close();
    }

    private void route(ClojureConsole output, NreplSession.Event event) {
        // The output console is the user-facing stream; the caller has already
        // dropped tooling-session traffic. DISCONNECTED carries a null role.
        switch (event.kind()) {
            case OUT:
                output.append(event.text());
                break;
            case ERR:
                output.append(event.text());
                break;
            case VALUE:
                if (!event.isDiscarded())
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
        setupTimer.shutdownNow();
        List<Connection> all;
        List<ClojureLaunch> processes;
        CompletableFuture<?>[] stopped;
        synchronized (this) {
            closed = true;
            all = new java.util.ArrayList<>(connections.values());
            connections.clear();
            processes = List.copyOf(launches.values());
            launches.clear();
            stopped = launchTails.values().toArray(CompletableFuture<?>[]::new);
        }
        for (ClojureLaunch launch : processes)
            launch.cancel();
        for (Connection connection : all)
            retire(connection);
        // close() only queues the nREPL close ops on the writer thread; the JVM
        // can halt before they flush, leaving sessions behind on a long-running
        // server. Give them a bounded window to settle cleanly.
        long deadline = System.currentTimeMillis() + CLOSE_DEADLINE_MILLIS;
        for (Connection connection : all) {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0)
                break;
            try {
                connection.session.closed().toCompletableFuture().get(remaining, TimeUnit.MILLISECONDS);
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
        CompletableFuture.allOf(stopped).join();
        for (ClojureLaunch launch : processes)
            launch.console.dispose();
    }
}
