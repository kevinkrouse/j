/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.extension.clojure.NreplSession.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A fake eval response cannot prove what the middleware does to Clojure's dynamic history vars. */
public class RealCiderTest {
    @Test
    void expansionsAndInspectorUseTheirOwningSessions(@TempDir Path dir) throws Exception {
        try (var server = RealNreplServer.start(dir, true);
             var session = NreplSession.connect(server.endpoint(), Duration.ofSeconds(30),
                     RuntimeProfile.CLJ, EndpointSource.GENERIC, new NreplJournal(), ignored -> {})) {
            await(session.ready());
            String tooling = session.sessionId(Role.TOOLING).orElseThrow();
            String user = session.sessionId(Role.USER).orElseThrow();
            eval(session, "(do (ns expand.example) (defmacro outer [] '(inner)) (defmacro inner [] :expanded))");
            eval(session, "(in-ns 'user)");
            eval(session, "(def calls (atom 0))");
            eval(session, ":oldest");
            eval(session, ":middle");
            eval(session, "[(swap! calls inc) :last]");
            var live = new CancellationToken.Source();
            assertEquals("(inner)", await(session.macroexpand(tooling, "expand.example", "(outer)", true, live)).trim());
            assertEquals(":expanded", await(session.macroexpand(tooling, "expand.example", "(outer)", false, live)).trim());
            var root = await(session.inspect(user, null, "*1", null, 1, 0).result());
            assertTrue(root.rendering().contains(":last"), root.rendering());
            // Neither macroexpansion ran in the user session. Only the explicit *1 eval shifts history.
            assertEquals("[[1 :last] [1 :last] :middle 1]", eval(session, "[*1 *2 *3 @calls]"));
            var child = await(session.inspectNavigation(root, "inspect-push", 1));
            assertEquals("((nth 0))", child.path());
            assertEquals(root.rendering(), await(session.inspectNavigation(child, "inspect-pop", -1)).rendering());
            var region = await(session.inspect(user, "expand.example", "[::region]", "actions.clj", 7, 2).result());
            assertTrue(region.rendering().contains(":expand.example/region"), region.rendering());
            assertEquals("user", eval(session, "(ns-name *ns*)"));
        }
    }

    @Test
    void aBareServerExpandsOneFormReadOnlyWithoutEvaluatingIt(@TempDir Path dir) throws Exception {
        try (var server = RealNreplServer.start(dir, false);
             var session = NreplSession.connect(server.endpoint(), Duration.ofSeconds(30),
                     RuntimeProfile.CLJ, EndpointSource.GENERIC, new NreplJournal(), ignored -> {})) {
            await(session.ready());
            String tooling = session.sessionId(Role.TOOLING).orElseThrow();
            // The namespace refers nothing from clojure.core, so the expander must qualify every var.
            eval(session, "(do (ns expand.bare (:refer-clojure :only []))"
                    + " (clojure.core/defmacro twice [x] (clojure.core/list 'do x x))"
                    + " (def hits (clojure.core/atom 0)))");
            eval(session, "(in-ns 'user)");
            String form = "(twice (clojure.core/swap! hits clojure.core/inc))";
            var live = new CancellationToken.Source();
            String expanded = "(do (clojure.core/swap! hits clojure.core/inc) (clojure.core/swap! hits clojure.core/inc))";
            assertEquals(expanded, await(session.macroexpand(tooling, "expand.bare", form, true, live)));
            // A .cljc form reads its :clj branch, as nREPL's own eval would.
            assertEquals(expanded, await(session.macroexpand(tooling, "expand.bare",
                    "(twice #?(:clj (clojure.core/swap! hits clojure.core/inc) :cljs nope))", true, live)));
            for (String refused : new String[] {"(twice 1) (twice 2)", "#=(clojure.core/reset! expand.bare/hits 9)"}) {
                var error = assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> await(session.macroexpand(tooling, "expand.bare", refused, false, live)));
                assertTrue(error.getCause().getMessage().startsWith("expand.bare: eval failed"),
                        error.getCause().getMessage());
            }
            assertEquals("0", eval(session, "@expand.bare/hits"), "no form was evaluated");
            assertEquals("user", eval(session, "(ns-name *ns*)"));
        }
    }

    private static String eval(NreplSession session, String code) throws Exception {
        var reply = await(session.eval(Role.USER, new NreplSession.Evaluation(code)).result());
        assertFalse(reply.error(), reply.exception());
        return reply.value();
    }

    private static <T> T await(CompletionStage<T> result) throws Exception {
        return result.toCompletableFuture().get(30, TimeUnit.SECONDS);
    }
}
