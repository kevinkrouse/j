/*
 * BoxDrawing.java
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

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Box-drawing and block characters drawn as geometry, not font glyphs, the
 * way kitty rasterizes them (kitty/fonts/box_drawing.py): each arm is a
 * rectangle from the cell edge to the cell center, so bars abut across rows
 * and junctions meet exactly -- font glyphs leave gaps. Covers the box
 * drawing block U+2500-U+257F (light, heavy and double lines, dashed and
 * dotted lines, rounded corners, diagonals, and every light/heavy
 * combination of arms) and the block elements U+2580-U+259F (eighth blocks,
 * shades, quadrants).
 *
 * <p>The drawing mirrors kitty's primitives: a line is centered on the cell
 * middle with a thickness by level (light, medium, heavy); a double line is
 * two light lines straddling the middle by a gap; a dashed line is a light
 * line with holes punched at a period. Junctions draw each arm at its own
 * level so the mixed light/heavy characters meet correctly.
 */
final class BoxDrawing {
    private BoxDrawing() {}

    /**
     * Whether c is drawn as geometry rather than a font glyph.
     */
    static boolean isBox(char c) {
        return (c >= '\u2500' && c <= '\u257F') || (c >= '\u2580' && c <= '\u259F');
    }

    /**
     * Draw c into the cell whose top-left is (left, top) and whose size is
     * (w, h), in the graphics context's current color.
     */
    static void draw(Graphics2D g, char c, int left, int top, int w, int h) {
        Ctx ctx = new Ctx(g, left, top, w, h);
        if (c <= '\u257F')
            box(ctx, c);
        else
            block(ctx, c);
    }

    // A cell and its center, in absolute pixels.
    private static final class Ctx {
        final Graphics2D g;
        final int left, top, right, bottom, cx, cy, w, h;
        Ctx(Graphics2D g, int left, int top, int w, int h) {
            this.g = g;
            this.left = left;
            this.top = top;
            this.w = w;
            this.h = h;
            this.right = left + w;
            this.bottom = top + h;
            this.cx = left + w / 2;
            this.cy = top + h / 2;
        }
    }

    // kitty's thickness is fixed in points at 96 dpi -- ceil({1,1.5,2} *
    // 96/72) = 2, 2, 3 pixels -- independent of cell size; that constancy
    // is what lets a heavy arm meet a light stem at the center at every
    // font size. A cell too short for 2 pixels takes 1 so thin fonts stay
    // legible.
    private static int thickness(int level, int h) {
        if (h < 12)
            return 1;
        return level >= 3 ? 3 : 2;
    }

    // A horizontal bar centered on y, from x1 to x2, at the given level.
    private static void hline(Ctx c, int x1, int x2, int y, int level) {
        int t = thickness(level, c.h);
        c.g.fillRect(x1, y - t / 2, x2 - x1, t);
    }

    // A vertical bar centered on x, from y1 to y2, at the given level.
    private static void vline(Ctx c, int y1, int y2, int x, int level) {
        int t = thickness(level, c.h);
        c.g.fillRect(x - t / 2, y1, t, y2 - y1);
    }

    // The left or right half of a horizontal line, grown past the center
    // by extend so it meets a perpendicular arm.
    private static void halfH(Ctx c, int level, boolean right, int extend) {
        int x1 = right ? c.cx - extend : c.left;
        int x2 = right ? c.right : c.cx + extend;
        hline(c, x1, x2, c.cy, level);
    }

    // The top or bottom half of a vertical line, grown past the center.
    private static void halfV(Ctx c, int level, boolean bottom, int extend) {
        int y1 = bottom ? c.cy - extend : c.top;
        int y2 = bottom ? c.bottom : c.cy + extend;
        vline(c, y1, y2, c.cx, level);
    }

