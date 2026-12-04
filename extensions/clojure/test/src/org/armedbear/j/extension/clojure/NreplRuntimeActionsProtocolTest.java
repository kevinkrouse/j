/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.armedbear.j.extension.clojure.NreplSession.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.armedbear.j.CancellationToken;
import org.junit.jupiter.api.Test;

/** The macroexpansion and inspector wire contracts: op negotiation, sessions, and inspector ownership. */
public class NreplRuntimeActionsProtocolTest {
    private static final List<String> NAVIGATION =
            List.of("inspect-push", "inspect-pop", "inspect-next-page", "inspect-prev-page");

    private static NreplSession connected(FakeNreplServer server, ArrayBlockingQueue<Event> events) throws Exception {
        NreplSession session = NreplSession.connect(server.endpoint(), new NreplJournal(),
                events == null ? ignored -> {} : events::add);
        NreplSession ready = session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
        while (server.poll(100) != null) {} // the handshake's requests are not the test's traffic
        return ready;
    }

    private static void advertise(FakeNreplServer server, List<String> ops) {
        var all = new HashSet<>(server.operations);
        all.addAll(ops);
        server.operations = Set.copyOf(all);
    }

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static String failure(CompletionStage<?> stage) {
        var error = assertThrows(ExecutionException.class, () -> get(stage));
        return error.getCause().getMessage();
    }

    @Test
    void macroexpansionNegotiatesCiderThenLegacyThenAReadOnlyBareExpansion() throws Exception {
        for (String op : Arrays.asList("cider/macroexpand", "macroexpand", null)) {
            try (FakeNreplServer server = new FakeNreplServer()) {
                if (op != null)
                    advertise(server, List.of(op));
                try (var session = connected(server, null)) {
                    var expansion = session.macroexpand(FakeNreplServer.TOOL, "app.core", "(when x y)", true,
                            new CancellationToken.Source());
                    // The namespace is checked first, so a missing one never expands in user.
                    var probe = server.next("eval");
                    assertEquals("true", probe.get("code"));
                    assertEquals("app.core", probe.get("ns"));
                    assertEquals(FakeNreplServer.TOOL, probe.get("session"));
                    server.send(FakeNreplServer.reply(probe, Map.of("value", "true", "status", List.of("done"))));
                    var request = server.next(op == null ? "eval" : op);
                    assertEquals(FakeNreplServer.TOOL, request.get("session"), op + " runs on the tooling session");
                    assertEquals("app.core", request.get("ns"));
                    if (op != null) {
                        assertEquals("(when x y)", request.get("code"));
                        assertEquals("macroexpand-1", request.get("expander"));
                        assertEquals("qualified", request.get("display-namespaces"));
                        server.send(FakeNreplServer.reply(request,
                                Map.of("expansion", "(if x (do y))", "status", List.of("done"))));
                    } else {
                        // The bare expander is exercised against a real server in RealCiderTest.
                        String code = (String) request.get("code");
                        assertTrue(code.contains("(clojure.core/macroexpand-1 f)"), code);
                        assertTrue(code.contains("\"(when x y)\""), code);
                        server.send(FakeNreplServer.reply(request,
                                Map.of("value", "(if x (do y))", "status", List.of("done"))));
                    }
                    assertEquals("(if x (do y))", get(expansion));
                }
            }
        }
    }

