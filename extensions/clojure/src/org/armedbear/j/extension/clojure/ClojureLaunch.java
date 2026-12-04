/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** One project launch. Only its worker starts or closes the process, never the EDT. */
final class ClojureLaunch {
    final ClojureLaunchPlan plan;
    final ClojureConsole console;
    final CompletableFuture<NreplSession> connected = new CompletableFuture<>();
    final CompletableFuture<Void> stopped = new CompletableFuture<>();
    private final CompletableFuture<Void> cancel = new CompletableFuture<>();
    volatile NreplConnection.Endpoint endpoint;

    ClojureLaunch(ClojureLaunchPlan plan, ClojureConsole console) {
        this.plan = plan;
        this.console = console;
    }

    void start(CompletableFuture<Void> previous, Duration timeout, Consumer<NreplConnection.Endpoint> attach) {
        Thread.ofVirtual().name("clojure-project-launch").start(() -> {
            try {
                // Wait even if cancelled: the next generation waits for us, not our predecessor.
                previous.join();
                if (cancel.isDone())
                    return;
                console.append(plan.display() + "\n");
                try (OwnedClojureProcess process = OwnedClojureProcess.start(plan.argv(), plan.directory(),
                        plan.portFile(), timeout, console::append)) {
                    var ready = process.ready().toCompletableFuture();
                    CompletableFuture.anyOf(ready, cancel).join();
                    if (!cancel.isDone()) {
                        endpoint = ready.join();
                        attach.accept(endpoint);
                        CompletableFuture.anyOf(cancel, process.exited().toCompletableFuture()).join();
                        if (!cancel.isDone())
                            failed(new IOException("Owned server exited with status " + process.exited()
                                    .toCompletableFuture().join()));
                    }
                }
            } catch (Exception failure) {
                failed(failure);
            } finally {
                stopped.complete(null);
            }
        });
    }

    void failed(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null)
            cause = cause.getCause();
        if (!cancel.isDone()) {
            String reason = cause.getMessage() == null ? cause.toString() : cause.getMessage();
            int newline = reason.indexOf('\n');
            // The console already has the launcher's output; it gets the reason and the exact command.
            console.append("[launch failed] " + (newline < 0 ? reason : reason.substring(0, newline)) + "\n"
                    + plan.display() + "\n");
            connected.completeExceptionally(new IOException(reason + "\n" + plan.display(), cause));
        }
        cancel.complete(null);
    }

    void cancel() {
        cancel.complete(null);
        connected.completeExceptionally(new CancellationException("Launch was replaced or disconnected"));
    }
}
