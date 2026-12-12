/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.EditCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.ModeList;
import org.armedbear.j.VirtualText;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureModes;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Inline eval results: placement on the form's last line, and every way they go stale. */
public class ClojureInlineResultsTest {
    private static final String SOURCE = "(defn f []\n  (+ 1 2))\n(inc 3)\n";

    /** A Clojure source buffer in a project, with a runtime installed and connected to a fake server. */
    private static final class Fixture implements AutoCloseable {
        final FakeNreplServer server = new FakeNreplServer();
        final ClojureRuntime runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200, null);
        final EditorHarness harness;
        private final Field field;
        private final Object previous;

        Fixture(Path directory) throws Exception {
            ModeList modes = Editor.getModeList();
            if (modes.getModeFromModeName(ClojureReplMode.NAME) == null)
                modes.register(new ClojureModes());
            Files.writeString(directory.resolve("deps.edn"), "{}");
            Path file = directory.resolve("src/demo.clj");
            Files.createDirectories(file.getParent());
            Files.writeString(file, SOURCE);
            field = ClojureExtension.class.getDeclaredField("runtime");
            field.setAccessible(true);
            previous = field.get(null);
            field.set(null, runtime);
            harness = EditorHarness.create(SOURCE).mode(ClojureMode.create(90701));
            harness.buffer().setFile(File.getInstance(file.toString()));
            String key = ClojureCommands.projectKeyFor(harness.editor()).orElseThrow();
            runtime.connect(key, server.endpoint()).ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }

        Buffer buffer() { return harness.buffer(); }
        Editor editor() { return harness.editor(); }

        void run(Runnable command) throws Exception {
            SwingUtilities.invokeAndWait(command);
        }

        /** Evaluates the top-level form at the caret's line and returns the request the server saw. */
        Map<String, Object> evalDefnAt(int line) throws Exception {
            run(() -> {
                editor().setMark(null);
                editor().setDot(buffer().getLine(line), 1);
                ClojureSourceCommands.evalDefn();
            });
            return server.next("eval");
        }

        void reply(Map<String, Object> eval, String value) throws Exception {
            server.send(FakeNreplServer.reply(eval, Map.of("value", value, "status", List.of("done"))));
            await(() -> status().contains("=> " + value), "status showing " + value);
        }

        /** Types at the end of the last line, an ordinary undoable edit. */
        void edit() throws Exception {
            run(() -> {
                editor().setDot(buffer().getLine(2), buffer().getLine(2).length());
                editor().insertString(" ");
            });
        }

        List<VirtualText> shown() throws Exception {
            List<List<VirtualText>> shown = List.of(new java.util.ArrayList<>());
            // Clearing is marshalled to the EDT; let it run first.
            run(() -> shown.get(0).addAll(buffer().getVirtualText().get(ClojureInlineResults.OWNER)));
            return shown.get(0);
        }

        private String status() {
            String[] status = new String[1];
            try {
                SwingUtilities.invokeAndWait(() -> status[0] = harness.status());
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
            return status[0];
        }

        @Override
        public void close() throws Exception {
            try {
                ClojureInlineResults.shutdown();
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
    void valueGoesAtTheEndOfTheFormsLastLineAndTheNextEvalReplacesIt(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory)) {
            String text = f.buffer().getText();
            f.reply(f.evalDefnAt(0), "#'start-user/f");
            List<VirtualText> shown = f.shown();
            assertEquals(1, shown.size());
            VirtualText value = shown.get(0);
            assertSame(f.buffer().getLine(1), value.line(), "the multi-line defn's last line, not its first");
            assertEquals(VirtualText.Placement.EOL, value.placement());
            assertEquals(" => #'start-user/f", VirtualText.text(value.rows().get(0)));
            assertEquals(text, f.buffer().getText(), "display only");

            f.reply(f.evalDefnAt(2), "4");
            shown = f.shown();
            assertEquals(1, shown.size(), "one value at a time");
            assertSame(f.buffer().getLine(2), shown.get(0).line());
            assertEquals(" => 4", VirtualText.text(shown.get(0).rows().get(0)));
        }
    }

    @Test
    void aSupersededReplyCannotPublishBeforeOrAfterTheNewerReply(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory)) {
            var older = f.evalDefnAt(0);
            var newer = f.evalDefnAt(2);
            f.reply(older, "111");
            assertEquals(List.of(), f.shown());
            f.reply(newer, "222");
            assertSame(f.buffer().getLine(2), f.shown().getFirst().line());

            older = f.evalDefnAt(0);
            newer = f.evalDefnAt(2);
            f.reply(newer, "333");
            f.reply(older, "444");
            VirtualText shown = f.shown().getFirst();
            assertSame(f.buffer().getLine(2), shown.line());
            assertEquals(" => 333", VirtualText.text(shown.rows().getFirst()));
        }
    }

    @Test
    void anEditClearsTheValue(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory)) {
            f.reply(f.evalDefnAt(0), "#'start-user/f");
            assertEquals(1, f.shown().size());
            f.edit();
            assertEquals(List.of(), f.shown());
        }
    }

    @Test
    void aReplyArrivingAfterAnEditIsNotShown(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory)) {
            Map<String, Object> eval = f.evalDefnAt(0);
            f.edit();
            // The status still reports it; only the inline position is stale.
            f.reply(eval, "#'start-user/f");
            assertEquals(List.of(), f.shown());
        }
    }

    @Test
    void reloadClearsTheValueAndAReplyArrivingAfterItIsNotShown(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory)) {
            f.reply(f.evalDefnAt(0), "#'start-user/f");
            assertEquals(1, f.shown().size());
            f.run(() -> f.buffer().reload());
            assertEquals(List.of(), f.shown());

            Map<String, Object> eval = f.evalDefnAt(0);
            f.run(() -> f.buffer().reload());
            f.reply(eval, "#'start-user/f");
            assertEquals(List.of(), f.shown());
        }
    }

    @Test
    void undoClearsTheValue(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory)) {
            String text = f.buffer().getText();
            f.edit();
            f.reply(f.evalDefnAt(0), "#'start-user/f");
            assertEquals(1, f.shown().size());
            f.run(() -> EditCommands.undo(f.editor()));
            assertEquals(text, f.buffer().getText(), "the edit was undone");
            assertEquals(List.of(), f.shown());
        }
    }

    @Test
    void preferenceOffShowsNothing(@TempDir Path directory) throws Exception {
        Editor.preferences().setProperty(ClojureMode.INLINE_EVAL_RESULTS, "false");
        try (Fixture f = new Fixture(directory)) {
            f.reply(f.evalDefnAt(0), "#'start-user/f");
            assertEquals(List.of(), f.shown());
        } finally {
            Editor.preferences().removeProperty(ClojureMode.INLINE_EVAL_RESULTS);
        }
    }
}
