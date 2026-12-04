/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.armedbear.j.Buffer;
import org.armedbear.j.extension.clojure.NreplSession.Evaluation;
import org.armedbear.j.extension.clojure.NreplSession.Reply;

/**
 * The namespace setup gate and ordered source queue of one connection
 * generation.
 *
 * <p>The gate keeps one current record per namespace, keyed by the exact
 * {@code ns} form text. A record a newer fingerprint superseded stays
 * outstanding until it settles, so {@link #invalidate} fails it too. Setup
 * runs on the TOOLING session through {@link NreplSession#evalNamespaceSetup},
 * which applies the user and tooling dialect policy atomically at dispatch,
 * so the user session's persistent namespace and the REPL prompt never move.
 *
 * <p>{@link #ensure} shares a pending setup of the same fingerprint and
 * serializes a changed one after it. Record insertion and the record's place
 * on the setup chain are taken under one lock, so concurrent ensures cannot
 * reorder. Each setup turn first awaits the captured session's handshake: an
 * ensure made while CONNECTING queues instead of failing, and a failed
 * handshake fails its waiters. Every tooling request then awaits
 * {@link NreplSession#toolingReady}, so it reaches a replacement tooling
 * session, never a retired one. Before reusing evidence (a successful ns form
 * or tracked load) it rechecks on
 * the tooling session that the namespace still exists. Only a successful
 * check answers: true keeps the evidence, false drops it and reruns the
 * initializer, and a failed, interrupted or anomalous check fails the setup
 * rather than guessing. Existence alone is never readiness: a namespace made
 * by {@code in-ns}, or left by a failed require, has no evidence, so its
 * {@code ns} form still runs. A new fingerprint, a FAILED record and an
 * explicit retry rerun it too; existence never clears FAILED. An explicit
 * rerun never joins a pending existence-only probe, which would report a
 * rerun that never ran, but it does join a pending initializer of the same
 * fingerprint, so duplicate explicit requests share one run.
 *
 * <p>{@link #ensureForEval} also reserves the namespace for the caller's
 * eval until that eval finishes. An ensure that creates a record snapshots
 * the reservations made before it, and its initializer runs only once those
 * evals finished (a shared request copies nothing and takes no chain turn),
 * so a changed or explicit setup never mutates a namespace under an earlier
 * submission's eval, even one still waiting in the dispatch queue.
 * {@link #reserveForEval} reserves the user session's namespace the same way
 * for an eval of a file without an {@code ns} form; that namespace may become
 * known only at the handshake, and an ensure made before then waits for the
 * eval only if it resolves to the ensure's namespace. An ensure
 * never waits for its own or a later reservation, and an existence-only
 * check waits for none. Every tooling setup request, existence checks and
 * bootstraps for any namespace, runs on one serialized chain. Nothing here
 * evaluates a whole file or runs on caret movement.
 *
 * <p>The queue dispatches source submissions in submission order: each
 * item's prerequisite starts at once, so concurrent evaluations share one
 * setup, but the item is dispatched only after every earlier item was
 * dispatched or failed. A failed prerequisite fails only its own item.
 *
 * <p>{@link #beforeLoad} gives a tracked {@code cljLoadFile} its own place on
 * the same chain, and {@link #beforeRefresh} a runtime refresh. Nothing
 * shares a record made before a later load or refresh, and setups and loads
 * each wait only for what was reserved before them, so the chain cannot
 * cycle; {@code beforeLoad} and {@code beforeRefresh} document the evidence
 * rules.
 *
 * <p>{@link #cancel} interrupts the setup request in flight by its own ID on
 * the session it was sent on, then waits a bounded time for it to end. If it
 * ends, its record is FAILED and the next ensure reruns it. If not, the
 * record is STUCK: its waiters fail, the chain moves on at once and the
 * session retires that tooling session behind a fresh clone. A stuck
 * namespace is not set up again automatically, since its load may still hold
 * runtime locks; only an explicit ensure retries it. A request that runs past
 * the slow threshold is reported once and never interrupted on a timer.
 * Replies to a cancelled request settle nothing.
 *
 * <p>{@link #invalidate} on disconnect or replacement fails every pending
 * waiter and every pending load gate with a connection error, and a late
 * outcome settles nothing. The instance belongs to one
 * {@link NreplSession}, so a late reply from a dead connection settles only
 * its own records, never a newer generation's.
 */
final class NamespaceSetup {
    private enum State { READY, FAILED, PENDING, STUCK }

    enum CancelOutcome {
        /** No setup request was in flight. */
        NONE,
        /** The interrupted request ended; the next ensure reruns it. */
        STOPPED,
        /** The request would not stop; its tooling session was replaced. */
        RETIRED,
        /** The request would not stop and no replacement tooling session is available. */
        RECONNECT_NEEDED
    }

    record Cancellation(String namespace, CompletionStage<CancelOutcome> outcome) {
        static final Cancellation NONE = new Cancellation(null, CompletableFuture.completedStage(CancelOutcome.NONE));
    }

