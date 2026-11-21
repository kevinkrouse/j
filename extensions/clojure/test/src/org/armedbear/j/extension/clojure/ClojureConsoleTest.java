/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.Buffer;
import org.armedbear.j.EditorHarness;
import org.junit.jupiter.api.Test;

public class ClojureConsoleTest {
    /** A console whose drains are collected, so the test controls when they run. */
    private static final class Deferred {
        final ClojureConsole console;
        final List<Runnable> drains = new ArrayList<>();
        Deferred(String title, int lineCap) {
            console = new ClojureConsole(title, lineCap, drains::add);
        }
        void drainAll() {
            while (!drains.isEmpty())
                drains.remove(0).run();
        }
    }

    /** Joins buffer lines with the separator between them; the trailing empty line is the final newline. */
    private static String text(Buffer buffer) {
        StringBuilder sb = new StringBuilder();
        var line = buffer.getFirstLine();
        while (line != null) {
            sb.append(line.getText());
            if (line.next() != null)
                sb.append('\n');
            line = line.next();
        }
        return sb.toString();
    }

    @Test
    void appendsAreCoalescedIntoTheBuffer() {
        Deferred d = new Deferred("Clojure Output", 100);
        try {
            d.console.append("hello ");
            d.console.append("world\n");
            assertEquals(1, d.drains.size(), "a burst schedules one drain");
            d.drainAll();
            assertEquals("hello world\n", text(d.console));
        }
        finally {
            d.console.dispose();
        }
    }

    @Test
    void overflowInsertsADropMarkerAndKeepsTheNewestLines() {
        Deferred d = new Deferred("Clojure Output", 3);
        try {
            for (int i = 0; i < 10; ++i)
                d.console.append("line" + i + "\n");
            d.drainAll();
            String rendered = text(d.console);
            assertTrue(rendered.contains("chunks dropped"), "expected a drop marker: " + rendered);
            assertTrue(rendered.contains("line9"), "newest line must survive: " + rendered);
            assertFalse(rendered.contains("line0\n"), "oldest line must be dropped: " + rendered);
            assertTrue(d.console.getLineCount() <= 4, "line count stays bounded: " + d.console.getLineCount());
        }
        finally {
            d.console.dispose();
        }
    }

    @Test
    void theConsoleIsReadOnlyAndNeverModified() {
        Deferred d = new Deferred("Clojure Messages", 50);
        try {
            d.console.append("a\nb\n");
            d.drainAll();
            assertTrue(d.console.isReadOnly());
            assertFalse(d.console.isModified());
            assertFalse(d.console.supportsUndo());
        }
        finally {
            d.console.dispose();
        }
    }

    @Test
    void aBurstStaysBoundedUnderTheLineCap() {
        Deferred d = new Deferred("Clojure Output", 100);
        try {
            for (int i = 0; i < 5000; ++i)
                d.console.append("x" + i + "\n");
            d.drainAll();
            assertTrue(d.console.getLineCount() <= 101, "bounded under cap: " + d.console.getLineCount());
            String rendered = text(d.console);
            assertTrue(rendered.contains("x4999"), "newest survives: " + rendered);
            assertFalse(rendered.contains("x0\n"), "oldest dropped");
        }
        finally {
            d.console.dispose();
        }
    }

    @Test
    void aRealEditorCanDisplayTheConsoleWithoutError() throws Exception {
        EditorHarness harness = EditorHarness.create("placeholder");
        // Default scheduler: drains on the real EDT, exercising the display path.
        ClojureConsole console = new ClojureConsole("Clojure Output", 100);
        try {
            harness.editor().show(console);
            console.append("streamed output\n");
            // Drain through the real EDT to exercise the display path.
            javax.swing.SwingUtilities.invokeAndWait(() -> {});
            assertEquals("streamed output\n", text(console));
        }
        finally {
            console.dispose();
            harness.close();
        }
    }

    /** A console whose drains run immediately, so trimToCap (not the coalescer) bounds it. */
    private static final class Immediate {
        final ClojureConsole console;
        Immediate(String title, int lineCap) {
            console = new ClojureConsole(title, lineCap, Runnable::run);
        }
    }

    @Test
    void trimToCapActuallyTrimsWhenEveryAppendDrains() {
        Immediate d = new Immediate("Clojure Output", 4);
        try {
            for (int i = 0; i < 50; ++i)
                d.console.append("line" + i + "\n");
            // Synchronous drains mean the coalescer never drops; trimToCap bounds it.
            assertTrue(d.console.getLineCount() <= 5,
                    "trimToCap keeps the line count at the cap: " + d.console.getLineCount());
            String rendered = text(d.console);
            assertTrue(rendered.contains("line49"), "newest survives: " + rendered);
            assertFalse(rendered.contains("line0\n"), "oldest trimmed: " + rendered);
            assertFalse(rendered.contains("chunks dropped"),
                    "no coalescer drops when drains are synchronous: " + rendered);
        }
        finally {
            d.console.dispose();
        }
    }

    @Test
    void aSingleLineNeverGrowsPastTheLineCap() {
        Immediate d = new Immediate("Clojure Output", 100);
        try {
            // 25000 chars with no newlines: without a per-line cap this is one
            // 25000-char line. With the 10000 cap it must break into >=3 lines.
            d.console.append("x".repeat(25000));
            int maxLine = 0;
            int total = 0;
            int lines = 0;
            for (var line = d.console.getFirstLine(); line != null; line = line.next()) {
                int len = line.getText().length();
                maxLine = Math.max(maxLine, len);
                total += len;
                ++lines;
            }
            assertEquals(10000, maxLine, "lines break exactly at the per-line cap: " + maxLine);
            assertTrue(lines >= 3, "25000 chars span at least 3 capped lines: " + lines);
            assertEquals(25000, total, "no characters lost to the break: " + total);
        }
        finally {
            d.console.dispose();
        }
    }

    @Test
    void aRetiredConsoleIgnoresLateAppends() {
        Immediate d = new Immediate("Clojure Output", 10);
        d.console.append("before\n");
        d.console.retire();
        d.console.append("after\n");
        assertFalse(text(d.console).contains("after"), "late append after retire is dropped");
    }

    @Test
    void aUserKillDoesNotDropRoutedOutput() {
        // The user's close (Esc/q) must not set the dead flag: the runtime still
        // holds the console, so output routed while it is hidden is kept and
        // visible once it is relinked.
        Immediate d = new Immediate("Clojure Output", 10);
        d.console.relink(); // list it so kill() runs the real teardown path
        d.console.kill();
        d.console.append("routed-while-hidden\n");
        d.console.relink();
        assertTrue(text(d.console).contains("routed-while-hidden"),
                "output routed while hidden is retained and shown after relink");
        d.console.retire(); // remove from the global buffer list
    }

    @Test
    void retireThenRelinkRestoresAppending() {
        Immediate d = new Immediate("Clojure Output", 10);
        d.console.relink();
        d.console.retire();
        d.console.relink();
        d.console.append("alive-again\n");
        assertTrue(text(d.console).contains("alive-again"), "relink after retire restores appends");
        d.console.retire();
    }

    @Test
    void nonPositiveLineCapIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ClojureConsole("bad", 0));
        assertThrows(IllegalArgumentException.class, () -> new ClojureConsole("bad", 1));
    }
}
