/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.armedbear.j.Buffer;
import org.armedbear.j.ClipboardCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.Formatter;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegment;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.LocalTag;
import org.armedbear.j.TextStyle;
import org.armedbear.j.mode.markdown.MarkdownFormatter;
import org.armedbear.j.mode.markdown.MarkdownMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class EdnLifecycleTest {
    private static Line line(Buffer buffer, int row) {
        Line line = buffer.getFirstLine();
        for (int i = 0; i < row; ++i)
            line = line.next();
        return line;
    }

    private static int indentation(Buffer buffer, int row) {
        return buffer.getMode().getCorrectIndentation(line(buffer, row), buffer);
    }

    private static int face(Formatter formatter, Line line, String token) {
        LineSegmentList segments = formatter.formatLine(line);
        int[] faces = new int[line.length()];
        int offset = 0;
        for (int i = 0; i < segments.size(); ++i) {
            LineSegment segment = segments.getSegment(i);
            Arrays.fill(faces, offset, offset + segment.length(), segment.getFormat());
            offset += segment.length();
        }
        return faces[line.getText().indexOf(token)];
    }

    private static ClojureFormatter formatter(Buffer buffer) {
        return assertInstanceOf(ClojureFormatter.class, buffer.getFormatter());
    }

    @Test
    public void clojureToEdnToClojureDiscardsThePreviousLayoutAndFacePolicy() {
        EditorHarness h = EditorHarness.create("(when test\nbody)\n").mode(ClojureMode.create(90090));
        try {
            Buffer buffer = h.buffer();
            ClojureFormatter code = formatter(buffer);
            assertFalse(code.isDataOnly());
            ClojureIndexProvider.Snapshot codeSnapshot = code.index();
            assertEquals(2, indentation(buffer, 1));
            assertEquals(ClojureFormatter.FUNCTION, face(code, line(buffer, 0), "when"));

            // Tags belong to the previous mode's owner and must not survive the switch.
            buffer.setTags(List.of(new LocalTag("clojure-tag", line(buffer, 0))));
            buffer.setMode(EdnMode.create(90091));
            assertNull(buffer.getTags());
            ClojureFormatter data = formatter(buffer);
            assertNotSame(code, data);
            assertTrue(data.isDataOnly());
            assertFalse(codeSnapshot.isCurrent());
            assertNull(code.existingIndexProvider());
            assertNull(code.index());
            assertFalse(code.parseBuffer());
            assertEquals(1, indentation(buffer, 1));
            assertEquals(ClojureFormatter.TEXT, face(data, line(buffer, 0), "when"));
            ClojureIndexProvider.Snapshot dataSnapshot = data.index();
            assertTrue(dataSnapshot.isCurrent());
            assertNotSame(codeSnapshot.index(), dataSnapshot.index());

            buffer.setTags(List.of(new LocalTag("edn-tag", line(buffer, 0))));
            buffer.setMode(ClojureMode.create(90092));
            assertNull(buffer.getTags());
            ClojureFormatter again = formatter(buffer);
            assertFalse(again.isDataOnly());
            assertFalse(dataSnapshot.isCurrent());
            assertNull(data.index());
            assertNull(data.existingIndexProvider());
            assertEquals(2, indentation(buffer, 1));
            assertEquals(ClojureFormatter.FUNCTION, face(again, line(buffer, 0), "when"));
            h.assertText("(when test\nbody)\n");
        }
        finally {
            h.close();
        }
    }

    @Test
    public void anOppositePolicyFormatterNeverIndexesOrLaysOutTheBuffer() {
        EditorHarness h = EditorHarness.create("(when test\nbody)\n").mode(EdnMode.create(90093));
        try {
            Buffer buffer = h.buffer();
            ClojureFormatter code = new ClojureFormatter(buffer);
            buffer.setFormatter(code);
            assertNull(code.index());
            assertNull(code.existingIndexProvider());
            assertFalse(code.parseBuffer());
            // The scope refuses mismatched policy and leaves the line as it is.
            assertEquals(0, indentation(buffer, 1));
            assertNull(code.lastIndentationCost());

            buffer.setMode(ClojureMode.create(90094));
            ClojureFormatter data = new ClojureFormatter(buffer, true);
            buffer.setFormatter(data);
            assertNull(data.index());
            assertNull(data.existingIndexProvider());
            assertFalse(data.parseBuffer());
            assertEquals(0, indentation(buffer, 1));
            assertNull(data.lastIndentationCost());
            h.assertText("(when test\nbody)\n");
        }
        finally {
            h.close();
        }
    }

    @Test
    public void aWaitingCodePublicationIsRejectedAfterSwitchingToEdn() throws Exception {
        EditorHarness h = EditorHarness.create("(when ready\nbody)").mode(ClojureMode.create(90095));
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch built = new CountDownLatch(1);
        CountDownLatch publish = new CountDownLatch(1);
        try {
            ClojureFormatter code = formatter(h.buffer());
            ClojureIndexProvider.Snapshot old = code.index();
            ClojureIndexProvider provider = code.existingIndexProvider();
            ClojureIndexProvider.Capture capture = provider.capture();
            Future<ClojureIndexProvider.Snapshot> pending = worker.submit(() -> {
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
            built.await();
            h.buffer().setMode(EdnMode.create(90096));
            assertTrue(provider.isClosed());
            assertFalse(old.isCurrent());
            publish.countDown();
            assertNull(pending.get());
            assertNull(code.index());

            ClojureFormatter data = formatter(h.buffer());
            assertTrue(data.isDataOnly());
            ClojureIndexProvider.Snapshot fresh = data.index();
            assertTrue(fresh.isCurrent());
            assertNotSame(provider, data.existingIndexProvider());
            assertEquals(1, indentation(h.buffer(), 1));
        }
        finally {
            publish.countDown();
            worker.shutdownNow();
            h.close();
        }
    }

    @Test
    public void incrementalEditsAndUndoRefreshTheDataLayout() {
        EditorHarness h = EditorHarness.create("[when test\nbody]\n").mode(EdnMode.create(90097));
        try {
            Buffer buffer = h.buffer();
            ClojureIndexProvider.Snapshot before = formatter(buffer).index();
            assertEquals(1, indentation(buffer, 1));
            h.cursor(0, 0);
            ClipboardCommands.paste(h.editor(), "{:k ", false);
            assertEquals(5, indentation(buffer, 1));
            assertFalse(before.isCurrent());
            assertEquals(buffer.getText(), formatter(buffer).index().index().source().text());
            h.keys("<C-z>");
            h.assertText("[when test\nbody]\n");
            assertEquals(1, indentation(buffer, 1));
        }
        finally {
            h.close();
        }
    }

    @Test
    public void reloadingAProjectEdnFileDoesNotReuseTheOldDataModel(@TempDir Path directory) throws Exception {
        EditorHarness h = EditorHarness.create("other");
        Path path = directory.resolve("deps.edn");
        Buffer buffer = new Buffer(File.getInstance(path.toString()));
        try {
            buffer.setMode(EdnMode.create(90098));
            buffer.setText("{:deps\n{}}");
            ClojureFormatter formatter = formatter(buffer);
            ClojureIndexProvider.Snapshot old = formatter.index();
            assertEquals(1, indentation(buffer, 1));
            Files.writeString(path, "{:paths [\"src\"\n\"test\"]}\n");
            javax.swing.SwingUtilities.invokeAndWait(buffer::reload);
            assertFalse(old.isCurrent());
            assertEquals(9, indentation(buffer, 1));
            ClojureIndexProvider.Snapshot current = formatter(buffer).index();
            assertTrue(current.isCurrent());
            assertEquals(buffer.getTextRevision(), current.index().revision());
        }
        finally {
            buffer.dispose();
            Editor.getBufferList().remove(buffer);
            h.close();
        }
    }

    @Test
    public void disposingThePrimaryDataFormatterClosesItsProviderForGood() {
        EditorHarness h = EditorHarness.create("{:a 1}").mode(EdnMode.create(90099));
        try {
            ClojureFormatter data = formatter(h.buffer());
            ClojureIndexProvider.Snapshot snapshot = data.index();
            ClojureIndexProvider provider = data.existingIndexProvider();
            data.dispose();
            data.dispose();
            assertTrue(provider.isClosed());
            assertFalse(snapshot.isCurrent());
            assertNull(data.indexProvider());
            assertNull(data.index());
            assertFalse(data.parseBuffer());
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

    private static ClojureFormatter embeddedData(MarkdownFormatter formatter) throws Exception {
        ClojureFormatter result = null;
        for (Formatter language : embeddedFormatters(formatter))
            if (language instanceof ClojureFormatter clojure && clojure.isDataOnly()) {
                assertNull(result, "one cached EDN formatter per Markdown owner");
                result = clojure;
            }
        assertNotNull(result, "the EDN fence must use the data formatter");
        return result;
    }

    @Test
    public void ednFencesStayLineLocalDataAndIndexFreeAcrossOwnerReplacement() throws Exception {
        if (!(Editor.getModeList().getModeFromModeName(EdnMode.NAME) instanceof EdnMode))
            Editor.getModeList().register(new ClojureModes());
        EditorHarness h = EditorHarness.create("# Prose\n```edn\n(defn fenced [] \"body\") ; note\n```\nAfter.")
                .mode(MarkdownMode.getMode());
        try {
            MarkdownFormatter owner = assertInstanceOf(MarkdownFormatter.class, h.buffer().getFormatter());
            owner.parseBuffer();
            Line fenced = line(h.buffer(), 2);
            owner.formatLine(fenced);
            ClojureFormatter first = embeddedData(owner);
            assertEquals(first.getColor(ClojureFormatter.TEXT), owner.getColor(face(owner, fenced, "fenced")));
            assertEquals(first.getColor(ClojureFormatter.STRING), owner.getColor(face(owner, fenced, "\"body\"")));
            assertEquals(first.getColor(ClojureFormatter.COMMENT), owner.getColor(face(owner, fenced, "; note")));
            assertEquals(first.getStyle(ClojureFormatter.TEXT) & ~TextStyle.ITALIC,
                    owner.getStyle(face(owner, fenced, "fenced")) & ~TextStyle.ITALIC);
            assertNull(first.existingIndexProvider());
            assertNull(first.index());
            assertFalse(first.parseBuffer());

            h.buffer().setMode(h.buffer().getMode());
            for (Formatter cached : embeddedFormatters(owner))
                assertNull(cached);
            MarkdownFormatter replacement = assertInstanceOf(MarkdownFormatter.class, h.buffer().getFormatter());
            replacement.parseBuffer();
            replacement.formatLine(fenced);
            ClojureFormatter second = embeddedData(replacement);
            assertNotSame(first, second);
            assertEquals(second.getColor(ClojureFormatter.TEXT),
                    replacement.getColor(face(replacement, fenced, "fenced")));
            assertEquals(second.getStyle(ClojureFormatter.TEXT) & ~TextStyle.ITALIC,
                    replacement.getStyle(face(replacement, fenced, "fenced")) & ~TextStyle.ITALIC);
            assertNull(second.index());

            // A disposed embedded formatter cannot take ownership even when installed under EDN.
            h.buffer().setMode(EdnMode.create(90100));
            h.buffer().setFormatter(first);
            assertNull(first.index());
            assertNull(first.existingIndexProvider());
        }
        finally {
            h.close();
        }
    }
}