    /** A queued source command's interrupt target; neither when it only awaits dispatch. */
    record SourceBlocker(Cancellation setup, String loadId) {
        static final SourceBlocker NONE = new SourceBlocker(Cancellation.NONE, null);
    }

    /** The waiter's setup was cancelled. */
    static final class SetupCancelled extends IOException {
        SetupCancelled(String namespace) {
            super(namespace + ": namespace setup was cancelled");
        }
    }

    /** The namespace's cancelled setup never stopped, so it is not set up again automatically. */
    static final class SetupStuck extends IOException {
        SetupStuck(String namespace) {
            super(namespace + ": namespace setup did not stop after cancellation and may still be running; "
                    + "run cljInitializeNamespace to retry it");
        }
    }

    /**
     * The server ran the setup or the existence check and reported an
     * unsuccessful outcome. Distinguishes a setup the user can fix and retry
     * from a dialect refusal, a failed handshake or a closed transport, which
     * never reached the evaluator.
     */
    static final class SetupFailure extends IOException {
        SetupFailure(String message) {
            super(message);
        }
    }

    private static final class Record {
        final String namespace;
        final String fingerprint;
        // Certain to run the initializer when its turn comes: explicit, or
        // certain to find no evidence of its form. An explicit rerun may
        // share it. Any other record decides at its turn, from the evidence
        // the chain left before it, whether it only rechecks existence.
        final boolean initializer;
        // The number of loads reserved before this record: a request after a
        // later load never shares it, since it answers for the namespace as
        // it was before that load.
        final long loadsBefore;
        // The evals reserved for this namespace before this record's ensure;
        // dropped once the initializer starts or the record settles.
        List<CompletionStage<?>> prior;
        final CompletableFuture<Void> future = new CompletableFuture<>();
        final CompletionStage<Void> view = future.minimalCompletionStage();
        // Ends the record's chain turn; a stuck request ends it before its reply.
        final CompletableFuture<Void> turnEnded = new CompletableFuture<>();
        State state = State.PENDING;

        Record(String namespace, String fingerprint, boolean initializer, long loadsBefore,
                List<CompletionStage<?>> prior) {
            this.namespace = namespace;
            this.fingerprint = fingerprint;
            this.initializer = initializer;
            this.loadsBefore = loadsBefore;
            this.prior = prior;
        }
    }

    /** One sent tooling setup request: an existence check or a bootstrap. */
    private static final class Flight {
        final Record record;
        final NreplSession.Request request;
        final CompletableFuture<Reply> result = new CompletableFuture<>();
        CompletableFuture<CancelOutcome> outcome;
        Cancellation cancellation;
        ScheduledFuture<?> slowNotice;
        ScheduledFuture<?> cancelWait;
        // The cancellation settled as STOPPED or STUCK.
        boolean decided;

        Flight(Record record, NreplSession.Request request) {
            this.record = record;
            this.request = request;
        }
    }

    /**
     * What a tracked file load declares, from one reader snapshot:
     * {@code forms} maps each namespace whose last {@code ns} declaration is
     * complete to that form, credited when the load succeeds;
     * {@code incomplete} names each namespace whose last declaration never
     * finished, so the load runs no reliable form for it. The two never share
     * a namespace.
     */
    record LoadDeclarations(Map<String, String> forms, Set<String> incomplete) {
        static final LoadDeclarations NONE = new LoadDeclarations(Map.of(), Set.of());

        LoadDeclarations {
            forms = Map.copyOf(forms);
            incomplete = Set.copyOf(incomplete);
            for (String namespace : incomplete)
                if (forms.containsKey(namespace))
                    throw new IllegalArgumentException(namespace + " is both complete and incomplete");
        }
    }

    /** One tracked file load's, or one runtime refresh's, place on the setup chain. */
    private static final class Load {
        // The forms the load credits and the namespaces it can only invalidate.
        final LoadDeclarations declarations;
        // A runtime refresh, which may have reloaded or removed any namespace.
        final boolean refresh;
        // Opens once every earlier setup and load had its turn and the handshake succeeded.
        final CompletableFuture<Void> gate = new CompletableFuture<>();
        // Ends once the outcome settled, the gate failed, or the generation died.
        final CompletableFuture<Void> turnEnded = new CompletableFuture<>();

        Load(LoadDeclarations declarations, boolean refresh) {
            this.declarations = declarations;
            this.refresh = refresh;
        }
    }

    /** A source eval's reservation of the user session's namespace, which may resolve only at the handshake. */
    private static final class UserReservation {
        final CompletionStage<String> namespace;
        final CompletionStage<?> evalFinished;
        // The namespace it is reserved under once resolved; null while unresolved or unknown.
        String reserved;

        UserReservation(CompletionStage<String> namespace, CompletionStage<?> evalFinished) {
            this.namespace = namespace;
            this.evalFinished = evalFinished;
        }
    }

    private static final int DETAIL_LIMIT = 240;

