/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Container;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import javax.swing.JList;
import javax.swing.ListModel;
import javax.swing.SwingUtilities;
import org.armedbear.j.CaretPopup;
import org.armedbear.j.CompletionCandidate;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureModes;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Drive the shared popup through the editor dispatcher in Clojure source and live REPL input. */
public class ClojureCompletionPopupTest {

    /** The prefix typed at the caret; {@code my-local-value} is the earlier def it extends. */
    private static final String PREFIX = "my-";
    private static final String LOCAL = "my-local-value";
    private static final String REMOTE = "my-remote-var";

    @BeforeAll
    static void registerClojureModes() {
        // The way Extensions.load does, so ClojureReplBuffer's constructor and
        // ClojureReplMode.getMode() resolve; harmless when already registered.
        if (Editor.getModeList().getModeFromModeName(ClojureReplMode.NAME) == null)
            Editor.getModeList().register(new ClojureModes());
    }

    @Test
    void sourcePopupCompletesLocallyWithNoConnection() throws Exception {
        Object previous = installRuntime(null);
        EditorHarness h = EditorHarness
                .create("(ns demo.core)\n(def my-local-value 1)\n" + PREFIX + "obsolete!")
                .mode(ClojureMode.create(90620));
        try {
            h.cursor(2, PREFIX.length());
            h.editor().moveCaretToDotCol();
            assertNull(h.editor().getCaretPopup(), "no popup before the completion key");
            SwingUtilities.invokeAndWait(() -> h.keys("<C-Space>"));
            assertEquals(List.of(LOCAL), awaitCandidates(h));
            SwingUtilities.invokeAndWait(() -> h.keys("<Tab>"));
            assertNull(h.editor().getCaretPopup(), "accepting closes the popup");
            assertEquals("my-local-value", lineText(h.buffer(), 2));
        } finally {
            h.close();
            restoreRuntime(previous);
        }
    }

    @Test
    void sourceWithoutDeclarationUsesCapturedUserNamespaceButNeverFollowsReconnect(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path project) throws Exception {
        java.nio.file.Files.writeString(project.resolve("deps.edn"), "{}");
        String key = ProjectDiscovery.key(project);
        LinkedBlockingQueue<Runnable> deliveries = new LinkedBlockingQueue<>();
        Object previous = null;
        try (FakeNreplServer server = new FakeNreplServer();
             FakeNreplServer replacement = new FakeNreplServer();
             ClojureRuntime runtime = new ClojureRuntime(deliveries::add, 100)) {
            previous = installRuntime(runtime);
            replacement.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            replacement.answerEvals = true;
            replacement.namespaces = Set.of("start-user");
            replacement.completionCandidates = List.of(REMOTE);
            NreplSession session = runtime.connect(key, server.endpoint());
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            EditorHarness h = EditorHarness.create("(def my-local-value 1)\n" + PREFIX)
                    .mode(ClojureMode.create(90621));
            try {
                h.buffer().setFile(org.armedbear.j.File.getInstance(project.resolve("source.clj").toString()));
                h.cursor(1, PREFIX.length());
                h.editor().moveCaretToDotCol();
                var request = h.buffer().getMode().getCompletionRequest(h.editor());
                var index = org.armedbear.j.mode.clojure.ClojureReader.parse(request.source());
                var original = ClojureCompletionContext.resolve(request, index);
                assertNotNull(original);
                assertEquals("start-user", original.namespace());
                runtime.connect(key, replacement.endpoint()).ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertNull(ClojureCompletionContext.resolve(request, index), "old capture must not follow the new connection");
                SwingUtilities.invokeAndWait(() -> h.keys("<C-Space>"));
                assertEquals(List.of(LOCAL, REMOTE), awaitCandidates(h));
                assertEquals("start-user", replacement.next("completions").get("ns"));
                h.editor().closeCaretPopup();
                // The source text, not the last tooling ns, supplies the governing declaration.
                for (String[] example : List.of(
                        new String[]{"my-\n(ns first.core)", "first.core"},
                        new String[]{"(ns first.core)\nmy-\n(ns last.core)", "first.core"},
                        new String[]{"(ns first.core)\n(ns last.core)\nmy-", "last.core"},
                        new String[]{"(ns)\nmy-", null}, new String[]{"(ns broken\nmy-", null})) {
                    String text = example[0];
                    var captured = new org.armedbear.j.CompletionRequest(text, 1, text.indexOf("my-") + 3,
                            "my-", ClojureCompletionContext.sourceContext(project.resolve("source.clj").toString()));
                    var route = ClojureCompletionContext.resolve(captured, org.armedbear.j.mode.clojure.ClojureReader.parse(text));
                    assertEquals(example[1], route == null ? null : route.namespace(), text);
                }
            } finally {
                h.close();
            }
        } finally {
            restoreRuntime(previous);
        }
    }

