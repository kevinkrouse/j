/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.mode.text.PlainTextFormatter;
import org.armedbear.j.mode.text.PlainTextMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class FormatterLifecycleTest {
    private static final class FollowingFormatter extends Formatter implements Buffer.Follower {
        private final Formatter text;
        int changes;
        int releases;
        int parses;

        FollowingFormatter(Buffer buffer) {
            this.buffer = buffer;
            text = new PlainTextFormatter(buffer);
            buffer.addFollower(this);
        }

        @Override
        public void textChanged() { ++changes; }

        @Override
        public void vcsChecked() {}

        @Override
        public boolean parseBuffer() {
            ++parses;
            return super.parseBuffer();
        }

        @Override
        public void dispose() {
            ++releases;
            buffer.removeFollower(this);
            text.dispose();
        }

        @Override
        public LineSegmentList formatLine(Line line) { return text.formatLine(line); }

        @Override
        public FormatTable getFormatTable() { return text.getFormatTable(); }
    }

    private static final class FollowingMode extends AbstractMode {
        final List<FollowingFormatter> made = new ArrayList<>();

        FollowingMode() { super(99999, "Lifecycle test"); }

        @Override
        public Formatter getFormatter(Buffer buffer) {
            FollowingFormatter formatter = new FollowingFormatter(buffer);
            made.add(formatter);
            return formatter;
        }
    }

    @Test
    public void sameInstanceKeepsItsSubscriptionButReplacementReleasesIt() {
        EditorHarness h = EditorHarness.create("one");
        try {
            Buffer buffer = h.buffer();
            FollowingFormatter first = new FollowingFormatter(buffer);
            buffer.setFormatter(first);
            long generation = buffer.getFormatterGeneration();
            buffer.setFormatter(first);
            buffer.setText("two");
            assertEquals(1, first.changes);
            assertEquals(0, first.releases);
            assertEquals(generation, buffer.getFormatterGeneration());

            FollowingFormatter next = new FollowingFormatter(buffer);
            buffer.setFormatter(next);
            assertTrue(buffer.getFormatterGeneration() > generation);
            buffer.setText("three");
            assertEquals(1, first.changes);
            assertEquals(1, first.releases);
            assertEquals(1, next.changes);
            assertEquals(0, next.releases);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void sameModeReplacementAndRepeatedDisposeDoNotRetainResources() {
        FollowingMode mode = new FollowingMode();
        EditorHarness h = EditorHarness.create("source");
        try {
            h.mode(mode);
            FollowingFormatter first = mode.made.get(0);
            long generation = h.buffer().getFormatterGeneration();
            h.buffer().setMode(mode);
            FollowingFormatter next = mode.made.get(1);
            assertEquals(1, first.releases);
            assertTrue(h.buffer().getFormatterGeneration() > generation);
            h.buffer().dispose();
            h.buffer().dispose();
            h.buffer().setText("after close");
            assertEquals(1, first.releases);
            assertEquals(1, next.releases);
            assertEquals(0, next.changes);
            assertNull(h.buffer().getFormatter());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void fileHistoryReplacementReleasesTheInitialFormatter(@TempDir Path directory) {
        EditorHarness h = EditorHarness.create();
        try {
            FollowingMode initial = new FollowingMode();
            File file = File.getInstance(directory.resolve("history.txt").toString());
            FileHistoryEntry entry = new FileHistoryEntry();
            entry.setName(file.netPath());
            entry.setMode(PlainTextMode.getMode().toString());
            FileHistory.getFileHistory().store(entry);
            Buffer opened = new Buffer(file) {
                @Override
                public Mode getDefaultMode() { return initial; }
            };
            try {
                opened.initialize();
                assertEquals(1, initial.made.get(0).releases);
                assertSame(PlainTextMode.getMode(), opened.getMode());
                assertInstanceOf(PlainTextFormatter.class, opened.getFormatter());
            }
            finally {
                opened.dispose();
                Editor.getBufferList().remove(opened);
            }
        }
        finally {
            h.close();
        }
    }

    @Test
    public void relinkingRecreatesRatherThanRevivingADisposedFormatter() {
        EditorHarness h = EditorHarness.create("retained source");
        try {
            FollowingMode mode = new FollowingMode();
            h.mode(mode);
            FollowingFormatter closed = mode.made.get(0);
            h.buffer().dispose();
            Editor.getBufferList().remove(h.buffer());
            h.buffer().relink();
            FollowingFormatter reopened = mode.made.get(1);
            h.buffer().setText("new source");
            assertEquals(1, closed.releases);
            assertEquals(0, closed.changes);
            assertEquals(1, reopened.changes);
            assertSame(reopened, h.buffer().getFormatter());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void killAndRelinkPreserveCustomFormatterConstruction(@TempDir Path directory) {
        EditorHarness h = EditorHarness.create("other buffer");
        Buffer custom = new Buffer(File.getInstance(directory.resolve("custom.txt").toString()));
        List<FollowingFormatter> made = new ArrayList<>();
        try {
            custom.setMode(PlainTextMode.getMode());
            custom.setText("custom source");
            custom.setFormatterFactory(() -> {
                FollowingFormatter formatter = new FollowingFormatter(custom);
                made.add(formatter);
                return formatter;
            });
            FollowingFormatter first = made.get(0);
            custom.kill();
            assertEquals(1, first.releases);
            assertNull(custom.getFormatter());
            custom.setNeedsParsing(true);
            custom.refreshParse();
            assertEquals(0, first.parses);

            custom.relink();
            FollowingFormatter reopened = made.get(1);
            custom.refreshParse();
            custom.setText("edited source");
            assertSame(reopened, custom.getFormatter());
            assertEquals(1, reopened.parses);
            assertEquals(1, reopened.changes);
            assertEquals(0, first.changes);
            assertEquals(1, first.releases);
        }
        finally {
            custom.dispose();
            Editor.getBufferList().remove(custom);
            h.close();
        }
    }
}
