/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureModes;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The source-evaluation commands against a fake nREPL server: exact payloads
 * and captured context, discard refusal, load-file, the atomic dialect gate,
 * runtime profile persistence without reconnect, verification and
 * declaration, the quick-eval status and the REPL's dialect display.
 */
public class ClojureSourceCommandsTest {
    private static final String DEFN_SOURCE = "(ns demo)\n\n(defn f []\n  #_(debug)\n  (work))\n";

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
            ModeList modes = Editor.getModeList();
            if (modes.getModeFromModeName(ClojureReplMode.NAME) == null)
                modes.register(new ClojureModes());
            Files.writeString(directory.resolve("deps.edn"), "{}");
            file = directory.resolve(fileName);
            Files.createDirectories(file.getParent());
            Files.writeString(file, text);
            this.server = server;
            runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200, store);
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

        /** Proves an earlier command sent nothing: the next eval the server sees is this marker. */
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
            Map<String, Object> userClone = server.next("clone");
            Map<String, Object> toolClone = server.next("clone");
            server.send(FakeNreplServer.reply(userClone,
                    Map.of("new-session", FakeNreplServer.USER, "status", List.of("done"))));
            server.send(FakeNreplServer.reply(toolClone,
                    Map.of("new-session", FakeNreplServer.TOOL, "status", List.of("done"))));
            for (int i = 0; i < 2; ++i) {
                Map<String, Object> describe = server.next("describe");
                Map<String, Object> ops = new HashMap<>();
                for (String operation : server.operations)
                    ops.put(operation, Map.of());
                String namespace = FakeNreplServer.USER.equals(describe.get("session")) ? "start-user" : "start-tool";
                server.send(FakeNreplServer.reply(describe, Map.of("ops", ops,
                        "aux", Map.of("current-ns", namespace), "status", List.of("done"))));
            }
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
}
