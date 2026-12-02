/*
 * WhitespaceStyleTest.java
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.image.BufferedImage;
import org.armedbear.j.mode.markdown.MarkdownMode;
import org.armedbear.j.mode.properties.PropertiesMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The whitespaceStyle marks: what the parser makes of a spec, which cells
 * of a laid-out line take which glyph, and that the marks change no
 * geometry. The classifier is pinned through the display's test seam after
 * an offscreen paint, which is what sets the display's style.
 */
public class WhitespaceStyleTest {
    private static final char DOT = '·';
    private static final char GUILLEMET = '»';
    private static final char ARROW = '↵';

    private EditorHarness h;

    @AfterEach
    public void tearDown() {
        if (h != null)
            h.close();
        Preferences prefs = Editor.preferences();
        prefs.removeProperty("showWhitespace");
        prefs.removeProperty("whitespaceStyle");
        prefs.removeProperty("PropertiesMode.whitespaceStyle");
    }

    private void show(String style) {
        Preferences prefs = Editor.preferences();
        prefs.setProperty("showWhitespace", "true");
        if (style != null)
            prefs.setProperty("whitespaceStyle", style);
    }

    // Paint the display offscreen, which sets its style, and return the
    // marks of the buffer's first line as laid out from column 0.
    private char[] marks(String text) {
        h = EditorHarness.create(text);
        Editor.setCurrentEditor(h.editor());
        Display d = h.editor().getDisplay();
        paint(d);
        return d.whitespaceMarksForTest(h.buffer().getFirstLine());
    }

    private static String marksString(char[] marks) {
        StringBuilder sb = new StringBuilder();
        for (char c : marks)
            sb.append(c == 0 ? '.' : c);
        return sb.toString();
    }

    @Test
    public void parsesBareNames() {
        WhitespaceStyle s = WhitespaceStyle.parse("tabs,space,eol,trail");
        assertEquals(GUILLEMET, s.tab());
        assertEquals(0, s.tabFill());
        assertEquals(DOT, s.space());
        assertEquals(ARROW, s.eol());
        assertEquals(DOT, s.trail());
    }

    @Test
    public void parsesGlyphsAfterColons() {
        WhitespaceStyle s = WhitespaceStyle.parse("tabs:>-,space:.,eol:$,trail:~");
        assertEquals('>', s.tab());
        assertEquals('-', s.tabFill());
        assertEquals('.', s.space());
        assertEquals('$', s.eol());
        assertEquals('~', s.trail());
    }

    @Test
    public void parsesNvimsSingularTabName() {
        // nvim calls it "tab", and prefs written from an nvim config say
        // tab:>-; it means the same as tabs:>-.
        WhitespaceStyle s = WhitespaceStyle.parse("tab:>-");
        assertEquals('>', s.tab());
        assertEquals('-', s.tabFill());
        assertEquals(0, s.space());
        assertEquals(0, s.eol());
        assertEquals(0, s.trail());
    }

    @Test
    public void noneAndEmptyAndUnknownMarkNothing() {
        assertNull(WhitespaceStyle.parse("none"));
        assertNull(WhitespaceStyle.parse(""));
        assertNull(WhitespaceStyle.parse("bogus,alsobogus"));
        // A known name among unknowns still marks.
        assertNotNull(WhitespaceStyle.parse("bogus,tabs"));
    }

    @Test
    public void showWhitespaceOffDrawsNothing() {
        // The default style, but the switch off: no marks at all.
        h = EditorHarness.create("a\tb  ");
        Editor.setCurrentEditor(h.editor());
        Display d = h.editor().getDisplay();
        paint(d);
        // "a\tb  " lays out to 11 cells: a, the tab's 7, b, two spaces.
        assertEquals("...........", marksString(d.whitespaceMarksForTest(h.buffer().getFirstLine())));
    }

    @Test
    public void defaultStyleMarksTabsSpacesTrailsButNoEol() {
        // "tabs,space,trail" on "a\tb  ": the tab's first cell at 1, the
        // two trailing spaces at 9 and 10.
        show(null);
        assertEquals(".».......··", marksString(marks("a\tb  ")));
    }

    @Test
    public void tabFillFillsTheRestOfTheSpan() {
        show("tabs:>-");
        assertEquals(".>------.", marksString(marks("a\tb")));
    }

