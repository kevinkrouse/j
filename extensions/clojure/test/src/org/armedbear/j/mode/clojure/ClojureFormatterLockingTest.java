/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.armedbear.j.Buffer;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Line;
import org.junit.jupiter.api.Test;

public class ClojureFormatterLockingTest {
    @Test
    public void refreshWaitingForATextWriterCannotBlockThatWritersParse() throws Exception {
        EditorHarness h = EditorHarness.create("(defn f\n  \"first\n  (hidden ; not comment)\n  last\"\n  [] nil)")
                .mode(ClojureMode.create(90001));
        CountDownLatch writerOwnsText = new CountDownLatch(1);
        CountDownLatch parseWhileWriting = new CountDownLatch(1);
        CompletableFuture<Void> written = new CompletableFuture<>();
        CompletableFuture<Void> refreshed = new CompletableFuture<>();
        try {
            Buffer buffer = h.buffer();
            ClojureFormatter formatter = (ClojureFormatter) buffer.getFormatter();
            Field field = Buffer.class.getDeclaredField("rwlock");
            field.setAccessible(true);
            ReentrantReadWriteLock textLock = (ReentrantReadWriteLock) field.get(buffer);
            Thread writer = new Thread(() -> {
                try {
                    buffer.lockWrite();
                    try {
                        writerOwnsText.countDown();
                        parseWhileWriting.await();
                        formatter.parseBuffer();
                    }
                    finally {
                        buffer.unlockWrite();
                    }
                    written.complete(null);
                }
                catch (Throwable failure) {
                    written.completeExceptionally(failure);
                }
            }, "clojure-writing-parser");
            Thread reader = new Thread(() -> {
                try {
                    formatter.parseBuffer();
                    refreshed.complete(null);
                }
                catch (Throwable failure) {
                    refreshed.completeExceptionally(failure);
                }
            }, "clojure-refresh-parser");
            writer.setDaemon(true);
            reader.setDaemon(true);
            writer.start();
            assertTrue(writerOwnsText.await(5, TimeUnit.SECONDS), "writer did not acquire text");
            reader.start();
            // Observe the real lock queue, not a guessed delay between the two parses.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!textLock.hasQueuedThread(reader) && System.nanoTime() < deadline)
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            assertTrue(textLock.hasQueuedThread(reader), "refresh did not wait for the text writer");
            parseWhileWriting.countDown();
            written.get(5, TimeUnit.SECONDS);
            refreshed.get(5, TimeUnit.SECONDS);

            Line literal = buffer.getLine(2);
            assertEquals(LexicalContext.STRING,
                    formatter.lexicalContextAt(literal, literal.length()).orElseThrow());
            assertEquals('X', buffer.getMode().getSyntaxIterator(null)
                    .hideSyntacticWhitespace(literal)[literal.getText().indexOf('(')]);
            assertFalse(buffer.needsParsing(), "both parses must leave usable metadata");
        }
        finally {
            parseWhileWriting.countDown();
            h.close();
        }
    }
}
