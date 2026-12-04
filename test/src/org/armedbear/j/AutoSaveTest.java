/*
 * AutoSaveTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** AutoSave: the autoSave property's shapes, and each trigger's scope. */
public class AutoSaveTest {
    private Path dir;
    private EditorHarness h;
    private final List<Buffer> opened = new ArrayList<>();

    @BeforeEach
    public void setUp() throws IOException {
        dir = Files.createTempDirectory("j-autosave-test");
        h = EditorHarness.create();
        // The scratch buffer is modified and would fall under the default
        // onIdle; it has no file to save to.
        h.buffer().setProperty(Property.AUTO_SAVE, "none");
    }

    @AfterEach
    public void tearDown() throws IOException {
        for (Buffer buffer : opened)
            Editor.getBufferList().remove(buffer);
        h.close();
        for (Path p : Files.list(dir).toList())
            Files.delete(p);
        Files.delete(dir);
    }

    // The property's shapes.

    @Test
    public void blankMeansOnIdleFifteen() {
        assertEquals(AutoSave.ON_IDLE, AutoSave.spec(null)[0]);
        assertEquals(String.valueOf(AutoSave.DEFAULT_IDLE_MILLIS), AutoSave.spec(null)[1]);
        assertEquals(AutoSave.ON_IDLE, AutoSave.spec("")[0]);
        assertEquals(AutoSave.ON_IDLE, AutoSave.spec("   ")[0]);
        assertEquals(AutoSave.ON_IDLE, AutoSave.spec("onIdle")[0]);
        assertEquals(AutoSave.ON_IDLE, AutoSave.spec("ONIDLE")[0]);
    }

    @Test
    public void onIdleTakesMillis() {
        assertEquals(AutoSave.ON_IDLE, AutoSave.spec("onIdle:250")[0]);
        assertEquals("250", AutoSave.spec("onIdle:250")[1]);
        assertEquals("5", AutoSave.spec("onidle:5")[1]);
    }

    @Test
    public void theFocusAndWindowTriggersParse() {
        assertEquals(AutoSave.ON_FOCUS_CHANGE, AutoSave.spec("onFocusChange")[0]);
        assertEquals(AutoSave.ON_WINDOW_CHANGE, AutoSave.spec("onWindowChange")[0]);
        assertEquals(AutoSave.ON_FOCUS_CHANGE, AutoSave.spec(" ONFOCUSCHANGE ")[0]);
    }

    @Test
    public void anythingUnreadableMeansNone() {
        assertEquals(AutoSave.NONE, AutoSave.spec("bogus")[0]);
        assertEquals(AutoSave.NONE, AutoSave.spec("onIdle:")[0]);
        assertEquals(AutoSave.NONE, AutoSave.spec("onIdle:soon")[0]);
        assertEquals(AutoSave.NONE, AutoSave.spec("onIdle:0")[0]);
        assertEquals(AutoSave.NONE, AutoSave.spec("onIdle:-5")[0]);
    }

    // The triggers.

    @Test
    public void onIdleSavesEveryModifiedFile() throws Exception {
        Buffer a = fileBuffer("a.txt", "one\n", "onIdle:1");
        Buffer b = fileBuffer("b.txt", "two\n", "onIdle:1");
        modify(a, "A");
        modify(b, "B");

        AutoSave.onIdle();
        pump();

        assertEquals("Aone\n", read("a.txt"));
        assertEquals("Btwo\n", read("b.txt"));
        assertFalse(a.isModified());
        assertFalse(b.isModified());
    }

    @Test
    public void onIdleWaitsForItsTime() throws Exception {
        // An hour: the test's idle is never that long.
        Buffer buffer = fileBuffer("a.txt", "one\n", "onIdle:3600000");
        modify(buffer, "A");

        AutoSave.onIdle();
        pump();

        assertEquals("one\n", read("a.txt"), "not yet due");
        assertTrue(buffer.isModified());
    }

    @Test
    public void noneNeverSaves() throws Exception {
        Buffer buffer = fileBuffer("a.txt", "one\n", "none");
        modify(buffer, "A");

        AutoSave.onIdle();
        pump();

        assertEquals("one\n", read("a.txt"));
    }

    @Test
    public void onFocusChangeSavesOnlyTheBufferLeft() throws Exception {
        Buffer left = fileBuffer("a.txt", "one\n", "onFocusChange");
        Buffer other = fileBuffer("b.txt", "two\n", "onFocusChange");
        modify(left, "A");
        modify(other, "B");

        onEdt(() -> AutoSave.onFocusChange(left));

        assertEquals("Aone\n", read("a.txt"));
        assertEquals("two\n", read("b.txt"), "the sweep is the window trigger's");
    }

    @Test
    public void onFocusChangeIgnoresBuffersWithAnotherTrigger() throws Exception {
        Buffer buffer = fileBuffer("a.txt", "one\n", "onIdle:1");
        modify(buffer, "A");

        onEdt(() -> AutoSave.onFocusChange(buffer));

        assertEquals("one\n", read("a.txt"));
    }

    @Test
    public void onWindowChangeSavesEveryModifiedFile() throws Exception {
        Buffer a = fileBuffer("a.txt", "one\n", "onWindowChange");
        Buffer b = fileBuffer("b.txt", "two\n", "onWindowChange");
        Buffer focus = fileBuffer("c.txt", "three\n", "onFocusChange");
        modify(a, "A");
        modify(b, "B");
        modify(focus, "C");

        onEdt(AutoSave::onWindowChange);

        assertEquals("Aone\n", read("a.txt"));
        assertEquals("Btwo\n", read("b.txt"));
        assertEquals("three\n", read("c.txt"), "focus buffers wait for their own trigger");
    }

