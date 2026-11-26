/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.Position;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClojureSourceCaptureTest {
    @Test
    void regionCapturesExactTextCoordinatesAndSnapshot(@TempDir Path directory) {
        EditorHarness h = EditorHarness.create("first\n  (+ 1\n     2)\nlast")
                .mode(ClojureMode.create(90142));
        try {
            Buffer buffer = h.buffer();
            buffer.setFile(File.getInstance(directory.resolve("source.clj").toString()));
            Editor editor = h.editor();
            editor.setDot(buffer.getLine(2), 6);
            editor.setMark(new Position(buffer.getLine(1), 2));
            var captured = ClojureSourceCapture.capture(editor, ClojureSourceCapture.Kind.REGION);
            assertEquals("(+ 1\n     2", captured.source());
            assertEquals(2, captured.line());
            assertEquals(2, captured.column());
            buffer.setText("replaced");
            assertEquals("(+ 1\n     2", captured.source());
        } finally {
            h.close();
        }
    }

    @Test
    void formAndFileCaptureUseCurrentBufferContents(@TempDir Path directory) {
        EditorHarness h = EditorHarness.create("; heading\n(comment\n  (inc 4))\n")
                .mode(ClojureMode.create(90144));
        try {
            Buffer buffer = h.buffer();
            buffer.setFile(File.getInstance(directory.resolve("source.clj").toString()));
            h.editor().setDot(buffer.getLine(2), 4);
            var form = ClojureSourceCapture.capture(h.editor(), ClojureSourceCapture.Kind.DEFN);
            assertEquals("(inc 4)", form.source());
            assertEquals(3, form.line());
            assertEquals(2, form.column());
            var file = ClojureSourceCapture.capture(h.editor(), ClojureSourceCapture.Kind.FILE);
            assertEquals("; heading\n(comment\n  (inc 4))", file.source());
            assertEquals(1, file.line());
            assertEquals(0, file.column());
        } finally {
            h.close();
        }
    }

    @Test
    void captureRecordsGoverningNamespaceForm(@TempDir Path directory) {
        EditorHarness h = EditorHarness.create("(ns app.core\n  (:require [clojure.string :as str]))\n\n(defn f []\n  (str/upper-case \"x\"))\n")
                .mode(ClojureMode.create(90145));
        try {
            Buffer buffer = h.buffer();
            buffer.setFile(File.getInstance(directory.resolve("core.clj").toString()));
            h.editor().setDot(buffer.getLine(4), 4);
            var form = ClojureSourceCapture.capture(h.editor(), ClojureSourceCapture.Kind.DEFN);
            assertEquals("(defn f []\n  (str/upper-case \"x\"))", form.source());
            assertNotNull(form.namespace());
            assertEquals("app.core", form.namespace().name());
            assertEquals("(ns app.core\n  (:require [clojure.string :as str]))", form.namespace().form());
            assertTrue(form.namespace().complete());
            var file = ClojureSourceCapture.capture(h.editor(), ClojureSourceCapture.Kind.FILE);
            assertEquals(form.namespace(), file.namespace());
            buffer.setText("(defn f []\n  1)\n");
            h.editor().setDot(buffer.getLine(1), 2);
            var plain = ClojureSourceCapture.capture(h.editor(), ClojureSourceCapture.Kind.DEFN);
            assertEquals("(defn f []\n  1)", plain.source());
            assertNull(plain.namespace());
        } finally {
            h.close();
        }
    }

    @Test
    void regionRequiresNonemptyContiguousSelection(@TempDir Path directory) {
        EditorHarness h = EditorHarness.create("a\nb").mode(ClojureMode.create(90143));
        try {
            h.buffer().setFile(File.getInstance(directory.resolve("source.clj").toString()));
            assertThrows(IllegalArgumentException.class,
                    () -> ClojureSourceCapture.capture(h.editor(), ClojureSourceCapture.Kind.REGION));
            h.editor().setMark(new Position(h.editor().getDot()));
            assertThrows(IllegalArgumentException.class,
                    () -> ClojureSourceCapture.capture(h.editor(), ClojureSourceCapture.Kind.REGION));
            h.editor().setColumnSelection(true);
            assertThrows(IllegalArgumentException.class,
                    () -> ClojureSourceCapture.capture(h.editor(), ClojureSourceCapture.Kind.REGION));
        } finally {
            h.close();
        }
    }
}
