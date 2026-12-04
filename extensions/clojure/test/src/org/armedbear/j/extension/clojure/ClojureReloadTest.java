/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.ModeList;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureModes;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code cljReload}, {@code cljReloadAll} and {@code cljReloadClear} against a
 * fake nREPL server: modern-over-legacy operation choice, no fallback for the
 * project-wide actions, the explicitly confirmed current-buffer fallback,
 * ordering against source evals and namespace setup, evidence invalidation on
 * success and failure, interrupt targeting and the error report.
 */
public class ClojureReloadTest {
    private static final String NS = "(ns app.core)";
    private static final String APP_SOURCE = NS + "\n\n(defn f [] 1)\n\n(defn g [] 2)\n";
    private static final String CHECK = "(clojure.core/some? (clojure.core/find-ns (quote app.core)))";
    private static final List<String> MODERN = List.of("cider/refresh", "cider/refresh-all", "cider/refresh-clear");
    private static final List<String> LEGACY = List.of("refresh", "refresh-all", "refresh-clear");

    /** A project directory, a Clojure source buffer in it, and a runtime connected to {@code server}. */
    private static final class Fixture implements AutoCloseable {
        final FakeNreplServer server;
        final ClojureRuntime runtime;
        final EditorHarness harness;
        final String key;
        final NreplSession session;
        final List<String> confirmations = new ArrayList<>();
        private final Field field;
        private final Object previous;
        private final BiPredicate<Editor, String> previousConfirmation = ClojureReload.fallbackConfirmation;

        /** Connects to a server that also advertises {@code extraOps}. */
        Fixture(Path directory, List<String> extraOps) throws Exception {
            ModeList modes = Editor.getModeList();
            if (modes.getModeFromModeName(ClojureReplMode.NAME) == null)
                modes.register(new ClojureModes());
            Files.writeString(directory.resolve("deps.edn"), "{}");
            Path file = directory.resolve("src/app/core.clj");
            Files.createDirectories(file.getParent());
            Files.writeString(file, APP_SOURCE);
            server = new FakeNreplServer();
            Set<String> ops = new HashSet<>(server.operations);
            ops.addAll(extraOps);
            server.operations = Set.copyOf(ops);
            runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200, null);
            field = ClojureExtension.class.getDeclaredField("runtime");
            field.setAccessible(true);
            previous = field.get(null);
            field.set(null, runtime);
            harness = EditorHarness.create(APP_SOURCE).mode(ClojureMode.create(90700));
            harness.buffer().setFile(File.getInstance(file.toString()));
            key = ClojureCommands.projectKeyFor(harness.editor()).orElseThrow();
            session = runtime.connect(key, server.endpoint());
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            // A dialog would hang the test: every fallback must go through an explicit answer.
            confirm(false);
        }

        /** Answers the fallback confirmation with {@code answer}, recording each question. */
        void confirm(boolean answer) {
            ClojureReload.fallbackConfirmation = (editor, filename) -> {
                confirmations.add(filename);
                return answer;
            };
        }

        Buffer buffer() { return harness.buffer(); }
        Editor editor() { return harness.editor(); }

        void run(Runnable command) throws Exception {
            SwingUtilities.invokeAndWait(command);
        }

        String status() throws Exception {
            String[] status = new String[1];
            SwingUtilities.invokeAndWait(() -> status[0] = harness.status());
            return status[0];
        }

        void awaitStatus(String fragment) throws Exception {
            await(() -> {
                try {
                    return status().contains(fragment);
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            }, "status containing '" + fragment + "'");
        }

        /** Proves nothing else was sent: no request at all for a while, then a marker is the next eval. */
        void assertNothingSent() throws Exception {
            server.assertQuiet(200);
            NreplSession.Request marker = session.eval(NreplSession.Role.USER, new NreplSession.Evaluation(":marker"));
            Map<String, Object> next = server.next();
            assertEquals(":marker", next.get("code"), "nothing may reach the server before the marker: " + next);
            server.send(FakeNreplServer.reply(next, Map.of("status", List.of("done"))));
            marker.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }

        String messages() throws Exception {
            ClojureConsole console = runtime.messagesConsole(key).orElseThrow();
            String[] text = new String[1];
            SwingUtilities.invokeAndWait(() -> {
                StringBuilder sb = new StringBuilder();
                for (var line = console.getFirstLine(); line != null; line = line.next())
                    sb.append(line.getText()).append('\n');
                text[0] = sb.toString();
            });
            return text[0];
        }

        @Override
        public void close() throws Exception {
            try {
                harness.close();
                runtime.close();
                server.close();
            } finally {
                field.set(null, previous);
                ClojureReload.fallbackConfirmation = previousConfirmation;
            }
        }
    }

