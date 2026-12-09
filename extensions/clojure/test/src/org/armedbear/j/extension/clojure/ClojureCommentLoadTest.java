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
import javax.swing.SwingUtilities;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.FoldCommands;
import org.armedbear.j.ModeList;
import org.armedbear.j.Position;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureModes;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A (comment ...) form stays in what a file load sends, folded or not, so
 * clojure.core/comment, not j, keeps its body unevaluated; a region inside
 * it still evaluates as selected.
 */
class ClojureCommentLoadTest {
    private static final String THROWS = "(throw (ex-info \"boom\" {}))";
    // No ns form, so no namespace setup precedes the command's own request.
    private static final String SOURCE = "; demo\n\n(comment\n  " + THROWS + "\n  (inc 41))\n\n(def x 1)";

    private static final class Fixture implements AutoCloseable {
        final FakeNreplServer server = new FakeNreplServer();
        final ClojureRuntime runtime = new ClojureRuntime(SwingUtilities::invokeLater, 200, null);
        final EditorHarness harness;
        final NreplSession session;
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
            harness = EditorHarness.create(SOURCE).mode(ClojureMode.create(90711));
            harness.buffer().setFile(File.getInstance(file.toString()));
            String key = ClojureCommands.projectKeyFor(harness.editor()).orElseThrow();
            session = runtime.connect(key, server.endpoint());
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }

        Editor editor() { return harness.editor(); }

        void run(Runnable command) throws Exception {
            SwingUtilities.invokeAndWait(command);
        }

        void awaitStatus(String fragment) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            String[] status = new String[1];
            do {
                SwingUtilities.invokeAndWait(() -> status[0] = harness.status());
                if (status[0] != null && status[0].contains(fragment))
                    return;
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            } while (System.nanoTime() < deadline);
            fail("Timed out waiting for status containing '" + fragment + "', last: " + status[0]);
        }

        /** The next eval the server sees is this marker: nothing was sent in between. */
        void assertNothingElseSent() throws Exception {
            NreplSession.Request marker = session.eval(NreplSession.Role.USER, new NreplSession.Evaluation(":marker"));
            Map<String, Object> next = server.next("eval");
            assertEquals(":marker", next.get("code"), "the comment body must not be sent on its own");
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

    @Test
    void loadingAFileSendsItsFoldedCommentFormVerbatimAndNothingElse(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory)) {
            f.run(() -> FoldCommands.foldOnOpen(f.editor()));
            assertTrue(f.harness.buffer().getMode().isFolded(f.harness.buffer().getLine(2)), "folded on open");
            f.run(ClojureSourceCommands::loadFile);
            Map<String, Object> load = f.server.next("load-file");
            assertEquals(SOURCE, load.get("file"), "the file's text, hidden body lines and all");
            f.server.send(FakeNreplServer.reply(load, Map.of("value", "#'demo/x", "status", List.of("done"))));
            f.awaitStatus("Load demo.clj => #'demo/x");
            f.assertNothingElseSent();
        }
    }

    @Test
    void aRegionInsideACommentFormSendsTheSelectedSource(@TempDir Path directory) throws Exception {
        try (Fixture f = new Fixture(directory)) {
            f.run(() -> {
                f.editor().setMark(new Position(f.harness.buffer().getLine(3), 2));
                f.editor().setDot(f.harness.buffer().getLine(3), 2 + THROWS.length());
                ClojureSourceCommands.evalRegion();
            });
            Map<String, Object> eval = f.server.next("eval");
            assertEquals(THROWS, eval.get("code"));
            assertEquals(4L, eval.get("line"));
            assertEquals(3L, eval.get("column"));
            f.server.send(FakeNreplServer.reply(eval, Map.of("value", "nil", "status", List.of("done"))));
        }
    }
}
