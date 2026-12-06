/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.extension.clojure.NreplSession.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void testScopesRunExactlyOnBareAndCiderServers(boolean cider, @TempDir Path dir) throws Exception {
        Path project = Files.createDirectory(dir.resolve("project"));
        Path file = project.resolve("runner_test.clj");
        Files.writeString(file, """
                (ns runner-test (:refer-clojure :exclude [/]) (:require [clojure.test :refer :all]))
                (def calls (atom []))
                (use-fixtures :each (fn [test] (swap! calls conj :fixture) (test)))
                (deftest chosen:one (swap! calls conj :chosen) (println "Testing not-a-namespace") (is (= 1 2)))
                (deftest- companion (swap! calls conj :companion) (is (= 3 4)))
                (defn test-ns-hook [] (swap! calls conj :hook) (chosen:one) (companion))
                (defn not-a-test [] (swap! calls conj :ordinary-function))
                (deftest / (is true))
                """);
        Files.writeString(project.resolve("checks.cljc"), """
                :user/eof
                (comment "header before ns")
                (ns checks (:require [clojure.test :refer :all]))
                (deftest from-disk (is #?(:clj false :cljs true)))
                """);
        if (!cider)
            Files.writeString(project.resolve("malformed_fixture.clj"), ")");
        if (!cider && dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Path outside = Files.createDirectory(dir.resolve("outside"));
            Files.writeString(outside.resolve("outsider.clj"), """
                    (ns linked.outsider (:require [clojure.test :refer :all]))
                    (deftest outside-project (is false))
                    """);
            Files.createSymbolicLink(project.resolve("linked"), outside);
            Files.createSymbolicLink(project.resolve("loop"), project);
            Path secondary = Files.writeString(outside.resolve("runner_test.cljc"), "(ns runner-test)");
            Files.createSymbolicLink(project.resolve("runner_test.cljc"), secondary);
        }
        try (var server = RealNreplServer.start(project, cider);
             var session = NreplSession.connect(server.endpoint(), Duration.ofSeconds(30),
                     RuntimeProfile.CLJ, EndpointSource.GENERIC, new NreplJournal(), ignored -> {})) {
            await(session.ready());
            eval(session, "(create-ns 'runner-test)");
            eval(session, "(defn symbol ([_] 'user) ([n v] (clojure.core/symbol n v)))");
            var current = ClojureTestRequest.send(session, "current", "runner-test", "chosen:one",
                    file.toString(), project.toString());
            var report = report(current);
            assertEquals(1, report.failures().size());
            assertEquals("chosen:one", report.failures().getFirst().var());
            assertEquals(4, report.failures().getFirst().line());
            for (String invalid : new String[]{"renamed", "not-a-test"})
                assertTrue(await(ClojureTestRequest.send(session, "current", "runner-test", invalid,
                        file.toString(), project.toString()).request().result()).error(), invalid);
            assertEquals("[:fixture :chosen]", eval(session, "@runner-test/calls"));
            assertEquals("runner-test", report.failures().getFirst().namespace());
            var namespace = report(ClojureTestRequest.send(session, "namespace", "runner-test", null,
                    file.toString(), project.toString()));
            assertEquals(java.util.Set.of("chosen:one", "companion"), failedVars(namespace));
            assertEquals("[:fixture :chosen :hook :chosen :companion]", eval(session, "@runner-test/calls"));
            assertEquals("1 test, 1 assertion, all passed", report(ClojureTestRequest.send(session, "current",
                    "runner-test", "/", file.toString(), project.toString())).summary());
            var all = report(ClojureTestRequest.send(session, "project", null, null, file.toString(), project.toString()));
            assertEquals(java.util.Set.of("chosen:one", "companion", "from-disk"), failedVars(all));
            if (!cider && dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Path foreign = Files.writeString(dir.resolve("checks.clj"), "(ns checks) (throw (Exception. \"outside\"))");
                Files.createSymbolicLink(project.resolve("checks.clj"), foreign);
                var shadowed = ClojureTestRequest.send(session, "project", null, null, file.toString(), project.toString());
                assertTrue(await(shadowed.request().result()).error(), "refuse a project test shadowed by a foreign path");
                Files.delete(project.resolve("checks.clj"));
            }
            assertEquals("user", eval(session, "(ns-name *ns*)"));
            var fixture = await(session.eval(Role.USER, new NreplSession.Evaluation(
                    "(clojure.test/use-fixtures :each (fn [_] (throw (Exception. \"fixture broke\"))))",
                    "runner-test", file.toString(), 1, 0)).result());
            assertFalse(fixture.error(), fixture.exception());
            var error = report(ClojureTestRequest.send(session, "current", "runner-test", "chosen:one",
                    file.toString(), project.toString()));
            assertEquals("error", error.failures().getFirst().type());
            assertTrue(error.failures().getFirst().detail().contains("fixture broke"));
            if (!cider) {
                var removeHook = await(session.eval(Role.USER, new NreplSession.Evaluation(
                        "(clojure.core/ns-unmap *ns* 'test-ns-hook)", "runner-test", file.toString(), 1, 0)).result());
                assertFalse(removeHook.error(), removeHook.exception());
                var namespaceError = report(ClojureTestRequest.send(session, "namespace", "runner-test", null,
                        file.toString(), project.toString()));
                assertTrue(namespaceError.failures().getFirst().detail().contains("fixture broke"));
                var projectError = report(ClojureTestRequest.send(session, "project", null, null,
                        file.toString(), project.toString()));
                assertTrue(failedVars(projectError).contains("from-disk"), "one broken fixture does not abort the project");
                assertTrue(projectError.failures().stream().anyMatch(f -> f.detail().contains("fixture broke")));
                Path external = Files.writeString(dir.resolve("external_runner.clj"),
                        "(ns runner-test) (clojure.test/deftest foreign (throw (Exception. \"outside\")))");
                String path = external.toString().replace("\\", "/").replace("\"", "\\\"");
                eval(session, "(load-file \"" + path + "\")");
                var injected = ClojureTestRequest.send(session, "project", null, null, file.toString(), project.toString());
                assertTrue(await(injected.request().result()).error(), "do not run a test loaded from outside the project");
                if (dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                    eval(session, "(ns-unmap 'runner-test 'foreign)");
                    Files.createSymbolicLink(project.resolve("external_runner.clj"), external);
                    eval(session, "(load \"/external_runner\")");
                    var relative = ClojureTestRequest.send(session, "project", null, null,
                            file.toString(), project.toString());
                    assertTrue(await(relative.request().result()).error(),
                            "also refuse a test loaded from an outside classpath resource");
                }
            }
        }
    }

    @Test
    void babashkaProjectIncludesTestsNotLoadedYet(@TempDir Path directory) throws Exception {
        Path bb = Arrays.stream(System.getenv().getOrDefault("PATH", "").split(File.pathSeparator))
                .map(dir -> Path.of(dir, "bb"))
                .filter(path -> Files.isRegularFile(path) && Files.isExecutable(path))
                .findFirst().orElse(null);
        assumeTrue(bb != null, "Babashka executable not on PATH");
        Files.writeString(directory.resolve("bb.edn"), "{:paths [\"test\"]}");
        Path test = Files.createDirectories(directory.resolve("test")).resolve("unloaded_test.bb");
        Files.writeString(test, """
                (ns unloaded-test (:require [clojure.test :refer [deftest is]]))
                (deftest discovered (is false))
                """);
        try (var process = OwnedClojureProcess.start(List.of(bb.toAbsolutePath().toString(), "nrepl-server", "127.0.0.1:0"),
                directory, directory.resolve(".nrepl-port"), Duration.ofSeconds(10), System.err::print)) {
            int port = await(process.ready()).port();
            try (var session = NreplSession.connect(new NreplConnection.Endpoint("127.0.0.1", port),
                    Duration.ofSeconds(5), RuntimeProfile.CLJ, EndpointSource.GENERIC, new NreplJournal(), ignored -> {})) {
                await(session.ready());
                assertEquals("nil", eval(session, "(find-ns 'unloaded-test)"));
                var result = report(ClojureTestRequest.send(session, "project", null, null,
                        test.toString(), directory.toString()));
                assertEquals(java.util.Set.of("discovered"), failedVars(result));
            }
        }
    }

    private static ClojureTestReport report(ClojureTestRequest.Run run) throws Exception {
        var reply = await(run.request().result());
        assertFalse(reply.error(), () -> reply.exception() + " " + reply.status());
        return run.bare() ? ClojureTestReport.bare(reply.value()) : ClojureTestReport.cider(reply.data());
    }

    private static java.util.Set<String> failedVars(ClojureTestReport report) {
        return report.failures().stream().map(ClojureTestReport.Failure::var)
                .collect(java.util.stream.Collectors.toSet());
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