    private final NreplSession session;
    private final Consumer<Runnable> dispatcher;
    private final ScheduledExecutorService timer;
    private final Duration slowAfter;
    private final Duration cancelWait;
    private final Consumer<String> notices;
    private final Object lock = new Object();
    private record SourceWait(Buffer source, CompletableFuture<?> gate, boolean ordered) {}
    // Submission order matters: a later source command can be blocked by an earlier command's gate.
    private final List<SourceWait> sourceWaits = new ArrayList<>();
    // The current record per namespace, consulted only to share a pending setup.
    private final Map<String, Record> records = new HashMap<>();
    // Namespace to the ns form of its last successful setup or tracked load:
    // evidence reused only after an existence recheck.
    private final Map<String, String> evidence = new HashMap<>();
    // Loads whose turn has not ended yet.
    private final Set<Load> loads = new HashSet<>();
    // Every load ever reserved on this generation.
    private long loadCount;
    // Every record not yet settled, including ones a newer fingerprint superseded.
    private final Set<Record> outstanding = new HashSet<>();
    // Namespaces whose cancelled setup never stopped; only an explicit ensure reruns them.
    private final Set<String> stuck = new HashSet<>();
    // The setup request sent and not yet answered or given up on.
    private Flight inFlight;
    // Loads hold the setup chain one at a time. Non-null only after dispatch
    // accepted the USER request and until that load's turn ends.
    private String activeLoadId;
    // Evals reserved per namespace that have not finished yet, in reservation order.
    private final Map<String, Set<CompletionStage<?>>> reservations = new HashMap<>();
    // User-namespace reservations whose namespace has not resolved yet.
    private final Set<UserReservation> unresolved = new HashSet<>();
    // The single chain every tooling setup request and tracked load runs on, one after another.
    private CompletionStage<Void> setups = CompletableFuture.completedFuture(null);
    // The ordered source queue: an item's turn ends once it was dispatched or failed.
    private CompletionStage<Void> submissions = CompletableFuture.completedFuture(null);
    private boolean invalidated;

    /**
     * {@code notices} gets one message, on the dispatcher, for each setup
     * request still running after {@code slowAfter}; {@link #cancel} waits up
     * to {@code cancelWait} for an interrupted request to end.
     */
    NamespaceSetup(NreplSession session, Consumer<Runnable> dispatcher, ScheduledExecutorService timer,
            Duration slowAfter, Duration cancelWait, Consumer<String> notices) {
        this.session = Objects.requireNonNull(session);
        this.dispatcher = Objects.requireNonNull(dispatcher);
        this.timer = Objects.requireNonNull(timer);
        this.slowAfter = Objects.requireNonNull(slowAfter);
        this.cancelWait = Objects.requireNonNull(cancelWait);
        this.notices = Objects.requireNonNull(notices);
    }

    NreplSession session() { return session; }

    /** Whether the namespace's cancelled setup never stopped and awaits an explicit retry. */
    boolean stuck(String namespace) {
        synchronized (lock) {
            return stuck.contains(namespace);
        }
    }

    /**
     * Cancels the setup request in flight: interrupts it by its own ID and
     * waits up to the cancel wait for it to end. Its waiters fail with
     * {@link SetupCancelled} before the outcome completes. Concurrent calls
     * share one cancellation; the outcome never completes exceptionally.
     */
    Cancellation cancel() {
        return cancel(null);
    }

    /** A setup asking for stdin follows the same bounded cancellation policy, never a connection close. */
    Cancellation cancel(String requestId) {
        Flight flight;
        synchronized (lock) {
            flight = inFlight;
            if (flight == null || invalidated || requestId != null && !requestId.equals(flight.request.id()))
                return Cancellation.NONE;
            if (flight.cancellation != null)
                return flight.cancellation;
            flight.outcome = new CompletableFuture<>();
            flight.cancellation = new Cancellation(flight.record.namespace, flight.outcome.minimalCompletionStage());
            cancelTimer(flight.slowNotice);
            session.interrupt(NreplSession.Role.TOOLING, flight.request.id());
            // An acknowledged interrupt is not an ended request: only its reply or this timer decides.
            flight.cancelWait = schedule(() -> giveUp(flight), cancelWait);
        }
        return flight.cancellation;
    }

    /**
     * Ensures {@code namespace} is initialized by {@code nsForm} on this
     * generation. The stage completes once it is ready and fails when setup
     * fails, the dialect policy refuses it, the handshake fails, or the
     * connection is gone. {@code explicit} reruns the initializer even over
     * READY evidence and never shares a pending existence-only probe. Any
     * initializer this runs waits for the evals reserved before this call.
     * A stuck namespace fails a non-explicit request with {@link SetupStuck}
     * at once. Safe to call while the session is still CONNECTING.
     */
    CompletionStage<Void> ensure(String namespace, String nsForm, boolean explicit) {
        return ensure(namespace, nsForm, explicit, null);
    }

    /**
     * {@link #ensure} for a source eval in {@code namespace}, which also
     * reserves the namespace until {@code evalFinished} completes, normally
     * or not. A later ensure for the namespace runs no initializer before
     * then. The caller completes {@code evalFinished} on every outcome: the
     * eval's result, a refusal, a skipped dispatch or a failed prerequisite.
     */
    CompletionStage<Void> ensureForEval(String namespace, String nsForm, CompletionStage<?> evalFinished) {
        return ensure(namespace, nsForm, false, Objects.requireNonNull(evalFinished));
    }