    @Test
    public void marksTakeTheBlameShade() {
        // No color.whitespaceMark set: the mark's ink is the background
        // blended a third of the way to the text color, the blame
        // text's shade, and dimmer than muted. The glyph is
        // antialiased, so no pixel need be fully covered: every changed
        // pixel must sit on the line from the line's background to the
        // dim, and some pixel must reach most of the way there.
        h = EditorHarness.create("a\tb");
        Editor.setCurrentEditor(h.editor());
        Display d = h.editor().getDisplay();
        BufferedImage off = paintImage(d);
        show(null);
        BufferedImage on = paintImage(d);
        Formatter f = h.editor().getFormatter();
        final Color dim = DefaultTheme.blend(f.getBackgroundColor(), f.getColor(0), 0.35);
        final Color muted = DefaultTheme.getColor(null, "muted", DefaultTheme.isDark(f.getBackgroundColor()));
        final int cw = Display.getCharWidth();
        final int gw = Display.getGutterWidth(h.buffer());
        final int ch = Display.getCharHeight();
        double maxA = 0;
        for (int y = 0; y < ch; y++)
            for (int x = gw + cw; x < gw + 2 * cw; x++) {
                final int bg = off.getRGB(x, y);
                final int c = on.getRGB(x, y);
                if (c == bg)
                    continue;
                // The pixel is bg blended toward some ink color by a;
                // solve a against the dim and check the remainder is
                // only antialiasing noise, not a different hue.
                final double vx = (c >> 16 & 0xff) - (bg >> 16 & 0xff);
                final double vy = (c >> 8 & 0xff) - (bg >> 8 & 0xff);
                final double vz = (c & 0xff) - (bg & 0xff);
                final double wx = dim.getRed() - (bg >> 16 & 0xff);
                final double wy = dim.getGreen() - (bg >> 8 & 0xff);
                final double wz = dim.getBlue() - (bg & 0xff);
                final double len2 = wx * wx + wy * wy + wz * wz;
                final double a = (vx * wx + vy * wy + vz * wz) / len2;
                final double px = vx - a * wx;
                final double py = vy - a * wy;
                final double pz = vz - a * wz;
                assertTrue(Math.abs(px) <= 10 && Math.abs(py) <= 10 && Math.abs(pz) <= 10,
                        "mark pixel not on the background-to-dim line: a=" + a);
                maxA = Math.max(maxA, a);
            }
        assertTrue(maxA > 0.3, "no pixel came near the dim " + dim + " (max coverage " + maxA + ")");
        // The dim is dimmer than muted on this background: closer to it.
        final Color bgc = f.getBackgroundColor();
        final long toDim = Math.abs(dim.getRed() - bgc.getRed())
                + Math.abs(dim.getGreen() - bgc.getGreen()) + Math.abs(dim.getBlue() - bgc.getBlue());
        final long toMuted = Math.abs(muted.getRed() - bgc.getRed())
                + Math.abs(muted.getGreen() - bgc.getGreen()) + Math.abs(muted.getBlue() - bgc.getBlue());
        assertTrue(toDim < toMuted,
                "the dim " + dim + " should be closer to the background " + bgc + " than muted " + muted);
    }

    @Test
    public void marksLandOnTheirOwnCells() {
        // Two tabs in a row, default style: no fill glyph, so the marks
        // are two guillemets seven cells apart. A shaped run must not
        // slide the second one left to where the first run's width ends
        // it: it lands on its own cell. The paint with marks differs
        // from the paint without them only where a mark is drawn.
        h = EditorHarness.create("a\t\tb");
        Editor.setCurrentEditor(h.editor());
        Display d = h.editor().getDisplay();
        paint(d); // showWhitespace off: nothing marked
        BufferedImage off = paintImage(d);
        show(null);
        BufferedImage on = paintImage(d);
        final int cw = Display.getCharWidth();
        final int gw = Display.getGutterWidth(h.buffer());
        final int ch = Display.getCharHeight();
        for (int cell = 0; cell < 16; cell++) {
            int diff = 0;
            for (int y = 0; y < ch; y++)
                for (int x = gw + cell * cw; x < gw + (cell + 1) * cw; x++)
                    if (on.getRGB(x, y) != off.getRGB(x, y))
                        ++diff;
            final boolean marked = cell == 1 || cell == 8;
            if (marked)
                assertTrue(diff > 0, "cell " + cell + " should hold a mark");
            else
                assertEquals(0, diff, "cell " + cell + " should hold no mark");
        }
    }

    @Test
    public void trailWinsOverSpaceAndTabs() {
        show("tabs,space,trail");
        // The tab at column 1 is in the trailing run: its cells take the
        // trail glyph, not the tab's.
        assertEquals(".········", marksString(marks("a\t ")));
        // A line of nothing but spaces is all trail.
        assertEquals("···", marksString(marks("   ")));
    }

