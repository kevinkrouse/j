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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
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
            Kind kind, String text, boolean persistentNamespace) {}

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

        private Request(String id, String sessionId, Dialect dialect, CompletableFuture<Reply> result) {
            this.id = id;
            this.sessionId = sessionId;
            this.dialect = dialect;
            this.result = result.minimalCompletionStage();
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
    }

    private enum Operation {
        CLONE, DESCRIBE, MIDDLEWARE, EVAL, LOAD, STDIN, INTERRUPT, PROBE, COMPLETION, DOCUMENTATION, ELDOC, JAVA;

        boolean scopedTooling() {
            return this == PROBE || this == COMPLETION || this == DOCUMENTATION || this == ELDOC || this == JAVA;
        }
    }

    private static final class Peer {
        final Role role;
        String id;
        String namespace;
        long dispatched;   // count of dispatched requests that may move the persistent namespace
        long namespaceSeq; // dispatch order of the newest applied namespace observation
        String waiting;
        Pending submittedInput; // A failed stdin can reopen only its own input prompt.
        Dialect dialect = Dialect.UNKNOWN;
        boolean declared; // dialect came from cljSetSessionDialect, not classification
        Set<String> capabilities = Set.of();

        Peer(Role role) { this.role = role; }
    }

    private static final List<String> DOCUMENTATION_FIELDS = List.of("ns", "name", "arglists-str", "forms-str", "doc");
    private static final int LOCATION_TEXT_LIMIT = 4096;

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
        final StringBuilder stderr; // namespace setup only: the tail of this request's err stream
        boolean stderrTruncated;
        List<Object> completionItems; // completion only: candidates streamed by reply messages

        Pending(Role role, Operation operation, boolean explicitNamespace, boolean namespaceSetup) {
            this.role = role;
            this.operation = operation;
            this.explicitNamespace = explicitNamespace;
            this.namespaceSetup = namespaceSetup;
            this.stderr = namespaceSetup ? new StringBuilder() : null;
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
            if (stderr != null && !stderr.isEmpty())
                data.put("err", (stderrTruncated ? "\u2026" : "") + stderr);
            return new Reply(status, data, value, exception, error, interrupted);
        }

        boolean internal() {
            return operation == Operation.CLONE || operation == Operation.DESCRIBE || operation == Operation.MIDDLEWARE
                    || operation.scopedTooling();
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
                if (item.peer == peer && (item.operation == Operation.EVAL || item.operation == Operation.LOAD))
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
        return send(role, Operation.EVAL, message, false, automatic, cljsSource(evaluation.file()), false);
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

    /**
     * Remote prefix completion on the tooling session {@code expectedToolingId}
     * names, in {@code namespace}. The advertised-op preference is CIDER's
     * modern {@code cider/complete}, then legacy {@code complete}, then bare
     * nREPL {@code completions}; none advertised fails the stage with
     * {@link CompletionCommands.Unavailable} so the caller can report the
     * missing feature. Before any completion is sent, the namespace's existence
     * is checked by evaluating the literal {@code true} with an explicit
     * {@code ns} on that same tooling session: read-only, it never requires,
     * initializes, or executes source, never creates the namespace, never moves
     * the session's persistent namespace, and never reclassifies a dialect.
     * A missing namespace fails the stage with {@link MissingCompletionNamespace}
     * — a bare {@code completions} server answers from {@code user} instead,
     * which would silently complete the wrong namespace. A stale or replaced
     * tooling ID, a tooling session still starting or unavailable, or a USER or
     * TOOLING dialect that is not CLJ completes with no candidates: local
     * results stand and nothing is sent. The completion always targets the
     * probed session object itself, never a replacement. Cancellation settles
     * the stage with {@link CancellationException}, interrupts the in-flight
     * request best-effort, and ignores its late replies.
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
                completion = send(Role.TOOLING, query, toolingMessage(operation, namespace, symbol),
                        false, false, false, false, peer, -1);
                inFlight.set(completion);
            }
            completion.result().whenComplete((answer, completionFailure) -> {
                if (completionFailure != null)
                    failQuery(stage, unsubscribe, unwrap(completionFailure));
                else if (answer.status().contains("namespace-not-found"))
                    failQuery(stage, unsubscribe, new MissingCompletionNamespace(namespace));
                else if (answer.interrupted() || answer.error())
                    failQuery(stage, unsubscribe, new IOException(namespace + ": " + operation + " failed"));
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
        return send(role, operation, message, internal, automatic, cljsSource, setup, null, -1);
    }

    /**
     * {@code target}, when given, is the peer a follow-up must reach, refused
     * once retired; {@code describeSeq}, when not negative, is the dispatch
     * order a describe's namespace answer counts as.
     */
    private Request send(Role role, Operation operation, Map<String, Object> message, boolean internal,
            boolean automatic, boolean cljsSource, boolean setup, Peer target, long describeSeq) {
        Objects.requireNonNull(role);
        Pending item = new Pending(role, operation, message.containsKey("ns"), setup);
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
            else if (target != null && target != current)
                failure = new IOException("nREPL session was retired");
            else if (!internal && role == Role.TOOLING && (operation == Operation.EVAL || operation == Operation.LOAD)
                    && (toolingPending || toolingUnavailable != null))
                failure = toolingUnavailable != null ? new IOException(toolingUnavailable.getMessage())
                        : new IOException("A replacement tooling session is starting; wait until it is ready");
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
                    sessionId = (String) message.get("session");
                    outstanding.put(raw.id(), item);
                    // A completion probe or query is read-only: it cannot switch the
                    // evaluator, so it never invalidates the session's verification.
                    if ((operation == Operation.EVAL || operation == Operation.LOAD)
                            && switchCapable() && peer.dialect != Dialect.UNKNOWN) {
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
            synchronized (lock) {
                outstanding.remove(raw.id(), item);
                Peer peer = item.peer;
                if (peer.submittedInput == item) {
                    peer.submittedInput = null;
                    if ((failure != null || item.error) && state == State.READY
                            && connection.state() == NreplConnection.State.CONNECTED)
                        peer.waiting = item.inputTarget;
                }
            }
            if (failure != null)
                item.result.completeExceptionally(unwrap(failure));
            else
                item.result.complete(item.reply());
            if (operation == Operation.LOAD && raw.accepted() && state == State.READY)
                describe(item.peer, item.seq);
        });
        return new Request(raw.id(), sessionId, dispatched, item.result);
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
        Request clone = send(role, Operation.CLONE, message("clone"), true, false, false, false, peer, -1);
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
                if (item.operation.scopedTooling())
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
                    if (fields.get("aux") instanceof Map<?, ?> aux && aux.get("current-ns") instanceof String current) {
                        observed = current;
                        persistent = observe(peer, item, current);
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
                    dialectChanged = peer == peers.get(item.role);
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
