/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.FollowLink;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.TextLink;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureModes;
import org.armedbear.j.mode.clojure.ClojureReplMode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Go to definition and its hover links: runtime first, never blocking, never stale; tags otherwise. */
class ClojureDefinitionsTest {

    @BeforeAll
    static void registerClojureModes() {
        if (Editor.getModeList().getModeFromModeName(ClojureReplMode.NAME) == null)
            Editor.getModeList().register(new ClojureModes());
    }

    @Test
    void targetsComeFromPathsAndFileAndJarUrls(@TempDir Path dir) {
        Path jar = dir.resolve("my lib.jar");
        assertEquals(FollowLink.jarTarget(File.getInstance(jar.toString()), "clojure/core.clj", "L42"),
                ClojureDefinitions.target("jar:" + jar.toUri() + "!/clojure/core.clj", 42));
        assertEquals(FollowLink.jarTarget(File.getInstance("/m2/clojure.jar"), "clojure/core.clj", "L7"),
                ClojureDefinitions.target("jar:file:/m2/clojure.jar!/clojure/core.clj", 7));
        Path source = dir.resolve("a b.clj");
        assertEquals(FollowLink.fileTarget(File.getInstance(source.toString()), "L3"),
                ClojureDefinitions.target(source.toUri().toString(), 3));
        assertEquals(FollowLink.fileTarget(File.getInstance(source.toString()), null),
                ClojureDefinitions.target(source.toString(), 0));
        assertNull(ClojureDefinitions.target("NO_SOURCE_PATH", 1));
        assertNull(ClojureDefinitions.target("clojure/core.clj", 1));
        assertNull(ClojureDefinitions.target("jar:http://example.com/x.jar!/a.clj", 1));
    }

    /** A connected project with source.clj open in demo.core; the fake server answers info by hand. */
    private static final class Fixture implements AutoCloseable {
        final FakeNreplServer server = new FakeNreplServer();
        final ClojureRuntime runtime = new ClojureRuntime(new LinkedBlockingQueue<Runnable>()::add, 100);
        final Object previous;
        final Path source;
        final EditorHarness h;

        Fixture(Path project, String text) throws Exception {
            server.operations = Set.of("clone", "describe", "eval", "interrupt", "close", "info");
            server.answerEvals = true;
            server.namespaces = Set.of("user", "start-user", "start-tool", "demo.core");
            previous = installRuntime(runtime);
            Files.writeString(project.resolve("deps.edn"), "{}");
            source = Files.writeString(project.resolve("source.clj"), text);
            runtime.connect(ProjectDiscovery.key(project), server.endpoint()).ready().toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
            h = EditorHarness.create(text).mode(ClojureMode.create(90640));
            h.buffer().setFile(File.getInstance(source.toString()));
        }

        Map<String, Object> located(Map<String, Object> request, int line) {
            return FakeNreplServer.reply(request, Map.of("name", "helper", "ns", "demo.core",
                    "file", source.toUri().toString(), "line", (long) line, "status", List.of("done")));
        }

        TextLink linkAt(int line, int offset) throws Exception {
            TextLink[] link = new TextLink[1];
            SwingUtilities.invokeAndWait(() -> link[0] = linkOnEdt(line, offset));
            return link[0];
        }

        TextLink linkOnEdt(int line, int offset) {
            return h.buffer().getLinkAt(h.editor(), new Position(line(h, line), offset));
        }

        @Override
        public void close() throws Exception {
            try {
                h.close();
                runtime.close();
                server.close();
            } finally {
                restoreRuntime(previous);
            }
        }
    }

