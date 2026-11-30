/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCandidate;
import org.armedbear.j.CompletionRequest;
import org.junit.jupiter.api.Test;

class ClojureLocalCompletionTest {
    @Test
    void localFallbackCompletesCodeButNotCommentsStringsOrDiscardedForms() throws Exception {
        String source = "(defn match-local? [] \"match-string\") ; match-comment\n"
                + "#_ [match-discard] #\"match-regex\" match-";
        var request = new CompletionRequest(source, 7, source.length(), "match-", Map.of());
        var active = new CancellationToken() {
            public boolean isCancelled() { return false; }
            public AutoCloseable onCancel(Runnable callback) { return () -> {}; }
        };
        var result = ClojureCompletions.complete(request, active).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(List.of("match-local?"), result.stream().map(CompletionCandidate::text).toList());
        String comment = "(def match-local? 2)\n; match-";
        var provisional = new CompletionRequest(comment, 8, comment.length(), "match-", Map.of());
        assertEquals(List.of(), ClojureCompletions.complete(provisional, active).toCompletableFuture().get(5, TimeUnit.SECONDS),
                "never offer code candidates inside a comment, even with a cold formatter");
    }
}
