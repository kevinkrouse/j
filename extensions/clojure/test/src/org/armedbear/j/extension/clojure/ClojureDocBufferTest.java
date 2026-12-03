/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.armedbear.j.EditorHarness;
import org.junit.jupiter.api.Test;

/** A cljDoc buffer's links stay on the session and namespace it was looked up in. */
class ClojureDocBufferTest {

    @Test
    void linksSurviveAReplNamespaceChange() throws Exception {
        Object previous = null;
        try (FakeNreplServer server = new FakeNreplServer();
             ClojureRuntime runtime = new ClojureRuntime(new java.util.concurrent.LinkedBlockingQueue<Runnable>()::add, 100)) {
            previous = installRuntime(runtime);
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "info");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "start-user", "start-tool", "other");
            NreplSession session = runtime.connect("doc-proj", server.endpoint());
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            var route = session.completionRoute();
            // What cljDoc at the REPL captures: the prompt's namespace, inherited.
            var target = new ClojureCompletionContext.Target("doc-proj", session, route.userNamespace(),
                    route.toolingId(), true);
            assertTrue(target.isCurrent());
            server.answerEvals = false; // answered by hand: an unscoped eval that moves the namespace
            var moved = session.eval(NreplSession.Role.USER, new NreplSession.Evaluation("(in-ns 'other)", null, null, 1, 0));
            var request = server.next("eval");
            server.send(FakeNreplServer.reply(request, java.util.Map.of("value", "nil", "ns", "other",
                    "status", java.util.List.of("done"))));
            moved.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
            server.answerEvals = true;
            assertFalse(target.isCurrent(), "the REPL namespace moved");
            EditorHarness h = EditorHarness.create();
            try {
                var doc = new ClojureDocBuffer(h.buffer(), target,
                        new ClojureDocumentation.Described("# doc", "clojure.core/map", null, null));
                SwingUtilities.invokeAndWait(() -> doc.follow(h.editor(), "clj:clojure.core/mapv"));
                assertEquals("clojure.core/mapv", server.next("info").get("symbol"));
            } finally {
                h.close();
            }
        } finally {
            restoreRuntime(previous);
        }
    }

    private static Object installRuntime(ClojureRuntime runtime) throws Exception {
        Field field = ClojureExtension.class.getDeclaredField("runtime");
        field.setAccessible(true);
        Object previous = field.get(null);
        field.set(null, runtime);
        return previous;
    }

    private static void restoreRuntime(Object previous) throws Exception {
        Field field = ClojureExtension.class.getDeclaredField("runtime");
        field.setAccessible(true);
        field.set(null, previous);
    }
}
