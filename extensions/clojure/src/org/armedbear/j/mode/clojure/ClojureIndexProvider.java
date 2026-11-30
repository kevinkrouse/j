/*
 * ClojureIndexProvider.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA 02111-1307, USA.
 */
package org.armedbear.j.mode.clojure;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import org.armedbear.j.Buffer;
import org.armedbear.j.Formatter;

final class ClojureIndexProvider implements Buffer.Follower, AutoCloseable {
    record Snapshot(Buffer buffer, long generation, ClojureCompositeIndex index, ClojureIndexProvider provider) {
        boolean isCurrent() {
            return provider.valid(index.revision());
        }
    }

    record Capture(ClojureSource source, long epoch, ClojureCompositeIndex previous) {}

    private final Buffer buffer;
    private final Formatter formatter;
    private final long generation;
    private volatile boolean closed;
    private volatile long epoch;
    private volatile Snapshot published;
    private volatile ClojureIncrementalReader.Update lastUpdate;
    private final AtomicLong charactersRead = new AtomicLong();

    ClojureIndexProvider(Buffer buffer, Formatter formatter) {
        this.buffer = buffer;
        this.formatter = formatter;
        generation = buffer.getFormatterGeneration();
        buffer.addFollower(this);
    }

    private boolean ownsBuffer() {
        return buffer.getFormatter() == formatter && buffer.getFormatterGeneration() == generation;
    }

    private boolean valid(long revision) {
        return !closed && ownsBuffer() && buffer.getTextRevision() == revision;
    }

    Capture capture() {
        try {
            buffer.lockRead();
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Clojure snapshot capture interrupted");
        }
        try {
            if (closed || !ownsBuffer())
                return null;
            long capturedEpoch = epoch;
            ClojureSource source = new ClojureSource(buffer.getText(), buffer.getTextRevision());
            Snapshot previous = published;
            return !closed && ownsBuffer() && epoch == capturedEpoch
                    ? new Capture(source, capturedEpoch, previous == null ? null : previous.index()) : null;
        }
        finally {
            buffer.unlockRead();
        }
    }

    ClojureIncrementalReader.Update build(Capture capture) {
        ClojureIncrementalReader.Update update = ClojureIncrementalReader.update(capture.source(), capture.previous(),
                () -> closed || epoch != capture.epoch() || !ownsBuffer());
        charactersRead.addAndGet(update.charactersRead());
        return update;
    }

    long charactersRead() {
        return charactersRead.get();
    }

    Snapshot publish(Capture capture, ClojureIncrementalReader.Update update) {
        try {
            buffer.lockRead();
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        try {
            synchronized (this) {
                if (closed || epoch != capture.epoch() || buffer.getTextRevision() != capture.source().revision())
                    return null;
                return buffer.publishForFormatter(formatter, generation, () -> {
                    Snapshot result = new Snapshot(buffer, generation, update.index(), this);
                    lastUpdate = update;
                    published = result;
                    return result;
                });
            }
        }
        finally {
            buffer.unlockRead();
        }
    }

    Snapshot currentSnapshot() {
        Snapshot snapshot = published;
        return snapshot != null && snapshot.isCurrent() ? snapshot : null;
    }

    Snapshot index() {
        Snapshot current = currentSnapshot();
        if (current != null)
            return current;
        try {
            Capture capture = capture();
            return capture == null ? null : publish(capture, build(capture));
        }
        catch (CancellationException e) {
            return null;
        }
    }

    ClojureIncrementalReader.Update lastUpdate() {
        return lastUpdate;
    }

    boolean isClosed() {
        return closed;
    }

    @Override
    public synchronized void textChanged() {
        ++epoch;
        // Retain the old immutable chunks as the next read's restart/convergence base.
    }

    @Override
    public synchronized void reloaded() {
        ++epoch;
        published = null;
        lastUpdate = null;
    }

    @Override
    public void vcsChecked() {}

    @Override
    public void close() {
        synchronized (this) {
            if (closed)
                return;
            closed = true;
            ++epoch;
            published = null;
            lastUpdate = null;
        }
        buffer.removeFollower(this);
    }
}
