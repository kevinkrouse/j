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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.IndentCommands;
import org.armedbear.j.MotionCommands;
import org.armedbear.j.Preferences;
import org.armedbear.j.Property;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

public class ClojureIndentationConformanceTest {
    @TempDir
    Path directory;

    @TestFactory
    Stream<DynamicTest> pinnedCljfmtRules() throws IOException {
        List<?> cases = (List<?>) Edn.read(Files.readString(
                Path.of("extensions/clojure/test/fixtures/cljfmt-indentation.edn")));
        return cases.stream().map(value -> {
            Map<?, ?> fixture = (Map<?, ?>) value;
            String name = field(fixture, "name");
            return DynamicTest.dynamicTest(name, () -> reindent(fixture));
        });
    }

    private void reindent(Map<?, ?> fixture) throws IOException {
        String config = field(fixture, "config");
        ClojureIndentSpec.parse(config);
        Path file = directory.resolve(field(fixture, "name") + ".edn");
        Files.writeString(file, config);
        ClojureMode mode = ClojureMode.create(90013);
        EditorHarness harness = EditorHarness.create(field(fixture, "source")).mode(mode);
        Preferences preferences = Editor.preferences();
        String previous = preferences.getStringProperty(ClojureIndentPreferences.KEY);
        try {
            preferences.setProperty(ClojureIndentPreferences.KEY, file.toString());
            preferences.firePreferencesChanged();
            harness.buffer().setProperty(Property.USE_TABS, false);
            MotionCommands.selectAll(harness.editor());
            IndentCommands.indentRegion(harness.editor());
            assertEquals(field(fixture, "expected"), harness.buffer().getText());
        }
        finally {
            try {
                if (previous == null)
                    preferences.removeProperty(ClojureIndentPreferences.KEY);
                else
                    preferences.setProperty(ClojureIndentPreferences.KEY, previous);
                preferences.firePreferencesChanged();
            }
            finally {
                harness.close();
            }
        }
    }

    private static String field(Map<?, ?> fixture, String name) {
        return (String) fixture.get(new Edn.Keyword(name));
    }
}
