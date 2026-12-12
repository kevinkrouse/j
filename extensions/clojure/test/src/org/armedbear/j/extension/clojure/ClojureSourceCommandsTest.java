/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.ModeList;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureModes;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The source-evaluation commands against a fake nREPL server: exact payloads
 * and captured context, discard refusal, load-file, the atomic dialect gate,
 * runtime profile persistence without reconnect, verification and
 * declaration, the quick-eval status and the REPL's dialect display.
 */
public class ClojureSourceCommandsTest {
    // No ns form: these tests exercise the user session's namespace; the
    // namespace-setup tests below use APP_SOURCE.
    private static final String DEFN_SOURCE = "; demo\n\n(defn f []\n  #_(debug)\n  (work))\n";
    private static final String NS = "(ns app.core)";
    private static final String APP_SOURCE = NS + "\n\n(defn f [] 1)\n\n(defn g [] 2)\n";
    private static final String CHECK = "(clojure.core/some? (clojure.core/find-ns (quote app.core)))";

    /** A project directory, a Clojure source buffer in it, a runtime installed and connected. */
    private static final class Fixture implements AutoCloseable {
        final FakeNreplServer server;
        final ClojureRuntime runtime;
        final EditorHarness harness;
        final String key;
        final Path file;
        final NreplSession session;
        private final Field field;
        private final Object previous;

        Fixture(Path directory, String fileName, String text, RuntimeProfileStore store) throws Exception {
            this(directory, fileName, text, store, new FakeNreplServer());
        }

        Fixture(Path directory, String fileName, String text, RuntimeProfileStore store, FakeNreplServer server)
                throws Exception {
            this(directory, fileName, text, store, server, true);
        }

        /** With {@code awaitReady} false the server's handshake is left to the test. */
        Fixture(Path directory, String fileName, String text, RuntimeProfileStore store, FakeNreplServer server,
                boolean awaitReady) throws Exception {
            this(directory, fileName, text, store, server, awaitReady, null);
        }

        /** With {@code cancelWait}, a cancelled setup that will not stop is retired after it. */
        static Fixture withCancelWait(Path directory, String fileName, String text, Duration cancelWait)
                throws Exception {
            return new Fixture(directory, fileName, text, null, new FakeNreplServer(), true, cancelWait);
        }

        private Fixture(Path directory, String fileName, String text, RuntimeProfileStore store,
                FakeNreplServer server, boolean awaitReady, Duration cancelWait) throws Exception {
            ModeList modes = Editor.getModeList();
            if (modes.getModeFromModeName(ClojureReplMode.NAME) == null)
                modes.register(new ClojureModes());
            Files.writeString(directory.resolve("deps.edn"), "{}");
            file = directory.resolve(fileName);
            Files.createDirectories(file.getParent());
            Files.writeString(file, text);
            this.server = server;
            runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200, store);
            if (cancelWait != null)
                runtime.setSetupCancelWait(cancelWait);
            field = ClojureExtension.class.getDeclaredField("runtime");
            field.setAccessible(true);
            previous = field.get(null);
            field.set(null, runtime);
            harness = EditorHarness.create(text).mode(ClojureMode.create(90700));
            harness.buffer().setFile(File.getInstance(file.toString()));
            key = ClojureCommands.projectKeyFor(harness.editor()).orElseThrow();
            session = runtime.connect(key, server.endpoint());
            if (awaitReady)
                session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }

        Buffer buffer() { return harness.buffer(); }
        Editor editor() { return harness.editor(); }

