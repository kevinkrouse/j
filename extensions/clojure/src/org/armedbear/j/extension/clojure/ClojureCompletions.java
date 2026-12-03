/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import javax.swing.SwingUtilities;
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
        if (SwingUtilities.isEventDispatchThread())
            return CompletionCommands.computeAsync(() -> start(request, token), token).thenCompose(stage -> stage);
        return start(request, token);
    }

    public static CompletionStage<String> documentation(CompletionRequest request, CompletionCandidate candidate,
            CancellationToken token) {
        if (SwingUtilities.isEventDispatchThread())
            return CompletionCommands.computeAsync(() -> lookup(request, candidate, token), token).thenCompose(stage -> stage);
        return lookup(request, candidate, token);
    }

    private static CompletionStage<String> lookup(CompletionRequest request, CompletionCandidate candidate,
            CancellationToken token) {
        token.throwIfCancelled();
        var target = ClojureCompletionContext.resolve(request, ClojureReader.parse(request.source()));
        token.throwIfCancelled();
        if (target == null)
            return CompletableFuture.completedStage("");
        return target.session().documentation(target.toolingId(), target.namespace(), candidate.text(), token)
                .handle((text, failure) -> {
                    token.throwIfCancelled();
                    return failure == null && target.isCurrent() ? text : "";
                });
    }

    private record RemoteCandidates(List<CompletionCandidate> typed, List<CompletionCandidate> browsed) {}

    private static CompletionStage<List<CompletionCandidate>> start(CompletionRequest request, CancellationToken token) {
        token.throwIfCancelled();
        var index = ClojureReader.parse(request.source());
        if (!request.prefix().equals(ClojureCompletionCapture.prefix(index, request.caretOffset())))
            return CompletableFuture.completedStage(List.of());
        TreeMap<String, CompletionCandidate> found = local(request, token, index);
        var target = ClojureCompletionContext.resolve(request, index);
        if (target == null)
            return CompletableFuture.completedFuture(List.copyOf(found.values()));
        String prefix = request.prefix();
        return remote(target, prefix, token).handleAsync((candidates, failure) -> {
            token.throwIfCancelled();
            if (!target.isCurrent())
                return List.copyOf(found.values());
            if (failure != null) {
                while (failure instanceof CompletionException && failure.getCause() != null)
                    failure = failure.getCause();
                if (failure instanceof CancellationException cancelled)
                    throw cancelled;
                if (found.isEmpty()) {
                    if (failure instanceof NreplSession.MissingCompletionNamespace)
                        throw new CompletionCommands.Unavailable(target.namespace() + ": namespace not found; use cljInitializeNamespace");
                    throw new CompletionException(failure);
                }
            } else {
                merge(found, candidates.browsed(), prefix, token);
                merge(found, candidates.typed(), prefix, token);
            }
            return List.copyOf(found.values());
        });
    }

    private static CompletionStage<RemoteCandidates> remote(ClojureCompletionContext.Target target, String prefix,
            CancellationToken token) {
        String browse = browsePrefix(prefix);
        return target.session().complete(target.toolingId(), target.namespace(), prefix, token).thenCompose(typed -> {
            token.throwIfCancelled();
            if (browse.equals(prefix) || !target.isCurrent())
                return CompletableFuture.completedStage(new RemoteCandidates(typed, List.of()));
            // Browsing is supplemental: preserve the typed answer if this server refuses it.
            return target.session().complete(target.toolingId(), target.namespace(), browse, token)
                    .handle((browsed, failure) -> new RemoteCandidates(typed, failure == null ? browsed : List.of()));
        });
    }

    private static String browsePrefix(String prefix) {
        int slash = prefix.lastIndexOf('/');
        if (slash > 0)
            return prefix.substring(0, slash + 1);
        // Bare nREPL's empty query enumerates visible vars, not classes or namespaces.
        // Keep the original typed query too: it covers those sources and preserves
        // exact/prefix results even when a broad reply reaches the session's cap.
        if (prefix.startsWith("::"))
            return "::";
        if (prefix.startsWith(":"))
            return ":";
        if (prefix.startsWith("."))
            return ".";
        return "";
    }

    private static void merge(TreeMap<String, CompletionCandidate> found, List<CompletionCandidate> candidates,
            String prefix, CancellationToken token) {
        for (CompletionCandidate candidate : candidates) {
            token.throwIfCancelled();
            if (CompletionCommands.matchRank(prefix, candidate.text()) >= 0)
                found.put(candidate.text(), candidate);
        }
    }

    /** Only identifiers in reader tokens, never words in comments, discarded data or literal strings. */
    private static TreeMap<String, CompletionCandidate> local(CompletionRequest request, CancellationToken token,
            ClojureIndex index) {
        var found = new TreeMap<String, CompletionCandidate>();
        token.throwIfCancelled();
        String prefix = request.prefix();
        int active = request.caretOffset() - prefix.length();
        for (var item : index.tokens()) {
            token.throwIfCancelled();
            if (item.isDiscarded() || item.isInvalid() || item.start() == active
                    || item.end() - item.start() < prefix.length())
                continue;
            switch (item.role()) {
                case SYMBOL, QUALIFIED_SYMBOL, KEYWORD -> {
                    String text = item.text();
                    if (CompletionCommands.matchRank(prefix, text) >= 0)
                        found.computeIfAbsent(text,
                                value -> new CompletionCandidate(value, CompletionCandidate.Kind.NONE, "buffer"));
                }
                default -> { }
            }
        }
        return found;
    }
}
