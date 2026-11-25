/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

public class BoundedCoalescerTest {
    private final List<Runnable> scheduled = new ArrayList<>();
    private final List<Long> dropped = new ArrayList<>();
    private final List<List<String>> batches = new ArrayList<>();
    private final BoundedCoalescer.Sink<String> sink = (lost, batch) -> {
        dropped.add(lost);
        batches.add(batch);
    };

    private BoundedCoalescer<String> coalescer(int cap) {
        // A generous size cap so these tests exercise the item-count bound.
        return coalescer(cap, Long.MAX_VALUE);
    }

    /** Items starting with "!" stand for control events: never droppable. */
    private BoundedCoalescer<String> coalescer(int cap, long sizeCap) {
        return new BoundedCoalescer<>(scheduled::add, cap, sizeCap, String::length,
                s -> !s.startsWith("!"), sink);
    }

    @Test
    void aBurstSchedulesExactlyOneDrain() {
        BoundedCoalescer<String> c = coalescer(100);
        for (int i = 0; i < 50; ++i)
            c.accept("m" + i);
        assertEquals(1, scheduled.size(), "a burst must not post one task per item");
        scheduled.get(0).run();
        assertEquals(1, batches.size());
        assertEquals(50, batches.get(0).size());
        assertEquals(0L, dropped.get(0));
    }

    @Test
    void overflowDropsOldestAndReportsTheCount() {
        BoundedCoalescer<String> c = coalescer(3);
        for (int i = 0; i < 7; ++i)
            c.accept("m" + i);
        assertEquals(1, scheduled.size());
        scheduled.get(0).run();
        assertEquals(List.of("m4", "m5", "m6"), batches.get(0));
        assertEquals(4L, dropped.get(0));
    }

    @Test
    void undroppableItemsSurviveOverflowInOrder() {
        BoundedCoalescer<String> c = coalescer(2);
        c.accept("!done");
        for (int i = 0; i < 5; ++i)
            c.accept("m" + i);
        scheduled.get(0).run();
        assertEquals(List.of("!done", "m4"), batches.get(0), "the control item is kept; the oldest output goes");
        assertEquals(4L, dropped.get(0));
    }

    @Test
    void aQueueOfOnlyUndroppableItemsGrowsRatherThanLoseOne() {
        BoundedCoalescer<String> c = coalescer(2);
        for (int i = 0; i < 4; ++i)
            c.accept("!c" + i);
        scheduled.get(0).run();
        assertEquals(List.of("!c0", "!c1", "!c2", "!c3"), batches.get(0));
        assertEquals(0L, dropped.get(0));
    }

    @Test
    void nullItemsAreIgnored() {
        coalescer(5).accept(null);
        assertTrue(scheduled.isEmpty(), "nothing should be scheduled for a null item");
    }

    @Test
    void aDrainResetsSoTheNextBurstSchedulesAgain() {
        BoundedCoalescer<String> c = coalescer(10);
        c.accept("first");
        scheduled.get(0).run();
        c.accept("second");
        assertEquals(2, scheduled.size());
        scheduled.get(1).run();
        assertEquals(List.of(List.of("first"), List.of("second")), batches);
    }

    @Test
    void concurrentAcceptsKeepTotalDeliveredPlusDroppedConservation() throws Exception {
        BoundedCoalescer<String> c = coalescer(64);
        int threads = 8;
        int perThread = 500;
        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; ++t) {
            int id = t;
            Thread worker = new Thread(() -> {
                for (int i = 0; i < perThread; ++i)
                    c.accept(id + ":" + i);
            });
            workers.add(worker);
            worker.start();
        }
        for (Thread worker : workers)
            worker.join();
        while (!scheduled.isEmpty())
            scheduled.remove(0).run();
        long delivered = batches.stream().mapToLong(List::size).sum();
        long lost = dropped.stream().mapToLong(Long::longValue).sum();
        assertEquals((long) threads * perThread, delivered + lost, "no item is lost or duplicated");
    }

    @Test
    void aSizeCapDropsOldestItemsRegardlessOfCount() {
        // The count cap is high; the size cap bites. Each item is 100 long, so
        // only 3 fit under a 300 cap.
        BoundedCoalescer<String> c = coalescer(1000, 300);
        for (int i = 0; i < 10; ++i)
            c.accept("x".repeat(100));
        scheduled.get(0).run();
        assertEquals(3, batches.get(0).size(), "the size cap bounds the batch");
        assertEquals(7L, dropped.get(0));
    }

    @Test
    void aSingleOversizedItemIsStillDelivered() {
        BoundedCoalescer<String> c = coalescer(1000, 100);
        c.accept("y".repeat(500));
        scheduled.get(0).run();
        assertEquals(1, batches.get(0).size(), "the oversized item is delivered");
        assertEquals(0L, dropped.get(0));
    }

    @Test
    void nonPositiveCapIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> coalescer(0));
        assertThrows(IllegalArgumentException.class, () -> coalescer(-1));
        assertThrows(IllegalArgumentException.class, () -> coalescer(10, 0));
    }
}
