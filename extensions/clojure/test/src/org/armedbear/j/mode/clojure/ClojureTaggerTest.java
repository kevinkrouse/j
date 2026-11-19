/*
 * ClojureTaggerTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later.
 */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.ClipboardCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.IndentCommands;
import org.armedbear.j.Line;
import org.armedbear.j.LocalTag;
import org.armedbear.j.MotionCommands;
import org.armedbear.j.SystemBuffer;
import org.armedbear.j.Tagger;
import org.armedbear.j.mode.text.PlainTextMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ClojureTaggerTest {
    private static final int MODE_ID = 90009;

    private static ClojureMode mode() {
        return ClojureMode.create(MODE_ID);
    }

    private static Line lineAt(Buffer buffer, int number) {
        Line line = buffer.getFirstLine();
        for (int i = 0; i < number && line != null; ++i)
            line = line.next();
        return line;
    }

    private static List<String> names(List<ClojureTagger.Definition> definitions) {
        return definitions.stream().map(ClojureTagger.Definition::name).toList();
    }

    private static List<Integer> offsets(List<ClojureTagger.Definition> definitions) {
        return definitions.stream().map(ClojureTagger.Definition::offset).toList();
    }

    private static List<String> tagNames(Buffer buffer) {
        List<LocalTag> tags = buffer.getTags();
        return tags == null ? List.of() : tags.stream().map(LocalTag::getName).toList();
    }

    @Test
    public void definitionNamesAndOpeningPositionsFollowSourceOrder() {
        String text = "(ns demo)\n(defn- ^:private hidden [x] x)\n(s/def :domain/key int?)\n(user/deffoo custom 1)\n";
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create(text).mode(mode);
        try {
            ClojureTagger tagger = new ClojureTagger(h.buffer(), mode);
            try (ClojureTagger.Source source = tagger.capture()) {
                assertNotNull(source);
                List<ClojureTagger.Definition> defs = tagger.compute(source);
                assertNotNull(defs);
                assertEquals(List.of("demo", "hidden", ":domain/key", "custom"), names(defs));
                assertEquals(List.of(text.indexOf("(ns demo)"), text.indexOf("(defn- "),
                        text.indexOf("(s/def "), text.indexOf("(user/deffoo ")), offsets(defs));
            }
        }
        finally {
            h.close();
        }
    }

    @Test
    public void metadataWrapsTheFormAndTheNameWithoutMovingTheTag() {
        String text = "^:private (def marked 1)\n(def ^:private wrapped 2)\n";
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create(text).mode(mode);
        try {
            ClojureTagger tagger = new ClojureTagger(h.buffer(), mode);
            try (ClojureTagger.Source source = tagger.capture()) {
                List<ClojureTagger.Definition> defs = tagger.compute(source);
                assertNotNull(defs);
                assertEquals(List.of("marked", "wrapped"), names(defs));
                // The tag sits at the form's '(', not at the metadata prefix '^'.
                assertEquals(List.of(text.indexOf("(def marked 1)"), text.indexOf("(def ^:private wrapped")),
                        offsets(defs));
                assertEquals(10, text.indexOf("(def marked 1)"));
            }
        }
        finally {
            h.close();
        }
    }

    @Test
    public void firstSlashEdgeDecidesWhetherTheHeadDefines() {
        String text = "(lib/x/defn bogus 1)\n(lib/defextra/path good 1)\n";
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create(text).mode(mode);
        try {
            ClojureTagger tagger = new ClojureTagger(h.buffer(), mode);
            try (ClojureTagger.Source source = tagger.capture()) {
                List<ClojureTagger.Definition> defs = tagger.compute(source);
                assertNotNull(defs);
                // "x/defn" does not start with def; "defextra/path" does.
                assertEquals(List.of("good"), names(defs));
                assertEquals(List.of(text.indexOf("(lib/defextra/path")), offsets(defs));
            }
        }
        finally {
            h.close();
        }
    }

    @Test
    public void defmethodDispatchValueBecomesTheLabelAndTheNameStaysTheLookup() {
        String text = "(defmethod render :brief [x] x)\n(defmethod render {:kind :full} [x] x)\n";
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create(text).mode(mode);
        try {
            new ClojureTagger(h.buffer(), mode).run();
            List<LocalTag> tags = h.buffer().getTags();
            assertNotNull(tags);
            assertEquals(2, tags.size());
            assertEquals("render :brief", tags.get(0).getName());
            assertEquals("render", tags.get(0).getMethodName());
            assertEquals(0, tags.get(0).getPosition().getOffset());
            assertEquals(lineAt(h.buffer(), 0), tags.get(0).getPosition().getLine());
            assertEquals("render {:kind :full}", tags.get(1).getName());
            assertEquals("render", tags.get(1).getMethodName());
            assertEquals(0, tags.get(1).getPosition().getOffset());
            assertEquals(lineAt(h.buffer(), 1), tags.get(1).getPosition().getLine());
            assertEquals("render :brief", tags.get(0).getSidebarText());
            assertEquals("render {:kind :full}", tags.get(1).getSidebarText());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void wrappedFakeAndNestedFormsProduceNoTags() {
        String text = "'(defn quoted 1)\n"
                + "`(defn syntaxquoted 1)\n"
                + "#'(defn varquoted 1)\n"
                + "@(defn derefed 1)\n"
                + "#js (defn tagged 1)\n"
                + "#_(defn discarded 1)\n"
                + "#(defn anonymous 1)\n"
                + "(do (def nested-do 1))\n"
                + "(comment (def nested-comment 1))\n"
                + "(fn [] (def nested-fn 1))\n"
                + "('defn fake-quote 1)\n"
                + "(@defn fake-deref 1)\n"
                + "(#'defn fake-var 1)\n"
                + "(def 'quotedname 1)\n"
                + "(def #js taggedname 1)\n"
                + "(def @derefname 1)\n"
                + "; (def commented 1)\n"
                + "\"(def stringed 1)\"\n"
                + "#{:a} (def setadjacent 1)\n"
                + "(defn growing [x]\n";
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create(text).mode(mode);
        try {
            ClojureTagger tagger = new ClojureTagger(h.buffer(), mode);
            try (ClojureTagger.Source source = tagger.capture()) {
                List<ClojureTagger.Definition> defs = tagger.compute(source);
                assertNotNull(defs);
                // Only the set literal that is not a metadata wrapper and the
                // unclosed but named definition survive.
                assertEquals(List.of("setadjacent", "growing"), names(defs));
            }
        }
        finally {
            h.close();
        }
    }

    @Test
    public void readerConditionalsTagBothDialectsInSourceOrder() {
        String text = "#?(:clj (def a 1) :cljs (def b 2))\n"
                + "#?@(:clj [(def c 1) (def d 2)] :cljs ((def e 3)))\n"
                + "(def after 3)\n";
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create(text).mode(mode);
        try {
            ClojureTagger tagger = new ClojureTagger(h.buffer(), mode);
            try (ClojureTagger.Source source = tagger.capture()) {
                List<ClojureTagger.Definition> defs = tagger.compute(source);
                assertNotNull(defs);
                // Both dialects, splice branches included, never the feature
                // keywords, and never reordered.
                assertEquals(List.of("a", "b", "c", "d", "e", "after"), names(defs));
            }
        }
        finally {
            h.close();
        }
    }

    @Test
    public void temporarySystemBufferTagsItsFileWithoutJoiningTheBufferList(@TempDir Path directory)
            throws Exception {
        Path file = directory.resolve("temporary.clj");
        Files.writeString(file, "(def tempthing 1)\n(defn tempfn [x] x)\n");
        File jfile = File.getInstance(file.toString());
        SystemBuffer temp = new SystemBuffer(jfile);
        int listSizeBefore = Editor.getBufferList().size();
        temp.load();
        Tagger tagger = mode().getTagger(temp);
        tagger.run();
        List<LocalTag> tags = temp.getTags();
        assertNotNull(tags);
        assertEquals(List.of("tempthing", "tempfn"), tags.stream().map(LocalTag::getName).toList());
        assertEquals(listSizeBefore, Editor.getBufferList().size());
        assertNull(Editor.getBufferList().findBuffer(jfile));
    }

    @Test
    public void replacedFormatterCannotPublishStaleTagsOverASentinel() {
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create("(def keep 1)\n").mode(mode);
        try {
            Buffer buffer = h.buffer();
            ClojureTagger tagger = new ClojureTagger(buffer, mode);
            ClojureTagger.Source source = tagger.capture();
            assertNotNull(source);
            List<ClojureTagger.Definition> defs = tagger.compute(source);
            assertNotNull(defs);
            // Replacing the formatter clears its tags; the sentinel written
            // afterwards must survive the stale tagger.
            buffer.setFormatter(new ClojureFormatter(buffer));
            List<LocalTag> sentinel = List.of(new LocalTag("sentinel", buffer.getFirstLine()));
            buffer.setTags(sentinel);
            assertFalse(tagger.publish(source, defs));
            assertSame(sentinel, buffer.getTags());
            tagger.run();
            assertSame(sentinel, buffer.getTags());
            source.close();
        }
        finally {
            h.close();
        }
    }

    @Test
    public void replacedModeCannotPublishStaleTagsOverASentinel() {
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create("(def keep 1)\n").mode(mode);
        try {
            Buffer buffer = h.buffer();
            ClojureTagger tagger = new ClojureTagger(buffer, mode);
            ClojureTagger.Source source = tagger.capture();
            assertNotNull(source);
            List<ClojureTagger.Definition> defs = tagger.compute(source);
            buffer.setMode(PlainTextMode.getMode());
            List<LocalTag> sentinel = List.of(new LocalTag("sentinel", buffer.getFirstLine()));
            buffer.setTags(sentinel);
            assertFalse(tagger.publish(source, defs));
            assertSame(sentinel, buffer.getTags());
            tagger.run();
            assertSame(sentinel, buffer.getTags());
            source.close();
        }
        finally {
            h.close();
        }
    }

    @Test
    public void editedSourceFailsPublicationAndClosedSourceLeavesGoodTags() {
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create("(def keep 1)\n").mode(mode);
        try {
            Buffer buffer = h.buffer();
            ClojureTagger tagger = new ClojureTagger(buffer, mode);
            ClojureTagger.Source stale = tagger.capture();
            assertNotNull(stale);
            List<ClojureTagger.Definition> staleDefs = tagger.compute(stale);
            assertNotNull(staleDefs);
            h.cursor(0, 0).keys("x");
            assertFalse(tagger.publish(stale, staleDefs));
            stale.close();

            ClojureTagger.Source good = tagger.capture();
            assertNotNull(good);
            List<ClojureTagger.Definition> goodDefs = tagger.compute(good);
            assertTrue(tagger.publish(good, goodDefs));
            List<LocalTag> published = buffer.getTags();
            good.close();
            assertFalse(tagger.publish(good, goodDefs));
            assertSame(published, buffer.getTags());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void disposedBufferRejectsCaptureAndPublication() {
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create("(def keep 1)\n").mode(mode);
        try {
            Buffer buffer = h.buffer();
            ClojureTagger tagger = new ClojureTagger(buffer, mode);
            ClojureTagger.Source source = tagger.capture();
            assertNotNull(source);
            List<ClojureTagger.Definition> defs = tagger.compute(source);
            buffer.dispose();
            assertNull(tagger.capture());
            assertFalse(tagger.publish(source, defs));
            tagger.run();
            // dispose cleared the tags; a run on a disposed buffer must not
            // republish anything.
            assertNull(buffer.getTags());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void reloadInvalidatesTheCapturedSource(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("guarded.clj");
        Files.writeString(file, "(def before 1)\n");
        ClojureMode mode = mode();
        // The harness exists for its scratch home: a raw Buffer needs j's
        // directories initialized before it can reload.
        EditorHarness h = EditorHarness.create("other buffer");
        Buffer buffer = new Buffer(File.getInstance(file.toString()));
        ClojureTagger oldTagger;
        ClojureTagger.Source source;
        List<ClojureTagger.Definition> defs;
        try {
            // The tagger captures formatter+generation at construction, so
            // it must be built after the mode installs its formatter.
            buffer.setMode(mode);
            buffer.setText("(def before 1)\n");
            oldTagger = new ClojureTagger(buffer, mode);
            source = oldTagger.capture();
            assertNotNull(source);
            defs = oldTagger.compute(source);
            assertEquals(List.of("before"), names(defs));
            Files.writeString(file, "(def after 2)\n");
            SwingUtilities.invokeAndWait(buffer::reload);
            // The old tagger only proves rejection; fresh ownership comes
            // from a tagger built against the reloaded buffer.
            assertFalse(oldTagger.publish(source, defs));
            new ClojureTagger(buffer, mode).run();
            assertEquals(List.of("after"), tagNames(buffer));
        }
        finally {
            buffer.dispose();
            Editor.getBufferList().remove(buffer);
            h.close();
        }
    }

    @Test
    public void oldWorkCannotPublishFromInsideTheReloadItInvalidates(@TempDir Path directory)
            throws Exception {
        Path file = directory.resolve("reentrant.clj");
        Files.writeString(file, "(def before 1)\n");
        ClojureMode mode = mode();
        // The harness exists for its scratch home: a raw Buffer needs j's
        // directories initialized before it can reload.
        EditorHarness h = EditorHarness.create("other buffer");
        Buffer buffer = new Buffer(File.getInstance(file.toString()));
        ClojureTagger.Source source = null;
        Buffer.Follower stalePublisher = null;
        try {
            // Ownership must be captured after mode installation.
            buffer.setMode(mode);
            buffer.setText("(def before 1)\n");
            ClojureTagger tagger = new ClojureTagger(buffer, mode);
            source = tagger.capture();
            assertNotNull(source);
            List<ClojureTagger.Definition> defs = tagger.compute(source);
            assertEquals(List.of("before"), names(defs));
            long revisionBefore = buffer.getTextRevision();
            AtomicBoolean attempted = new AtomicBoolean();
            AtomicBoolean accepted = new AtomicBoolean();
            final ClojureTagger.Source staleSource = source;
            stalePublisher = new Buffer.Follower() {
                @Override
                public void textChanged() {}

                @Override
                public void vcsChecked() {}

                @Override
                public void reloaded() {
                    // Reentrant publication exposes revision gaps without timing assumptions.
                    attempted.set(true);
                    accepted.set(tagger.publish(staleSource, defs));
                }
            };
            buffer.addFollower(stalePublisher);
            Files.writeString(file, "(def after 2)\n");
            SwingUtilities.invokeAndWait(buffer::reload);
            assertTrue(attempted.get(), "the reload observer did not run");
            assertFalse(accepted.get(), "old work published during the reload it invalidates");
            assertTrue(buffer.getTextRevision() > revisionBefore);
            new ClojureTagger(buffer, mode).run();
            assertEquals(List.of("after"), tagNames(buffer));
        }
        finally {
            if (stalePublisher != null)
                buffer.removeFollower(stalePublisher);
            if (source != null)
                source.close();
            buffer.dispose();
            Editor.getBufferList().remove(buffer);
            h.close();
        }
    }

    @Test
    public void borrowedProviderRemainsAliveAfterRun() {
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create("(def keep 1)\n").mode(mode);
        try {
            ClojureFormatter formatter =
                    assertInstanceOf(ClojureFormatter.class, h.buffer().getFormatter());
            ClojureIndexProvider.Snapshot snapshot = formatter.index();
            assertNotNull(snapshot);
            new ClojureTagger(h.buffer(), mode).run();
            ClojureIndexProvider provider = formatter.existingIndexProvider();
            assertNotNull(provider);
            assertFalse(provider.isClosed());
            assertNotNull(formatter.index());
            assertTrue(formatter.index().isCurrent());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void emptySourcePublishesAnEmptyListNotNull() {
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create("").mode(mode);
        try {
            ClojureTagger tagger = new ClojureTagger(h.buffer(), mode);
            try (ClojureTagger.Source source = tagger.capture()) {
                assertNotNull(source);
                List<ClojureTagger.Definition> defs = tagger.compute(source);
                assertNotNull(defs);
                assertTrue(defs.isEmpty());
                assertTrue(tagger.publish(source, defs));
                assertEquals(List.of(), tagNames(h.buffer()));
            }
        }
        finally {
            h.close();
        }
    }

    @Test
    public void undoRestoringModCountStillRejectsTheCapturedSource() {
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create("(def old 1)\n").mode(mode);
        try {
            Buffer buffer = h.buffer();
            ClojureTagger tagger = new ClojureTagger(buffer, mode);
            tagger.run();
            assertEquals(List.of("old"), tagNames(buffer));
            ClojureTagger.Source atA = tagger.capture();
            assertNotNull(atA);
            List<ClojureTagger.Definition> defsA = tagger.compute(atA);
            assertNotNull(defsA);
            ClipboardCommands.paste(h.editor(), "(def a 1)\n");
            int modCountAtA = buffer.getModCount();
            long revisionAtPasteA = buffer.getTextRevision();
            h.keys("<C-z>");
            ClipboardCommands.paste(h.editor(), "(def b 2)\n");
            // The collision the guard must survive: same modCount as edit A,
            // but the monotonic text revision moved on.
            assertEquals(modCountAtA, buffer.getModCount());
            assertTrue(buffer.getTextRevision() > revisionAtPasteA);
            assertFalse(tagger.publish(atA, defsA));
            atA.close();
            new ClojureTagger(buffer, mode).run();
            List<String> tags = tagNames(buffer);
            assertTrue(tags.contains("b"), tags.toString());
            assertFalse(tags.contains("a"), tags.toString());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void publicationHeldAcrossIndentRegionIsStaleAndFreshRunIsCorrect() throws Exception {
        String text = "(do\n(work))\n(defn f []\nvalue)\n";
        ClojureMode mode = mode();
        EditorHarness h = EditorHarness.create(text).mode(mode);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Buffer buffer = h.buffer();
            new ClojureTagger(buffer, mode).run();
            List<LocalTag> publishedBefore = buffer.getTags();
            assertEquals(List.of("f"), publishedBefore.stream().map(LocalTag::getName).toList());
            assertEquals(0, publishedBefore.get(0).getPosition().getOffset());
            assertEquals(lineAt(buffer, 2), publishedBefore.get(0).getPosition().getLine());

            ClojureTagger worker = new ClojureTagger(buffer, mode);
            ClojureTagger.Source source = worker.capture();
            assertNotNull(source);
            List<ClojureTagger.Definition> defs = worker.compute(source);
            assertNotNull(defs);
            CountDownLatch readyToPublish = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicBoolean published = new AtomicBoolean(true);
            Future<?> job = executor.submit(() -> {
                try (ClojureTagger.Source held = source) {
                    // The worker announces it holds a computed-but-unpublished
                    // snapshot, then blocks until the main thread has made
                    // the text move under it.
                    readyToPublish.countDown();
                    release.await();
                    published.set(worker.publish(held, defs));
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(readyToPublish.await(10, TimeUnit.SECONDS), "worker never reached the publish latch");
            MotionCommands.selectAll(h.editor());
            IndentCommands.indentRegion(h.editor());
            h.editor().setMark(null);
            // Indentation cleared the tags and moved the text; publish the
            // fresh result BEFORE releasing the stale worker, so the stale
            // one must lose against live tags rather than a cleared buffer.
            new ClojureTagger(buffer, mode).run();
            List<LocalTag> fresh = buffer.getTags();
            assertEquals(List.of("f"), fresh.stream().map(LocalTag::getName).toList());
            release.countDown();
            job.get(10, TimeUnit.SECONDS);
            // The indent changed the text while the worker held its snapshot:
            // the held publication must lose, and the fresh tags must remain.
            assertFalse(published.get());
            assertSame(fresh, buffer.getTags());
            assertEquals(0, fresh.get(0).getPosition().getOffset());
            assertEquals(lineAt(buffer, 2), fresh.get(0).getPosition().getLine());
        }
        finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS), "worker outlived the test");
            h.close();
        }
    }
}
