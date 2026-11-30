/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** nREPL RPC and transport ownership, independent of a language or editor. */
public final class NreplConnection implements AutoCloseable {
    public enum State { CONNECTING, CONNECTED, CLOSED }

    public record Endpoint(String host, int port) {
        public Endpoint {
            if (host == null || host.isBlank() || port < 1 || port > 65535)
                throw new IllegalArgumentException("An nREPL endpoint needs a host and port in 1..65535");
        }
    }

    public record Message(String connectionId, String requestId, String sessionId, boolean correlated,
            Set<String> status, Map<String, Object> fields) {}
    public record Closed(String connectionId, IOException reason) {}

    public static final class Request {
        private final String id;
        private final CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        private final CompletionStage<Map<String, Object>> result = future.minimalCompletionStage();
        private boolean accepted;

        private Request(String id) { this.id = id; }
        public String id() { return id; }
        public CompletionStage<Map<String, Object>> result() { return result; }
        boolean accepted() { return accepted; }
    }

    private static final class Pending {
        final Request request;
        final Map<String, Object> message;
        final Consumer<Message> response;
        final boolean cleanup;
        boolean sent;
        boolean terminal;
        volatile boolean abandoned;
        String allocatedSession;

        Pending(Request request, Map<String, Object> message, Consumer<Message> response, boolean cleanup) {
            this.request = request;
            this.message = message;
            this.response = response;
            this.cleanup = cleanup;
        }

        boolean cloneRequest() { return message.get("op").equals("clone"); }
    }

    private static final int MAX_PENDING = 128;
    private static final int CONTROL_RESERVE = 8;
    private static final int MAX_SESSIONS = 128;
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    private final Object lock = new Object();
    private final Object delivery = new Object();
    private final Endpoint endpoint;
    private final NreplJournal journal;
    private final String connectionId = UUID.randomUUID().toString();
    private final AtomicLong ids = new AtomicLong();
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private final Map<String, Pending> closingClones = new HashMap<>();
    private final Set<String> ownedSessions = new LinkedHashSet<>();
    private final Set<String> closeSent = new HashSet<>();
    private final ArrayBlockingQueue<Pending> writes = new ArrayBlockingQueue<>(MAX_PENDING);
    private final CompletableFuture<NreplConnection> connected = new CompletableFuture<>();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private final CompletionStage<NreplConnection> connectedView = connected.minimalCompletionStage();
    private final CompletionStage<Void> closedView = closed.minimalCompletionStage();
    private volatile State state = State.CONNECTING;
    private Consumer<Message> messages;
    private Consumer<Closed> termination;
    private boolean deliveryClosed;
    private Socket socket;
    private Thread reader;
    private Thread writer;
    private Thread connectDeadline;
    private Thread closeDeadline;
    private boolean stopping;
    private boolean closing;
    private boolean waitForCloseReplies;
    private int closeWrites;
    private List<Pending> closingVictims = List.of();
    private IOException closeReason;

    private NreplConnection(Endpoint endpoint, NreplJournal journal,
            Consumer<Message> messages, Consumer<Closed> termination) {
        this.endpoint = Objects.requireNonNull(endpoint);
        this.journal = Objects.requireNonNull(journal);
        this.messages = Objects.requireNonNull(messages);
        this.termination = Objects.requireNonNull(termination);
    }

    public static NreplConnection connect(Endpoint endpoint, NreplJournal journal,
            Consumer<Message> messages, Consumer<Closed> termination) {
        return connect(endpoint, DEFAULT_TIMEOUT, journal, messages, termination);
    }

