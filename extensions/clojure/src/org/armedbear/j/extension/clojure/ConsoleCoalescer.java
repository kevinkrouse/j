/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Coalesces high-volume appends into one scheduled drain so a burst cannot post a
 * task per message or monopolize the target thread. The scheduler is injected so
 * the delivery policy is testable without a real event dispatch thread.
 */
public final class ConsoleCoalescer {
    /** Receives the whole drained batch at once, with the count dropped since the last drain. */
    public interface Sink {
        void deliver(long droppedChunks, List<String> batch);
    }

    private final Consumer<Runnable> scheduler;
    private final int maxPending;
    private final Sink sink;
    private final ArrayDeque<String> pending = new ArrayDeque<>();
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private long dropped;

    public ConsoleCoalescer(Consumer<Runnable> scheduler, int maxPending, Sink sink) {
        this.scheduler = Objects.requireNonNull(scheduler);
        this.sink = Objects.requireNonNull(sink);
        if (maxPending < 1)
            throw new IllegalArgumentException("Pending cap must be positive");
        this.maxPending = maxPending;
    }

    /** Thread-safe: buffers a chunk and schedules at most one drain. */
    public void append(String chunk) {
        if (chunk == null || chunk.isEmpty())
            return;
        boolean shouldSchedule;
        synchronized (this) {
            while (pending.size() >= maxPending) {
                pending.poll();
                ++dropped;
            }
            pending.add(chunk);
            shouldSchedule = scheduled.compareAndSet(false, true);
        }
        if (shouldSchedule)
            scheduler.accept(this::drain);
    }

    private void drain() {
        List<String> batch;
        long lost;
        synchronized (this) {
            batch = new ArrayList<>(pending);
            pending.clear();
            lost = dropped;
            dropped = 0;
            scheduled.set(false);
        }
        if (!batch.isEmpty() || lost > 0)
            sink.deliver(lost, batch);
    }
}
