/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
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
import java.util.function.Consumer;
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
 * handshake fails its waiters. Before reusing READY evidence it rechecks on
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
 * submission's eval, even one still waiting in the dispatch queue. An ensure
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
 * <p>{@link #invalidate} on disconnect or replacement fails every pending
 * waiter with a connection error. The instance belongs to one
 * {@link NreplSession}, so a late reply from a dead connection settles only
 * its own records, never a newer generation's.
 */
final class NamespaceSetup {
    private enum State { READY, FAILED, PENDING }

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
        final String fingerprint;
        final boolean initializer;
        // The evals reserved for this namespace before this record's ensure;
        // dropped once the initializer starts or the record settles.
        List<CompletionStage<?>> prior;
        final CompletableFuture<Void> future = new CompletableFuture<>();
        State state = State.PENDING;

        Record(String fingerprint, boolean initializer, List<CompletionStage<?>> prior) {
            this.fingerprint = fingerprint;
            this.initializer = initializer;
            this.prior = prior;
        }
    }

    private static final int DETAIL_LIMIT = 240;

    private final NreplSession session;
    private final Consumer<Runnable> dispatcher;
    private final Object lock = new Object();
    private final Map<String, Record> records = new HashMap<>();
    // Every record not yet settled, including ones a newer fingerprint superseded.
    private final Set<Record> outstanding = new HashSet<>();
    // Evals reserved per namespace that have not finished yet, in reservation order.
    private final Map<String, Set<CompletionStage<?>>> reservations = new HashMap<>();
    // The single chain every tooling setup request runs on, one after another.
    private CompletionStage<Void> setups = CompletableFuture.completedFuture(null);
    // The ordered source queue: an item's turn ends once it was dispatched or failed.
    private CompletionStage<Void> submissions = CompletableFuture.completedFuture(null);
    private boolean invalidated;

    /**
     * {@code dispatcher} runs each queued item's dispatch or failure, in
     * order; the editor passes its EDT scheduler.
     */
    NamespaceSetup(NreplSession session, Consumer<Runnable> dispatcher) {
        this.session = Objects.requireNonNull(session);
        this.dispatcher = Objects.requireNonNull(dispatcher);
    }

    NreplSession session() { return session; }

    /**
     * Ensures {@code namespace} is initialized by {@code nsForm} on this
     * generation. The stage completes once it is ready and fails when setup
     * fails, the dialect policy refuses it, the handshake fails, or the
     * connection is gone. {@code explicit} reruns the initializer even over
     * READY evidence and never shares a pending existence-only probe. Any
     * initializer this runs waits for the evals reserved before this call.
     * Safe to call while the session is still CONNECTING.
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

    private CompletionStage<Void> ensure(String namespace, String nsForm, boolean explicit,
            CompletionStage<?> evalFinished) {
        Objects.requireNonNull(namespace);
        Objects.requireNonNull(nsForm);
        Record record;
        CompletionStage<Void> shared = null;
        boolean check = false;
        CompletableFuture<Void> slot = null;
        CompletionStage<Void> previous = null;
        synchronized (lock) {
            if (invalidated)
                return CompletableFuture.failedFuture(disconnected());
            Record existing = records.get(namespace);
            boolean same = existing != null && existing.fingerprint.equals(nsForm);
            // An explicit rerun may share a pending initializer, never a
            // pending existence-only probe: the probe would settle it without
            // ever running the ns form.
            if (same && existing.state == State.PENDING && (existing.initializer || !explicit)) {
                record = existing;
                shared = existing.future;
            } else {
                check = same && existing.state == State.READY && !explicit;
                Set<CompletionStage<?>> reserved = reservations.get(namespace);
                record = new Record(nsForm, !check, reserved == null ? List.of() : List.copyOf(reserved));
                records.put(namespace, record);
                outstanding.add(record);
                // The record takes its place on the chain under the same lock
                // as its insertion, so concurrent ensures cannot reorder.
                slot = new CompletableFuture<>();
                previous = setups;
                setups = slot;
            }
            // Reserved after the snapshot: an ensure never waits for itself.
            if (evalFinished != null)
                reservations.computeIfAbsent(namespace, ignored -> new LinkedHashSet<>()).add(evalFinished);
        }
        if (evalFinished != null)
            evalFinished.whenComplete((ignored, failure) -> release(namespace, evalFinished));
        if (shared != null)
            return shared;
        boolean probe = check;
        CompletableFuture<Void> turnEnded = slot;
        // The setup itself starts outside the lock.
        previous.whenComplete((ignored, earlier) -> {
            CompletionStage<Void> turn;
            try {
                turn = setUp(record, namespace, probe);
            }
            catch (RuntimeException unexpected) {
                turn = settle(record, unexpected);
            }
            turn.whenComplete((value, failure) -> turnEnded.complete(null));
        });
        return record.future;
    }

    /**
     * Queues a source submission. {@code prerequisite} has already started;
     * once it succeeds with {@code ready} and every earlier item has had its
     * turn, {@code dispatch} accepts it, else {@code failed} gets the
     * prerequisite's failure. Either runs through the dispatcher, in
     * submission order.
     */
    <T> void submit(CompletionStage<T> prerequisite, Consumer<? super T> dispatch, Consumer<Throwable> failed) {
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
    }

    /** Fails every pending setup waiter and refuses later setup. */
    void invalidate() {
        List<Record> pending = new ArrayList<>();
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
        }
        IOException reason = disconnected();
        for (Record record : pending)
            record.future.completeExceptionally(reason);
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

    /**
     * One setup on the chain: wait for the handshake, then recheck existence
     * when reusing evidence, else (or when it is missing) run the exact
     * {@code ns} form once the evals reserved before it finished. The check
     * and its fallback bootstrap share one turn, so no other setup
     * interleaves.
     */
    private CompletionStage<Void> setUp(Record record, String namespace, boolean check) {
        return session.ready().handle((ready, failure) -> {
            if (failure != null)
                return settle(record, unwrap(failure));
            synchronized (lock) {
                if (invalidated)
                    return settle(record, disconnected());
            }
            return check ? recheck(record, namespace) : initialize(record);
        }).thenCompose(stage -> stage);
    }

    /**
     * Reuses READY evidence only on a successful existence answer: true keeps
     * it, false drops it and runs the initializer. A failed, interrupted or
     * anomalous check fails the setup: an answer the server never gave counts
     * neither as missing nor as present.
     */
    private CompletionStage<Void> recheck(Record record, String namespace) {
        String code = "(clojure.core/some? (clojure.core/find-ns (quote " + namespace + ")))";
        return tooling(code).handle((reply, failure) -> {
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
        return tooling(record.fingerprint).handle((reply, failure) -> {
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
     * an earlier request. The session applies the dialect policy atomically
     * at dispatch, so a refusal fails the request before anything is sent.
     */
    private CompletionStage<Reply> tooling(String code) {
        return session.evalNamespaceSetup(new Evaluation(code, "user", null, 1, 0)).result();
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
     * Records the outcome: success marks READY, failure marks FAILED and fails
     * the waiters. An invalidated record stays failed; a late reply cannot
     * revive it. The chain continues either way.
     */
    private CompletionStage<Void> settle(Record record, Throwable failure) {
        boolean ready;
        synchronized (lock) {
            outstanding.remove(record);
            record.prior = List.of();
            ready = failure == null && record.state == State.PENDING && !invalidated;
            if (record.state == State.PENDING)
                record.state = ready ? State.READY : State.FAILED;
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
