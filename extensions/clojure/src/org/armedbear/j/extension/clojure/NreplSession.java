/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/** Clojure user/tooling sessions and namespace policy over the nREPL connection API. */
public final class NreplSession implements AutoCloseable {
    public enum Role { USER, TOOLING }
    public enum State { CONNECTING, READY, CLOSED }
    public enum Kind { OUT, ERR, VALUE, ERROR, NEED_INPUT, NAMESPACE, DONE, DISCONNECTED }

    public record Evaluation(String code, String namespace, String file, int line, int column) {
        public Evaluation {
            Objects.requireNonNull(code);
            if (line < 1 || column < 0)
                throw new IllegalArgumentException("Source line starts at 1; column starts at 0");
        }

        public Evaluation(String code) { this(code, null, null, 1, 0); }
    }

    public record Event(String connectionId, String sessionId, String requestId, Role role,
            Kind kind, String text, boolean persistentNamespace) {}

    public record Reply(Set<String> status, Map<String, Object> data, String value,
            String exception, boolean error, boolean interrupted) {
        public Reply {
            status = Set.copyOf(status);
            data = Map.copyOf(data);
        }
    }

    public static final class Request {
        private final String id;
        private final CompletionStage<Reply> result;

        private Request(String id, CompletableFuture<Reply> result) {
            this.id = id;
            this.result = result.minimalCompletionStage();
        }

        public String id() { return id; }
        public CompletionStage<Reply> result() { return result; }
    }

    private enum Operation { CLONE, DESCRIBE, EVAL, LOAD, STDIN, INTERRUPT }

    private static final class Peer {
        String id;
        String namespace;
        String waiting;
        String submittedInputFor; // Preserve the blocked eval if queued stdin fails.
        Set<String> capabilities = Set.of();
    }

    private static final class Pending {
        final Role role;
        final Operation operation;
        final boolean explicitNamespace;
        final CompletableFuture<Reply> result = new CompletableFuture<>();
        Map<String, Object> control;
        String value;
        String exception;
        boolean error;
        boolean interrupted;
        Set<String> status = Set.of();

        Pending(Role role, Operation operation, boolean explicitNamespace) {
            this.role = role;
            this.operation = operation;
            this.explicitNamespace = explicitNamespace;
        }

        void control(String key, Object value) {
            if (value != null) {
                if (control == null)
                    control = new HashMap<>();
                control.put(key, value);
            }
        }

        Reply reply() {
            return new Reply(status, control == null ? Map.of() : control, value, exception, error, interrupted);
        }

        boolean internal() { return operation == Operation.CLONE || operation == Operation.DESCRIBE; }
    }

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    private final Object lock = new Object();
    private final NreplJournal journal;
    private final EnumMap<Role, Peer> peers = new EnumMap<>(Role.class);
    private final CompletableFuture<NreplSession> ready = new CompletableFuture<>();
    private final CompletionStage<NreplSession> readyView = ready.minimalCompletionStage();
    private volatile State state = State.CONNECTING;
    private volatile Set<String> capabilities = Set.of();
    private NreplConnection connection;
    private Consumer<Event> events;
    private Thread handshakeDeadline;

    private NreplSession(NreplJournal journal, Consumer<Event> events) {
        this.journal = Objects.requireNonNull(journal);
        this.events = Objects.requireNonNull(events);
        for (Role role : Role.values())
            peers.put(role, new Peer());
    }

    public static NreplSession connect(NreplConnection.Endpoint endpoint, NreplJournal journal, Consumer<Event> events) {
        return connect(endpoint, DEFAULT_TIMEOUT, journal, events);
    }