    @Test
    void macroexpansionErrorsCarryTheServerException() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            advertise(server, List.of("cider/macroexpand"));
            server.answerEvals = true;
            server.namespaces = Set.of("app.core");
            try (var session = connected(server, null)) {
                var expansion = session.macroexpand(FakeNreplServer.TOOL, "app.core", "(broken)", false,
                        new CancellationToken.Source());
                var request = server.next("cider/macroexpand");
                assertEquals("macroexpand", request.get("expander"));
                server.send(FakeNreplServer.reply(request, Map.of("ex", "class clojure.lang.ExceptionInfo",
                        "status", List.of("macroexpand-error", "done"))));
                assertEquals("app.core: cider/macroexpand failed: class clojure.lang.ExceptionInfo",
                        failure(expansion));
            }
        }
    }

    @Test
    void cancellingAnExpansionInterruptsItOnTheToolingSession() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            try (var session = connected(server, null)) {
                var token = new CancellationToken.Source();
                var expansion = session.macroexpand(FakeNreplServer.TOOL, "user", "(m)", false, token);
                var probe = server.next("eval");
                server.send(FakeNreplServer.reply(probe, Map.of("value", "true", "status", List.of("done"))));
                var request = server.next("eval");
                assertTrue(((String) request.get("code")).contains("(clojure.core/macroexpand f)"));
                // An expansion that never ends would otherwise hold every later tooling eval.
                token.cancel();
                var interrupt = server.next("interrupt");
                assertEquals(request.get("id"), interrupt.get("interrupt-id"));
                assertEquals(FakeNreplServer.TOOL, interrupt.get("session"));
                var error = assertThrows(Exception.class, () -> get(expansion));
                assertTrue(error instanceof CancellationException || error.getCause() instanceof CancellationException,
                        error.toString());
            }
        }
    }

    @Test
    void inspectorStartIsAUserEvalAndNavigationOwnsTheInspector() throws Exception {
        for (String prefix : List.of("cider/", "")) {
            try (FakeNreplServer server = new FakeNreplServer()) {
                advertise(server, NAVIGATION.stream().map(op -> prefix + op).toList());
                var events = new ArrayBlockingQueue<Event>(256);
                try (var session = connected(server, events)) {
                    assertTrue(session.supportsInspection());
                    events.clear();
                    var start = session.inspect(FakeNreplServer.USER, "app.core", "(range 3)", "/p/a.clj", 4, 2);
                    var eval = server.next("eval");
                    assertEquals(start.request().id(), eval.get("id"), "the request is known before any input");
                    assertEquals(FakeNreplServer.USER, eval.get("session"));
                    assertEquals("true", eval.get("inspect"));
                    assertEquals("(range 3)", eval.get("code"));
                    assertEquals("app.core", eval.get("ns"));
                    assertEquals(4L, eval.get("line"));
                    assertEquals(3L, eval.get("column"));
                    String rendering = "(\"Class: \" (:value \"clojure.lang.LongRange\" 0) (:newline))";
                    server.send(FakeNreplServer.reply(eval, Map.of("value", rendering, "path", "nil", "ns", "app.core")));
                    server.send(FakeNreplServer.reply(eval, Map.of("status", List.of("done"))));
                    var root = get(start.result());
                    assertEquals(rendering, root.rendering());
                    assertEquals("nil", root.path());
                    assertEquals(FakeNreplServer.USER, root.sessionId());
                    assertTrue(session.isCurrentInspection(root));
                    List<Kind> kinds = new ArrayList<>();
                    for (Event event; (event = events.poll(1, TimeUnit.SECONDS)) != null; ) {
                        if (event.requestId() != null && event.requestId().equals(start.request().id()))
                            kinds.add(event.kind());
                        if (event.kind() == Kind.DONE)
                            break;
                    }
                    assertTrue(kinds.contains(Kind.DONE), kinds.toString());
                    assertFalse(kinds.contains(Kind.VALUE), "the rendering is never printed as a value: " + kinds);

                    var child = session.inspectNavigation(root, "inspect-push", 1);
                    var push = server.next(prefix + "inspect-push");
                    assertEquals(FakeNreplServer.USER, push.get("session"));
                    assertEquals(1L, push.get("idx"));
                    assertFalse(session.isCurrentInspection(root), "an in-flight navigation owns the inspector");
                    // Navigating from the replaced rendering would move the server from the wrong place.
                    assertEquals("A newer inspection replaced this one; inspect again",
                            failure(session.inspectNavigation(root, "inspect-pop", -1)));
                    server.send(FakeNreplServer.reply(push,
                            Map.of("value", "(\"child\")", "path", "((nth 0))", "status", List.of("done"))));
                    var shown = get(child);
                    assertEquals("(\"child\")", shown.rendering());
                    assertEquals("((nth 0))", shown.path());
                    assertTrue(session.isCurrentInspection(shown));

                    var pop = session.inspectNavigation(shown, "inspect-pop", -1);
                    var popRequest = server.next(prefix + "inspect-pop");
                    assertFalse(popRequest.containsKey("idx"));
                    server.send(FakeNreplServer.reply(popRequest,
                            Map.of("value", "(\"inspect-pop-error\")", "status", List.of("inspect-pop-error", "done"))));
                    assertTrue(failure(pop).startsWith("Inspection failed"));
                    server.assertQuiet(100);
                }
            }
        }
    }

    @Test
    void inspectionWithoutTheInspectorIsRefusedBeforeAnythingIsSent() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            try (var session = connected(server, null)) {
                assertFalse(session.supportsInspection());
                var start = session.inspect(FakeNreplServer.USER, null, "*1", null, 1, 0);
                assertNull(start.request().sessionId());
                assertTrue(failure(start.result()).contains("does not advertise CIDER's inspector"));
                var stale = session.inspect("another-session", null, "*1", null, 1, 0);
                assertNull(stale.request().sessionId());
                server.assertQuiet(150);
            }
        }
    }
}