    // A dashed line: kitty's walk -- holes of cell/8, the first half off
    // the left edge, separated by blocks of (cell - (num+1)*hole)/(num+1),
    // which is at least 1 for any cell wide enough to have holes at all.
    // The walk's period hole+block is constant, so the dashes are even and
    // tile across cells; a trailing dash shorter than a block is dropped
    // so no stub hangs off the far edge. Geometry cannot erase the
    // background, so the dashes -- the holes' complement -- are drawn.
    private static void dashedH(Ctx c, int level, int num) {
        int hole = c.w / 8;
        if (hole < 1)
            return;
        int block = (c.w - (num + 1) * hole) / (num + 1);
        if (block < 1)
            block = 1;
        int t = thickness(level, c.h);
        // With hole 1 the first "half" hole is a whole pixel, so a last
        // hole reaching the right edge would meet the next cell's first
        // hole as a doubled gap; drop it and let the final dash run to the
        // edge -- one long dash beats a double gap in the rhythm. With
        // hole >= 2 the edge remnant and the next cell's half hole sum to
        // a full gap, so kitty's walk stands.
        int pos = -hole / 2;
        int dashStart = 0;
        while (pos < c.w) {
            int hl = Math.max(0, pos);
            int hr = Math.min(c.w, pos + hole);
            if (hole == 1 && hr == c.w && hl > 0)
                break;
            if (hl > dashStart)
                c.g.fillRect(c.left + dashStart, c.cy - t / 2, hl - dashStart, t);
            dashStart = hr;
            pos = hr + block;
        }
        if (c.w > dashStart)
            c.g.fillRect(c.left + dashStart, c.cy - t / 2, c.w - dashStart, t);
    }

    private static void dashedV(Ctx c, int level, int num) {
        int hole = c.h / 8;
        if (hole < 1)
            return;
        int block = (c.h - (num + 1) * hole) / (num + 1);
        if (block < 1)
            block = 1;
        int t = thickness(level, c.h);
        int pos = -hole / 2;
        int dashStart = 0;
        while (pos < c.h) {
            int hl = Math.max(0, pos);
            int hr = Math.min(c.h, pos + hole);
            if (hl > dashStart)
                c.g.fillRect(c.cx - t / 2, c.top + dashStart, t, hl - dashStart);
            dashStart = hr;
            pos = hr + block;
        }
        if (c.h - dashStart >= block)
            c.g.fillRect(c.cx - t / 2, c.top + dashStart, t, c.h - dashStart);
    }

    // A corner: the horizontal arm reaches past the center to the far edge
    // of the vertical arm, so a heavy (odd-thickness) stem is covered whole
    // and the join shows no step. The reach is direction-dependent: the
    // stem spans [cx - t/2, cx - t/2 + t), so a bar ending at the stem's
    // right edge (opening left, ┘ ┐) needs ceil(t/2), while one starting
    // at its left edge (opening right, ┌ └) needs floor(t/2) -- a uniform
    // ceil pokes a one-pixel tab past the stem on the right-opening
    // corners (┎ ┖ ┏ ┗).
    private static void corner(Ctx c, char which, int hlevel, int vlevel) {
        final boolean hRight = which == '\u250C' || which == '\u2514'; // ┌ └
        final boolean vTop = which == '\u2514' || which == '\u2518'; // └ ┘
        final int vt = thickness(vlevel, c.h);
        halfH(c, hlevel, hRight, hRight ? vt / 2 : (vt + 1) / 2);
        halfV(c, vlevel, !vTop, 0);
    }

    // A T on a vertical stem: top and bottom verticals, one horizontal.
    // The arms meet at the center exactly: kitty's halves tile [0,cx) and
    // [cx,w), and the stem is centered on cx, so no extension is needed.
    private static void vertT(Ctx c, char which, int a, int b, int d) {
        halfV(c, a, false, 0);
        halfH(c, b, which != '\u2524', 0); // ┤ opens left, else right
        halfV(c, d, true, 0);
    }

    // A T on a horizontal stem: left and right horizontals, one vertical.
    private static void horzT(Ctx c, char which, int a, int b, int d) {
        halfH(c, a, false, 0);
        halfH(c, b, true, 0);
        halfV(c, d, which != '\u2534', 0); // ┴ opens up, else down
    }