    /** The deadline bounds the whole handshake, never an active evaluation. */
    public static NreplSession connect(NreplConnection.Endpoint endpoint, Duration timeout,
            NreplJournal journal, Consumer<Event> events) {
        long milliseconds = timeout.toMillis();
        if (milliseconds < 1 || milliseconds > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Handshake timeout is outside socket timeout range");
        NreplSession session = new NreplSession(journal, events);
        session.connection = NreplConnection.connect(endpoint, timeout, journal, session::output, session::terminated);
        session.start((int) milliseconds);
        return session;
    }

    public NreplConnection.Endpoint endpoint() { return connection.endpoint(); }
    public String connectionId() { return connection.connectionId(); }
    public State state() { return state; }
    public Set<String> capabilities() { return capabilities; }
    public CompletionStage<NreplSession> ready() { return readyView; }
    public CompletionStage<Void> closed() { return connection.closed(); }

    public Optional<String> sessionId(Role role) {
        synchronized (lock) { return Optional.ofNullable(peers.get(Objects.requireNonNull(role)).id); }
    }

    public Optional<String> namespace(Role role) {
        synchronized (lock) { return Optional.ofNullable(peers.get(Objects.requireNonNull(role)).namespace); }
    }

    public boolean inputWaiting(Role role) {
        synchronized (lock) { return state == State.READY && peers.get(Objects.requireNonNull(role)).waiting != null; }
    }

    boolean inputWaitingFor(Role role, String requestId) {
        synchronized (lock) {
            return state == State.READY && Objects.equals(peers.get(role).waiting, requestId);
        }
    }

    public Request eval(Role role, Evaluation evaluation) {
        Objects.requireNonNull(evaluation);
        Map<String, Object> message = message("eval");
        message.put("code", evaluation.code());
        message.put("line", (long) evaluation.line());
        // Editor columns are zero-based; nREPL reader columns are one-based.
        message.put("column", (long) evaluation.column() + 1);
        if (evaluation.namespace() != null)
            message.put("ns", evaluation.namespace());
        if (evaluation.file() != null)
            message.put("file", evaluation.file());
        return send(role, Operation.EVAL, message, false);
    }

    public Request loadFile(Role role, String source, String path, String name) {
        Map<String, Object> message = message("load-file");
        message.put("file", Objects.requireNonNull(source));
        if (path != null)
            message.put("file-path", path);
        if (name != null)
            message.put("file-name", name);
        return send(role, Operation.LOAD, message, false);
    }

    public Request interrupt(Role role, String interruptId) {
        Map<String, Object> message = message("interrupt");
        if (interruptId != null)
            message.put("interrupt-id", interruptId);
        return send(role, Operation.INTERRUPT, message, false);
    }

    public Request stdin(Role role, String text) {
        Map<String, Object> message = message("stdin");
        message.put("stdin", Objects.requireNonNull(text));
        return send(role, Operation.STDIN, message, false);
    }

    private static Map<String, Object> message(String operation) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("op", operation);
        return message;
    }

    private Request send(Role role, Operation operation, Map<String, Object> message, boolean internal) {
        Objects.requireNonNull(role);
        Pending item = new Pending(role, operation, message.containsKey("ns"));
        NreplConnection.Request raw;
        String inputTarget;
        synchronized (lock) {
            Peer peer = peers.get(role);
            inputTarget = operation == Operation.STDIN ? peer.waiting : null;
            String op = (String) message.get("op");
            IOException failure = null;
            if (state == State.CLOSED)
                failure = new IOException("nREPL session is closed");
            else if (!internal && state != State.READY)
                failure = new IOException("nREPL handshake is not complete");
            else if (!internal && !peer.capabilities.contains(op))
                failure = new IOException("nREPL session does not advertise " + op);
            else if (operation != Operation.CLONE && peer.id == null)
                failure = new IOException("nREPL session has not been cloned");
            if (failure == null) {
                if (operation != Operation.CLONE)
                    message.put("session", peer.id);
                raw = connection.request(message, response -> response(item, response));
                if (raw.accepted()) {
                    if (operation == Operation.STDIN) {
                        if (inputTarget != null)
                            peer.submittedInputFor = inputTarget;
                        peer.waiting = null;
                    } else if (operation == Operation.LOAD)
                        // JVM load-file suppresses :ns; describe observes the target afterward.
                        peer.namespace = null;
                }
            } else {
                raw = connection.rejected(failure);
            }
        }
        raw.result().whenComplete((terminal, failure) -> {
            if (inputTarget != null) {
                synchronized (lock) {
                    Peer peer = peers.get(role);
                    if (inputTarget.equals(peer.submittedInputFor)) {
                        peer.submittedInputFor = null;
                        if ((failure != null || item.error) && state == State.READY
                                && connection.state() == NreplConnection.State.CONNECTED)
                            peer.waiting = inputTarget;
                    }
                }
            }
            if (failure != null)
                item.result.completeExceptionally(unwrap(failure));
            else
                item.result.complete(item.reply());
            if (operation == Operation.LOAD && raw.accepted() && state == State.READY)
                describe(role);
        });
        return new Request(raw.id(), item.result);
    }