    @Test
    public void discardedChangesAreNotSaved() throws Exception {
        Buffer buffer = fileBuffer("a.txt", "one\n", "onFocusChange");
        modify(buffer, "A");

        // The user answered "no" to "save your changes before closing?".
        AutoSave.discard(buffer);
        onEdt(() -> AutoSave.onFocusChange(buffer));

        assertEquals("one\n", read("a.txt"));
    }

    @Test
    public void editingLiftsTheDiscardBan() throws Exception {
        Buffer buffer = fileBuffer("a.txt", "one\n", "onFocusChange");
        modify(buffer, "A");
        AutoSave.discard(buffer);

        modify(buffer, "B");
        onEdt(() -> AutoSave.onFocusChange(buffer));

        assertEquals("BAone\n", read("a.txt"), "new changes are not the discarded ones");
    }

    @Test
    public void autoSaveTrimsTrailingWhitespaceButNotTheCaretLine() throws Exception {
        Buffer buffer = fileBuffer("a.txt", "first   \nsecond   \n", "onFocusChange");
        buffer.setProperty(Property.REMOVE_TRAILING_WHITESPACE, true);
        // The caret sits on the second line, mid-word: its trailing space
        // is the user's, not junk.
        Position dot = new Position(buffer.getLine(1), 6);
        onEdt(() -> {
            h.editor().activate(buffer);
            h.editor().setDot(dot);
            buffer.insertString(dot, "X");
        });

        onEdt(() -> AutoSave.onFocusChange(buffer));

        assertEquals("first\nsecondX   \n", read("a.txt"), "the caret line keeps its trailing whitespace");
    }

    @Test
    public void anExternalEditStopsTheIdleSave() throws Exception {
        Buffer buffer = fileBuffer("a.txt", "one\n", "onIdle:1");
        modify(buffer, "A");
        // Something outside j touched the file: git pull, a formatter.
        Files.setLastModifiedTime(dir.resolve("a.txt"), FileTime.fromMillis(System.currentTimeMillis() + 60_000));

        AutoSave.onIdle();
        pump();

        assertEquals("one\n", read("a.txt"), "j's stale text must not overwrite the edit");
        assertTrue(buffer.isModified());
    }

    @Test
    public void autoSaveBacksUpOncePerSession() throws Exception {
        Path backup = Files.createTempDirectory("j-autosave-backup");
        Editor.preferences().setProperty(Property.BACKUP_DIRECTORY, backup.toString());
        try {
            Buffer buffer = fileBuffer("a.txt", "one\n", "onIdle:1");
            modify(buffer, "A");
            onEdt(() -> assertTrue(buffer.saveAuto()));
            assertEquals("one\n", readBackup(backup, "a.txt"), "the first auto save backs up the version before it");

            modify(buffer, "B");
            onEdt(() -> assertTrue(buffer.saveAuto()));
            assertEquals("one\n", readBackup(backup, "a.txt"), "the second auto save leaves the backup alone");

            modify(buffer, "C");
            onEdt(() -> assertTrue(buffer.save()));
            assertEquals("BAone\n", readBackup(backup, "a.txt"), "a deliberate save replaces the backup");

            modify(buffer, "D");
            onEdt(() -> assertTrue(buffer.saveAuto()));
            assertEquals("CBAone\n", readBackup(backup, "a.txt"), "the deliberate save re-armed the auto backup");

            // Save As: the file changes, so the next auto save backs up.
            Path second = dir.resolve("b.txt");
            Files.writeString(second, "beta\n");
            onEdt(() -> buffer.changeFile(File.getInstance(second.toString())));
            modify(buffer, "F");
            onEdt(() -> assertTrue(buffer.saveAuto()));
            assertEquals("beta\n", readBackup(backup, "b.txt"), "changing the file re-armed the auto backup");
        }
        finally {
            Editor.preferences().removeProperty(Property.BACKUP_DIRECTORY.key());
            for (Path p : Files.list(backup).toList())
                Files.delete(p);
            Files.delete(backup);
        }
    }

    // Helpers.

    // A file on disk, opened as a buffer with the given autoSave.
    private Buffer fileBuffer(String name, String text, String autoSave) throws Exception {
        Path file = dir.resolve(name);
        Files.writeString(file, text);
        final Buffer[] one = new Buffer[1];
        onEdt(() -> {
            one[0] = h.editor().openFile(File.getInstance(file.toString()));
            if (!one[0].initialized())
                one[0].initialize();
            one[0].load();
        });
        // load() runs on a load process: wait for the text to arrive.
        for (int i = 0; i < 200 && one[0].getFirstLine() == null; i++)
            Thread.sleep(25);
        assertEquals(text, one[0].getText(), "the file loaded");
        one[0].setProperty(Property.AUTO_SAVE, autoSave);
        opened.add(one[0]);
        return one[0];
    }

    // One character at the front, as typing would.
    private void modify(Buffer buffer, String c) throws Exception {
        onEdt(() -> {
            try {
                buffer.lockWrite();
                try {
                    buffer.insertString(new Position(buffer.getFirstLine(), 0), c);
                }
                finally {
                    buffer.unlockWrite();
                }
            }
            catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        assertTrue(buffer.isModified(), "the edit took");
    }

    private String read(String name) throws IOException {
        return Files.readString(dir.resolve(name));
    }

    private String readBackup(Path backup, String name) throws IOException {
        return Files.readString(backup.resolve(name));
    }

    // Let the event thread run what onIdle posted.
    private void pump() throws Exception {
        onEdt(() -> {});
    }

    private void onEdt(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }
}