    public static NreplConnection connect(Endpoint endpoint, Duration timeout, NreplJournal journal,
            Consumer<Message> messages, Consumer<Closed> termination) {
        long milliseconds = timeout.toMillis();
        if (milliseconds < 1 || milliseconds > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Connection timeout is outside socket timeout range");
        NreplConnection connection = new NreplConnection(endpoint, journal, messages, termination);
        connection.start((int) milliseconds);
        return connection;
    }

    public Endpoint endpoint() { return endpoint; }
    public String connectionId() { return connectionId; }
    public State state() { return state; }
    public CompletionStage<NreplConnection> connected() { return connectedView; }
    public CompletionStage<Void> closed() { return closedView; }

    public Request request(Map<String, ?> fields, Consumer<Message> response) {
        Request request = newRequest();
        Map<String, Object> message;
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> snapshot = (Map<String, Object>) freeze(Objects.requireNonNull(fields), 0);
            message = snapshot;
            if (!(message.get("op") instanceof String))
                throw new IOException("An nREPL request needs a textual op");
            if (message.containsKey("id"))
                throw new IOException("nREPL request IDs belong to the connection");
            if (message.containsKey("session") && !(message.get("session") instanceof String))
                throw new IOException("nREPL session ID is not text");
            message.put("id", request.id());
        }
        catch (IOException | RuntimeException failure) {
            request.future.completeExceptionally(failure);
            return request;
        }
        IOException failure = null;
        synchronized (lock) {
            String operation = (String) message.get("op");
            boolean control = operation.equals("interrupt") || operation.equals("stdin");
            int limit = control ? MAX_PENDING : MAX_PENDING - CONTROL_RESERVE;
            if (stopping || state == State.CLOSED)
                failure = new IOException("nREPL connection is closed");
            else if (state != State.CONNECTED)
                failure = new IOException("nREPL transport is not connected");
            else if (pending.size() >= limit || writes.remainingCapacity() == 0)
                failure = new IOException("nREPL pending request limit reached");
            else if (operation.equals("clone") && cloneSlots() >= MAX_SESSIONS)
                failure = new IOException("nREPL owned session limit reached");
            if (failure == null) {
                Pending item = new Pending(request, Collections.unmodifiableMap(message), response, false);
                pending.put(request.id(), item);
                if (writes.offer(item))
                    request.accepted = true;
                else {
                    pending.remove(request.id());
                    failure = new IOException("nREPL write queue is full");
                }
            }
        }
        if (failure != null)
            request.future.completeExceptionally(failure);
        return request;
    }

    /** Forget a cancelled read-only request. An interrupt is best effort and needs no tracked reply. */
    void abandon(String id, boolean mayInterrupt) {
        Pending item;
        synchronized (lock) {
            if (state != State.CONNECTED || stopping)
                return;
            item = pending.get(id);
            if (item == null || item.terminal)
                return;
            pending.remove(id);
            item.abandoned = true;
            if (!item.sent)
                writes.remove(item);
            else if (mayInterrupt && writes.remainingCapacity() > CONTROL_RESERVE) {
                Request control = newRequest();
                writes.offer(new Pending(control, Map.of("op", "interrupt", "id", control.id(),
                        "session", item.message.get("session"), "interrupt-id", id), null, false));
            }
        }
        item.request.future.cancel(false);
    }

    Request rejected(IOException reason) {
        Request request = newRequest();
        request.future.completeExceptionally(reason);
        return request;
    }

    private Request newRequest() {
        return new Request(connectionId + ":" + ids.incrementAndGet());
    }

    private int cloneSlots() {
        int count = ownedSessions.size();
        for (Pending item : pending.values())
            if (item.cloneRequest() && item.allocatedSession == null)
                ++count;
        return count;
    }