    private void start(int timeoutMillis) {
        handshakeDeadline = Thread.ofVirtual().name("nrepl-handshake-" + connectionId()).unstarted(() -> {
            try {
                Thread.sleep(timeoutMillis);
                synchronized (lock) {
                    if (state == State.CONNECTING)
                        fail(new IOException("nREPL handshake timed out"));
                }
            }
            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        });
        synchronized (lock) {
            if (state != State.CONNECTING)
                return;
            handshakeDeadline.start();
        }
        connection.connected().whenComplete((transport, failure) -> {
            if (failure != null)
                fail(asIOException(failure));
            else
                handshake();
        });
    }

    private void handshake() {
        CompletableFuture<?> user = cloneAndDescribe(Role.USER);
        CompletableFuture<?> tooling = cloneAndDescribe(Role.TOOLING);
        // allOf waits for both branches even after failure; fail a broken half immediately.
        user.whenComplete((reply, failure) -> { if (failure != null) fail(asIOException(failure)); });
        tooling.whenComplete((reply, failure) -> { if (failure != null) fail(asIOException(failure)); });
        CompletableFuture.allOf(user, tooling).whenComplete((ignored, failure) -> {
            if (failure != null) {
                fail(asIOException(failure));
                return;
            }
            boolean accepted = false;
            synchronized (lock) {
                if (state == State.CONNECTING && connection.state() == NreplConnection.State.CONNECTED) {
                    HashSet<String> all = new HashSet<>();
                    for (Peer peer : peers.values())
                        all.addAll(peer.capabilities);
                    capabilities = Set.copyOf(all);
                    state = State.READY;
                    accepted = true;
                }
            }
            if (accepted) {
                interruptDeadline();
                ready.complete(this);
            }
        });
    }

    private CompletableFuture<?> cloneAndDescribe(Role role) {
        Request clone = send(role, Operation.CLONE, message("clone"), true);
        return clone.result().thenCompose(reply -> {
            if (reply.error() || sessionId(role).isEmpty())
                return CompletableFuture.failedFuture(new IOException("nREPL clone did not return a session"));
            return describe(role).result();
        }).thenAccept(reply -> {
            if (reply.error())
                throw new IllegalStateException("nREPL describe failed");
            Object advertised = reply.data().get("ops");
            Iterable<?> operations;
            if (advertised instanceof Map<?, ?> map)
                operations = map.keySet();
            else if (advertised instanceof java.util.List<?> list)
                operations = list;
            else
                throw new IllegalStateException("nREPL describe did not return operations");
            HashSet<String> names = new HashSet<>();
            for (Object operation : operations) {
                if (!(operation instanceof String name))
                    throw new IllegalStateException("nREPL operation name is not text");
                names.add(name);
            }
            synchronized (lock) { peers.get(role).capabilities = Set.copyOf(names); }
        }).toCompletableFuture();
    }

    private Request describe(Role role) {
        return send(role, Operation.DESCRIBE, message("describe"), true);
    }

    private static String text(Map<String, Object> message, String key) throws IOException {
        Object value = message.get(key);
        if (value == null || value instanceof String)
            return (String) value;
        throw new IOException("nREPL " + key + " field is not text");
    }

