/*
 * Table.java
 *
 * Copyright (C) 1998-2003 Peter Graves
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

package org.armedbear.j.mode.web;

import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.ImageLink;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.mode.html.HtmlLineSegment;
import org.armedbear.j.util.Utilities;

/**
 * An HTML table, gathered whole while the page loads and laid out when it
 * ends, so that its columns line up. Each column is as wide as its widest
 * cell when the table fits the width it is given. When it does not, each
 * column keeps room for its longest word, the rest of the width goes to the
 * columns in proportion to how much more they want, and their cells wrap.
 */
final class Table implements WebConstants {
    // Spaces between two columns.
    private static final int GAP = 2;

    /** A ref in a table: its name, and its column in a laid-out line. */
    record Anchor(String name, int col) {}

    /** A laid-out line of a table. */
    record Rendered(LineSegmentList segments, List<Anchor> anchors, int sourceOffset) {}

    // What a cell holds, top to bottom.
    private sealed interface Block permits Text, Rule, Nested {}

    // <hr>: a rule across the cell.
    private record Rule(int sourceOffset) implements Block {}

    // A table in a cell, indent columns in.
    private record Nested(Table table, int indent) implements Block {}

    // A line of a cell as the page gave it, not yet wrapped. text is the
    // segments' text without its trailing spaces.
    private record Text(List<HtmlLineSegment> segments, String text, List<Anchor> anchors, int sourceOffset,
            boolean preformatted) implements Block {

        static Text of(LineSegmentList list, List<Anchor> anchors, int sourceOffset, boolean preformatted) {
            final List<HtmlLineSegment> segments = new ArrayList<>();
            final StringBuilder sb = new StringBuilder();
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    final HtmlLineSegment segment = (HtmlLineSegment) list.getSegment(i);
                    segments.add(segment);
                    sb.append(segment.getText());
                }
            }
            int end = sb.length();
            while (end > 0 && sb.charAt(end - 1) == ' ')
                --end;
            sb.setLength(end);
            return new Text(segments, sb.toString(), anchors, sourceOffset, preformatted);
        }

        boolean blank() {
            return text.isBlank() && anchors.isEmpty();
        }

        // Where the text starts after its indent and any bullet or item
        // number ("12. "): where its wrapped lines start.
        int hang() {
            final int n = text.length();
            int i = 0;
            while (i < n && text.charAt(i) == ' ')
                ++i;
            int digits = i;
            while (digits < n && Character.isDigit(text.charAt(digits)))
                ++digits;
            if (digits > i && digits + 1 < n && text.charAt(digits) == '.' && text.charAt(digits + 1) == ' ')
                i = digits + 1;
            else if (i < n && text.charAt(i) == '\u2022')
                ++i;
            while (i < n && text.charAt(i) == ' ')
                ++i;
            return i < n ? i : 0;
        }

        // The narrowest the line can be wrapped without breaking a word.
        int min() {
            if (preformatted)
                return text.length();
            final boolean[] breaks = breaks();
            final int hang = hang();
            int longest = 0;
            int run = 0;
            for (int i = hang; i < text.length(); i++) {
                if (breaks[i])
                    run = 0;
                else
                    longest = Math.max(longest, ++run);
            }
            return hang + longest;
        }

        int max() {
            return text.length();
        }

        // Where the line may break: at a space, but not in an image link's
        // text, which an image is drawn for where it starts.
        private boolean[] breaks() {
            final boolean[] breaks = new boolean[text.length()];
            for (int i = 0; i < text.length(); i++)
                breaks[i] = text.charAt(i) == ' ';
            int at = 0;
            for (HtmlLineSegment segment : segments) {
                final int length = segment.getText().length();
                if (segment.getLink() instanceof ImageLink) {
                    for (int i = at; i < Math.min(at + length, text.length()); i++)
                        breaks[i] = false;
                }
                at += length;
            }
            return breaks;
        }

        // The line wrapped to width, its wrapped lines indented to its hang.
        // A word wider than that goes whole, past the edge.
        List<Rendered> wrap(int width) {
            final int n = text.length();
            final List<int[]> ranges = new ArrayList<>();
            final int hang = hang();
            if (preformatted || n <= width) {
                ranges.add(new int[] { 0, n });
            } else {
                final boolean[] breaks = breaks();
                int begin = 0;
                while (begin < n) {
                    final boolean first = ranges.isEmpty();
                    final int indent = first ? 0 : hang;
                    // A line holds at least its first word.
                    final int word = first ? hang : begin;
                    int end;
                    if (indent + n - begin <= width) {
                        end = n;
                    } else {
                        end = begin + width - indent;
                        while (end > word && !breaks[end])
                            --end;
                        if (end <= word) {
                            end = word;
                            while (end < n && !breaks[end])
                                ++end;
                        }
                    }
                    int e = end;
                    while (e > begin && text.charAt(e - 1) == ' ')
                        --e;
                    ranges.add(new int[] { begin, e });
                    begin = end;
                    while (begin < n && text.charAt(begin) == ' ')
                        ++begin;
                }
            }
            final List<Rendered> lines = new ArrayList<>(ranges.size());
            for (int k = 0; k < ranges.size(); k++) {
                final int begin = ranges.get(k)[0];
                final int end = ranges.get(k)[1];
                final int indent = k == 0 ? 0 : hang;
                final LineSegmentList list = new LineSegmentList();
                if (indent > 0)
                    list.addSegment(new HtmlLineSegment(Utilities.spaces(indent), FORMAT_WHITESPACE, null));
                int at = 0;
                for (HtmlLineSegment segment : segments) {
                    final String s = segment.getText();
                    final int from = Math.max(begin, at);
                    final int to = Math.min(end, at + s.length());
                    if (from < to)
                        list.addSegment(
                            new HtmlLineSegment(s.substring(from - at, to - at),
                                    segment.getFormat(),
                                    segment.getLink()));
                    at += s.length();
                }
                // A ref goes with the wrapped line it falls in, or before.
                final int next = k + 1 < ranges.size() ? ranges.get(k + 1)[0] : Integer.MAX_VALUE;
                final List<Anchor> here = new ArrayList<>();
                for (Anchor anchor : anchors) {
                    if ((k == 0 || anchor.col() >= begin) && anchor.col() < next)
                        here.add(new Anchor(anchor.name(), indent + Math.max(0, Math.min(anchor.col(), end) - begin)));
                }
                lines.add(new Rendered(list, here, sourceOffset));
            }
            return lines;
        }
    }

    private static final class Cell {
        private final int colspan;
        // width="N%", or 0.
        private final int percent;
        private final List<Block> blocks = new ArrayList<>();
        // Columns an image in the cell is drawn across.
        private int minimum;

        Cell(int colspan, int percent) {
            this.colspan = colspan;
            this.percent = percent;
        }

        // The narrowest the cell can be without breaking a word.
        int min() {
            int min = minimum;
            for (Block block : blocks) {
                min = Math.max(min, switch (block) {
                    case Text text -> text.min();
                    case Rule rule -> 0;
                    case Nested nested -> nested.indent() + nested.table().minWidth();
                });
            }
            return min;
        }

        // The width the cell takes unwrapped.
        int max() {
            int max = minimum;
            for (Block block : blocks) {
                max = Math.max(max, switch (block) {
                    case Text text -> text.max();
                    case Rule rule -> 0;
                    case Nested nested -> nested.indent() + nested.table().maxWidth();
                });
            }
            return max;
        }

        // The cell laid out width columns wide, without the blank lines it
        // starts or ends with.
        List<Rendered> render(int width) {
            int first = 0;
            int last = blocks.size();
            while (first < last && blocks.get(first) instanceof Text text && text.blank())
                ++first;
            while (last > first && blocks.get(last - 1) instanceof Text text && text.blank())
                --last;
            final List<Rendered> lines = new ArrayList<>();
            for (Block block : blocks.subList(first, last)) {
                switch (block) {
                    case Text text -> lines.addAll(text.wrap(width));
                    case Rule rule -> {
                        final LineSegmentList list = new LineSegmentList();
                        if (width > 0)
                            list.addSegment(new HtmlLineSegment("-".repeat(width), FORMAT_TEXT, null));
                        lines.add(new Rendered(list, List.of(), rule.sourceOffset()));
                    }
                    case Nested nested -> {
                        for (Rendered line : nested.table().render(width - nested.indent()))
                            lines.add(indent(line, nested.indent()));
                    }
                }
            }
            return lines;
        }
    }

    private final List<List<Cell>> rows = new ArrayList<>();
    // Each column's narrowest and widest, measured once the table is whole.
    private int[] mins;
    private int[] maxes;

    void startRow() {
        rows.add(new ArrayList<>());
    }

    void startCell(int colspan, int percent) {
        if (rows.isEmpty())
            startRow();
        rows.getLast().add(new Cell(colspan, percent));
    }

    // The cell being filled. Text before any <tr> or <td> gets one of its own.
    private Cell cell() {
        if (rows.isEmpty() || rows.getLast().isEmpty())
            startCell(1, 0);
        return rows.getLast().getLast();
    }

    void addLine(LineSegmentList segments, List<Anchor> anchors, int sourceOffset, boolean preformatted) {
        cell().blocks.add(Text.of(segments, anchors, sourceOffset, preformatted));
    }

    void addBlankLine(int sourceOffset) {
        addLine(null, List.of(), sourceOffset, false);
    }

    // Whether a paragraph needs a blank line before it: there is something
    // above it in the cell, and it is not one already.
    boolean needsBlankLine() {
        if (rows.isEmpty() || rows.getLast().isEmpty())
            return false;
        final List<Block> blocks = rows.getLast().getLast().blocks;
        return !blocks.isEmpty() && !(blocks.getLast() instanceof Text text && text.blank());
    }

    void addRule(int sourceOffset) {
        cell().blocks.add(new Rule(sourceOffset));
    }

    void addTable(Table table, int indent) {
        cell().blocks.add(new Nested(table, indent));
    }

    // Keeps the cell at least columns wide.
    void widen(int columns) {
        final Cell cell = cell();
        cell.minimum = Math.max(cell.minimum, columns);
    }

    int minWidth() {
        measure();
        return sum(mins) + gaps();
    }

    int maxWidth() {
        measure();
        return sum(maxes) + gaps();
    }

    /** The table laid out to fit width columns, if its words let it. */
    List<Rendered> render(int width) {
        final List<Rendered> lines = new ArrayList<>();
        final int[] widths = widths(width);
        final int n = widths.length;
        if (n == 0)
            return lines;
        final int[] starts = new int[n];
        for (int c = 1; c < n; c++)
            starts[c] = starts[c - 1] + widths[c - 1] + GAP;
        for (List<Cell> row : rows) {
            final List<List<Rendered>> cells = new ArrayList<>(row.size());
            int height = 0;
            int c = 0;
            for (Cell cell : row) {
                int cellWidth = GAP * (cell.colspan - 1);
                for (int i = c; i < c + cell.colspan; i++)
                    cellWidth += widths[i];
                final List<Rendered> rendered = cell.render(cellWidth);
                cells.add(rendered);
                height = Math.max(height, rendered.size());
                c += cell.colspan;
            }
            for (int i = 0; i < height; i++) {
                final LineSegmentList list = new LineSegmentList();
                final List<Anchor> anchors = new ArrayList<>();
                int sourceOffset = -1;
                int col = 0;
                c = 0;
                for (int k = 0; k < row.size(); k++) {
                    final List<Rendered> rendered = cells.get(k);
                    if (i < rendered.size()) {
                        final Rendered line = rendered.get(i);
                        if (sourceOffset < 0)
                            sourceOffset = line.sourceOffset();
                        final int length = length(line.segments());
                        if (length > 0 || !line.anchors().isEmpty()) {
                            // A cell that runs past its column still keeps a space from the next.
                            final int at = col == 0 ? starts[c] : Math.max(starts[c], col + 1);
                            if (at > col)
                                list.addSegment(
                                    new HtmlLineSegment(Utilities.spaces(at - col), FORMAT_WHITESPACE, null));
                            for (int s = 0; s < line.segments().size(); s++)
                                list.addSegment(line.segments().getSegment(s));
                            for (Anchor anchor : line.anchors())
                                anchors.add(new Anchor(anchor.name(), at + anchor.col()));
                            col = at + length;
                        }
                    }
                    c += row.get(k).colspan;
                }
                lines.add(new Rendered(list, anchors, sourceOffset));
            }
        }
        return lines;
    }

    private int columns() {
        int n = 0;
        for (List<Cell> row : rows) {
            int c = 0;
            for (Cell cell : row)
                c += cell.colspan;
            n = Math.max(n, c);
        }
        return n;
    }

    // Each column's narrowest without breaking a word, and its widest
    // unwrapped: from the cells in one column first, then from those
    // spanning several, which widen the columns they cover if they must.
    private void measure() {
        if (mins != null)
            return;
        final int n = columns();
        mins = new int[n];
        maxes = new int[n];
        for (boolean spanning : new boolean[] { false, true }) {
            for (List<Cell> row : rows) {
                int c = 0;
                for (Cell cell : row) {
                    if ((cell.colspan > 1) == spanning) {
                        if (spanning) {
                            spread(mins, c, cell.colspan, cell.min());
                            spread(maxes, c, cell.colspan, cell.max());
                        } else {
                            mins[c] = Math.max(mins[c], cell.min());
                            maxes[c] = Math.max(maxes[c], cell.max());
                        }
                    }
                    c += cell.colspan;
                }
            }
        }
        for (int c = 0; c < n; c++)
            maxes[c] = Math.max(maxes[c], mins[c]);
    }

    // Widens the span columns from from evenly, if they are narrower than need.
    private static void spread(int[] widths, int from, int span, int need) {
        int have = GAP * (span - 1);
        for (int i = from; i < from + span; i++)
            have += widths[i];
        final int extra = need - have;
        if (extra <= 0)
            return;
        for (int i = 0; i < span; i++)
            widths[from + i] += extra / span + (i < extra % span ? 1 : 0);
    }

    // The column widths for a table width columns wide.
    private int[] widths(int width) {
        measure();
        final int n = mins.length;
        final int[] max = maxes.clone();
        // width="N%" asks for that share of the width; the words in the
        // column still decide how narrow it can be.
        for (List<Cell> row : rows) {
            int c = 0;
            for (Cell cell : row) {
                if (cell.percent > 0 && cell.colspan == 1)
                    max[c] = Math.max(max[c], width * cell.percent / 100);
                c += cell.colspan;
            }
        }
        final int room = width - gaps();
        final int sumMin = sum(mins);
        final int sumMax = sum(max);
        if (sumMax <= room)
            return max;
        if (sumMin >= room)
            return mins.clone();
        final int extra = room - sumMin;
        final int[] widths = mins.clone();
        int given = 0;
        for (int c = 0; c < n; c++) {
            final int share = (int) ((long) extra * (max[c] - mins[c]) / (sumMax - sumMin));
            widths[c] += share;
            given += share;
        }
        for (int c = 0; given < extra && c < n; c++) {
            if (widths[c] < max[c]) {
                ++widths[c];
                ++given;
            }
        }
        return widths;
    }

    private int gaps() {
        return mins.length > 0 ? GAP * (mins.length - 1) : 0;
    }

    private static int sum(int[] values) {
        int sum = 0;
        for (int value : values)
            sum += value;
        return sum;
    }

    private static int length(LineSegmentList list) {
        int length = 0;
        for (int i = 0; i < list.size(); i++)
            length += list.getSegment(i).getText().length();
        return length;
    }

    // A nested table's line, moved indent columns into its cell.
    private static Rendered indent(Rendered line, int indent) {
        if (indent <= 0 || line.segments().size() == 0)
            return line;
        final LineSegmentList list = new LineSegmentList();
        list.addSegment(new HtmlLineSegment(Utilities.spaces(indent), FORMAT_WHITESPACE, null));
        for (int i = 0; i < line.segments().size(); i++)
            list.addSegment(line.segments().getSegment(i));
        final List<Anchor> anchors = new ArrayList<>();
        for (Anchor anchor : line.anchors())
            anchors.add(new Anchor(anchor.name(), indent + anchor.col()));
        return new Rendered(list, anchors, line.sourceOffset());
    }
}
