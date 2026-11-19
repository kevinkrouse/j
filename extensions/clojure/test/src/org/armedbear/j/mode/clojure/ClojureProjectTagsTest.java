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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.Buffer;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.GlobalTag;
import org.armedbear.j.Line;
import org.armedbear.j.LocalTag;
import org.armedbear.j.Position;
import org.armedbear.j.SystemBuffer;
import org.armedbear.j.Tagger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ClojureProjectTagsTest {
    private static List<GlobalTag> stored(ClojureMode mode, Path file, String text, int expectedRecords)
            throws Exception {
        Files.writeString(file, text);
        SystemBuffer source = new SystemBuffer(File.getInstance(file.toString()));
        source.load();
        Tagger tagger = mode.getTagger(source);
        tagger.run();
        StringWriter writer = new StringWriter();
        tagger.writeTags(writer);
        List<String> records = writer.toString().lines().toList();
        assertEquals(expectedRecords, records.size());
        List<GlobalTag> tags = new ArrayList<>(records.size());
        for (String record : records) {
            GlobalTag tag = GlobalTag.makeGlobalTag(record, mode);
            assertNotNull(tag);
            assertEquals(File.getInstance(file.toString()).canonicalPath(), tag.getFileName());
            tags.add(tag);
        }
        return tags;
    }

    private static void assertPosition(GlobalTag tag, Buffer buffer, String source, int expected) {
        Position position = ((ClojureGlobalTag) tag).findInBuffer(buffer);
        assertNotNull(position);
        int row = (int) source.substring(0, expected).chars().filter(c -> c == '\n').count();
        Line line = buffer.getFirstLine();
        for (int i = 0; i < row; ++i)
            line = line.next();
        assertEquals(line, position.getLine());
        assertEquals(expected - source.lastIndexOf('\n', expected - 1) - 1, position.getOffset());
    }

    @Test
    public void dottedNamespaceAndKeywordNamesDoNotBecomeJavaMemberNames(@TempDir Path directory) throws Exception {
        String text = "(ns my.app.core)\n(s/def :my.app/name string?)\n^:private (def marked 1)\n";
        ClojureMode mode = ClojureMode.create(90016);
        EditorHarness h = EditorHarness.create(text).mode(mode);
        try {
            List<GlobalTag> tags = stored(mode, directory.resolve("namespace file.clj"), text, 3);
            assertEquals(List.of("my.app.core", ":my.app/name", "marked"),
                    tags.stream().map(GlobalTag::getMethodName).toList());
            assertPosition(tags.get(0), h.buffer(), text, 0);
            assertPosition(tags.get(1), h.buffer(), text, text.indexOf("(s/def"));
            assertPosition(tags.get(2), h.buffer(), text, text.indexOf("(def marked"));
        }
        finally {
            h.close();
        }
    }

    @Test
    public void multilineDispatchAndSignatureControlsSurviveStoredTags(@TempDir Path directory) throws Exception {
        String text = "(ns demo.tags)\n(defmethod render\n {:kind\n :brief}\n [x] x)\n"
                + "(defmethod render\n {:kind\n :full}\n [x] x)\n"
                + "(defmethod render \"a\0b\" [x] x)\n";
        ClojureMode mode = ClojureMode.create(90016);
        EditorHarness h = EditorHarness.create(text).mode(mode);
        try {
            List<GlobalTag> tags = stored(mode, directory.resolve("methods.clj"), text, 4);
            assertEquals(List.of("demo.tags", "render", "render", "render"),
                    tags.stream().map(GlobalTag::getMethodName).toList());
            assertEquals(List.of("demo.tags", "render {:kind\\n :brief}", "render {:kind\\n :full}", "render \"a\\0b\""),
                    tags.stream().map(GlobalTag::getLongName).toList());
            int first = text.indexOf("(defmethod render");
            int second = text.indexOf("(defmethod render", first + 1);
            int third = text.indexOf("(defmethod render", second + 1);
            assertPosition(tags.get(1), h.buffer(), text, first);
            assertPosition(tags.get(2), h.buffer(), text, second);
            assertPosition(tags.get(3), h.buffer(), text, third);
            assertEquals(tags.stream().map(GlobalTag::getLongName).toList(),
                    h.buffer().getTags().stream().map(tag -> tag.getSidebarText()).toList());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void malformedStoredRecordEscapesProduceNoParsedRecord() {
        ClojureMode mode = ClojureMode.create(90016);
        char sep = Tagger.separatorChar;
        assertNotNull(GlobalTag.makeGlobalTag("good" + sep + "file.clj" + sep + "sig", mode));
        assertNull(GlobalTag.makeGlobalTag("bad\\qname" + sep + "file.clj" + sep + "sig", mode));
        assertNull(GlobalTag.makeGlobalTag("bad\\u00" + sep + "file.clj" + sep + "sig", mode));
        assertNull(GlobalTag.makeGlobalTag("good" + sep + "file.clj" + sep + "sig\\u00", mode));
        assertNull(GlobalTag.makeGlobalTag("bad\\" + sep + "file.clj" + sep + "sig", mode));
    }

    @Test
    public void controlCharacterInPlainDefinitionNameEscapesEverywhere(@TempDir Path directory) throws Exception {
        String text = "(ns demo.ctl)\n(def a\u0007b 1)\n";
        ClojureMode mode = ClojureMode.create(90016);
        EditorHarness h = EditorHarness.create(text).mode(mode);
        try {
            List<GlobalTag> tags = stored(mode, directory.resolve("control.clj"), text, 2);
            assertEquals(List.of("demo.ctl", "a\u0007b"),
                    tags.stream().map(GlobalTag::getMethodName).toList());
            assertEquals(List.of("demo.ctl", "a\u0007b"),
                    tags.stream().map(GlobalTag::getName).toList());
            assertEquals(List.of("demo.ctl", "a\\u0007b"),
                    tags.stream().map(GlobalTag::getLongName).toList());
            new ClojureTagger(h.buffer(), mode).run();
            List<LocalTag> localTags = h.buffer().getTags();
            assertNotNull(localTags);
            assertEquals(List.of("demo.ctl", "a\\u0007b"),
                    localTags.stream().map(LocalTag::getSidebarText).toList());
            assertEquals(List.of("demo.ctl", "a\\u0007b"),
                    localTags.stream().map(LocalTag::getLongName).toList());
            assertEquals(List.of("demo.ctl", "a\u0007b"),
                    localTags.stream().map(LocalTag::getMethodName).toList());
            assertPosition(tags.get(1), h.buffer(), text, text.indexOf("(def"));
        }
        finally {
            h.close();
        }
    }
}