    private static void await(BooleanSupplier condition, String what) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline)
                fail("Timed out waiting for " + what);
            SwingUtilities.invokeAndWait(() -> {});
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    private static Runnable command(String name) {
        return switch (name) {
            case "reload" -> ClojureReload::reload;
            case "reloadAll" -> ClojureReload::reloadAll;
            case "reloadClear" -> ClojureReload::reloadClear;
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static Map<String, Object> tooling(FakeNreplServer server, String code) throws Exception {
        Map<String, Object> eval = server.next("eval");
        assertEquals(FakeNreplServer.TOOL, eval.get("session"), "setup runs on the tooling session: " + eval);
        assertEquals(code, eval.get("code"));
        return eval;
    }

    private static Map<String, Object> fileEval(FakeNreplServer server, String code) throws Exception {
        Map<String, Object> eval = server.next("eval");
        assertEquals(FakeNreplServer.USER, eval.get("session"), "file evals run on the user session: " + eval);
        assertEquals(code, eval.get("code"));
        assertEquals("app.core", eval.get("ns"));
        return eval;
    }

    private static void done(FakeNreplServer server, Map<String, Object> request, String value) throws Exception {
        server.send(FakeNreplServer.reply(request, Map.of("value", value, "status", List.of("done"))));
    }

    /** CIDER's refresh reply: what it is reloading, then ok, then done in a message of its own. */
    private static void refreshed(FakeNreplServer server, Map<String, Object> request, List<String> namespaces)
            throws Exception {
        server.send(FakeNreplServer.reply(request, Map.of("reloading", namespaces)));
        server.send(FakeNreplServer.reply(request, Map.of("status", List.of("ok"))));
        server.send(FakeNreplServer.reply(request, Map.of("status", List.of("done"))));
    }

    /** CIDER's refresh failure: error and error-ns with the error status, then done. */
    private static void refreshFailed(FakeNreplServer server, Map<String, Object> request, String namespace,
            String error) throws Exception {
        server.send(FakeNreplServer.reply(request, Map.of("reloading", List.of(namespace))));
        server.send(FakeNreplServer.reply(request, Map.of("status", List.of("error"), "error", error,
                "error-ns", namespace)));
        server.send(FakeNreplServer.reply(request, Map.of("status", List.of("done"))));
    }

    private static void evalDefnAt(Fixture f, int line) throws Exception {
        f.run(() -> {
            f.editor().setMark(null);
            f.editor().setDot(f.buffer().getLine(line), 1);
            ClojureSourceCommands.evalDefn();
        });
    }

    /** Bootstraps app.core and evaluates f once, leaving READY evidence. */
    private static void initialize(Fixture f) throws Exception {
        evalDefnAt(f, 2);
        done(f.server, tooling(f.server, NS), "nil");
        done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
        f.awaitStatus("=> #'app.core/f");
    }

    // ------------------------------------------------------------------
    // Operation choice and capability
    // ------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"reload, cider/refresh", "reloadAll, cider/refresh-all", "reloadClear, cider/refresh-clear"})
    void eachCommandPrefersTheModernOperationOnTheUserSessionWithoutABufferPath(String name, String op,
            @TempDir Path directory) throws Exception {
        List<String> both = new ArrayList<>(MODERN);
        both.addAll(LEGACY);
        try (Fixture f = new Fixture(directory, both)) {
            f.run(command(name));
            Map<String, Object> request = f.server.next(op);
            assertEquals(FakeNreplServer.USER, request.get("session"));
            for (String field : List.of("path", "file", "file-path", "code"))
                assertNull(request.get(field), "a refresh never loads the current file: " + request);
            refreshed(f.server, request, List.of("app.core"));
            f.awaitStatus(": reloaded 1 namespace");
            assertTrue(f.confirmations.isEmpty(), "an advertised operation never offers the fallback");
            f.assertNothingSent();
        }
    }

    @ParameterizedTest
    @CsvSource({"reload, refresh", "reloadAll, refresh-all", "reloadClear, refresh-clear"})
    void aServerWithOnlyLegacyNamesGetsTheLegacyOperation(String name, String op, @TempDir Path directory)
            throws Exception {
        try (Fixture f = new Fixture(directory, LEGACY)) {
            f.run(command(name));
            Map<String, Object> request = f.server.next(op);
            assertEquals(FakeNreplServer.USER, request.get("session"));
            refreshed(f.server, request, List.of());
            f.awaitStatus(": nothing to reload");
            f.assertNothingSent();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"reloadAll", "reloadClear"})
    void missingProjectWideOperationsReportTheCapabilityAndSendNoLoad(String name, @TempDir Path directory)
            throws Exception {
        // Even with the plain refresh advertised, loading one buffer implements neither action.
        try (Fixture f = new Fixture(directory, List.of("cider/refresh"))) {
            f.confirm(true);
            f.run(command(name));
            f.awaitStatus("does not advertise");
            assertTrue(f.status().contains("nothing sent"), f.status());
            assertTrue(f.confirmations.isEmpty(), "reload-all and clear never offer the buffer fallback");
            f.assertNothingSent();
        }
    }

    // ------------------------------------------------------------------
    // The confirmed current-buffer fallback
    // ------------------------------------------------------------------

    @Test
    void reloadWithoutRefreshAsksAndADeclinedFallbackSendsNothing(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, List.of())) {
            f.run(ClojureReload::reload);
            assertEquals(List.of("core.clj"), f.confirmations, "the question names the buffer it would load");
            assertTrue(f.status().contains("core.clj was not loaded"), f.status());
            f.assertNothingSent();
        }
    }

    @Test
    void reloadWithoutRefreshLoadsTheCurrentBufferOnlyAfterConfirmation(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, List.of())) {
            f.confirm(true);
            f.run(ClojureReload::reload);
            assertEquals(List.of("core.clj"), f.confirmations);
            // The handshake's clone and describe may still be queued; the first request after them is the load.
            Map<String, Object> load = f.server.next();
            while (load.get("op").equals("clone") || load.get("op").equals("describe"))
                load = f.server.next();
            assertEquals("load-file", load.get("op"), "the fallback is a load-file, never a refresh: " + load);
            assertEquals(APP_SOURCE.stripTrailing(), load.get("file"), "the buffer's text, as cljLoadFile sends it");
            assertEquals(f.buffer().getFile().canonicalPath(), load.get("file-path"));
            assertEquals(FakeNreplServer.USER, load.get("session"));
            done(f.server, load, "#'app.core/g");
            f.awaitStatus("Load core.clj");
            // The ordinary load credits its ns form: the next eval only rechecks existence.
            evalDefnAt(f, 2);
            done(f.server, tooling(f.server, CHECK), "true");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
        }
    }

    // ------------------------------------------------------------------
    // Ordering and evidence
    // ------------------------------------------------------------------

    @Test
    void reloadWaitsBehindEarlierWorkAndLaterEvalsReinitializeAfterIt(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, MODERN)) {
            evalDefnAt(f, 2);
            f.run(ClojureReload::reload);
            evalDefnAt(f, 4);
            // The earlier eval's setup and dispatch come first.
            done(f.server, tooling(f.server, NS), "nil");
            Map<String, Object> first = fileEval(f.server, "(defn f [] 1)");
            Map<String, Object> refresh = f.server.next();
            assertEquals("cider/refresh", refresh.get("op"), "the reload follows the earlier eval: " + refresh);
            f.server.assertQuiet(200); // The later eval waits for the refresh's outcome.
            refreshed(f.server, refresh, List.of("app.core"));
            // The refresh dropped app.core's evidence: its ns form runs again,
            // once the eval submitted before the refresh has finished.
            f.server.assertQuiet(200);
            done(f.server, first, "#'app.core/f");
            done(f.server, tooling(f.server, NS), "nil");
            done(f.server, fileEval(f.server, "(defn g [] 2)"), "#'app.core/g");
            f.awaitStatus("=> #'app.core/g");
            f.assertNothingSent();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSentRefreshDropsEvidenceWhetherItSucceedsOrFails(boolean succeeds, @TempDir Path directory)
            throws Exception {
        try (Fixture f = new Fixture(directory, MODERN)) {
            initialize(f);
            f.run(ClojureReload::reloadAll);
            Map<String, Object> refresh = f.server.next("cider/refresh-all");
            if (succeeds) {
                refreshed(f.server, refresh, List.of("app.core"));
                f.awaitStatus("Reload all: reloaded 1 namespace");
            } else {
                // A failed refresh may have reloaded app.core before failing elsewhere.
                refreshFailed(f.server, refresh, "app.other", "Syntax error compiling at (app/other.clj:3:1).");
                f.awaitStatus("Reload all failed in app.other");
            }
            evalDefnAt(f, 2);
            done(f.server, tooling(f.server, NS), "nil");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
            f.assertNothingSent();
        }
    }

    @Test
    void anUnsentReloadKeepsEvidence(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, List.of())) {
            initialize(f);
            f.run(ClojureReload::reloadClear);
            f.awaitStatus("does not advertise");
            evalDefnAt(f, 2);
            done(f.server, tooling(f.server, CHECK), "true");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
            f.assertNothingSent();
        }
    }

    @Test
    void clearingTheReloadTrackerKeepsEvidence(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, MODERN)) {
            initialize(f);
            f.run(ClojureReload::reloadClear);
            Map<String, Object> clear = f.server.next("cider/refresh-clear");
            f.server.send(FakeNreplServer.reply(clear, Map.of("status", List.of("ok", "done"))));
            f.awaitStatus("Clear reload state: done");
            // Only an existence recheck, never the ns form again.
            evalDefnAt(f, 2);
            done(f.server, tooling(f.server, CHECK), "true");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
            f.assertNothingSent();
        }
    }

    @Test
    void interruptFromAWaitingSourceBufferTargetsTheRefresh(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, MODERN)) {
            f.run(ClojureReload::reload);
            Map<String, Object> refresh = f.server.next("cider/refresh");
            evalDefnAt(f, 2);
            f.run(ClojureReplCommands::interrupt);
            Map<String, Object> interrupt = f.server.next("interrupt");
            assertEquals(FakeNreplServer.USER, interrupt.get("session"));
            assertEquals(refresh.get("id"), interrupt.get("interrupt-id"), "never interrupt unrelated user work");
            f.server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("done"))));
            f.server.send(FakeNreplServer.reply(refresh, Map.of("status", List.of("interrupted", "done"))));
            f.awaitStatus("Reload: interrupted");
            await(() -> {
                try {
                    return f.messages().contains("Reload: interrupted");
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            }, "the interruption in the messages buffer");
            // The interrupted refresh was sent, so evidence is gone and the eval sets up afresh.
            done(f.server, tooling(f.server, NS), "nil");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
        }
    }

    // ------------------------------------------------------------------
    // Errors and refusals
    // ------------------------------------------------------------------

    @Test
    void aRefreshErrorNamesTheFailingNamespaceInStatusAndMessages(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, MODERN)) {
            f.run(ClojureReload::reload);
            Map<String, Object> refresh = f.server.next("cider/refresh");
            String error = "Syntax error compiling at (app/core.clj:3:1).\nUnable to resolve symbol: nope";
            refreshFailed(f.server, refresh, "app.core", error);
            f.awaitStatus("Reload failed in app.core: Syntax error compiling at (app/core.clj:3:1). ...");
            assertTrue(f.status().contains("cljShowMessages"), f.status());
            await(() -> {
                try {
                    return f.messages().contains("Reload failed in app.core: " + error);
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            }, "the whole error in the messages buffer");
        }
    }

    @Test
    void errorTextFallsBackToTheExceptionAndThenTheStatus() {
        var withException = new NreplSession.Reply(Set.of("done"), Map.of(), null,
                "class clojure.lang.ExceptionInfo", true, false);
        assertEquals("Reload failed: class clojure.lang.ExceptionInfo",
                ClojureReload.errorMessage("Reload", withException));
        var bare = new NreplSession.Reply(Set.of("unknown-op"), Map.of("error-ns", "app.core"), null, null, true, false);
        assertEquals("Reload all failed in app.core: failed with status unknown-op",
                ClojureReload.errorMessage("Reload all", bare));
        assertEquals("done", ClojureReload.summary(new NreplSession.Reply(Set.of("done"), Map.of(), null, null,
                false, false)), "no reloading field claims nothing about what was reloaded");
        // CIDER's error-reply sends its stacktrace analyzer's cause chain, not text.
        var analyzed = new NreplSession.Reply(Set.of("error"), Map.of("error-ns", "app.core", "error", List.of(
                Map.of("class", "clojure.lang.Compiler$CompilerException", "message", "Syntax error compiling"),
                Map.of("class", "java.lang.RuntimeException", "message", "Unable to resolve symbol: nope"))),
                null, null, true, false);
        assertEquals("Reload failed in app.core: clojure.lang.Compiler$CompilerException: Syntax error compiling\n"
                + "Caused by: java.lang.RuntimeException: Unable to resolve symbol: nope",
                ClojureReload.errorMessage("Reload", analyzed));
    }

    @ParameterizedTest
    @ValueSource(strings = {"reload", "reloadAll", "reloadClear"})
    void aDisconnectedProjectIsRefused(String name, @TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, MODERN)) {
            f.confirm(true);
            f.runtime.disconnect(f.key);
            f.run(command(name));
            f.awaitStatus("Not connected");
            assertTrue(f.confirmations.isEmpty());
            // Disconnecting closes the sessions; nothing else may follow.
            for (Map<String, Object> request; (request = f.server.poll(200)) != null; )
                assertTrue(Set.of("clone", "describe", "close").contains(request.get("op")),
                        "a refused command sends nothing: " + request);
        }
    }
}