    /** Keep a source buffer's interrupt off unrelated user requests until its command dispatches. */
    void trackWait(Buffer source, CompletionStage<?> dispatched, CompletableFuture<?> gate, boolean ordered) {
        SourceWait wait = new SourceWait(source, gate, ordered);
        synchronized (lock) {
            sourceWaits.add(wait);
        }
        dispatched.whenComplete((ignored, failure) -> {
            synchronized (lock) {
                sourceWaits.remove(wait);
            }
        });
    }

    void loadDispatched(NreplSession.Request request) {
        synchronized (lock) {
            if (!invalidated && request.sessionId() != null)
                activeLoadId = request.id();
        }
    }

    /** Null: not queued. Otherwise target only a request holding the waiting command's chain. */
    SourceBlocker cancelBlockingSetup(Buffer source) {
        synchronized (lock) {
            boolean earlierBlocked = false;
            boolean waiting = false;
            for (SourceWait wait : sourceWaits) {
                boolean blocked = wait.gate != null && !wait.gate.isDone();
                if (wait.source == source) {
                    waiting = true;
                    if (blocked || wait.ordered && earlierBlocked) {
                        if (activeLoadId != null)
                            return new SourceBlocker(Cancellation.NONE, activeLoadId);
                        Cancellation cancellation = cancel();
                        return cancellation == Cancellation.NONE ? SourceBlocker.NONE : new SourceBlocker(cancellation, null);
                    }
                }
                earlierBlocked |= wait.ordered && blocked;
            }
            return waiting ? SourceBlocker.NONE : null;
        }
    }

    /**
     * Reserves the user session's namespace for a source eval of a file
     * without an {@code ns} form until {@code evalFinished} completes,
     * normally or not. {@code namespace} resolves to the namespace the eval
     * runs in: the one captured at invocation or, for a session still
     * connecting, the one its handshake observes; null, a failure or a dead
     * generation reserves nothing. A later ensure for that namespace runs no
     * initializer before the eval finishes, even one made before the
     * namespace resolved. Nothing here waits; the caller completes
     * {@code evalFinished} on every outcome.
     */
    void reserveForEval(CompletionStage<String> namespace, CompletionStage<?> evalFinished) {
        UserReservation reservation = new UserReservation(Objects.requireNonNull(namespace),
                Objects.requireNonNull(evalFinished));
        synchronized (lock) {
            if (invalidated)
                return;
            unresolved.add(reservation);
        }
        namespace.whenComplete((name, failure) -> resolve(reservation, failure == null ? name : null));
        evalFinished.whenComplete((ignored, failure) -> release(reservation));
    }

    private CompletionStage<Void> ensure(String namespace, String nsForm, boolean explicit,
            CompletionStage<?> evalFinished) {
        Objects.requireNonNull(namespace);
        Objects.requireNonNull(nsForm);
        Record record;
        CompletionStage<Void> shared = null;
        CompletionStage<Void> previous = null;
        synchronized (lock) {
            if (invalidated)
                return CompletableFuture.failedStage(disconnected());
            IOException unavailable = session.toolingUnavailable();
            if (unavailable != null)
                return CompletableFuture.failedStage(unavailable);
            Record existing = records.get(namespace);
            // An explicit rerun may share a pending initializer, never a
            // pending existence-only probe: the probe would settle it without
            // ever running the ns form. Nothing shares a record made before a
            // later load: its answer would predate that load.
            if (existing != null && existing.state == State.PENDING && existing.fingerprint.equals(nsForm)
                    && existing.loadsBefore == loadCount && (existing.initializer || !explicit)) {
                record = existing;
                shared = existing.view;
            } else if (!explicit && stuck.contains(namespace)) {
                return CompletableFuture.failedStage(new SetupStuck(namespace));
            } else {
                // With no load ahead, only setups of this namespace change its
                // evidence before this record's turn, and those leave this
                // form as evidence only when a pending setup of it is current,
                // which a non-explicit request shares instead.
                boolean initializer = explicit || (loads.isEmpty() && !nsForm.equals(evidence.get(namespace)));
                // The record takes its place on the chain under the same lock
                // as its insertion, so concurrent ensures cannot reorder.
                record = new Record(namespace, nsForm, initializer, loadCount, reservedFor(namespace));
                records.put(namespace, record);
                outstanding.add(record);
                previous = setups;
                setups = record.turnEnded;
            }
            // Reserved after the snapshot: an ensure never waits for itself.
            if (evalFinished != null)
                reservations.computeIfAbsent(namespace, ignored -> new LinkedHashSet<>()).add(evalFinished);
        }
        if (evalFinished != null)
            evalFinished.whenComplete((ignored, failure) -> release(namespace, evalFinished));
        if (shared != null)
            return shared;
        // The setup itself starts outside the lock.
        previous.whenComplete((ignored, earlier) -> {
            CompletionStage<Void> turn;
            try {
                turn = setUp(record);
            }
            catch (RuntimeException unexpected) {
                turn = settle(record, unexpected);
            }
            turn.whenComplete((value, failure) -> record.turnEnded.complete(null));
        });
        return record.view;
    }

