/*
 * BoxDrawingTest.java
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
 */

package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;

/**
 * Box-drawing characters are drawn as geometry, not glyphs: each arm is a
 * bar from the cell edge to the center, so a glyph's shape is pinned by
 * which cell edges it inks and where. These tests render single cells and
 * assert the inked-edge signature of each family -- light/heavy/double
 * lines, corners, T-junctions, crosses, half lines, rounded corners,
 * dashed lines, blocks and quadrants -- so a swapped corner, a missing arm,
 * or a dashed line drawn solid fails.
 */
public class BoxDrawingTest {
    private static final int BG = 0xFF101018;
    private static final int W = 44;
    private static final int H = 40;

    private static BufferedImage render(char c) {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(BG));
        g.fillRect(0, 0, W, H);
        g.setColor(Color.WHITE);
        BoxDrawing.draw(g, c, 0, 0, W, H);
        g.dispose();
        return img;
    }

    private static boolean ink(BufferedImage i, int x, int y) {
        return i.getRGB(x, y) != BG;
    }

    // Any ink in [x0,x1) x [y0,y1).
    private static boolean region(BufferedImage i, int x0, int x1, int y0, int y1) {
        for (int y = y0; y < y1; y++)
            for (int x = x0; x < x1; x++)
                if (ink(i, x, y))
                    return true;
        return false;
    }

    // The eight edge-half probes: each cell edge as a 4-pixel band split at
    // the center. A straight arm reaching an edge inks the two halves that
    // meet at the center; a block half inks one half of each edge it spans.
    private static String signature(BufferedImage i) {
        int b = 4, mx = W / 2, my = H / 2;
        boolean lu = region(i, 0, b, 0, my);
        boolean ld = region(i, 0, b, my, H);
        boolean ru = region(i, W - b, W, 0, my);
        boolean rd = region(i, W - b, W, my, H);
        boolean tl = region(i, 0, mx, 0, b);
        boolean tr = region(i, mx, W, 0, b);
        boolean bl = region(i, 0, mx, H - b, H);
        boolean br = region(i, mx, W, H - b, H);
        StringBuilder sb = new StringBuilder();
        for (boolean x : new boolean[] {lu, ld, ru, rd, tl, tr, bl, br})
            sb.append(x ? '1' : '0');
        return sb.toString();
    }

    private static void expect(char c, String want) {
        assertEquals(want, signature(render(c)),
                "U+" + String.format("%04X", (int) c) + " " + c);
    }

    @Test
    public void isBoxCoversTheBlockAndNoMore() {
        assertFalse(BoxDrawing.isBox('\u24FF')); // just below
        assertTrue(BoxDrawing.isBox('\u2500'));
        assertTrue(BoxDrawing.isBox('\u257F'));
        assertTrue(BoxDrawing.isBox('\u2580'));
        assertTrue(BoxDrawing.isBox('\u259F'));
        assertFalse(BoxDrawing.isBox('\u25A0')); // just above
        assertFalse(BoxDrawing.isBox('A'));
    }

    @Test
    public void straightLinesInkOppositeEdges() {
        // order: LU LD RU RD TL TR BL BR
        expect('\u2500', "11110000"); // ─ horizontal
        expect('\u2501', "11110000"); // ━ heavy horizontal
        expect('\u2550', "11110000"); // ═ double horizontal
        expect('\u2502', "00001111"); // │ vertical
        expect('\u2503', "00001111"); // ┃ heavy vertical
        expect('\u2551', "00001111"); // ║ double vertical
    }

    @Test
    public void cornersInkTheirTwoArms() {
        expect('\u250C', "00110011"); // ┌ right+down
        expect('\u2510', "11000011"); // ┐ left+down
        expect('\u2514', "00111100"); // └ right+up
        expect('\u2518', "11001100"); // ┘ left+up
        expect('\u2554', "00110011"); // ╔ double corner
        expect('\u255D', "11001100"); // ╝ double corner
    }

    @Test
    public void junctionsInkThreeArms() {
        expect('\u252C', "11110011"); // ┬ left+right+down
        expect('\u2534', "11111100"); // ┴ left+right+up
        expect('\u251C', "00111111"); // ├ up+down+right
        expect('\u2524', "11001111"); // ┤ up+down+left
        expect('\u253C', "11111111"); // ┼ cross
        expect('\u256C', "11111111"); // ╬ double cross
    }

    @Test
    public void halfLinesStopAtTheCenter() {
        expect('\u2574', "11000000"); // ╴ left half
        expect('\u2576', "00110000"); // ╶ right half
        expect('\u2575', "00001100"); // ╵ top half
        expect('\u2577', "00000011"); // ╷ bottom half
    }

    @Test
    public void roundedCornersTouchOnlyTheirTwoEdges() {
        // The arc runs between the midpoints of the two connecting edges and
        // never reaches the other two -- a full circle (the old bug) would
        // ink all four.
        expect('\u256D', "00110011"); // ╭ down+right
        expect('\u256E', "11000011"); // ╮ down+left
        expect('\u256F', "11001100"); // ╯ up+left
        expect('\u2570', "00111100"); // ╰ up+right
    }

    @Test
    public void diagonalsReachOppositeCorners() {
        BufferedImage up = render('\u2571'); // ╱ bottom-left to top-right
        assertTrue(ink(up, 2, H - 3) && ink(up, W - 3, 2), "╱ reaches BL and TR");
        assertFalse(ink(up, 2, 2) && ink(up, W - 3, H - 3), "╱ misses TL and BR");
        BufferedImage down = render('\u2572'); // ╲ top-left to bottom-right
        assertTrue(ink(down, 2, 2) && ink(down, W - 3, H - 3), "╲ reaches TL and BR");
    }

    @Test
    public void dashedLinesHaveGaps() {
        // A dashed line is neither solid nor empty: along its center row some
        // columns are inked and some are not.
        for (char c : new char[] {'\u254C', '\u2504', '\u2508'}) { // ╌ ┄ ┈
            BufferedImage i = render(c);
            int inked = 0;
            for (int x = 0; x < W; x++)
                if (ink(i, x, H / 2))
                    inked++;
            assertTrue(inked > 0 && inked < W, "U+" + String.format("%04X", (int) c) + " is dashed");
        }
    }

    @Test
    public void blocksFillTheirHalf() {
        expect('\u2588', "11111111"); // █ full
        expect('\u2580', "10101100"); // ▀ top half
        expect('\u2584', "01010011"); // ▄ bottom half
        expect('\u258C', "11001010"); // ▌ left half
        expect('\u2590', "00110101"); // ▐ right half
    }

    @Test
    public void quadrantsFillTheirCorner() {
        expect('\u2598', "10001000"); // ▘ top-left
        expect('\u259D', "00100100"); // ▝ top-right
        expect('\u2596', "01000010"); // ▖ bottom-left
        expect('\u2597', "00010001"); // ▗ bottom-right
    }
}