    @Test
    void replCodeInputCompletesThroughTheMappedKey() throws Exception {
        Object previous = installRuntime(null);
        ClojureReplBuffer repl = newRepl("popup-code");
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            SwingUtilities.invokeAndWait(() ->
                    h.editor().insertString("(def my-local-value 1) " + PREFIX));
            assertNull(h.editor().getCaretPopup(), "no popup before the completion key");
            SwingUtilities.invokeAndWait(() -> h.keys("<C-Space>"));
            assertEquals(List.of(LOCAL), awaitCandidates(h));
            SwingUtilities.invokeAndWait(() -> h.keys("<Tab>"));
            assertNull(h.editor().getCaretPopup(), "accepting closes the popup");
            assertEquals("(def my-local-value 1) " + LOCAL, repl.currentInputSource());
        } finally {
            h.close();
            repl.dispose();
            restoreRuntime(previous);
        }
    }

    @Test
    void rawStdinInputNeverOpensThePopup() throws Exception {
        Object previous = installRuntime(null);
        ClojureReplBuffer repl = newRepl("popup-raw");
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            repl.showPrompt("user");
            repl.setInputMode(ClojureReplBuffer.InputMode.RAW_STDIN);
            SwingUtilities.invokeAndWait(() -> h.editor().insertString("42"));
            assertNull(h.editor().getCaretPopup(), "no popup before the completion key");
            SwingUtilities.invokeAndWait(() -> h.keys("<C-Space>"));
            await(() -> "No completion here".equals(h.status()));
            assertNull(h.editor().getCaretPopup(), "raw stdin is runtime input, never a completion point");
        } finally {
            h.close();
            repl.dispose();
            restoreRuntime(previous);
        }
    }

    @Test
    void liveSessionPopupMergesRemoteCandidatesWithLocalOnes() throws Exception {
        LinkedBlockingQueue<Runnable> deliveries = new LinkedBlockingQueue<>();
        Object previous = null;
        try (FakeNreplServer server = new FakeNreplServer();
             ClojureRuntime runtime = new ClojureRuntime(deliveries::add, 100)) {
            previous = installRuntime(runtime);
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            // The fake describe reports "start-user" as the user session's
            // current namespace; the probe must find it for the completion.
            server.namespaces = Set.of("user", "start-user", "start-tool");
            server.completionCandidates =
                    List.of(Map.of("candidate", REMOTE, "type", "function", "ns", "clojure.core"));
            NreplSession session = runtime.connect("popup-proj", server.endpoint());
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            ClojureReplBuffer repl = runtime.replConsole("popup-proj").orElseThrow();
            repl.setMode(ClojureReplMode.create(90622));
            EditorHarness h = EditorHarness.create();
            try {
                h.showBuffer(repl);
                awaitDeliveries(deliveries, repl::hasLiveInput);
                assertEquals("start-user", repl.currentNamespace());
                SwingUtilities.invokeAndWait(() ->
                        h.editor().insertString("(def my-local-value 1) " + PREFIX));
                assertNull(h.editor().getCaretPopup(), "no popup before the completion key");
                SwingUtilities.invokeAndWait(() -> h.keys("<C-Space>"));
                assertEquals(List.of(LOCAL, REMOTE), awaitCandidates(h));
                SwingUtilities.invokeAndWait(() -> h.keys("<Tab>"));
                assertNull(h.editor().getCaretPopup(), "accepting closes the popup");
                assertEquals("(def my-local-value 1) " + LOCAL, repl.currentInputSource());
            } finally {
                h.close();
            }
        } finally {
            restoreRuntime(previous);
        }
    }

    @Test
    void lateRemoteAnswerNeverReopensAStalePopup() throws Exception {
        LinkedBlockingQueue<Runnable> deliveries = new LinkedBlockingQueue<>();
        Object previous = null;
        try (FakeNreplServer server = new FakeNreplServer();
             ClojureRuntime runtime = new ClojureRuntime(deliveries::add, 100)) {
            previous = installRuntime(runtime);
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "completions");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "start-user", "start-tool");
            server.answerCompletions = false; // the test answers the completion by hand, late
            NreplSession session = runtime.connect("popup-proj", server.endpoint());
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            ClojureReplBuffer repl = runtime.replConsole("popup-proj").orElseThrow();
            repl.setMode(ClojureReplMode.create(90623));
            EditorHarness h = EditorHarness.create();
            try {
                h.showBuffer(repl);
                awaitDeliveries(deliveries, repl::hasLiveInput);
                SwingUtilities.invokeAndWait(() ->
                        h.editor().insertString("(def my-local-value 1) " + PREFIX));
                assertNull(h.editor().getCaretPopup(), "no popup before the completion key");
                SwingUtilities.invokeAndWait(() -> h.keys("<C-Space>"));
                assertNotNull(h.editor().getCaretPopup());
                Map<String, Object> completion = server.next("completions");
                // The request is in flight; the buffer changes so the captured
                // revision is stale: the popup goes away with its request.
                SwingUtilities.invokeAndWait(() -> h.editor().insertString(" "));
                await(() -> h.editor().getCaretPopup() == null);
                // The answer arrives after the request died: nothing reopens.
                server.send(FakeNreplServer.reply(completion,
                        Map.of("completions", List.of(Map.of("candidate", REMOTE)), "status", List.of("done"))));
                // The reader consumes the late reply before the following request's terminal reply.
                session.eval(NreplSession.Role.USER, new NreplSession.Evaluation("true", null, null, 1, 0))
                        .result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                SwingUtilities.invokeAndWait(() -> {});
                assertNull(h.editor().getCaretPopup(),
                        "a late answer for a stale request must never repopulate the popup");
            } finally {
                h.close();
            }
        } finally {
            restoreRuntime(previous);
        }
    }

    private static ClojureReplBuffer newRepl(String projectKey) {
        ClojureReplBuffer repl = new ClojureReplBuffer(projectKey);
        repl.setMode(ClojureReplMode.create(90624));
        return repl;
    }

    /** Swaps {@code ClojureExtension.runtime} for the test and returns the previous value. */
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


    /**
     * Waits until the open popup lists candidates (or dies trying), then
     * returns the texts it lists. Fails with the status message when the
     * popup closed without any, which is what "no completions" looks like.
     */
    private static List<String> awaitCandidates(EditorHarness h) throws Exception {
        List<String> result = new ArrayList<>();
        await(() -> {
            CaretPopup popup = h.editor().getCaretPopup();
            assertNotNull(popup, "the popup closed before candidates arrived; status=" + h.status());
            result.addAll(candidateTexts(popup));
            return !result.isEmpty();
        });
        return result;
    }

    /** The candidate texts the popup's list currently shows, read off the real popup. */
    private static List<String> candidateTexts(CaretPopup popup) {
        JList<?> list = findList(popup);
        if (list == null)
            return List.of();
        ListModel<?> model = list.getModel();
        List<String> texts = new ArrayList<>(model.getSize());
        for (int i = 0; i < model.getSize(); i++)
            texts.add(((CompletionCandidate) model.getElementAt(i)).text());
        return texts;
    }

    private static JList<?> findList(Object component) {
        if (component instanceof JList<?> list)
            return list;
        if (component instanceof Container container)
            for (java.awt.Component child : container.getComponents()) {
                JList<?> found = findList(child);
                if (found != null)
                    return found;
            }
        return null;
    }

    /** Runs queued runtime console deliveries on the EDT until {@code condition} holds. */
    private static void awaitDeliveries(LinkedBlockingQueue<Runnable> deliveries, BooleanSupplier condition)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            long remaining = deadline - System.nanoTime();
            assertTrue(remaining > 0, "timed out waiting for a console delivery");
            Runnable task = deliveries.poll(remaining, TimeUnit.NANOSECONDS);
            assertNotNull(task, "timed out waiting for a console delivery");
            SwingUtilities.invokeAndWait(task);
        }
    }

    /** Pumps the EDT until {@code condition} holds; the popup's own hops land through here. */
    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        boolean[] done = {false};
        while (true) {
            SwingUtilities.invokeAndWait(() -> done[0] = condition.getAsBoolean());
            if (done[0])
                return;
            if (System.nanoTime() >= deadline)
                fail("Timed out waiting for completion popup state");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    private static String lineText(org.armedbear.j.Buffer buffer, int lineNumber) {
        Line line = buffer.getFirstLine();
        for (int i = 0; i < lineNumber && line != null; i++)
            line = line.next();
        assertNotNull(line, "no line " + lineNumber);
        return line.getText();
    }
}