        void caret(int line, int offset) {
            editor().setMark(null);
            editor().setDot(buffer().getLine(line), offset);
        }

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
            }, "status containing '" + fragment + "', last: ");
        }

        /** Expects the marker as the next eval if the earlier command sent nothing. */
        void assertNoEarlierEval() throws Exception {
            NreplSession.Request marker = session.eval(NreplSession.Role.USER, new NreplSession.Evaluation(":marker"));
            Map<String, Object> next = server.next("eval");
            assertEquals(":marker", next.get("code"), "a refused command must not reach the server");
            server.send(FakeNreplServer.reply(next, Map.of("status", List.of("done"))));
            marker.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }

        @Override
        public void close() throws Exception {
            try {
                harness.close();
                runtime.close();
                server.close();
            } finally {
                field.set(null, previous);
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

    @Test
    void interruptingAProjectTestReleasesTheWaitingSourceEval(@TempDir Path directory) throws Exception {
        FakeNreplServer server = new FakeNreplServer();
        var ops = new HashSet<>(server.operations);
        ops.add("test-all");
        server.operations = Set.copyOf(ops);
        try (Fixture f = new Fixture(directory, "core.clj", APP_SOURCE, null, server)) {
            f.run(() -> ClojureSourceCommands.runTests("project"));
            var run = server.next("test-all");
            evalDefnAt(f, 2);
            server.assertQuiet(150); // TOOLING may not initialize app.core while USER is testing it.
            f.run(ClojureReplCommands::interrupt);
            var interrupt = server.next("interrupt");
            assertEquals(run.get("id"), interrupt.get("interrupt-id"));
            assertEquals(FakeNreplServer.USER, interrupt.get("session"));
            server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("done"))));
            server.send(FakeNreplServer.reply(run, Map.of("status", List.of("interrupted", "done"))));
            done(server, tooling(server, NS), "nil");
            done(server, fileEval(server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
        }
    }

    @Test
    void namespaceTestReportsAnUnloadedNamespaceEvenWhenDoneArrivesSeparately(@TempDir Path directory)
            throws Exception {
        FakeNreplServer server = new FakeNreplServer();
        var ops = new HashSet<>(server.operations);
        ops.add("cider/test-var-query");
        server.operations = Set.copyOf(ops);
        String source = "(ns first.example)\n(ns second.example)\n";
        try (Fixture f = new Fixture(directory, "tests.clj", source, null, server)) {
            f.caret(1, 4);
            f.run(() -> ClojureSourceCommands.runTests("namespace"));
            var run = server.next("cider/test-var-query");
            var query = (Map<?, ?>) run.get("var-query");
            assertEquals(List.of("second.example"), ((Map<?, ?>) query.get("ns-query")).get("exactly"));
            server.send(FakeNreplServer.reply(run, Map.of("status", List.of("namespace-not-found"))));
            server.send(FakeNreplServer.reply(run, Map.of("status", List.of("done"))));
            f.awaitStatus("Tests: second.example: namespace not loaded");
            assertSame(f.buffer(), f.editor().getBuffer(), "a failed run must not open a success listing");
        }
    }

    @Test
    void missingInspectorDoesNotBootstrapTheNamespaceOrRunTheSelection(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "demo.clj", APP_SOURCE, null)) {
            f.caret(2, 0);
            f.editor().setMark(new Position(f.buffer().getLine(2), 9));
            f.run(ClojureSourceCommands::inspectRegion);
            f.awaitStatus("CIDER inspector");
            f.assertNoEarlierEval();
        }
    }

    @Test
    void inspectRegionSendsOnlyTheVisibleLiveReplSelection(@TempDir Path directory) throws Exception {
        FakeNreplServer server = new FakeNreplServer();
        var ops = new HashSet<>(server.operations);
        ops.addAll(List.of("cider/inspect-push", "cider/inspect-pop"));
        server.operations = Set.copyOf(ops);
        try (Fixture f = new Fixture(directory, "demo.clj", DEFN_SOURCE, null, server)) {
            ClojureReplBuffer repl = f.runtime.replConsole(f.key).orElseThrow();
            await(repl::hasLiveInput, "live REPL prompt");
            String form = "(+ 12\n 3)";
            f.run(() -> {
                f.harness.vim();
                repl.setProperty(Property.EDIT_MODE, "vim");
                f.harness.showBuffer(repl);
                f.editor().setDot(repl.promptLine(), repl.promptOrigin());
                f.editor().moveCaretToDotCol();
                f.editor().insertString(form + "(next)");
            });
            for (String keys : List.of("v%", "v)", "v")) {
                boolean singleCharacter = keys.equals("v");
                f.run(() -> {
                    f.editor().setDot(repl.promptLine(), repl.promptOrigin() + (singleCharacter ? 3 : 0));
                    f.editor().moveCaretToDotCol();
                    f.harness.keys(keys);
                    ClojureSourceCommands.inspectRegion();
                });
                var inspect = server.next("eval");
                assertEquals(singleCharacter ? "1" : form, inspect.get("code"), keys);
                assertEquals("true", inspect.get("inspect"));
                server.send(FakeNreplServer.reply(inspect, Map.of("status", List.of("done"))));
                f.awaitStatus("Inspector: The server returned no inspector rendering");
                f.run(() -> f.harness.keys("<Esc>"));
            }
            f.run(() -> {
                f.editor().setDot(repl.promptLine(), 0);
                f.harness.keys("v");
                ClojureSourceCommands.inspectRegion();
            });
            f.awaitStatus("Only live REPL input");
            f.run(() -> {
                f.harness.keys("<Esc>");
                f.editor().setDot(repl.promptLine(), repl.promptOrigin());
                f.harness.keys("<C-v>j");
                ClojureSourceCommands.inspectRegion();
            });
            f.awaitStatus("Select a region of live REPL code");
            f.assertNoEarlierEval();
        }
    }

    @Test
    void inspectLastResultWaitsBehindEarlierSubmissions(@TempDir Path directory) throws Exception {
        FakeNreplServer server = new FakeNreplServer();
        var ops = new HashSet<>(server.operations);
        ops.addAll(List.of("cider/inspect-push", "cider/inspect-pop"));
        server.operations = Set.copyOf(ops);
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null, server)) {
            evalDefnAt(f, 2);
            f.run(ClojureSourceCommands::inspectLastResult);
            // *1 must name the defn's value, so it cannot overtake the eval waiting for setup.
            done(f.server, tooling(f.server, NS), "nil");
            Map<String, Object> defn = fileEval(f.server, "(defn f [] 1)");
            Map<String, Object> inspect = f.server.next("eval");
            assertEquals("*1", inspect.get("code"));
            assertEquals("true", inspect.get("inspect"));
            assertEquals(FakeNreplServer.USER, inspect.get("session"));
            assertNull(inspect.get("ns"), "*1 is the user session's own history, never scoped");
            done(f.server, defn, "#'app.core/f");
            f.server.send(FakeNreplServer.reply(inspect, Map.of("status", List.of("done"))));
            f.awaitStatus("Inspector: The server returned no inspector rendering");
            f.assertNoEarlierEval();
        }
    }

    @Test
    void editingDuringAnExpansionInterruptsItOnTheToolingSession(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/demo.clj", "(when true (+ 2 3))\n", null)) {
            f.caret(0, 1);
            f.run(ClojureMacroexpansion::expand);
            Map<String, Object> probe = f.server.next("eval");
            assertEquals("true", probe.get("code"));
            done(f.server, probe, "true");
            Map<String, Object> expansion = f.server.next("eval");
            assertEquals(FakeNreplServer.TOOL, expansion.get("session"));
            assertTrue(((String) expansion.get("code")).contains("(clojure.core/macroexpand f)"));
            // A never-ending expansion would otherwise hold every later tooling request.
            // A typed key runs through the dispatcher, which tells view watchers after the edit.
            f.run(() -> f.harness.keys("x"));
            Map<String, Object> interrupt = f.server.next("interrupt");
            assertEquals(expansion.get("id"), interrupt.get("interrupt-id"));
            assertEquals(FakeNreplServer.TOOL, interrupt.get("session"));
            f.assertNoEarlierEval();
        }
    }

    /** The extension's own registrations, so a missing or mistyped command fails the key tests. */
    private static void registerEvalCommands() throws Exception {
        var context = (org.armedbear.j.extension.ExtensionContext) java.lang.reflect.Proxy.newProxyInstance(
                ClojureExtension.class.getClassLoader(), new Class<?>[] {org.armedbear.j.extension.ExtensionContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "registerCommand" -> {
                        org.armedbear.j.CommandTable.registerCommand((String) args[0], (Class<?>) args[1], (String) args[2]);
                        if (args.length == 4)
                            org.armedbear.j.CommandTable.registerCommand((String) args[3], (Class<?>) args[1], (String) args[2]);
                        yield null;
                    }
                    case "getClassLoader" -> ClojureExtension.class.getClassLoader();
                    case "getPreferences" -> Editor.preferences();
                    default -> throw new AssertionError("unexpected extension registration: " + method.getName());
                });
        Field runtime = ClojureExtension.class.getDeclaredField("runtime");
        runtime.setAccessible(true);
        Object previous = runtime.get(null);
        ClojureExtension extension = new ClojureExtension();
        try {
            extension.initialize(context);
        } finally {
            extension.shutdown();
            runtime.set(null, previous);
        }
    }

    private static String evaluated(Fixture f) throws Exception {
        Map<String, Object> eval = f.server.next("eval");
        done(f.server, eval, "nil");
        return (String) eval.get("code");
    }

    // A local leader can contain whitespace without splitting the mode table's key column.
    @Test
    void vimLocalLeaderBindingsSendTheCurrentFormRootFormAndVisibleSelection(@TempDir Path directory)
            throws Exception {
        registerEvalCommands();
        String defn = "(defn f []\n  (+ 1 2))";
        try (Fixture f = new Fixture(directory, "src/keys.clj", defn + "\n(inc 3)(dec 4)\n", null)) {
            f.run(() -> f.harness.vim("let mapleader = \";\"\nlet maplocalleader = \"  \"  \" two spaces\n"));
            try {
                f.caret(1, 3);
                f.run(() -> f.harness.keys("<Space><Space>ee"));
                assertEquals("(+ 1 2)", evaluated(f), "the innermost form under the cursor");
                f.run(() -> f.harness.keys("<Space><Space>er"));
                assertEquals("(defn f []\n  (+ 1 2))", evaluated(f), "the root form");
                f.run(() -> f.harness.keys("v4l<Space><Space>E"));
                assertEquals("+ 1 2", evaluated(f), "the selection with the character under the cursor");
                assertNull(f.editor().getMark(), "visual mode ends with the eval");
                for (String motion : List.of("%", ")")) {
                    f.caret(0, 0);
                    f.run(() -> f.harness.keys("v" + motion + "<Space><Space>E"));
                    assertEquals(defn, evaluated(f), "include both closes but not the newline after v" + motion);
                }
                f.caret(2, 0);
                f.run(() -> f.harness.keys("v)<Space><Space>E"));
                assertEquals("(inc 3)", evaluated(f), "do not take the next form's opener");
                // The mode's bindings sit beside vim's own keys, not over them.
                f.caret(1, 3);
                f.run(() -> f.harness.keys("x"));
                assertEquals("  ( 1 2))", f.buffer().getLine(1).getText());
                f.assertNoEarlierEval();
            } finally {
                org.armedbear.j.vim.VimKeyMap.reset();
            }
        }
    }

    // Lisp mode's Ctrl Alt bindings, in j's own editing.
    @Test
    void simpleModeBindingsFollowLispMode(@TempDir Path directory) throws Exception {
        registerEvalCommands();
        try (Fixture f = new Fixture(directory, "src/keys.clj", "(defn f []\n  (+ 1 2))\n", null)) {
            f.caret(1, 3);
            f.run(() -> f.harness.keys("<C-A-x>"));
            assertEquals("(defn f []\n  (+ 1 2))", evaluated(f), "Ctrl Alt X: the top-level form");
            f.caret(1, 9);
            f.run(() -> f.harness.keys("<C-A-e>"));
            assertEquals("(+ 1 2)", evaluated(f), "Ctrl Alt E: the form before the caret");
            f.run(() -> {
                f.editor().setMark(new Position(f.buffer().getLine(1), 3));
                f.harness.keys("<C-A-r>");
            });
            assertEquals("+ 1 2)", evaluated(f), "Ctrl Alt R: mark to caret, exactly");
            f.assertNoEarlierEval();
        }
    }

    @Test
    void evalDefnSendsExactTopLevelFormWithCapturedContextAndQuickStatus(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/demo.clj", DEFN_SOURCE, null)) {
            // Caret inside the discarded (debug): the live defn is sent whole,
            // discard syntax and all, for the server's reader to drop.
            f.caret(3, 6);
            f.run(ClojureSourceCommands::evalDefn);
            // An edit after dispatch cannot change what was captured.
            f.run(() -> f.buffer().setText("(replaced)"));
            Map<String, Object> eval = f.server.next("eval");
            assertEquals("(defn f []\n  #_(debug)\n  (work))", eval.get("code"));
            assertEquals(3L, eval.get("line"));
            assertEquals(1L, eval.get("column"), "0-based editor column 0 is nREPL column 1");
            assertEquals(f.buffer().getFile().canonicalPath(), eval.get("file"));
            assertEquals("start-user", eval.get("ns"), "the session's current namespace, captured at invocation");
            assertEquals(FakeNreplServer.USER, eval.get("session"));
            f.server.send(FakeNreplServer.reply(eval, Map.of("value", "#'demo/f", "status", List.of("done"))));
            f.awaitStatus("[clj] demo.clj:3 => #'demo/f");
        }
    }

    @Test
    void sourceEvalDuringConnectWaitsForHandshakeAndIgnoresEditorSwitch(@TempDir Path directory) throws Exception {
        FakeNreplServer server = new FakeNreplServer(false);
        try (Fixture f = new Fixture(directory, "src/demo.clj", DEFN_SOURCE, null, server, false)) {
            assertEquals(NreplSession.State.CONNECTING, f.session.state());
            f.caret(2, 1);
            f.run(ClojureSourceCommands::evalDefn);
            assertTrue(f.status().contains("waiting for connection"), f.status());
            String path = f.buffer().getFile().canonicalPath();
            // Edit the source and switch the editor to another project file
            // while the connection is still pending.
            Path other = directory.resolve("src/other.clj");
            Files.writeString(other, "(other)\n");
            f.run(() -> {
                f.buffer().setText("(changed)");
                Buffer elsewhere = new Buffer(File.getInstance(other.toString()));
                elsewhere.setText("(other)\n");
                f.harness.showBuffer(elsewhere);
            });
            completeHandshake(server);
            Map<String, Object> eval = server.next("eval");
            assertEquals("(defn f []\n  #_(debug)\n  (work))", eval.get("code"), "captured before the switch");
            assertEquals(path, eval.get("file"));
            assertEquals(3L, eval.get("line"));
            assertEquals(1L, eval.get("column"));
            assertEquals("start-user", eval.get("ns"), "the captured session's own namespace, never invented");
            assertEquals(FakeNreplServer.USER, eval.get("session"));
            server.send(FakeNreplServer.reply(eval, Map.of("value", "#'demo/f", "status", List.of("done"))));
            f.awaitStatus("[clj] demo.clj:3 => #'demo/f");
        }
    }

    private static void completeHandshake(FakeNreplServer server) throws Exception {
        completeHandshake(server, "start-user");
    }

    /** With {@code userNamespace} null, the user session's describe names no current namespace. */
    private static void completeHandshake(FakeNreplServer server, String userNamespace) throws Exception {
        Map<String, Object> userClone = server.next("clone");
        Map<String, Object> toolClone = server.next("clone");
        server.send(FakeNreplServer.reply(userClone,
                Map.of("new-session", FakeNreplServer.USER, "status", List.of("done"))));
        server.send(FakeNreplServer.reply(toolClone,
                Map.of("new-session", FakeNreplServer.TOOL, "status", List.of("done"))));
        Map<String, Object> ops = new HashMap<>();
        for (String operation : server.operations)
            ops.put(operation, Map.of());
        for (int i = 0; i < 2; ++i) {
            Map<String, Object> describe = server.next("describe");
            String namespace = FakeNreplServer.USER.equals(describe.get("session")) ? userNamespace : "start-tool";
            server.send(FakeNreplServer.reply(describe, namespace == null
                    ? Map.of("ops", ops, "status", List.of("done"))
                    : Map.of("ops", ops, "aux", Map.of("current-ns", namespace), "status", List.of("done"))));
        }
    }

    @Test
    void initializersKeepInvocationOrderAcrossHandshake(@TempDir Path directory) throws Exception {
        FakeNreplServer server = new FakeNreplServer(false);
        try (Fixture f = new Fixture(directory, "src/app/core.clj", NS, null, server, false)) {
            f.run(ClojureSourceCommands::initializeNamespace);
            String edited = "(ns app.core (:require [clojure.string :as s]))";
            f.run(() -> {
                f.buffer().setText(edited);
                f.caret(0, 1); // setText replaces the harness's Line objects.
                ClojureSourceCommands.initializeNamespace();
            });
            completeHandshake(server);
            done(server, tooling(server, NS), "nil");
            done(server, tooling(server, edited), "nil");
            f.awaitStatus("app.core: namespace ready");
        }
    }

    @Test
    void evalDefnSelectsCommentChildAndRefusesTopLevelDiscard(@TempDir Path directory) throws Exception {
        String text = "#_(defn g [] 1)\n(comment\n  (inc 4)\n  (dec 5))\n";
        try (Fixture f = new Fixture(directory, "src/c.clj", text, null)) {
            f.caret(0, 5);
            f.run(ClojureSourceCommands::evalDefn);
            assertTrue(f.status().contains("discarded"), f.status());
            f.assertNoEarlierEval();
            f.caret(3, 3);
            f.run(ClojureSourceCommands::evalDefn);
            Map<String, Object> eval = f.server.next("eval");
            assertEquals("(dec 5)", eval.get("code"));
            assertEquals(4L, eval.get("line"));
            assertEquals(3L, eval.get("column"));
            f.server.send(FakeNreplServer.reply(eval, Map.of("value", "4", "status", List.of("done"))));
            f.awaitStatus("=> 4");
        }
    }

    @Test
    void evalLastExpressionSendsPrecedingFormWithPrefixesNotResult(@TempDir Path directory) throws Exception {
        String text = "(+ 1 2) @(atom 3) ; trailing\n";
        try (Fixture f = new Fixture(directory, "src/l.clj", text, null)) {
            f.caret(0, text.length() - 1);
            f.run(ClojureSourceCommands::evalLastExpression);
            Map<String, Object> eval = f.server.next("eval");
            assertEquals("@(atom 3)", eval.get("code"));
            assertEquals(1L, eval.get("line"));
            assertEquals(9L, eval.get("column"));
            f.server.send(FakeNreplServer.reply(eval, Map.of("value", "3", "status", List.of("done"))));
            f.awaitStatus("=> 3");
            // A discarded immediate predecessor is refused, not skipped.
            f.run(() -> f.buffer().setText("(keep) #_(drop)"));
            f.caret(0, "(keep) #_(drop)".length());
            f.run(ClojureSourceCommands::evalLastExpression);
            assertTrue(f.status().contains("discarded"), f.status());
            f.assertNoEarlierEval();
        }
    }

    @Test
    void evalRegionSendsSelectionExactlyAndRefusesNoSelection(@TempDir Path directory) throws Exception {
        String text = "(a)\n  (b #_c\n   d)\n";
        try (Fixture f = new Fixture(directory, "src/r.clj", text, null)) {
            f.caret(1, 2);
            f.run(ClojureSourceCommands::evalRegion);
            assertTrue(f.status().contains("region"), f.status());
            f.assertNoEarlierEval();
            f.run(() -> {
                f.editor().setMark(new Position(f.buffer().getLine(1), 2));
                f.editor().setDot(f.buffer().getLine(2), 5);
                ClojureSourceCommands.evalRegion();
            });
            Map<String, Object> eval = f.server.next("eval");
            assertEquals("(b #_c\n   d)", eval.get("code"), "region keeps discard syntax verbatim");
            assertEquals(2L, eval.get("line"));
            assertEquals(3L, eval.get("column"));
            f.server.send(FakeNreplServer.reply(eval, Map.of("value", "nil", "status", List.of("done"))));
        }
    }

    @Test
    void loadFileSendsWholeBufferThroughLoadFileWithPathAndName(@TempDir Path directory) throws Exception {
        String text = "(ns demo) ; header\n#_(skip)\n(def x 1)\n";
        try (Fixture f = new Fixture(directory, "src/demo.clj", text, null)) {
            f.run(ClojureSourceCommands::loadFile);
            Map<String, Object> load = f.server.next("load-file");
            // The buffer's text is the whole buffer; j's model carries no final newline.
            assertEquals("(ns demo) ; header\n#_(skip)\n(def x 1)", load.get("file"));
            assertEquals(f.buffer().getFile().canonicalPath(), load.get("file-path"));
            assertEquals("demo.clj", load.get("file-name"));
            assertEquals(FakeNreplServer.USER, load.get("session"));
            f.server.send(FakeNreplServer.reply(load, Map.of("value", "#'demo/x", "status", List.of("done"))));
            f.awaitStatus("[clj] Load demo.clj => #'demo/x");
            f.assertNoEarlierEval();
        }
    }

    @Test
    void loadFileWithoutAdvertisedOperationReportsAndSendsNothing(@TempDir Path directory) throws Exception {
        FakeNreplServer server = new FakeNreplServer();
        server.operations = Set.of("clone", "describe", "eval", "stdin", "interrupt", "close");
        try (Fixture f = new Fixture(directory, "src/demo.clj", "(def x 1)\n", null, server)) {
            f.run(ClojureSourceCommands::loadFile);
            assertTrue(f.status().contains("load-file"), f.status());
            f.assertNoEarlierEval();
        }
    }

    @Test
    void cljsSourceIsRefusedBeforeDispatchForEvalAndLoad(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app.cljs", "(defn f [] 1)\n", null)) {
            f.caret(0, 1);
            f.run(ClojureSourceCommands::evalDefn);
            f.awaitStatus("ClojureScript");
            f.run(ClojureSourceCommands::loadFile);
            f.awaitStatus("ClojureScript");
            f.assertNoEarlierEval();
        }
    }

    @Test
    void cljcSourceEvaluatesInTheClojureSession(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/shared.cljc", "(defn f [] #?(:clj 1 :cljs 2))\n", null)) {
            f.caret(0, 1);
            f.run(ClojureSourceCommands::evalDefn);
            Map<String, Object> eval = f.server.next("eval");
            assertEquals("(defn f [] #?(:clj 1 :cljs 2))", eval.get("code"));
            f.server.send(FakeNreplServer.reply(eval, Map.of("value", "#'user/f", "status", List.of("done"))));
            f.awaitStatus("[clj]");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void queuedCljcSourceIsNotSentToTheJvmAfterSwitchingToCljs(boolean load, @TempDir Path directory)
            throws Exception {
        try (Fixture f = new Fixture(directory, "src/shared.cljc", APP_SOURCE, null)) {
            f.caret(2, 1);
            if (load) {
                f.run(ClojureSourceCommands::initializeNamespace);
                f.run(ClojureSourceCommands::loadFile);
            } else
                f.run(ClojureSourceCommands::evalDefn);
            Map<String, Object> setup = tooling(f.server, NS);
            f.run(() -> ClojureSourceCommands.setBufferDialect("cljs"));
            done(f.server, setup, "nil");
            f.awaitStatus("not sent; shared.cljc now evaluates as cljs");
            f.server.assertQuiet(100);
        }
    }

    @Test
    void cljcBufferSetToCljsEvaluatesOnTheSelectedBuildAndDropsAResultAfterSwitchingBack(@TempDir Path directory)
            throws Exception {
        FakeNreplServer server = new FakeNreplServer();
        var ops = new HashSet<>(server.operations);
        ops.add("shadow-remote-init");
        server.operations = Set.copyOf(ops);
        String source = "(ns app.shared)\n\n(defn f [] #?(:clj 1 :cljs 2))\n";
        try (Fixture f = new Fixture(directory, "src/shared.cljc", source, null, server)) {
            f.run(() -> ClojureSourceCommands.setBufferDialect("cljs"));
            f.awaitStatus("shared.cljc evaluates as cljs");
            evalDefnAt(f, 2);
            f.awaitStatus("cljSelectCljsBuild");
            f.assertNoEarlierEval();
            f.run(() -> ClojureSourceCommands.selectCljsBuild("app"));
            Map<String, Object> select = server.next("eval");
            assertEquals("(shadow.cljs.devtools.api/nrepl-select :app)", select.get("code"));
            String cljs = (String) select.get("session");
            assertNotEquals(FakeNreplServer.USER, cljs);
            done(server, select, "[:selected :app]");
            f.awaitStatus("CLJS build :app selected");
            // No JVM namespace setup: the first eval the server sees is the form, on the CLJS session.
            evalDefnAt(f, 2);
            Map<String, Object> eval = server.next("eval");
            assertEquals(cljs, eval.get("session"));
            assertEquals("app.shared", eval.get("ns"));
            assertEquals("(defn f [] #?(:clj 1 :cljs 2))", eval.get("code"));
            done(server, eval, "#'app.shared/f");
            f.awaitStatus("[cljs] shared.cljc:3 => #'app.shared/f");
            evalDefnAt(f, 2);
            Map<String, Object> timedOut = server.next("eval");
            server.send(FakeNreplServer.reply(timedOut, Map.of("err", "Timeout while waiting for result.\n",
                    "status", List.of("done"))));
            f.awaitStatus("cljLoadFile first");
            assertTrue(f.status().contains("[cljs] shared.cljc:3: Timeout while waiting for result."), f.status());
            // A region can produce a value before the dialect switches.
            f.run(() -> {
                f.editor().setDot(f.buffer().getLine(2), f.buffer().getLine(2).length());
                f.editor().setMark(new Position(f.buffer().getFirstLine(), 0));
                ClojureSourceCommands.evalRegion();
            });
            Map<String, Object> region = server.next("eval");
            server.send(FakeNreplServer.reply(region, Map.of("value", "FIRSTVALUE")));
            var console = f.runtime.replConsole(f.key).orElseThrow();
            await(() -> console.getText().lines().anyMatch("FIRSTVALUE"::equals), "the first region value");
            f.run(() -> ClojureSourceCommands.setBufferDialect("clj"));
            done(server, region, "DISCARDME");
            f.awaitStatus("result discarded; shared.cljc now evaluates as clj");
            assertFalse(console.getText().lines().anyMatch("DISCARDME"::equals));

            f.run(() -> ClojureSourceCommands.setBufferDialect("cljs"));
            // Switching the buffer back to clj while a CLJS result is due discards that result.
            evalDefnAt(f, 2);
            Map<String, Object> late = server.next("eval");
            assertEquals(cljs, late.get("session"));
            f.run(() -> ClojureSourceCommands.setBufferDialect("clj"));
            done(server, late, "2");
            f.awaitStatus("result discarded; shared.cljc now evaluates as clj");
            // Discarded in the session, as a replaced build's result is: the REPL never shows it either.
            List<String> transcript = f.runtime.replConsole(f.key).orElseThrow().getText().lines().toList();
            assertTrue(transcript.contains("#'app.shared/f"), "an earlier value is there: " + transcript);
            assertFalse(transcript.contains("2"), "the discarded value is not: " + transcript);
            evalDefnAt(f, 2);
            Map<String, Object> setup = server.next("eval");
            assertEquals(FakeNreplServer.TOOL, setup.get("session"), "clj source sets up its JVM namespace");
            assertEquals("(ns app.shared)", setup.get("code"));
            done(server, setup, "nil");
            Map<String, Object> jvm = server.next("eval");
            assertEquals(FakeNreplServer.USER, jvm.get("session"));
            done(server, jvm, "#'app.shared/f");
            f.awaitStatus("[clj] shared.cljc:3 => #'app.shared/f");
        }
    }

    @Test
    void queuedCljsEvalAndLoadCannotRunOnAReplacementBuild(@TempDir Path directory) throws Exception {
        FakeNreplServer server = new FakeNreplServer();
        var ops = new HashSet<>(server.operations);
        ops.add("shadow-remote-init");
        server.operations = Set.copyOf(ops);
        try (Fixture f = new Fixture(directory, "src/shared.cljc", APP_SOURCE, null, server)) {
            var app = f.session.selectCljsBuild("app");
            done(server, server.next("eval"), "[:selected :app]");
            app.toCompletableFuture().get(5, TimeUnit.SECONDS);

            evalDefnAt(f, 2);
            var gate = tooling(server, NS);
            f.run(() -> {
                ClojureSourceCommands.setBufferDialect("cljs");
                ClojureSourceCommands.evalDefn();
                ClojureSourceCommands.loadFile();
            });
            var other = f.session.selectCljsBuild("other");
            var select = server.next("eval");
            assertEquals("(shadow.cljs.devtools.api/nrepl-select :other)", select.get("code"));
            done(server, select, "[:selected :other]");
            other.toCompletableFuture().get(5, TimeUnit.SECONDS);
            done(server, gate, "nil");

            f.awaitStatus("Load shared.cljc: The CLJS build selection changed");
            // Neither queued operation reached the wire. Retiring the old clone is allowed.
            for (Map<String, Object> sent; (sent = server.poll(10)) != null;)
                assertFalse(Set.of("eval", "load-file").contains(sent.get("op")), sent.toString());
        }
    }

    @Test
    void cljcLoadOnTheSelectedBuildDropsItsResultAfterSwitchingToClj(@TempDir Path directory) throws Exception {
        FakeNreplServer server = new FakeNreplServer();
        var ops = new HashSet<>(server.operations);
        ops.add("shadow-remote-init");
        server.operations = Set.copyOf(ops);
        try (Fixture f = new Fixture(directory, "src/shared.cljc", "(ns app.shared)\n\n(def x 1)\n", null, server)) {
            f.run(() -> ClojureSourceCommands.setBufferDialect("cljs"));
            f.run(() -> ClojureSourceCommands.selectCljsBuild("app"));
            Map<String, Object> select = server.next("eval");
            String cljs = (String) select.get("session");
            done(server, select, "[:selected :app]");
            f.awaitStatus("CLJS build :app selected");
            f.run(ClojureSourceCommands::loadFile);
            Map<String, Object> load = server.next("load-file");
            assertEquals(cljs, load.get("session"));
            done(server, load, "LOADED");
            f.awaitStatus("[cljs] Load shared.cljc => LOADED");
            f.run(ClojureSourceCommands::loadFile);
            Map<String, Object> late = server.next("load-file");
            assertEquals(cljs, late.get("session"));
            f.run(() -> ClojureSourceCommands.setBufferDialect("clj"));
            done(server, late, "LOADVALUE");
            f.awaitStatus("[cljs] Load shared.cljc: result discarded; shared.cljc now evaluates as clj");
            String transcript = f.runtime.replConsole(f.key).orElseThrow().getText();
            assertTrue(transcript.contains("LOADED"), "an earlier load's value is there: " + transcript);
            assertFalse(transcript.contains("LOADVALUE"), "the discarded value is not: " + transcript);
        }
    }

    @Test
    void cljcLoadOnTheJvmDropsItsResultAfterSwitchingToCljs(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/shared.cljc", "(ns app.shared)\n\n(def x 1)\n", null)) {
            f.run(ClojureSourceCommands::loadFile);
            Map<String, Object> load = f.server.next("load-file");
            assertEquals(FakeNreplServer.USER, load.get("session"));
            done(f.server, load, "LOADED");
            f.awaitStatus("[clj] Load shared.cljc => LOADED");
            f.run(ClojureSourceCommands::loadFile);
            Map<String, Object> late = f.server.next("load-file");
            assertEquals(FakeNreplServer.USER, late.get("session"));
            f.run(() -> ClojureSourceCommands.setBufferDialect("cljs"));
            done(f.server, late, "LOADVALUE");
            f.awaitStatus("[clj] Load shared.cljc: result discarded; shared.cljc now evaluates as cljs");
            String transcript = f.runtime.replConsole(f.key).orElseThrow().getText();
            assertTrue(transcript.contains("LOADED"), "an earlier load's value is there: " + transcript);
            assertFalse(transcript.contains("LOADVALUE"), "the discarded value is not: " + transcript);
        }
    }

    @Test
    void switchCapableUnknownSessionBlocksUntilDeclaredAndDeclarationLastsOneRequest(@TempDir Path directory)
            throws Exception {
        try (Fixture f = new Fixture(directory, "src/demo.clj", DEFN_SOURCE, null)) {
            f.run(() -> ClojureSourceCommands.setRuntimeProfile("switch-capable"));
            assertEquals(Dialect.UNKNOWN, f.session.dialect(NreplSession.Role.USER));
            assertTrue(f.runtime.isCurrent(f.key, f.session), "profile change must not reconnect");
            f.caret(2, 1);
            f.run(ClojureSourceCommands::evalDefn);
            f.awaitStatus("cljVerifySession");
            assertTrue(f.status().contains("cljSetSessionDialect"), f.status());
            f.run(ClojureSourceCommands::loadFile);
            f.awaitStatus("cljSetSessionDialect");
            f.assertNoEarlierEval();

            f.run(ClojureSourceCommands::verifySession);
            assertTrue(f.status().contains("cljSetSessionDialect"), f.status());

            f.run(() -> ClojureSourceCommands.setSessionDialect("clj"));
            assertEquals(Dialect.CLJ, f.session.dialect(NreplSession.Role.USER));
            f.run(ClojureSourceCommands::evalDefn);
            Map<String, Object> eval = f.server.next("eval");
            assertEquals("(defn f []\n  #_(debug)\n  (work))", eval.get("code"));
            // A switch-capable session's request may change the evaluator: the
            // declaration is consumed at dispatch.
            assertEquals(Dialect.UNKNOWN, f.session.dialect(NreplSession.Role.USER));
            f.server.send(FakeNreplServer.reply(eval, Map.of("value", "#'demo/f", "status", List.of("done"))));
            f.awaitStatus("[clj] demo.clj:3");
            f.run(ClojureSourceCommands::evalDefn);
            f.awaitStatus("cljVerifySession");
            f.assertNoEarlierEval();
        }
    }

    @Test
    void sourceEvalRequestingInputOpensRawPromptAndCompletesAfterStdin(@TempDir Path directory) throws Exception {
        String text = "(comment\n  (read-line))\n";
        try (Fixture f = new Fixture(directory, "src/demo.clj", text, null)) {
            ClojureReplBuffer repl = f.runtime.replConsole(f.key).orElseThrow();
            repl.setMode(org.armedbear.j.mode.clojure.ClojureReplMode.create(90720));
            f.harness.showBuffer(repl);
            await(() -> repl.hasLiveInput(), "ready prompt");
            SwingUtilities.invokeAndWait(() -> {
                Editor editor = f.editor();
                editor.setDot(repl.promptLine(), repl.promptOrigin());
                editor.insertString("(half-typed");
            });
            f.harness.showBuffer(f.buffer());
            f.caret(1, 4);
            f.run(ClojureSourceCommands::evalDefn);
            Map<String, Object> eval = f.server.next("eval");
            assertEquals("(read-line)", eval.get("code"));
            f.server.send(FakeNreplServer.reply(eval, Map.of("status", List.of("need-input"))));
            // The source eval's need-input must open the raw prompt: the
            // session is blocked on stdin until it is answered. The half-typed
            // code prompt is committed to the transcript, not orphaned with
            // live undo records.
            await(() -> repl.hasLiveInput()
                    && repl.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN,
                    "raw stdin prompt for the source eval");
            StringBuilder transcript = new StringBuilder();
            for (org.armedbear.j.Line line = repl.getFirstLine(); line != null; line = line.next())
                transcript.append(line.getText()).append('\n');
            assertTrue(transcript.toString().contains("(half-typed"),
                    "half-typed code committed before the raw prompt: " + transcript);
            f.harness.showBuffer(repl);
            // Insert through the buffer, like restoreRawInput does: the
            // editor's caret column is stale from the committed half-typed
            // line, and editor.insertString would fillToCaret and pad the
            // raw prompt with spaces first.
            SwingUtilities.invokeAndWait(() -> {
                repl.withWriteLock(() -> repl.insertString(
                        new org.armedbear.j.Position(repl.promptLine(), repl.promptOrigin()), "hello"));
                f.editor().setDot(repl.promptLine(), repl.promptOrigin() + "hello".length());
                f.editor().executeCommand("replEnter");
            });
            Map<String, Object> input = f.server.next("stdin");
            assertEquals("hello\n", input.get("stdin"));
            f.server.send(FakeNreplServer.reply(input, Map.of("status", List.of("done"))));
            f.server.send(FakeNreplServer.reply(eval, Map.of("value", "\"hello\"", "status", List.of("done"))));
            f.awaitStatus("=> \"hello\"");
        }
    }

    @Test
    void declarationRejectsUnknownAndVerificationReportsClassifiedSession(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/demo.clj", DEFN_SOURCE, null)) {
            f.run(ClojureSourceCommands::verifySession);
            assertTrue(f.status().contains("clj"), f.status());
            f.run(() -> ClojureSourceCommands.setSessionDialect("unknown"));
            assertTrue(f.status().contains("use clj or cljs"), f.status());
            assertEquals(Dialect.CLJ, f.session.dialect(NreplSession.Role.USER));
            f.run(() -> ClojureSourceCommands.setRuntimeProfile("bogus"));
            assertTrue(f.status().contains("auto, clj or switch-capable"), f.status());
        }
    }

    @Test
    void runtimeProfilePersistsPerProjectAndEndpointAndAppliesOnReconnect(@TempDir Path directory) throws Exception {
        RuntimeProfileStore store = new RuntimeProfileStore(directory.resolve("state/profiles"));
        Path project = Files.createDirectories(directory.resolve("project"));
        try (Fixture f = new Fixture(project, "src/demo.clj", DEFN_SOURCE, store)) {
            NreplConnection.Endpoint endpoint = f.server.endpoint();
            f.run(() -> ClojureSourceCommands.setRuntimeProfile("switch-capable"));
            assertEquals(RuntimeProfile.SWITCH_CAPABLE, store.get(f.key, endpoint).orElseThrow());
            assertTrue(store.get(f.key, new NreplConnection.Endpoint("127.0.0.1", endpoint.port() == 1 ? 2 : 1))
                    .isEmpty(), "profile is keyed by endpoint");
            assertTrue(store.get("other-project", endpoint).isEmpty(), "profile is keyed by project");
            assertEquals(RuntimeProfile.SWITCH_CAPABLE, f.runtime.storedProfile(f.key, endpoint));
            f.runtime.disconnect(f.key);
            try (FakeNreplServer again = new FakeNreplServer()) {
                // A fresh endpoint has no stored profile: classified on its own.
                NreplSession fresh = f.runtime.connect(f.key, again.endpoint());
                fresh.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertEquals(RuntimeProfile.AUTO, fresh.runtimeProfile());
                assertEquals(Dialect.CLJ, fresh.dialect(NreplSession.Role.USER));
                f.runtime.disconnect(f.key);
            }
            // An explicit connect profile overrides the stored one and the
            // shadow provenance reaches the session.
            try (FakeNreplServer shadow = new FakeNreplServer()) {
                NreplSession classified = f.runtime.connect(f.key, shadow.endpoint(), RuntimeProfile.CLJ,
                        EndpointSource.SHADOW_PORT_FILE);
                classified.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertEquals(RuntimeProfile.CLJ, classified.runtimeProfile());
                assertEquals(EndpointSource.SHADOW_PORT_FILE, classified.endpointSource());
                assertEquals(Dialect.CLJ, classified.dialect(NreplSession.Role.USER));
                f.runtime.disconnect(f.key);
            }
            store.put(f.key, endpoint, RuntimeProfile.AUTO);
            assertTrue(store.get(f.key, endpoint).isEmpty(), "auto restores the default by removing the entry");
        }
    }

    @Test
    void storedProfileSurvivesANewStoreInstance(@TempDir Path directory) throws Exception {
        Path path = directory.resolve("profiles");
        NreplConnection.Endpoint endpoint = new NreplConnection.Endpoint("127.0.0.1", 7888);
        new RuntimeProfileStore(path).put("/p", endpoint, RuntimeProfile.CLJ);
        assertEquals(RuntimeProfile.CLJ, new RuntimeProfileStore(path).get("/p", endpoint).orElseThrow());
        // Loopback spellings name the same endpoint: a profile saved under one
        // is found under the others, matching ClojureConnect.isLoopback.
        new RuntimeProfileStore(path).put("/p", new NreplConnection.Endpoint("localhost", 7888),
                RuntimeProfile.SWITCH_CAPABLE);
        assertEquals(RuntimeProfile.SWITCH_CAPABLE, new RuntimeProfileStore(path).get("/p", endpoint).orElseThrow());
        Files.writeString(path, "\\u00zz broken");
        assertTrue(new RuntimeProfileStore(path).get("/p", endpoint).isEmpty(), "an unreadable store reads as auto");
    }

    @Test
    void replPromptShowsClassifiedDialectAndReconnectClearsIt() throws Exception {
        ClojureReplBuffer repl = new ClojureReplBuffer("dialect-prompt");
        repl.setMode(ClojureReplMode.create(90710));
        try {
            repl.showPrompt("user");
            assertEquals("user=> ", repl.promptLine().getText(), "no classification yet: plain prompt");
            repl.handleEvent(dialect("clj"));
            repl.handleEvent(dialect("unknown"));
            Set<String> lines = new HashSet<>();
            for (org.armedbear.j.Line line = repl.getFirstLine(); line != null; line = line.next())
                lines.add(line.getText());
            assertTrue(lines.contains("(session dialect: unknown)"), "idle prompt gets a transcript note: " + lines);
            repl.commitInputAsTranscript();
            repl.showPrompt("demo");
            assertEquals("demo [unknown]=> ", repl.promptLine().getText());
            assertEquals(Dialect.UNKNOWN, repl.sessionDialect());
            repl.sessionReplaced();
            assertNull(repl.sessionDialect(), "a reconnect never carries the old session's dialect");
            // The code prompt survives the reconnect; the new session's
            // classification is noted above it rather than lost.
            // The first live prompt already noted clj once (classification
            // arrived after it was shown); the reconnect adds a second note.
            repl.observeDialect(Dialect.CLJ);
            int notes = 0;
            for (org.armedbear.j.Line line = repl.getFirstLine(); line != null; line = line.next())
                if (line.getText().equals("(session dialect: clj)"))
                    ++notes;
            assertEquals(2, notes, "reconnected prompt notes the new session's dialect");
        } finally {
            repl.dispose();
        }
    }

    @Test
    void connectedReplPromptCarriesSessionDialect(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/demo.clj", DEFN_SOURCE, null)) {
            ClojureReplBuffer repl = f.runtime.replConsole(f.key).orElseThrow();
            await(() -> repl.hasLiveInput() && repl.promptLine().getText().equals("start-user [clj]=> "),
                    "prompt with dialect");
        }
    }

    private static NreplSession.Event dialect(String label) {
        return new NreplSession.Event("c", FakeNreplServer.USER, null, NreplSession.Role.USER,
                NreplSession.Kind.DIALECT, label, false);
    }

    // ------------------------------------------------------------------
    // Namespace setup
    // ------------------------------------------------------------------

    /** The next eval, asserted to be setup on the tooling session with an explicit user namespace. */
    private static Map<String, Object> tooling(FakeNreplServer server, String code) throws Exception {
        return tooling(server, code, FakeNreplServer.TOOL);
    }

    /** {@link #tooling} on the tooling session {@code toolSession}, a replacement included. */
    private static Map<String, Object> tooling(FakeNreplServer server, String code, String toolSession)
            throws Exception {
        Map<String, Object> eval = server.next("eval");
        assertEquals(toolSession, eval.get("session"), "setup runs on the tooling session: " + eval);
        assertEquals(code, eval.get("code"));
        assertEquals("user", eval.get("ns"), "setup never inherits the user session's namespace");
        return eval;
    }

    /** The next eval, asserted to be the user-session file eval with the file's explicit namespace. */
    private static Map<String, Object> fileEval(FakeNreplServer server, String code) throws Exception {
        Map<String, Object> eval = server.next("eval");
        assertEquals(FakeNreplServer.USER, eval.get("session"), "file evals run on the user session: " + eval);
        assertEquals(code, eval.get("code"));
        assertEquals("app.core", eval.get("ns"), "the file's namespace, explicitly");
        return eval;
    }

    private static void done(FakeNreplServer server, Map<String, Object> request, String value) throws Exception {
        server.send(FakeNreplServer.reply(request, Map.of("value", value, "status", List.of("done"))));
    }

    private static void evalDefnAt(Fixture f, int line) throws Exception {
        f.caret(line, 1);
        f.run(ClojureSourceCommands::evalDefn);
    }

    /** Bootstraps app.core and evaluates f once, leaving READY evidence. */
    private static void initialize(Fixture f) throws Exception {
        evalDefnAt(f, 2);
        done(f.server, tooling(f.server, NS), "nil");
        done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
        f.awaitStatus("=> #'app.core/f");
    }

    @Test
    void switchNamespaceSetsUpThenSendsAnUnscopedInNs(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            ClojureReplBuffer repl = f.runtime.replConsole(f.key).orElseThrow();
            await(() -> "start-user".equals(repl.currentNamespace()), "REPL namespace observed at handshake");
            f.caret(2, 1);
            f.run(ClojureSourceCommands::switchNamespace);
            done(f.server, tooling(f.server, NS), "nil");
            Map<String, Object> eval = f.server.next("eval");
            assertEquals(FakeNreplServer.USER, eval.get("session"));
            assertEquals("(clojure.core/ns-name (clojure.core/in-ns 'app.core))", eval.get("code"));
            assertFalse(eval.containsKey("ns"), "an unscoped eval, so the switch persists");
            f.server.send(FakeNreplServer.reply(eval,
                    Map.of("value", "app.core", "ns", "app.core", "status", List.of("done"))));
            f.awaitStatus("Switch to app.core => app.core");
            assertEquals("app.core", f.session.namespace(NreplSession.Role.USER).orElseThrow());
            await(() -> "app.core".equals(repl.currentNamespace()), "REPL follows the switch");
            await(() -> repl.getText().contains("(namespace: app.core)"), "idle prompt notes the switch");
            // Later file evals keep their explicit namespace and only recheck.
            evalDefnAt(f, 4);
            done(f.server, tooling(f.server, CHECK), "true");
            done(f.server, fileEval(f.server, "(defn g [] 2)"), "#'app.core/g");
            f.awaitStatus("=> #'app.core/g");
        }
    }

    @Test
    void loadDeclarationsCreditTheLastCompleteFormAndInvalidateAnIncompleteOne() {
        List<org.armedbear.j.mode.clojure.ClojureSourceNamespace.Declared> declared = List.of(
                new org.armedbear.j.mode.clojure.ClojureSourceNamespace.Declared("app.a", "(ns app.a)", true),
                new org.armedbear.j.mode.clojure.ClojureSourceNamespace.Declared(null, "(ns)", true),
                new org.armedbear.j.mode.clojure.ClojureSourceNamespace.Declared("app.b", "(ns app.b)", true),
                new org.armedbear.j.mode.clojure.ClojureSourceNamespace.Declared("app.a", "(ns app.a (:require x))", true),
                new org.armedbear.j.mode.clojure.ClojureSourceNamespace.Declared("app.b", "(ns app.b (:require", false));
        var clj = new ClojureSourceCapture.Captured(null, "", "/p/src/app/a.clj", "a.clj", 1, 0, 0, 0L, null, declared);
        // app.a's last complete form wins; app.b's last declaration never
        // finished after a complete one ran, so the load credits nothing for
        // it and only names it, distinctly, for invalidation.
        NamespaceSetup.LoadDeclarations load = ClojureSourceCommands.loadDeclarations(clj);
        assertEquals(Map.of("app.a", "(ns app.a (:require x))"), load.forms());
        assertEquals(Set.of("app.b"), load.incomplete());
        assertThrows(IllegalArgumentException.class, () -> new NamespaceSetup.LoadDeclarations(
                Map.of("app.a", "(ns app.a)"), Set.of("app.a")), "a namespace is credited or invalidated, never both");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void loadEndingInAnIncompleteNsFormLeavesNoStaleEvidence(boolean succeeded, @TempDir Path directory)
            throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            initialize(f);
            // The load runs app.core's complete form, then a redeclaration
            // that never finished: no reliable ns form ran last for app.core.
            f.run(() -> f.buffer().setText(APP_SOURCE + "\n(ns app.core (:require"));
            f.caret(0, 0);
            f.run(ClojureSourceCommands::loadFile);
            Map<String, Object> load = f.server.next("load-file");
            if (succeeded) {
                done(f.server, load, "nil");
                f.awaitStatus("Load core.clj => nil");
            } else {
                f.server.send(FakeNreplServer.reply(load, Map.of("ex", "class clojure.lang.LispReader$ReaderException",
                        "status", List.of("eval-error", "done"))));
                f.awaitStatus("(see REPL)");
            }
            // The earlier setup's evidence is gone whatever the outcome: the
            // ns form reruns instead of an existence recheck reusing it.
            evalDefnAt(f, 2);
            done(f.server, tooling(f.server, NS), "nil");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
        }
    }

    @Test
    void evalAfterALoadWaitsForItAndASuccessfulLoadIsSetupEvidence(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            ClojureReplBuffer repl = f.runtime.replConsole(f.key).orElseThrow();
            await(() -> "start-user".equals(repl.currentNamespace()), "REPL namespace observed at handshake");
            f.server.answerDescribe = false;
            f.run(ClojureSourceCommands::loadFile);
            Map<String, Object> load = f.server.next("load-file");
            evalDefnAt(f, 2);
            // The eval's namespace check waits for the earlier load: the
            // marker, sent directly, is the next eval the server sees.
            f.assertNoEarlierEval();
            done(f.server, load, "#'app.core/g");
            f.awaitStatus("Load core.clj => #'app.core/g");
            // The load's completion has reached the REPL before its describe
            // answers, the order in which the old comparison wrote a false note.
            await(() -> repl.currentNamespace() == null, "load cleared the session namespace");
            // The describe and the eval's existence check race onto the wire.
            Map<String, Object> describe = null, check = null;
            for (int i = 0; i < 2; ++i) {
                Map<String, Object> request = f.server.next();
                if ("describe".equals(request.get("op")))
                    describe = request;
                else
                    check = request;
            }
            assertNotNull(describe);
            assertNotNull(check);
            f.server.send(FakeNreplServer.reply(describe, Map.of("ops", Map.of(),
                    "aux", Map.of("current-ns", "start-user"), "status", List.of("done"))));
            await(() -> "start-user".equals(repl.currentNamespace()), "describe after the load");
            // A load binds *ns* only while it runs: the idle prompt gets no namespace note.
            assertFalse(repl.getText().contains("(namespace:"), repl.getText());
            // The load ran this exact ns form: recheck existence, no bootstrap.
            assertEquals(FakeNreplServer.TOOL, check.get("session"));
            assertEquals(CHECK, check.get("code"));
            done(f.server, check, "true");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
        }
    }

    @Test
    void aFailedLoadLeavesNoEvidence(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            f.run(ClojureSourceCommands::loadFile);
            Map<String, Object> load = f.server.next("load-file");
            f.server.send(FakeNreplServer.reply(load, Map.of("ex", "class clojure.lang.Compiler$CompilerException",
                    "status", List.of("eval-error", "done"))));
            f.awaitStatus("Load core.clj");
            evalDefnAt(f, 2);
            done(f.server, tooling(f.server, NS), "nil");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
        }
    }

    @Test
    void fileEvalBootstrapsItsNamespaceOnToolingFirstAndKeepsThePrompt(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            ClojureReplBuffer repl = f.runtime.replConsole(f.key).orElseThrow();
            await(() -> "start-user".equals(repl.currentNamespace()), "REPL namespace observed at handshake");
            // Only user exists on the server: the eval must wait for setup.
            evalDefnAt(f, 2);
            Map<String, Object> bootstrap = tooling(f.server, NS);
            done(f.server, bootstrap, "nil");
            Map<String, Object> eval = fileEval(f.server, "(defn f [] 1)");
            assertEquals(3L, eval.get("line"));
            assertEquals(1L, eval.get("column"));
            assertEquals(f.buffer().getFile().canonicalPath(), eval.get("file"));
            // A real server reports the eval's temporary namespace binding.
            f.server.send(FakeNreplServer.reply(eval,
                    Map.of("value", "#'app.core/f", "ns", "app.core", "status", List.of("done"))));
            f.awaitStatus("[clj] core.clj:3 => #'app.core/f");
            assertEquals("start-user", f.session.namespace(NreplSession.Role.USER).orElseThrow(),
                    "neither setup nor an explicit-namespace eval moves the persistent namespace");
            String[] prompt = new String[1];
            SwingUtilities.invokeAndWait(() -> prompt[0] = repl.currentNamespace());
            assertEquals("start-user", prompt[0], "the REPL prompt keeps its namespace");
        }
    }

    @Test
    void evalsSubmittedDuringSetupShareOneBootstrapAndArriveInOrder(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            evalDefnAt(f, 2);
            evalDefnAt(f, 4);
            Map<String, Object> bootstrap = tooling(f.server, NS);
            done(f.server, bootstrap, "nil");
            Map<String, Object> first = fileEval(f.server, "(defn f [] 1)");
            Map<String, Object> second = fileEval(f.server, "(defn g [] 2)");
            done(f.server, first, "#'app.core/f");
            done(f.server, second, "#'app.core/g");
            f.awaitStatus("=> #'app.core/g");
            f.assertNoEarlierEval();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"(ns app.core)", "(ns app.core\n  (:refer-clojure :exclude [map]))"})
    void readyNamespaceIsOnlyRecheckedForExistence(String form, @TempDir Path directory) throws Exception {
        String text = form + "\n\n(defn f [] 1)\n";
        int line = (int) form.chars().filter(c -> c == '\n').count() + 2;
        try (Fixture f = new Fixture(directory, "src/app/core.clj", text, null)) {
            evalDefnAt(f, line);
            done(f.server, tooling(f.server, form), "nil");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
            // An intentionally excluded core var is not a missing setup: the
            // evidence is the successful ns form, rechecked for existence.
            evalDefnAt(f, line);
            done(f.server, tooling(f.server, CHECK), "true");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
            f.assertNoEarlierEval();
        }
    }

    @Test
    void editedNamespaceWaitsForTheUserEvalUsingTheOldForm(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            evalDefnAt(f, 4);
            Map<String, Object> original = tooling(f.server, NS);
            String edited = "(ns app.core (:require [clojure.string :as str]))";
            f.run(() -> f.buffer().setText(edited + "\n\n(defn f [] 1)\n"));
            evalDefnAt(f, 2);
            done(f.server, original, "nil");
            Map<String, Object> firstEval = fileEval(f.server, "(defn g [] 2)");
            f.assertNoEarlierEval(); // The newer ns cannot change aliases while g is being compiled.
            done(f.server, firstEval, "#'app.core/g");
            done(f.server, tooling(f.server, edited), "nil");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
        }
    }

    @Test
    void failedSetupSendsNothingNamesInitializeAndTheNextEvalRetries(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            evalDefnAt(f, 2);
            Map<String, Object> bootstrap = tooling(f.server, NS);
            f.server.send(FakeNreplServer.reply(bootstrap, Map.of("ex", "class java.io.FileNotFoundException",
                    "status", List.of("eval-error"))));
            f.server.send(FakeNreplServer.reply(bootstrap, Map.of("status", List.of("done"))));
            f.awaitStatus("cljInitializeNamespace");
            assertTrue(f.status().contains("app.core"), f.status());
            assertTrue(f.status().contains("FileNotFoundException"), f.status());
            f.assertNoEarlierEval();
            // A failed record is never probed for existence: a new request
            // reruns the initializer.
            evalDefnAt(f, 2);
            done(f.server, tooling(f.server, NS), "nil");
            done(f.server, fileEval(f.server, "(defn f [] 1)"), "#'app.core/f");
            f.awaitStatus("=> #'app.core/f");
        }
    }

    @Test
    void missingNamespaceAfterReadyBootstrapsAgain(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            initialize(f);
            evalDefnAt(f, 4);
            done(f.server, tooling(f.server, CHECK), "false");
            done(f.server, tooling(f.server, NS), "nil");
            done(f.server, fileEval(f.server, "(defn g [] 2)"), "#'app.core/g");
            f.awaitStatus("=> #'app.core/g");
        }
    }

    @Test
    void reconnectBootstrapsAgainAndTheOldGenerationSendsNothing(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            initialize(f);
            // A recheck left pending on the old connection when it is replaced.
            evalDefnAt(f, 4);
            tooling(f.server, CHECK);
            try (FakeNreplServer again = new FakeNreplServer()) {
                NreplSession fresh = f.runtime.connect(f.key, again.endpoint());
                fresh.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                f.awaitStatus("connection was replaced; not sent");
                // No evidence survives the generation: setup runs again.
                evalDefnAt(f, 4);
                done(again, tooling(again, NS), "nil");
                done(again, fileEval(again, "(defn g [] 2)"), "#'app.core/g");
                f.awaitStatus("=> #'app.core/g");
                f.runtime.disconnect(f.key);
            }
        }
    }

    @Test
    void initializeNamespaceRerunsSetupEvenWhenReadyAndReportsTheOutcome(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            initialize(f);
            f.run(ClojureSourceCommands::initializeNamespace);
            assertTrue(f.status().contains("app.core: initializing namespace..."), f.status());
            done(f.server, tooling(f.server, NS), "nil");
            f.awaitStatus("app.core: namespace ready");
            f.run(ClojureSourceCommands::initializeNamespace);
            Map<String, Object> retry = tooling(f.server, NS);
            f.server.send(FakeNreplServer.reply(retry, Map.of("ex", "class clojure.lang.ExceptionInfo",
                    "status", List.of("eval-error", "done"))));
            f.awaitStatus("app.core: namespace initialization failed");
            f.assertNoEarlierEval();
        }
    }

    @Test
    void explicitInitializationUsesTheNamespaceAtTheCaret(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", "(ns app.first)\n(ns app.second)\n(f)\n", null)) {
            f.caret(2, 1);
            f.run(ClojureSourceCommands::initializeNamespace);
            done(f.server, tooling(f.server, "(ns app.second)"), "nil");
            f.awaitStatus("app.second: namespace ready");
        }
    }

    @Test
    void incompleteOrUnnamedNsFormIsRefusedBeforeAnythingIsSent(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", "(ns app.core\n(defn f [] 1)\n", null)) {
            f.run(() -> {
                f.editor().setMark(new Position(f.buffer().getLine(1), 0));
                f.editor().setDot(f.buffer().getLine(1), "(defn f [] 1)".length());
                ClojureSourceCommands.evalRegion();
            });
            assertTrue(f.status().contains("ns form is incomplete"), f.status());
            f.run(ClojureSourceCommands::initializeNamespace);
            assertTrue(f.status().contains("ns form is incomplete"), f.status());
            f.run(() -> f.buffer().setText("(ns)\n(defn f [] 1)\n"));
            evalDefnAt(f, 1);
            assertTrue(f.status().contains("names no namespace"), f.status());
            f.assertNoEarlierEval();
        }
    }

    @Test
    void fileWithoutNsUsesTheSessionNamespaceWithoutSetup(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/scratch.clj", "(defn f [] 1)\n", null)) {
            evalDefnAt(f, 0);
            Map<String, Object> eval = f.server.next("eval");
            assertEquals(FakeNreplServer.USER, eval.get("session"), "no tooling request precedes it");
            assertEquals("(defn f [] 1)", eval.get("code"));
            assertEquals("start-user", eval.get("ns"), "the user namespace captured at invocation");
            done(f.server, eval, "#'start-user/f");
            f.awaitStatus("=> #'start-user/f");
            f.run(ClojureSourceCommands::initializeNamespace);
            assertTrue(f.status().contains("has no ns form"), f.status());
            f.assertNoEarlierEval();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"src/scratch.clj", "src/app.cljs"})
    void noNsEvalWithAnUnknownSessionNamespaceIsRefusedNeverSentUnscoped(String file, @TempDir Path directory)
            throws Exception {
        FakeNreplServer server = new FakeNreplServer(false);
        try (Fixture f = new Fixture(directory, file, "(defn f [] 1)\n", null, server, false)) {
            String refusal = file.endsWith(".cljs") ? "ClojureScript" : "namespace is unknown; not sent";
            // Queued while connecting: the handshake observes no namespace.
            evalDefnAt(f, 0);
            completeHandshake(server, null);
            f.awaitStatus(refusal);
            assertTrue(f.session.namespace(NreplSession.Role.USER).isEmpty(), "the describe named no namespace");
            f.assertNoEarlierEval();
            // Invoked on the ready session: none is captured either.
            f.run(() -> f.editor().status(""));
            evalDefnAt(f, 0);
            f.awaitStatus(refusal);
            f.assertNoEarlierEval();
            if (file.endsWith(".clj")) {
                // The recommended REPL query observes the real namespace without switching it.
                var query = f.session.eval(NreplSession.Role.USER, new NreplSession.Evaluation("clojure.core/*ns*"));
                Map<String, Object> request = f.server.next("eval");
                f.server.send(FakeNreplServer.reply(request,
                        Map.of("ns", "scratch", "value", "scratch", "status", List.of("done"))));
                query.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                evalDefnAt(f, 0);
                Map<String, Object> scoped = f.server.next("eval");
                assertEquals("scratch", scoped.get("ns"));
                done(f.server, scoped, "#'scratch/f");
            }
        }
    }

    @Test
    void readySourceWaitingOnlyForTheEditorDoesNotInterruptAnIndependentSetup(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/scratch.clj", "(defn f [] 1)\n", null)) {
            var setup = f.runtime.namespaceSetup(f.key, f.session).orElseThrow();
            var initialized = setup.ensure("app.core", NS, true);
            Map<String, Object> bootstrap = tooling(f.server, NS);
            f.run(() -> {
                f.caret(0, 1);
                ClojureSourceCommands.evalDefn();
                ClojureReplCommands.interrupt();
                assertEquals("Source command is queued; no blocking namespace setup to interrupt", f.harness.status());
            });
            done(f.server, f.server.next("eval"), "#'start-user/f");
            done(f.server, bootstrap, "nil");
            initialized.toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void noNsEvalReservesTheCapturedNamespaceUntilItFinishes(boolean fails, @TempDir Path directory)
            throws Exception {
        try (Fixture f = new Fixture(directory, "src/scratch.clj", "(defn f [] 1)\n", null)) {
            evalDefnAt(f, 0);
            Map<String, Object> eval = f.server.next("eval");
            assertEquals(FakeNreplServer.USER, eval.get("session"));
            assertEquals("start-user", eval.get("ns"));
            // The file now declares the namespace the eval runs in, and its
            // setup is requested while the eval is still running.
            f.run(() -> {
                f.buffer().setText("(ns start-user)\n");
                f.caret(0, 1); // setText replaces the harness's Line objects.
                ClojureSourceCommands.initializeNamespace();
            });
            f.assertNoEarlierEval(); // The ns form cannot rerun under the running eval.
            f.run(ClojureReplCommands::interrupt);
            assertEquals("Source command is queued; no blocking namespace setup to interrupt", f.status());
            if (fails) {
                f.server.send(FakeNreplServer.reply(eval, Map.of("ex", "class clojure.lang.ExceptionInfo",
                        "status", List.of("eval-error", "done"))));
            } else {
                done(f.server, eval, "#'start-user/f");
            }
            // Either outcome releases the reservation.
            done(f.server, tooling(f.server, "(ns start-user)"), "nil");
            f.awaitStatus("start-user: namespace ready");
        }
    }

    @Test
    void noNsEvalDuringConnectReservesTheNamespaceItsHandshakeObserves(@TempDir Path directory) throws Exception {
        FakeNreplServer server = new FakeNreplServer(false);
        try (Fixture f = new Fixture(directory, "src/scratch.clj", "(defn f [] 1)\n", null, server, false)) {
            evalDefnAt(f, 0);
            // Requested after the eval, before its namespace is known.
            f.run(() -> {
                f.buffer().setText("(ns start-user)\n");
                f.caret(0, 1);
                ClojureSourceCommands.initializeNamespace();
            });
            completeHandshake(server);
            Map<String, Object> eval = server.next("eval");
            assertEquals(FakeNreplServer.USER, eval.get("session"), "the eval goes before the setup: " + eval);
            assertEquals("(defn f [] 1)", eval.get("code"));
            assertEquals("start-user", eval.get("ns"), "the namespace the handshake observed");
            f.assertNoEarlierEval();
            done(server, eval, "#'start-user/f");
            done(server, tooling(server, "(ns start-user)"), "nil");
            f.awaitStatus("start-user: namespace ready");
        }
    }

    @Test
    void noNsEvalDuringConnectDoesNotHoldAnotherNamespacesSetup(@TempDir Path directory) throws Exception {
        FakeNreplServer server = new FakeNreplServer(false);
        try (Fixture f = new Fixture(directory, "src/scratch.clj", "(defn f [] 1)\n", null, server, false)) {
            evalDefnAt(f, 0);
            f.run(() -> {
                f.buffer().setText(NS + "\n");
                f.caret(0, 1);
                ClojureSourceCommands.initializeNamespace();
            });
            completeHandshake(server);
            // The eval resolves to start-user, so app.core's setup need not
            // wait for it: both reach the server, in either order.
            Map<String, Object> eval = null, bootstrap = null;
            for (int i = 0; i < 2; ++i) {
                Map<String, Object> request = server.next("eval");
                if (FakeNreplServer.USER.equals(request.get("session")))
                    eval = request;
                else
                    bootstrap = request;
            }
            assertNotNull(eval);
            assertNotNull(bootstrap);
            assertEquals("start-user", eval.get("ns"));
            assertEquals(NS, bootstrap.get("code"));
            done(server, bootstrap, "nil");
            f.awaitStatus("app.core: namespace ready");
            done(server, eval, "#'start-user/f");
            f.awaitStatus("=> #'start-user/f");
        }
    }

    @Test
    void caretMovementAndEditsAloneSendNothing(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            for (int line = 0; line < 5; ++line)
                f.caret(line, 0);
            f.run(() -> f.buffer().setText("(ns app.core (:require [clojure.set]))\n\n(defn f [] 1)\n"));
            for (int line = 2; line >= 0; --line)
                f.caret(line, 1);
            f.assertNoEarlierEval();
        }
    }

    // ------------------------------------------------------------------
    // Cancellation
    // ------------------------------------------------------------------

    @Test
    void automaticSetupInputCancellationReportsAnUnavailableReplacement(@TempDir Path directory) throws Exception {
        try (Fixture f = Fixture.withCancelWait(directory, "src/core.clj", APP_SOURCE, Duration.ofMillis(50))) {
            evalDefnAt(f, 2);
            Map<String, Object> bootstrap = tooling(f.server, NS);
            f.server.answerDescribe = false;
            f.server.send(FakeNreplServer.reply(bootstrap, Map.of("status", List.of("need-input"))));
            Map<String, Object> describe = f.server.next("describe");
            f.server.send(FakeNreplServer.reply(describe, Map.of("status", List.of("error", "done"))));
            f.awaitStatus("reconnect with cljConnect");
            assertEquals(NreplSession.State.READY, f.session.state());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void slowNoticeAndRetirementPreserveTheUnsentReplDraft(boolean raw, @TempDir Path directory) throws Exception {
        String key = ClojureMode.SLOW_SETUP_SECONDS;
        String previous = Editor.preferences().getStringProperty(key);
        try {
            Editor.preferences().removeProperty(key);
            assertEquals(60, ClojureMode.slowSetupSeconds());
            Editor.preferences().setProperty(key, "1");
            try (Fixture f = Fixture.withCancelWait(directory, "src/core.clj", APP_SOURCE, Duration.ofMillis(50))) {
                ClojureReplBuffer repl = f.runtime.replConsole(f.key).orElseThrow();
                Buffer source = f.buffer();
                await(repl::hasLiveInput, "initial REPL prompt");
                if (raw) {
                    f.run(() -> {
                        f.harness.showBuffer(repl);
                        f.editor().setDot(repl.promptLine(), repl.promptOrigin());
                        f.editor().insertString("(read-line)");
                        ClojureReplCommands.enter(f.editor(), repl);
                    });
                    Map<String, Object> read = f.server.next("eval");
                    assertEquals(FakeNreplServer.USER, read.get("session"));
                    f.server.send(FakeNreplServer.reply(read, Map.of("status", List.of("need-input"))));
                    await(() -> repl.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN, "raw input prompt");
                }
                String draft = "(unfinished";
                f.run(() -> {
                    f.harness.showBuffer(repl);
                    f.editor().setDot(repl.promptLine(), repl.promptOrigin());
                    f.editor().insertString(draft);
                    f.harness.showBuffer(source);
                });
                evalDefnAt(f, 2);
                Map<String, Object> bootstrap = tooling(f.server, NS);
                f.awaitStatus("namespace setup still running after 1s");
                f.run(() -> {
                    assertTrue(repl.getText().contains("cljCancelNamespaceSetup"));
                    assertEquals(draft, repl.currentInputSource());
                });
                f.run(ClojureSourceCommands::cancelNamespaceSetup);
                Map<String, Object> interrupt = f.server.next();
                assertEquals("interrupt", interrupt.get("op"));
                assertEquals(bootstrap.get("id"), interrupt.get("interrupt-id"));
                f.server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("done"))));
                f.awaitStatus("retired and replaced");
                f.run(() -> {
                    assertEquals((raw ? "input> " : "start-user [clj]=> ") + draft, repl.promptLine().getText());
                    assertEquals(raw ? ClojureReplBuffer.InputMode.RAW_STDIN : ClojureReplBuffer.InputMode.CODE,
                            repl.inputMode());
                    assertEquals(draft, repl.currentInputSource());
                });
                assertEquals("start-user", f.session.namespace(NreplSession.Role.USER).orElseThrow());
            }
        } finally {
            if (previous == null)
                Editor.preferences().removeProperty(key);
            else
                Editor.preferences().setProperty(key, previous);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interruptTargetsTheTrackedLoadHoldingTheSourceCommandsSetup(boolean initialize, @TempDir Path directory)
            throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            f.run(ClojureSourceCommands::loadFile);
            Map<String, Object> load = f.server.next("load-file");
            assertEquals(FakeNreplServer.USER, load.get("session"));
            if (initialize)
                f.run(ClojureSourceCommands::initializeNamespace);
            else
                evalDefnAt(f, 2);
            f.run(ClojureReplCommands::interrupt);
            Map<String, Object> interrupt = f.server.next("interrupt");
            assertEquals(FakeNreplServer.USER, interrupt.get("session"));
            assertEquals(load.get("id"), interrupt.get("interrupt-id"), "never interrupt unrelated USER work");
            f.server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("done"))));
            f.assertNoEarlierEval(); // Acknowledging the interrupt does not end the load's turn.
            f.server.send(FakeNreplServer.reply(load, Map.of("status", List.of("interrupted", "done"))));
            done(f.server, tooling(f.server, NS), "nil");
            if (!initialize) {
                Map<String, Object> eval = fileEval(f.server, "(defn f [] 1)");
                // This new initializer waits on an eval reservation, not the settled load.
                f.run(ClojureSourceCommands::initializeNamespace);
                f.run(ClojureReplCommands::interrupt);
                assertEquals("Source command is queued; no blocking namespace setup to interrupt", f.status());
                done(f.server, eval, "#'app.core/f");
                done(f.server, tooling(f.server, NS), "nil");
            }
            f.awaitStatus("app.core: namespace ready");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interruptWhileAFileEvalWaitsOnSetupCancelsTheBootstrapOnTooling(boolean userBusy, @TempDir Path directory)
            throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            if (userBusy) {
                f.session.eval(NreplSession.Role.USER, new NreplSession.Evaluation("(read-line)"));
                Map<String, Object> read = f.server.next("eval");
                f.server.send(FakeNreplServer.reply(read, Map.of("status", List.of("need-input"))));
            }
            evalDefnAt(f, 2);
            Map<String, Object> bootstrap = tooling(f.server, NS);
            f.run(ClojureReplCommands::interrupt);
            Map<String, Object> interrupt = f.server.next("interrupt");
            assertEquals(FakeNreplServer.TOOL, interrupt.get("session"), "leave the user session alone");
            assertEquals(bootstrap.get("id"), interrupt.get("interrupt-id"));
            f.server.send(FakeNreplServer.reply(bootstrap, Map.of("status", List.of("interrupted", "done"))));
            f.server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("done"))));
            f.awaitStatus("app.core: namespace setup cancelled");
            f.assertNoEarlierEval();
        }
    }

    @Test
    void cancelledSetupFailsItsWaiterWithoutSendingIt(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/app/core.clj", APP_SOURCE, null)) {
            evalDefnAt(f, 2);
            Map<String, Object> bootstrap = tooling(f.server, NS);
            NamespaceSetup setup = f.runtime.namespaceSetup(f.key, f.session).orElseThrow();
            setup.cancel();
            Map<String, Object> interrupt = f.server.next("interrupt");
            f.server.send(FakeNreplServer.reply(bootstrap, Map.of("status", List.of("interrupted", "done"))));
            f.server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("done"))));
            f.awaitStatus("core.clj:3: namespace app.core setup cancelled; not sent");
            f.assertNoEarlierEval();
        }
    }

    @Test
    void interruptWhileAUserEvalRunsStillInterruptsTheUserSession(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory, "src/demo.clj", DEFN_SOURCE, null)) {
            f.caret(2, 1);
            f.run(ClojureSourceCommands::evalDefn);
            Map<String, Object> eval = f.server.next("eval");
            f.run(ClojureReplCommands::interrupt);
            assertEquals("Interrupt sent", f.status());
            Map<String, Object> interrupt = f.server.next("interrupt");
            assertEquals(FakeNreplServer.USER, interrupt.get("session"));
            f.server.send(FakeNreplServer.reply(eval, Map.of("status", List.of("interrupted", "done"))));
            f.server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("done"))));
            f.awaitStatus("demo.clj:3: interrupted");
        }
    }

    /**
     * Leaves app.core's bootstrap stuck: the server acknowledges the
     * interrupt but never ends the request, so cancellation retires the
     * tooling session behind {@code FakeNreplServer.tool(2)}.
     */
    private static void retireStuckBootstrap(Fixture f) throws Exception {
        evalDefnAt(f, 2);
        Map<String, Object> bootstrap = tooling(f.server, NS);
        f.run(ClojureSourceCommands::cancelNamespaceSetup);
        Map<String, Object> interrupt = f.server.next("interrupt");
        assertEquals(bootstrap.get("id"), interrupt.get("interrupt-id"));
        f.server.send(FakeNreplServer.reply(interrupt, Map.of("status", List.of("done"))));
        f.awaitStatus("app.core: setup did not stop; its tooling session was retired and replaced "
                + "(the old work may still be running)");
    }

    @Test
    void cancelNamespaceSetupReportsNoneOrRetiresAStuckBootstrap(@TempDir Path directory) throws Exception {
        try (Fixture f = Fixture.withCancelWait(directory, "src/app/core.clj", APP_SOURCE, Duration.ofMillis(200))) {
            f.run(ClojureSourceCommands::cancelNamespaceSetup);
            f.awaitStatus("No namespace setup is running");
            f.assertNoEarlierEval();
            retireStuckBootstrap(f);
            // Another namespace's setup runs on the replacement session while
            // the retired bootstrap stays open.
            String other = "(ns app.other)";
            f.run(() -> f.buffer().setText(other + "\n\n(defn h [] 3)\n"));
            evalDefnAt(f, 2);
            done(f.server, tooling(f.server, other, FakeNreplServer.tool(2)), "nil");
            Map<String, Object> eval = f.server.next("eval");
            assertEquals(FakeNreplServer.USER, eval.get("session"));
            assertEquals("(defn h [] 3)", eval.get("code"));
            assertEquals("app.other", eval.get("ns"));
            done(f.server, eval, "#'app.other/h");
            f.awaitStatus("=> #'app.other/h");
        }
    }

    @Test
    void stuckNamespaceFailsFastAndInitializeWarnsThenRerunsOnTheReplacement(@TempDir Path directory)
            throws Exception {
        try (Fixture f = Fixture.withCancelWait(directory, "src/app/core.clj", APP_SOURCE, Duration.ofMillis(200))) {
            retireStuckBootstrap(f);
            NamespaceSetup setup = f.runtime.namespaceSetup(f.key, f.session).orElseThrow();
            assertTrue(setup.stuck("app.core"));
            evalDefnAt(f, 4);
            f.awaitStatus("cljInitializeNamespace");
            assertTrue(f.status().startsWith("core.clj:5: "), f.status());
            f.assertNoEarlierEval();
            f.run(ClojureSourceCommands::initializeNamespace);
            assertTrue(f.status().contains("app.core: the earlier setup may still be running and holding locks"),
                    f.status());
            done(f.server, tooling(f.server, NS, FakeNreplServer.tool(2)), "nil");
            f.awaitStatus("app.core: namespace ready");
            evalDefnAt(f, 4);
            done(f.server, tooling(f.server, CHECK, FakeNreplServer.tool(2)), "true");
            done(f.server, fileEval(f.server, "(defn g [] 2)"), "#'app.core/g");
            f.awaitStatus("=> #'app.core/g");
        }
    }
}