    /** {@link #beforeLoad(LoadDeclarations, CompletionStage)} for a load whose every declaration is complete. */
    CompletionStage<Void> beforeLoad(Map<String, String> forms, CompletionStage<Boolean> outcome) {
        return beforeLoad(new LoadDeclarations(forms, Set.of()), outcome);
    }

    /**
     * Reserves a tracked file load's place on the setup chain, before the
     * load is queued. {@code declarations} gives the last complete {@code ns}
     * form the file runs for each namespace and names each namespace whose
     * last declaration is incomplete; {@link LoadDeclarations#NONE} gives no
     * reliable declaration. The returned stage opens once every earlier setup
     * and load had its turn and the handshake succeeded, and fails when the
     * handshake fails or the connection is gone; the load must not dispatch
     * before it opens. The caller settles {@code outcome} with true for a
     * successful load, false for a dispatched load that failed, or null if
     * no request was sent. An unsent load leaves earlier evidence intact.
     *
     * <p>Every setup requested after this call, for any namespace, waits for
     * the outcome. Success credits each complete namespace with its own form
     * as evidence a later request rechecks for existence before reusing;
     * failure credits nothing and drops the evidence of every complete
     * namespace. Whatever the outcome, a load that ran drops the evidence of
     * every incomplete namespace: it ran no reliable form for it, and may
     * have run an earlier one. A load runs no tooling request itself.
     */
    CompletionStage<Void> beforeLoad(LoadDeclarations declarations, CompletionStage<Boolean> outcome) {
        return reserveTurn(new Load(Objects.requireNonNull(declarations), false), outcome);
    }

    /**
     * Reserves a runtime refresh's place on the setup chain, before it is
     * queued, exactly as {@link #beforeLoad} does for a load: the returned
     * gate opens once every earlier setup and load had its turn and the
     * handshake succeeded, every setup requested after this call waits for
     * the outcome, and the caller settles {@code outcome} with true, false,
     * or null if no request was sent. A reload that was sent drops all
     * readiness evidence whatever its outcome: it may have reloaded, redefined
     * or removed any namespace, a failed one possibly after reloading some,
     * so each namespace's next evaluation reruns its {@code ns} form. An
     * unsent refresh leaves evidence intact, as does one with {@code reloads}
     * false, such as clearing the reload tracker, which changes no namespace.
     * It clears no STUCK namespace, whose cancelled setup may still hold
     * runtime locks.
     */
    CompletionStage<Void> beforeRefresh(CompletionStage<Boolean> outcome, boolean reloads) {
        return reserveTurn(new Load(LoadDeclarations.NONE, reloads), outcome);
    }

    private CompletionStage<Void> reserveTurn(Load load, CompletionStage<Boolean> outcome) {
        Objects.requireNonNull(outcome);
        CompletionStage<Void> previous;
        synchronized (lock) {
            if (invalidated)
                return CompletableFuture.failedStage(disconnected());
            loads.add(load);
            ++loadCount;
            // Taken under the same lock as every setup's place, so a setup
            // requested after this call cannot run before the load settles.
            previous = setups;
            setups = load.turnEnded;
        }
        previous.whenComplete((ignored, earlier) -> session.ready().whenComplete((ready, failure) -> {
            boolean gone;
            synchronized (lock) {
                gone = invalidated;
            }
            if (failure != null || gone) {
                // The load never dispatches, so nothing about it is known.
                endLoad(load, null);
                load.gate.completeExceptionally(failure != null ? unwrap(failure) : disconnected());
                return;
            }
            load.gate.complete(null);
            outcome.whenComplete((succeeded, error) ->
                    endLoad(load, error == null ? succeeded : Boolean.FALSE));
        }));
        return load.gate.minimalCompletionStage();
    }

    /**
     * Queues a source submission. {@code prerequisite} has already started;
     * once it succeeds with {@code ready} and every earlier item has had its
     * turn, {@code dispatch} accepts it, else {@code failed} gets the
     * prerequisite's failure. Either runs through the dispatcher, in
     * submission order.
     */
    <T> CompletionStage<Void> submit(CompletionStage<T> prerequisite, Consumer<? super T> dispatch, Consumer<Throwable> failed) {
        Objects.requireNonNull(prerequisite);
        Objects.requireNonNull(dispatch);
        Objects.requireNonNull(failed);
        CompletableFuture<Void> turn = new CompletableFuture<>();
        CompletionStage<Void> previous;
        synchronized (lock) {
            previous = submissions;
            submissions = turn;
        }
        previous.whenComplete((ignored, earlier) -> prerequisite.whenComplete((ready, failure) ->
                dispatcher.accept(() -> {
                    try {
                        if (failure == null)
                            dispatch.accept(ready);
                        else
                            failed.accept(unwrap(failure));
                    }
                    finally {
                        turn.complete(null);
                    }
                })));
        return turn.minimalCompletionStage();
    }

