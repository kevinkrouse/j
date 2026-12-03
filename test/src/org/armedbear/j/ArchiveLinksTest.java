/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.armedbear.j.mode.archive.ArchiveMode;
import org.armedbear.j.mode.text.PlainTextMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** followLink into a zip or jar archive's entry, and the definition hook a mode may take over. */
public class ArchiveLinksTest {
    @TempDir
    Path dir;

    private EditorHarness h;
    private final List<String> browsed = new ArrayList<>();
    private final List<Buffer> opened = new ArrayList<>();
    private Consumer<String> browser;
    private BiConsumer<Editor, Buffer> switcher;

    @BeforeEach
    public void setUp() {
        browser = FollowLink.browser;
        FollowLink.browser = browsed::add;
        // No frame to activate a buffer in: load it and show it directly.
        switcher = FollowLink.switcher;
        FollowLink.switcher = (editor, buffer) -> {
            if (!buffer.isLoaded())
                buffer.load();
            opened.add(buffer);
            editor.setBufferDirectly(buffer);
            editor.setDot(buffer.getFirstLine(), 0);
        };
        h = EditorHarness.create("start\n").mode(PlainTextMode.getMode());
        Editor.setCurrentEditor(h.editor());
    }

    @AfterEach
    public void tearDown() {
        FollowLink.browser = browser;
        FollowLink.switcher = switcher;
        h.editor().setBufferDirectly(h.buffer());
        for (Buffer b : opened)
            Editor.getBufferList().remove(b);
        h.close();
    }

    private File archive(String name, String entry, String text) throws Exception {
        Path zip = dir.resolve(name);
        Files.createDirectories(zip.getParent());
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("pkg/"));
            out.closeEntry();
            out.putNextEntry(new ZipEntry(entry));
            out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return File.getInstance(zip.toString());
    }

    @Test
    public void aJarTargetOpensItsEntryReadOnlyAtTheLine() throws Exception {
        File jar = archive("odd!/my lib#1 50%+.jar", "pkg/notes.txt", "one\ntwo\nthree\nfour\n");
        String target = FollowLink.jarTarget(jar, "pkg/notes.txt", "L3");
        FollowLink.follow(h.editor(), target);
        assertTrue(browsed.isEmpty(), "an archive entry is never the browser's");
        Buffer entry = h.editor().getBuffer();
        assertNotSame(h.buffer(), entry);
        assertTrue(entry.isReadOnly());
        assertEquals("three", h.editor().getDotLine().getText());
        JumpList.jumpBack();
        assertSame(h.buffer(), h.editor().getBuffer(), "the jump was recorded");
        // The same entry again is the same buffer.
        FollowLink.follow(h.editor(), FollowLink.jarTarget(jar, "pkg/notes.txt", "L1"));
        assertSame(entry, h.editor().getBuffer());
        assertEquals("one", h.editor().getDotLine().getText());
        assertSame(entry, ArchiveMode.entryBuffer(jar, "pkg/notes.txt"));
    }

    @Test
    public void aMissingEntryOrArchiveSaysSoAndStays() throws Exception {
        File jar = archive("lib.jar", "pkg/notes.txt", "one\n");
        FollowLink.follow(h.editor(), FollowLink.jarTarget(jar, "pkg/absent.txt", "L1"));
        assertSame(h.buffer(), h.editor().getBuffer());
        assertTrue(h.status().startsWith("No pkg/absent.txt in "), h.status());
        FollowLink.follow(h.editor(), FollowLink.jarTarget(jar, "pkg/", null));
        assertSame(h.buffer(), h.editor().getBuffer(), "a directory entry is not a file");
        FollowLink.follow(h.editor(), FollowLink.jarTarget(File.getInstance(dir.resolve("none.jar").toString()), "a", null));
        assertTrue(h.status().startsWith("No such file: "), h.status());
        assertTrue(browsed.isEmpty());
    }

    /** A mode that answers findDefinitionAtDot itself, and links every word to its definition. */
    private static final class OwnDefinitions extends AbstractMode {
        final List<Position> asked = new ArrayList<>();

        OwnDefinitions() {
            super(-713, "Own Definitions Test");
        }

        @Override
        public TextLink getLinkAt(Editor editor, Position pos) {
            return TextLink.definition("word", 0, 4);
        }

        @Override
        public void findDefinitionAtDot(Editor editor) {
            asked.add(editor.getDotCopy());
        }
    }

    @Test
    public void definitionsGoThroughTheMode() {
        OwnDefinitions mode = new OwnDefinitions();
        h.close();
        h = EditorHarness.create("word word\n").mode(mode);
        Editor.setCurrentEditor(h.editor());
        h.cursor(0, 6);
        FollowLink.followLink();
        h.editor().executeCommand("findDefinitionAtDot");
        assertEquals(2, mode.asked.size(), "both a followed definition link and the command ask the mode");
        assertEquals(6, mode.asked.get(0).getOffset());
    }
}