    @Test
    public void eolMarksPastTheEnd() {
        show("eol");
        // The seam lays out the line's own cells; the eol cell is past
        // them, which markAt classifies at the line's end column. markAt
        // returns the kind, which the paint resolves to the style's glyph.
        h = EditorHarness.create("abc");
        Editor.setCurrentEditor(h.editor());
        Display d = h.editor().getDisplay();
        paint(d);
        Line l = h.buffer().getFirstLine();
        assertEquals(WhitespaceStyle.EOL, d.markAt(l, 3));
        assertEquals(0, d.markAt(l, 4));
        assertEquals(0, d.markAt(l, 2));
        // An empty line's eol is at column 0.
        h.close();
        h = EditorHarness.create("");
        Editor.setCurrentEditor(h.editor());
        d = h.editor().getDisplay();
        paint(d);
        assertEquals(WhitespaceStyle.EOL, d.markAt(h.buffer().getFirstLine(), 0));
    }

    @Test
    public void marksChangeNoGeometry() {
        // Measuring a marked line gives what measuring it unmarked gives:
        // the marks are painted over the cells, never into them.
        final String text = "a\tb  c";
        h = EditorHarness.create(text);
        Editor.setCurrentEditor(h.editor());
        Display d = h.editor().getDisplay();
        Line l = h.buffer().getFirstLine();
        int[] off = new int[10];
        for (int k = 0; k < 10; k++)
            off[k] = d.measure(l, k);
        show("tabs,space,eol,trail");
        paint(d);
        for (int k = 0; k < 10; k++)
            assertEquals(off[k], d.measure(l, k), "column " + k);
    }

    @Test
    public void hiddenCellTakesNoMark() {
        // The space inside a link's URL is concealed markup: hidden, and
        // no mark, while the caret sits on the next line.
        Editor.preferences().setProperty("conceal", "markup");
        try {
            show("space");
            h = EditorHarness.create("[label](a b)\nsecond\n");
            h.mode(MarkdownMode.getMode());
            Editor.setCurrentEditor(h.editor());
            h.buffer().getFormatter().parseBuffer();
            Display d = h.editor().getDisplay();
            paint(d);
            Line l = h.buffer().getFirstLine();
            h.editor().setDot(l.next(), 0);
            char[] m = d.whitespaceMarksForTest(l);
            // The only space is the URL's, hidden: no mark anywhere.
            for (char c : m)
                assertEquals(0, c, "a hidden cell took a mark");
        } finally {
            Editor.preferences().removeProperty("conceal");
        }
    }

    @Test
    public void modeScopeSetsTheStyle() {
        // Global unset, mode set: the mode's style is what the buffer gets.
        Editor.preferences().setProperty("showWhitespace", "true");
        Editor.preferences().setProperty("PropertiesMode.whitespaceStyle", "eol");
        h = EditorHarness.create("abc");
        h.mode(PropertiesMode.getMode());
        Editor.setCurrentEditor(h.editor());
        Display d = h.editor().getDisplay();
        paint(d);
        assertEquals(WhitespaceStyle.EOL, d.markAt(h.buffer().getFirstLine(), 3));
    }

    @Test
    public void utilityModesOptOut() {
        show("tabs,space,eol,trail");
        h = EditorHarness.create("a\tb  ");
        h.mode(org.armedbear.j.mode.web.WebMode.getMode());
        Editor.setCurrentEditor(h.editor());
        Display d = h.editor().getDisplay();
        paint(d);
        assertEquals("...........", marksString(d.whitespaceMarksForTest(h.buffer().getFirstLine())));
    }

    @Test
    public void commandTogglesThePreferenceAndVisibleTabsFollows() throws Exception {
        h = EditorHarness.create("abc");
        Editor.setCurrentEditor(h.editor());
        Preferences prefs = Editor.preferences();
        prefs.removeProperty("showWhitespace");
        assertFalse(prefs.getBooleanProperty(Property.SHOW_WHITESPACE));
        h.editor().execute("showWhitespace");
        assertTrue(prefs.getBooleanProperty(Property.SHOW_WHITESPACE));
        // visibleTabs is an abbreviation of the same command.
        h.editor().execute("visibleTabs");
        assertFalse(prefs.getBooleanProperty(Property.SHOW_WHITESPACE));
    }

    private void paint(Display display) {
        paintImage(display);
    }

    private BufferedImage paintImage(Display display) {
        final boolean ready = Editor.displayReady();
        Editor.setDisplayReady(true);
        try {
            display.setUpdateFlag(Constants.REPAINT);
            final BufferedImage image =
                    new BufferedImage(display.getWidth(), display.getHeight(), BufferedImage.TYPE_INT_RGB);
            final java.awt.Graphics2D g = image.createGraphics();
            g.setClip(0, 0, image.getWidth(), image.getHeight());
            display.paintComponent(g);
            g.dispose();
            return image;
        } finally {
            Editor.setDisplayReady(ready);
        }
    }
}