    // A cross with each of its four arms at its own level.
    private static void cross(Ctx c, int a, int b, int t, int d) {
        halfH(c, a, false, 0);
        halfH(c, b, true, 0);
        halfV(c, t, false, 0);
        halfV(c, d, true, 0);
    }

    // The gap between the two lines of a double line: kitty draws them at
    // the center plus and minus one light thickness.
    private static int gap(Ctx c) {
        return thickness(2, c.h);
    }

    // A double horizontal line: two light lines straddling the center,
    // over [x1, x2), optionally only the top or bottom line.
    private static void dhline(Ctx c, int x1, int x2, String only) {
        int g = gap(c);
        if (!"bottom".equals(only))
            hline(c, x1, x2, c.cy - g, 1);
        if (!"top".equals(only))
            hline(c, x1, x2, c.cy + g, 1);
    }

    // A double vertical line.
    private static void dvline(Ctx c, int y1, int y2, String only) {
        int g = gap(c);
        if (!"right".equals(only))
            vline(c, y1, y2, c.cx - g, 1);
        if (!"left".equals(only))
            vline(c, y1, y2, c.cx + g, 1);
    }

    // A corner where two double lines meet (╔╗╚╝), kitty's construction:
    // the outer horizontal spans to the edge, the inner one stops short of
    // the vertical pair, and the verticals reach the edges on the closed
    // side, the inner one shortened the same way.
    private static void dcorner(Ctx c, char which) {
        int hgap = gap(c);
        int vgap = gap(c);
        boolean hRight = which == '\u2554' || which == '\u255A'; // ╔ ╚
        boolean vTop = which == '\u255A' || which == '\u255D'; // ╚ ╝
        int x1 = hRight ? c.cx : c.left;
        int x2 = hRight ? c.right : c.cx;
        int ydelta = vTop ? hgap : -hgap;
        if (!hRight)
            x2 += vgap;
        else
            x1 -= vgap;
        hline(c, x1, x2, c.cy + ydelta, 1);
        if (!hRight)
            x2 -= 2 * vgap;
        else
            x1 += 2 * vgap;
        hline(c, x1, x2, c.cy - ydelta, 1);
        int y1 = vTop ? c.top : c.cy;
        int y2 = vTop ? c.cy : c.bottom;
        int xdelta = hRight ? vgap : -vgap;
        int yd = thickness(1, c.h) / 2;
        if (vTop)
            y2 += hgap + yd;
        else
            y1 -= hgap + yd;
        vline(c, y1, y2, c.cx - xdelta, 1);
        if (vTop)
            y2 -= 2 * hgap;
        else
            y1 += 2 * hgap;
        vline(c, y1, y2, c.cx + xdelta, 1);
    }

    // A corner where a double horizontal meets a light vertical (╒╕╘╛):
    // the double spans the open half, the vertical reaches into it.
    private static void dvcorner(Ctx c, char which) {
        boolean hRight = which == '\u2552' || which == '\u2558'; // ╒ ╘
        boolean vTop = which == '\u2558' || which == '\u255B'; // ╘ ╛
        dhline(c, hRight ? c.cx : c.left, hRight ? c.right : c.cx, null);
        halfV(c, 1, !vTop, gap(c) / 2 + thickness(1, c.h));
    }

    // A corner where a light horizontal meets a double vertical (╓╖╙╜).
    private static void dhcorner(Ctx c, char which) {
        boolean vTop = which == '\u2559' || which == '\u255C'; // ╙ ╜
        boolean hRight = which == '\u2553' || which == '\u2559'; // ╓ ╙
        dvline(c, vTop ? c.top : c.cy, vTop ? c.cy : c.bottom, null);
        halfH(c, 1, hRight, gap(c) / 2 + thickness(1, c.h));
    }

