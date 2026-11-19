/*
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import org.armedbear.j.Buffer;
import org.armedbear.j.ClipboardCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.Line;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureIndentationLifecycleTest {
    private static Line line(Buffer buffer, int row) {
        Line line = buffer.getFirstLine();
        for (int i = 0; i < row; ++i)
            line = line.next();
        return line;
    }

    private static int configured(Buffer buffer, int row, ClojureIndentSpec spec) {
        int[] result = new int[1];
        buffer.withWriteLock(() -> {
            try (ClojureIndentation scope = new ClojureIndentation((ClojureMode) buffer.getMode(), buffer, spec)) {
                result[0] = scope.getCorrectIndentation(line(buffer, row), buffer);
            }
        });
        return result[0];
    }

    @Test
    public void anEditAndUndoChooseCurrentHeadSemanticsBeforeIdleParsing() {
        EditorHarness h = EditorHarness.create("(when test\nbody)\n").mode(ClojureMode.create(90008));
        try {
            Buffer buffer = h.buffer();
            ClojureIndexProvider.Snapshot before = ((ClojureFormatter) buffer.getFormatter()).index();
            assertEquals(2, buffer.getMode().getCorrectIndentation(line(buffer, 1), buffer));
            h.cursor(0, 1);
            ClipboardCommands.paste(h.editor(), "my.lib/", false);
            assertEquals(13, buffer.getMode().getCorrectIndentation(line(buffer, 1), buffer));
            assertFalse(before.isCurrent());
            h.keys("<C-z>");
            h.assertText("(when test\nbody)\n");
            assertEquals(2, buffer.getMode().getCorrectIndentation(line(buffer, 1), buffer));
            assertFalse(before.isCurrent());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void replacingNamespaceSourceChangesCanonicalRuleResolution() {
        EditorHarness h = EditorHarness.create("(ns demo (:require [one.lib :as tx]))\n(tx/f x\nbody)")
                .mode(ClojureMode.create(90008));
        try {
            ClojureIndentSpec spec = ClojureIndentSpec.parse(
                    "{:version 1 :rules {one.lib/f {:kind :body} two.lib/f {:kind :align}}}");
            assertEquals(2, configured(h.buffer(), 2, spec));
            h.buffer().setText("(ns demo (:require [two.lib :as tx]))\n(tx/f x\nbody)");
            assertEquals(6, configured(h.buffer(), 2, spec));
        }
        finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource({"sample.clj, 2", "sample.cljs, 6", "sample.CLJS, 6", "sample.cljc, 2"})
    public void fileDialectSelectsItsConditionalNamespaceAliases(String name, int expected, @TempDir Path directory) {
        EditorHarness h = EditorHarness.create("other");
        Buffer buffer = new Buffer(File.getInstance(directory.resolve(name).toString()));
        try {
            buffer.setMode(ClojureMode.create(90008));
            buffer.setText("(ns demo (:require #?(:clj [one.lib :as tx] :cljs [two.lib :as tx])))\n(tx/f x\nbody)");
            ClojureIndentSpec spec = ClojureIndentSpec.parse(
                    "{:version 1 :rules {one.lib/f {:kind :body} two.lib/f {:kind :align}}}");
            assertEquals(expected, configured(buffer, 2, spec));
        }
        finally {
            buffer.dispose();
            Editor.getBufferList().remove(buffer);
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "(ns my.app.test (:require [cljs.test :refer-macros [deftest testing is]]))\n"
            + "(deftest adds\n  (testing \"one plus one\"\n(is (= 2 (+ 1 1)))))",
        "(ns my.app.test (:require [cljs.test :as t :include-macros true]))\n"
            + "(t/deftest adds\n  (t/testing \"one plus one\"\n(t/is (= 2 (+ 1 1)))))",
    })
    public void cljsTestFileIndentsItsTestForms(String source, @TempDir Path directory) {
        EditorHarness h = EditorHarness.create("other");
        Buffer buffer = new Buffer(File.getInstance(directory.resolve("test.cljs").toString()));
        try {
            buffer.setMode(ClojureMode.create(90008));
            buffer.setText(source);
            assertEquals(2, configured(buffer, 2, ClojureIndentSpec.defaults()));
            assertEquals(4, configured(buffer, 3, ClojureIndentSpec.defaults()));
        }
        finally {
            buffer.dispose();
            Editor.getBufferList().remove(buffer);
            h.close();
        }
    }

    @Test
    public void fileReloadDoesNotReuseTheOldIndentationModel(@TempDir Path directory) throws Exception {
        EditorHarness h = EditorHarness.create("other");
        Path path = directory.resolve("reload.clj");
        Buffer buffer = new Buffer(File.getInstance(path.toString()));
        try {
            buffer.setMode(ClojureMode.create(90008));
            buffer.setText("(my.lib/when test\nbody)");
            assertEquals(13, buffer.getMode().getCorrectIndentation(line(buffer, 1), buffer));
            Files.writeString(path, "(clojure.core/when test\nbody)\n");
            javax.swing.SwingUtilities.invokeAndWait(buffer::reload);
            assertEquals(2, buffer.getMode().getCorrectIndentation(line(buffer, 1), buffer));
        }
        finally {
            buffer.dispose();
            Editor.getBufferList().remove(buffer);
            h.close();
        }
    }
}
