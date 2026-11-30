/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

final class FakeNreplServer implements AutoCloseable {
    static final String USER = "user-session";
    static final String TOOL = "tool-session";

    /** The tooling session of a replacement generation: {@link #TOOL} first, then each fresh clone. */
    static String tool(int generation) {
        return generation == 1 ? TOOL : "tool-session-" + generation;
    }

    private final ServerSocket server;
    private final Thread reader;
    private final boolean automaticHandshake;
    private final Object writeLock = new Object();
    private final ArrayBlockingQueue<Map<String, Object>> requests = new ArrayBlockingQueue<>(512);
    private final CountDownLatch accepted = new CountDownLatch(1);
    private final CountDownLatch disconnected = new CountDownLatch(1);
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final Set<String> closedSessions = ConcurrentHashMap.newKeySet();
    volatile Set<String> operations = Set.of("clone", "describe", "eval", "load-file", "stdin", "interrupt", "close");
    volatile boolean listOperations;
    volatile boolean namespaceMetadata = true;
    volatile boolean acknowledgeClose = true;
    volatile boolean answerDescribe = true; // false leaves describe replies to the test
    /** Namespaces the fake runtime knows; a scoped eval of one not listed answers namespace-not-found. */
    volatile Set<String> namespaces = Set.of("user");
    /** When true, eval answers itself (strict {@code :ns} like nREPL ≥1.0); false leaves replies to the test. */
    volatile boolean answerEvals;
    /** When true, completion ops answer immediately; false leaves every reply to the test. */
    volatile boolean answerCompletions = true;
    /** Candidates the automatic completion replies return, whatever the prefix or namespace. */
    volatile List<Object> completionCandidates = List.of();
    private volatile Socket socket;
    private volatile OutputStream output;
    private volatile boolean closing;
    private int clones;

    FakeNreplServer() throws IOException { this(true); }

    FakeNreplServer(boolean automaticHandshake) throws IOException {
        this.automaticHandshake = automaticHandshake;
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        reader = Thread.ofVirtual().name("fake-nrepl").start(this::read);
    }

    NreplConnection.Endpoint endpoint() {
        return new NreplConnection.Endpoint("127.0.0.1", server.getLocalPort());
    }

    @SuppressWarnings("unchecked")
    private void read() {
        try {
            socket = server.accept();
            socket.setTcpNoDelay(true);
            output = new BufferedOutputStream(socket.getOutputStream(), 64 * 1024);
            BufferedInputStream input = new BufferedInputStream(socket.getInputStream(), 64 * 1024);
            accepted.countDown();
            while (true) {
                Object value = Bencode.read(input);
                if (value == null)
                    return;
                Map<String, Object> request = (Map<String, Object>) value;
                if (!requests.offer(request))
                    throw new IOException("Fake-server request queue overflow");
                String op = (String) request.get("op");
                if (automaticHandshake && op.equals("clone")) {
                    ++clones;
                    send(reply(request, Map.of("new-session", clones == 1 ? USER : tool(clones - 1), "status", List.of("done"))));
                } else if (automaticHandshake && answerDescribe && op.equals("describe")) {
                    Object ops;
                    if (listOperations) {
                        ops = new ArrayList<>(operations);
                    } else {
                        Map<String, Object> descriptions = new HashMap<>();
                        for (String operation : operations)
                            descriptions.put(operation, Map.of());
                        ops = descriptions;
                    }
                    Map<String, Object> description = new HashMap<>();
                    description.put("ops", ops);
                    description.put("status", List.of("done"));
                    if (namespaceMetadata)
                        description.put("aux", Map.of("current-ns", request.get("session").equals(USER) ? "start-user" : "start-tool"));
                    send(reply(request, description));
                } else if (op.equals("close")) {
                    closedSessions.add((String) request.get("session"));
                    if (acknowledgeClose)
                        send(reply(request, Map.of("status", List.of("session-closed", "done"))));
                } else if (op.equals("eval") && answerEvals) {
                    String scoped = (String) request.get("ns");
                    if (scoped != null && !namespaces.contains(scoped)) {
                        send(reply(request, Map.of("status", List.of("error", "namespace-not-found", "done"), "ns", scoped)));
                        continue;
                    }
                    Map<String, Object> answer = new HashMap<>();
                    answer.put("value", "true");
                    answer.put("status", List.of("done"));
                    if (scoped != null)
                        answer.put("ns", scoped);
                    send(reply(request, answer));
                } else if (answerCompletions && (op.equals("cider/complete") || op.equals("complete") || op.equals("completions"))) {
                    send(reply(request, Map.of("completions", new ArrayList<>(completionCandidates), "status", List.of("done"))));
                }
            }
        }
        catch (Throwable error) {
            if (!closing && !(error instanceof IOException) && (socket == null || !socket.isClosed()))
                failure.set(error);
        }
        finally {
            accepted.countDown();
            disconnected.countDown();
        }
    }

