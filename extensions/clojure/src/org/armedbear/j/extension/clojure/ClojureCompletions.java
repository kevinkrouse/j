/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCandidate;
import org.armedbear.j.CompletionCommands;
import org.armedbear.j.CompletionRequest;
import org.armedbear.j.mode.clojure.ClojureCompletionCapture;
import org.armedbear.j.mode.clojure.ClojureIndex;
import org.armedbear.j.mode.clojure.ClojureReader;

/** Provider for source and live REPL code. The shared controller calls this off the EDT. */
public final class ClojureCompletions {
    private ClojureCompletions() {}

    public static CompletionStage<List<CompletionCandidate>> complete(CompletionRequest request, CancellationToken token) {
        // The popup already calls providers on its bounded pool. Only direct UI callers need a hop.
        if (javax.swing.SwingUtilities.isEventDispatchThread())
            return CompletionCommands.computeAsync(() -> start(request, token), token).thenCompose(stage -> stage);
        return start(request, token);
    }

    private static CompletionStage<List<CompletionCandidate>> start(CompletionRequest request, CancellationToken token) {
        token.throwIfCancelled();
        var index = ClojureReader.parse(request.source());
        if (!request.prefix().equals(ClojureCompletionCapture.prefix(index, request.caretOffset())))
            return CompletableFuture.completedStage(List.of());
        TreeMap<String, CompletionCandidate> found = local(request, token, index);
        var target = ClojureCompletionContext.resolve(request, index);
        if (target == null)
            return CompletableFuture.completedFuture(List.copyOf(found.values()));
        return target.session().complete(target.toolingId(), target.namespace(), request.prefix(), token).handleAsync((candidates, failure) -> {
            token.throwIfCancelled();
            if (!target.isCurrent())
                return List.copyOf(found.values());
            if (failure != null) {
                while (failure instanceof CompletionException && failure.getCause() != null)
                    failure = failure.getCause();
                if (failure instanceof java.util.concurrent.CancellationException cancelled)
                    throw cancelled;
                if (found.isEmpty()) {
                    if (failure instanceof NreplSession.MissingCompletionNamespace)
                        throw new CompletionCommands.Unavailable(target.namespace() + ": namespace not found; use cljInitializeNamespace");
                    throw new CompletionException(failure);
                }
            } else {
                for (CompletionCandidate candidate : candidates) {
                    token.throwIfCancelled();
                    if (candidate.text().startsWith(request.prefix()))
                        found.put(candidate.text(), candidate);
                }
            }
            return List.copyOf(found.values());
        });
    }

    /** Only identifiers in reader tokens, never words in comments, discarded data or literal strings. */
    private static TreeMap<String, CompletionCandidate> local(CompletionRequest request, CancellationToken token,
            ClojureIndex index) {
        var found = new TreeMap<String, CompletionCandidate>();
        token.throwIfCancelled();
        String prefix = request.prefix();
        int active = request.caretOffset() - prefix.length();
        String source = request.source();
        for (var item : index.tokens()) {
            token.throwIfCancelled();
            if (item.isDiscarded() || item.isInvalid() || item.start() == active || item.end() - item.start() <= prefix.length())
                continue;
            switch (item.role()) {
                case SYMBOL, QUALIFIED_SYMBOL, KEYWORD -> {
                    if (source.startsWith(prefix, item.start()))
                        found.computeIfAbsent(item.text(), text -> new CompletionCandidate(text, "buffer"));
                }
                default -> { }
            }
        }
        return found;
    }
}
