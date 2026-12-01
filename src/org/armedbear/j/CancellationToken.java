/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/** A provider can observe cancellation or subscribe to release a pending request. */
public interface CancellationToken {
    boolean isCancelled();

    /** Runs promptly on the cancelling thread, which may be the EDT; close to unsubscribe. */
    AutoCloseable onCancel(Runnable action);

    default void throwIfCancelled() {
        if (isCancelled())
            throw new CancellationException();
    }

    /** Cancellation callbacks run outside the token lock, including late subscriptions. */
    final class Source implements CancellationToken {
        private boolean cancelled;
        private final List<Runnable> callbacks = new ArrayList<>();

        @Override
        public synchronized boolean isCancelled() {
            return cancelled;
        }

        @Override
        public AutoCloseable onCancel(Runnable callback) {
            synchronized (this) {
                if (!cancelled) {
                    callbacks.add(callback);
                    return () -> {
                        synchronized (this) {
                            callbacks.remove(callback);
                        }
                    };
                }
            }
            callback.run();
            return () -> {};
        }

        public void cancel() {
            final List<Runnable> pending;
            synchronized (this) {
                if (cancelled)
                    return;
                cancelled = true;
                pending = List.copyOf(callbacks);
                callbacks.clear();
            }
            for (Runnable callback : pending) {
                try {
                    callback.run();
                }
                catch (RuntimeException e) {
                    Log.error(e);
                }
            }
        }
    }
}
