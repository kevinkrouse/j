/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

public class ConsoleCoalescerTest {
    private final List<Runnable> scheduled = new ArrayList<>();
    private final List<Long> dropped = new ArrayList<>();
    private final List<List<String>> batches = new ArrayList<>();
    private final ConsoleCoalescer.Sink sink = (lost, batch) -> {
        dropped.add(lost);
        batches.add(batch);
    };

    private ConsoleCoalescer coalescer(int cap) {
        // A generous character cap so these tests exercise the chunk-count bound.
        return new ConsoleCoalescer(scheduled::add, cap, Long.MAX_VALUE, sink);
    }

    private ConsoleCoalescer coalescer(int cap, long charCap) {
        return new ConsoleCoalescer(scheduled::add, cap, charCap, sink);
    }

    @Test
    void aBurstSchedulesExactlyOneDrain() {
        ConsoleCoalescer c = coalescer(100);
        for (int i = 0; i < 50; ++i)
            c.append("m" + i);
        assertEquals(1, scheduled.size(), "a burst must not post one task per message");
        scheduled.get(0).run();
        assertEquals(1, batches.size());
        assertEquals(50, batches.get(0).size());
        assertEquals(0L, dropped.get(0));
    }

    @Test
    void overflowDropsOldestAndReportsTheCount() {
        ConsoleCoalescer c = coalescer(3);
        for (int i = 0; i < 7; ++i)
            c.append("m" + i);
        assertEquals(1, scheduled.size());
        scheduled.get(0).run();
        assertEquals(List.of("m4", "m5", "m6"), batches.get(0));
        assertEquals(4L, dropped.get(0));
    }

    @Test
    void emptyAndNullAppendsAreIgnored() {
        ConsoleCoalescer c = coalescer(5);
        c.append(null);
        c.append("");
        assertTrue(scheduled.isEmpty(), "nothing should be scheduled for empty input");
    }

    @Test
    void aDrainResetsSoTheNextBurstSchedulesAgain() {
        ConsoleCoalescer c = coalescer(10);
        c.append("first");
        scheduled.get(0).run();
        c.append("second");
        assertEquals(2, scheduled.size());
        scheduled.get(1).run();
        assertEquals(List.of(List.of("first"), List.of("second")), batches);
    }

    @Test
    void dropsAreReportedAlongsideTheSurvivingBatch() {
        ConsoleCoalescer c = coalescer(1);
        c.append("a");
        c.append("b"); // evicts "a"
        scheduled.get(0).run();
        assertEquals(List.of("b"), batches.get(0));
        assertEquals(1L, dropped.get(0), "the evicted chunk is reported as dropped");
    }

    @Test
    void concurrentAppendsKeepTotalDeliveredPlusDroppedConservation() throws Exception {
        ConsoleCoalescer c = coalescer(64);
        int threads = 8;
        int perThread = 500;
        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; ++t) {
            int id = t;
            Thread worker = new Thread(() -> {
                for (int i = 0; i < perThread; ++i)
                    c.append(id + ":" + i);
            });
            workers.add(worker);
            worker.start();
        }
        for (Thread worker : workers)
            worker.join();
        // Drain whatever remains.
        while (!scheduled.isEmpty())
            scheduled.remove(0).run();
        long delivered = batches.stream().mapToLong(List::size).sum();
        long lost = dropped.stream().mapToLong(Long::longValue).sum();
        assertEquals((long) threads * perThread, delivered + lost, "no chunk is lost or duplicated");
    }

    @Test
    void aCharacterCapDropsOldestChunksRegardlessOfCount() {
        // Chunk-count cap is high; the character cap is what bites. Each chunk is
        // 100 chars, so only ~3 fit under a 300-char cap.
        ConsoleCoalescer c = coalescer(1000, 300);
        for (int i = 0; i < 10; ++i)
            c.append("x".repeat(100));
        scheduled.get(0).run();
        long delivered = batches.get(0).size();
        long lost = dropped.get(0);
        assertEquals(10L, delivered + lost, "every chunk is delivered or dropped");
        assertTrue(delivered <= 3, "the character cap bounds the batch: " + delivered);
        assertTrue(lost >= 7, "the overflow is dropped: " + lost);
    }

    @Test
    void aSingleOversizedChunkIsStillDelivered() {
        // One chunk larger than the cap must not be dropped into oblivion.
        ConsoleCoalescer c = coalescer(1000, 100);
        c.append("y".repeat(500));
        scheduled.get(0).run();
        assertEquals(1, batches.get(0).size(), "the oversized chunk is delivered");
        assertEquals(0L, dropped.get(0));
    }

    @Test
    void nonPositiveCapIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> coalescer(0));
        assertThrows(IllegalArgumentException.class, () -> coalescer(-1));
        assertThrows(IllegalArgumentException.class, () -> coalescer(10, 0));
    }
}
