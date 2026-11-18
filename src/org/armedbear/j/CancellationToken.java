/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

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
}
