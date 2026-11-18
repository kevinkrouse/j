/*
 * ClojureProviderLifecycleTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later.
 */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.armedbear.j.Buffer;
import org.armedbear.j.EditCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.Formatter;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegment;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.TextLine;
import org.armedbear.j.mode.markdown.MarkdownFormatter;
import org.armedbear.j.mode.markdown.MarkdownMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ClojureProviderLifecycleTest {
    private static EditorHarness clojure(String text) {
        return EditorHarness.create(text).mode(ClojureMode.create(90001));
    }

    private static ClojureFormatter formatter(EditorHarness h) {
        return assertInstanceOf(ClojureFormatter.class, h.buffer().getFormatter());
    }

    private static Line line(EditorHarness h, int number) {
        Line line = h.buffer().getFirstLine();
        for (int i = 0; i < number; ++i)
            line = line.next();
        return line;
    }

    private record Rendered(String text, int[] faces) {}

    private static Rendered render(Formatter formatter, Line line) {
        LineSegmentList segments = formatter.formatLine(line);
        int length = 0;
        for (int i = 0; i < segments.size(); ++i)
            length += segments.getSegment(i).length();
        int[] faces = new int[length];
        StringBuilder text = new StringBuilder(length);
        int offset = 0;
        for (int i = 0; i < segments.size(); ++i) {
            LineSegment segment = segments.getSegment(i);
            text.append(segment.getText());
            Arrays.fill(faces, offset, offset + segment.length(), segment.getFormat());
            offset += segment.length();
        }
        return new Rendered(text.toString(), faces);
    }

    private static void assertFace(ClojureFormatter formatter, Line line, String token, int face) {
        Rendered rendered = render(formatter, line);
        assertEquals(line.getText(), rendered.text());
        int start = line.getText().indexOf(token);
        assertTrue(start >= 0, token);
        assertFace(rendered, start, start + token.length(), face);
    }

    private static void assertFace(Rendered rendered, int start, int end, int face) {
        for (int offset = start; offset < end; ++offset)
            assertEquals(face, rendered.faces()[offset], "face at " + offset + " of " + rendered.text());
    }

    private static Future<ClojureIndexProvider.Snapshot> deferredPublish(ExecutorService worker,
            ClojureIndexProvider provider, ClojureIndexProvider.Capture capture,
            CountDownLatch built, CountDownLatch publish) {
        return worker.submit(() -> {
            ClojureIncrementalReader.Update update;
            try {
                update = provider.build(capture);
            }
            finally {
                built.countDown();
            }
            publish.await();
            return provider.publish(capture, update);
        });
    }

    @Test
    public void ordinaryFormatterAndSyntaxOperationsDoNotBuildAnIndex() {
        EditorHarness h = clojure("(defn example [x] \"(hidden)\") ; [comment]\n");
        try {
            ClojureFormatter formatter = formatter(h);
            assertNull(formatter.existingIndexProvider());
            ClojureFormatter detached = new ClojureFormatter(h.buffer());
            try {
                assertNull(detached.existingIndexProvider());
                assertNull(detached.index());
                detached.parseBuffer();
                assertTrue(h.buffer().needsParsing(), "a detached formatter must not clear the owner's dirty state");
            }
            finally {
                detached.dispose();
            }

            formatter.parseBuffer();
            assertNull(formatter.existingIndexProvider());
            Line line = line(h, 0);
            int literal = line.getText().indexOf("hidden");
            assertEquals(LexicalContext.STRING, formatter.lexicalContextAt(line, literal).orElseThrow());
            assertNull(formatter.existingIndexProvider());
            assertEquals(LexicalContext.COMMENT,
                    formatter.lexicalContexts(line, line.length()).orElseThrow()[line.length()]);
            assertNull(formatter.existingIndexProvider());
            assertFace(formatter, line, "example", ClojureFormatter.DEFINITION);
            assertNull(formatter.existingIndexProvider());

            char[] masked = h.buffer().getMode().getSyntaxIterator(new Position(line, 0))
                    .hideSyntacticWhitespace(line);
            assertEquals(line.length(), masked.length);
            assertEquals('X', masked[literal]);
            assertEquals(' ', masked[line.getText().indexOf("comment")]);
            assertEquals('(', masked[0]);
            assertNull(formatter.existingIndexProvider());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void explicitIndexFollowsTypingAndRetainsReusableImmutableChunks() {
        StringBuilder source = new StringBuilder();
        for (int i = 0; i < 1000; ++i) {
            if (i != 0)
                source.append('\n');
            source.append("(def value-").append(i).append(' ').append(i).append(')');
        }
        String before = source.toString();
        EditorHarness h = clojure(before);
        try {
            ClojureFormatter formatter = formatter(h);
            assertNull(formatter.existingIndexProvider());
            ClojureIndexProvider.Snapshot old = formatter.index();
            assertNotNull(old);
            ClojureIndexProvider provider = formatter.existingIndexProvider();
            assertNotNull(provider);
            assertTrue(old.isCurrent());
            assertEquals(before, old.index().source().text());
            assertEquals(before.length(), provider.lastUpdate().charactersRead());
            int number = before.lastIndexOf("999");
            ClojureToken oldNumber = old.index().tokenAt(number);
            assertEquals("999", oldNumber.text());
            long revision = old.index().revision();

            h.cursor(999, line(h, 999).length() - 1).keys("0");
            String after = before.substring(0, before.length() - 1) + "0)";
            assertEquals(after, h.value());
            assertFalse(old.isCurrent());
            assertSame(old.index(), provider.capture().previous());
            ClojureIndexProvider.Snapshot current = formatter.index();
            assertNotNull(current);
            assertNotSame(old, current);
            assertTrue(current.isCurrent());
            assertEquals(after, current.index().source().text());
            assertEquals("9990", current.index().tokenAt(number).text());
            assertTrue(current.index().revision() > revision);
            assertTrue(provider.lastUpdate().charactersRead() < 8192);
            assertTrue(provider.lastUpdate().reusedChunks() > 0);
            assertSame(old.index().parts().get(0).index(), current.index().parts().get(0).index());
            assertEquals(before, old.index().source().text());
            assertEquals(revision, old.index().revision());
            assertEquals("999", oldNumber.text());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void setTextReplacementRejectsCapturedAndAlreadyBuiltWork() {
        EditorHarness h = clojure("(def old-name 1)");
        try {
            ClojureFormatter formatter = formatter(h);
            ClojureIndexProvider.Snapshot old = formatter.index();
            ClojureIndexProvider provider = formatter.existingIndexProvider();
            ClojureIndexProvider.Capture capture = provider.capture();
            ClojureIncrementalReader.Update update = provider.build(capture);
            ClojureToken oldName = old.index().tokenAt("(def ".length());
            int modCount = h.buffer().getModCount();
            h.buffer().setText("(def replacement 2)\n(replacement)");

            assertEquals(modCount, h.buffer().getModCount());
            assertFalse(old.isCurrent());
            assertNull(provider.publish(capture, update));
            assertThrows(CancellationException.class, () -> provider.build(capture));
            ClojureIndexProvider.Snapshot current = formatter.index();
            assertNotNull(current);
            assertTrue(current.isCurrent());
            assertEquals("(def replacement 2)\n(replacement)", current.index().source().text());
            assertEquals(h.buffer().getTextRevision(), current.index().revision());
            assertEquals("(def old-name 1)", old.index().source().text());
            assertEquals("old-name", oldName.text());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void undoAndDifferentEditWithSameModCountRejectAWaitingWorker() throws Exception {
        EditorHarness h = clojure("(def value 1)");
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch built = new CountDownLatch(1);
        CountDownLatch publish = new CountDownLatch(1);
        try {
            h.cursor(0, "(def value 1".length());
            EditCommands.insertNormalChar(h.editor(), '2');
            assertEquals("(def value 12)", h.value());
            ClojureFormatter formatter = formatter(h);
            ClojureIndexProvider.Snapshot old = formatter.index();
            ClojureIndexProvider provider = formatter.existingIndexProvider();
            ClojureIndexProvider.Capture capture = provider.capture();
            int modCount = h.buffer().getModCount();
            Future<ClojureIndexProvider.Snapshot> pending = deferredPublish(worker, provider, capture, built, publish);
            built.await();

            EditCommands.undo(h.editor());
            assertEquals("(def value 1)", h.value());
            assertFalse(old.isCurrent());
            h.cursor(0, "(def value 1".length());
            EditCommands.insertNormalChar(h.editor(), '3');
            assertEquals("(def value 13)", h.value());
            assertEquals(modCount, h.buffer().getModCount());
            assertTrue(h.buffer().getTextRevision() > capture.source().revision());
            publish.countDown();
            assertNull(pending.get());
            assertThrows(CancellationException.class, () -> provider.build(capture));

            ClojureIndexProvider.Snapshot current = formatter.index();
            assertNotNull(current);
            assertTrue(current.isCurrent());
            assertEquals("(def value 13)", current.index().source().text());
            assertEquals("(def value 12)", old.index().source().text());
            assertFalse(old.isCurrent());
        }
        finally {
            publish.countDown();
            worker.shutdownNow();
            h.close();
        }
    }

    @Test
    public void sameModeReplacementRejectsWaitingPublicationAndClosesTheOldGeneration() throws Exception {
        EditorHarness h = clojure("(def unchanged 1)");
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch built = new CountDownLatch(1);
        CountDownLatch publish = new CountDownLatch(1);
        try {
            ClojureFormatter oldFormatter = formatter(h);
            ClojureIndexProvider.Snapshot old = oldFormatter.index();
            ClojureIndexProvider oldProvider = oldFormatter.existingIndexProvider();
            ClojureIndexProvider.Capture capture = oldProvider.capture();
            Future<ClojureIndexProvider.Snapshot> pending = deferredPublish(worker, oldProvider, capture, built, publish);
            built.await();
            long revision = h.buffer().getTextRevision();
            long generation = h.buffer().getFormatterGeneration();
            h.buffer().setMode(h.buffer().getMode());

            assertEquals(revision, h.buffer().getTextRevision());
            assertTrue(h.buffer().getFormatterGeneration() > generation);
            assertFalse(old.isCurrent());
            assertTrue(oldProvider.isClosed());
            assertNull(oldProvider.lastUpdate());
            assertNull(oldProvider.capture());
            assertNull(oldFormatter.existingIndexProvider());
            oldFormatter.dispose();
            oldFormatter.dispose();
            oldProvider.close();
            assertNull(oldFormatter.index());
            assertNull(oldProvider.index());
            publish.countDown();
            assertNull(pending.get());
            assertThrows(CancellationException.class, () -> oldProvider.build(capture));

            ClojureFormatter freshFormatter = formatter(h);
            assertNotSame(oldFormatter, freshFormatter);
            assertNull(freshFormatter.existingIndexProvider());
            ClojureIndexProvider.Snapshot fresh = freshFormatter.index();
            assertNotNull(fresh);
            assertTrue(fresh.isCurrent());
            assertNotSame(oldProvider, freshFormatter.existingIndexProvider());
            assertNotSame(old.index(), fresh.index());
            assertEquals(old.index().source().text(), fresh.index().source().text());
            h.cursor(0, "(def unchanged 1".length()).keys("0");
            assertFalse(fresh.isCurrent());
            assertNull(oldProvider.index());
            assertNull(oldFormatter.index());
            assertEquals("(def unchanged 1)", old.index().source().text());
            assertEquals("(def unchanged 10)", freshFormatter.index().index().source().text());
        }
        finally {
            publish.countDown();
            worker.shutdownNow();
            h.close();
        }
    }

    @Test
    public void repeatedProviderCloseAndFormatterDisposeCannotReviveAfterAnEdit() {
        EditorHarness h = clojure("(def closed 1)");
        try {
            ClojureFormatter formatter = formatter(h);
            ClojureIndexProvider.Snapshot old = formatter.index();
            ClojureIndexProvider provider = formatter.existingIndexProvider();
            ClojureIndexProvider.Capture capture = provider.capture();
            ClojureIncrementalReader.Update update = provider.build(capture);
            provider.close();
            provider.close();
            assertTrue(provider.isClosed());
            assertFalse(old.isCurrent());
            assertNull(provider.lastUpdate());
            assertNull(provider.publish(capture, update));
            assertThrows(CancellationException.class, () -> provider.build(capture));
            h.cursor(0, "(def closed 1".length()).keys("0");
            assertNull(provider.capture());
            assertNull(provider.index());
            assertNull(formatter.index());
            formatter.dispose();
            formatter.dispose();
            assertNull(formatter.existingIndexProvider());
            assertNull(formatter.indexProvider());
            assertEquals("(def closed 1)", old.index().source().text());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void disposedBufferRelinksWithANewProviderRatherThanRevivingTheOldOne() {
        EditorHarness h = clojure("(def retained 1)");
        try {
            Buffer buffer = h.buffer();
            ClojureFormatter oldFormatter = formatter(h);
            ClojureIndexProvider.Snapshot old = oldFormatter.index();
            ClojureIndexProvider oldProvider = oldFormatter.existingIndexProvider();
            buffer.dispose();
            buffer.dispose();
            assertTrue(oldProvider.isClosed());
            assertFalse(old.isCurrent());
            assertNull(buffer.getFormatter());
            Editor.getBufferList().remove(buffer);
            buffer.relink();

            ClojureFormatter reopened = formatter(h);
            assertNotSame(oldFormatter, reopened);
            ClojureIndexProvider.Snapshot retained = reopened.index();
            assertNotNull(retained);
            assertTrue(retained.isCurrent());
            assertEquals("(def retained 1)", retained.index().source().text());
            assertNotSame(oldProvider, reopened.existingIndexProvider());
            h.cursor(0, "(def retained 1".length()).keys("0");
            assertFalse(retained.isCurrent());
            assertEquals("(def retained 10)", reopened.index().index().source().text());
            assertNull(oldProvider.capture());
            assertNull(oldFormatter.index());
            assertEquals("(def retained 1)", old.index().source().text());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void localFileReloadInvalidatesTheOldSnapshotAndBuiltUpdate(@TempDir Path directory) throws Exception {
        EditorHarness h = EditorHarness.create("other buffer");
        Buffer buffer = new Buffer(File.getInstance(directory.resolve("reload.clj").toString()));
        try {
            buffer.setMode(ClojureMode.create(90002));
            buffer.setText("(def before-reload 1)");
            ClojureFormatter formatter = assertInstanceOf(ClojureFormatter.class, buffer.getFormatter());
            ClojureIndexProvider.Snapshot old = formatter.index();
            ClojureIndexProvider provider = formatter.existingIndexProvider();
            ClojureIndexProvider.Capture capture = provider.capture();
            ClojureIncrementalReader.Update update = provider.build(capture);
            Files.writeString(directory.resolve("reload.clj"), "(def after-reload 2)\n(after-reload)\n");
            javax.swing.SwingUtilities.invokeAndWait(buffer::reload);

            assertFalse(old.isCurrent());
            assertNull(provider.publish(capture, update));
            assertThrows(CancellationException.class, () -> provider.build(capture));
            ClojureIndexProvider.Snapshot current = formatter.index();
            assertNotNull(current);
            assertTrue(current.isCurrent());
            assertEquals(List.of("(def after-reload 2)", "(after-reload)"),
                    current.index().topLevelForms().stream().map(ClojureForm::text).toList());
            assertEquals(buffer.getTextRevision(), current.index().revision());
            assertEquals("(def before-reload 1)", old.index().source().text());
        }
        finally {
            buffer.dispose();
            Editor.getBufferList().remove(buffer);
            h.close();
        }
    }

    @Test
    public void detachedAndNonClojureInstalledFormattersDoNotIndexMarkdownProse() {
        EditorHarness h = EditorHarness.create("# Prose\nNot a Clojure source buffer.").mode(MarkdownMode.getMode());
        try {
            ClojureFormatter embedded = new ClojureFormatter(h.buffer());
            try {
                TextLine code = new TextLine("(defn embedded [] \"body\") ; comment");
                assertFace(embedded, code, "embedded", ClojureFormatter.DEFINITION);
                assertFace(embedded, code, "\"body\"", ClojureFormatter.STRING);
                assertEquals(LexicalContext.COMMENT,
                        embedded.lexicalContextAt(code, code.length()).orElseThrow());
                assertEquals(LexicalContext.COMMENT,
                        embedded.lexicalContexts(code, code.length()).orElseThrow()[code.length()]);
                assertNull(embedded.index());
                assertNull(embedded.existingIndexProvider());
                assertFalse(embedded.parseBuffer());

                h.buffer().setFormatter(embedded);
                assertFace(embedded, code, "embedded", ClojureFormatter.DEFINITION);
                assertNull(embedded.indexProvider());
                assertNull(embedded.index());
                assertFalse(embedded.parseBuffer());
                h.buffer().setText("Entirely different prose, not a namespace.");
                assertNull(embedded.index());
                assertNull(embedded.existingIndexProvider());
                assertEquals("Entirely different prose, not a namespace.", h.buffer().getText());
            }
            finally {
                embedded.dispose();
            }
        }
        finally {
            h.close();
        }
    }

    private static Formatter[] embeddedFormatters(MarkdownFormatter formatter) throws Exception {
        Field languages = MarkdownFormatter.class.getDeclaredField("languages");
        languages.setAccessible(true);
        return (Formatter[]) languages.get(formatter);
    }

    private static ClojureFormatter embeddedClojure(MarkdownFormatter formatter) throws Exception {
        ClojureFormatter result = null;
        for (Formatter language : embeddedFormatters(formatter)) {
            if (language instanceof ClojureFormatter clojure) {
                assertNull(result, "one cached Clojure formatter per Markdown owner");
                result = clojure;
            }
        }
        assertNotNull(result, "the real Clojure fence must use the extension formatter");
        return result;
    }

    private static void assertEmbeddedFace(MarkdownFormatter owner, Line line,
            ClojureFormatter embedded, String token, int face) {
        Rendered rendered = render(owner, line);
        assertEquals(line.getText(), rendered.text());
        int start = line.getText().indexOf(token);
        assertTrue(start >= 0, token);
        for (int offset = start; offset < start + token.length(); ++offset)
            assertEquals(embedded.getColor(face), owner.getColor(rendered.faces()[offset]), token + " at " + offset);
    }

    @Test
    public void realMarkdownFencesRemainIndexFreeAcrossOwnerReplacementAndDisposal() throws Exception {
        if (!(Editor.getModeList().getModeFromModeName(ClojureMode.NAME) instanceof ClojureMode))
            Editor.getModeList().register(new ClojureModes());
        EditorHarness h = EditorHarness.create("# Prose\n```clojure\n(defn fenced [] \"body\") ; comment\n```\nAfter.")
                .mode(MarkdownMode.getMode());
        try {
            MarkdownFormatter owner = assertInstanceOf(MarkdownFormatter.class, h.buffer().getFormatter());
            owner.parseBuffer();
            render(owner, line(h, 2));
            ClojureFormatter first = embeddedClojure(owner);
            assertEmbeddedFace(owner, line(h, 2), first, "fenced", ClojureFormatter.DEFINITION);
            assertEmbeddedFace(owner, line(h, 2), first, "\"body\"", ClojureFormatter.STRING);
            assertEmbeddedFace(owner, line(h, 2), first, "; comment", ClojureFormatter.COMMENT);
            assertNull(first.existingIndexProvider());
            assertNull(first.index());

            h.buffer().setMode(h.buffer().getMode());
            for (Formatter cached : embeddedFormatters(owner))
                assertNull(cached);
            MarkdownFormatter replacement = assertInstanceOf(MarkdownFormatter.class, h.buffer().getFormatter());
            replacement.parseBuffer();
            render(replacement, line(h, 2));
            ClojureFormatter second = embeddedClojure(replacement);
            assertNotSame(first, second);
            assertEmbeddedFace(replacement, line(h, 2), second, "fenced", ClojureFormatter.DEFINITION);
            assertNull(second.existingIndexProvider());
            assertNull(second.index());
            h.buffer().dispose();
            h.buffer().dispose();
            for (Formatter cached : embeddedFormatters(replacement))
                assertNull(cached);

            // A disposed embedded formatter cannot acquire ownership even if installed later.
            h.buffer().setMode(ClojureMode.create(90003));
            h.buffer().setFormatter(first);
            assertNull(first.index());
            assertNull(first.existingIndexProvider());
            h.buffer().setFormatter(second);
            assertNull(second.index());
            assertNull(second.existingIndexProvider());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void definitionFacesRespectMetadataCuratedDefinersAndDefmethodOperands() {
        EditorHarness h = clojure("(defn-\n  ^{:private true\n    :doc \"hidden\"}\n  secret-name\n  [x] x)\n"
                + "(deffoo ordinary-name [])\n"
                + "(clojure.core/defn qualified-name [] nil)\n"
                + "(defmethod dispatch-on\n  dispatch-value [x] x)\n"
                + "(defmethod dispatch-on :keyword [x] x)");
        try {
            ClojureFormatter formatter = formatter(h);
            formatter.parseBuffer();
            assertFace(formatter, line(h, 0), "defn-", ClojureFormatter.KEYWORD);
            assertFace(formatter, line(h, 1), ":private", ClojureFormatter.KEYWORD);
            assertFace(formatter, line(h, 2), "\"hidden\"", ClojureFormatter.STRING);
            assertFace(formatter, line(h, 3), "secret-name", ClojureFormatter.DEFINITION);
            assertFace(formatter, line(h, 5), "deffoo", ClojureFormatter.FUNCTION);
            assertFace(formatter, line(h, 5), "ordinary-name", ClojureFormatter.TEXT);
            assertFace(formatter, line(h, 6), "clojure.core/defn", ClojureFormatter.KEYWORD);
            assertFace(formatter, line(h, 6), "qualified-name", ClojureFormatter.DEFINITION);
            assertFace(formatter, line(h, 7), "dispatch-on", ClojureFormatter.FUNCTION);
            assertFace(formatter, line(h, 8), "dispatch-value", ClojureFormatter.TEXT);
            assertFace(formatter, line(h, 9), "dispatch-on", ClojureFormatter.FUNCTION);
            assertFace(formatter, line(h, 9), ":keyword", ClojureFormatter.KEYWORD);
            assertNull(formatter.existingIndexProvider());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void tabsPreserveAllExpandedColumnsAndTheFacesAfterThem() {
        EditorHarness h = clojure("\t(defn\tname\t[x]\t\"body\")\t; end");
        try {
            h.buffer().setProperty(Property.TAB_WIDTH, 4);
            ClojureFormatter formatter = formatter(h);
            formatter.parseBuffer();
            Rendered rendered = render(formatter, line(h, 0));
            assertEquals("    (defn   name    [x] \"body\") ; end", rendered.text().replace('^', ' '));
            assertEquals(37, rendered.faces().length);
            assertFace(rendered, 5, 9, ClojureFormatter.KEYWORD);
            assertFace(rendered, 12, 16, ClojureFormatter.DEFINITION);
            assertFace(rendered, 24, 30, ClojureFormatter.STRING);
            assertFace(rendered, 32, 37, ClojureFormatter.COMMENT);
            assertNull(formatter.existingIndexProvider());
        }
        finally {
            h.close();
        }
    }

    private static LexicalContext[] neutralContexts(Line line) {
        LexicalContext[] expected = new LexicalContext[line.length() + 1];
        Arrays.fill(expected, LexicalContext.NEUTRAL);
        return expected;
    }

    private static void literalContexts(LexicalContext[] expected, String text, String literal,
            int prefixLength, LexicalContext context) {
        int start = text.indexOf(literal);
        assertTrue(start >= 0, literal);
        Arrays.fill(expected, start + prefixLength, start + literal.length(), context);
    }

    @Test
    public void pointAndBulkContextsAgreeAtEveryOffsetWithLiteralAndCommentBoundariesPinned() {
        EditorHarness h = clojure("(f \"a;()\" #\"[a-z;()]\" \\; \\newline ; real)\n"
                + "(f \"open\nclose\" x)\n(re-find #\"open\nclose\" y)\n"
                + "\\u0041 ; tail\n'(ordinary)\n#! /usr/bin/env clojure");
        try {
            ClojureFormatter formatter = formatter(h);
            formatter.parseBuffer();
            int number = 0;
            for (Line line = h.buffer().getFirstLine(); line != null; line = line.next(), ++number) {
                String text = line.getText();
                LexicalContext[] expected = neutralContexts(line);
                switch (number) {
                    case 0 -> {
                        literalContexts(expected, text, "\"a;()\"", 1, LexicalContext.STRING);
                        literalContexts(expected, text, "#\"[a-z;()]\"", 2, LexicalContext.STRING);
                        literalContexts(expected, text, "\\;", 1, LexicalContext.OPAQUE);
                        literalContexts(expected, text, "\\newline", 1, LexicalContext.OPAQUE);
                        Arrays.fill(expected, text.lastIndexOf(';') + 1, expected.length, LexicalContext.COMMENT);
                    }
                    case 1, 3 -> Arrays.fill(expected, text.indexOf('"') + 1, expected.length, LexicalContext.STRING);
                    case 2, 4 -> Arrays.fill(expected, 0, text.indexOf('"') + 1, LexicalContext.STRING);
                    case 5 -> {
                        literalContexts(expected, text, "\\u0041", 1, LexicalContext.OPAQUE);
                        Arrays.fill(expected, text.indexOf(';') + 1, expected.length, LexicalContext.COMMENT);
                    }
                    case 7 -> Arrays.fill(expected, 1, expected.length, LexicalContext.COMMENT);
                    default -> { }
                }
                assertArrayEquals(expected, formatter.lexicalContexts(line, line.length()).orElseThrow(), "line " + number);
                for (int offset = 0; offset <= line.length(); ++offset) {
                    assertEquals(expected[offset], formatter.lexicalContextAt(line, offset).orElseThrow(),
                            "point at " + number + ":" + offset);
                    assertArrayEquals(Arrays.copyOf(expected, offset + 1),
                            formatter.lexicalContexts(line, offset).orElseThrow(), "bulk through " + number + ":" + offset);
                }
            }
            assertEquals(8, number);
            assertNull(formatter.existingIndexProvider());
        }
        finally {
            h.close();
        }
    }
}
