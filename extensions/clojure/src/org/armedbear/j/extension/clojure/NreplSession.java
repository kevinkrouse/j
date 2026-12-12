/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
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
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCandidate;
import org.armedbear.j.CompletionCommands;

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
            Kind kind, String text, boolean persistentNamespace, BooleanSupplier discarded) {
        public Event(String connectionId, String sessionId, String requestId, Role role,
                Kind kind, String text, boolean persistentNamespace) {
            this(connectionId, sessionId, requestId, role, kind, text, persistentNamespace, null);
        }

        /** Check when consuming the event: a value may have waited in a console queue. */
        boolean isDiscarded() {
            return discarded != null && discarded.getAsBoolean();
        }
    }

    public record Reply(Set<String> status, Map<String, Object> data, String value,
            String exception, boolean error, boolean interrupted) {
        public Reply {
            status = Set.copyOf(status);
            data = Map.copyOf(data);
        }
    }

    /** The completion target namespace does not exist on the runtime; completion stays local. */
    public static final class MissingCompletionNamespace extends IOException {
        public MissingCompletionNamespace(String namespace) {
            super(namespace + ": namespace not found");
        }
    }

    private static final class StaleCompletionRoute extends IOException {}

    public static final class Request {
        private final String id;
        private final String sessionId;
        private final Dialect dialect;
        private final CompletionStage<Reply> result;
        private final BooleanSupplier discard;

        private Request(String id, String sessionId, Dialect dialect, CompletableFuture<Reply> result) {
            this(id, sessionId, dialect, result, () -> false);
        }

        private Request(String id, String sessionId, Dialect dialect, CompletableFuture<Reply> result,
                BooleanSupplier discard) {
            this.id = id;
            this.sessionId = sessionId;
            this.dialect = dialect;
            this.result = result.minimalCompletionStage();
            this.discard = discard;
        }

        public String id() { return id; }
        /** The server session this request was sent on; null when it was refused before dispatch. */
        public String sessionId() { return sessionId; }
        /**
         * The classified dialect this request was routed under when it was
         * dispatched: its session's, or for namespace setup the user's.
         */
        public Dialect dialect() { return dialect; }
        public CompletionStage<Reply> result() { return result; }
        /**
         * Keeps this request's remaining values out of the REPL, as a
         * replaced CLJS build's are; a value the REPL already shows stays.
         * True unless the request was refused before dispatch.
         */
        public boolean discard() { return discard.getAsBoolean(); }
    }

    /**
     * One inspector rendering: the server's EDN-valued document, unread, and
     * its navigation path from the root, null when the server sends none.
     * The connection, user session and generation identify the server-side
     * inspector state it shows; only the newest is current.
     */
    public record Inspection(String connectionId, String sessionId, long generation, String rendering, String path) {
        public Inspection {
            Objects.requireNonNull(connectionId);
            Objects.requireNonNull(sessionId);
            Objects.requireNonNull(rendering);
        }
    }

    /**
     * An inspector start: its user eval request, returned before anything can
     * ask for input so the caller can register it, and its rendering.
     */
    public record InspectionStart(Request request, CompletionStage<Inspection> result) {}

    private enum Operation {
        CLONE, DESCRIBE, MIDDLEWARE, EVAL, LOAD, STDIN, INTERRUPT, PROBE, COMPLETION, DOCUMENTATION, ELDOC, JAVA,
        MACROEXPAND, INSPECT, RUNTIME_ACTION, RUNTIME_CONTROL, CLJS_SELECT;

        boolean runsCode() {
            return this == EVAL || this == LOAD || this == RUNTIME_ACTION;
        }

        boolean scopedTooling() {
            return this == PROBE || this == COMPLETION || this == DOCUMENTATION || this == ELDOC || this == JAVA
                    || this == MACROEXPAND;
        }
    }

    sealed interface CljsSelection permits Peer {}

    private static final class Peer implements CljsSelection {
        final Role role;
        String id;
        String namespace;
        long dispatched;   // count of dispatched requests that may move the persistent namespace
        long namespaceSeq; // dispatch order of the newest applied namespace observation
        String waiting;
        Pending submittedInput; // A failed stdin can reopen only its own input prompt.
        Dialect dialect = Dialect.UNKNOWN;
        boolean declared; // dialect came from cljSetSessionDialect, not classification
        boolean babashka;
        boolean prettyPrinter;
        Set<String> capabilities = Set.of();

        // The CLJS route: a clone shadow-cljs switched to one build. It reports
        // as the user's role but never moves the user's namespace or dialect.
        final boolean cljsRoute;

        Peer(Role role) { this(role, false); }

        Peer(Role role, boolean cljsRoute) {
            this.role = role;
            this.cljsRoute = cljsRoute;
        }
    }

    private static final List<String> DOCUMENTATION_FIELDS = List.of("ns", "name", "arglists-str", "forms-str", "doc");
    private static final Set<String> RUNTIME_ACTION_ENVELOPE =
            Set.of("id", "session", "status", "out", "err", "value", "ns", "ex", "root-ex");
    private static final int LOCATION_TEXT_LIMIT = 4096;
    private static final Map<String, Object> INTERACTIVE_PRINT = Map.of(
            "nrepl.middleware.print/print", "nrepl.util.print/pprint",
            "nrepl.middleware.print/options", Map.of("right-margin", 80L),
            "nrepl.middleware.print/stream?", List.of(),
            // The server can count UTF-16 units; leave room for UTF-8 and the bencode envelope.
            "nrepl.middleware.print/quota", 1L << 20);

    private static final List<String> SIGNATURE_FIELDS = List.of("name", "ns", "member", "arglists-str", "forms-str");
    private static final int SIGNATURE_TEXT_LIMIT = 1024;

    private static final class Pending {
        final Role role;
        final Operation operation;
        // The peer this request was dispatched on; a retired peer keeps its own
        // bookkeeping, so responses must never be routed through peers.get(role).
        Peer peer;
        String inputTarget;
        final boolean explicitNamespace;
        final boolean namespaceSetup;
        final CompletableFuture<Reply> result = new CompletableFuture<>();
        Map<String, Object> control;
        String value;
        String exception;
        boolean error;
        boolean interrupted;
        boolean missingNamespace;
        Set<String> status = Set.of();
        // Dispatch order for a request whose reply may set the persistent
        // namespace; an older reply never overwrites a newer observation.
        long seq = -1;
        final StringBuilder stderr; // namespace setup and CLJS only: the tail of this request's err stream
        boolean stderrTruncated;
        List<Object> completionItems; // completion only: candidates streamed by reply messages
        // Inspector start or navigation only: each reply's value is a whole
        // rendering, never printed output; the newest wins, as the server's
        // inspector holds the last value of a multi-form eval. The generation
        // is the session's inspection token this request was dispatched under.
        boolean inspector;
        String rendering;
        String inspectorPath;
        long generation = -1;
        // A discard suppresses both future values and ones already queued for a console.
        volatile boolean discarded;
        // CLJS route only: a failure diagnostic after the newest value, and shadow's worker-exit frame.
        String lateFailure;
        boolean workerExit;

        Pending(Role role, Operation operation, boolean explicitNamespace, boolean namespaceSetup, boolean keepStderr) {
            this.role = role;
            this.operation = operation;
            this.explicitNamespace = explicitNamespace;
            this.namespaceSetup = namespaceSetup;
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
            Map<String, Object> data = control == null ? new HashMap<>() : new HashMap<>(control);
            if (missingNamespace && !status.contains("namespace-not-found")) {
                var combined = new HashSet<>(status);
                combined.add("namespace-not-found");
                status = Set.copyOf(combined);
            }
            if (completionItems != null)
                data.put("completions", List.copyOf(completionItems));
            if (inspector) {
                if (rendering != null)
                    data.put("rendering", rendering);
                if (inspectorPath != null)
                    data.put("path", inspectorPath);
                data.put("inspection", generation);
            }
            if (stderr != null && !stderr.isEmpty())
                data.put("err", (stderrTruncated ? "\u2026" : "") + stderr);
            return new Reply(status, data, value, exception, error, interrupted);
        }

        /**
         * Event-silent requests. Inspector navigation answers only its stage; an
         * inspector-starting eval is a user eval and keeps its namespace, input,
         * error and done events, but never its rendering as a value.
         */
        boolean internal() {
            return operation == Operation.CLONE || operation == Operation.DESCRIBE || operation == Operation.MIDDLEWARE
                    || operation == Operation.INSPECT || operation == Operation.CLJS_SELECT || operation.scopedTooling();
        }

        /** Completion replies stream their candidates in one or more messages; keep them bounded. */
        void completions(Object value) {
            if (!(value instanceof List<?> values))
                return;
            if (completionItems == null)
                completionItems = new ArrayList<>();
            for (Object item : values) {
                if (completionItems.size() >= COMPLETION_ITEMS_LIMIT)
                    return;
                completionItems.add(item);
            }
        }
    }

    /** The stderr a namespace setup reply keeps to explain a failure; the stream itself is unbounded. */
    static final int SETUP_STDERR_LIMIT = 4096;

    /** The most completion candidates kept, however many messages a server streams them in. */
    static final int COMPLETION_ITEMS_LIMIT = 2048;

    /** The longest inspector rendering or macroexpansion accepted; a larger one fails rather than truncates EDN. */
    static final int INSPECTOR_TEXT_LIMIT = 1 << 20;

    /** The longest inspector path kept; a longer one is cut with an ellipsis, as it is display text only. */
    static final int INSPECTOR_PATH_LIMIT = 4096;

    // send's inspection argument: a plain request, an inspector start, or
    // (any non-negative value) navigation from that generation.
    private static final long NOT_INSPECTION = -2, INSPECTION_START = -1;

    /** Navigation the inspector supports, by its unprefixed op name; the wire name is negotiated. */
    private static final Set<String> INSPECTOR_NAVIGATION =
            Set.of("inspect-push", "inspect-pop", "inspect-next-page", "inspect-prev-page");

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
    private final int handshakeMillis;
    // Accepted requests still awaiting their terminal reply, by request ID; each
    // knows the peer it was sent on, current or retired.
    private final Map<String, Pending> outstanding = new HashMap<>();
    // Stuck tooling peers: their requests drain into their own bookkeeping, and
    // their late output keeps its session's role, but nothing new is sent to them.
    private final List<Peer> retired = new ArrayList<>();
    private CompletableFuture<Void> toolingReady = new CompletableFuture<>();
    private CompletionStage<Void> toolingReadyView = toolingReady.minimalCompletionStage();
    private boolean toolingPending = true; // the current tooling peer's clone/describe is unsettled
    private boolean toolingReplaced;       // the stop-cloning limit: one replacement per connection
    private IOException toolingUnavailable;
    // The user session's inspector token: each accepted inspector start or
    // navigation takes the next one, so only the newest result is current.
    private long inspectionGeneration;
    // The CLJS session and the build shadow-cljs selected it for; a newer
    // selection retires it, and its late results are discarded.
    private Peer cljs;
    private String cljsBuild;

    private NreplSession(RuntimeProfile profile, EndpointSource source, NreplJournal journal, Consumer<Event> events,
            int handshakeMillis) {
        this.runtimeProfile = Objects.requireNonNull(profile);
        this.endpointSource = Objects.requireNonNull(source);
        this.journal = Objects.requireNonNull(journal);
        this.events = Objects.requireNonNull(events);
        this.handshakeMillis = handshakeMillis;
        for (Role role : Role.values())
            peers.put(role, new Peer(role));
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
        NreplSession session = new NreplSession(profile, source, journal, events, (int) milliseconds);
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

    record CompletionRoute(String toolingId, String userNamespace) {}

    /** Capture both dialects, namespace and tooling generation under the peer lock. */
    CompletionRoute completionRoute() {
        synchronized (lock) {
            Peer user = peers.get(Role.USER), tooling = peers.get(Role.TOOLING);
            return state == State.READY && !toolingPending && toolingUnavailable == null
                    && user.dialect == Dialect.CLJ && tooling.dialect == Dialect.CLJ && tooling.id != null
                    ? new CompletionRoute(tooling.id, user.namespace) : null;
        }
    }

    public boolean inputWaiting(Role role) {
        synchronized (lock) { return state == State.READY && peers.get(Objects.requireNonNull(role)).waiting != null; }
    }

    enum ToolingInput { NONE, SETUP, OTHER }

    /** A retired peer's input wait must never trigger cancellation on the live connection. */
    ToolingInput toolingInput(String requestId) {
        synchronized (lock) {
            Peer peer = peers.get(Role.TOOLING);
            Pending item = outstanding.get(requestId);
            if (state != State.READY || toolingUnavailable != null || item == null
                    || item.peer != peer || !requestId.equals(peer.waiting))
                return ToolingInput.NONE;
            return item.namespaceSetup ? ToolingInput.SETUP : ToolingInput.OTHER;
        }
    }

    /** Whether the role's current session has an outstanding eval or load. */
    boolean busy(Role role) {
        synchronized (lock) {
            Peer peer = peers.get(Objects.requireNonNull(role));
            for (Pending item : outstanding.values())
                if (item.peer == peer && item.operation.runsCode())
                    return true;
            return false;
        }
    }

    /**
     * Completes once the current tooling session is cloned and described: at
     * first with the handshake, then anew after each replacement. It fails
     * permanently once tooling is unavailable.
     */
    CompletionStage<Void> toolingReady() {
        synchronized (lock) { return toolingReadyView; }
    }

    IOException toolingUnavailable() {
        synchronized (lock) { return toolingUnavailable; }
    }

    /**
     * Retires a stuck tooling session behind a fresh clone on the same
     * connection. Its outstanding requests keep draining into their own
     * bookkeeping; nothing new is sent to it. A stale ID, already replaced,
     * answers the current {@link #toolingReady()}. Clones are cheap but a
     * second stuck session points at the runtime itself, so cloning stops
     * after one replacement and tooling becomes unavailable.
     */
    CompletionStage<Void> replaceTooling(String stuckSessionId) {
        CompletableFuture<Void> unavailable = null;
        IOException reason = null;
        CompletionStage<Void> next;
        synchronized (lock) {
            Peer current = peers.get(Role.TOOLING);
            if (state != State.READY || stuckSessionId == null || !stuckSessionId.equals(current.id)
                    || toolingUnavailable != null)
                return toolingReadyView;
            retired.add(current);
            Peer fresh = new Peer(Role.TOOLING);
            peers.put(Role.TOOLING, fresh);
            if (!toolingReplaced) {
                toolingReplaced = true;
                fresh.dialect = switchCapable() ? Dialect.UNKNOWN : Dialect.CLJ;
                toolingPending = true;
                toolingReady = new CompletableFuture<>();
                toolingReadyView = toolingReady.minimalCompletionStage();
            } else {
                reason = new IOException("The replacement tooling session is also stuck; "
                        + "reconnect with cljConnect or restart the runtime. Old server work may continue.");
                unavailable = toolingFailure(reason);
            }
            next = toolingReadyView;
        }
        if (unavailable != null)
            unavailable.completeExceptionally(reason);
        else
            cloneAndDescribe(Role.TOOLING).orTimeout(handshakeMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .whenComplete((ignored, failure) -> settleReplacement(failure));
        return next;
    }

    private void settleReplacement(Throwable failure) {
        CompletableFuture<Void> stage = null;
        IOException reason = null;
        synchronized (lock) {
            if (!toolingPending || state != State.READY)
                return; // a stop-cloning failure or the disconnect already settled it
            if (failure == null) {
                toolingPending = false;
                stage = toolingReady;
            } else {
                // The cause's text goes into the message: statuses show the
                // deepest cause, which would drop the reconnect advice.
                Throwable cause = unwrap(failure);
                String detail = cause instanceof java.util.concurrent.TimeoutException ? "handshake timed out"
                        : cause.getMessage();
                reason = new IOException("The replacement tooling session could not be started (" + detail
                        + "); reconnect with cljConnect or restart the runtime. Old server work may continue.");
                retired.add(peers.put(Role.TOOLING, new Peer(Role.TOOLING)));
                stage = toolingFailure(reason);
            }
        }
        if (reason != null) {
            stage.completeExceptionally(reason);
        } else {
            notifyDialect(Role.TOOLING);
            stage.complete(null);
        }
    }

    /**
     * Marks tooling unavailable; caller holds the lock and fails the returned
     * stage once outside it. A settled stage is replaced so the failure is
     * what every later {@link #toolingReady()} reports.
     */
    private CompletableFuture<Void> toolingFailure(IOException reason) {
        if (toolingUnavailable == null)
            toolingUnavailable = reason;
        if (!toolingPending) {
            toolingReady = new CompletableFuture<>();
            toolingReadyView = toolingReady.minimalCompletionStage();
        }
        toolingPending = false;
        return toolingReady;
    }

    /**
     * Runs namespace setup on the tooling session for source destined for the
     * user session. Dispatch checks the user's current dialect under the send
     * lock so it cannot change between the check and the send. The tooling
     * session's classification says nothing about the user's and is ignored.
     * As with automatic routing, {@code .cljs} source is refused.
     * Setup names its {@code :ns} explicitly, defaulting to {@code user}.
     * It leaves the user's namespace, prompt and dialect evidence unchanged.
     * The reply includes bounded server stderr under {@code err} to explain
     * a failed require.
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
        return eval(role, evaluation, false, false);
    }

    public Request evalSource(Role role, Evaluation evaluation) {
        return eval(role, evaluation, true, false);
    }

    Request evalInteractive(Evaluation evaluation) {
        return eval(Role.USER, evaluation, false, true);
    }

    Request evalInteractiveSource(Evaluation evaluation) {
        return eval(Role.USER, evaluation, true, true);
    }

    private Request eval(Role role, Evaluation evaluation, boolean automatic, boolean prettyPrint) {
        Map<String, Object> message = evalMessage(evaluation);
        // Tooling requests never inherit a namespace left by an earlier query or setup.
        if (role == Role.TOOLING)
            message.putIfAbsent("ns", "user");
        return send(role, Operation.EVAL, message, false, automatic, cljsSource(evaluation.file()), false,
                null, -1, NOT_INSPECTION, prettyPrint);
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
        return loadFile(role, source, path, name, false, false);
    }

    public Request loadFileSource(Role role, String source, String path, String name) {
        return loadFile(role, source, path, name, true, false);
    }

    Request loadFileInteractive(String source, String path, String name) {
        return loadFile(Role.USER, source, path, name, true, true);
    }

    private Request loadFile(Role role, String source, String path, String name, boolean automatic, boolean prettyPrint) {
        return send(role, Operation.LOAD, loadMessage(source, path, name), false, automatic,
                cljsSource(path) || cljsSource(name), false, null, -1, NOT_INSPECTION, prettyPrint);
    }

    private static Map<String, Object> loadMessage(String source, String path, String name) {
        Map<String, Object> message = message("load-file");
        message.put("file", Objects.requireNonNull(source));
        if (path != null)
            message.put("file-path", path);
        if (name != null)
            message.put("file-name", name);
        return message;
    }

    private static boolean cljsSource(String filename) {
        return filename != null && filename.toLowerCase(Locale.ROOT).endsWith(".cljs");
    }

    /** An op only shadow-cljs's nREPL middleware advertises; it marks a shadow endpoint. */
    private static final String SHADOW_OPERATION = "shadow-remote-init";
    private static final String NO_CLJS_BUILD =
            "No CLJS build is selected for ClojureScript evaluation; choose one with cljSelectCljsBuild";
    private static final String CLJS_UNSELECTED = "The CLJS session is not selected for a build (still selecting, "
            + "or shadow-cljs left it); select one with cljSelectCljsBuild";
    private static final String CLJS_DISCARDED = "The CLJS build selection changed; this result was discarded";
    private static final String CLJS_SELECTION_CHANGED =
            "The CLJS build selection changed since this was requested; evaluate again";
    private static final String CLJS_WORKER_EXITED =
            "The CLJS worker exited; select the build again with cljSelectCljsBuild";
    /** Reply flag: a CLJS reply that ran code ended with no value and its reason only in stderr. */
    static final String CLJS_NO_VALUE = "cljs-no-value";

    /**
     * Selects shadow-cljs build {@code build}, with or without its colon, for
     * ClojureScript evaluation on a dedicated session of this connection: a
     * fresh clone that shadow's {@code nrepl-select} switches to the build,
     * so the user session, its namespace, {@code *1} and dialect stay JVM
     * Clojure. An earlier CLJS session is retired at once, its late results
     * are discarded, and it is closed on the server once nothing is
     * outstanding on it. Completes with the build's name once shadow
     * confirms; fails when this is not shadow-cljs's nREPL or the build's
     * watch is not running. A malformed name throws
     * {@link IllegalArgumentException}.
     */
    public CompletionStage<String> selectCljsBuild(String build) {
        String stripped = build.strip();
        String id = stripped.startsWith(":") ? stripped.substring(1) : stripped;
        if (!id.matches("[\\w.*+!?<>=-]+(/[\\w.*+!?<>=-]+)?"))
            throw new IllegalArgumentException("Not a shadow-cljs build id: " + build);
        Peer peer;
        Peer replaced;
        synchronized (lock) {
            if (state != State.READY)
                return CompletableFuture.failedStage(new IOException("nREPL session is not ready"));
            if (!peers.get(Role.USER).capabilities.contains(SHADOW_OPERATION))
                return CompletableFuture.failedStage(new IOException("The connected nREPL is not shadow-cljs's; "
                        + "connect to the shadow-cljs server to evaluate ClojureScript"));
            replaced = cljs;
            if (replaced != null)
                retired.add(replaced);
            peer = cljs = new Peer(Role.USER, true);
            cljsBuild = id;
        }
        if (replaced != null)
            closeIfDrained(replaced);
        Map<String, Object> select = message("eval");
        select.put("code", "(shadow.cljs.devtools.api/nrepl-select :" + id + ")");
        return cloneAndDescribe(peer)
                .thenCompose(ignored -> send(Role.USER, Operation.CLJS_SELECT, select, false, false, false, false,
                        peer, -1).result())
                .thenApply(reply -> {
                    String refusal = null;
                    synchronized (lock) {
                        if (peer != cljs)
                            refusal = "A later CLJS build selection replaced :" + id;
                        else if (!reply.error() && ("[:selected :" + id + "]").equals(reply.value()))
                            peer.dialect = Dialect.CLJS;
                        else
                            refusal = "CLJS build :" + id + " was not selected: " + selectFailure(reply);
                    }
                    if (refusal != null)
                        throw new CompletionException(new IOException(refusal));
                    return id;
                });
    }

    /**
     * Closes a replaced CLJS session on the server and forgets it, once its
     * last outstanding request has finished: nothing needs it after that, as
     * its late results are discarded. A clone that never answered left
     * nothing to close.
     */
    private void closeIfDrained(Peer peer) {
        synchronized (lock) {
            if (!peer.cljsRoute || peer == cljs || !retired.contains(peer))
                return;
            for (Pending item : outstanding.values())
                if (item.peer == peer)
                    return;
            retired.remove(peer);
            if (peer.id == null || state != State.READY)
                return;
            Map<String, Object> close = message("close");
            close.put("session", peer.id);
            connection.request(close, ignored -> {});
        }
    }

    /** Why shadow refused a selection: the last line of its error output, else the reply's own answer. */
    private static String selectFailure(Reply reply) {
        String line = lastLine(reply.data().get("err"));
        if (line != null)
            return line;
        if (":missing-nrepl-middleware".equals(reply.value()))
            return "shadow-cljs's nREPL middleware is not installed";
        return reply.exception() != null ? reply.exception() : String.valueOf(reply.value());
    }

    /**
     * Recognizable shadow-cljs diagnostics. Ordinary stderr with a value is not an error.
     */
    private static String shadowDiagnostic(String stderr) {
        String[] lines = stderr.split("\n");
        for (int i = 0; i < lines.length; ++i) {
            String line = lines[i].strip();
            if (line.startsWith("[line ") && line.contains(", col ") && line.contains("] ")
                    || line.equals("Timeout while waiting for result."))
                return line;
            if (line.startsWith("------ REPL Error while processing ")) {
                // This header precedes the input form, then the exception report.
                for (int j = i + 1; j < lines.length; ++j) {
                    final String detail = lines[j].strip();
                    if (detail.startsWith("Error in phase ") && j + 1 < lines.length && !lines[j + 1].isBlank())
                        return lines[j + 1].strip();
                    if (detail.startsWith("Syntax error macroexpanding") || detail.startsWith("Encountered error when macroexpanding"))
                        return detail;
                }
                return "ClojureScript compiler error";
            }
            if (line.startsWith("------ ERROR")) {
                for (int j = i + 1; j < lines.length; ++j)
                    if (!lines[j].isBlank())
                        return lines[j].strip();
                return line;
            }
        }
        return null;
    }

    private static String lastLine(Object text) {
        if (!(text instanceof CharSequence chars))
            return null;
        String last = null;
        for (String line : chars.toString().split("\n"))
            if (!line.isBlank())
                last = line.strip();
        return last;
    }

    /** The build the CLJS session is selected for; empty while none is, or after shadow-cljs left it. */
    public Optional<String> cljsBuild() {
        synchronized (lock) {
            return cljs != null && cljs.dialect == Dialect.CLJS ? Optional.of(cljsBuild) : Optional.empty();
        }
    }

    /** The CLJS session's server ID; empty before a selection cloned one. */
    public Optional<String> cljsSessionId() {
        synchronized (lock) {
            return cljs == null ? Optional.empty() : Optional.ofNullable(cljs.id);
        }
    }

    /**
     * The CLJS session selected now, as an opaque token: capture at
     * invocation and pass to {@link #evalCljs} or {@link #loadFileCljs} so a
     * queued form reaches the build that was selected when it was requested.
     * A newer selection replaces the token; null while no build is selected.
     */
    CljsSelection cljsSelection() {
        synchronized (lock) {
            return cljs != null && cljs.dialect == Dialect.CLJS ? cljs : null;
        }
    }

    /**
     * An interactive evaluation on the selected CLJS session, never the
     * user's. It is refused without sending when no build is selected,
     * shadow-cljs left the build, a newer selection replaced the session, or
     * the {@code selection} captured at invocation is not the current one; a
     * reply arriving after a newer selection fails as stale.
     */
    Request evalCljs(CljsSelection selection, Evaluation evaluation) {
        return sendCljs(Operation.EVAL, evalMessage(evaluation), selection);
    }

    /** {@link #evalCljs} for a whole file; shadow-cljs loads it from {@code path} on disk. */
    Request loadFileCljs(CljsSelection selection, String source, String path, String name) {
        return sendCljs(Operation.LOAD, loadMessage(source, path, name), selection);
    }

    private Request sendCljs(Operation operation, Map<String, Object> message, CljsSelection selection) {
        if (selection == null) {
            IOException refusal = new IOException(NO_CLJS_BUILD);
            CompletableFuture<Reply> failed = new CompletableFuture<>();
            failed.completeExceptionally(refusal);
            return new Request(connection.rejected(refusal).id(), null, Dialect.CLJS, failed);
        }
        return send(Role.USER, operation, message, false, false, false, false, (Peer) selection, -1);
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

    /** Prefer the advertised namespaced CIDER operation over its legacy spelling. */
    private static String ciderOperation(Set<String> ops, String op) {
        String modern = "cider/" + op;
        return ops.contains(modern) ? modern : ops.contains(op) ? op : null;
    }

    /** The user session's advertised wire name for a CIDER operation, modern before legacy; null when absent. */
    String userOperation(String op) {
        synchronized (lock) {
            return state == State.READY ? ciderOperation(peers.get(Role.USER).capabilities, op) : null;
        }
    }

    boolean userIsBabashka() {
        synchronized (lock) {
            return peers.get(Role.USER).babashka;
        }
    }

    /** {@link #runtimeAction(String, Map, String, boolean)} for an operation that runs code, as a reload or test run does. */
    Request runtimeAction(String wireOp, Map<String, Object> fields, String sourcePath) {
        return runtimeAction(wireOp, fields, sourcePath, true);
    }

    /**
     * A middleware operation on the user session, gated like automatic source
     * evaluation; its reply keeps every field the middleware sent, the latest
     * per key. {@code runsCode} is false for one that can neither evaluate code
     * nor switch the evaluator, such as clearing a reload tracker: it keeps the
     * session's dialect verification.
     */
    Request runtimeAction(String wireOp, Map<String, Object> fields, String sourcePath, boolean runsCode) {
        Map<String, Object> message = message(wireOp);
        message.putAll(fields);
        return send(Role.USER, runsCode ? Operation.RUNTIME_ACTION : Operation.RUNTIME_CONTROL, message, false, true,
                cljsSource(sourcePath), false);
    }

    /**
     * Whether the ready user session advertises CIDER's inspector, the
     * middleware that answers an eval's {@code inspect} flag; a server without
     * it would just evaluate and print. A preflight only: the user session's
     * dialect is gated when the request is dispatched.
     */
    public boolean supportsInspection() {
        synchronized (lock) {
            Peer user = peers.get(Role.USER);
            return state == State.READY && user.id != null
                    && ciderOperation(user.capabilities, "inspect-push") != null;
        }
    }

    /**
     * Starts an inspection on the user session {@code expectedUserId} names:
     * an ordinary user eval of {@code code} carrying the inspector middleware's
     * {@code inspect} flag, so the server loads the value into the session's
     * inspector and answers its rendering in place of the printed value. It
     * is a user eval in every other respect: stdin, interrupt, an explicit
     * namespace or none (an unscoped eval moves the persistent namespace),
     * the shift of {@code *1/*2/*3}, verification invalidation on a
     * switch-capable endpoint, and its namespace, input, error and done
     * events; the rendering is never a value event. Line is one-based and
     * column zero-based as in {@link Evaluation}. The request is returned
     * synchronously; nothing is sent, and both request and result fail, when
     * the session is not ready, is not that session, does not advertise the
     * inspector, is not verified CLJ, or the file is {@code .cljs}. Bad
     * coordinates throw {@link IllegalArgumentException}.
     */
    public InspectionStart inspect(String expectedUserId, String ns, String code, String file, int line, int column) {
        Evaluation evaluation = new Evaluation(code, ns, file, line, column);
        IOException refusal = null;
        Peer user;
        synchronized (lock) {
            user = peers.get(Role.USER);
            if (state != State.READY)
                refusal = new IOException("nREPL session is not ready");
            else if (expectedUserId == null || !expectedUserId.equals(user.id))
                refusal = new IOException("The REPL session changed; inspect again");
            else if (ciderOperation(user.capabilities, "inspect-push") == null)
                refusal = new IOException("The server does not advertise CIDER's inspector; "
                        + "start the REPL with cider-nrepl middleware to inspect values");
        }
        Request request;
        if (refusal != null) {
            CompletableFuture<Reply> failed = new CompletableFuture<>();
            failed.completeExceptionally(refusal);
            request = new Request(connection.rejected(refusal).id(), null, dialect(Role.USER), failed);
        } else {
            Map<String, Object> message = evalMessage(evaluation);
            message.put("inspect", "true");
            // Automatic gating: only a verified CLJ user session, checked where it is sent.
            request = send(Role.USER, Operation.EVAL, message, false, true, cljsSource(file), false, user, -1,
                    INSPECTION_START);
        }
        return new InspectionStart(request, inspection(request));
    }

    /**
     * Navigates the inspection {@code previous} shows with {@code op}, one of
     * {@code inspect-push} (into the value numbered {@code idx}),
     * {@code inspect-pop}, {@code inspect-next-page} or
     * {@code inspect-prev-page}, sent as the advertised modern or legacy op
     * on the user session that started it. Fails without sending when that
     * session is gone or not verified CLJ, the op is not advertised, or
     * {@code previous} is no longer the current inspection: a newer start or
     * navigation, even one still in flight, owns the server's inspector.
     */
    public CompletionStage<Inspection> inspectNavigation(Inspection previous, String op, int idx) {
        Objects.requireNonNull(previous);
        if (!INSPECTOR_NAVIGATION.contains(op))
            throw new IllegalArgumentException("Unknown inspector navigation: " + op);
        if (op.equals("inspect-push") && idx < 0)
            throw new IllegalArgumentException("Inspector index is negative");
        IOException refusal = null;
        Peer user;
        String wire;
        synchronized (lock) {
            user = peers.get(Role.USER);
            wire = ciderOperation(user.capabilities, op);
            if (state != State.READY)
                refusal = new IOException("nREPL session is not ready");
            else if (!previous.connectionId().equals(connectionId()) || !previous.sessionId().equals(user.id))
                refusal = new IOException("This inspection belongs to another REPL session; inspect again");
            else if (wire == null)
                refusal = new IOException("nREPL session does not advertise " + op);
        }
        if (refusal != null)
            return CompletableFuture.failedStage(refusal);
        Map<String, Object> message = message(wire);
        if (op.equals("inspect-push"))
            message.put("idx", (long) idx);
        return inspection(send(Role.USER, Operation.INSPECT, message, false, true, false, false, user, -1,
                previous.generation()));
    }

    /** Whether inspection is still what the user session's inspector shows: no newer start or navigation was sent. */
    public boolean isCurrentInspection(Inspection inspection) {
        if (inspection == null)
            return false;
        synchronized (lock) {
            return state == State.READY && inspection.generation() == inspectionGeneration
                    && inspection.sessionId().equals(peers.get(Role.USER).id)
                    && inspection.connectionId().equals(connectionId());
        }
    }

    private CompletionStage<Inspection> inspection(Request request) {
        return request.result().thenApply(reply -> {
            if (reply.interrupted())
                throw new CompletionException(new IOException("Inspection was interrupted"));
            if (reply.error())
                throw new CompletionException(new IOException(reply.status().contains("namespace-not-found")
                        ? "Inspection failed: namespace not found"
                        : reply.exception() != null ? "Inspection failed: " + reply.exception()
                        : "Inspection failed: " + String.join(", ", new java.util.TreeSet<>(reply.status()))));
            if (!(reply.data().get("rendering") instanceof String rendering))
                throw new CompletionException(new IOException("The server returned no inspector rendering"));
            if (rendering.length() > INSPECTOR_TEXT_LIMIT)
                throw new CompletionException(new IOException(
                        "Inspector rendering exceeds " + INSPECTOR_TEXT_LIMIT + " characters"));
            return new Inspection(connectionId(), request.sessionId(), (Long) reply.data().get("inspection"),
                    rendering, (String) reply.data().get("path"));
        });
    }

    /**
     * Macroexpands {@code form}, exact source text holding one form, in
     * {@code ns} on the tooling session {@code expectedToolingId} names, once
     * ({@code macroexpand-1}) or fully ({@code macroexpand}). The namespace is
     * checked first like completion, so a missing one fails with
     * {@link MissingCompletionNamespace} instead of expanding elsewhere.
     * CIDER's modern {@code cider/macroexpand}, then legacy {@code macroexpand},
     * is preferred, with symbols namespace-qualified; a bare server reads the
     * text as data, without read-eval, refuses anything but exactly one form,
     * and prints its expansion as Clojure does, so the form itself is never
     * evaluated. A stale tooling ID, or a USER or TOOLING session that is not
     * CLJ, fails without sending. Cancelling {@code token} interrupts the
     * request in flight, so an expansion that never ends cannot hold the
     * tooling session.
     */
    public CompletionStage<String> macroexpand(String expectedToolingId, String ns, String form, boolean once,
            CancellationToken token) {
        return scopedQuery(Operation.MACROEXPAND, expectedToolingId, ns, form, token,
                once ? "macroexpand-1" : "macroexpand").thenApply(reply -> {
                    if (reply == null)
                        throw new CompletionException(new IOException(
                                "Macroexpansion needs a ready CLJ tooling session, which changed; macroexpand again"));
                    String expansion = reply.data().get("expansion") instanceof String text ? text : reply.value();
                    if (expansion == null)
                        throw new CompletionException(new IOException("The server returned no macroexpansion"));
                    if (expansion.length() > INSPECTOR_TEXT_LIMIT)
                        throw new CompletionException(new IOException(
                                "Macroexpansion exceeds " + INSPECTOR_TEXT_LIMIT + " characters"));
                    return expansion;
                });
    }

    /**
     * The bare-server expansion: the text is read as data in the target
     * namespace with read-eval off and reader conditionals allowed, as a
     * {@code .cljc} form's are and as nREPL's eval reads them; exactly one
     * form is required, and only the expander runs. Every var is qualified,
     * as the namespace may exclude or never refer clojure.core.
     */
    private static String macroexpansionCode(String form, String expander) {
        return "(clojure.core/let [r (java.io.PushbackReader. (java.io.StringReader. " + literal(form) + "))"
                + " f (clojure.core/binding [clojure.core/*read-eval* false]"
                + " (clojure.core/read {:read-cond :allow} r))]"
                + " (clojure.core/when-not (clojure.core/identical? r"
                + " (clojure.core/binding [clojure.core/*read-eval* false]"
                + " (clojure.core/read {:read-cond :allow :eof r} r)))"
                + " (throw (java.lang.IllegalArgumentException. \"Macroexpand exactly one form\")))"
                + " (clojure.core/" + expander + " f))";
    }

    /**
     * Completes a prefix in {@code namespace} on the tooling session named by
     * {@code expectedToolingId}. Uses the first advertised operation in this
     * order: {@code cider/complete}, legacy CIDER {@code complete}, then bare
     * nREPL {@code completions}. With none available, the stage fails with
     * {@link CompletionCommands.Unavailable} so the caller can report it.
     *
     * <p>Before sending the completion, the same session evaluates the literal
     * {@code true} with an explicit {@code ns}. The check doesn't require,
     * initialize or run source. It doesn't create namespaces, move the
     * session's persistent namespace or change its dialect classification.
     * A missing namespace fails the stage with
     * {@link MissingCompletionNamespace}; bare {@code completions} would
     * otherwise return candidates from {@code user}.
     *
     * <p>A stale or replaced tooling ID, a starting or unavailable tooling
     * session, or a non-CLJ USER or TOOLING dialect leaves only local results:
     * nothing is sent and the stage returns no candidates. The completion
     * goes only to the probed session. Cancellation settles the stage with
     * {@link CancellationException}, attempts to interrupt the in-flight
     * request and ignores late replies.
     */
    public CompletionStage<List<CompletionCandidate>> complete(String expectedToolingId, String namespace,
            String prefix, CancellationToken token) {
        return scopedQuery(Operation.COMPLETION, expectedToolingId, namespace, prefix, token)
                .thenApply(reply -> reply == null ? List.of() : candidates(reply.data().get("completions")));
    }

    /** A documented symbol: its qualified name when the server gave one, and its documentation as Markdown. */
    public record Documentation(String name, String markdown) {}

    /**
     * Markdown from existing namespace metadata: the name as a heading, the
     * argument lists as Clojure code, then the docstring. No source, require
     * or documentation forms run.
     */
    public CompletionStage<Documentation> documentation(String expectedToolingId, String namespace, String symbol,
            CancellationToken token) {
        return scopedQuery(Operation.DOCUMENTATION, expectedToolingId, namespace, symbol, token).thenApply(reply -> {
            if (reply == null)
                throw new CancellationException();
            Map<String, Object> data = reply.data();
            String doc = (String) data.get("doc");
            String args = (String) data.getOrDefault("arglists-str", data.get("forms-str"));
            if ((doc == null || doc.isBlank()) && (args == null || args.isBlank()))
                throw new CompletionCommands.Unavailable("No documentation found for " + symbol);
            String name = (String) data.getOrDefault("name", symbol);
            if (data.get("ns") instanceof String ns && !ns.isBlank() && !name.contains("/"))
                name = ns + "/" + name;
            StringBuilder markdown = new StringBuilder("# ").append(DocMarkdown.escape(name));
            if (args != null && !args.isBlank())
                markdown.append("\n\n").append(DocMarkdown.fence(args));
            if (doc != null && !doc.isBlank())
                markdown.append("\n\n").append(DocMarkdown.docstring(doc));
            return new Documentation(name.contains("/") ? name : null, markdown.toString());
        });
    }

    /** Where a var is defined, as the server reports it: a path, file: or jar: URL, and its line and column. */
    public record Definition(String name, String file, int line, int column) {}

    /**
     * The definition of symbol in namespace, from existing var metadata by the
     * same read-only operation as documentation. Fails with Unavailable when
     * the server knows nothing of the symbol or where it is defined.
     */
    public CompletionStage<Definition> definition(String expectedToolingId, String namespace, String symbol,
            CancellationToken token) {
        return scopedQuery(Operation.DOCUMENTATION, expectedToolingId, namespace, symbol, token).thenApply(reply -> {
            if (reply == null)
                throw new CancellationException();
            Map<String, Object> data = reply.data();
            String name = (String) data.getOrDefault("name", symbol);
            if (data.get("ns") instanceof String ns && !ns.isBlank() && !name.contains("/"))
                name = ns + "/" + name;
            if (!(data.get("file") instanceof String file) || file.isBlank())
                throw new CompletionCommands.Unavailable(data.containsKey("name")
                        ? "No source location for " + name : "No definition found for " + symbol);
            return new Definition(name, file, data.get("line") instanceof Integer line ? line : 0,
                    data.get("column") instanceof Integer column ? column : 0);
        });
    }

    // A positive line or column, as an integer or its digits; 0 for anything else.
    private static int positive(Object value) {
        long number = value instanceof Number n ? n.longValue() : -1;
        if (value instanceof String text && !text.isEmpty() && text.length() <= 9 && text.chars().allMatch(Character::isDigit))
            number = Long.parseLong(text);
        return number > 0 && number <= Integer.MAX_VALUE ? (int) number : 0;
    }

    /** A Java class named in a namespace, and the Java version of the JVM it lives in. */
    public record JavaClass(String name, String javaVersion) {}

    /**
     * The class a symbol names in namespace: an import (java.lang included)
     * or a fully qualified name. Classes are found without being loaded or
     * initialized. Null when the symbol names no class.
     */
    public CompletionStage<JavaClass> javaClass(String expectedToolingId, String namespace, String className,
            CancellationToken token) {
        String code = "(let [s (symbol " + literal(className) + ") c (get (ns-map *ns*) s)"
                + " c (if (and (nil? c) (.contains (name s) \".\"))"
                + " (try (clojure.lang.RT/classForNameNonLoading (name s)) (catch Throwable _ nil)) c)]"
                + " (when (class? c) [(.getName ^Class c) (System/getProperty \"java.version\")]))";
        return scopedQuery(Operation.JAVA, expectedToolingId, namespace, code, token).thenApply(reply -> {
            if (reply == null)
                throw new CancellationException();
            List<String> values = strings(reply.value());
            return values.size() == 2 ? new JavaClass(values.get(0), values.get(1)) : null;
        });
    }

    /** The java.home of the JVM the session runs in. */
    public CompletionStage<String> javaHome(String expectedToolingId, String namespace, CancellationToken token) {
        return scopedQuery(Operation.JAVA, expectedToolingId, namespace, "[(System/getProperty \"java.home\")]", token)
                .thenApply(reply -> {
                    if (reply == null)
                        throw new CancellationException();
                    List<String> values = strings(reply.value());
                    return values.size() == 1 ? values.getFirst() : null;
                });
    }

    /** A Clojure string literal for text. */
    private static String literal(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** The strings of a printed vector of strings, such as ["a" "b\"c"]; empty for nil or anything else. */
    static List<String> strings(String printed) {
        List<String> values = new ArrayList<>();
        if (printed == null)
            return values;
        String s = printed.strip();
        if (!s.startsWith("[") || !s.endsWith("]"))
            return List.of();
        int i = 1, end = s.length() - 1;
        while (i < end) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c == ',') {
                i++;
                continue;
            }
            if (c != '"')
                return List.of();
            StringBuilder value = new StringBuilder();
            for (i++; i < end && s.charAt(i) != '"'; i++) {
                char d = s.charAt(i);
                if (d == '\\' && i + 1 < end) {
                    char e = s.charAt(++i);
                    value.append(switch (e) {
                        case 'n' -> '\n';
                        case 't' -> '\t';
                        case 'r' -> '\r';
                        default -> e;
                    });
                } else
                    value.append(d);
            }
            if (i >= end)
                return List.of();
            values.add(value.toString());
            i++;
        }
        return values;
    }

    /** Read-only signature hint; empty if the selected operation has no arglists. */
    CompletionStage<String> signature(String expectedToolingId, String namespace, String symbol,
            CancellationToken token) {
        return scopedQuery(Operation.ELDOC, expectedToolingId, namespace, symbol, token).thenApply(reply -> {
            if (reply == null)
                return "";
            Map<String, Object> data = reply.data();
            String args = (String) data.get("eldoc");
            if (args == null || args.isBlank())
                args = (String) data.get("arglists-str");
            if (args == null || args.isBlank())
                args = (String) data.get("forms-str");
            if (args == null || args.isBlank())
                return "";
            String name = (String) data.getOrDefault("name", data.getOrDefault("member", symbol));
            if (data.get("ns") instanceof String ns && !ns.isBlank() && !name.contains("/"))
                name = ns + "/" + name;
            else if (data.get("class") instanceof String cls && !name.contains("/"))
                name = cls + "/" + name;
            return name + " " + args.strip().replace("\r", "").replace('\n', ' ');
        });
    }

    /** Both requests are pinned to the same tooling peer. Null means the original route was retired. */
    private CompletionStage<Reply> scopedQuery(Operation query, String expectedToolingId, String namespace,
            String symbol, CancellationToken token) {
        return scopedQuery(query, expectedToolingId, namespace, symbol, token, null);
    }

    /** {@code expander}: macroexpansion only, {@code macroexpand-1} or {@code macroexpand}. */
    private CompletionStage<Reply> scopedQuery(Operation query, String expectedToolingId, String namespace,
            String symbol, CancellationToken token, String expander) {
        Objects.requireNonNull(expectedToolingId);
        Objects.requireNonNull(namespace);
        Objects.requireNonNull(symbol);
        Objects.requireNonNull(token);
        CompletableFuture<Reply> stage = new CompletableFuture<>();
        if (token.isCancelled()) {
            stage.cancel(false);
            return stage.minimalCompletionStage();
        }
        Peer peer;
        String operation;
        boolean canInterrupt;
        synchronized (lock) {
            Peer tooling = peers.get(Role.TOOLING);
            if (completionRoute() == null || !expectedToolingId.equals(tooling.id))
                return CompletableFuture.completedStage(null);
            operation = switch (query) {
                case COMPLETION -> completionOperation(tooling.capabilities);
                case DOCUMENTATION -> infoOperation(tooling.capabilities);
                // Read-only expressions built here, never user code.
                case JAVA -> "eval";
                case ELDOC -> tooling.capabilities.contains("cider/eldoc") ? "cider/eldoc"
                        : tooling.capabilities.contains("eldoc") ? "eldoc"
                        : tooling.capabilities.contains("lookup") ? "lookup" : null;
                // A bare server expands through a read-only eval built here.
                case MACROEXPAND -> tooling.capabilities.contains("cider/macroexpand") ? "cider/macroexpand"
                        : tooling.capabilities.contains("macroexpand") ? "macroexpand" : "eval";
                default -> throw new IllegalArgumentException(query.name());
            };
            if (operation == null && query == Operation.ELDOC)
                return CompletableFuture.completedStage(null);
            if (operation == null)
                return CompletableFuture.failedStage(new CompletionCommands.Unavailable(
                        query == Operation.COMPLETION ? "Server does not advertise a completion operation"
                                : "Server does not advertise cider/info, info or lookup"));
            peer = tooling;
            canInterrupt = peer.capabilities.contains("interrupt");
        }
        AtomicReference<Request> inFlight = new AtomicReference<>();
        Runnable cancel = () -> {
            if (!stage.cancel(false))
                return;
            Request request;
            synchronized (inFlight) {
                request = inFlight.get();
            }
            if (request != null)
                connection.abandon(request.id(), canInterrupt);
        };
        AutoCloseable unsubscribe = token.onCancel(cancel);
        Request probe;
        synchronized (inFlight) {
            if (stage.isCancelled()) {
                closeQuietly(unsubscribe);
                return stage.minimalCompletionStage();
            }
            Map<String, Object> message = message("eval");
            message.put("code", "true");
            message.put("ns", namespace);
            probe = send(Role.TOOLING, Operation.PROBE, message, false, false, false, false, peer, -1);
            inFlight.set(probe);
        }
        probe.result().whenComplete((reply, failure) -> {
            if (failure != null) {
                failQuery(stage, unsubscribe, unwrap(failure));
                return;
            }
            if (stage.isCancelled()) {
                closeQuietly(unsubscribe);
                return;
            }
            if (reply.status().contains("namespace-not-found")) {
                failQuery(stage, unsubscribe, new MissingCompletionNamespace(namespace));
                return;
            }
            if (reply.interrupted() || reply.error() || !"true".equals(reply.value())) {
                failQuery(stage, unsubscribe, new IOException(namespace + ": the namespace existence check failed"));
                return;
            }
            Request completion;
            synchronized (inFlight) {
                if (stage.isCancelled()) {
                    closeQuietly(unsubscribe);
                    return;
                }
                Map<String, Object> message = query == Operation.MACROEXPAND
                        ? macroexpandMessage(operation, namespace, symbol, expander)
                        : toolingMessage(operation, namespace, symbol);
                completion = send(Role.TOOLING, query, message, false, false, false, false, peer, -1);
                inFlight.set(completion);
            }
            completion.result().whenComplete((answer, completionFailure) -> {
                if (completionFailure != null)
                    failQuery(stage, unsubscribe, unwrap(completionFailure));
                else if (answer.status().contains("namespace-not-found"))
                    failQuery(stage, unsubscribe, new MissingCompletionNamespace(namespace));
                else if (answer.interrupted() || answer.error())
                    failQuery(stage, unsubscribe, new IOException(namespace + ": " + operation + " failed"
                            + (answer.exception() != null ? ": " + answer.exception() : "")));
                else {
                    stage.complete(answer);
                    closeQuietly(unsubscribe);
                }
            });
        });
        return stage.minimalCompletionStage();
    }

    /** The advertised completion op to use, or null when the server offers none. */
    private static String completionOperation(Set<String> capabilities) {
        if (capabilities.contains("cider/complete"))
            return "cider/complete";
        if (capabilities.contains("complete"))
            return "complete";
        if (capabilities.contains("completions"))
            return "completions";
        return null;
    }

    private static String infoOperation(Set<String> ops) {
        if (ops.contains("cider/info"))
            return "cider/info";
        if (ops.contains("info"))
            return "info";
        return ops.contains("lookup") ? "lookup" : null;
    }

    /**
     * The minimal supported request fields for each op: the modern and bare ops
     * name the prefix {@code prefix}; the legacy CIDER op names it
     * {@code symbol}, the key even the oldest servers read. {@code ns} is never
     * omitted — without it a bare server completes from the session's current
     * namespace, usually {@code user}.
     */
    private static Map<String, Object> toolingMessage(String operation, String namespace, String symbol) {
        Map<String, Object> message = message(operation);
        message.put(switch (operation) {
            case "complete", "info", "eldoc" -> "symbol";
            case "eval" -> "code";
            case "cider/info", "lookup", "cider/eldoc" -> "sym";
            case "completions", "cider/complete" -> "prefix";
            default -> throw new IllegalArgumentException(operation);
        }, symbol);
        message.put("ns", namespace);
        return message;
    }

    /** CIDER's op takes the form as {@code code}; a bare server evaluates the expander built here instead. */
    private static Map<String, Object> macroexpandMessage(String operation, String namespace, String form,
            String expander) {
        Map<String, Object> message = message(operation);
        if (operation.equals("eval")) {
            message.put("code", macroexpansionCode(form, Objects.requireNonNull(expander)));
        } else {
            message.put("code", form);
            message.put("expander", Objects.requireNonNull(expander));
            message.put("display-namespaces", "qualified");
        }
        message.put("ns", namespace);
        return message;
    }

    /** CIDER sends a list of argument vectors, with each argument already rendered as text. */
    private static String eldocArglists(List<?> arities) {
        StringBuilder args = new StringBuilder();
        for (Object arity : arities) {
            if (!(arity instanceof List<?> params))
                continue;
            int start = args.length();
            if (start != 0)
                args.append(' ');
            args.append('[');
            boolean first = true;
            for (Object param : params) {
                if (!(param instanceof String text)) {
                    args.setLength(start);
                    break;
                }
                if (!first)
                    args.append(' ');
                first = false;
                args.append(text, 0, Math.min(text.length(), Math.max(0, SIGNATURE_TEXT_LIMIT - args.length())));
                if (args.length() >= SIGNATURE_TEXT_LIMIT)
                    return args.append('…').toString();
            }
            if (args.length() > start)
                args.append(']');
            if (args.length() >= SIGNATURE_TEXT_LIMIT)
                break;
        }
        return args.toString();
    }

    /** Candidates in first-seen order, deduplicated, bounded, malformed entries dropped. */
    private static List<CompletionCandidate> candidates(Object completions) {
        if (!(completions instanceof List<?> items))
            return List.of();
        LinkedHashMap<String, CompletionCandidate> unique = new LinkedHashMap<>();
        for (Object item : items) {
            String text = null, type = null;
            if (item instanceof Map<?, ?> candidate) {
                if (candidate.get("candidate") instanceof String name)
                    text = name;
                if (candidate.get("type") instanceof String kind)
                    type = kind;
            } else if (item instanceof String name)
                text = name;
            if (text == null || text.isEmpty() || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0)
                continue;
            if (unique.size() >= COMPLETION_ITEMS_LIMIT)
                break;
            unique.putIfAbsent(text, new CompletionCandidate(text, kind(type), "nrepl"));
        }
        return List.copyOf(unique.values());
    }

    /** The sidebar's icon for nREPL's and CIDER's completion types. */
    private static CompletionCandidate.Kind kind(String type) {
        return switch (type == null ? "" : type) {
            case "function", "macro", "special-form", "method", "protocol-function" -> CompletionCandidate.Kind.METHOD;
            case "static-method" -> CompletionCandidate.Kind.STATIC_METHOD;
            case "var", "field", "local" -> CompletionCandidate.Kind.FIELD;
            case "static-field" -> CompletionCandidate.Kind.STATIC_FIELD;
            case "class", "record", "type" -> CompletionCandidate.Kind.CLASS;
            case "protocol" -> CompletionCandidate.Kind.INTERFACE;
            case "namespace" -> CompletionCandidate.Kind.NAMESPACE;
            default -> CompletionCandidate.Kind.NONE;
        };
    }

    private static void failQuery(CompletableFuture<Reply> stage, AutoCloseable unsubscribe, Throwable failure) {
        if (failure instanceof StaleCompletionRoute)
            stage.complete(null);
        else
            stage.completeExceptionally(failure);
        closeQuietly(unsubscribe);
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        }
        catch (Exception ignored) { }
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
     * The shared request layer. An eval/load of {@code .cljs} source is
     * refused on the JVM sessions: only the selected CLJS session takes it.
     * Automatic file routing also requires a CLJ session. Every accepted
     * eval/load on a switch-capable endpoint invalidates that session's
     * verification at dispatch; the CLJS session's selection is shadow's to
     * end. A {@code setup} request is gated on the user session's dialect,
     * the target of the source it prepares, never on the tooling session's
     * own classification, and keeps its bounded stderr for the reply.
     */
    private Request send(Role role, Operation operation, Map<String, Object> message, boolean internal,
            boolean automatic, boolean cljsSource, boolean setup) {
        return send(role, operation, message, internal, automatic, cljsSource, setup, null, -1);
    }

    /**
     * {@code target}, when given, is the peer a follow-up must reach, refused
     * once retired; {@code describeSeq}, when not negative, is the dispatch
     * order a describe's namespace answer counts as.
     */
    private Request send(Role role, Operation operation, Map<String, Object> message, boolean internal,
            boolean automatic, boolean cljsSource, boolean setup, Peer target, long describeSeq) {
        return send(role, operation, message, internal, automatic, cljsSource, setup, target, describeSeq,
                NOT_INSPECTION);
    }

    /**
     * {@code inspection}: {@link #NOT_INSPECTION}, {@link #INSPECTION_START},
     * or the generation a navigation continues, refused once a newer start or
     * navigation owns the server's inspector. An accepted inspector request
     * takes the next generation.
     */
    private Request send(Role role, Operation operation, Map<String, Object> message, boolean internal,
            boolean automatic, boolean cljsSource, boolean setup, Peer target, long describeSeq, long inspection) {
        return send(role, operation, message, internal, automatic, cljsSource, setup, target, describeSeq,
                inspection, false);
    }

    private Request send(Role role, Operation operation, Map<String, Object> message, boolean internal,
            boolean automatic, boolean cljsSource, boolean setup, Peer target, long describeSeq, long inspection,
            boolean prettyPrint) {
        Objects.requireNonNull(role);
        Pending item = new Pending(role, operation, message.containsKey("ns"), setup,
                setup || target != null && target.cljsRoute);
        item.inspector = inspection != NOT_INSPECTION;
        NreplConnection.Request raw;
        boolean dialectChanged = false;
        Dialect dispatched;
        String sessionId = null;
        synchronized (lock) {
            Peer current = peers.get(role);
            Peer peer = target != null ? target : current;
            // An interrupt follows its target request to the session it was sent on, even a retired one.
            if (operation == Operation.INTERRUPT && message.get("interrupt-id") instanceof String interruptId
                    && outstanding.get(interruptId) instanceof Pending interrupted && interrupted.role == role)
                peer = interrupted.peer;
            item.peer = peer;
            Peer gated = setup ? peers.get(Role.USER) : peer;
            dispatched = gated.dialect;
            item.inputTarget = operation == Operation.STDIN ? peer.waiting : null;
            String op = (String) message.get("op");
            IOException failure = null;
            if (state == State.CLOSED)
                failure = new IOException("nREPL session is closed");
            else if (!internal && state != State.READY)
                failure = new IOException("nREPL handshake is not complete");
            else if (operation.scopedTooling()
                    && (target != current || completionRoute() == null))
                failure = new StaleCompletionRoute();
            else if (target != null && target.cljsRoute && target != cljs)
                failure = new IOException(CLJS_SELECTION_CHANGED);
            else if (target != null && target != current && !target.cljsRoute)
                failure = new IOException("nREPL session was retired");
            else if (peer.cljsRoute && operation.runsCode() && peer.dialect != Dialect.CLJS)
                failure = new IOException(CLJS_UNSELECTED);
            else if (inspection >= 0 && inspection != inspectionGeneration)
                failure = new IOException("A newer inspection replaced this one; inspect again");
            else if (!internal && role == Role.TOOLING && (operation == Operation.EVAL || operation == Operation.LOAD)
                    && (toolingPending || toolingUnavailable != null))
                failure = toolingUnavailable != null ? new IOException(toolingUnavailable.getMessage())
                        : new IOException("A replacement tooling session is starting; wait until it is ready");
            else if (cljsSource)
                failure = new IOException("ClojureScript source runs only on a selected CLJS session, "
                        + "never on the JVM sessions");
            else if (!internal && !peer.capabilities.contains(op))
                failure = new IOException("nREPL session does not advertise " + op);
            else if (operation != Operation.CLONE && peer.id == null)
                failure = new IOException("nREPL session has not been cloned");
            else if (automatic && gated.dialect != Dialect.CLJ)
                failure = new IOException(dialectRefusal(gated));
            if (failure == null) {
                if (operation != Operation.CLONE)
                    message.put("session", peer.id);
                if (prettyPrint && peer.dialect == Dialect.CLJ && peer.prettyPrinter && !peer.babashka)
                    message.putAll(INTERACTIVE_PRINT);
                raw = connection.request(message, response -> response(item, response));
                if (raw.accepted()) {
                    sessionId = (String) message.get("session");
                    outstanding.put(raw.id(), item);
                    if (item.inspector)
                        item.generation = ++inspectionGeneration;
                    // A completion probe or query is read-only: it cannot switch the
                    // evaluator, so it never invalidates the session's verification.
                    if (operation.runsCode() && switchCapable() && peer.dialect != Dialect.UNKNOWN && !peer.cljsRoute) {
                        // A declaration lasts only until the next request that
                        // could switch the evaluator, like any verification.
                        peer.dialect = Dialect.UNKNOWN;
                        peer.declared = false;
                        dialectChanged = true;
                    }
                    if (operation == Operation.STDIN) {
                        if (item.inputTarget != null)
                            peer.submittedInput = item;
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
            boolean stale;
            synchronized (lock) {
                outstanding.remove(raw.id(), item);
                Peer peer = item.peer;
                if (peer.submittedInput == item) {
                    peer.submittedInput = null;
                    if ((failure != null || item.error) && state == State.READY
                            && connection.state() == NreplConnection.State.CONNECTED)
                        peer.waiting = item.inputTarget;
                }
                stale = peer.cljsRoute && peer != cljs;
            }
            if (failure != null)
                item.result.completeExceptionally(unwrap(failure));
            else if (stale)
                item.result.completeExceptionally(new IOException(CLJS_DISCARDED));
            else
                item.result.complete(item.reply());
            if (operation == Operation.LOAD && raw.accepted() && state == State.READY)
                describe(item.peer, item.seq);
            if (stale && raw.accepted())
                closeIfDrained(item.peer);
        });
        if (sessionId == null)
            return new Request(raw.id(), null, dispatched, item.result);
        return new Request(raw.id(), sessionId, dispatched, item.result, () -> {
            item.discarded = true;
            return true;
        });
    }

    private void start(int timeoutMillis) {
        handshakeDeadline = Thread.ofVirtual().name("nrepl-handshake-" + connectionId()).unstarted(() -> {
            try {
                Thread.sleep(timeoutMillis);
                fail(new IOException("nREPL handshake timed out"));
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
            CompletableFuture<Void> toolingStage = null;
            synchronized (lock) {
                if (state == State.CONNECTING && connection.state() == NreplConnection.State.CONNECTED) {
                    HashSet<String> all = new HashSet<>();
                    for (Peer peer : peers.values())
                        all.addAll(peer.capabilities);
                    capabilities = Set.copyOf(all);
                    detectedSwitchCapability |= cljsSignal(capabilities);
                    classify(false);
                    state = State.READY;
                    toolingPending = false;
                    toolingStage = toolingReady;
                }
            }
            if (toolingStage != null) {
                interruptDeadline();
                notifyDialect(Role.USER);
                notifyDialect(Role.TOOLING);
                ready.complete(this);
                toolingStage.complete(null);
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
        Peer peer;
        synchronized (lock) { peer = peers.get(role); }
        return cloneAndDescribe(peer);
    }

    private CompletableFuture<?> cloneAndDescribe(Peer peer) {
        Request clone = send(peer.role, Operation.CLONE, message("clone"), true, false, false, false, peer, -1);
        return clone.result().thenCompose(reply -> {
            synchronized (lock) {
                if (reply.error() || peer.id == null)
                    return CompletableFuture.failedFuture(new IOException("nREPL clone did not return a session"));
            }
            return describe(peer, -1).result();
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
            synchronized (lock) { peer.capabilities = Set.copyOf(names); }
        }).toCompletableFuture();
    }

    /**
     * A describe after a load answers for the load's place in dispatch order,
     * so it cannot overwrite a namespace an unscoped eval sent after the load
     * already reported. It goes to the load's own session, never a replacement.
     */
    private Request describe(Peer peer, long seq) {
        return send(peer.role, Operation.DESCRIBE, message("describe"), true, false, false, false, peer, seq);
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
                Peer peer = item.peer;
                item.status = message.status();
                if (item.operation.scopedTooling() || item.operation == Operation.RUNTIME_ACTION)
                    item.missingNamespace |= message.status().contains("namespace-not-found");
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
                    if (fields.get("versions") instanceof Map<?, ?> versions) {
                        peer.babashka |= versions.containsKey("babashka");
                        // nrepl.util.print/pprint is part of JVM nREPL starting at 0.8.
                        if (versions.get("nrepl") instanceof Map<?, ?> nrepl
                                && nrepl.get("major") instanceof Number major && nrepl.get("minor") instanceof Number minor)
                            peer.prettyPrinter = major.longValue() > 0 || major.longValue() == 0 && minor.longValue() >= 8;
                    }
                    if (fields.get("aux") instanceof Map<?, ?> aux && aux.get("current-ns") instanceof String current) {
                        observed = current;
                        persistent = observe(peer, item, current) && !peer.cljsRoute;
                    }
                    if (state == State.READY && peer == peers.get(item.role)) {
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
                } else if (item.operation == Operation.RUNTIME_ACTION || item.operation == Operation.RUNTIME_CONTROL) {
                    // Reload and test middleware answer in their own fields (reloading,
                    // error-ns, results, summary); output and status travel as usual.
                    for (var field : fields.entrySet())
                        if (!RUNTIME_ACTION_ENVELOPE.contains(field.getKey()))
                            item.control(field.getKey(), field.getValue());
                } else if (item.operation == Operation.COMPLETION) {
                    item.completions(fields.get("completions"));
                } else if (item.operation == Operation.DOCUMENTATION) {
                    // Bare lookup nests metadata under info; CIDER streams top-level fields.
                    Map<?, ?> info = fields.get("info") instanceof Map<?, ?> nested ? nested : fields;
                    for (String key : DOCUMENTATION_FIELDS)
                        if (info.get(key) instanceof String text)
                            item.control(key, text.length() > 65536 ? text.substring(0, 65536) + "…" : text);
                    if (info.get("file") instanceof String file && file.length() <= LOCATION_TEXT_LIMIT)
                        item.control("file", file);
                    for (String key : List.of("line", "column")) {
                        int number = positive(info.get(key));
                        if (number > 0)
                            item.control(key, number);
                    }
                } else if (item.operation == Operation.ELDOC) {
                    Map<?, ?> info = fields.get("info") instanceof Map<?, ?> nested ? nested : fields;
                    for (String key : SIGNATURE_FIELDS)
                        if (info.get(key) instanceof String text)
                            item.control(key, text.length() > SIGNATURE_TEXT_LIMIT
                                    ? text.substring(0, SIGNATURE_TEXT_LIMIT) + "…" : text);
                    if (info.get("eldoc") instanceof List<?> arities) {
                        String args = eldocArglists(arities);
                        if (!args.isEmpty())
                            item.control("eldoc", args);
                    }
                    if (info.get("class") instanceof List<?> classes && classes.size() == 1
                            && classes.getFirst() instanceof String cls && cls.length() <= SIGNATURE_TEXT_LIMIT)
                        item.control("class", cls);
                } else if (item.operation == Operation.MACROEXPAND) {
                    if (fields.get("expansion") instanceof String expansion)
                        item.control("expansion", expansion);
                } else if (namespace != null && item.operation == Operation.EVAL) {
                    observed = namespace;
                    persistent = !item.explicitNamespace && observe(peer, item, namespace) && !peer.cljsRoute;
                }
                if (peer.cljsRoute && item.operation.runsCode()) {
                    if (fields.get("err") instanceof String err) {
                        if (err.startsWith("The worker for this REPL has exited. You are now in CLJ again.")) {
                            item.workerExit = true;
                            peer.dialect = Dialect.UNKNOWN;
                        } else if (err.startsWith("Exited CLJS session. You are now in CLJ again.")) {
                            peer.dialect = Dialect.UNKNOWN;
                        } else {
                            String diagnostic = shadowDiagnostic(err);
                            if (diagnostic != null)
                                item.lateFailure = diagnostic;
                        }
                    }
                    // shadow-cljs answers a runtime exception with this value and its message in err.
                    if (item.workerExit) {
                        // The worker did not run the form. The next value is shadow's synthetic nil.
                        value = null;
                        if (message.status().contains("done"))
                            exception = CLJS_WORKER_EXITED;
                    } else if (":repl/exception!".equals(value)) {
                        value = null;
                        exception = Objects.requireNonNullElse(lastLine(item.stderr), "ClojureScript exception");
                    } else if (exception == null && "nil".equals(value)
                            && item.stderr.indexOf("No available JS runtime") >= 0) {
                        value = null;
                        exception = "No available JS runtime; start the build's JavaScript runtime";
                    } else if (item.lateFailure != null && "nil".equals(value)
                            && Long.valueOf(1).equals(fields.get("printed-value"))) {
                        // Shadow answers its compiler diagnostic with a preprinted nil, not an eval result.
                        value = null;
                        exception = item.lateFailure;
                    } else if (value != null) {
                        item.lateFailure = null;
                    }
                    if (message.status().contains("done") && value == null
                            && exception == null && item.exception == null && !item.interrupted
                            && !message.status().contains("interrupted")) {
                        if (item.lateFailure != null)
                            exception = item.lateFailure;
                        else if (item.value == null)
                            exception = lastLine(item.stderr);
                        if (exception != null && item.value == null)
                            item.control(CLJS_NO_VALUE, Boolean.TRUE);
                    }
                }
                // An inspector's value is its whole rendering, never printed output; the newest wins.
                if (item.inspector) {
                    if (value != null)
                        item.rendering = value;
                    if (fields.get("path") instanceof String path)
                        item.inspectorPath = path.length() > INSPECTOR_PATH_LIMIT
                                ? path.substring(0, INSPECTOR_PATH_LIMIT) + "\u2026" : path;
                } else if (value != null)
                    item.value = value;
                if (exception != null) {
                    item.exception = exception;
                    item.error = true;
                }
                // A CLJS signature contradicts a CLJ classification; a CLJS declaration stays.
                if (item.operation.runsCode()
                        && peer.dialect == Dialect.CLJ && cljsResponse(item.inspector ? null : value, exception)) {
                    peer.dialect = Dialect.UNKNOWN;
                    peer.declared = false;
                    dialectChanged = peer == peers.get(item.role);
                }
                for (String status : message.status()) {
                    item.error |= status.equals("error") || status.equals("unknown-op")
                            || status.equals("unknown-session") || status.equals("namespace-not-found")
                            || status.endsWith("-error");
                    item.interrupted |= status.equals("interrupted");
                }
                needInput = message.status().contains("need-input") && item.operation.runsCode();
                if (needInput) {
                    peer.waiting = message.requestId();
                    peer.submittedInput = null;
                }
                if (message.status().contains("done")) {
                    if (message.requestId().equals(peer.waiting))
                        peer.waiting = null;
                    if (peer.submittedInput != null && message.requestId().equals(peer.submittedInput.inputTarget))
                        peer.submittedInput = null;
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
                if (value != null && !item.inspector)
                    emitValue(message, item, value);
                if (item.role == Role.USER && item.operation.runsCode() && !item.inspector
                        && message.status().contains("nrepl.middleware.print/truncated"))
                    emit(message, item.role, Kind.ERR, "[nREPL truncated the printed value]\n", false);
                if (exception != null || message.status().contains("done") && item.error && item.exception == null)
                    emit(message, item.role, Kind.ERROR, exception == null ? "nREPL request failed" : exception, false);
                if (needInput)
                    emit(message, item.role, Kind.NEED_INPUT, "", false);
                if (message.status().contains("done"))
                    emit(message, item.role, Kind.DONE, "", false);
            }
        }
        catch (IOException failure) {
            if (!fail(failure, item.peer))
                item.result.completeExceptionally(failure);
        }
    }

    /** Routes out/err by session, so a retired session's late output keeps its role. */
    private void output(NreplConnection.Message message) {
        Role role = null;
        synchronized (lock) {
            if (state == State.CLOSED)
                return;
            String session = message.sessionId();
            if (session != null) {
                for (Peer peer : peers.values())
                    if (session.equals(peer.id))
                        role = peer.role;
                if (cljs != null && session.equals(cljs.id))
                    role = cljs.role;
                for (Peer peer : retired)
                    if (session.equals(peer.id))
                        role = peer.role;
            }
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

    private void emitValue(NreplConnection.Message message, Pending item, String value) {
        final Consumer<Event> listener;
        synchronized (lock) {
            if (state == State.CLOSED || item.discarded || item.peer.cljsRoute && item.peer != cljs)
                return;
            listener = events;
        }
        if (listener != null)
            deliver(listener, new Event(message.connectionId(), message.sessionId(), message.requestId(), item.role,
                    Kind.VALUE, value, false, () -> item.discarded));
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
        CompletableFuture<Void> tooling;
        IOException toolingReason;
        synchronized (lock) {
            state = State.CLOSED;
            for (Peer peer : peers.values()) {
                peer.waiting = null;
                peer.submittedInput = null;
            }
            for (Peer peer : retired) {
                peer.waiting = null;
                peer.submittedInput = null;
            }
            tooling = toolingFailure(event.reason());
            toolingReason = toolingUnavailable;
            listener = events;
            events = null;
        }
        interruptDeadline();
        ready.completeExceptionally(event.reason());
        tooling.completeExceptionally(toolingReason);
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
        fail(reason, null);
    }

    /** No source means initial handshake failure. Replacement and retired peers fail locally. */
    private boolean fail(IOException reason, Peer source) {
        CompletableFuture<Void> tooling;
        IOException toolingReason;
        synchronized (lock) {
            if (source == null ? state != State.CONNECTING
                    : state == State.CLOSED || source != peers.get(source.role)
                            || source.role == Role.TOOLING && state == State.READY && toolingPending)
                return false;
            state = State.CLOSED;
            connection.close(reason);
            tooling = toolingFailure(reason);
            toolingReason = toolingUnavailable;
        }
        interruptDeadline();
        ready.completeExceptionally(reason);
        tooling.completeExceptionally(toolingReason);
        return true;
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