    private void response(Pending item, NreplConnection.Message message) {
        try {
            Map<String, Object> fields = message.fields();
            String value = text(fields, "value"), namespace = text(fields, "ns");
            String exception = text(fields, "ex"), rootException = text(fields, "root-ex");
            if (exception == null)
                exception = rootException;
            String observed = null;
            boolean persistent = false, needInput;
            synchronized (lock) {
                if (state == State.CLOSED)
                    return;
                Peer peer = peers.get(item.role);
                item.status = message.status();
                if (item.operation == Operation.CLONE) {
                    String cloned = text(fields, "new-session");
                    if (cloned != null)
                        peer.id = cloned;
                } else if (item.operation == Operation.DESCRIBE) {
                    item.control("ops", fields.get("ops"));
                    item.control("aux", fields.get("aux"));
                    item.control("versions", fields.get("versions"));
                    if (fields.get("aux") instanceof Map<?, ?> aux && aux.get("current-ns") instanceof String current) {
                        peer.namespace = observed = current;
                        persistent = true;
                    }
                } else if (namespace != null && item.operation == Operation.EVAL) {
                    observed = namespace;
                    persistent = !item.explicitNamespace;
                    if (persistent)
                        peer.namespace = namespace;
                }
                if (value != null)
                    item.value = value;
                if (exception != null) {
                    item.exception = exception;
                    item.error = true;
                }
                for (String status : message.status()) {
                    item.error |= status.equals("error") || status.equals("unknown-op")
                            || status.equals("unknown-session") || status.equals("namespace-not-found")
                            || status.endsWith("-error");
                    item.interrupted |= status.equals("interrupted");
                }
                needInput = message.status().contains("need-input")
                        && (item.operation == Operation.EVAL || item.operation == Operation.LOAD);
                if (needInput) {
                    peer.waiting = message.requestId();
                    peer.submittedInputFor = null;
                }
                if (message.status().contains("done")) {
                    if (message.requestId().equals(peer.waiting))
                        peer.waiting = null;
                    if (message.requestId().equals(peer.submittedInputFor))
                        peer.submittedInputFor = null;
                }
            }
            if (observed != null)
                emit(message, item.role, Kind.NAMESPACE, observed, persistent);
            if (!item.internal()) {
                if (value != null)
                    emit(message, item.role, Kind.VALUE, value, false);
                if (exception != null || message.status().contains("done") && item.error && item.exception == null)
                    emit(message, item.role, Kind.ERROR, exception == null ? "nREPL request failed" : exception, false);
                if (needInput)
                    emit(message, item.role, Kind.NEED_INPUT, "", false);
                if (message.status().contains("done"))
                    emit(message, item.role, Kind.DONE, "", false);
            }
        }
        catch (IOException failure) {
            fail(failure);
        }
    }

    private void output(NreplConnection.Message message) {
        Role role = null;
        synchronized (lock) {
            if (state == State.CLOSED)
                return;
            for (Map.Entry<Role, Peer> peer : peers.entrySet())
                if (message.sessionId() != null && message.sessionId().equals(peer.getValue().id))
                    role = peer.getKey();
        }
        if (message.fields().get("out") instanceof String out)
            emit(message, role, Kind.OUT, out, false);
        if (message.fields().get("err") instanceof String err)
            emit(message, role, Kind.ERR, err, false);
    }

    private void emit(NreplConnection.Message message, Role role, Kind kind, String text, boolean persistent) {
        Consumer<Event> listener;
        synchronized (lock) {
            if (state == State.CLOSED)
                return;
            listener = events;
        }
        if (listener != null)
            deliver(listener, new Event(message.connectionId(), message.sessionId(), message.requestId(), role, kind, text, persistent));
    }

    private void terminated(NreplConnection.Closed event) {
        Consumer<Event> listener;
        synchronized (lock) {
            state = State.CLOSED;
            for (Peer peer : peers.values()) {
                peer.waiting = null;
                peer.submittedInputFor = null;
            }
            listener = events;
            events = null;
        }
        interruptDeadline();
        ready.completeExceptionally(event.reason());
        if (listener != null)
            deliver(listener, new Event(event.connectionId(), null, null, null, Kind.DISCONNECTED, event.reason().getMessage(), false));
    }

    private void deliver(Consumer<Event> listener, Event event) {
        try {
            listener.accept(event);
        }
        catch (Throwable failure) {
            journal.diagnostic(event.connectionId(), "Clojure event consumer failed");
            journal.diagnostic(event.connectionId(), failure.getMessage());
            if (failure instanceof VirtualMachineError fatal)
                throw fatal;
        }
    }

    private void fail(IOException reason) {
        synchronized (lock) {
            if (state == State.CLOSED)
                return;
            state = State.CLOSED;
            connection.close(reason);
        }
        interruptDeadline();
        ready.completeExceptionally(reason);
    }

    @Override
    public void close() {
        synchronized (lock) {
            state = State.CLOSED;
            connection.close();
        }
        interruptDeadline();
    }

    private void interruptDeadline() {
        Thread deadline = handshakeDeadline;
        if (deadline != null && deadline != Thread.currentThread())
            deadline.interrupt();
    }

    private static Throwable unwrap(Throwable failure) {
        while (failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null)
            failure = failure.getCause();
        return failure;
    }

    private static IOException asIOException(Throwable failure) {
        Throwable cause = unwrap(failure);
        return cause instanceof IOException io ? io : new IOException("nREPL handshake failed", cause);
    }
}