    // A light line piped into a double line (╟╢╤╧): the double crosses the
    // cell, the light one reaches it from one side.
    private static void dpip(Ctx c, char which) {
        int g = gap(c);
        if (which == '\u255F' || which == '\u2562') { // ╟ ╢
            dvline(c, c.top, c.bottom, null);
            int x1 = which == '\u2562' ? c.left : c.cx + g;
            int x2 = which == '\u2562' ? c.cx - g : c.right;
            hline(c, x1, x2, c.cy, 1);
        } else { // ╤ ╧
            dhline(c, c.left, c.right, null);
            int y1 = which == '\u2567' ? c.top : c.cy + g;
            int y2 = which == '\u2567' ? c.cy - g : c.bottom;
            vline(c, y1, y2, c.cx, 1);
        }
    }

    // One quadrant of a double-line cross (╬ and its mixed cousins): a
    // short horizontal and vertical meeting near the center, offset by the
    // gap; which names the quadrant as kitty does -- 't'/'b' and 'l'/'r'.
    private static void innerCorner(Ctx c, String which) {
        int hgap = gap(c);
        int vgap = gap(c);
        int vthick = thickness(1, c.h) / 2;
        boolean left = which.indexOf('l') >= 0;
        boolean top = which.indexOf('t') >= 0;
        // The left quadrant's horizontal stops exactly at the double
        // line's left stroke and the right quadrant starts exactly at the
        // right stroke's left edge -- both flush, no pixel poked into the
        // gap between the strokes (kitty's +1 pokes one, which reads as a
        // notch at small cell sizes).
        int x1 = left ? c.left : c.cx + hgap - vthick;
        int x2 = left ? c.cx - hgap + vthick : c.right;
        hline(c, x1, x2, c.cy + (top ? -vgap : vgap), 1);
        int y1 = top ? c.top : c.cy + vgap;
        int y2 = top ? c.cy - vgap : c.bottom;
        vline(c, y1, y2, c.cx + (left ? -hgap : hgap), 1);
    }

