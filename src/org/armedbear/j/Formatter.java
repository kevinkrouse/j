/*
 * Formatter.java
 *
 * Copyright (C) 1998-2005 Peter Graves
 * Copyright (C) 2012-2026 Kevin Krouse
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

import java.awt.Color;
import java.util.List;
import java.util.Optional;
import org.armedbear.j.util.Utilities;

public abstract class Formatter {
    protected Buffer buffer;

    protected FormatTable formatTable;
    protected Color colorCaret;
    protected Color colorBackground;
    protected Color colorCurrentLineBackground;
    protected Color colorSelectionBackground;
    protected Color colorMatchingBracketBackground;
    protected Color colorSearchMatchBackground;
    protected Color colorCurrentSearchMatchBackground;
    protected Color colorWordHighlightBackground;

    protected LineSegmentList segmentList = new LineSegmentList();

    public Formatter() {}

    public Formatter(Buffer buffer) {
        this.buffer = buffer;
    }

    public FormatTable cachedFormatTable() {
        return formatTable;
    }

    public void setCachedFormatTable(FormatTable formatTable) {
        this.formatTable = formatTable;
    }

    public abstract LineSegmentList formatLine(Line line);

    public abstract FormatTable getFormatTable();

    public boolean parseBuffer() {
        buffer.setNeedsParsing(false);
        return false;
    }

    /** Release owned work without blocking or acquiring the buffer's text locks. */
    public void dispose() {
    }

    /** Includes native parsers owned by an installed wrapper, not detached formatters. */
    public boolean usesParser(Formatter parser) {
        return this == parser;
    }


    /**
     * The lexical context at {@code offset}: the state the parser is in
     * after consuming this line's text from its entering state
     * ({@code line.flags()}) up to that offset — not the entering state
     * and not the segment under the caret. A closing quote consumed
     * before the offset yields NEUTRAL; offset 0 is the entering state.
     * {@code offset} is a real character offset, not a detabbed column.
     * A scan must use local state and never touch the highlighting
     * parser's fields.
     *
     * @return the state, or empty when unsupported; NEUTRAL is an
     *         answer, not the unsupported sentinel
     */
    public Optional<LexicalContext> lexicalContextAt(Line line, int offset) {
        return Optional.empty();
    }

    /**
     * The context at every offset 0..{@code end} in one forward pass:
     * {@code states[i]} is what {@link #lexicalContextAt} would answer.
     * Exists because callers like the electric-pairs balance check need
     * many offsets on one line; per-offset queries rescan the prefix and
     * are quadratic. The default reports "cannot answer in bulk" so the
     * caller falls back to point queries at only the offsets it needs.
     */
    public Optional<LexicalContext[]> lexicalContexts(Line line, int end) {
        return Optional.empty();
    }

    /**
     * Whether this formatter considers {@code line} opaque to pairing:
     * a region the pairing queries should report OPAQUE for every
     * offset, whatever the line's raw flags say. The default is false;
     * a line's numeric flags belong to the formatter that set them, so
     * core must not read a numeric state (e.g. C's STATE_DISABLED) as
     * meaningful for every formatter. A formatter whose state does
     * carry such a meaning overrides this.
     */
    public boolean isPairingOpaqueLine(Line line) {
        return false;
    }

    // The mode whose language this formats: the buffer's, unless the
    // formatter is lent to a buffer in another, as Markdown lends one a
    // fenced block of Java.
    private Mode languageMode;

    /** Formats language's text, keywords and all, in a buffer of another. */
    public final void setLanguageMode(Mode language) {
        languageMode = language;
    }

    protected final Mode getLanguageMode() {
        return languageMode != null ? languageMode : buffer.getMode();
    }

    /** A table named for the language mode, whose preferences it reads. */
    protected final FormatTable newFormatTable() {
        return new FormatTable(getLanguageMode().getClass().getSimpleName());
    }

    protected final boolean isKeyword(String s) {
        return getLanguageMode().isKeyword(s);
    }

    // The mode's color for the first of properties it sets, else the theme's
    // for themeKey.
    private Color color(String themeKey, Property... properties) {
        final Mode mode = buffer.getMode();
        for (Property property : properties) {
            Color c = mode.getColorProperty(property);
            if (c != null)
                return c;
        }
        return DefaultTheme.getColor(themeKey);
    }

    public Color getCaretColor() {
        if (colorCaret == null)
            colorCaret = color("caret", Property.COLOR_CARET, Property.COLOR_TEXT);
        return colorCaret;
    }

    // A base background paints the line image whole: a translucent one
    // cannot erase the pixels before it. The color stands; its alpha does
    // not. (Falling back to the built-in default instead would drop the
    // active theme's color.)
    private static Color opaqueBase(Color c) {
        return c.getAlpha() == 255 ? c : new Color(c.getRed(), c.getGreen(), c.getBlue());
    }

    public Color getBackgroundColor() {
        if (colorBackground == null) {
            colorBackground = opaqueBase(color("background", Property.COLOR_BACKGROUND));
            if (buffer.isTransient())
                colorBackground = transientBackground(colorBackground);
        }
        return colorBackground;
    }

    /**
     * A transient buffer's background: the color.transientBackground
     * preference, else the background a little toward the text on a dark
     * one, a little darker and cool on a light one.
     */
    private Color transientBackground(Color bg) {
        final Color c = buffer.getMode().getColorProperty(Property.COLOR_TRANSIENT_BACKGROUND);
        if (c != null)
            return c;
        if (DefaultTheme.isDark(bg)) {
            return DefaultTheme.blend(bg, color("text", Property.COLOR_TEXT), 0.06);
        }
        return new Color(darker(bg.getRed(), 14), darker(bg.getGreen(), 10), darker(bg.getBlue(), 4));
    }

    public Color getCurrentLineBackgroundColor() {
        if (colorCurrentLineBackground == null)
            colorCurrentLineBackground = opaqueBase(
                    color("currentLineBackground", Property.COLOR_CURRENT_LINE_BACKGROUND));
        return colorCurrentLineBackground;
    }

    public Color getSelectionBackgroundColor() {
        if (colorSelectionBackground == null)
            colorSelectionBackground = color("selectionBackground", Property.COLOR_SELECTION_BACKGROUND);
        return colorSelectionBackground;
    }

    public Color getMatchingBracketBackgroundColor() {
        if (colorMatchingBracketBackground == null)
            colorMatchingBracketBackground =
                    color("matchingBracketBackground", Property.COLOR_MATCHING_BRACKET_BACKGROUND);
        return colorMatchingBracketBackground;
    }

    /**
     * Behind the byte under the caret in binary mode.
     */
    public Color getBinaryByteBackgroundColor() {
        final Color c =
                DefaultTheme.getColor("BinaryMode", "byteBackground", DefaultTheme.isDark(getBackgroundColor()));
        return c != null ? c : getMatchingBracketBackgroundColor();
    }

    /**
     * Behind the matches of a search, as vim's hlsearch paints them. A theme
     * that does not say falls back to its matching bracket background, which
     * it has already made readable behind its text.
     */
    public Color getSearchMatchBackgroundColor() {
        if (colorSearchMatchBackground == null)
            colorSearchMatchBackground = color(
                "searchMatchBackground",
                Property.COLOR_SEARCH_MATCH_BACKGROUND,
                Property.COLOR_MATCHING_BRACKET_BACKGROUND);
        return colorSearchMatchBackground;
    }

    /** Its own color, never the search's: these show without a search asked for. */
    public Color getWordHighlightBackgroundColor() {
        if (colorWordHighlightBackground == null)
            colorWordHighlightBackground =
                    color("wordHighlightBackground", Property.COLOR_WORD_HIGHLIGHT_BACKGROUND);
        return colorWordHighlightBackground;
    }

    /**
     * Behind the match a search being typed has the caret on. Unless a theme
     * says, the selection's color, which it has made to stand out.
     */
    public Color getCurrentSearchMatchBackgroundColor() {
        if (colorCurrentSearchMatchBackground == null) {
            colorCurrentSearchMatchBackground =
                    buffer.getMode().getColorProperty(Property.COLOR_CURRENT_SEARCH_MATCH_BACKGROUND);
            if (colorCurrentSearchMatchBackground == null)
                colorCurrentSearchMatchBackground = getSelectionBackgroundColor();
        }
        return colorCurrentSearchMatchBackground;
    }

    // Bracket colors by depth, for a light background and a dark: hues far
    // enough apart that neighbouring depths read as different.
    private static final int[][] RAINBOW_LIGHT = {
        { 0x70, 0x70, 0x70 },
        { 0x22, 0x88, 0xcc },
        { 0x99, 0x66, 0xcc },
        { 0x00, 0x88, 0x55 },
        { 0xcc, 0x66, 0x00 },
        { 0x00, 0x66, 0x99 },
        { 0xaa, 0x44, 0x99 },
        { 0x66, 0x88, 0x00 },
        { 0x88, 0x55, 0x33 }, };
    private static final int[][] RAINBOW_DARK = {
        { 0xbb, 0xbb, 0xbb },
        { 0x77, 0xbb, 0xff },
        { 0xcc, 0x99, 0xff },
        { 0x66, 0xdd, 0x99 },
        { 0xff, 0xaa, 0x55 },
        { 0x55, 0xcc, 0xdd },
        { 0xff, 0x88, 0xcc },
        { 0xbb, 0xdd, 0x55 },
        { 0xdd, 0xaa, 0x88 }, };

    private Color[] rainbowColors;
    private Color unmatchedDelimiterColor;

    /**
     * The color of a bracket at a depth, from 1 outermost, for
     * rainbowDelimiters: color.rainbowDelimiter1, 2 and on as far as a theme
     * sets them, round again after the last. Without them, a palette made for
     * the background. Depth 0 is a closing bracket nothing opened, in
     * color.unmatchedDelimiter.
     */
    public Color getRainbowColor(int depth) {
        if (rainbowColors == null) {
            final Preferences prefs = Editor.preferences();
            java.util.ArrayList<Color> colors = new java.util.ArrayList<>();
            Color c;
            while ((c = prefs.getColorProperty("color.rainbowDelimiter" + (colors.size() + 1))) != null)
                colors.add(c);
            if (colors.isEmpty()) {
                final boolean dark = DefaultTheme.isDark(getBackgroundColor());
                for (int[] rgb : dark ? RAINBOW_DARK : RAINBOW_LIGHT)
                    colors.add(new Color(rgb[0], rgb[1], rgb[2]));
            }
            rainbowColors = colors.toArray(new Color[colors.size()]);
            unmatchedDelimiterColor = prefs.getColorProperty("color.unmatchedDelimiter");
            if (unmatchedDelimiterColor == null)
                unmatchedDelimiterColor = new Color(0xdd, 0x22, 0x22);
        }
        if (depth <= 0)
            return unmatchedDelimiterColor;
        return rainbowColors[(depth - 1) % rainbowColors.length];
    }

    public Color getColor(int format) {
        FormatTableEntry entry = getFormatTable().lookup(format);
        if (entry != null)
            return entry.getColor();
        return DefaultTheme.getColor("text");
    }

    /**
     * The background a run of this format is drawn on, or null for none:
     * the line's own background shows through. For a format that marks a
     * cell rather than a color of text -- an error cell's light red.
     */
    public Color getBackground(int format) {
        return null;
    }

    /** The format's TextStyle: bold, italic, underline, strikethrough. */
    public int getStyle(int format) {
        FormatTableEntry entry = getFormatTable().lookup(format);
        if (entry != null)
            return entry.getStyle();
        return TextStyle.PLAIN;
    }

    /*
    protected FormatTableEntry getFormatTableEntry(int format)
    {
        return getFormatTable().lookup(format);
    }
    */

    /**
     * A color to show a swatch of in the gutter beside line, as for a line
     * that defines one, or null.
     */
    public Color getGutterColor(Line line) {
        return null;
    }

    private Color hoverLinkColor;

    /**
     * The color of a link under a Ctrl-hovered mouse: link, as this mode's
     * format table resolves it.
     */
    public Color getHoverLinkColor() {
        if (hoverLinkColor == null)
            hoverLinkColor = getFormatTable().resolveColor("link", true);
        return hoverLinkColor;
    }

    /**
     * The background of a whole line, from the gutter to the right edge, as
     * a code block's is shaded; or null for the display's own.
     */
    public Color getLineBackground(Line line) {
        return null;
    }

    /** The background of line's gutter, as a diff's changed rows shade it; or null for the display's own. */
    public Color getGutterBackground(Line line) {
        return null;
    }

    /**
     * Spans of line to fill behind its text, offsets in pairs, as a diff's
     * words that differ in a changed line; or null.
     */
    public int[] getSpans(Line line) {
        return null;
    }

    /**
     * A rule across line's top, or its bottom with bottom, as where a
     * comparison's other side has lines this one lacks; or null for none.
     */
    public Color getLineRule(Line line, boolean bottom) {
        return null;
    }

    /** A rule across the middle of line's text, as a Markdown thematic break is drawn; or null for none. */
    public Color getMiddleRule(Line line) {
        return null;
    }

    /**
     * Whether the caret on caret hides line's rules, as it shows the markup
     * they are drawn for; false unless overridden.
     */
    public boolean caretHidesRules(Line line, Line caret) {
        return false;
    }

    /** Whether getLineRule's rules cross the gutter too, as a comparison's do; across the text alone unless overridden. */
    public boolean isLineRuleThroughGutter() {
        return false;
    }

    /** The color getSpans's spans are filled with. */
    public Color getSpanColor(Line line) {
        return null;
    }

    /**
     * Whether a run of format ends where its last column would with every
     * character as wide as a plain one, as the gap before a column lined up
     * at the right does when text before it is in a {@link TextStyle#SMALL}
     * font.
     */
    public boolean endsOnColumn(int format) {
        return false;
    }

    /**
     * The background behind the text of a format, as inline code's is
     * shaded; or null for none.
     */
    public Color getRunBackground(int format) {
        return null;
    }

    /**
     * A shade of the background that sets text apart without fighting it,
     * as code's: the color thing has from the theme or you, if it has one,
     * as the format table resolves it. On a light background, half as far
     * from it as the current line's highlight, so as not to be mistaken for
     * it, and a little cool, as GitHub's code is, where the highlight is
     * usually gray. On a dark one, the background with a little of the text
     * mixed in.
     */
    protected Color getShade(String thing) {
        final Color color = getFormatTable().resolveColor(thing, false);
        if (color != null)
            return color;
        return subtleShade();
    }

    // A shade of the background that sets text apart without fighting it:
    // on a light background, half as far from it as the current line's
    // highlight, so as not to be mistaken for it, and a little cool, as
    // GitHub's code is, where the highlight is usually gray. On a dark
    // one, the background with a little of the text mixed in.
    private Color subtleShade() {
        final Color bg = getBackgroundColor();
        if (DefaultTheme.isDark(bg)) {
            return DefaultTheme.blend(bg, getColor(0), 0.12);
        }
        // How much darker the current line is, halved; at least enough to
        // see where a theme's current line is not darker at all.
        final Color line = getCurrentLineBackgroundColor();
        final double step = Math.max(
            6,
            ((bg.getRed() - line.getRed()) + (bg.getGreen() - line.getGreen()) + (bg.getBlue() - line.getBlue()))
                    / 6.0);
        // Darker in red than in blue: cool.
        return new Color(darker(bg.getRed(), step),
                darker(bg.getGreen(), step * 0.78),
                darker(bg.getBlue(), step * 0.55));
    }

    /**
     * The background behind a raw control character's picture: a subtle
     * shade that works in light and dark themes. A formatter may override
     * to return null for none.
     */
    public Color getControlBackground() {
        return subtleShade();
    }

    private static int darker(int value, double by) {
        return Math.max(0, (int) Math.round(value - by));
    }

    /**
     * Whether this formatter marks markup to hide (LineSegment.isHidden),
     * so that the display shows it only around the caret. A formatter that
     * can hide markup says so, as conceals lets it.
     */
    public boolean hidesMarkup() {
        return false;
    }

    /**
     * Whether the conceal property, a list such as "markup,headings", names
     * kind: what markup of its own a formatter may hide. "none", or nothing,
     * hides none.
     */
    protected final boolean conceals(String kind) {
        if (concealed == null) {
            final java.util.Set<String> set = new java.util.HashSet<>();
            final String value = buffer.getStringProperty(Property.CONCEAL);
            if (value != null)
                for (String name : value.split("[\\s,]+"))
                    set.add(name.toLowerCase(java.util.Locale.ROOT));
            concealed = set;
        }
        return concealed.contains(kind.toLowerCase(java.util.Locale.ROOT));
    }

    // The conceal property's kinds, until a reset: it is asked of every line
    // painted.
    private java.util.Set<String> concealed;

    /**
     * Adds a segment the display hides unless the caret is in item, a
     * number of the line's own from 1, or LineSegment.BLOCK.
     */
    protected final void addSegment(String text, int begin, int end, int format, boolean hidden, int item) {
        final int[] severities = todoSeverityFormats(format);
        if (severities != null) {
            final List<TodoKeywords.Hit> hits = TodoKeywords.scan(text, begin, end, todoKeywords());
            if (hits != null) {
                int at = begin;
                for (TodoKeywords.Hit hit : hits) {
                    final int severity = severities[hit.severity];
                    if (severity < 0 || hit.begin < at)
                        continue;
                    if (hit.begin > at)
                        addRawSegment(text, at, hit.begin, format, hidden, item);
                    addRawSegment(text, hit.begin, hit.end, severity, hidden, item);
                    at = hit.end;
                }
                if (at < end)
                    addRawSegment(text, at, end, format, hidden, item);
                return;
            }
        }
        addRawSegment(text, begin, end, format, hidden, item);
    }

    private void addRawSegment(String text, int begin, int end, int format, boolean hidden, int item) {
        final LineSegment segment = new LineSegment(text, begin, end, format);
        segment.setHidden(hidden);
        segment.setItem(item);
        segmentList.addSegment(segment);
    }

    // The severity formats to split a comment segment into, or null if
    // format is not a comment format. A comment format always gets them:
    // the table registers the shared severity styles on first ask.
    private int[] todoSeverityFormats(int format) {
        final FormatTable table = getFormatTable();
        return table != null && table.isCommentFormat(format) ? table.todoSeverityFormats() : null;
    }

    private String todoKeywords() {
        return buffer != null
                ? buffer.getStringProperty(Property.TODO_KEYWORDS)
                : (String) Property.TODO_KEYWORDS.getDefaultValue();
    }

    /**
     * The first and last lines of the block line is part of whose hidden
     * markup shows together, as a fence's opening and closing lines do with
     * the caret anywhere in it; or null.
     */
    public Line[] getHiddenBlock(Line line) {
        return null;
    }

    public boolean getUnderline(int format) {
        return (getStyle(format) & TextStyle.UNDERLINE) != 0;
    }

    public void reset() {
        colorCaret = null;
        colorBackground = null;
        colorCurrentLineBackground = null;
        colorSelectionBackground = null;
        colorMatchingBracketBackground = null;
        colorSearchMatchBackground = null;
        colorCurrentSearchMatchBackground = null;
        colorWordHighlightBackground = null;
        rainbowColors = null;
        unmatchedDelimiterColor = null;
        hoverLinkColor = null;
        concealed = null;
        formatTable = null;
    }

    protected final void addSegment(String text, int begin, int end, int format) {
        addSegment(text, begin, end, format, false, 0);
    }

    /**
     * Appends text from begin to end in format base, but its escape
     * spans, which lie within it, in format escape or error.
     */
    protected final void addEscapedSegment(
            String text,
            int begin,
            int end,
            List<Escapes.Span> spans,
            int base,
            int escape,
            int error) {
        final LineSegment segment = new LineSegment(text, begin, end, base);
        for (LineSegment piece : splitSegment(text, segment, spans, escape, error))
            segmentList.addSegment(piece);
    }

    // The base text between spans, then each escape and error span.
    // Metadata is copied to every piece; offsets are absolute, so the
    // line's total width is unchanged.
    private LineSegment[] splitSegment(
            String fullText,
            LineSegment segment,
            List<Escapes.Span> spans,
            int escape,
            int error) {
        final int base = segment.getBegin();
        final int limit = segment.getEnd();
        final int format = segment.getFormat();
        final boolean hidden = segment.isHidden();
        final int item = segment.getItem();
        final java.util.ArrayList<LineSegment> pieces = new java.util.ArrayList<>();
        int at = base;
        for (Escapes.Span span : spans) {
            if (span.begin > at)
                pieces.add(piece(fullText, at, span.begin, format, hidden, item));
            pieces.add(piece(fullText, span.begin, span.end, span.error ? error : escape, hidden, item));
            at = span.end;
        }
        if (at < limit)
            pieces.add(piece(fullText, at, limit, format, hidden, item));
        return pieces.toArray(new LineSegment[pieces.size()]);
    }

    private static LineSegment piece(String text, int begin, int end, int format, boolean hidden, int item) {
        final LineSegment piece = new LineSegment(text, begin, end, format);
        piece.setHidden(hidden);
        piece.setItem(item);
        return piece;
    }

    protected final void addSegment(String text, int begin, int format) {
        addSegment(text, begin, text.length(), format, false, 0);
    }

    protected final void addSegment(String text, int format) {
        addSegment(text, 0, text.length(), format, false, 0);
    }

    protected final LineSegment getLastSegment() {
        return segmentList.getLastSegment();
    }

    protected final void clearSegmentList() {
        segmentList.clear();
    }

    protected final String getDetabbedText(Line line) {
        return Utilities.detab(line.getText(), buffer.getTabWidth());
    }
}