    static Map<String, Object> reply(Map<String, Object> request, Map<String, Object> fields) {
        Map<String, Object> response = new HashMap<>(fields);
        response.put("id", request.get("id"));
        if (request.containsKey("session"))
            response.put("session", request.get("session"));
        return response;
    }

    /** The next request of any operation, in wire order. */
    Map<String, Object> next() throws Exception {
        Map<String, Object> request = requests.poll(5, TimeUnit.SECONDS);
        if (request == null)
            throw new AssertionError("Missing request; server failure=" + failure.get());
        return request;
    }

    /** The next request of any operation within the window, or null; nothing may have arrived. */
    Map<String, Object> poll(long millis) throws InterruptedException {
        return requests.poll(millis, TimeUnit.MILLISECONDS);
    }

    /** Fails when any non-handshake request arrives within the window; proves nothing more was sent. */
    void assertQuiet(long millis) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (true) {
            Map<String, Object> request = requests.poll(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (request == null)
                return;
            String op = (String) request.get("op");
            if (!op.equals("clone") && !op.equals("describe"))
                throw new AssertionError("Unexpected " + op + " request: " + request);
        }
    }

    Map<String, Object> next(String operation) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (true) {
            Map<String, Object> request = requests.poll(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (request == null)
                throw new AssertionError("Missing " + operation + " request; server failure=" + failure.get());
            if (request.get("op").equals(operation))
                return request;
        }
    }

    private void awaitAccepted() throws IOException {
        try {
            if (!accepted.await(5, TimeUnit.SECONDS) || output == null)
                throw new IOException("Fake-server connection was not accepted", failure.get());
        }
        catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException(error);
        }
    }

    void send(Map<String, Object> response) throws IOException {
        awaitAccepted();
        synchronized (writeLock) {
            Bencode.write(output, response);
            output.flush();
        }
    }

    void raw(byte[] response, boolean oneByteChunks) throws IOException {
        awaitAccepted();
        synchronized (writeLock) {
            if (oneByteChunks) {
                for (byte value : response) {
                    output.write(value & 0xff);
                    output.flush();
                }
            } else {
                output.write(response);
                output.flush();
            }
        }
    }

    void burst(Map<String, Object> response, int count, Map<String, Object> terminal) throws IOException {
        awaitAccepted();
        synchronized (writeLock) {
            for (int i = 0; i < count; ++i)
                Bencode.write(output, response);
            Bencode.write(output, terminal);
            output.flush();
        }
    }

    Set<String> closedSessions() { return Set.copyOf(closedSessions); }

    void disconnect() throws IOException {
        Socket connection = socket;
        if (connection != null)
            connection.close();
    }

    void awaitDisconnected() throws InterruptedException {
        if (!disconnected.await(5, TimeUnit.SECONDS))
            throw new AssertionError("Client did not close the socket");
    }

    void assertHealthy() {
        if (failure.get() != null)
            throw new AssertionError("Fake nREPL server failed", failure.get());
    }

    @Override
    public void close() throws Exception {
        closing = true;
        server.close();
        disconnect();
        reader.join(Duration.ofSeconds(5));
        assertHealthy();
    }
}
