/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;

/**
 * Coalesces high-volume items from protocol threads into one scheduled drain, so
 * a burst cannot post a task per item or grow the queue without limit while the
 * target thread lags. The pending queue is bounded by item count and by total
 * size; overflow evicts the oldest droppable item, so the surviving stream stays
 * in order. Items that are not droppable (a REPL's DONE, whose loss would leave
 * it "evaluating" forever) are never evicted, and the incoming item is always
 * admitted. The scheduler is injected so the policy is testable without an EDT.
 */
public final class BoundedCoalescer<T> {
    /** Receives the whole drained batch in order, with the count dropped since the last drain. */
    public interface Sink<T> {
        void deliver(long dropped, List<T> batch);
    }

    private final Consumer<Runnable> scheduler;
    private final int maxPending;
    private final long maxPendingSize;
    private final ToLongFunction<T> size;
    private final Predicate<T> droppable;
    private final Sink<T> sink;
    private final ArrayDeque<T> pending = new ArrayDeque<>();
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private long dropped;
    private long pendingSize;

    public BoundedCoalescer(Consumer<Runnable> scheduler, int maxPending, long maxPendingSize,
            ToLongFunction<T> size, Predicate<T> droppable, Sink<T> sink) {
        if (maxPending < 1)
            throw new IllegalArgumentException("Pending cap must be positive");
        if (maxPendingSize < 1)
            throw new IllegalArgumentException("Pending size cap must be positive");
        this.scheduler = Objects.requireNonNull(scheduler);
        this.maxPending = maxPending;
        this.maxPendingSize = maxPendingSize;
        this.size = Objects.requireNonNull(size);
        this.droppable = Objects.requireNonNull(droppable);
        this.sink = Objects.requireNonNull(sink);
    }

    /** Thread-safe: buffers an item and schedules at most one drain. */
    public void accept(T item) {
        if (item == null)
            return;
        long itemSize = size.applyAsLong(item);
        boolean shouldSchedule;
        synchronized (this) {
            while (pending.size() >= maxPending || pendingSize + itemSize > maxPendingSize) {
                T evicted = evictOldestDroppable();
                if (evicted == null)
                    break; // Only undroppable items queued: grow past the cap rather than lose one.
                pendingSize -= size.applyAsLong(evicted);
                ++dropped;
            }
            pending.add(item);
            pendingSize += itemSize;
            shouldSchedule = scheduled.compareAndSet(false, true);
        }
        if (shouldSchedule)
            scheduler.accept(this::drain);
    }

    private T evictOldestDroppable() {
        for (Iterator<T> it = pending.iterator(); it.hasNext();) {
            T item = it.next();
            if (droppable.test(item)) {
                it.remove();
                return item;
            }
        }
        return null;
    }

    private void drain() {
        List<T> batch;
        long lost;
        synchronized (this) {
            batch = new ArrayList<>(pending);
            pending.clear();
            pendingSize = 0;
            lost = dropped;
            dropped = 0;
            scheduled.set(false);
        }
        if (!batch.isEmpty() || lost > 0)
            sink.deliver(lost, batch);
    }
}
