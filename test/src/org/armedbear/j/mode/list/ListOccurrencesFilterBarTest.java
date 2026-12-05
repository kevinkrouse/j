/*
 * ListOccurrencesFilterBarTest.java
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

package org.armedbear.j.mode.list;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.armedbear.j.FindInFiles;
import org.armedbear.j.Line;
import org.armedbear.j.OccurrenceLine;
import org.armedbear.j.Search;
import org.armedbear.j.transients.Transient.Item;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The results buffer's filter bar: chips bound to its search, and rerun. */
public class ListOccurrencesFilterBarTest {
    @TempDir
    Path tmp;

    private EditorHarness h;
    private ListOccurrencesBuffer list;

    @BeforeEach
    public void setUp() throws Exception {
        h = EditorHarness.create("foo bar\nbaz foo\nnothing here\nFOO again\n");
        onEdt(() -> {
            Editor.setCurrentEditor(h.editor());
            final Search search = new Search("foo", false, false);
            list = ListOccurrencesBuffer.getBuffer(h.buffer(), search);
            assertNotNull(list);
            h.showBuffer(list);
            h.editor().updateFilterBar();
        });
    }

    @AfterEach
    public void tearDown() throws Exception {
        onEdt(() -> {
            if (list != null && Editor.getBufferList().contains(list))
                list.kill();
            h.showBuffer(h.buffer());
            h.close();
        });
    }