    @Test
    void hoverLinksNeverWaitForTheServerAndShowOnceTheRuntimeAnswers(@TempDir Path project) throws Exception {
        try (Fixture f = new Fixture(project, "(ns demo.core)\n(remote-fn 1)\n")) {
            long started = System.nanoTime();
            assertNull(f.linkAt(1, 3), "nothing is known yet, and nothing is waited for");
            assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(2));
            var info = f.server.next("info");
            assertEquals(List.of("remote-fn", "demo.core"), List.of(info.get("symbol"), info.get("ns")));
            assertNull(f.linkAt(1, 5), "the same symbol is not asked about twice while its answer is pending");
            f.server.send(f.located(info, 9));
            await(() -> f.linkOnEdt(1, 3) != null);
            TextLink link = f.linkAt(1, 3);
            assertTrue(link.isDefinition());
            assertEquals(List.of(1, 10), List.of(link.getBegin(), link.getEnd()));
        }
    }

    @Test
    void anEditBeforeTheAnswerDiscardsItAndAsksAgain(@TempDir Path project) throws Exception {
        try (Fixture f = new Fixture(project, "(ns demo.core)\n(remote-fn 1)\n")) {
            assertNull(f.linkAt(1, 3));
            var first = f.server.next("info");
            SwingUtilities.invokeAndWait(() -> {
                f.h.editor().setDot(line(f.h, 1), line(f.h, 1).length());
                f.h.editor().insertString(" ;");
            });
            f.server.send(f.located(first, 9));
            SwingUtilities.invokeAndWait(() -> {});
            SwingUtilities.invokeAndWait(() -> {});
            assertNull(f.linkAt(1, 3), "an answer for an older revision never makes a link");
            assertEquals("remote-fn", f.server.next("info").get("symbol"), "the new revision asks again");
        }
    }

    @Test
    void goToFollowsTheRuntimeRatherThanTheTags(@TempDir Path project) throws Exception {
        String text = "(ns demo.core)\n\n(defn helper [] 1)\n(helper)\n";
        try (Fixture f = new Fixture(project, text)) {
            SwingUtilities.invokeAndWait(() -> {
                f.h.cursor(3, 2);
                ClojureDefinitions.goTo(f.h.editor());
            });
            var info = f.server.next("info");
            assertEquals("helper", info.get("symbol"));
            // The runtime places it on line 1, where the tags never would.
            f.server.send(f.located(info, 1));
            await(() -> f.h.editor().getDotLine() == line(f.h, 0));
        }
    }

    @Test
    void goToReadsTheSymbolJustBeforeTheCaret(@TempDir Path project) throws Exception {
        String text = "(ns demo.core)\n\n(defn helper [] 1)\n(helper)\n";
        try (Fixture f = new Fixture(project, text)) {
            SwingUtilities.invokeAndWait(() -> {
                f.h.cursor(3, 7);
                ClojureDefinitions.goTo(f.h.editor());
            });
            var info = f.server.next("info");
            assertEquals("helper", info.get("symbol"));
            f.server.send(f.located(info, 1));
            await(() -> f.h.editor().getDotLine() == line(f.h, 0));
        }
    }

    @Test
    void ctrlClickOffASymbolIsNoLinkEvenWithoutAConnection(@TempDir Path project) throws Exception {
        Object previous = installRuntime(null);
        String text = "(ns demo.core)\n\n(defn helper [] :done)\n(helper)\n";
        Path source = Files.writeString(project.resolve("source.clj"), text);
        EditorHarness h = EditorHarness.create(text).mode(ClojureMode.create(90642));
        try {
            h.buffer().setFile(File.getInstance(source.toString()));
            SwingUtilities.invokeAndWait(() -> {
                for (int[] at : new int[][] {{1, 0}, {2, 17}}) { // an empty line, a keyword
                    h.cursor(at[0], at[1]);
                    ClojureDefinitions.followLink(h.editor());
                    assertEquals("No link here", h.status());
                    assertSame(line(h, at[0]), h.editor().getDotLine(), "nothing nearby is gone to instead");
                }
                h.cursor(3, 2);
                ClojureDefinitions.followLink(h.editor());
                assertSame(line(h, 2), h.editor().getDotLine(), "a symbol still goes to its tag");
            });
        } finally {
            h.close();
            restoreRuntime(previous);
        }
    }

    @Test
    void goToOutsideLiveReplCodeSaysSoInsteadOfAskingForATag() throws Exception {
        Object previous = installRuntime(null);
        ClojureReplBuffer repl = new ClojureReplBuffer("definition-transcript");
        repl.setMode(ClojureReplMode.create(90643));
        EditorHarness h = EditorHarness.create();
        try {
            h.showBuffer(repl);
            SwingUtilities.invokeAndWait(() -> {
                ClojureDefinitions.goTo(h.editor());
                assertEquals("Definitions are found in live REPL code", h.status());
            });
        } finally {
            h.close();
            repl.dispose();
            restoreRuntime(previous);
        }
    }

    @Test
    void goToIsDroppedWhenTheBufferChangesFirst(@TempDir Path project) throws Exception {
        String text = "(ns demo.core)\n\n(defn helper [] 1)\n(helper)\n";
        try (Fixture f = new Fixture(project, text)) {
            SwingUtilities.invokeAndWait(() -> {
                f.h.cursor(3, 2);
                ClojureDefinitions.goTo(f.h.editor());
            });
            var info = f.server.next("info");
            SwingUtilities.invokeAndWait(() -> f.h.editor().insertString(" "));
            f.server.send(f.located(info, 1));
            SwingUtilities.invokeAndWait(() -> {});
            SwingUtilities.invokeAndWait(() -> assertSame(line(f.h, 3), f.h.editor().getDotLine(),
                    "a definition found for older text is not followed"));
        }
    }

    @Test
    void goToFallsBackToTheTagsWhenTheRuntimeCannotPlaceTheName(@TempDir Path project) throws Exception {
        String text = "(ns demo.core)\n\n(defn helper [] 1)\n(helper)\n";
        try (Fixture f = new Fixture(project, text)) {
            SwingUtilities.invokeAndWait(() -> {
                f.h.cursor(3, 2);
                ClojureDefinitions.goTo(f.h.editor());
            });
            var info = f.server.next("info");
            f.server.send(FakeNreplServer.reply(info, Map.of("name", "helper", "ns", "demo.core",
                    "status", List.of("done"))));
            await(() -> f.h.editor().getDotLine() == line(f.h, 2));
        }
    }

    @Test
    void withoutAConnectionGoToUsesTheTags(@TempDir Path project) throws Exception {
        Object previous = installRuntime(null);
        String text = "(ns demo.core)\n\n(defn helper [] 1)\n(helper)\n";
        Path source = Files.writeString(project.resolve("source.clj"), text);
        EditorHarness h = EditorHarness.create(text).mode(ClojureMode.create(90641));
        try {
            h.buffer().setFile(File.getInstance(source.toString()));
            SwingUtilities.invokeAndWait(() -> {
                h.cursor(3, 2);
                ClojureDefinitions.goTo(h.editor());
                assertSame(line(h, 2), h.editor().getDotLine());
            });
        } finally {
            h.close();
            restoreRuntime(previous);
        }
    }

    private static Line line(EditorHarness h, int number) {
        Line line = h.buffer().getFirstLine();
        for (int i = 0; i < number; i++)
            line = line.next();
        return line;
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        boolean[] done = {false};
        while (true) {
            SwingUtilities.invokeAndWait(() -> done[0] = condition.getAsBoolean());
            if (done[0])
                return;
            if (System.nanoTime() >= deadline)
                fail("timed out");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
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
