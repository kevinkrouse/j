/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

public class NreplJournalTest {
    @Test
    void traceSwitchDoesNotHideOutputOrDiagnostics() {
        NreplJournal journal = new NreplJournal();
        journal.trace("connection", true, Map.of("op", "eval"));
        journal.output("connection", null, null, "orphan output", false);
        journal.output("connection", "tool", "id", "stderr", true);
        journal.diagnostic("connection", "disconnected");
        journal.setTracing(true);
        journal.trace("connection", false, Map.of("status", List.of("done")));
        journal.setTracing(false);
        journal.trace("connection", true, Map.of("op", "close"));
        NreplJournal.Batch batch = journal.readAfter(0, 20);
        assertEquals(List.of(NreplJournal.Kind.OUT, NreplJournal.Kind.ERR,
                NreplJournal.Kind.DIAGNOSTIC, NreplJournal.Kind.TRACE),
                batch.entries().stream().map(NreplJournal.Entry::kind).toList());
        assertTrue(batch.entries().getFirst().text().contains("session=? id=? orphan output"));
        assertTrue(batch.entries().getLast().text().contains("done"));
        assertEquals(0, batch.dropped());
        assertThrows(UnsupportedOperationException.class, batch.entries()::clear);
    }

    @Test
    void partialBatchesResumeWithoutSkippingRetainedEntriesOrRepeatingDropMarkers() {
        NreplJournal journal = new NreplJournal(new NreplJournal.Limits(1000, 3, 100));
        for (int i = 1; i <= 5; ++i)
            journal.diagnostic("c", "message" + i);
        NreplJournal.Batch first = journal.readAfter(0, 2);
        assertEquals(List.of(3L, 4L), first.entries().stream().map(NreplJournal.Entry::sequence).toList());
        assertEquals(2, first.dropped());
        assertEquals(4, first.latestSequence());
        assertTrue(first.hasMore());
        NreplJournal.Batch second = journal.readAfter(first.latestSequence(), 2);
        assertEquals(List.of(5L), second.entries().stream().map(NreplJournal.Entry::sequence).toList());
        assertEquals(0, second.dropped());
        assertEquals(5, second.latestSequence());
        assertFalse(second.hasMore());
        NreplJournal.Batch empty = journal.readAfter(second.latestSequence(), 2);
        assertEquals(List.of(), empty.entries());
        assertEquals(0, empty.dropped());
        assertEquals(5, empty.latestSequence());
    }

    @Test
    void byteBudgetEvictsOldestEntriesAtTheExactBoundary() {
        NreplJournal journal = new NreplJournal(new NreplJournal.Limits(6, 10, 6));
        journal.diagnostic("c", "a");
        journal.diagnostic("c", "b");
        assertEquals(6, journal.retainedBytes());
        journal.diagnostic("c", "c");
        NreplJournal.Batch batch = journal.readAfter(0, 10);
        assertEquals(List.of("c b", "c c"), batch.entries().stream().map(NreplJournal.Entry::text).toList());
        assertEquals(1, batch.dropped());
        assertEquals(6, journal.retainedBytes());
    }

    @Test
    void utf8SnippetsDoNotSplitSupplementaryCharactersOrRetainOversizedMetadata() {
        NreplJournal journal = new NreplJournal(new NreplJournal.Limits(100, 10, 9));
        journal.diagnostic("c", "é中😀");
        NreplJournal.Entry entry = journal.readAfter(0, 10).entries().getFirst();
        assertEquals("c é中", entry.text());
        assertTrue(entry.truncated());
        String huge = "é😀".repeat(1_000_000);
        journal.output(huge, huge, huge, huge, false);
        journal.setTracing(true);
        journal.trace(huge, false, Map.of(huge, List.of(huge)));
        for (NreplJournal.Entry retained : journal.readAfter(0, 10).entries()) {
            assertTrue(retained.text().getBytes(StandardCharsets.UTF_8).length <= 9);
            assertTrue(retained.truncated());
            assertFalse(Character.isHighSurrogate(retained.text().charAt(retained.text().length() - 1)));
        }
        assertTrue(journal.retainedBytes() <= 100);
    }