    private static Object freeze(Object value, int depth) throws IOException {
        if (value instanceof String || value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long)
            return value;
        if (depth == 128)
            throw new IOException("Outgoing nREPL nesting exceeds limit");
        if (value instanceof List<?> list) {
            ArrayList<Object> copy = new ArrayList<>(list.size());
            for (Object item : list)
                copy.add(freeze(item, depth + 1));
            return Collections.unmodifiableList(copy);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key))
                    throw new IOException("Outgoing nREPL dictionary key is not text");
                copy.put(key, freeze(entry.getValue(), depth + 1));
            }
            return depth == 0 ? copy : Collections.unmodifiableMap(copy);
        }
        throw new IOException("Unsupported outgoing nREPL value");
    }

    private void start(int timeoutMillis) {
        reader = Thread.ofVirtual().name("nrepl-read-" + connectionId).unstarted(() -> readLoop(timeoutMillis));
        connectDeadline = Thread.ofVirtual().name("nrepl-connect-" + connectionId).unstarted(() -> {
            try {
                Thread.sleep(timeoutMillis);
                synchronized (lock) {
                    if (state == State.CONNECTING)
                        beginClose(new IOException("nREPL connection timed out"), true);
                }
            }
            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        });
        connectDeadline.start();
        reader.start();
    }

    private void readLoop(int timeoutMillis) {
        try {
            Socket connection = new Socket();
            synchronized (lock) {
                if (stopping || state == State.CLOSED) {
                    connection.close();
                    return;
                }
                socket = connection;
            }
            connection.connect(new InetSocketAddress(endpoint.host(), endpoint.port()), timeoutMillis);
            connection.setTcpNoDelay(true);
            // A silently-dead network path (laptop sleep, NAT timeout) would
            // otherwise leave the read blocked forever and the REPL stuck
            // "evaluating". Keepalive lets the OS eventually report the dead
            // peer so the read fails and the pending futures settle.
            connection.setKeepAlive(true);
            InputStream input = new BufferedInputStream(connection.getInputStream(), 64 * 1024);
            OutputStream output = new BufferedOutputStream(connection.getOutputStream(), 64 * 1024);
            synchronized (lock) {
                if (state == State.CLOSED)
                    return;
                writer = Thread.ofVirtual().name("nrepl-write-" + connectionId).unstarted(() -> writeLoop(output));
                writer.start();
                state = State.CONNECTED;
            }
            interrupt(connectDeadline);
            connected.complete(this);
            while (true) {
                synchronized (lock) { if (stopping) return; }
                Object decoded = Bencode.read(input);
                if (decoded == null)
                    throw new IOException("nREPL socket reached EOF");
                if (!(decoded instanceof Map<?, ?> map))
                    throw new IOException("nREPL response is not a dictionary");
                @SuppressWarnings("unchecked")
                Map<String, Object> response = (Map<String, Object>) map;
                receive(response);
            }
        }
        catch (IOException | RuntimeException failure) {
            beginClose(asIOException(failure), false);
        }
    }

    private void writeLoop(OutputStream output) {
        try {
            while (true) {
                Pending item = writes.take();
                synchronized (lock) {
                    if (stopping)
                        return;
                    if (state == State.CLOSED && !item.cleanup)
                        continue;
                }
                try {
                    // Reject local data before it can corrupt a shared stream.
                    Bencode.validate(item.message);
                }
                catch (IOException failure) {
                    boolean finished;
                    synchronized (lock) {
                        if (stopping)
                            return;
                        pending.remove(item.request.id(), item);
                        if (item.cleanup)
                            --closeWrites;
                        finished = closeFinished();
                    }
                    item.request.future.completeExceptionally(failure);
                    journal.diagnostic(connectionId, failure.getMessage());
                    if (finished) {
                        finish();
                        return;
                    }
                    continue;
                }
                synchronized (lock) {
                    if (stopping)
                        return;
                    if (item.abandoned || state == State.CLOSED && !item.cleanup)
                        continue;
                    item.sent = true;
                }
                journal.trace(connectionId, true, item.message);
                Bencode.write(output, item.message);
                output.flush();
                boolean finished = false;
                synchronized (lock) {
                    if (item.cleanup) {
                        --closeWrites;
                        finished = closeFinished();
                    }
                }
                if (finished) {
                    finish();
                    return;
                }
            }
        }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            synchronized (lock) { if (stopping) return; }
            forceClose(new IOException("nREPL writer interrupted", interrupted));
        }
        catch (IOException | RuntimeException failure) {
            forceClose(asIOException(failure));
        }
    }

    private static String text(Map<String, Object> message, String key) throws IOException {
        Object value = message.get(key);
        if (value == null || value instanceof String)
            return (String) value;
        throw new IOException("nREPL " + key + " field is not text");
    }

    private static Set<String> status(Map<String, Object> message) throws IOException {
        Object value = message.get("status");
        if (value == null)
            return Set.of();
        if (!(value instanceof List<?> list))
            throw new IOException("nREPL status is not a list");
        HashSet<String> names = new HashSet<>();
        for (Object item : list) {
            if (!(item instanceof String name))
                throw new IOException("nREPL status name is not text");
            names.add(name);
        }
        return Collections.unmodifiableSet(names);
    }

    private void receive(Map<String, Object> fields) throws IOException {
        String id = text(fields, "id"), session = text(fields, "session");
        String out = text(fields, "out"), err = text(fields, "err");
        // Session ownership needs a valid ID; the request handler validates the clone payload.
        String cloned = fields.get("new-session") instanceof String s ? s : null;
        Set<String> statuses = status(fields);
        Pending item;
        boolean live, mismatch = false, terminal = false;
        String owner = session;
        synchronized (lock) {
            if (stopping)
                return;
            item = pending.get(id);
            if (item == null && closing)
                item = closingClones.get(id);
            if (state == State.CLOSED && (item == null || !item.cleanup && !item.cloneRequest()))
                return;
            if (item != null && session != null && item.message.get("session") instanceof String expected
                    && !session.equals(expected)) {
                mismatch = true;
                item = null;
            }
            if (owner == null && item != null)
                owner = (String) item.message.get("session");
            live = state != State.CLOSED;
            if (item != null && !item.terminal) {
                if (cloned != null && item.cloneRequest()) {
                    if (item.allocatedSession != null && !item.allocatedSession.equals(cloned))
                        throw new IOException("nREPL clone changed its session ID");
                    if (item.allocatedSession == null && !ownedSessions.add(cloned))
                        throw new IOException("nREPL clone reused an owned session ID");
                    item.allocatedSession = cloned;
                    if (closing)
                        enqueueClose(cloned);
                }
                terminal = statuses.contains("done");
                if (terminal) {
                    item.terminal = true;
                    if (statuses.contains("session-closed") && item.message.get("session") instanceof String removed)
                        ownedSessions.remove(removed);
                }
            }
        }
        if (live) {
            Message message = new Message(connectionId, id, owner,
                    item != null && (!item.terminal || terminal), statuses, fields);
            dispatch(message, item, out, err, mismatch, terminal);
        } else {
            journal.trace(connectionId, false, fields);
        }
        if (terminal) {
            synchronized (lock) {
                if (state == State.CLOSED && !item.cleanup && !item.cloneRequest())
                    return;
            }
            item.request.future.complete(fields);
            boolean finished;
            synchronized (lock) {
                pending.remove(id, item);
                closingClones.remove(id, item);
                finished = closeFinished();
            }
            if (finished)
                finish();
        }
    }

    private void dispatch(Message message, Pending item, String out, String err, boolean mismatch, boolean terminal) {
        // Termination shares this monitor, so it cannot overtake an in-flight delivery.
        synchronized (delivery) {
            if (deliveryClosed || state == State.CLOSED)
                return;
            journal.trace(connectionId, false, message.fields());
            if (out != null)
                journal.output(connectionId, message.sessionId(), message.requestId(), out, false);
            if (err != null)
                journal.output(connectionId, message.sessionId(), message.requestId(), err, true);
            if (mismatch)
                journal.diagnostic(connectionId, "Ignored response whose ID and session disagree");
            call(messages, message);
            if (state != State.CLOSED && item != null && !item.abandoned && (!item.terminal || terminal) && item.response != null)
                call(item.response, message);
        }
    }

    private <T> void call(Consumer<T> listener, T event) {
        if (listener == null)
            return;
        try {
            listener.accept(event);
        }
        catch (Throwable failure) {
            journal.diagnostic(connectionId, "nREPL consumer failed");
            journal.diagnostic(connectionId, failure.getMessage());
            if (failure instanceof VirtualMachineError fatal) {
                forceClose(new IOException("nREPL consumer failed", fatal));
                throw fatal;
            }
        }
    }

    @Override
    public void close() {
        beginClose(new IOException("nREPL connection closed locally"), true);
    }

    void close(IOException reason) {
        beginClose(reason, true);
    }

    private void beginClose(IOException reason, boolean awaitReplies) {
        List<Pending> victims;
        boolean canClean;
        synchronized (lock) {
            if (stopping)
                return;
            if (closing) {
                if (!awaitReplies)
                    waitForCloseReplies = false;
                victims = List.of();
                canClean = writer != null && socket != null && !closeFinished();
            } else {
                state = State.CLOSED;
                closing = true;
                waitForCloseReplies = awaitReplies;
                closeReason = reason;
                victims = new ArrayList<>(pending.values());
                closingVictims = victims;
                for (Pending item : victims)
                    if (item.cloneRequest() && item.sent && !item.terminal)
                        closingClones.put(item.request.id(), item);
                pending.clear();
                writes.clear();
                canClean = writer != null && socket != null;
                if (canClean)
                    for (String session : ownedSessions)
                        enqueueClose(session);
            }
        }
        interrupt(connectDeadline);
        boolean cleanup = canClean;
        Thread.ofVirtual().name("nrepl-close-" + connectionId).start(() -> {
            connected.completeExceptionally(reason);
            for (Pending victim : victims)
                victim.request.future.completeExceptionally(reason);
            boolean finished;
            synchronized (lock) { finished = closeFinished(); }
            if (!cleanup || finished) {
                finish();
                return;
            }
            synchronized (lock) {
                if (stopping || closeDeadline != null)
                    return;
                closeDeadline = Thread.ofVirtual().name("nrepl-close-deadline-" + connectionId).unstarted(() -> {
                    try {
                        Thread.sleep(1000);
                        synchronized (lock) { if (stopping) return; }
                        journal.diagnostic(connectionId, "nREPL session cleanup timed out");
                        finish();
                    }
                    catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                });
                closeDeadline.start();
            }
        });
    }

    private void enqueueClose(String session) {
        if (!closeSent.add(session))
            return;
        Request request = newRequest();
        Map<String, Object> message = Map.of("op", "close", "id", request.id(), "session", session);
        Pending item = new Pending(request, message, null, true);
        pending.put(request.id(), item);
        ++closeWrites;
        if (!writes.offer(item))
            throw new IllegalStateException("Cleanup queue capacity invariant violated");
    }

    private boolean closeFinished() {
        return closing && closeWrites == 0
                && (!waitForCloseReplies || pending.isEmpty() && closingClones.isEmpty());
    }

    private void forceClose(IOException reason) {
        synchronized (lock) { if (closeReason == null) closeReason = reason; }
        finish();
    }

    private void finish() {
        Socket connection;
        IOException reason;
        List<Pending> victims;
        synchronized (lock) {
            if (stopping)
                return;
            stopping = true;
            state = State.CLOSED;
            closing = false;
            reason = closeReason == null ? new IOException("nREPL connection terminated") : closeReason;
            victims = new ArrayList<>(pending.values());
            victims.addAll(closingVictims);
            pending.clear();
            closingClones.clear();
            closingVictims = List.of();
            ownedSessions.clear();
            closeSent.clear();
            writes.clear();
            connection = socket;
            socket = null;
        }
        if (connection != null) {
            try { connection.close(); }
            catch (IOException failure) { journal.diagnostic(connectionId, failure.getMessage()); }
        }
        interrupt(reader);
        interrupt(writer);
        interrupt(connectDeadline);
        interrupt(closeDeadline);
        connected.completeExceptionally(reason);
        for (Pending item : victims)
            item.request.future.completeExceptionally(reason);
        journal.diagnostic(connectionId, reason.getMessage());
        try {
            synchronized (delivery) {
                deliveryClosed = true;
                Consumer<Closed> listener = termination;
                messages = null;
                termination = null;
                call(listener, new Closed(connectionId, reason));
            }
        }
        finally { closed.complete(null); }
    }

    private static void interrupt(Thread thread) {
        if (thread != null && thread != Thread.currentThread())
            thread.interrupt();
    }

    private static IOException asIOException(Throwable failure) {
        return failure instanceof IOException io ? io : new IOException("nREPL connection failed", failure);
    }
}