    // A diagonal, drawn with antialiasing so it is not a staircase.
    private static void diagonal(Ctx c, boolean down) {
        Object oldAA = c.g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        java.awt.Stroke oldStroke = c.g.getStroke();
        c.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        // CAP_SQUARE so the stroke runs half its width past each corner:
        // the butt cap's antialiased notch at the cell corner would show
        // as a gap where diagonals join across cells.
        c.g.setStroke(new BasicStroke(thickness(1, c.h), BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
        if (down) // ╲
            c.g.draw(new Line2D.Float(c.left, c.top, c.right, c.bottom));
        else // ╱
            c.g.draw(new Line2D.Float(c.left, c.bottom, c.right, c.top));
        c.g.setStroke(oldStroke);
        c.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
    }

    // A rounded corner: kitty's rectircle, the superellipse
    // (|x|/a)^(2a/r) + (|y|/b)^(2b/r) = 1 with a, b the half cell and r
    // half the cell width. The tall y exponent makes the curve hug the
    // corner -- a short bend at the corner, long straight runs to the edge
    // midpoints where the neighboring lines join -- where a plain ellipse
    // would smear the bend across the whole quadrant.
    //
    // The arc is rasterized once per cell size as the ╭ quadrant and the
    // other three corners mirror its pixel mask. Stroking the mirrored
    // path directly leaves a few pixels' asymmetry -- the 2-pixel stroke's
    // pixel coverage rounds differently for x = right - xt than for
    // x = left + xt -- which reads as ╭ and ╰ looking rounder than ╮ and
    // ╯; mirroring the finished mask makes all four exactly alike.
    private static final Map<Long, boolean[]> ARC_MASKS = new ConcurrentHashMap<>();

    private static void rounded(Ctx c, char which) {
        final boolean[] mask = arcMask(c.w, c.h);
        final boolean mirrorX = which == '\u256E' || which == '\u256F'; // ╮ ╯
        final boolean mirrorY = which == '\u256F' || which == '\u2570'; // ╯ ╰
        for (int y = 0; y < c.h; y++)
            for (int x = 0; x < c.w; x++)
                if (mask[y * c.w + x])
                    c.g.fillRect(c.left + (mirrorX ? c.w - 1 - x : x),
                                 c.top + (mirrorY ? c.h - 1 - y : y), 1, 1);
    }

    // The ╭ quadrant's pixels for a w×h cell: the rectircle walked as a
    // hard-edged polyline (kitty smooths by supersampling, which j does
    // not; an antialiased hairline tapers thinner than the 2px bars it
    // joins), plus a full-thickness square at each edge midpoint where the
    // neighboring │ and ─ join, so those junctions are as wide as both
    // sides.
    private static boolean[] arcMask(int w, int h) {
        final long key = ((long) w << 32) | h;
        boolean[] mask = ARC_MASKS.get(key);
        if (mask != null)
            return mask;
        final BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
        g.setStroke(new BasicStroke(thickness(1, h), BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
        final double a = w / 2.0;
        final double b = h / 2.0;
        final double yexp = h / a; // kitty's cell_height / radius
        final double xexp = 0.5; // kitty's radius / cell_width
        // t runs from the midpoint of the bottom edge (where the │ below
        // joins) to the midpoint of the right edge (where the ─ beside
        // joins).
        final Path2D.Double arc = new Path2D.Double();
        final int steps = Math.max(8, h);
        for (int i = 0; i <= steps; i++) {
            final double t = (double) i / steps;
            final double xt = a * Math.pow(1.0 - Math.pow(t, yexp), xexp);
            final double x = w - xt;
            final double y = (2.0 - t) * b;
            if (i == 0)
                arc.moveTo(x, y);
            else
                arc.lineTo(x, y);
        }
        final int t = thickness(1, h);
        g.fillRect(w / 2 - t / 2, h - t, t, t);
        g.fillRect(w - t, h / 2 - t / 2, t, t);
        g.draw(arc);
        g.dispose();
        mask = new boolean[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                mask[y * w + x] = img.getRGB(x, y) != 0xFF000000;
        ARC_MASKS.put(key, mask);
        return mask;
    }

    // The level tables kitty generates the mixed characters from (t=1, f=3).
    private static final int[] HL = {1, 3, 1, 3};
    private static final int[] VL = {1, 1, 3, 3};
    private static final int[][] CROSS = {
        {1,1,1,1},{3,1,1,1},{1,3,1,1},{3,3,1,1},{1,1,3,1},{1,1,1,3},{1,1,3,3},{3,1,3,1},
        {1,3,3,1},{3,1,1,3},{1,3,1,3},{3,3,3,1},{3,3,1,3},{3,1,3,3},{1,3,3,3},{3,3,3,3}};
    private static final int[][] VT = {
        {1,1,1},{1,3,1},{3,1,1},{1,1,3},{3,1,3},{3,3,1},{1,3,3},{3,3,3}};
    private static final int[][] HT = {
        {1,1,1},{3,1,1},{1,3,1},{3,3,1},{1,1,3},{3,1,3},{1,3,3},{3,3,3}};

    private static void box(Ctx c, char ch) {
        switch (ch) {
            // Light and heavy single lines.
            case '\u2500' -> hline(c, c.left, c.right, c.cy, 1); // ─
            case '\u2501' -> hline(c, c.left, c.right, c.cy, 3); // ━
            case '\u2502' -> vline(c, c.top, c.bottom, c.cx, 1); // │
            case '\u2503' -> vline(c, c.top, c.bottom, c.cx, 3); // ┃
            // Dashed and dotted lines: num holes.
            case '\u254C', '\u254D' -> dashedH(c, ch == '\u254D' ? 3 : 1, 1); // ╌ ╍
            case '\u2504', '\u2505' -> dashedH(c, ch == '\u2505' ? 3 : 1, 2); // ┄ ┅
            case '\u2508', '\u2509' -> dashedH(c, ch == '\u2509' ? 3 : 1, 3); // ┈ ┉
            case '\u254E', '\u254F' -> dashedV(c, ch == '\u254F' ? 3 : 1, 1); // ╎ ╏
            case '\u2506', '\u2507' -> dashedV(c, ch == '\u2507' ? 3 : 1, 2); // ┆ ┇
            case '\u250A', '\u250B' -> dashedV(c, ch == '\u250B' ? 3 : 1, 3); // ┊ ┋
            // Half lines, light and heavy, left/right and top/bottom.
            case '\u2574' -> halfH(c, 1, false, 0); // ╴
            case '\u2575' -> halfV(c, 1, false, 0); // ╵
            case '\u2576' -> halfH(c, 1, true, 0); // ╶
            case '\u2577' -> halfV(c, 1, true, 0); // ╷
            case '\u2578' -> halfH(c, 3, false, 0); // ╸
            case '\u2579' -> halfV(c, 3, false, 0); // ╹
            case '\u257A' -> halfH(c, 3, true, 0); // ╺
            case '\u257B' -> halfV(c, 3, true, 0); // ╻
            case '\u257C' -> { halfH(c, 1, false, 0); halfH(c, 3, true, 0); } // ╼
            case '\u257D' -> { halfV(c, 1, false, 0); halfV(c, 3, true, 0); } // ╽
            case '\u257E' -> { halfH(c, 3, false, 0); halfH(c, 1, true, 0); } // ╾
            case '\u257F' -> { halfV(c, 3, false, 0); halfV(c, 1, true, 0); } // ╿
            // Diagonals.
            case '\u2571' -> diagonal(c, false); // ╱
            case '\u2572' -> diagonal(c, true); // ╲
            case '\u2573' -> { diagonal(c, false); diagonal(c, true); } // ╳
            // Rounded corners.
            case '\u256D', '\u256E', '\u256F', '\u2570' -> rounded(c, ch); // ╭╮╯╰
            // Double lines.
            case '\u2550' -> dhline(c, c.left, c.right, null); // ═
            case '\u2551' -> dvline(c, c.top, c.bottom, null); // ║
            // Double-and-light junctions.
            case '\u255E' -> { vline(c, c.top, c.bottom, c.cx, 1); dhline(c, c.cx, c.right, null); } // ╞
            case '\u2561' -> { vline(c, c.top, c.bottom, c.cx, 1); dhline(c, c.left, c.cx, null); } // ╡
            case '\u2565' -> { hline(c, c.left, c.right, c.cy, 1); dvline(c, c.cy, c.bottom, null); } // ╥
            case '\u2568' -> { hline(c, c.left, c.right, c.cy, 1); dvline(c, c.top, c.cy, null); } // ╨
            case '\u256A' -> { vline(c, c.top, c.bottom, c.cx, 1); dhline(c, c.left, c.cx, null); dhline(c, c.cx, c.right, null); } // ╪
            case '\u256B' -> { hline(c, c.left, c.right, c.cy, 1); dvline(c, c.top, c.cy, null); dvline(c, c.cy, c.bottom, null); } // ╫
            case '\u256C' -> { for (String q : new String[]{"tl", "tr", "bl", "br"}) innerCorner(c, q); } // ╬
            case '\u2560' -> { innerCorner(c, "tr"); innerCorner(c, "br"); dvline(c, c.top, c.bottom, "left"); } // ╠
            case '\u2563' -> { innerCorner(c, "tl"); innerCorner(c, "bl"); dvline(c, c.top, c.bottom, "right"); } // ╣
            case '\u2566' -> { innerCorner(c, "bl"); innerCorner(c, "br"); dhline(c, c.left, c.right, "top"); } // ╦
            case '\u2569' -> { innerCorner(c, "tl"); innerCorner(c, "tr"); dhline(c, c.left, c.right, "bottom"); } // ╩
            default -> boxFamily(c, ch);
        }
    }

    // The generated families: corners, T-junctions and crosses, each code a
    // level combination indexed from its family start, and the double-line
    // corners and pips.
    private static void boxFamily(Ctx c, char ch) {
        if (ch >= '\u250C' && ch <= '\u250F') // ┌ ┍ ┎ ┏
            corner(c, '\u250C', HL[ch - '\u250C'], VL[ch - '\u250C']);
        else if (ch >= '\u2510' && ch <= '\u2513') // ┐ ┑ ┒ ┓
            corner(c, '\u2510', HL[ch - '\u2510'], VL[ch - '\u2510']);
        else if (ch >= '\u2514' && ch <= '\u2517') // └ ┕ ┖ ┗
            corner(c, '\u2514', HL[ch - '\u2514'], VL[ch - '\u2514']);
        else if (ch >= '\u2518' && ch <= '\u251B') // ┘ ┙ ┚ ┛
            corner(c, '\u2518', HL[ch - '\u2518'], VL[ch - '\u2518']);
        else if (ch >= '\u251C' && ch <= '\u2523') { // ├ and 7 mixed
            int[] l = VT[ch - '\u251C'];
            vertT(c, '\u251C', l[0], l[1], l[2]);
        } else if (ch >= '\u2524' && ch <= '\u252B') { // ┤ and 7 mixed
            int[] l = VT[ch - '\u2524'];
            vertT(c, '\u2524', l[0], l[1], l[2]);
        } else if (ch >= '\u252C' && ch <= '\u2533') { // ┬ and 7 mixed
            int[] l = HT[ch - '\u252C'];
            horzT(c, '\u252C', l[0], l[1], l[2]);
        } else if (ch >= '\u2534' && ch <= '\u253B') { // ┴ and 7 mixed
            int[] l = HT[ch - '\u2534'];
            horzT(c, '\u2534', l[0], l[1], l[2]);
        } else if (ch >= '\u253C' && ch <= '\u254B') { // ┼ and 15 mixed
            int[] l = CROSS[ch - '\u253C'];
            cross(c, l[0], l[1], l[2], l[3]);
        } else if (ch == '\u2552' || ch == '\u2555' || ch == '\u2558' || ch == '\u255B') // ╒ ╕ ╘ ╛
            dvcorner(c, ch);
        else if (ch == '\u2553' || ch == '\u2556' || ch == '\u2559' || ch == '\u255C') // ╓ ╖ ╙ ╜
            dhcorner(c, ch);
        else if (ch == '\u2554' || ch == '\u2557' || ch == '\u255A' || ch == '\u255D') // ╔ ╗ ╚ ╝
            dcorner(c, ch);
        else if (ch == '\u255F' || ch == '\u2562' || ch == '\u2564' || ch == '\u2567') // ╟ ╢ ╤ ╧
            dpip(c, ch);
    }

    // A vertical or horizontal eighth band, the way kitty divides the cell
    // into eight and spreads the remainder over the middle bands.
    private static void eightBar(Ctx c, int which, boolean horizontal) {
        int size = horizontal ? c.h : c.w;
        int t = Math.max(1, size / 8);
        int block = t * 8;
        int start, end;
        if (block >= size) {
            start = Math.min(which * t, size - t);
            end = start + t;
        } else {
            int[] th = {t, t, t, t, t, t, t, t};
            int extra = size - block;
            int[] order = {3, 4, 2, 5, 6, 1, 7, 0};
            for (int k = 0; k < order.length && extra > 0; k++, extra--)
                th[order[k]]++;
            int pos = 0;
            for (int k = 0; k < which; k++)
                pos += th[k];
            start = pos;
            end = pos + th[which];
        }
        if (horizontal)
            c.g.fillRect(c.left, c.top + start, c.w, end - start);
        else
            c.g.fillRect(c.left + start, c.top, end - start, c.h);
    }

    // One quadrant of the cell: (x, y) in {0,1} picks which.
    private static void quad(Ctx c, int x, int y) {
        int halfW = c.w / 2, halfH = c.h / 2;
        int x1 = x == 0 ? c.left : c.left + halfW;
        int x2 = x == 0 ? c.left + halfW : c.right;
        int y1 = y == 0 ? c.top : c.top + halfH;
        int y2 = y == 0 ? c.top + halfH : c.bottom;
        c.g.fillRect(x1, y1, x2 - x1, y2 - y1);
    }

    // A dithered shade, kitty's pattern: squares of a twelfth of the cell,
    // light (25%), medium (50%) or dark (75%).
    private static void shade(Ctx c, int density) {
        int s = Math.max(1, c.w / 12);
        for (int y = 0; y < c.h; y += s)
            for (int x = 0; x < c.w; x += s) {
                int r = y / s, col = x / s;
                boolean fill = switch (density) {
                    case 1 -> r % 2 == 0 && col % 2 == 0;
                    case 3 -> (r % 2 != col % 2) || r % 2 == 1;
                    default -> r % 2 == col % 2;
                };
                if (fill)
                    c.g.fillRect(c.left + x, c.top + y, Math.min(s, c.w - x), Math.min(s, c.h - y));
            }
    }

    private static void block(Ctx c, char ch) {
        switch (ch) {
            // Eighths rising from the bottom (▁..█) and from the left (▏..▉).
            case '\u2580' -> { for (int k = 0; k <= 3; k++) eightBar(c, k, true); } // ▀
            case '\u2581' -> eightBar(c, 7, true); // ▁
            case '\u2582' -> { eightBar(c, 6, true); eightBar(c, 7, true); } // ▂
            case '\u2583' -> { eightBar(c, 5, true); eightBar(c, 6, true); eightBar(c, 7, true); } // ▃
            case '\u2584' -> { eightBar(c, 4, true); eightBar(c, 5, true); eightBar(c, 6, true); eightBar(c, 7, true); } // ▄
            case '\u2585' -> { eightBar(c, 3, true); eightBar(c, 4, true); eightBar(c, 5, true); eightBar(c, 6, true); eightBar(c, 7, true); } // ▅
            case '\u2586' -> { eightBar(c, 2, true); eightBar(c, 3, true); eightBar(c, 4, true); eightBar(c, 5, true); eightBar(c, 6, true); eightBar(c, 7, true); } // ▆
            case '\u2587' -> { eightBar(c, 1, true); eightBar(c, 2, true); eightBar(c, 3, true); eightBar(c, 4, true); eightBar(c, 5, true); eightBar(c, 6, true); eightBar(c, 7, true); } // ▇
            case '\u2588' -> c.g.fillRect(c.left, c.top, c.w, c.h); // █
            case '\u2589' -> { for (int k = 0; k <= 6; k++) eightBar(c, k, false); } // ▉
            case '\u258A' -> { for (int k = 0; k <= 5; k++) eightBar(c, k, false); } // ▊
            case '\u258B' -> { for (int k = 0; k <= 4; k++) eightBar(c, k, false); } // ▋
            case '\u258C' -> { for (int k = 0; k <= 3; k++) eightBar(c, k, false); } // ▌
            case '\u258D' -> { for (int k = 0; k <= 2; k++) eightBar(c, k, false); } // ▍
            case '\u258E' -> { for (int k = 0; k <= 1; k++) eightBar(c, k, false); } // ▎
            case '\u258F' -> eightBar(c, 0, false); // ▏
            case '\u2590' -> { for (int k = 4; k <= 7; k++) eightBar(c, k, false); } // ▐
            case '\u2594' -> eightBar(c, 0, true); // ▔
            case '\u2595' -> eightBar(c, 7, false); // ▕
            // Shades.
            case '\u2591' -> shade(c, 1); // ░
            case '\u2592' -> shade(c, 2); // ▒
            case '\u2593' -> shade(c, 3); // ▓
            // Quadrants.
            case '\u2596' -> quad(c, 0, 1); // ▖
            case '\u2597' -> quad(c, 1, 1); // ▗
            case '\u2598' -> quad(c, 0, 0); // ▘
            case '\u2599' -> { quad(c, 0, 0); quad(c, 0, 1); quad(c, 1, 1); } // ▙
            case '\u259A' -> { quad(c, 0, 0); quad(c, 1, 1); } // ▚
            case '\u259B' -> { quad(c, 0, 0); quad(c, 1, 0); quad(c, 0, 1); } // ▛
            case '\u259C' -> { quad(c, 0, 0); quad(c, 1, 1); quad(c, 1, 0); } // ▜
            case '\u259D' -> quad(c, 1, 0); // ▝
            case '\u259E' -> { quad(c, 1, 0); quad(c, 0, 1); } // ▞
            case '\u259F' -> { quad(c, 1, 0); quad(c, 0, 1); quad(c, 1, 1); } // ▟
            default -> { }
        }
    }
}