    @Test
    void shrinkingLimitsReportsInteriorAndTrailingLossWithoutRepeatingIt() {
        NreplJournal journal = new NreplJournal(new NreplJournal.Limits(1000, 10, 200));
        journal.diagnostic("c", "a");
        journal.diagnostic("c", "x".repeat(100));
        journal.diagnostic("c", "b");
        journal.diagnostic("c", "y".repeat(80));
        journal.setLimits(new NreplJournal.Limits(50, 10, 10));
        NreplJournal.Batch first = journal.readAfter(0, 1);
        assertEquals(List.of("c a"), first.entries().stream().map(NreplJournal.Entry::text).toList());
        assertEquals(0, first.dropped());
        assertTrue(first.hasMore());
        NreplJournal.Batch second = journal.readAfter(first.latestSequence(), 10);
        assertEquals(List.of("c b"), second.entries().stream().map(NreplJournal.Entry::text).toList());
        assertEquals(2, second.dropped());
        assertEquals(4, second.latestSequence());
        assertFalse(second.hasMore());
        assertEquals(0, journal.readAfter(second.latestSequence(), 10).dropped());
        assertEquals(6, journal.retainedBytes());
    }

    @Test
    void aHiddenConsumerStaysBoundedAcrossAMillionOutputMessagesWithTracingOnOrOff() {
        Map<String, Object> message = Map.of("out", "hello", "session", "user", "id", "request");
        for (boolean tracing : new boolean[] {false, true}) {
            NreplJournal journal = new NreplJournal(new NreplJournal.Limits(4096, 17, 128));
            journal.setTracing(tracing);
            for (int i = 0; i < 1_000_000; ++i) {
                journal.trace("c", false, message);
                journal.output("c", "user", "request", "hello", false);
            }
            NreplJournal.Batch batch = journal.readAfter(0, 100);
            long total = tracing ? 2_000_000 : 1_000_000;
            assertEquals(total, batch.latestSequence());
            assertEquals(total - batch.entries().size(), batch.dropped());
            assertFalse(batch.hasMore());
            assertEquals(17, journal.size());
            assertTrue(journal.retainedBytes() <= 4096);
            assertEquals(NreplJournal.Kind.OUT, batch.entries().getLast().kind());
            assertEquals(tracing, batch.entries().stream().anyMatch(e -> e.kind() == NreplJournal.Kind.TRACE));
        }
    }

    @Test
    void concurrentAppendAndBatchReadsAccountForEveryEntryOrDroppedGap() throws Exception {
        NreplJournal journal = new NreplJournal(new NreplJournal.Limits(200, 20, 100));
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> writer = workers.submit(() -> {
                start.await();
                for (int i = 0; i < 5000; ++i)
                    journal.diagnostic("c", "entry" + i);
                return null;
            });
            Future<List<Long>> reader = workers.submit(() -> {
                start.await();
                long cursor = 0, observed = 0, dropped = 0;
                while (cursor < 5000 && !Thread.currentThread().isInterrupted()) {
                    NreplJournal.Batch batch = journal.readAfter(cursor, 7);
                    assertEquals(batch.latestSequence() - cursor, batch.entries().size() + batch.dropped());
                    for (NreplJournal.Entry entry : batch.entries()) {
                        assertTrue(entry.sequence() > cursor);
                        cursor = entry.sequence();
                    }
                    cursor = batch.latestSequence();
                    observed += batch.entries().size();
                    dropped += batch.dropped();
                }
                return List.of(cursor, observed + dropped);
            });
            start.countDown();
            writer.get(10, TimeUnit.SECONDS);
            assertEquals(List.of(5000L, 5000L), reader.get(10, TimeUnit.SECONDS));
            assertTrue(journal.retainedBytes() <= 200);
        }
        finally { workers.shutdownNow(); }
    }

    @Test
    void unknownTraceObjectsAreNotExpandedThroughUnboundedToString() {
        NreplJournal journal = new NreplJournal(new NreplJournal.Limits(1000, 10, 100));
        journal.setTracing(true);
        Object unsafe = new Object() {
            @Override
            public String toString() { throw new AssertionError("Must not call arbitrary toString"); }
        };
        journal.trace("c", false, Map.of("unknown", unsafe));
        assertTrue(journal.readAfter(0, 10).entries().getFirst().text().contains("<unsupported>"));
    }
}