    /**
     * Fails every pending setup waiter and load gate, drops all evidence,
     * cancels pending timers and refuses later setup and loads. A late load
     * outcome settles nothing. A cancellation still waiting reports STOPPED:
     * the connection's end stopped the request.
     */
    void invalidate() {
        List<Record> pending = new ArrayList<>();
        List<Load> reserved;
        Flight cancelling = null;
        synchronized (lock) {
            if (invalidated)
                return;
            invalidated = true;
            // Every outstanding record fails, including ones a newer
            // fingerprint superseded out of the map.
            for (Record record : outstanding)
                if (record.state == State.PENDING) {
                    record.state = State.FAILED;
                    record.prior = List.of();
                    pending.add(record);
                }
            outstanding.clear();
            reservations.clear();
            unresolved.clear();
            evidence.clear();
            stuck.clear();
            reserved = List.copyOf(loads);
            loads.clear();
            activeLoadId = null;
            Flight flight = inFlight;
            inFlight = null;
            if (flight != null) {
                cancelTimer(flight.slowNotice);
                cancelTimer(flight.cancelWait);
                if (flight.cancellation != null && !flight.decided) {
                    flight.decided = true;
                    cancelling = flight;
                }
            }
        }
        IOException reason = disconnected();
        for (Record record : pending)
            record.future.completeExceptionally(reason);
        // A gate already open stays open; its load's outcome no longer counts.
        for (Load load : reserved) {
            load.gate.completeExceptionally(reason);
            load.turnEnded.complete(null);
        }
        if (cancelling != null) {
            cancelling.result.completeExceptionally(reason);
            cancelling.outcome.complete(CancelOutcome.STOPPED);
        }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private void release(String namespace, CompletionStage<?> evalFinished) {
        synchronized (lock) {
            Set<CompletionStage<?>> reserved = reservations.get(namespace);
            if (reserved != null && reserved.remove(evalFinished) && reserved.isEmpty())
                reservations.remove(namespace);
        }
    }

    /** Moves a still-held reservation under its resolved namespace; an unknown one reserves nothing. */
    private void resolve(UserReservation reservation, String namespace) {
        synchronized (lock) {
            // Released, or the generation died, before the namespace was known.
            if (!unresolved.remove(reservation) || namespace == null)
                return;
            reservation.reserved = namespace;
            reservations.computeIfAbsent(namespace, ignored -> new LinkedHashSet<>()).add(reservation.evalFinished);
        }
    }

    private void release(UserReservation reservation) {
        synchronized (lock) {
            if (!unresolved.remove(reservation) && reservation.reserved != null)
                release(reservation.reserved, reservation.evalFinished);
        }
    }

    /**
     * The evals an ensure for {@code namespace} made now must let finish
     * before its initializer: those reserved for it, and each unresolved
     * user-namespace eval once it resolves to it. Caller holds the lock.
     */
    private List<CompletionStage<?>> reservedFor(String namespace) {
        Set<CompletionStage<?>> reserved = reservations.get(namespace);
        if (unresolved.isEmpty())
            return reserved == null ? List.of() : List.copyOf(reserved);
        List<CompletionStage<?>> prior = reserved == null ? new ArrayList<>() : new ArrayList<>(reserved);
        for (UserReservation pending : unresolved) {
            CompletionStage<Object> finished = pending.evalFinished.handle((ignored, failure) -> null);
            prior.add(pending.namespace.handle((name, failure) -> failure == null ? name : null)
                    .thenCompose(name -> namespace.equals(name) ? finished
                            : CompletableFuture.<Object>completedStage(null)));
        }
        return prior;
    }

    /**
     * Ends a load's turn: {@code succeeded} true credits each complete
     * namespace with its form, false drops their evidence, and either drops
     * the evidence of each incomplete namespace; null (the load never
     * dispatched) changes nothing. A failed load may have redefined or
     * removed more than its declarations show, so it never counts as
     * evidence. Its other namespaces keep theirs: they are rechecked for
     * existence before reuse, and nothing here can tell what else it touched.
     * Only a credited form re-establishes a namespace, so only it clears
     * STUCK. A refresh declares nothing; one that was dispatched drops every
     * namespace's evidence, whatever its outcome.
     */
    private void endLoad(Load load, Boolean succeeded) {
        synchronized (lock) {
            activeLoadId = null;
            if (loads.remove(load) && succeeded != null) {
                if (load.refresh)
                    evidence.clear();
                for (Map.Entry<String, String> declaration : load.declarations.forms().entrySet())
                    if (succeeded) {
                        evidence.put(declaration.getKey(), declaration.getValue());
                        stuck.remove(declaration.getKey());
                    } else
                        evidence.remove(declaration.getKey());
                for (String namespace : load.declarations.incomplete())
                    evidence.remove(namespace);
            }
        }
        load.turnEnded.complete(null);
    }

    /**
     * One setup on the chain: wait for the handshake, then recheck existence
     * when a record not bound to run the initializer finds its own form as
     * evidence, else (or when it is missing) run the exact {@code ns} form
     * once the evals reserved before it finished. The evidence is read at
     * the turn, after every earlier setup and load settled. The check and its
     * fallback bootstrap share one turn, so no other setup interleaves.
     */
    private CompletionStage<Void> setUp(Record record) {
        return session.toolingReady().handle((ready, failure) -> {
            if (failure != null)
                return settle(record, unwrap(failure));
            boolean check;
            synchronized (lock) {
                if (invalidated)
                    return settle(record, disconnected());
                // A cancellation already failed this queued record: its turn sends nothing.
                if (record.state != State.PENDING)
                    return CompletableFuture.<Void>completedFuture(null);
                check = !record.initializer && record.fingerprint.equals(evidence.get(record.namespace));
            }
            return check ? recheck(record) : initialize(record);
        }).thenCompose(stage -> stage);
    }

    /**
     * Reuses evidence only on a successful existence answer: true keeps it,
     * false drops it and runs the initializer. A failed, interrupted or
     * anomalous check fails the setup: an answer the server never gave counts
     * neither as missing nor as present.
     */
    private CompletionStage<Void> recheck(Record record) {
        String code = "(clojure.core/some? (clojure.core/find-ns (quote " + record.namespace + ")))";
        return tooling(record, code).handle((reply, failure) -> {
            if (failure != null)
                return settle(record, unwrap(failure));
            if (reply == null)
                return settle(record, new SetupFailure("namespace existence check returned no reply"));
            if (reply.interrupted())
                return settle(record, new SetupFailure("namespace existence check was interrupted"));
            if (reply.error())
                return settle(record, new SetupFailure("namespace existence check failed: " + detail(reply)));
            String value = reply.value();
            if ("true".equals(value))
                return settle(record, null);
            if ("false".equals(value))
                return initialize(record);
            return settle(record, new SetupFailure("namespace existence check returned "
                    + (value == null ? "no value" : "'" + bounded(value) + "'")));
        }).thenCompose(stage -> stage);
    }

    /** Runs the exact {@code ns} form once every eval reserved before the record finished. */
    private CompletionStage<Void> initialize(Record record) {
        List<CompletionStage<?>> waiting;
        synchronized (lock) {
            waiting = record.prior;
            record.prior = List.of();
        }
        CompletableFuture<?>[] prior = new CompletableFuture<?>[waiting.size()];
        for (int i = 0; i < prior.length; ++i)
            prior[i] = waiting.get(i).toCompletableFuture();
        return CompletableFuture.allOf(prior).handle((ignored, failure) -> {
            synchronized (lock) {
                if (invalidated)
                    return settle(record, disconnected());
            }
            return bootstrap(record);
        }).thenCompose(stage -> stage);
    }

    private CompletionStage<Void> bootstrap(Record record) {
        return tooling(record, record.fingerprint).handle((reply, failure) -> {
            if (failure != null)
                return settle(record, unwrap(failure));
            if (reply == null)
                return settle(record, new SetupFailure("namespace setup returned no reply"));
            if (!reply.error() && !reply.interrupted())
                return settle(record, null);
            String what = reply.interrupted() ? "namespace setup was interrupted" : "ns form failed";
            return settle(record, new SetupFailure(what + ": " + detail(reply)));
        }).thenCompose(stage -> stage);
    }

    /**
     * One tooling setup request with an explicit namespace, never one left by
     * an earlier request, sent once the current tooling session is ready. The
     * session applies the dialect policy atomically at dispatch, so a refusal
     * fails the request before anything is sent. A cancelled request answers
     * {@link SetupCancelled} whatever its reply says.
     */
    private CompletionStage<Reply> tooling(Record record, String code) {
        NreplSession.Request request;
        Flight flight;
        synchronized (lock) {
            if (invalidated)
                return CompletableFuture.failedFuture(disconnected());
            // An immediate need-input must find this flight when it asks to cancel by ID.
            request = session.evalNamespaceSetup(new Evaluation(code, "user", null, 1, 0));
            if (request.sessionId() == null)
                return request.result();
            flight = new Flight(record, request);
            inFlight = flight;
            flight.slowNotice = schedule(() -> dispatcher.accept(() -> slow(flight)), slowAfter);
        }
        request.result().whenComplete((reply, failure) -> {
            boolean cancelled;
            synchronized (lock) {
                if (inFlight == flight)
                    inFlight = null;
                cancelTimer(flight.slowNotice);
                cancelTimer(flight.cancelWait);
                cancelled = flight.cancellation != null;
                if (cancelled) {
                    // Once the timer wins, only its replacement path may release the chain turn.
                    if (flight.decided)
                        return;
                    flight.decided = true;
                }
            }
            if (cancelled) {
                failCancelled(record, false);
                flight.outcome.complete(CancelOutcome.STOPPED);
                flight.result.completeExceptionally(new SetupCancelled(record.namespace));
            } else if (failure != null)
                flight.result.completeExceptionally(unwrap(failure));
            else
                flight.result.complete(reply);
        });
        return flight.result;
    }

    private void slow(Flight flight) {
        synchronized (lock) {
            if (inFlight != flight || flight.cancellation != null)
                return;
        }
        notices.accept(flight.record.namespace + ": namespace setup still running after "
                + slowAfter.toSeconds() + "s; keep waiting, or run cljCancelNamespaceSetup");
    }

    /**
     * The interrupted request did not end in time: it may never send
     * {@code done}. Its record is STUCK, its waiters fail, and its chain turn
     * ends without waiting for it; its late reply settles nothing.
     */
    private void giveUp(Flight flight) {
        Record record = flight.record;
        synchronized (lock) {
            if (flight.decided || invalidated)
                return;
            flight.decided = true;
            if (inFlight == flight)
                inFlight = null;
        }
        // Retire before the chain moves on, so the next setup awaits the
        // replacement instead of reaching the stuck session.
        CompletionStage<Void> replaced = session.replaceTooling(flight.request.sessionId());
        failCancelled(record, true);
        flight.result.completeExceptionally(new SetupCancelled(record.namespace));
        replaced.whenComplete((ignored, failure) -> flight.outcome.complete(
                failure == null ? CancelOutcome.RETIRED : CancelOutcome.RECONNECT_NEEDED));
    }

    /** Snapshot and fail the old queue before callbacks can submit a fresh retry. */
    private void failCancelled(Record cancelled, boolean didNotStop) {
        List<Record> pending = new ArrayList<>();
        synchronized (lock) {
            if (invalidated)
                return;
            String namespace = cancelled.namespace;
            evidence.remove(namespace);
            if (didNotStop)
                stuck.add(namespace);
            for (var it = outstanding.iterator(); it.hasNext();) {
                Record record = it.next();
                if (record.namespace.equals(namespace)) {
                    record.state = didNotStop && record == cancelled ? State.STUCK : State.FAILED;
                    record.prior = List.of();
                    it.remove();
                    pending.add(record);
                }
            }
        }
        SetupCancelled failure = new SetupCancelled(cancelled.namespace);
        for (Record record : pending)
            record.future.completeExceptionally(failure);
    }

    /** A shut-down timer only loses the notice or the bounded wait; the reply still settles the request. */
    private ScheduledFuture<?> schedule(Runnable task, Duration delay) {
        try {
            return timer.schedule(task, delay.toNanos(), TimeUnit.NANOSECONDS);
        }
        catch (RejectedExecutionException shutDown) {
            return null;
        }
    }

    private static void cancelTimer(ScheduledFuture<?> timer) {
        if (timer != null)
            timer.cancel(false);
    }

    /**
     * The most specific diagnostic the reply carries: the server's stderr for
     * this request, which names the failing require, then the exception class.
     */
    private static String detail(Reply reply) {
        if (reply.data().get("err") instanceof String err && !err.isBlank()) {
            // Earlier warnings are not the reason the require failed. nREPL
            // normally puts the exception header and explanation at the end.
            int header = Math.max(err.lastIndexOf("Syntax error"), err.lastIndexOf("Execution error"));
            String diagnostic = err.stripTrailing();
            int start = header >= 0 ? header : diagnostic.lastIndexOf('\n') + 1;
            return bounded(diagnostic.substring(start));
        }
        if (reply.exception() != null)
            return bounded(reply.exception());
        return "the server reported an error";
    }

    /** The first two non-blank lines on one line, at most {@link #DETAIL_LIMIT} characters. */
    private static String bounded(String text) {
        StringBuilder detail = new StringBuilder();
        int lines = 0;
        for (String line : text.split("\\R")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty())
                continue;
            if (detail.length() > 0)
                detail.append(' ');
            detail.append(trimmed);
            if (++lines == 2)
                break;
        }
        return detail.length() <= DETAIL_LIMIT ? detail.toString()
                : detail.substring(0, DETAIL_LIMIT - 1) + "\u2026";
    }

    /**
     * Records the outcome: success marks READY, leaves its form as the
     * namespace's evidence and clears STUCK; failure marks FAILED, drops the
     * evidence and fails the waiters. An invalidated or cancelled record stays
     * failed; a late reply cannot revive it. The chain continues either way.
     */
    private CompletionStage<Void> settle(Record record, Throwable failure) {
        boolean ready;
        synchronized (lock) {
            outstanding.remove(record);
            record.prior = List.of();
            ready = failure == null && record.state == State.PENDING && !invalidated;
            if (record.state == State.PENDING) {
                record.state = ready ? State.READY : State.FAILED;
                if (ready) {
                    evidence.put(record.namespace, record.fingerprint);
                    stuck.remove(record.namespace);
                } else {
                    evidence.remove(record.namespace);
                }
            }
        }
        if (ready)
            record.future.complete(null);
        else
            record.future.completeExceptionally(failure != null ? unwrap(failure) : disconnected());
        return CompletableFuture.completedFuture(null);
    }

    private static IOException disconnected() {
        return new IOException("nREPL connection was replaced or closed");
    }

    private static Throwable unwrap(Throwable failure) {
        while (failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null)
            failure = failure.getCause();
        return failure;
    }
}
