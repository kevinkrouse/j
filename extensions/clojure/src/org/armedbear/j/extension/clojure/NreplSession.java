/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
    public enum Kind { OUT, ERR, VALUE, ERROR, NEED_INPUT, NAMESPACE, DIALECT, DONE, DISCONNECTED }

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
        private final Dialect dialect;
        private final CompletionStage<Reply> result;

        private Request(String id, Dialect dialect, CompletableFuture<Reply> result) {
            this.id = id;
            this.dialect = dialect;
            this.result = result.minimalCompletionStage();
        }

        public String id() { return id; }
        /**
         * The classified dialect this request was routed under when it was
         * dispatched: its session's, or for namespace setup the user's.
         */
        public Dialect dialect() { return dialect; }
        public CompletionStage<Reply> result() { return result; }
    }

    private enum Operation { CLONE, DESCRIBE, MIDDLEWARE, EVAL, LOAD, STDIN, INTERRUPT }

    private static final class Peer {
        String id;
        String namespace;
        long dispatched;   // count of dispatched requests that may move the persistent namespace
        long namespaceSeq; // dispatch order of the newest applied namespace observation
        String waiting;
        String submittedInputFor; // Preserve the blocked eval if queued stdin fails.
        Dialect dialect = Dialect.UNKNOWN;
        boolean declared; // dialect came from cljSetSessionDialect, not classification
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
        // Dispatch order for a request whose reply may set the persistent
        // namespace; an older reply never overwrites a newer observation.
        long seq = -1;
        final StringBuilder stderr; // namespace setup only: the tail of this request's err stream
        boolean stderrTruncated;

        Pending(Role role, Operation operation, boolean explicitNamespace, boolean keepStderr) {
            this.role = role;
            this.operation = operation;
            this.explicitNamespace = explicitNamespace;
            this.stderr = keepStderr ? new StringBuilder() : null;
        }

        void control(String key, Object value) {
            if (value != null) {
                if (control == null)
                    control = new HashMap<>();
                control.put(key, value);
            }
        }

        /** Keeps at most the last {@link #SETUP_STDERR_LIMIT} characters, where a failed require reports. */
        void stderr(String text) {
            if (text.length() >= SETUP_STDERR_LIMIT) {
                stderrTruncated |= text.length() > SETUP_STDERR_LIMIT || !stderr.isEmpty();
                stderr.setLength(0);
                stderr.append(text, text.length() - SETUP_STDERR_LIMIT, text.length());
                return;
            }
            stderr.append(text);
            int excess = stderr.length() - SETUP_STDERR_LIMIT;
            if (excess > 0) {
                stderr.delete(0, excess);
                stderrTruncated = true;
            }
        }

        Reply reply() {
            Map<String, Object> data = control == null ? Map.of() : control;
            if (stderr != null && !stderr.isEmpty()) {
                data = new HashMap<>(data);
                data.put("err", (stderrTruncated ? "\u2026" : "") + stderr);
            }
            return new Reply(status, data, value, exception, error, interrupted);
        }

        boolean internal() { return operation == Operation.CLONE || operation == Operation.DESCRIBE || operation == Operation.MIDDLEWARE; }
    }

    /** The stderr a namespace setup reply keeps to explain a failure; the stream itself is unbounded. */
    static final int SETUP_STDERR_LIMIT = 4096;

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    private final Object lock = new Object();
    private final NreplJournal journal;
    private final EnumMap<Role, Peer> peers = new EnumMap<>(Role.class);
    private final CompletableFuture<NreplSession> ready = new CompletableFuture<>();
    private final CompletionStage<NreplSession> readyView = ready.minimalCompletionStage();
    private volatile State state = State.CONNECTING;
    private volatile Set<String> capabilities = Set.of();
    private RuntimeProfile runtimeProfile;
    private final EndpointSource endpointSource;
    private boolean detectedSwitchCapability;
    private boolean middlewareInspected;
    private NreplConnection connection;
    private Consumer<Event> events;
    private Thread handshakeDeadline;

    private NreplSession(RuntimeProfile profile, EndpointSource source, NreplJournal journal, Consumer<Event> events) {
        this.runtimeProfile = Objects.requireNonNull(profile);
        this.endpointSource = Objects.requireNonNull(source);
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
        return connect(endpoint, timeout, RuntimeProfile.AUTO, EndpointSource.GENERIC, journal, events);
    }

    public static NreplSession connect(NreplConnection.Endpoint endpoint, Duration timeout,
            RuntimeProfile profile, EndpointSource source, NreplJournal journal, Consumer<Event> events) {
        long milliseconds = timeout.toMillis();
        if (milliseconds < 1 || milliseconds > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Handshake timeout is outside socket timeout range");
        NreplSession session = new NreplSession(profile, source, journal, events);
        session.connection = NreplConnection.connect(endpoint, timeout, journal, session::output, session::terminated);
        session.start((int) milliseconds);
        return session;
    }

    public NreplConnection.Endpoint endpoint() { return connection.endpoint(); }
    public String connectionId() { return connection.connectionId(); }
    public State state() { return state; }
    public Set<String> capabilities() { return capabilities; }
    public CompletionStage<NreplSession> ready() { return readyView; }

    public Dialect dialect(Role role) {
        synchronized (lock) { return peers.get(Objects.requireNonNull(role)).dialect; }
    }

    /** True when the dialect came from {@code cljSetSessionDialect}, not classification. */
    public boolean dialectDeclared(Role role) {
        synchronized (lock) { return peers.get(Objects.requireNonNull(role)).declared; }
    }

    public RuntimeProfile runtimeProfile() {
        synchronized (lock) { return runtimeProfile; }
    }

    public EndpointSource endpointSource() { return endpointSource; }

    /**
     * Classification inputs in order: the user's profile, the endpoint's source,
     * CLJS middleware named by {@code ls-middleware}, then CLJS operations in
     * {@code describe}. Only an auto endpoint without any signal is CLJ-only.
     */
    private boolean switchCapable() {
        return switch (runtimeProfile) {
            case CLJ -> false;
            case SWITCH_CAPABLE -> true;
            // An advertised ls-middleware that failed leaves the endpoint unestablished.
            case AUTO -> endpointSource.switchCapableByConstruction() || detectedSwitchCapability
                    || !middlewareInspected;
        };
    }

    /**
     * Applies the endpoint classification to every session: CLJ-only sessions
     * are CLJ; a newly switch-capable session is UNKNOWN until verified or
     * declared, while one that already was keeps its verification state.
     */
    private void classify(boolean wasSwitchCapable) {
        boolean switchCapable = switchCapable();
        for (Peer peer : peers.values()) {
            if (!switchCapable)
                peer.dialect = Dialect.CLJ;
            else if (!wasSwitchCapable)
                peer.dialect = Dialect.UNKNOWN;
            else
                continue;
            peer.declared = false;
        }
    }

    /** Reclassifies without reconnecting, so {@code *1}, {@code *e} and session state survive. */
    public void setRuntimeProfile(RuntimeProfile profile) {
        Objects.requireNonNull(profile);
        synchronized (lock) {
            boolean wasSwitchCapable = switchCapable();
            runtimeProfile = profile;
            classify(wasSwitchCapable);
        }
        notifyDialect(Role.USER);
        notifyDialect(Role.TOOLING);
    }

    /** Records the user's declaration; it lasts until the next request that could switch the evaluator. */
    public void declareSessionDialect(Role role, Dialect dialect) {
        if (dialect == null || dialect == Dialect.UNKNOWN)
            throw new IllegalArgumentException("Declare clj or cljs");
        synchronized (lock) {
            if (state != State.READY)
                throw new IllegalStateException("nREPL session is not ready");
            Peer peer = peers.get(Objects.requireNonNull(role));
            peer.dialect = dialect;
            peer.declared = true;
        }
        notifyDialect(role);
    }

    /**
     * Runs the supported observation of the session's dialect, returning why it
     * remains unverified. Verification never evaluates a probe in the target
     * session, which would shift {@code *1/*2/*3} and {@code *e}, and never reads
     * the tooling session's evaluator as the user's. No target-session inspection
     * adapter exists before CLJS support, so an UNKNOWN session stays UNKNOWN.
     */
    public Optional<String> verifySession(Role role) {
        synchronized (lock) {
            if (state != State.READY)
                return Optional.of("nREPL session is not ready");
            return peers.get(Objects.requireNonNull(role)).dialect == Dialect.UNKNOWN
                    ? Optional.of("No supported adapter can observe this session's dialect; "
                            + "declare it with cljSetSessionDialect clj|cljs")
                    : Optional.empty();
        }
    }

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

    /**
     * One automatic namespace-setup evaluation on the tooling session. It is
     * gated on the user session's current dialect, the target of the source
     * it prepares, in the same lock section that dispatches it, so a dialect
     * change cannot slip between gate and send; the tooling session's own
     * classification is no observation of the user's and is not consulted.
     * Like automatic routing it also refuses {@code .cljs} source. It names
     * its {@code :ns} explicitly — {@code user} unless the evaluation names
     * another — so the user session's namespace, prompt and dialect evidence
     * are untouched. Its reply keeps a bounded server stderr diagnostic under
     * {@code err} to explain a failed require.
     */
    Request evalNamespaceSetup(Evaluation evaluation) {
        Map<String, Object> message = evalMessage(evaluation);
        message.putIfAbsent("ns", "user");
        return send(Role.TOOLING, Operation.EVAL, message, false, true, cljsSource(evaluation.file()), true);
    }

    private static String dialectRefusal(Peer peer) {
        return "Session dialect is " + peer.dialect.label()
                + "; verify it with cljVerifySession or declare it with cljSetSessionDialect clj|cljs";
    }

    public Request eval(Role role, Evaluation evaluation) {
        return eval(role, evaluation, false);
    }

    public Request evalSource(Role role, Evaluation evaluation) {
        return eval(role, evaluation, true);
    }

    private Request eval(Role role, Evaluation evaluation, boolean automatic) {
        Map<String, Object> message = evalMessage(evaluation);
        // Tooling requests never inherit a namespace left by an earlier query or setup.
        if (role == Role.TOOLING)
            message.putIfAbsent("ns", "user");
        return send(role, Operation.EVAL, message, false, automatic, cljsSource(evaluation.file()), false, -1);
    }

    private static Map<String, Object> evalMessage(Evaluation evaluation) {
        Map<String, Object> message = message("eval");
        message.put("code", evaluation.code());
        message.put("line", (long) evaluation.line());
        // Editor columns are zero-based; nREPL reader columns are one-based.
        message.put("column", (long) evaluation.column() + 1);
        if (evaluation.namespace() != null)
            message.put("ns", evaluation.namespace());
        if (evaluation.file() != null)
            message.put("file", evaluation.file());
        return message;
    }

    public Request loadFile(Role role, String source, String path, String name) {
        return loadFile(role, source, path, name, false);
    }

    public Request loadFileSource(Role role, String source, String path, String name) {
        return loadFile(role, source, path, name, true);
    }

    private Request loadFile(Role role, String source, String path, String name, boolean automatic) {
        Map<String, Object> message = message("load-file");
        message.put("file", Objects.requireNonNull(source));
        if (path != null)
            message.put("file-path", path);
        if (name != null)
            message.put("file-name", name);
        return send(role, Operation.LOAD, message, false, automatic, cljsSource(path) || cljsSource(name), false);
    }

    private static boolean cljsSource(String filename) {
        return filename != null && filename.toLowerCase(Locale.ROOT).endsWith(".cljs");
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
        return send(role, operation, message, internal, false, false, false);
    }

    /**
     * The shared request layer. Before CLJS session selection exists, any
     * eval/load of {@code .cljs} source is refused; automatic file routing also
     * requires a CLJ session. Every accepted eval/load on a switch-capable
     * endpoint invalidates that session's verification at dispatch. A {@code
     * setup} request is gated on the user session's dialect, the target of
     * the source it prepares, never on the tooling session's own
     * classification, and keeps its bounded stderr for the reply.
     */
    private Request send(Role role, Operation operation, Map<String, Object> message, boolean internal,
            boolean automatic, boolean cljsSource, boolean setup) {
        return send(role, operation, message, internal, automatic, cljsSource, setup, -1);
    }

    /** {@code describeSeq}, when not negative, is the dispatch order a describe's namespace answer counts as. */
    private Request send(Role role, Operation operation, Map<String, Object> message, boolean internal,
            boolean automatic, boolean cljsSource, boolean setup, long describeSeq) {
        Objects.requireNonNull(role);
        Pending item = new Pending(role, operation, message.containsKey("ns"), setup);
        NreplConnection.Request raw;
        boolean dialectChanged = false;
        Dialect dispatched;
        String inputTarget;
        synchronized (lock) {
            Peer peer = peers.get(role);
            Peer gated = setup ? peers.get(Role.USER) : peer;
            dispatched = gated.dialect;
            inputTarget = operation == Operation.STDIN ? peer.waiting : null;
            String op = (String) message.get("op");
            IOException failure = null;
            if (state == State.CLOSED)
                failure = new IOException("nREPL session is closed");
            else if (!internal && state != State.READY)
                failure = new IOException("nREPL handshake is not complete");
            else if (cljsSource)
                failure = new IOException("ClojureScript runtime operations need a selected CLJS session, "
                        + "which is not supported yet; local editing remains available");
            else if (!internal && !peer.capabilities.contains(op))
                failure = new IOException("nREPL session does not advertise " + op);
            else if (operation != Operation.CLONE && peer.id == null)
                failure = new IOException("nREPL session has not been cloned");
            else if (automatic && gated.dialect != Dialect.CLJ)
                failure = new IOException(dialectRefusal(gated));
            if (failure == null) {
                if (operation != Operation.CLONE)
                    message.put("session", peer.id);
                raw = connection.request(message, response -> response(item, response));
                if (raw.accepted()) {
                    if ((operation == Operation.EVAL || operation == Operation.LOAD)
                            && switchCapable() && peer.dialect != Dialect.UNKNOWN) {
                        // A declaration lasts only until the next request that
                        // could switch the evaluator, like any verification.
                        peer.dialect = Dialect.UNKNOWN;
                        peer.declared = false;
                        dialectChanged = true;
                    }
                    if (operation == Operation.STDIN) {
                        if (inputTarget != null)
                            peer.submittedInputFor = inputTarget;
                        peer.waiting = null;
                    } else if (operation == Operation.LOAD) {
                        // JVM load-file suppresses :ns; describe observes the target afterward.
                        item.seq = ++peer.dispatched;
                        peer.namespace = null;
                        peer.namespaceSeq = item.seq;
                    } else if (operation == Operation.EVAL && !item.explicitNamespace) {
                        item.seq = ++peer.dispatched;
                    } else if (operation == Operation.DESCRIBE) {
                        item.seq = describeSeq >= 0 ? describeSeq : peer.dispatched;
                    }
                }
            } else {
                raw = connection.rejected(failure);
            }
        }
        if (dialectChanged)
            notifyDialect(role);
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
                describe(role, item.seq);
        });
        return new Request(raw.id(), dispatched, item.result);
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
        CompletableFuture.allOf(user, tooling).thenCompose(ignored -> inspectMiddleware()).whenComplete((ignored, failure) -> {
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
                    detectedSwitchCapability |= cljsSignal(capabilities);
                    classify(false);
                    state = State.READY;
                    accepted = true;
                }
            }
            if (accepted) {
                interruptDeadline();
                notifyDialect(Role.USER);
                notifyDialect(Role.TOOLING);
                ready.complete(this);
            }
        });
    }

    /**
     * Asks {@code ls-middleware} on the tooling session, a non-evaluating
     * operation, regardless of profile so switching back to auto needs no
     * reconnect. Piggieback's descriptor handles no ops, so describe alone
     * cannot reveal it.
     */
    private CompletionStage<Void> inspectMiddleware() {
        synchronized (lock) {
            if (!peers.get(Role.TOOLING).capabilities.contains("ls-middleware")) {
                middlewareInspected = true;
                return CompletableFuture.completedFuture(null);
            }
        }
        return send(Role.TOOLING, Operation.MIDDLEWARE, message("ls-middleware"), true).result()
                .handle((reply, failure) -> {
                    synchronized (lock) {
                        if (failure == null && !reply.error() && reply.data().containsKey("middleware")) {
                            middlewareInspected = true;
                            detectedSwitchCapability |= cljsSignal(reply.data().get("middleware"));
                        }
                    }
                    return null;
                });
    }

    /** Known CLJS middleware (piggieback, shadow-cljs, figwheel) and CLJS operation names. */
    private static final List<String> CLJS_MARKERS = List.of("piggieback", "shadow.cljs.devtools.server.nrepl",
            "shadow-cljs", "figwheel", "cljs-eval");

    private static boolean cljsSignal(Object value) {
        if (value instanceof String text) {
            String lower = text.toLowerCase(Locale.ROOT);
            if (lower.startsWith("cljs/"))
                return true;
            for (String marker : CLJS_MARKERS)
                if (lower.contains(marker))
                    return true;
            return false;
        }
        if (value instanceof Iterable<?> values) {
            for (Object item : values)
                if (cljsSignal(item))
                    return true;
        } else if (value instanceof Map<?, ?> values) {
            for (Map.Entry<?, ?> item : values.entrySet())
                if (cljsSignal(item.getKey()) || cljsSignal(item.getValue()))
                    return true;
        }
        return false;
    }

    /** A supported adapter's CLJS signature in an eval response or error. */
    private static boolean cljsResponse(String value, String exception) {
        return exception != null && exception.startsWith("cljs.")
                || value != null && value.startsWith("#object[cljs.");
    }

    /** Operation names from a describe reply, never its descriptions, whose docs may mention CLJS. */
    private static Set<String> operationNames(Object advertised) {
        Iterable<?> operations = advertised instanceof Map<?, ?> map ? map.keySet()
                : advertised instanceof List<?> list ? list : List.of();
        HashSet<String> names = new HashSet<>();
        for (Object operation : operations)
            if (operation instanceof String name)
                names.add(name);
        return names;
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
        return describe(role, -1);
    }

    /**
     * A describe after a load answers for the load's place in dispatch order,
     * so it cannot overwrite a namespace an unscoped eval sent after the load
     * already reported.
     */
    private Request describe(Role role, long seq) {
        return send(role, Operation.DESCRIBE, message("describe"), true, false, false, false, seq);
    }

    /** Applies a persistent namespace observation unless a later-dispatched one already answered; caller holds the lock. */
    private static boolean observe(Peer peer, Pending item, String namespace) {
        if (item.seq < peer.namespaceSeq)
            return false;
        peer.namespace = namespace;
        peer.namespaceSeq = item.seq;
        return true;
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
            boolean persistent = false, needInput, dialectChanged = false, reclassified = false;
            synchronized (lock) {
                if (state == State.CLOSED)
                    return;
                Peer peer = peers.get(item.role);
                item.status = message.status();
                if (item.stderr != null && fields.get("err") instanceof String err)
                    item.stderr(err);
                if (item.operation == Operation.CLONE) {
                    String cloned = text(fields, "new-session");
                    if (cloned != null)
                        peer.id = cloned;
                } else if (item.operation == Operation.DESCRIBE) {
                    item.control("ops", fields.get("ops"));
                    item.control("aux", fields.get("aux"));
                    item.control("versions", fields.get("versions"));
                    if (fields.get("aux") instanceof Map<?, ?> aux && aux.get("current-ns") instanceof String current) {
                        observed = current;
                        persistent = observe(peer, item, current);
                    }
                    if (state == State.READY) {
                        // A later describe (after load) refreshes capabilities. Merge rather
                        // than replace: a bare descriptor must not shrink what was advertised.
                        Set<String> names = operationNames(fields.get("ops"));
                        if (!peer.capabilities.containsAll(names)) {
                            HashSet<String> merged = new HashSet<>(peer.capabilities);
                            merged.addAll(names);
                            peer.capabilities = Set.copyOf(merged);
                            merged.addAll(capabilities);
                            capabilities = Set.copyOf(merged);
                            boolean wasSwitchCapable = switchCapable();
                            detectedSwitchCapability |= cljsSignal(names);
                            if (switchCapable() != wasSwitchCapable) {
                                classify(wasSwitchCapable);
                                reclassified = true;
                            }
                        }
                    }
                } else if (item.operation == Operation.MIDDLEWARE) {
                    item.control("middleware", fields.get("middleware"));
                } else if (namespace != null && item.operation == Operation.EVAL) {
                    observed = namespace;
                    persistent = !item.explicitNamespace && observe(peer, item, namespace);
                }
                if (value != null)
                    item.value = value;
                if (exception != null) {
                    item.exception = exception;
                    item.error = true;
                }
                // A CLJS signature contradicts a CLJ classification; a CLJS declaration stays.
                if ((item.operation == Operation.EVAL || item.operation == Operation.LOAD)
                        && peer.dialect == Dialect.CLJ && cljsResponse(value, exception)) {
                    peer.dialect = Dialect.UNKNOWN;
                    peer.declared = false;
                    dialectChanged = true;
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
            if (reclassified) {
                notifyDialect(Role.USER);
                notifyDialect(Role.TOOLING);
            } else if (dialectChanged)
                notifyDialect(item.role);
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

    private void notifyDialect(Role role) {
        Consumer<Event> listener;
        Event event;
        synchronized (lock) {
            if (state != State.READY || events == null)
                return;
            Peer peer = peers.get(role);
            listener = events;
            event = new Event(connectionId(), peer.id, null, role, Kind.DIALECT, peer.dialect.label(), false);
        }
        deliver(listener, event);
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
