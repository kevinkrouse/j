/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import java.util.List;
import org.armedbear.j.Buffer;
import org.armedbear.j.FormatTable;
import org.armedbear.j.Formatter;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.util.Utilities;

/** Inspector prose is plain text. Each printed value is an independent Clojure form. */
public final class ClojureInspectorFormatter extends Formatter {
    private final List<int[]> values;

    /** The rendering's ordered {line, start, exclusive end, idx} spans, in raw buffer offsets. */
    public ClojureInspectorFormatter(Buffer buffer, List<int[]> values) {
        super(buffer);
        this.values = values;
    }

    @Override
    public FormatTable getFormatTable() {
        if (formatTable == null)
            formatTable = ClojureFormatter.syntaxTable(false);
        return formatTable;
    }

    @Override
    public LineSegmentList formatLine(Line line) {
        clearSegmentList();
        String text = line == null ? "" : line.getText();
        if (text == null || text.isEmpty()) {
            addSegment("", ClojureFormatter.TEXT);
            return segmentList;
        }
        int number = line.lineNumber();
        int first = 0, limit = values.size();
        while (first < limit) {
            int mid = (first + limit) >>> 1;
            if (values.get(mid)[0] < number)
                first = mid + 1;
            else
                limit = mid;
        }
        int tabs = buffer.getTabWidth();
        String display = Utilities.detab(text, tabs);
        int raw = 0, column = 0;
        for (int i = first; i < values.size() && values.get(i)[0] == number; ++i) {
            int[] value = values.get(i);
            int start = value[1], end = value[2];
            int valueColumn = advance(text, display, raw, start, column, tabs);
            if (raw < start)
                addSegment(display, column, valueColumn, ClojureFormatter.TEXT);
            column = addValue(text, display, start, end, valueColumn, tabs);
            raw = end;
        }
        // Orchard sends a drilled-into string's printed representation and root nil as
        // literal text, not :value directives. Its separate indented Print section is prose.
        if (raw == 0 && text.startsWith("Value: \"")) {
            int start = "Value: ".length();
            addSegment(display, 0, start, ClojureFormatter.TEXT);
            addValue(text, display, start, text.length(), start, tabs);
        } else if (raw == 0 && text.equals("nil")) {
            addSegment(display, ClojureFormatter.CONSTANT);
        } else if (raw < text.length()) {
            addSegment(display, column, display.length(), ClojureFormatter.TEXT);
        }
        return segmentList;
    }

    private int addValue(String text, String display, int start, int end, int column, int tabs) {
        if (start == end)
            return column;
        String value = text.substring(start, end);
        var syntax = new ClojureFormatter.SemanticCursor();
        for (var token : ClojureLineScanner.scan(value, 0).spans()) {
            int next = advance(text, display, start + token.start(), start + token.end(), column, tabs);
            addSegment(display, column, next, syntax.consume(value, token));
            column = next;
        }
        return column;
    }

    private static int advance(String raw, String display, int from, int to, int column, int tabs) {
        if (raw == display) // detab returns the original string when no expansion is necessary
            return to;
        for (int i = from; i < to; ++i)
            column += raw.charAt(i) == '\t' ? tabs - column % tabs : 1;
        return column;
    }
}
