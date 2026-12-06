/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ClojureTestRequestTest {
    private static NreplSession connect(FakeNreplServer server, String... extra) {
        var ops = new HashSet<>(server.operations);
        ops.addAll(List.of(extra));
        server.operations = ops;
        return NreplSession.connect(server.endpoint(), Duration.ofSeconds(5), RuntimeProfile.CLJ,
                EndpointSource.GENERIC, new NreplJournal(), ignored -> {});
    }

    @ParameterizedTest
    @ValueSource(strings = {"cider/test-var-query", "test-var-query", "test"})
    void namespaceTestsTargetTheFileNamespaceAndPreserveAnEarlyRefusal(String op) throws Exception {
        try (var server = new FakeNreplServer(); var session = connect(server, op)) {
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            var run = ClojureTestRequest.send(session, "namespace", "app.core-test", null, "/p/test.cljc", "/p");
            var wire = server.next(op);
            assertEquals(FakeNreplServer.USER, wire.get("session"));
            if (op.equals("test"))
                assertEquals("app.core-test", wire.get("ns"));
            else {
                var query = (Map<?, ?>) wire.get("var-query");
                assertEquals(List.of("app.core-test"), ((Map<?, ?>) query.get("ns-query")).get("exactly"));
            }
            server.send(FakeNreplServer.reply(wire, Map.of("status", List.of("namespace-not-found"))));
            server.send(FakeNreplServer.reply(wire, Map.of("status", List.of("done"))));
            assertFalse(run.bare(), "the captured decoder matches the middleware reply");
            var result = run.request().result().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(result.error());
            assertTrue(result.status().contains("namespace-not-found"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"test-all", "cider/test-all"})
    void anOlderServerCanRunAProjectIncludingUnloadedNamespaces(String op) throws Exception {
        try (var server = new FakeNreplServer(); var session = connect(server, op)) {
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            ClojureTestRequest.send(session, "project", null, null, "/p/test.clj", "/p");
            var wire = server.next(op);
            assertEquals(FakeNreplServer.USER, wire.get("session"));
            assertNotNull(wire.get("load?"), "legacy test-all otherwise runs only already-loaded namespaces");
            server.send(FakeNreplServer.reply(wire, Map.of("status", List.of("done"))));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"test-var-query", "eval"})
    void neitherMiddlewareNorBareTestsCanSendCljsToTheJvm(String op) throws Exception {
        try (var server = new FakeNreplServer(); var session = connect(server, op)) {
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            var run = ClojureTestRequest.send(session, "namespace", "app", null, "/p/app.cljs", "/p");
            assertNull(run.request().sessionId(), "no request was sent");
            var error = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> run.request().result().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertTrue(error.getCause().getMessage().contains("CLJS"), error.getCause().getMessage());
        }
    }
}
