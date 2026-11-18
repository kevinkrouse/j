/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.undo.AbstractUndoableEdit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
public class BufferTextCacheTest {
    @Test
    public void invalidationDuringTextConstructionCannotCacheTheOldSnapshot() throws Exception {
        EditorHarness h = EditorHarness.create("old");
        try {
            Buffer buffer = h.buffer();
            Line original = buffer.getFirstLine();
            CountDownLatch readOldText = new CountDownLatch(1);
            CountDownLatch edited = new CountDownLatch(1);
            AtomicBoolean firstRead = new AtomicBoolean(true);
            Line paused = (Line) Proxy.newProxyInstance(
                Line.class.getClassLoader(),
                new Class<?>[] { Line.class },
                (proxy, method, args) -> {
                    if (method.getName().equals("getText")) {
                        String snapshot = original.getText();
                        if (firstRead.compareAndSet(true, false)) {
                            readOldText.countDown();
                            assertTrue(edited.await(5, TimeUnit.SECONDS));
                        }
                        return snapshot;
                    }
                    return method.invoke(original, args);
                });
            buffer.withWriteLock(() -> buffer.setFirstLine(paused));
            // Undo, like other text notifications, need not acquire the Buffer
            // monitor to invalidate. Keep the reader there until undo finishes.
            buffer.addEdit(new AbstractUndoableEdit() {
                @Override
                public void undo() {
                    super.undo();
                    original.setText("new");
                }
            });
            CompletableFuture<String> reading = CompletableFuture.supplyAsync(buffer::getText);
            assertTrue(readOldText.await(5, TimeUnit.SECONDS));
            CompletableFuture<Void> writing = CompletableFuture.runAsync(() -> buffer.withWriteLock(buffer::undo));
            try {
                writing.get(5, TimeUnit.SECONDS);
            }
            finally {
                edited.countDown();
            }
            assertEquals("old", reading.get(5, TimeUnit.SECONDS), "in-flight reads can return their old snapshot");
            assertEquals("new", buffer.getText(), "the old read must not repopulate the cache after invalidation");
            assertEquals("new", buffer.getText());
        }
        finally {
            h.close();
        }
    }
}