    private static void onEdt(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    private static long occurrences(Buffer b) {
        long n = 0;
        for (Line l = b.getFirstLine(); l != null; l = l.next())
            if (l instanceof OccurrenceLine)
                ++n;
        return n;
    }

    private static String text(Buffer b) {
        final StringBuilder sb = new StringBuilder();
        for (Line l = b.getFirstLine(); l != null; l = l.next())
            sb.append(l.getText()).append('\n');
        return sb.toString();
    }

    private static List<String> chipTexts(org.armedbear.j.transients.FilterBar bar) {
        return new ArrayList<>(bar.text());
    }

    private static Item item(String description) {
        for (Item i : ListOccurrencesMode.getMode().getFilters(h_editor()))
            if (i.description().equals(description))
                return i;
        throw new AssertionError("no filter " + description);
    }

    private static Editor h_editor() {
        return Editor.currentEditor();
    }

    @Test
    public void barShowsTheSearchsChips() throws Exception {
        onEdt(() -> {
            final var bar = h.editor().getFilterBar();
            assertNotNull(bar, "the results buffer has a filter bar");
            final List<String> chips = chipTexts(bar);
            assertTrue(chips.stream().anyMatch(s -> s.contains("pattern")), chips.toString());
            assertTrue(chips.stream().anyMatch(s -> s.contains("regex")), chips.toString());
            assertTrue(chips.stream().anyMatch(s -> s.contains("ignore case")), chips.toString());
            assertTrue(chips.stream().anyMatch(s -> s.contains("whole words")), chips.toString());
            assertTrue(chips.stream().anyMatch(s -> s.contains("preview")), chips.toString());
            assertTrue(chips.stream().anyMatch(s -> s.contains("rerun")), chips.toString());
            // Not a find in files: no files, search in, or list occurrences chips.
            assertFalse(chips.stream().anyMatch(s -> s.contains("files")), chips.toString());
            assertFalse(chips.stream().anyMatch(s -> s.contains("search in")), chips.toString());
        });
    }

    @Test
    public void togglingIgnoreCaseEditsTheSearch() throws Exception {
        assertEquals(2, occurrences(list)); // "foo" twice; "FOO" is case sensitive
        onEdt(() -> {
            final var sw = (org.armedbear.j.transients.Transient.Switch) item("ignore case");
            sw.binding().set(h.editor(), true);
        });
        assertTrue(list.getSearch().ignoreCase());
        onEdt(() -> {
            final var sw = (org.armedbear.j.transients.Transient.Switch) item("ignore case");
            sw.binding().set(h.editor(), false);
        });
        assertFalse(list.getSearch().ignoreCase());
    }

    @Test
    public void editingPatternEditsTheSearch() throws Exception {
        onEdt(() -> {
            final var o = (org.armedbear.j.transients.Transient.Option) item("pattern");
            o.binding().set(h.editor(), "nothing");
        });
        assertEquals("nothing", list.getSearch().getPattern());
    }

    @Test
    public void rerunClearsAndRefillsTheListing() throws Exception {
        assertEquals(2, occurrences(list));
        onEdt(() -> {
            final var o = (org.armedbear.j.transients.Transient.Option) item("pattern");
            o.binding().set(h.editor(), "baz");
            ListOccurrencesBuffer.rerunSearch();
        });
        assertEquals(1, occurrences(list));
        // The status line stays at the top, updated in place.
        assertTrue(list.getFirstLine().getText().startsWith("Pattern found in 1 line"),
                text(list));
    }

    @Test
    public void rerunReportsNoMatches() throws Exception {
        onEdt(() -> {
            final var o = (org.armedbear.j.transients.Transient.Option) item("pattern");
            o.binding().set(h.editor(), "zzz");
            ListOccurrencesBuffer.rerunSearch();
        });
        assertEquals(0, occurrences(list));
        assertTrue(text(list).contains("Pattern not found"), text(list));
    }

    @Test
    public void rerunAfterEditingARegexPatternMatches() throws Exception {
        // The edited pattern must compile again: findRegExp used to NPE on a
        // nulled re, and the whole-words path reaches it per line.
        onEdt(() -> {
            final var o = (org.armedbear.j.transients.Transient.Option) item("pattern");
            o.binding().set(h.editor(), "f.o");
            final var sw = (org.armedbear.j.transients.Transient.Switch) item("regex");
            sw.binding().set(h.editor(), true);
            final var ww = (org.armedbear.j.transients.Transient.Switch) item("whole words");
            ww.binding().set(h.editor(), true);
            ListOccurrencesBuffer.rerunSearch();
        });
        assertEquals(2, occurrences(list));
        assertTrue(list.getSearch().isRegularExpression());
    }

    @Test
    public void previewTogglesOnTheBuffer() throws Exception {
        // Headless: no frame, so no window opens; the state and the chip follow.
        onEdt(() -> {
            final var sw = (org.armedbear.j.transients.Transient.Switch) item("preview");
            sw.binding().set(h.editor(), true);
        });
        assertTrue(list.isPreview());
        assertNull(list.getPreviewBuffer());
        onEdt(() -> {
            final var sw = (org.armedbear.j.transients.Transient.Switch) item("preview");
            sw.binding().set(h.editor(), false);
        });
        assertFalse(list.isPreview());
    }

    @Test
    public void tabMovesBetweenTheFields() throws Exception {
        // Find in files has two typed fields, pattern and files: Tab and
        // Shift+Tab walk them, keeping what was typed.
        Files.writeString(tmp.resolve("a.txt"), "foo here\n");
        onEdt(() -> {
            final FindInFiles f = new FindInFiles(h.editor());
            f.setPattern("foo");
            try {
                f.setFiles("*.txt");
            }
            catch (Exception e) {
                throw new RuntimeException(e);
            }
            final ListOccurrencesInFilesBuffer out = new ListOccurrencesInFilesBuffer(f);
            h.showBuffer(out);
            h.editor().updateFilterBar();
            final var bar = h.editor().getFilterBar();
            assertTrue(bar.choose("pattern"));
            bar.getField().setText("f.o");
            press(bar.getField(), KeyEvent.VK_TAB, false);
            assertNotNull(bar.getField(), "Tab opened the files field");
            assertEquals("*.txt", bar.getField().getText());
            assertEquals("f.o", out.getSearch().getPattern(), "Tab kept what was typed");
            press(bar.getField(), KeyEvent.VK_TAB, true);
            assertEquals("f.o", bar.getField().getText(), "Shift+Tab came back");
            out.kill();
        });
    }

    // Already on the EDT: a posted key goes through the focus manager's
    // dispatchers, which take Tab before the field's own listeners do.
    private static void press(JTextField field, int code, boolean shift) {
        field.dispatchEvent(
            new KeyEvent(field,
                    KeyEvent.KEY_PRESSED,
                    0,
                    shift ? KeyEvent.SHIFT_DOWN_MASK : 0,
                    code,
                    KeyEvent.CHAR_UNDEFINED));
    }

    @Test
    public void findInFilesAddsItsChips() throws Exception {
        Files.writeString(tmp.resolve("a.txt"), "foo here\n");
        onEdt(() -> {
            final FindInFiles f = new FindInFiles(h.editor());
            f.setPattern("foo");
            try {
                f.setFiles("*.txt");
            }
            catch (Exception e) {
                throw new RuntimeException(e);
            }
            final ListOccurrencesInFilesBuffer out = new ListOccurrencesInFilesBuffer(f);
            h.showBuffer(out);
            h.editor().updateFilterBar();
            final List<String> chips = chipTexts(h.editor().getFilterBar());
            assertTrue(chips.stream().anyMatch(s -> s.contains("files")), chips.toString());
            assertTrue(chips.stream().anyMatch(s -> s.contains("search in")), chips.toString());
            assertTrue(chips.stream().anyMatch(s -> s.contains("list occurrences")), chips.toString());
            out.kill();
        });
    }
}
