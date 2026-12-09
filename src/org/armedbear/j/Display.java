/*
 * Display.java
 *
 * Copyright (C) 1998-2005 Peter Graves
 * Copyright (C) 2009-2026 Kevin Krouse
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

import static org.armedbear.j.Constants.*;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;
import java.awt.event.MouseEvent;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.ToolTipManager;
import org.armedbear.j.mode.binary.BinaryFormatter;
import org.armedbear.j.mode.binary.BinaryMode;
import org.armedbear.j.mode.image.ImageBuffer;
import org.armedbear.j.mode.image.ImageLine;
import org.armedbear.j.util.Utilities;

public final class Display extends JComponent implements ActionListener, FocusListener {
    private static final int MAX_LINE_NUMBER_CHARS = 6;

    private static final Preferences preferences = Editor.preferences();

    private static Font plainFont;
    private static Font boldFont;
    private static Font italicFont;
    private static Font boldItalicFont;
    // TextStyle.SMALL's: each of those, smaller.
    private static final Font[] smallFonts = new Font[4];
    private static final float SMALL_SCALE = 0.85f;
    // How far above the line's baseline small text's is, to center it, and
    // its strikethrough above its own.
    private static int smallRise;
    private static int smallStrikethroughRise;
    private static final double WHITESPACE_MARK_SHADE = 0.35;

    private static int charHeight;
    private static int charDescent;
    private static int charAscent;
    private static int charLeading;
    private static int charWidth;
    private static int spaceWidth; // Width of a space character.
    private static int strikethroughRise; // Above the baseline.
    private static int minCharWidth;

    private static boolean antialias;
    private static Object desktopAntialiasingHint;
    private static boolean underlineBold;
    private static boolean emulateBold;
    private static boolean ligatures;

    private static int changeMarkWidth;

    private static Font gutterFont;
    private static int gutterCharWidth;

    private final HashMap<Line, Line> changedLines = new HashMap<>();

    private final Editor editor;

    private Line topLine;
    private int pixelsAboveTopLine;

    // The offset of the first visible column of the display.
    int shift = 0;

    // The column containing the caret, relative to the first visible column
    // of the display. The absolute column number will be different if we're
    // horizontally scrolled (absolute column number = caretCol + shift).
    private int caretCol;

    private char[] textArray;
    private int[] formatArray;

    private int updateFlag;

    // The buffer's whitespace marks, cached per paint by initializePaint:
    // null draws none. whitespaceGlyphs is the glyph per kind, font
    // fallback applied once per paint rather than per mark.
    private WhitespaceStyle whitespaceStyle;
    private Color whitespaceMarkColor;
    private char[] whitespaceGlyphs;

    // These are set in initializePaint().
    private boolean showChangeMarks;
    private boolean enableChangeMarks;
    private boolean showLineNumbers;
    private int gutterWidth;
    // The buffer's column before the text, at the gutter's right; null for none.
    private List<GutterColumn> gutterColumns = List.of();
    private Color changeColor;
    private Color savedChangeColor;
    // The version control's signs, and their colors by kind.
    private Signs signs;
    private final Color[] signColors = new Color[Signs.Kind.values().length];
    private Color lineNumberColor;
    private int verticalRuleX;
    private Color verticalRuleColor;
    private Color gutterBorderColor;
    private boolean highlightMatchingBracket;
    private boolean rainbowDelimiters;
    // The delimiter at the caret and the one it pairs with, highlighted.
    private PairMatcher.Delimiter posBracket;
    private PairMatcher.Delimiter posMatch;
    // The caret's line and the byte index on it, for the cross-section highlight
    private Line binaryCaretLine;
    private int binaryByteIndex = -1;

    private Timer timer;
    private boolean caretVisible = true;

    public Display(Editor editor) {
        this.editor = editor;
        if (plainFont == null)
            initializeStaticValues();
        initialize();
        setFocusTraversalKeysEnabled(false);
        setToolTipText("");
    }

    /** The text's font, for something shown as if it were text. */
    public static Font getPlainFont() {
        if (plainFont == null)
            initializeStaticValues();
        return plainFont;
    }

    public static void initializeStaticValues() {
        // Preferences may have been reloaded, and uiScale is one of them.
        UIScale.reset();

        final String fontName = preferences.getStringProperty(Property.FONT_NAME);
        final int fontSize = UIScale.scaledProperty(preferences, Property.FONT_SIZE);

        plainFont = new Font(fontName, Font.PLAIN, fontSize);
        boldFont = new Font(fontName, Font.BOLD, fontSize);
        controlGlyphs.clear();
        if (preferences.getBooleanProperty(Property.ENABLE_ITALICS)) {
            italicFont = new Font(fontName, Font.ITALIC, fontSize);
            boldItalicFont = new Font(fontName, Font.BOLD | Font.ITALIC, fontSize);
        } else {
            italicFont = plainFont;
            boldItalicFont = boldFont;
        }

        smallFonts[TextStyle.PLAIN] = plainFont.deriveFont(fontSize * SMALL_SCALE);
        smallFonts[TextStyle.BOLD] = boldFont.deriveFont(fontSize * SMALL_SCALE);
        smallFonts[TextStyle.ITALIC] = italicFont.deriveFont(fontSize * SMALL_SCALE);
        smallFonts[TextStyle.BOLD | TextStyle.ITALIC] = boldItalicFont.deriveFont(fontSize * SMALL_SCALE);

        FontMetrics fm = Utilities.getFontMetrics(plainFont);

        final int plainAscent = fm.getAscent();
        final int plainDescent = fm.getDescent();
        final int plainLeading = fm.getLeading();

        charWidth = fm.charWidth('a');
        strikethroughRise = Math
                .max(1, Math.round(-plainFont.getLineMetrics("x", fm.getFontRenderContext()).getStrikethroughOffset()));
        spaceWidth = fm.charWidth(' ');
        minCharWidth = getMinCharWidth(fm);

        fm = Utilities.getFontMetrics(boldFont);

        final int boldAscent = fm.getAscent();
        final int boldDescent = fm.getDescent();
        final int boldLeading = fm.getLeading();

        charAscent = plainAscent;
        if (boldAscent > charAscent)
            charAscent = boldAscent;

        charDescent = plainDescent;
        if (boldDescent > charDescent)
            charDescent = boldDescent;

        // Use no more than 1 pixel of leading.
        charLeading = (plainLeading > 0 || boldLeading > 0) ? 1 : 0;

        // Apply user-specified adjustments.
        final int adjustAscent = preferences.getIntegerProperty(Property.ADJUST_ASCENT);
        final int adjustDescent = preferences.getIntegerProperty(Property.ADJUST_DESCENT);
        final int adjustLeading = preferences.getIntegerProperty(Property.ADJUST_LEADING);

        if (charAscent + adjustAscent >= 0)
            charAscent += adjustAscent;
        if (charDescent + adjustDescent >= 0)
            charDescent += adjustDescent;
        if (charLeading + adjustLeading >= 0)
            charLeading += adjustLeading;

        charHeight = charAscent + charDescent + charLeading;

        // Small text centered between the line's ascent and descent, as adjusted.
        final FontMetrics sfm = Utilities.getFontMetrics(smallFonts[TextStyle.PLAIN]);
        smallRise = Math.max(0, Math.round((charAscent - charDescent - sfm.getAscent() + sfm.getDescent()) / 2f));
        smallStrikethroughRise = Math.max(
            1,
            Math.round(
                -smallFonts[TextStyle.PLAIN].getLineMetrics("x", sfm.getFontRenderContext()).getStrikethroughOffset()));

        antialias = preferences.getBooleanProperty(Property.ANTIALIAS);
        desktopAntialiasingHint = getDesktopAntialiasingHint();
        underlineBold = preferences.getBooleanProperty(Property.UNDERLINE_BOLD);
        emulateBold = preferences.getBooleanProperty(Property.EMULATE_BOLD);
        ligatures = resolveLigatures(preferences.getStringProperty(Property.LIGATURES), plainFont);

        String gutterFontName = preferences.getStringProperty(Property.GUTTER_FONT_NAME);
        if (gutterFontName == null)
            gutterFontName = fontName;
        int gutterFontSize = UIScale.scaledProperty(preferences, Property.GUTTER_FONT_SIZE);
        if (gutterFontSize == 0)
            gutterFontSize = fontSize;
        gutterFont = new Font(gutterFontName, Font.PLAIN, gutterFontSize);

        fm = Utilities.getFontMetrics(gutterFont);
        gutterCharWidth = fm.charWidth('0');

        changeMarkWidth = UIScale.scaledProperty(preferences, Property.CHANGE_MARK_WIDTH);
    }

    public synchronized void initialize() {
        // Explicitly set this to null here. We might be resetting the display.
        paintLineImage = null;

        // Allocate text and format arrays big enough to handle full screen
        // width for narrowest character in font, plus some slack (runs of
        // italics tend to get compressed). An extra 25% should be plenty.
        // Toolkit.getScreenSize() throws HeadlessException when there is no
        // display. Any plausible width will do here; these arrays are only a
        // scratch buffer for formatting one line.
        final int screenWidth =
                GraphicsEnvironment.isHeadless() ? 1920 : Toolkit.getDefaultToolkit().getScreenSize().width;
        int size = screenWidth * 5 / (minCharWidth * 4);
        textArray = new char[size];
        formatArray = new int[size];

        if (preferences.getBooleanProperty(Property.BLINK_CARET)) {
            if (timer == null) {
                timer = new Timer(500, this);
                addFocusListener(this);
            }
        } else {
            if (timer != null) {
                timer.stop();
                timer = null;
                removeFocusListener(this);
                setCaretVisible(true);
            }
        }
    }

    private static final int getMinCharWidth(FontMetrics fm) {
        int minWidth = Integer.MAX_VALUE;
        int[] widths = fm.getWidths();
        int limit = widths.length > 0x7e ? 0x7e : widths.length;
        for (int i = limit; i >= 32; i--)
            if (widths[i] != 0 && widths[i] < minWidth)
                minWidth = widths[i];
        return minWidth;
    }

    /**
     * Digraphs that programming fonts ligate. Any one of them is enough to
     * conclude the font has contextual substitutions worth shaping for.
     */
    private static final String[] LIGATURE_PROBES = { "->", "=>", "==", "!=", "<=", ">=", "..." };

    /**
     * Whether to shape text with {@link Font#layoutGlyphVector}.
     *
     * <p>"true" and "false" say so outright. "auto", the default, probes the
     * font, so that the cost of shaping is paid only by a font that has
     * something to show for it.
     */
    private static boolean resolveLigatures(String pref, Font font) {
        boolean enabled;
        String reason;
        if (pref == null || pref.equalsIgnoreCase("auto")) {
            enabled = fontHasLigatures(font);
            reason = "auto";
        } else if (pref.equalsIgnoreCase("true") || pref.equalsIgnoreCase("yes") || pref.equalsIgnoreCase("on")) {
            enabled = true;
            reason = "ligatures = " + pref;
        } else if (pref.equalsIgnoreCase("false") || pref.equalsIgnoreCase("no") || pref.equalsIgnoreCase("off")) {
            enabled = false;
            reason = "ligatures = " + pref;
        } else {
            Log.warn("unrecognized value for ligatures: \"" + pref + "\" (expected auto, true or false)");
            enabled = fontHasLigatures(font);
            reason = "auto";
        }
        Log.debug("ligatures " + (enabled ? "enabled" : "disabled") + " for " + font.getFamily() + " (" + reason + ")");
        return enabled;
    }

    /**
     * True if the font applies contextual substitutions to any of
     * {@link #LIGATURE_PROBES} -- that is, if shaping a digraph yields
     * something other than its characters shaped one at a time.
     *
     * <p>Programming fonts (CaskaydiaCove, Fira Code, JetBrains Mono, Cascadia
     * Code) do; Monospaced, Courier and the plain monospaced faces do not.
     */
    static boolean fontHasLigatures(Font font) {
        // The same FontRenderContext the painting will use, so that detection
        // can never disagree with what gets drawn.
        FontRenderContext frc = Utilities.getFontMetrics(font).getFontRenderContext();
        for (String probe : LIGATURE_PROBES) {
            char[] chars = probe.toCharArray();
            GlyphVector shaped = font.layoutGlyphVector(frc, chars, 0, chars.length, Font.LAYOUT_LEFT_TO_RIGHT);
            if (shaped.getNumGlyphs() != chars.length)
                return true;
            for (int i = 0; i < chars.length; i++) {
                GlyphVector alone = font.layoutGlyphVector(frc, chars, i, i + 1, Font.LAYOUT_LEFT_TO_RIGHT);
                if (alone.getNumGlyphs() != 1 || alone.getGlyphCode(0) != shaped.getGlyphCode(i))
                    return true;
            }
        }
        return false;
    }

    public static final int getCharHeight() {
        return charHeight;
    }

    public static final int getCharWidth() {
        return charWidth;
    }

    public static final int getImageBorderHeight() {
        return 5;
    }

    public static final int getImageBorderWidth() {
        return 5;
    }

    public final Line getTopLine() {
        return topLine;
    }

    public final int getTopLineNumber() {
        return topLine.lineNumber();
    }

    public final void setTopLine(Line line) {
        final Line old = topLine;
        topLine = line;
        pixelsAboveTopLine = 0;
        topChanged(old);
    }

    // A gutter column paints the top row apart, as blame's entry: the old
    // top and the new painted again, where a scroll moved them unpainted.
    private void topChanged(Line old) {
        if (old == topLine || editor.getBuffer().getGutterColumns().isEmpty())
            return;
        if (old != null)
            lineChanged(old);
        if (topLine != null)
            lineChanged(topLine);
    }

    public final int getPixelsAboveTopLine() {
        return pixelsAboveTopLine;
    }

    public final void setPixelsAboveTopLine(int pixels) {
        pixelsAboveTopLine = pixels;
    }

    public final int getShift() {
        return shift;
    }

    public final void setShift(int n) {
        this.shift = n;
    }

    public final int getCaretCol() {
        return caretCol;
    }

    public final void setCaretCol(int n) {
        caretCol = n;
    }

    /**
     * About where the caret is, in this display's coordinates: the middle
     * of its cell, taking each character as wide as a space. For choosing
     * a window by position, not for painting.
     */
    public Point getCaretPoint() {
        final Line dotLine = editor.getDotLine();
        int y = 0;
        if (dotLine != null && topLine != null) {
            if (editor.getBuffer().needsRenumbering())
                editor.getBuffer().renumber();
            if (dotLine.lineNumber() >= topLine.lineNumber())
                y = Math.min(getY(dotLine), Math.max(0, getHeight() - 1));
        }
        return new Point(toScreenX(gutterWidth + Math.max(0, caretCol) * spaceWidth + spaceWidth / 2),
                y + charHeight / 2);
    }

    /** The top of line's text in this display, or -1 unless all of it is on screen. */
    public int getLineTop(Line line) {
        if (line == null || topLine == null)
            return -1;
        if (editor.getBuffer().needsRenumbering())
            editor.getBuffer().renumber();
        if (line.isHidden() || line.lineNumber() < topLine.lineNumber())
            return -1;
        final int y = getY(line);
        return y < 0 || y + charHeight > getHeight() ? -1 : y;
    }

    public int getAbsoluteCaretCol() {
        return caretCol + shift;
    }

    public void setAbsoluteCaretCol(int col) {
        caretCol = col - shift;
    }

    public final void repaintNow() {
        paintImmediately(0, 0, getWidth(), getHeight());
    }

    public synchronized void repaintChangedLines() {
        if (!Editor.displayReady())
            return;
        if ((updateFlag & REPAINT) == REPAINT) {
            repaint();
            return;
        }
        if (changedLines.isEmpty())
            return;
        if (overlaid()) {
            changedLines.clear();
            repaint();
            return;
        }
        if (gutterOnRight()) {
            repaintRows(changedLines::containsKey);
            changedLines.clear();
            return;
        }
        final Buffer buffer = editor.getBuffer();
        initializePaint();
        try {
            buffer.lockRead();
        }
        catch (InterruptedException e) {
            Log.error(e);
            return;
        }
        try {
            Graphics2D g2d = (Graphics2D) getGraphics();
            if (g2d != null) {
                Line line = topLine;
                int y = -pixelsAboveTopLine;
                final int limit = getHeight();
                while (line != null && y < limit) {
                    if (changedLines.containsKey(line))
                        paintLine(line, g2d, y);
                    y += rowHeight(line);
                    line = line.nextVisible();
                }
                if (y < limit) {
                    g2d.setColor(editor.getFormatter().getBackgroundColor());
                    final int height = limit - y;
                    g2d.fillRect(0, y, getWidth(), height);
                    if (showLineNumbers)
                        drawGutterBorder(g2d, y, height);
                    drawVerticalRule(g2d, y, height);
                }
                drawCaret(g2d);
            }
        }
        finally {
            buffer.unlockRead();
        }
        changedLines.clear();
    }

    // Set caret column to be where dot is.
    public void moveCaretToDotCol() {
        if (editor.getDot() == null)
            return;
        int absCol = editor.getDotCol();
        if (caretCol != absCol - shift) {
            caretCol = absCol - shift;
            lineChanged(editor.getDotLine());
        }
        // Crossing a REPLACE boundary shifts the height of every line
        // below it, so the whole window must repaint.
        if (syncRevealedReplace())
            setUpdateFlag(REPAINT);
        setUpdateFlag(REFRAME);
    }

    /**
     * Recomputes which REPLACE the caret is inside (revealed) and reports
     * whether it changed since last time. Callers repaint on a change,
     * because the lines below the old and new ranges shift height.
     */
    private boolean syncRevealedReplace() {
        final VirtualTextLayer layer = editor.getBuffer().virtualTextIfAny();
        final Position dot = editor.getDot();
        final Line dotLine = dot == null ? null : dot.getLine();
        final VirtualText now = layer != null && layer.hasReplace() && dotLine != null
                ? revealedUnlessPinned(layer.replaceFor(dotLine))
                : null;
        final boolean changed = now != revealedReplace;
        revealedReplace = now;
        return changed;
    }

    /** A pinned REPLACE never collapses, so the caret being inside it is
     * not a reveal: report null so caret movement in or out of a pinned
     * fence does not repaint. */
    private static VirtualText revealedUnlessPinned(VirtualText r) {
        return r != null && r.painter().isPinned() ? null : r;
    }

    // The top of line's text, under its rows of virtual text. Assumes line
    // is after topLine.
    private int getY(Line line) {
        return rowY(line) + aboveHeight(line);
    }

    // The top of line's row: its rows of virtual text over it, then it.
    // Assumes line is after topLine.
    private int rowY(Line line) {
        int y = -pixelsAboveTopLine;
        int limit = getHeight();
        for (Line l = topLine; y < limit && l != null && l != line; l = l.nextVisible())
            y += rowHeight(l);
        return y;
    }

    // Does NOT assume line is after topLine.
    int getAbsoluteY(Line line) {
        int y = 0;
        for (Line l = editor.getBuffer().firstVisibleLine(); l != null && l != line; l = l.nextVisible())
            y += rowHeight(l);
        return y;
    }

    /**
     * Rows of virtual text came or went: the top stays inside its line's
     * row, and the window is reframed and repainted.
     */
    void rowsChanged() {
        if (topLine != null && !topLine.isHidden())
            moveTop(0, false);
        // A REPLACE may have come or gone under the caret; resync so the
        // next caret move compares against the current state.
        syncRevealedReplace();
        setUpdateFlag(REFRAME | REPAINT);
        reframe();
    }

    /** line's height with its rows of virtual text. */
    int rowHeight(Line line) {
        final VirtualTextLayer layer = editor.getBuffer().virtualTextIfAny();
        if (layer == null)
            return line.getHeight();
        // A collapsed REPLACE: the anchor is the picture's height, the
        // absorbed lines none.
        final VirtualText r = collapsedReplace(line);
        if (r != null)
            return r.line() == line ? r.painter().getHeight() : 0;
        return line.getHeight() + (layer.rowsAbove(line) + layer.rowsBelow(line)) * charHeight;
    }

    /** The total height of the buffer as this editor sees it, with REPLACE
     * collapsed where the caret is outside. */
    int getTotalHeight() {
        final VirtualTextLayer layer = editor.getBuffer().virtualTextIfAny();
        if (layer == null || !layer.hasReplace())
            return editor.getBuffer().getDisplayHeight();
        int total = 0;
        for (Line l = editor.getBuffer().firstVisibleLine(); l != null; l = l.nextVisible())
            total += rowHeight(l);
        return total;
    }

    /**
     * The REPLACE collapsed over line (the caret is outside its range), or
     * null if line has none or is revealed. Shared by the height and paint
     * paths so they agree on what a collapsed line looks like.
     */
    private VirtualText collapsedReplace(Line line) {
        final VirtualTextLayer layer = editor.getBuffer().virtualTextIfAny();
        if (layer == null || !layer.hasReplace())
            return null;
        final VirtualText r = layer.replaceFor(line);
        if (r == null)
            return null;
        // Pinned to its source: the lines always draw their own text, so
        // the picture never collapses over them.
        if (r.painter().isPinned())
            return null;
        final Position dot = editor.getDot();
        final Line dotLine = dot == null ? null : dot.getLine();
        return dotLine != null && r.covers(dotLine) ? null : r;
    }

    // The rows of virtual text over line. A collapsed REPLACE draws its
    // picture at the row top and skips its rows, so it has none above.
    private int aboveHeight(Line line) {
        if (collapsedReplace(line) != null)
            return 0;
        final VirtualTextLayer layer = editor.getBuffer().virtualTextIfAny();
        return layer == null ? 0 : layer.rowsAbove(line) * charHeight;
    }

    private void initializePaint() {
        final Buffer buffer = editor.getBuffer();
        final Mode mode = editor.getMode();
        showChangeMarks = buffer.getBooleanProperty(Property.SHOW_CHANGE_MARKS);
        enableChangeMarks = showChangeMarks && !buffer.isNewFile();
        if (showChangeMarks) {
            changeColor = mode.getColorProperty(Property.COLOR_CHANGE);
            if (changeColor == null)
                changeColor = DefaultTheme.getColor("change");
            savedChangeColor = mode.getColorProperty(Property.COLOR_SAVED_CHANGE);
            if (savedChangeColor == null)
                savedChangeColor = DefaultTheme.getColor("savedChange");
        }
        signs = enableChangeMarks ? buffer.getSigns() : null;
        if (signs != null)
            for (Signs.Kind kind : Signs.Kind.values())
                signColors[kind.ordinal()] = Signs.color(kind, editor.getFormatter().getBackgroundColor());
        // The global switch first, so a buffer's style is not even
        // parsed while marks are off.
        if (preferences.getBooleanProperty(Property.SHOW_WHITESPACE)) {
            whitespaceStyle = WhitespaceStyle.forBuffer(buffer);
            if (whitespaceStyle != null) {
                if (whitespaceGlyphs == null)
                    whitespaceGlyphs = new char[6];
                for (int kind = WhitespaceStyle.TAB; kind <= WhitespaceStyle.TRAIL; kind++) {
                    char g = whitespaceStyle.glyphFor(kind);
                    if (g != 0 && !plainFont.canDisplay(g)) {
                        g = whitespaceStyle.fallbackFor(kind);
                        if (!plainFont.canDisplay(g))
                            g = 0;
                    }
                    whitespaceGlyphs[kind] = g;
                }
                // explicit color.whitespaceMark or the background blended using WHITESPACE_MARK_SHADE
                whitespaceMarkColor = editor.getFormatter().getFormatTable().resolveColor("whitespaceMark", false);
                if (whitespaceMarkColor == null)
                    whitespaceMarkColor =
                            DefaultTheme.blend(editor.getFormatter().getBackgroundColor(),
                                    editor.getFormatter().getColor(0), WHITESPACE_MARK_SHADE);
            }
        } else {
            whitespaceStyle = null;
        }
        showLineNumbers = buffer.getBooleanProperty(Property.SHOW_LINE_NUMBERS);
        foldMarkers = buffer.getStringProperty(Property.FOLD_MARKERS);
        gutterColumns = buffer.getGutterColumns();
        final int gutterWas = gutterWidth;
        gutterWidth = getGutterWidth(showChangeMarks, showLineNumbers) + width(gutterColumns);
        // The text's room changed, as when a buffer's column widened: laid
        // out again as after a resize, once this paint is done.
        if (gutterWidth != gutterWas && gutterWas != 0)
            SwingUtilities.invokeLater(() -> {
                if (editor.getBuffer() == buffer)
                    buffer.windowResized(editor);
            });
        // The fold marker is in it whether or not the numbers are shown.
        lineNumberColor = mode.getColorProperty(Property.COLOR_LINE_NUMBER);
        if (lineNumberColor == null)
            lineNumberColor = DefaultTheme.getColor("lineNumber");
        if (showLineNumbers) {
            gutterBorderColor = mode.getColorProperty(Property.COLOR_GUTTER_BORDER);
            if (gutterBorderColor == null)
                gutterBorderColor = DefaultTheme.getColor("gutterBorder");
        }
        int col = buffer.getIntegerProperty(Property.VERTICAL_RULE);
        if (col != 0) {
            verticalRuleX = gutterWidth + (col - shift) * charWidth - 1;
            verticalRuleColor = mode.getColorProperty(Property.COLOR_VERTICAL_RULE);
            if (verticalRuleColor == null)
                verticalRuleColor = DefaultTheme.getColor("verticalRule");
        } else
            verticalRuleX = 0;
        // highlightBrackets is its older name.
        highlightMatchingBracket = buffer.getBooleanProperty(Property.HIGHLIGHT_BRACKETS)
                || buffer.getBooleanProperty(Property.HIGHLIGHT_MATCHING_BRACKET);
        rainbowDelimiters = buffer.getBooleanProperty(Property.RAINBOW_DELIMITERS);

        if (highlightMatchingBracket) {
            final PairMatcher.Delimiter oldPosBracket = posBracket;
            final PairMatcher.Delimiter oldPosMatch = posMatch;
            final PairMatcher.Pair pair = editor.getDot() != null ? pairAtCaret() : null;
            posBracket = pair != null ? pair.at() : null;
            posMatch = pair != null ? pair.match() : null;
            // Either end may be off the caret's line: a tag's name is on the
            // line its '<' is, whichever attribute line the caret is on.
            repaintIfMoved(oldPosBracket, posBracket);
            repaintIfMoved(oldPosMatch, posMatch);
        } else {
            posBracket = null;
            posMatch = flashMatch != null ? new PairMatcher.Delimiter(flashMatch, 1) : null;
        }

        // update the line and index for the binary cross-section highlight
        final Line caretLine = getCurrentLine();
        final Line oldBinaryLine = binaryCaretLine;
        final int oldBinaryIndex = binaryByteIndex;
        if (mode instanceof BinaryMode && caretLine != null) {
            binaryCaretLine = caretLine;
            binaryByteIndex = binaryByteAt(caretCol);
        } else {
            binaryCaretLine = null;
            binaryByteIndex = -1;
        }
        if (binaryCaretLine != oldBinaryLine || binaryByteIndex != oldBinaryIndex) {
            if (oldBinaryLine != null)
                lineChanged(oldBinaryLine);
            if (binaryCaretLine != null)
                lineChanged(binaryCaretLine);
        }

        updateFoldExtents();
        updateHoverRun();
        updatePictureControls();
    }

    // The byte index the caret column falls on, or -1. In the hex column a
    // byte occupies two digit columns then a space; the caret is on the
    // byte when it is on either digit, not the space. In the ASCII column
    // each byte is one column.
    private static int binaryByteAt(int col) {
        if (col >= BinaryFormatter.HEX_START && col < BinaryFormatter.HEX_END) {
            final int r = (col - BinaryFormatter.HEX_START) % 3;
            return r == 2 ? -1 : (col - BinaryFormatter.HEX_START) / 3;
        }
        if (col >= BinaryFormatter.ASCII_START && col < BinaryFormatter.ASCII_START + 16)
            return col - BinaryFormatter.ASCII_START;
        return -1;
    }

    private void repaintIfMoved(PairMatcher.Delimiter old, PairMatcher.Delimiter now) {
        if (old != null
                && now != null
                && old.pos().getLine() == now.pos().getLine()
                && old.pos().getOffset() == now.pos().getOffset()
                && old.length() == now.length())
            return;
        if (old == null && now == null)
            return;
        if (old != null)
            lineChanged(old.pos().getLine());
        if (now != null)
            lineChanged(now.pos().getLine());
    }

    /**
     * The pair whose delimiter the caret is on. A block caret is on the
     * character, as vim's is; a bar caret is between two, and takes an
     * opening bracket after it or a closing bracket or quote before it.
     */
    private PairMatcher.Pair pairAtCaret() {
        final PairMatcher matcher = editor.getMode().getPairMatcher();
        final boolean bar = caretShape() == InputHandler.CaretShape.BAR;
        final Position dot = editor.getDotCopy();
        PairMatcher.Pair pair = matcher.pairAt(editor, dot, 200);
        if (pair != null && bar && "})]".indexOf(dot.getChar()) >= 0)
            pair = null;
        if (pair == null && bar && dot.getOffset() > 0) {
            final int end = editor.getBuffer().getCol(dot.getLine(), dot.getLine().length());
            if (shift + caretCol <= end) {
                final Position before = dot.copy();
                before.skip(-1);
                final char c = before.getChar();
                pair = matcher.pairAt(editor, before, 200);
                if (pair != null) {
                    if ("{([".indexOf(c) >= 0)
                        pair = null;
                    else if ((c == '"' || c == '\'' || c == '`') && !pair.match().pos().isBefore(before))
                        pair = null;
                }
            }
        }
        return pair;
    }

    // The bracket closeParen highlights for a moment when matching brackets
    // are not highlighted anyway.
    private Position flashMatch;

    /*package*/ void flashMatch(Position pos) {
        if (flashMatch != null)
            lineChanged(flashMatch.getLine());
        flashMatch = pos;
        if (!highlightMatchingBracket)
            posMatch = pos != null ? new PairMatcher.Delimiter(pos, 1) : null;
        if (pos != null)
            lineChanged(pos.getLine());
        repaintChangedLines();
    }

    private record RegionFlash(Buffer buffer, long revision, int firstLine, int firstOffset,
            int lastLine, int lastOffset) {}

    private RegionFlash regionFlash;
    private Timer regionFlashTimer;
    private int[] regionFlashSpan;

    /** On the EDT, briefly color the half-open range in this view without selecting it. */
    public void flashRegion(Position begin, Position end) {
        Buffer buffer = editor.getBuffer();
        if (buffer.needsRenumbering())
            buffer.renumber();
        regionFlash = new RegionFlash(buffer, buffer.getTextRevision(), begin.getLine().lineNumber(),
                begin.getOffset(), end.getLine().lineNumber(), end.getOffset());
        if (regionFlashTimer == null) {
            regionFlashSpan = new int[2];
            regionFlashTimer = new Timer(300, event -> {
                regionFlash = null;
                editor.repaintDisplay();
            });
            regionFlashTimer.setRepeats(false);
        }
        regionFlashTimer.restart();
        editor.repaintDisplay();
    }

    /** The delimiter highlightMatchingBracket highlights, or null. */
    Position getMatchingBracketPosition() {
        return posMatch != null ? posMatch.pos() : null;
    }

    /** The caret's own delimiter, which highlightMatchingBracket highlights too, or null. */
    Position getBracketPosition() {
        return posBracket != null ? posBracket.pos() : null;
    }

    private void drawVerticalRule(Graphics g, int y, int height) {
        if (verticalRuleX > gutterWidth) {
            g.setColor(verticalRuleColor);
            g.drawLine(verticalRuleX, y, verticalRuleX, y + height);
        }
    }

    private Position dragCaretPos;

    public void setDragCaretPos(Position pos) {
        if (dragCaretPos != null)
            lineChanged(dragCaretPos.getLine());
        dragCaretPos = pos;
        if (pos != null)
            lineChanged(pos.getLine());
    }

    private int dragCaretCol;

    public void setDragCaretCol(int col) {
        dragCaretCol = col;
    }

    // Called only from synchronized methods.
    private void drawDragCaret() {
        if (dragCaretPos == null)
            return;
        if (topLine == null)
            return;
        final Line line = dragCaretPos.getLine();
        if (line.lineNumber() < topLine.lineNumber())
            return;
        final int absCol;
        if (editor.getBuffer().getBooleanProperty(Property.RESTRICT_CARET))
            absCol = editor.getBuffer().getCol(dragCaretPos);
        else
            absCol = dragCaretCol; // We can go beyond the end of the line.
        if (absCol < shift)
            return;
        final int col = absCol - shift;
        formatLine(line, shift, col);
        Graphics2D g2d = (Graphics2D) getGraphics();
        // Its own graphics, so where it shows.
        final int x = toScreenX(gutterWidth + measureLine(g2d, textArray, col, formatArray));
        final int y = getY(line);
        g2d.setColor(editor.getFormatter().getCaretColor());
        g2d.fillRect(x, y, 1, charAscent + charDescent);
    }

    /**
     * The line the caret was last drawn on.
     *
     * A block caret fills a character cell, so leaving it behind is plainly
     * visible in a way a two pixel bar was not. j repaints by line and expects
     * whoever moved the caret to mark the line it left, which every caller
     * would now have to remember to do. Tracking it here instead makes the
     * caret clean up after itself wherever it is moved from.
     */
    private Line caretLine;

    // The REPLACE the caret is inside (revealed), as of the last sync, so
    // a crossing can trigger a full repaint. Resynced on caret moves and
    // whenever REPLACE decorations come or go.
    private VirtualText revealedReplace;

    // Called only from synchronized methods.
    private void drawCaret(Graphics2D g2d) {
        if (dragCaretPos != null) {
            drawDragCaret();
            return;
        }

        if (!caretVisible)
            return;
        if (topLine == null)
            return;
        if (editor != Editor.currentEditor())
            return;
        if (editor.getDot() == null)
            return;
        final InputHandler.CaretShape caretShape = caretShape();
        // A thin caret between two characters disappears into a selection, so
        // it is not drawn over one. A block caret is the cursor itself and has
        // to stay visible: visual mode is the selection plus where you are in
        // it.
        if (caretShape == InputHandler.CaretShape.BAR
                && editor.getMark() != null
                && !editor.getMark().equals(editor.getDot()))
            return;
        if (caretCol < 0)
            return;
        // An editor with no frame is always focused: there is no window to
        // lose focus to. This is also what lets a test paint one and look at
        // the pixels.
        final Frame frame = editor.getFrame();
        if (frame != null && (!frame.isActive() || frame.getFocusedComponent() != this))
            return;
        final Line dotLine = editor.getDotLine();
        if (dotLine instanceof ImageLine)
            return;
        if (editor.getBuffer().needsRenumbering())
            editor.getBuffer().renumber();
        if (dotLine.lineNumber() < topLine.lineNumber())
            return;

        if (editor.getFormatter().hidesMarkup())
            showRevealed(g2d, dotLine);

        int x;
        if (caretCol == 0)
            x = gutterWidth;
        else if (dotLine.length() == 0)
            x = gutterWidth + caretCol * spaceWidth;
        else {
            formatLine(dotLine, shift, caretCol);
            x = gutterWidth + measureLine(g2d, textArray, caretCol, formatArray);
        }

        if (x > getWidth())
            return;

        int y = getY(dotLine);
        if (y >= getHeight())
            return;

        eraseCaretFromOldLine(g2d, dotLine);

        g2d.setColor(editor.getFormatter().getCaretColor());

        final int height = charAscent + charDescent;
        switch (caretShape) {
            case BLOCK:
                g2d.fillRect(x, y, characterWidth(g2d, dotLine), height);
                drawCharacterInCaret(g2d, dotLine, x, y);
                break;
            case UNDERLINE:
                g2d.fillRect(x, y + height - 2, characterWidth(g2d, dotLine), 2);
                break;
            default:
                // Caret width is 2 pixel.
                g2d.fillRect(x - 1, y, 2, height);
                break;
        }
    }

    /**
     * Repaints the line the caret has just left, if it is still on screen.
     *
     * Safe to call while painting: paintLine draws no caret, so this cannot
     * recurse.
     */
    private void eraseCaretFromOldLine(Graphics2D g2d, Line dotLine) {
        final Line previous = caretLine;
        caretLine = dotLine;
        if (previous == null || previous == dotLine)
            return;
        final int y = visibleY(previous);
        if (y >= 0)
            paintLine(previous, g2d, y);
    }

    // The link a Ctrl-hovered mouse is over: its line and offsets.
    private Line hoverLine;
    private int hoverBegin;
    private int hoverEnd;

    /**
     * Shows link on line as a click would follow it, blue and underlined;
     * or nothing, with a null link.
     */
    public synchronized void setHoverLink(Line line, TextLink link) {
        final Line newLine = link != null ? line : null;
        final int begin = link != null ? Math.min(link.getBegin(), line.length()) : 0;
        final int end = link != null ? Math.min(link.getEnd(), line.length()) : 0;
        if (newLine == hoverLine && begin == hoverBegin && end == hoverEnd)
            return;
        hoverLine = newLine;
        hoverBegin = begin;
        hoverEnd = end;
        repaint();
    }

    // The clickable run of virtual text the mouse is over, drawn as a link,
    // and where the mouse is.
    private VirtualText.Run hoverRun;
    private int hoverX;
    private int hoverY;

    // The controls of the picture the mouse is hovering: a component the
    // painter owns, hosted in the window's popup layer at the picture's
    // top-right corner, and the REPLACE it belongs to. Shown while the
    // mouse is over the picture or the controls themselves; hidden a
    // short grace after it leaves both, so the pointer can travel from
    // the picture to the controls without the controls vanishing under it.
    private JComponent pictureControls;
    private VirtualText controlsFor;
    private Timer controlsHideTimer;
    private boolean mouseInControls;

    private final java.awt.event.MouseAdapter controlsMouse = new java.awt.event.MouseAdapter() {
        @Override
        public void mouseEntered(MouseEvent e) {
            mouseInControls = true;
            if (controlsHideTimer != null)
                controlsHideTimer.stop();
        }

        @Override
        public void mouseExited(MouseEvent e) {
            mouseInControls = false;
            scheduleHideControls();
        }
    };

    /**
     * Called from the mouse-move path with the pointer at (x, y) over this
     * display. If that is over a collapsed picture whose painter provides
     * controls, shows them at its top-right; if the pointer has left the
     * picture and is not over the controls, hides them after a grace.
     */
    void hoverPictureAt(int x, int y) {
        final VirtualText r = pictureWithControlsAt(x, y);
        if (r != null) {
            if (controlsHideTimer != null)
                controlsHideTimer.stop();
            showControls(r);
        } else if (pictureControls != null && !mouseInControls) {
            scheduleHideControls();
        }
    }

    // The collapsed REPLACE under (x, y) whose painter provides controls,
    // or null. The point must be within the picture's own vertical extent,
    // not merely on its anchor line's row.
    private VirtualText pictureWithControlsAt(int x, int y) {
        // A point outside the display is over no picture. The mouse-exit
        // path calls this with (-1, -1) to ask for a hide; without the
        // guard, lineFromY(-1) returns the first visible line, which
        // could be a pinned fence's anchor and wrongly show its controls.
        if (y < 0 || y >= getHeight())
            return null;
        final VirtualTextLayer layer = editor.getBuffer().virtualTextIfAny();
        if (layer == null || !layer.hasReplace())
            return null;
        final Line line = lineFromY(y);
        if (line == null)
            return null;
        final VirtualText r = layer.replaceFor(line);
        if (r == null)
            return null;
        if (r.painter().isPinned()) {
            // Pinned: the source block is shown in place of the picture,
            // so hovering anywhere over the fenced lines hosts the
            // controls at the block's top-right. But the controls sit at
            // the anchor's top, and if the anchor has scrolled above the
            // viewport there is no top to hover and rowY cannot resolve
            // it -- so don't host them, matching updatePictureControls's
            // hide rule and avoiding a misplaced show/hide flicker.
            if (topLine == null || r.line().lineNumber() < topLine.lineNumber())
                return null;
            return r.painter().getControls(editor) != null ? r : null;
        }
        // A collapsed picture: only the anchor line, within the picture's
        // own vertical extent.
        if (collapsedReplace(line) == null || r.line() != line)
            return null;
        final int top = rowY(line);
        final int height = r.painter().getHeight();
        if (y < top || y >= top + height)
            return null;
        return r.painter().getControls(editor) != null ? r : null;
    }

    // Hosts the picture's controls in the popup layer at its top-right,
    // or just repositions them if they are already shown for r.
    private void showControls(VirtualText r) {
        final JComponent c = r.painter().getControls(editor);
        if (c == null)
            return;
        if (pictureControls == c) {
            positionControls(c, r);
            return;
        }
        hideControlsNow();
        final JRootPane root = getRootPane();
        if (root == null)
            return;
        pictureControls = c;
        controlsFor = r;
        c.addMouseListener(controlsMouse);
        root.getLayeredPane().add(c, JLayeredPane.POPUP_LAYER);
        root.getLayeredPane().moveToFront(c);
        positionControls(c, r);
        c.setVisible(true);
    }

    // Puts the controls at the top-right of the picture's box, in the
    // layered pane's coordinates.
    private void positionControls(JComponent c, VirtualText r) {
        final Container parent = c.getParent();
        if (parent == null)
            return;
        final Dimension pref = c.getPreferredSize();
        final int inset = 6;
        final int x = getWidth() - pref.width - inset;
        final int y = rowY(r.line()) + inset;
        final Point p = SwingUtilities.convertPoint(this, x, y, parent);
        c.setBounds(p.x, p.y, pref.width, pref.height);
        c.revalidate();
        c.repaint();
    }

    private void scheduleHideControls() {
        if (pictureControls == null)
            return;
        if (controlsHideTimer == null) {
            controlsHideTimer = new Timer(400, e -> {
                if (!mouseInControls)
                    hideControlsNow();
            });
        }
        controlsHideTimer.restart();
    }

    private void hideControlsNow() {
        if (pictureControls == null)
            return;
        final JComponent c = pictureControls;
        c.removeMouseListener(controlsMouse);
        final Container parent = c.getParent();
        if (parent != null) {
            final Rectangle b = c.getBounds();
            parent.remove(c);
            parent.repaint(b.x, b.y, b.width, b.height);
        }
        pictureControls = null;
        controlsFor = null;
        mouseInControls = false;
    }

    // Keeps the controls over their picture as it scrolls: reposition if
    // still visible, hide if it has scrolled away. Called from the paint
    // path, where the line->y mapping is settled.
    private void updatePictureControls() {
        if (pictureControls == null || controlsFor == null)
            return;
        final Line anchor = controlsFor.line();
        if (topLine == null || anchor.lineNumber() < topLine.lineNumber() || rowY(anchor) > getHeight()) {
            hideControlsNow();
            return;
        }
        positionControls(pictureControls, controlsFor);
    }

    /**
     * Shows run, clickable, under the mouse at (x, y), as a link, as a
     * Ctrl-hovered link is; or nothing, with null.
     */
    public synchronized void setHoverRun(VirtualText.Run run, int x, int y) {
        hoverX = x;
        hoverY = y;
        if (run == hoverRun)
            return;
        hoverRun = run;
        repaint();
    }

    // The link under the mouse found again as a paint starts: a scroll, an
    // edit or another buffer may have moved it from under a mouse not moved.
    private void updateHoverRun() {
        if (hoverRun == null)
            return;
        final VirtualText.Run run = virtualRunAt(hoverX, hoverY);
        final VirtualText.Run now = run != null && run.action() != null ? run : null;
        if (now != hoverRun) {
            hoverRun = now;
            repaint();
        }
    }

    /** The line of the link a Ctrl-hovered mouse is over, or null. */
    synchronized Line getHoverLine() {
        return hoverLine;
    }

    // The lines whose hidden markup the caret showed when last drawn, and
    // where it was.
    private Line[] revealedLines = new Line[0];
    private Line revealedDotLine;
    private int revealedDotOffset = -1;

    /**
     * Repaints the lines whose markup the caret shows or showed, when it has
     * moved: its line, which shows the markup of the item it is in, and the
     * ends of a block it is in or was, a fence's two lines.
     */
    private void showRevealed(Graphics2D g2d, Line dotLine) {
        final int offset = editor.getDotOffset();
        if (dotLine == revealedDotLine && offset == revealedDotOffset)
            return;
        final Line[] block = editor.getFormatter().getHiddenBlock(dotLine);
        final Line[] lines = block == null ? new Line[] { dotLine } : new Line[] { dotLine, block[0], block[1] };
        final java.util.Set<Line> toPaint = new java.util.LinkedHashSet<>();
        java.util.Collections.addAll(toPaint, revealedLines);
        java.util.Collections.addAll(toPaint, lines);
        for (Line line : toPaint) {
            final int y = visibleY(line);
            if (y >= 0)
                paintLine(line, g2d, y);
        }
        revealedLines = lines;
        revealedDotLine = dotLine;
        revealedDotOffset = offset;
    }

    /**
     * Where a line is on screen, or -1 if it is not on screen at all.
     *
     * Unlike getY this reports failure. The line the caret came from may have
     * been removed from the buffer since -- undoing a delete replaces line
     * objects -- and an orphan would otherwise be given the y of wherever the
     * walk happened to stop, and painted there.
     */
    private int visibleY(Line target) {
        int y = -pixelsAboveTopLine;
        final int limit = getHeight();
        for (Line line = topLine; line != null && y < limit; line = line.nextVisible()) {
            if (line == target)
                return y;
            y += rowHeight(line);
        }
        return -1;
    }

    /**
     * Redraws the character a block caret covers, in the background color.
     *
     * A filled block hides the character underneath it, which is not what a
     * block cursor looks like anywhere else: a terminal draws the cell
     * inverted, so the character is still there to read.
     */
    private void drawCharacterInCaret(Graphics2D g2d, Line dotLine, int x, int y) {
        final int offset = editor.getDotOffset();
        // A whitespace mark under the caret is drawn in the caret's
        // inverted color: the classifier, not textArray, which holds the
        // space or tab the mark stands for. This runs before the early
        // returns below, which fire on exactly those cells, and on the
        // past-the-end cell where an eol mark goes. The caret sits at
        // shift + caretCol, which is not the dot's column when the dot
        // is clamped short of a goal column in virtual space.
        if (whitespaceStyle != null) {
            final int kind = markAt(dotLine, shift + caretCol);
            if (kind != 0) {
                drawMark(g2d, whitespaceGlyphs[kind], x, y, TextStyle.PLAIN, controlAdvance(),
                        editor.getFormatter().getBackgroundColor());
                return;
            }
        }
        if (dotLine.length() == 0 || offset >= dotLine.length())
            return;
        // Relies on characterWidth(), called just before this in the one
        // place this is (drawCaret's BLOCK case), having already formatted
        // this line to at least caretCol + 2 -- reformatting here would only
        // repeat work formatLine already did.
        if (caretCol < 0 || caretCol >= textArray.length)
            return;
        final char c = textArray[caretCol];
        if (c == ' ' || c == '\t')
            return;
        final int style = editor.getFormatter().getStyle(formatterFormat(formatArray[caretCol]));
        if (isControlCell(c)) {
            // The same picture or box, in the caret's inverted foreground.
            drawControlCell(g2d, c, x, y, style, editor.getFormatter().getBackgroundColor());
            return;
        }
        if (isBoxCell(c)) {
            // The same geometry, in the caret's inverted foreground.
            g2d.setColor(editor.getFormatter().getBackgroundColor());
            drawBoxCell(g2d, c, x, y);
            return;
        }
        g2d.setColor(editor.getFormatter().getBackgroundColor());
        g2d.setFont(fontFor(style));
        g2d.drawChars(textArray, caretCol, caretSpan(), x, baseline(y, style));
    }

    /**
     * How many columns the character under the caret takes in textArray: two
     * for a surrogate pair such as an emoji, which is one character on screen.
     */
    private int caretSpan() {
        return caretCol + 1 < textArray.length
                && Character.isHighSurrogate(textArray[caretCol])
                && Character.isLowSurrogate(textArray[caretCol + 1]) ? 2 : 1;
    }

    private Font fontForFormat(int format) {
        return fontFor(editor.getFormatter().getStyle(formatterFormat(format)));
    }

    /** The font for a TextStyle; underline and strikethrough are drawn. */
    private static Font fontFor(int style) {
        if ((style & TextStyle.SMALL) != 0)
            return smallFonts[TextStyle.fontStyle(style)];
        switch (TextStyle.fontStyle(style)) {
            case TextStyle.BOLD:
                return boldFont;
            case TextStyle.ITALIC:
                return italicFont;
            case TextStyle.BOLD | TextStyle.ITALIC:
                return boldItalicFont;
            default:
                return plainFont;
        }
    }

    // The baseline of text in style on the row at y: small text's raised to center it.
    private static int baseline(int y, int style) {
        return y + charAscent - ((style & TextStyle.SMALL) != 0 ? smallRise : 0);
    }

    // How far above its baseline a strikethrough is drawn through text in style.
    private static int strikethroughRise(int style) {
        return (style & TextStyle.SMALL) != 0 ? smallStrikethroughRise : strikethroughRise;
    }

    private InputHandler.CaretShape caretShape() {
        final InputHandler.CaretShape fromBuffer = editor.getBuffer().getCaretShape();
        if (fromBuffer != null)
            return fromBuffer;
        final InputHandler handler = editor.getInputHandler();
        return handler == null ? InputHandler.CaretShape.BAR : handler.getCaretShape();
    }

    /**
     * How wide the character under the caret is, for a caret that covers it.
     *
     * Measured rather than assumed: the font may be proportional, and a tab is
     * as wide as it needs to be. Past the end of the line there is no
     * character, so a space's worth is used.
     */
    private int characterWidth(Graphics2D g2d, Line dotLine) {
        final int offset = editor.getDotOffset();
        if (dotLine.length() == 0 || offset >= dotLine.length())
            return spaceWidth;
        // One format covers both measurements: formatLine fills every
        // column up to its limit, so the text at caretCol is already there
        // once it has been called with caretCol + 2, which also takes in the
        // second half of a surrogate pair.
        formatLine(dotLine, shift, caretCol + 2);
        final int start = measureLine(g2d, textArray, caretCol, formatArray);
        final int end = measureLine(g2d, textArray, caretCol + caretSpan(), formatArray);
        final int width = end - start;
        return width > 0 ? width : spaceWidth;
    }

    public synchronized void setCaretVisible(boolean b) {
        caretVisible = b;
        if (b && timer != null && timer.isRunning())
            timer.restart();
    }

    private synchronized void blinkCaret() {
        Position dot = editor.getDot();
        if (dot != null) {
            caretVisible = !caretVisible;
            final Line line = dot.getLine();
            Runnable r = () -> {
                repaintLine(line);
            };
            SwingUtilities.invokeLater(r);
        }
    }

    private synchronized void repaintLine(Line l) {
        if (!Editor.displayReady())
            return;
        if ((updateFlag & REPAINT) == REPAINT || overlaid()) {
            repaint();
            return;
        }
        if (gutterOnRight()) {
            repaintRows(line -> line == l);
            return;
        }
        final Buffer buffer = editor.getBuffer();
        initializePaint();
        try {
            buffer.lockRead();
        }
        catch (InterruptedException e) {
            Log.error(e);
            return;
        }
        try {
            Graphics2D g2d = (Graphics2D) getGraphics();
            if (g2d != null) {
                Line line = topLine;
                int y = -pixelsAboveTopLine;
                final int limit = getHeight();
                while (line != null && y < limit) {
                    if (line == l) {
                        paintLine(line, g2d, y);
                        break;
                    }
                    y += rowHeight(line);
                    line = line.nextVisible();
                }
                drawCaret(g2d);
            }
        }
        finally {
            buffer.unlockRead();
        }
    }

    // Timer event handler.
    @Override
    public void actionPerformed(ActionEvent e) {
        blinkCaret();
    }

    @Override
    public synchronized void focusGained(FocusEvent e) {
        if (timer != null)
            timer.start();
    }

    @Override
    public synchronized void focusLost(FocusEvent e) {
        if (timer != null)
            timer.stop();
    }

    private int formatLine(final Line line, final int begin, final int maxCols) {
        // Avoid getfield overhead.
        final int[] fa = formatArray;
        final char[] ta = textArray;
        final int taLength = ta.length;
        Debug.assertTrue(taLength == fa.length);
        for (int i = taLength; i-- > 0;) {
            ta[i] = ' ';
            fa[i] = 0;
        }
        // Every column, past maxCols too, so that a run that ends on its
        // column is measured whole; maxCols only bounds what is returned.
        final int limit = taLength;
        final Formatter formatter = editor.getFormatter();
        final LineSegmentList segmentList = formatter.formatLine(line);
        final int[] revealed = formatter.hidesMarkup() ? revealedItems(formatter, line, segmentList) : null;
        int segmentStart = 0;
        int totalChars = 0;
        final int size = segmentList.size();
        for (int i = 0; i < size; i++) {
            final LineSegment segment = segmentList.getSegment(i);
            final int segmentLength = segment.length();
            if (segmentStart + segmentLength < begin) {
                segmentStart += segmentLength;
                continue;
            }
            final int maxAppend = limit - totalChars;
            if (segmentStart >= begin) {
                if (segmentLength <= maxAppend) {
                    segment.getChars(0, segmentLength, ta, totalChars);
                    totalChars += segmentLength;
                } else if (maxAppend > 0) {
                    segment.getChars(0, maxAppend, ta, totalChars);
                    totalChars += maxAppend;
                }
            } else {
                // segmentStart < begin && segmentStart + segmentLength >= begin
                String text = segment.substring(begin - segmentStart);
                if (text.length() <= maxAppend) {
                    text.getChars(0, text.length(), ta, totalChars);
                    totalChars += text.length();
                } else if (maxAppend > 0) {
                    text.getChars(0, maxAppend, ta, totalChars);
                    totalChars += maxAppend;
                }
            }
            int format = segment.getFormat();
            if (segment.isBar())
                format |= BAR;
            if (revealed != null && segment.isHidden() && !contains(revealed, segment.getItem()))
                format |= HIDDEN;
            int k = segmentStart - begin;
            if (k > limit)
                break;
            for (int j = 0; j < segmentLength; j++, k++) {
                if (k >= 0 && k < limit)
                    fa[k] = format;
            }
            segmentStart += segmentLength;
        }
        if (line == hoverLine) {
            final Buffer buffer = editor.getBuffer();
            final int from = Math.max(0, buffer.getCol(line, hoverBegin) - begin);
            final int to = Math.min(limit, buffer.getCol(line, hoverEnd) - begin);
            for (int k = from; k < to; k++)
                fa[k] |= HOVER;
        }
        if (rainbowDelimiters)
            colorBrackets(line, begin, limit);
        if (revealed == null)
            return Math.min(totalChars, Math.max(maxCols, 0));
        // Hidden markup is drawn with no width: the window holds maxCols
        // columns of what shows, however much markup lies between them.
        int end = 0;
        for (int visible = 0; end < totalChars && visible < maxCols; end++)
            if ((fa[end] & HIDDEN) == 0)
                visible++;
        while (end < totalChars && (fa[end] & HIDDEN) != 0)
            end++;
        return end;
    }

    // A format with RAINBOW set is a delimiter formatLine has colored by its
    // depth, which it keeps above RAINBOW_SHIFT. Below it, the format the
    // formatter gave, still saying the delimiter's style.
    private static final int RAINBOW = 1 << 30;
    private static final int RAINBOW_SHIFT = 20;
    private static final int MAX_RAINBOW_DEPTH = (1 << 8) - 1;

    /**
     * Over the formatter's colors, colors each delimiter of the line by how
     * deeply it is nested, for rainbowDelimiters.
     */
    private void colorBrackets(Line line, int begin, int limit) {
        final Buffer buffer = editor.getBuffer();
        final int[] levels = buffer.getDelimiterDepths().levels(line);
        final int tabWidth = buffer.getTabWidth();
        int col = 0;
        for (int i = 0; i < levels.length; i++) {
            final char c = line.charAt(i);
            final int k = col - begin;
            if (levels[i] != DelimiterDepths.NONE && k >= 0 && k < limit && textArray[k] == c)
                formatArray[k] |= RAINBOW | Math.min(levels[i], MAX_RAINBOW_DEPTH) << RAINBOW_SHIFT;
            if (c == '\t' && tabWidth > 0)
                col += tabWidth - col % tabWidth;
            else
                ++col;
        }
    }

    /**
     * The items of line whose hidden markup the caret shows, those it is in:
     * on its line, between an item's first column and just past its last;
     * for a block, anywhere in it. Null if line hides nothing.
     */
    private int[] revealedItems(Formatter formatter, Line line, LineSegmentList segments) {
        boolean hides = false;
        boolean block = false;
        int items = 0;
        for (int i = 0; i < segments.size(); i++) {
            final LineSegment segment = segments.getSegment(i);
            hides |= segment.isHidden();
            block |= segment.getItem() == LineSegment.BLOCK;
            items = Math.max(items, segment.getItem());
        }
        if (!hides)
            return null;
        final Position dot = editor.getDot();
        if (dot == null)
            return new int[0];
        final int[] shown = new int[items + 1];
        int count = 0;
        if (block && isIn(dot.getLine(), formatter.getHiddenBlock(line)))
            shown[count++] = LineSegment.BLOCK;
        if (dot.getLine() == line && items > 0) {
            final int col = editor.getBuffer().getCol(line, dot.getOffset());
            final int[] first = new int[items + 1];
            final int[] last = new int[items + 1];
            java.util.Arrays.fill(first, -1);
            int start = 0;
            for (int i = 0; i < segments.size(); i++) {
                final LineSegment segment = segments.getSegment(i);
                final int item = segment.getItem();
                if (item > 0) {
                    if (first[item] < 0)
                        first[item] = start;
                    last[item] = start + segment.length();
                }
                start += segment.length();
            }
            for (int item = 1; item <= items; item++)
                if (first[item] >= 0 && first[item] <= col && col <= last[item])
                    shown[count++] = item;
        }
        return java.util.Arrays.copyOf(shown, count);
    }

    /** The text of line as it is drawn, without the markup it hides. */
    synchronized String drawnText(Line line) {
        final int total = formatLine(line, 0, textArray.length);
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < total; i++) {
            if ((formatArray[i] & HIDDEN) == 0)
                sb.append(textArray[i]);
            else if ((formatArray[i] & BAR) != 0)
                sb.append('|'); // The bar drawn in its place.
        }
        return sb.toString();
    }

    private static boolean isIn(Line line, Line[] block) {
        if (block == null)
            return false;
        final int n = line.lineNumber();
        return block[0].lineNumber() <= n && n <= block[1].lineNumber();
    }

    private static boolean contains(int[] array, int value) {
        for (int x : array)
            if (x == value)
                return true;
        return false;
    }

    // A character formatLine hides: markup the caret is not in. It is drawn
    // with no width, so measuring a line skips it too.
    private static final int HIDDEN = 1 << 31;
    // A character of the link a Ctrl-hovered mouse is over, drawn in the
    // link color, underlined, as IntelliJ shows what a click would follow.
    private static final int HOVER = 1 << 28;

    // A character with a thin vertical bar at its left, as a blockquote's
    // '>'; hidden too, it is the bar alone in the room the character takes.
    // Above the rainbow depth, which stops at bit 27.
    private static final int BAR = 1 << 29;

    private static int formatterFormat(int format) {
        format &= ~(HIDDEN | BAR | HOVER);
        if ((format & RAINBOW) != 0)
            return format & ((1 << RAINBOW_SHIFT) - 1);
        return format;
    }

    private static Color colorOf(Formatter formatter, int format) {
        if ((format & HOVER) != 0)
            return formatter.getHoverLinkColor();
        format &= ~(HIDDEN | BAR);
        if ((format & RAINBOW) != 0)
            return formatter.getRainbowColor((format & ~RAINBOW) >>> RAINBOW_SHIFT);
        return formatter.getColor(format);
    }

    private Image paintLineImage;
    private int paintLineImageWidth;
    private int paintLineImageHeight;
    private double paintLineImageScale;
    private Graphics2D paintLineGraphics;

    // How many device pixels the display gets per logical pixel. 1.0 unless
    // the JDK is scaling the UI for a high resolution display.
    private double getDeviceScale() {
        GraphicsConfiguration gc = getGraphicsConfiguration();
        if (gc == null)
            return 1.0;
        AffineTransform t = gc.getDefaultTransform();
        if (t == null)
            return 1.0;
        return Math.max(t.getScaleX(), t.getScaleY());
    }

    private final void providePaintLineImage(int width, int height) {
        final double deviceScale = getDeviceScale();

        if (paintLineImage != null
                && paintLineImageWidth == width
                && paintLineImageHeight == height
                && paintLineImageScale == deviceScale)
            return;

        // Otherwise...
        // Allocate the buffer in device pixels rather than logical ones. A
        // logical sized buffer is magnified on the way to a high resolution
        // screen, which would blur every line drawn through here -- and since
        // only the incremental repaints use this buffer, the text under the
        // caret would look softer than the rest of the screen. Scaling the
        // buffer's Graphics by the same factor lets all the drawing code below
        // go on working in logical coordinates.
        final int deviceWidth = (int) Math.ceil(width * deviceScale);
        final int deviceHeight = (int) Math.ceil(height * deviceScale);

        paintLineImage =
                new BufferedImage(Math.max(deviceWidth, 1), Math.max(deviceHeight, 1), BufferedImage.TYPE_INT_RGB);
        paintLineImageWidth = width;
        paintLineImageHeight = height;
        paintLineImageScale = deviceScale;
        paintLineGraphics = (Graphics2D) paintLineImage.getGraphics();
        if (deviceScale != 1.0)
            paintLineGraphics.scale(deviceScale, deviceScale);

        setRenderingHints(paintLineGraphics);
    }

    // y is the top of line's row.
    private final void paintLine(Line line, Graphics2D g2d, int y) {
        // A component's own Graphics, as the line-at-a-time paths fetch,
        // has none of the hints: its virtual rows would be drawn jagged.
        setRenderingHints(g2d);
        // A collapsed absorbed line draws nothing; a collapsed anchor
        // draws the picture over its row.
        final VirtualText r = collapsedReplace(line);
        if (r != null) {
            if (r.line() != line)
                return;
            paintReplace(r, g2d, y);
            return;
        }
        y = paintRowsAbove(line, g2d, y);
        if (line instanceof ImageLine imageLine)
            paintImageLine(imageLine, g2d, y);
        else
            paintTextLine(line, g2d, y);
        paintRowsBelow(line, g2d, y + line.getHeight());
    }

    // Draws a collapsed REPLACE picture over its anchor's row, with no line
    // numbers in the gutter over it.
    private void paintReplace(VirtualText r, Graphics2D g2d, int y) {
        final int height = r.painter().getHeight();
        final Color background = editor.getFormatter().getBackgroundColor();
        // The gutter over the picture: blank, no line number.
        g2d.setColor(background);
        g2d.fillRect(0, y, gutterWidth, height);
        if (showLineNumbers && editor.getDot() != null)
            drawGutterBorder(g2d, y, height);
        // The picture area.
        g2d.fillRect(gutterWidth, y, getWidth() - gutterWidth, height);
        final int x = gutterWidth;
        final int width = getWidth() - gutterWidth;
        r.painter().paint(g2d, x, y, width, height);
    }

    private synchronized void paintTextLine(Line line, Graphics g, int y) {
        int displayWidth = getWidth();
        int maxCols = getMaxCols();

        providePaintLineImage(displayWidth, charHeight);

        Color backgroundColor;
        if (line == getCurrentLine())
            backgroundColor = editor.getFormatter().getCurrentLineBackgroundColor();
        else
            backgroundColor = editor.getFormatter().getBackgroundColor();
        drawBackgroundForLine(paintLineGraphics, backgroundColor, line, 0);

        int totalChars = formatLine(line, shift, maxCols);
        drawRunBackgrounds(paintLineGraphics, totalChars, 0);
        drawControlShades(paintLineGraphics, totalChars, 0, caretBreakCol(line, totalChars));

        // Under the selection, which paints over them, as vim's does.
        highlightSpans(line, paintLineGraphics, 0);
        highlightSearchMatches(line, paintLineGraphics, 0);
        final Region selection = selectionRegion();
        if (selection != null) {
            handleSelection(selection, line, formatArray, paintLineGraphics, 0);
        } else if (posMatch != null) {
            if (posMatch.pos().getLine() == line)
                highlightBracket(posMatch, line, formatArray, paintLineGraphics, 0);
            if (posBracket != null && posBracket.pos().getLine() == line)
                highlightBracket(posBracket, line, formatArray, paintLineGraphics, 0);
        }
        if (binaryByteIndex >= 0 && line == binaryCaretLine)
            highlightBinaryByte(line, formatArray, paintLineGraphics, 0);

        drawGutterText(paintLineGraphics, line, 0);
        if (showLineNumbers && editor.getDot() != null)
            drawGutterBorder(paintLineGraphics, 0, line.getHeight());
        drawVerticalRule(paintLineGraphics, 0, line.getHeight());
        drawText(
            paintLineGraphics,
            textArray,
            totalChars,
            formatArray,
            0,
            caretBreakCol(line, totalChars),
            shadeOf(line, true));
        drawWhitespaceMarkers(paintLineGraphics, line, totalChars, 0, caretBreakCol(line, totalChars));
        drawEndOfLine(paintLineGraphics, line, totalChars, 0);
        drawLineRules(paintLineGraphics, line, 0);
        changedLines.remove(line);

        g.drawImage(paintLineImage, 0, y, paintLineImageWidth, paintLineImageHeight, null);
    }

    private void paintImageLine(ImageLine imageLine, Graphics g, int y) {
        final int lineHeight = imageLine.getHeight();
        final int x = getImageLineX();

        Color backgroundColor;
        if (imageLine == getCurrentLine())
            backgroundColor = editor.getFormatter().getCurrentLineBackgroundColor();
        else
            backgroundColor = editor.getFormatter().getBackgroundColor();
        g.setColor(backgroundColor);
        g.fillRect(0, y, getWidth(), lineHeight);

        final Graphics2D g2d = (Graphics2D) g;
        final Object interpolation = g2d.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
        g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        final int top = imageLine.getTop();
        for (ImageLine.Placement p : imageLine.getPlacements()) {
            if (top >= p.height())
                continue;
            final Image image = p.image();
            final int w = image.getWidth(null);
            final int h = image.getHeight(null);
            final int strip = Math.min(imageLine.getStripHeight(), p.height() - top);
            // The strip's rows in the image's own pixels, which may be more
            // than the logical pixels it is drawn in.
            final int sy1 = (int) ((long) top * h / p.height());
            final int sy2 = (int) ((long) (top + strip) * h / p.height());
            g.drawImage(image, x + p.x(), y, x + p.x() + p.width(), y + strip, 0, sy1, w, sy2, null);
        }
        if (interpolation != null)
            g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interpolation);
    }

    // A run of virtual text where it is drawn on its row.
    private record Placed(VirtualText.Run run, int x, int width) {}

    // Draws the rows of virtual text over line from y, TOP's first; returns
    // the top of the line itself.
    private int paintRowsAbove(Line line, Graphics2D g2d, int y) {
        final VirtualTextLayer layer = editor.getBuffer().virtualTextIfAny();
        if (layer == null)
            return y;
        if (layer.isTopLine(line))
            y = paintRows(line, ROWS_ABOVE, layer.on(line, VirtualText.Placement.TOP), g2d, y);
        return paintRows(line, ROWS_ABOVE, layer.on(line, VirtualText.Placement.ABOVE), g2d, y);
    }

    private void paintRowsBelow(Line line, Graphics2D g2d, int y) {
        final VirtualTextLayer layer = editor.getBuffer().virtualTextIfAny();
        if (layer != null)
            paintRows(line, ROWS_BELOW, layer.on(line, VirtualText.Placement.BELOW), g2d, y);
    }

    // Returns the y after the rows; part is where they are, for the fold extents.
    private int paintRows(Line line, int part, java.util.List<VirtualText> list, Graphics2D g2d, int y) {
        final Color background = editor.getFormatter().getBackgroundColor();
        for (VirtualText v : list) {
            for (java.util.List<VirtualText.Run> row : v.rows()) {
                g2d.setColor(background);
                g2d.fillRect(0, y, gutterWidth, charHeight);
                drawFoldExtents(g2d, line, y, charHeight, part, false);
                g2d.setColor(v.background() != null ? v.background() : background);
                g2d.fillRect(gutterWidth, y, getWidth() - gutterWidth, charHeight);
                if (showLineNumbers && editor.getDot() != null)
                    drawGutterBorder(g2d, y, charHeight);
                drawPlaced(g2d, place(row, rowX(v)), y);
                y += charHeight;
            }
        }
        return y;
    }

    // Where a row of virtual text starts.
    private int rowX(VirtualText v) {
        return gutterWidth - (v.scrolls() ? shift * charWidth : 0);
    }

    // Draws the line's EOL and RIGHT text, after drawText.
    private void drawEndOfLine(Graphics2D g2d, Line line, int totalChars, int y) {
        final java.util.List<Placed> placed = placeEndOfLine(g2d, line, totalChars);
        if (!placed.isEmpty())
            drawPlaced(g2d, placed, y);
    }

    // EOL text a space after the end of the line, and RIGHT text against
    // the right edge if it clears that; wants the line just formatted.
    private java.util.List<Placed> placeEndOfLine(Graphics2D g2d, Line line, int totalChars) {
        final VirtualTextLayer layer = editor.getBuffer().virtualTextIfAny();
        if (layer == null || !layer.has(line) || line instanceof ImageLine)
            return java.util.List.of();
        final java.util.List<VirtualText> eol = layer.on(line, VirtualText.Placement.EOL);
        final java.util.List<VirtualText> right = layer.on(line, VirtualText.Placement.RIGHT);
        if (eol.isEmpty() && right.isEmpty())
            return java.util.List.of();
        final java.util.List<Placed> placed = new java.util.ArrayList<>();
        int x;
        if (totalChars > 0)
            x = gutterWidth + measureLine(g2d, textArray, totalChars, formatArray);
        else // Empty, or scrolled out of sight to the left.
            x = gutterWidth + (editor.getBuffer().getCol(line, line.length()) - shift) * spaceWidth;
        for (VirtualText v : eol) {
            if (x < gutterWidth)
                break; // The line is out of view to the left, and its text with it.
            final java.util.List<Placed> runs = place(v.rows().get(0), x + spaceWidth);
            placed.addAll(runs);
            x = end(runs, x + spaceWidth);
        }
        int width = 0;
        for (VirtualText v : right)
            width += spaceWidth + end(place(v.rows().get(0), 0), 0);
        x = Math.max(x, gutterWidth);
        int rx = getWidth() - charWidth - width;
        if (!right.isEmpty() && rx >= x) {
            for (VirtualText v : right) {
                final java.util.List<Placed> runs = place(v.rows().get(0), rx + spaceWidth);
                placed.addAll(runs);
                rx = end(runs, rx + spaceWidth);
            }
        }
        return placed;
    }

    private static int end(java.util.List<Placed> placed, int x) {
        return placed.isEmpty() ? x : placed.get(placed.size() - 1).x() + placed.get(placed.size() - 1).width();
    }

    private static java.util.List<Placed> place(java.util.List<VirtualText.Run> runs, int x) {
        final java.util.List<Placed> placed = new java.util.ArrayList<>(runs.size());
        for (VirtualText.Run run : runs) {
            final int width = Utilities.getFontMetrics(fontFor(run.style())).stringWidth(run.text());
            placed.add(new Placed(run, x, width));
            x += width;
        }
        return placed;
    }

    // Draws runs on the row at y, inside the text area.
    private void drawPlaced(Graphics2D g2d, java.util.List<Placed> placed, int y) {
        final java.awt.Shape clip = g2d.getClip();
        g2d.clipRect(gutterWidth, y, getWidth() - gutterWidth, charHeight);
        try {
            final Formatter formatter = editor.getFormatter();
            final Color dim = DefaultTheme.blend(formatter.getBackgroundColor(), formatter.getColor(0), 0.5);
            for (Placed p : placed) {
                final VirtualText.Run run = p.run();
                final boolean link = run == hoverRun;
                g2d.setFont(fontFor(run.style()));
                g2d.setColor(link ? formatter.getHoverLinkColor() : run.color() != null ? run.color() : dim);
                final int base = baseline(y, run.style());
                g2d.drawString(run.text(), p.x(), base);
                if (link || (run.style() & TextStyle.UNDERLINE) != 0)
                    g2d.drawLine(p.x(), base + 1, p.x() + p.width(), base + 1);
                if ((run.style() & TextStyle.STRIKETHROUGH) != 0) {
                    final int strikeY = base - strikethroughRise(run.style());
                    g2d.drawLine(p.x(), strikeY, p.x() + p.width(), strikeY);
                }
            }
        }
        finally {
            g2d.setClip(clip);
        }
    }

    /** The run of virtual text at (x, y) in the window, or null. */
    public synchronized VirtualText.Run virtualRunAt(int x, int y) {
        final Buffer buffer = editor.getBuffer();
        final VirtualTextLayer layer = buffer == null ? null : buffer.virtualTextIfAny();
        if (layer == null || topLine == null)
            return null;
        gutterWidth = getGutterWidth(buffer); // Set by painting, which may not have happened.
        if (x < gutterWidth)
            return null;
        Line line = topLine;
        int top = -pixelsAboveTopLine;
        while (line != null && top + rowHeight(line) <= y) {
            top += rowHeight(line);
            line = line.nextVisible();
        }
        if (line == null || y < top)
            return null;
        final java.util.List<VirtualText> rows = new java.util.ArrayList<>();
        if (layer.isTopLine(line))
            rows.addAll(layer.on(line, VirtualText.Placement.TOP));
        rows.addAll(layer.on(line, VirtualText.Placement.ABOVE));
        final int textTop = top + layer.rowsAbove(line) * charHeight;
        if (y < textTop)
            return runAt(rows, (y - top) / charHeight, x);
        if (y >= textTop + line.getHeight())
            return runAt(layer.on(line, VirtualText.Placement.BELOW), (y - textTop - line.getHeight()) / charHeight, x);
        // Formatting the line is dear, and this runs on every mouse move.
        if (layer.on(line, VirtualText.Placement.EOL).isEmpty()
                && layer.on(line, VirtualText.Placement.RIGHT).isEmpty())
            return null;
        Graphics2D g2d = (Graphics2D) getGraphics();
        if (g2d == null) { // Not on screen: measured as it would be.
            g2d = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics();
            setRenderingHints(g2d);
        }
        try {
            buffer.lockRead();
        }
        catch (InterruptedException e) {
            g2d.dispose();
            return null;
        }
        try {
            final int totalChars = formatLine(line, shift, getMaxCols());
            return runAt(placeEndOfLine(g2d, line, totalChars), x);
        }
        finally {
            buffer.unlockRead();
            g2d.dispose();
        }
    }

    // The run at x on the index'th of the rows of list.
    private VirtualText.Run runAt(java.util.List<VirtualText> list, int index, int x) {
        for (VirtualText v : list) {
            if (index < v.rows().size())
                return runAt(place(v.rows().get(index), rowX(v)), x);
            index -= v.rows().size();
        }
        return null;
    }

    private static VirtualText.Run runAt(java.util.List<Placed> placed, int x) {
        for (Placed p : placed)
            if (x >= p.x() && x < p.x() + p.width())
                return p.run();
        return null;
    }

    // Where an image line's placements are measured from.
    public int getImageLineX() {
        return gutterWidth - shift * charWidth;
    }

    private void drawBackgroundForLine(Graphics2D g2d, Color backgroundColor, Line line, int y) {
        if (signs != null) {
            // The version control's marks, in place of j's own.
            g2d.setColor(backgroundColor);
            g2d.fillRect(0, y, getWidth(), line.getHeight());
            final Signs.Sign sign = signs.get(line);
            if (sign != null)
                drawSign(g2d, line, sign, backgroundColor, y, line.getHeight());
            // A picked change's line a brighter shade of its kind's; a
            // deletion's, the line beside it unchanged, a rule where its
            // lines were, as side by side draws it.
            if (sign != null && sign.picked() && sign.kind() == Signs.Kind.DELETED) {
                final int h = Math.max(1, UIScale.scale(1));
                g2d.setColor(ChangeColors.rule(backgroundColor, signColors[sign.kind().ordinal()]));
                g2d.fillRect(gutterWidth, sign.above() ? y : y + line.getHeight() - h, getWidth() - gutterWidth, h);
            } else if (sign != null && sign.picked()) {
                g2d.setColor(ChangeColors.picked(backgroundColor, signColors[sign.kind().ordinal()]));
                g2d.fillRect(gutterWidth, y, getWidth() - gutterWidth, line.getHeight());
            }
        } else if (enableChangeMarks && line.isModified()) {
            g2d.setColor(line.isSaved() ? savedChangeColor : changeColor);
            g2d.fillRect(0, y, changeMarkWidth, line.getHeight());
            g2d.setColor(backgroundColor);
            g2d.fillRect(changeMarkWidth, y, getWidth() - changeMarkWidth, line.getHeight());
        } else {
            g2d.setColor(backgroundColor);
            g2d.fillRect(0, y, getWidth(), line.getHeight());
        }
        final Color gutter = editor.getFormatter().getGutterBackground(line);
        if (gutter != null) {
            g2d.setColor(gutter);
            g2d.fillRect(0, y, gutterWidth, line.getHeight());
        }
        // A line the formatter shades, a code block's, unless it is the
        // caret's, which keeps its own.
        if (line != getCurrentLine()) {
            final Color shade = editor.getFormatter().getLineBackground(line);
            if (shade != null) {
                g2d.setColor(shade);
                g2d.fillRect(gutterWidth, y, getWidth() - gutterWidth, line.getHeight());
            }
            // A line a layer shades, the conflicts': the last owner's,
            // painted the same way, and with the same rule as above.
            final Color layered = shadeOf(line, false);
            if (layered != null) {
                g2d.setColor(layered);
                g2d.fillRect(gutterWidth, y, getWidth() - gutterWidth, line.getHeight());
            }
        }
    }

    // The background a layer gives line, or its text's color; null for none.
    private Color shadeOf(Line line, boolean foreground) {
        final VirtualTextLayer layer = editor.getBuffer().virtualTextIfAny();
        if (layer == null)
            return null;
        final List<VirtualText> shades = layer.on(line, VirtualText.Placement.BACKGROUND);
        if (shades.isEmpty())
            return null;
        final VirtualText last = shades.get(shades.size() - 1);
        return foreground ? last.foreground() : last.background();
    }

    // The formatter's rules across line's top, middle and bottom, over its
    // text.
    private void drawLineRules(Graphics2D g2d, Line line, int y) {
        final Formatter f = editor.getFormatter();
        if (editor.getDot() != null && f.caretHidesRules(line, editor.getDotLine()))
            return;
        final int h = Math.max(1, UIScale.scale(1));
        final Color middle = f.getMiddleRule(line);
        if (middle != null) {
            g2d.setColor(middle);
            g2d.fillRect(gutterWidth, y + (line.getHeight() - h) / 2, getWidth() - gutterWidth, h);
        }
        for (boolean bottom : new boolean[] { false, true }) {
            final Color c = f.getLineRule(line, bottom);
            if (c != null) {
                g2d.setColor(c);
                final int x = f.isLineRuleThroughGutter() ? 0 : gutterWidth;
                g2d.fillRect(x, bottom ? y + line.getHeight() - h : y, getWidth() - x, h);
            }
        }
    }

    // Whether line's sign is outlined as sign is, of the same kind and
    // list: one run.
    private boolean outlined(Line line, Signs.Sign sign) {
        final Signs.Sign s = line == null ? null : signs.get(line);
        return s != null
                && sign.otherList().equals(s.otherList())
                && s.kind() == sign.kind()
                && s.staged() == sign.staged();
    }

    // A bar beside a line added or changed, a triangle where lines were
    // deleted; dimmed halfway to the background when staged.
    private void drawSign(Graphics2D g2d, Line line, Signs.Sign sign, Color background, int y, int height) {
        Color color = signColors[sign.kind().ordinal()];
        if (sign.staged())
            color = DefaultTheme.blend(background, color, 0.5);
        g2d.setColor(color);
        // Another changelist's, outlined, as IntelliJ draws them: one
        // outline down a run of its lines, closed at its ends.
        if (sign.kind() != Signs.Kind.DELETED) {
            if (!sign.other()) {
                g2d.fillRect(0, y, changeMarkWidth, height);
                return;
            }
            final int right = Math.max(1, changeMarkWidth - 1);
            g2d.drawLine(0, y, 0, y + height - 1);
            g2d.drawLine(right, y, right, y + height - 1);
            if (!outlined(line.previous(), sign))
                g2d.drawLine(0, y, right, y);
            if (!outlined(line.next(), sign))
                g2d.drawLine(0, y + height - 1, right, y + height - 1);
            return;
        }
        final int size = Math.max(changeMarkWidth + 2, charHeight / 3);
        final int edge = sign.above() ? y : y + height;
        final int toward = sign.above() ? size : -size;
        if (sign.other())
            g2d.drawPolygon(new int[] { 0, size, 0 }, new int[] { edge, edge, edge + toward }, 3);
        else
            g2d.fillPolygon(new int[] { 0, size, 0 }, new int[] { edge, edge, edge + toward }, 3);
    }

    /**
     * The backgrounds the formatter gives runs of the line formatLine last
     * formatted, as inline code's: a rounded chip behind the text.
     */
    private void drawRunBackgrounds(Graphics2D g2d, int totalChars, int y) {
        final Formatter formatter = editor.getFormatter();
        int i = 0;
        while (i < totalChars) {
            final int start = i;
            final int format = formatArray[i];
            while (i < totalChars && formatArray[i] == format)
                ++i;
            if ((format & HIDDEN) != 0)
                continue;
            final Color color = formatter.getRunBackground(formatterFormat(format));
            if (color == null)
                continue;
            // Through the runs after it that share it.
            int end = i;
            while (end < totalChars
                    && ((formatArray[end] & HIDDEN) != 0
                            || color.equals(formatter.getRunBackground(formatterFormat(formatArray[end])))))
                ++end;
            while (end > i && (formatArray[end - 1] & HIDDEN) != 0)
                --end;
            final int x1 = gutterWidth + measureLine(g2d, textArray, start, formatArray);
            final int x2 = gutterWidth + measureLine(g2d, textArray, end, formatArray);
            fillChip(g2d, color, x1 - 1, y + 1, x2 - x1 + 2, charAscent + charDescent - 1);
            i = end;
        }
    }

    /** A rounded background, as a badge's or a chip's; antialiased, so its four corners round alike. */
    public static void fillChip(Graphics2D g, Color color, int x, int y, int width, int height) {
        final Graphics2D g2d = (Graphics2D) g.create();
        try {
            g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2d.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2d.setColor(color);
            g2d.fill(new RoundRectangle2D.Float(x, y, width, height, 5, 5));
        }
        finally {
            g2d.dispose();
        }
    }

    private void drawGutterText(Graphics g, Line line, int y) {
        int x = showChangeMarks ? changeMarkWidth : 0;
        final Annotation annotation = line.getAnnotation();
        final Color swatch = annotation == null ? editor.getFormatter().getGutterColor(line) : null;
        if (annotation != null) {
            g.setColor(editor.getFormatter().getColor(0));
            g.setFont(plainFont);
            g.drawChars(new char[] { annotation.getGutterChar() }, 0, 1, x, y + charAscent);
        } else if (editor.getBuffer().getFolds().isFolded(line)) {
            drawFoldMarker(g, x, y, true, gutterLine == line);
            drawFoldExtents(g, line, y, line.getHeight(), TEXT_ROW, true);
        } else if (swatch != null)
            drawSwatch(g, swatch, x, y);
        else if (showsOpenFold(line, foldMarkers) && isFoldStart(line)) {
            drawFoldMarker(g, x, y, false, hoverFold != null && hoverFold[0] == line);
            drawFoldExtents(g, line, y, line.getHeight(), TEXT_ROW, true);
        } else
            drawFoldExtents(g, line, y, line.getHeight(), TEXT_ROW, false);
        x += charWidth;
        if (showLineNumbers) {
            final String s = String.valueOf(line.lineNumber() + 1);
            final int pad = MAX_LINE_NUMBER_CHARS - s.length();
            if (pad >= 0) {
                x += pad * gutterCharWidth;
                g.setColor(lineNumberColor);
                g.setFont(gutterFont);
                g.drawString(s, x, y + charAscent);
            }
        }
        int left = gutterWidth - width(gutterColumns);
        for (GutterColumn column : gutterColumns) {
            column.paint((Graphics2D) g, line, left, y, line.getHeight(), line == topLine);
            left += column.width();
        }
    }

    // When open folds show their markers: "hover", "always" or "never".
    private String foldMarkers;
    private boolean mouseInGutter;
    // Where the mouse is in the gutter, or -1; and the line beside it, or
    // null, found again as the view scrolls or the text changes.
    private int gutterY = -1;
    private Line gutterLine;
    // The first and last lines of the open folds around the caret and
    // gutterLine, their extents drawn; or null.
    private Line[] caretFold;
    private Line[] hoverFold;
    // Mode.isFoldStart's answers and the folds around lines, until the
    // buffer or its folds change.
    private final Map<Line, Boolean> foldStarts = new IdentityHashMap<>();
    private final Map<Line, Line[]> foldsAround = new IdentityHashMap<>();
    private static final Line[] NO_FOLD = new Line[0];
    // How far above a line foldAround looks for the fold around it: after
    // an edit it looks again at each paint.
    static final int FOLD_AROUND_REACH = 2000;

    private Buffer foldStartsBuffer;
    private int foldStartsModCount;
    private int foldStartsFoldVersion;
    private Folds foldStartsFolds;

    // A fold extent's part in a line's rows: those over it, its text's,
    // those under it.
    private static final int ROWS_ABOVE = 0;
    private static final int TEXT_ROW = 1;
    private static final int ROWS_BELOW = 2;

    // Whether line's open fold shows its marker, markers the foldMarkers
    // preference: the caret's fold's does but with "never".
    private boolean showsOpenFold(Line line, String markers) {
        if ("never".equals(markers))
            return false;
        return "always".equals(markers) || mouseInGutter || caretFold != null && caretFold[0] == line;
    }

    private void forgetFoldsIfChanged() {
        final Buffer buffer = editor.getBuffer();
        if (buffer != foldStartsBuffer
                || buffer.getModCount() != foldStartsModCount
                || buffer.getFoldVersion() != foldStartsFoldVersion
                || buffer.getFolds() != foldStartsFolds) {
            foldStarts.clear();
            foldsAround.clear();
            foldStartsBuffer = buffer;
            foldStartsModCount = buffer.getModCount();
            foldStartsFoldVersion = buffer.getFoldVersion();
            foldStartsFolds = buffer.getFolds();
        }
    }

    /** Whether line heads a fold, open or closed, as its mode says. */
    public boolean isFoldStart(Line line) {
        forgetFoldsIfChanged();
        final Buffer buffer = editor.getBuffer();
        return foldStarts.computeIfAbsent(line, l -> buffer.getFolds().isFoldStart(buffer, l));
    }

    /**
     * The first and last lines of the innermost open fold around line, a
     * closing brace after it included; null if none, line heads a closed
     * one, or the fold starts more than FOLD_AROUND_REACH lines above.
     */
    Line[] foldAround(Line line) {
        forgetFoldsIfChanged();
        final Line[] known = foldsAround.get(line);
        if (known != null)
            return known == NO_FOLD ? null : known;
        final Line[] found =
                FoldCommands.foldAround(editor.getBuffer(), line, false, FOLD_AROUND_REACH, this::isFoldStart);
        foldsAround.put(line, found != null ? found : NO_FOLD);
        return found;
    }

    // The hovered line and the caret's and its folds, again after a move,
    // a scroll, an edit or a fold; the gutter repainted when one changed.
    private void updateFoldExtents() {
        final Buffer buffer = editor.getBuffer();
        final boolean shown = !"never".equals(foldMarkers);
        forgetFoldsIfChanged();
        final Line hovered = gutterY >= 0 ? lineBesideY(gutterY) : null;
        final Line[] caret = shown && editor.getDot() != null ? foldAround(editor.getDotLine()) : null;
        final Line[] hover = shown && hovered != null ? foldAround(hovered) : null;
        // A closed fold's marker brightens beside the mouse, its fold null.
        final Folds folds = buffer.getFolds();
        final boolean closedChanged = hovered != gutterLine
                && (hovered != null && folds.isFolded(hovered) || gutterLine != null && folds.isFolded(gutterLine));
        gutterLine = hovered;
        if (closedChanged || !sameFold(caret, caretFold) || !sameFold(hover, hoverFold)) {
            caretFold = caret;
            hoverFold = hover;
            repaintGutter();
        }
    }

    // The line whose row is at y, or null below the last.
    private Line lineBesideY(int y) {
        int top = -pixelsAboveTopLine;
        for (Line line = topLine; line != null && top <= y; line = line.nextVisible()) {
            top += rowHeight(line);
            if (y < top)
                return line;
        }
        return null;
    }

    private static boolean sameFold(Line[] a, Line[] b) {
        return a == null ? b == null : b != null && a[0] == b[0] && a[1] == b[1];
    }

    // Draws the caret's and the hovered fold's extents in one of line's
    // rows, as a thin line down the fold column from the marker to the
    // fold's last line; the hovered one's brighter. marked: the marker of
    // a fold line heads is drawn in the row, so no other fold's passes it.
    private void drawFoldExtents(Graphics g, Line line, int top, int height, int row, boolean marked) {
        if (caretFold != null && !sameFold(caretFold, hoverFold))
            drawFoldExtent(g, caretFold, line, top, height, row, marked, lineNumberColor);
        if (hoverFold != null)
            drawFoldExtent(g, hoverFold, line, top, height, row, marked, hoverFoldColor());
    }

    private void drawFoldExtent(
            Graphics g,
            Line[] fold,
            Line line,
            int top,
            int height,
            int row,
            boolean marked,
            Color color) {
        final int n = line.lineNumber();
        final int first = fold[0].lineNumber();
        final int last = fold[1].lineNumber();
        if (n < first || n > last || row == ROWS_ABOVE && n == first || row == ROWS_BELOW && n == last)
            return;
        if (row == TEXT_ROW && marked && n != first && n != last)
            return;
        final int x = (showChangeMarks ? changeMarkWidth : 0) + charWidth / 2;
        int y1 = top;
        int y2 = top + height;
        if (row == TEXT_ROW && n == first)
            y1 = top + (charAscent + charDescent + foldMarkerSize()) / 2;
        g.setColor(color);
        if (row == TEXT_ROW && n == last && marked) {
            // Down to the marker the last line has of its own.
            g.drawLine(x, y1, x, top + (charAscent + charDescent - foldMarkerSize()) / 2);
        } else if (row == TEXT_ROW && n == last) {
            // Down to the middle of the last line, then a tick toward the text.
            y2 = top + (charAscent + charDescent) / 2;
            g.drawLine(x, y1, x, y2);
            g.drawLine(x, y2, x + charWidth / 2, y2);
        } else
            g.drawLine(x, y1, x, y2 - 1);
    }

    // The fold markers' and extent's color where the mouse is: between the
    // line numbers' and the text's.
    private Color hoverFoldColor() {
        return DefaultTheme.blend(lineNumberColor, editor.getFormatter().getColor(0), 0.4);
    }

    // The chevron's height and width.
    private int foldMarkerSize() {
        return Math.min(charHeight, 2 * charWidth);
    }

    /** Whether a change mark is drawn beside line at x, to click for its change. */
    public boolean isChangeMarkAt(int x, Line line) {
        final Buffer buffer = editor.getBuffer();
        if (line == null || !buffer.getBooleanProperty(Property.SHOW_CHANGE_MARKS) || x >= Math.max(changeMarkWidth, 4))
            return false;
        final Signs signs = buffer.getSigns();
        return signs != null ? signs.get(line) != null : !buffer.isNewFile() && line.isModified();
    }

    /**
     * Whether a fold marker is drawn beside line at x, in the gutter's fold
     * column: a closed fold's always, an open one's as foldMarkers says.
     */
    public boolean isFoldMarkerAt(int x, Line line) {
        if (line == null || line.getAnnotation() != null)
            return false;
        final Buffer buffer = editor.getBuffer();
        final int column = buffer.getBooleanProperty(Property.SHOW_CHANGE_MARKS) ? changeMarkWidth : 0;
        if (x < column || x >= column + charWidth)
            return false;
        if (editor.getBuffer().getFolds().isFolded(line))
            return true;
        // As painted, so what is clickable is what is drawn.
        final String shown = foldMarkers != null ? foldMarkers : buffer.getStringProperty(Property.FOLD_MARKERS);
        return showsOpenFold(line, shown) && isFoldStart(line);
    }

    /**
     * The mouse came into or left the gutter, which shows open folds'
     * markers while it is there, or moved in it to y; the fold of the line
     * beside it shows its marker and extent brighter.
     */
    public void setMouseInGutter(boolean b, int y) {
        gutterY = b ? y : -1;
        if (b != mouseInGutter) {
            mouseInGutter = b;
            if ("hover".equals(editor.getBuffer().getStringProperty(Property.FOLD_MARKERS)))
                repaintGutter();
        }
        updateFoldExtents();
    }

    // The tree's chevron, from expanded.svg or collapsed.svg, in the line
    // numbers' color, or brighter where the mouse is: pointing right at a
    // closed fold, down at an open one.
    private void drawFoldMarker(Graphics g, int x, int y, boolean closed, boolean hovered) {
        final Graphics2D g2d = (Graphics2D) g.create();
        try {
            g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2d.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            final float size = foldMarkerSize();
            final float k = size / 16f;
            g2d.translate(x + charWidth / 2f - 8 * k, y + (charAscent + charDescent - size) / 2f);
            g2d.scale(k, k);
            final Path2D.Float p = new Path2D.Float();
            if (closed) {
                p.moveTo(6.5f, 4.5f);
                p.lineTo(10f, 8f);
                p.lineTo(6.5f, 11.5f);
            } else {
                p.moveTo(4.5f, 6.5f);
                p.lineTo(8f, 10f);
                p.lineTo(11.5f, 6.5f);
            }
            g2d.setColor(hovered ? hoverFoldColor() : lineNumberColor);
            g2d.setStroke(
                new java.awt.BasicStroke(closed ? 1.6f : 1.2f,
                        java.awt.BasicStroke.CAP_ROUND,
                        java.awt.BasicStroke.JOIN_ROUND));
            g2d.draw(p);
        }
        finally {
            g2d.dispose();
        }
    }

    /**
     * A small square of color in the gutter's first column, outlined in the
     * text's color so that one like the background still shows.
     */
    private void drawSwatch(Graphics g, Color color, int x, int y) {
        final int size = Math.max(4, Math.min(charWidth, charAscent) - 2);
        final int left = x + (charWidth - size) / 2;
        final int top = y + (charAscent + charDescent - size) / 2;
        g.setColor(color);
        g.fillRect(left, top, size, size);
        g.setColor(editor.getFormatter().getColor(0)); // Default text color.
        g.drawRect(left, top, size - 1, size - 1);
    }

    private void drawGutterBorder(Graphics g) {
        final int x = gutterBorderX();
        g.setColor(gutterBorderColor);
        g.drawLine(x, 0, x, getHeight());
    }

    private void drawGutterBorder(Graphics g, int y, int height) {
        final int x = gutterBorderX();
        g.setColor(gutterBorderColor);
        g.drawLine(x, y, x, y + height);
    }

    // Where the gutter's border is laid out: beside the text, the gutter's
    // left edge when it shows at the right.
    private int gutterBorderX() {
        return gutterOnRight() ? 0 : getGutterWidth(editor.getBuffer()) - 4;
    }

    // Returns width in pixels.
    public static final int getGutterWidth(Buffer buffer) {
        return getGutterWidth(
            buffer.getBooleanProperty(Property.SHOW_CHANGE_MARKS),
            buffer.getBooleanProperty(Property.SHOW_LINE_NUMBERS)) + width(buffer.getGutterColumns());
    }

    // The columns' width together.
    private static int width(List<GutterColumn> columns) {
        int width = 0;
        for (GutterColumn column : columns)
            width += column.width();
        return width;
    }

    // Returns width in pixels.
    private static final int getGutterWidth(boolean showChangeMarks, boolean showLineNumbers) {
        int width = charWidth;
        if (showChangeMarks)
            width += changeMarkWidth;
        if (showLineNumbers)
            width += MAX_LINE_NUMBER_CHARS * gutterCharWidth + 5;
        return width;
    }

    /**
     * The column of the caret on this line, if a ligature there should be
     * broken apart so the character under the caret is legible, otherwise -1.
     *
     * <p>Deliberately independent of the blink state: a ligature that came and
     * went with the caret would flicker.
     */
    private int caretBreakCol(Line line, int totalChars) {
        if (!ligatures)
            return -1;
        if (line != editor.getDotLine())
            return -1;
        if (editor.getMark() != null)
            return -1;
        return (caretCol > 0 && caretCol < totalChars) ? caretCol : -1;
    }

    /**
     * Glyphs for textArray[start, limit).
     *
     * <p>createGlyphVector is a bare cmap lookup: no ligatures, no kerning.
     * layoutGlyphVector runs the font's OpenType tables through HarfBuzz,
     * which is what turns "->" into an arrow. Substitution is confined to
     * [start, limit), so splitting a run breaks the ligature at that point
     * without moving anything -- drawText relies on that to let the caret sit
     * inside a ligature.
     */
    private static GlyphVector glyphs(Font font, FontRenderContext frc, char[] textArray, int start, int limit) {
        if (ligatures)
            return font.layoutGlyphVector(frc, textArray, start, limit, Font.LAYOUT_LEFT_TO_RIGHT);
        char[] chars = new char[limit - start];
        System.arraycopy(textArray, start, chars, 0, limit - start);
        return font.createGlyphVector(frc, chars);
    }

    // A raw control character shown as a picture: C0 except tab, and DEL.
    static boolean isControlCell(char c) {
        return (c < 0x20 && c != '\t') || c == 0x7F;
    }

    // Box drawing drawn as geometry, not font glyphs: see BoxDrawing. A box
    // cell takes one fixed cell, like a control, so every measurement agrees.
    static boolean isBoxCell(char c) {
        return BoxDrawing.isBox(c);
    }

    private void drawBoxCell(Graphics2D g2d, char c, double x, int y) {
        BoxDrawing.draw(g2d, c, (int) Math.round(x), y, controlAdvance(), charHeight);
    }

    // The picture for a control: U+2400 + code, DEL as U+2421.
    static char pictureFor(char c) {
        return c == 0x7F ? '\u2421' : (char) (0x2400 + c);
    }

    // A control takes one fixed plain-font cell, whatever the picture's
    // natural advance, so the caret and every measurement agree.
    private static int controlAdvance() {
        return charWidth > 0 ? charWidth : spaceWidth;
    }

    // Per font, per control: whether the picture draws, and its advance.
    // Built once per font, cleared when the fonts change.
    private static final Map<Font, ControlGlyph[]> controlGlyphs = new HashMap<>();

    private static final class ControlGlyph {
        final boolean available;
        final float advance;

        ControlGlyph(boolean available, float advance) {
            this.available = available;
            this.advance = advance;
        }
    }

    private static ControlGlyph controlGlyph(Font font, char control) {
        ControlGlyph[] byCode = controlGlyphs.computeIfAbsent(font, f -> new ControlGlyph[0x80]);
        ControlGlyph glyph = byCode[control];
        if (glyph == null) {
            final char picture = pictureFor(control);
            final boolean available = font.canDisplay(picture);
            final float advance = available
                    ? (float) glyphs(
                        font,
                        Utilities.getFontMetrics(font).getFontRenderContext(),
                        new char[] { picture },
                        0,
                        1).getLogicalBounds().getWidth()
                    : 0f;
            glyph = new ControlGlyph(available, advance);
            byCode[control] = glyph;
        }
        return glyph;
    }

    // Test seam: treat control as undrawable in font, so the outlined-box
    // fallback is exercised without depending on which fonts are installed.
    static void forceControlFallback(Font font, char control) {
        controlGlyphs.computeIfAbsent(font, f -> new ControlGlyph[0x80])[control] = new ControlGlyph(false, 0f);
    }

    // Test seam: drop the per-font glyph cache so a test starts clean and
    // a forced fallback in one test cannot leak into the next.
    static void clearControlGlyphCache() {
        controlGlyphs.clear();
    }

    // Reused for drawing one picture glyph; painting is single-threaded.
    private static final char[] PICTURE_BUF = new char[1];

    // Draws control's picture, or an outlined box where the font lacks it,
    // centered and clipped to the one-cell box at (x, y).
    private void drawControlCell(Graphics2D g2d, char control, double x, int y, int style, Color color) {
        final int cell = controlAdvance();
        final int left = (int) Math.floor(x);
        final int base = baseline(y, style);
        final Font font = fontFor(style);
        final ControlGlyph glyph = controlGlyph(font, control);
        if (!glyph.available) {
            g2d.setColor(color);
            g2d.drawRect(left + 1, base - charAscent + 1, cell - 2, charAscent + charDescent - 2);
            return;
        }
        PICTURE_BUF[0] = pictureFor(control);
        final double gx = x + (cell - glyph.advance) / 2.0;
        final Shape oldClip = g2d.getClip();
        g2d.clip(new Rectangle(left, y, cell, charHeight));
        g2d.setColor(color);
        g2d.setFont(font);
        g2d.drawChars(PICTURE_BUF, 0, 1, (int) Math.round(gx), base);
        g2d.setClip(oldClip);
    }

    // The color a control picture is drawn in: specialChar, or the text's
    // own if a theme has not set it.
    private static Color specialCharColor(Formatter formatter) {
        final Color c = formatter.getFormatTable().resolveColor("specialChar", true);
        return c != null ? c : colorOf(formatter, 0);
    }

    // The subtle background behind each control cell, painted before the
    // search, selection and bracket highlights so those still show over it.
    // Walks the line as drawText does, so the cells line up with the glyphs.
    private void drawControlShades(Graphics2D g2d, int totalChars, int y, int breakCol) {
        // Normal lines have no controls: skip before any color work.
        boolean any = false;
        for (int c = 0; c < totalChars; c++)
            if (isControlCell(textArray[c])) {
                any = true;
                break;
            }
        if (!any)
            return;
        final Formatter formatter = editor.getFormatter();
        final Color shade = formatter.getControlBackground();
        if (shade == null)
            return;
        final FontRenderContext frc = g2d.getFontRenderContext();
        double x = gutterWidth;
        int i = 0;
        while (i < totalChars) {
            final int format = formatArray[i];
            if ((format & (HIDDEN | BAR)) == HIDDEN) {
                ++i;
                continue;
            }
            if (isControlCell(textArray[i])) {
                g2d.setColor(shade);
                g2d.fillRect((int) Math.floor(x), y, controlAdvance(), charAscent + charDescent);
                x += controlAdvance();
                ++i;
                continue;
            }
            if (isBoxCell(textArray[i])) {
                // No shade, but the same fixed cell drawText gives it, so
                // the walk stays aligned with where the glyphs land.
                x += controlAdvance();
                ++i;
                continue;
            }
            // Mirror drawText's run boundaries, so an endsOnColumn run's
            // share of the whole width lines up with where it is drawn.
            final boolean onColumn = formatter.endsOnColumn(formatterFormat(format));
            final int start = i;
            do {
                ++i;
            } while (i < totalChars
                    && formatArray[i] == format
                    && !isControlCell(textArray[i])
                    && !isBoxCell(textArray[i])
                    && (i != breakCol || onColumn));
            final Font font = fontFor(formatter.getStyle(formatterFormat(format)));
            GlyphVector gv = glyphs(font, frc, textArray, start, i);
            x += runWidth(formatter, format, gv, frc, textArray, formatArray, x - gutterWidth, start, i);
        }
    }

    // Reused per paint for the marks of a run: the x of each cell of the
    // run being walked, and the mark glyphs of its longest marked span.
    // Painting is single-threaded.
    private double[] cellX;
    private char[] markText;

    // Reused for drawing one mark glyph; painting is single-threaded.
    private static final char[] MARK_BUF = new char[1];

    /**
     * Draws the whitespace marks of line, whose cells are in textArray
     * from column shift. Walks the line as drawControlShades does, so a
     * mark's x is where the cell's glyph lands whatever the font. Called
     * after drawText, so marks show over the selection and the current
     * line's background, as nvim's do.
     */
    private void drawWhitespaceMarkers(
            Graphics2D g2d,
            Line line,
            int totalChars,
            int y,
            int breakCol) {
        if (whitespaceStyle == null)
            return;
        final byte[] marks = marksFor(line, totalChars);
        final int eolKind = whitespaceStyle.eol() != 0 ? WhitespaceStyle.EOL : 0;
        boolean any = eolKind != 0;
        for (int k = 0; !any && k < totalChars; k++)
            any = marks[k] != 0;
        if (!any)
            return;
        final Formatter formatter = editor.getFormatter();
        final FontRenderContext frc = g2d.getFontRenderContext();
        final Color color = whitespaceMarkColor;
        double x = gutterWidth;
        int i = 0;
        while (i < totalChars) {
            final int format = formatArray[i];
            // Control and box cells before the HIDDEN test, as drawText
            // takes them in that order: a control takes its cell unless
            // hidden with no bar, a box cell always takes one.
            if (isControlCell(textArray[i])) {
                if ((format & (HIDDEN | BAR)) != HIDDEN) {
                    if (marks[i] != 0)
                        drawMark(g2d, whitespaceGlyphs[marks[i]], x, y,
                                formatter.getStyle(formatterFormat(format)), controlAdvance(), color);
                    x += controlAdvance();
                }
                ++i;
                continue;
            }
            if (isBoxCell(textArray[i])) {
                x += controlAdvance();
                ++i;
                continue;
            }
            if ((format & (HIDDEN | BAR)) == HIDDEN) {
                ++i;
                continue;
            }
            // Mirror drawText's run boundaries, so an endsOnColumn run's
            // share of the whole width lines up with where it is drawn.
            final boolean onColumn = formatter.endsOnColumn(formatterFormat(format));
            final int start = i;
            do {
                ++i;
            } while (i < totalChars
                    && formatArray[i] == format
                    && !isControlCell(textArray[i])
                    && !isBoxCell(textArray[i])
                    && (i != breakCol || onColumn));
            final int style = formatter.getStyle(formatterFormat(format));
            final Font font = fontFor(style);
            GlyphVector gv = glyphs(font, frc, textArray, start, i);
            boolean anyMark = false;
            for (int k = start; !anyMark && k < i; k++)
                anyMark = marks[k] != 0;
            if (anyMark) {
                // Where each cell of the run begins, ligature glyphs
                // included: one glyph over several characters shares its
                // advance among them, so a mark inside one still lands
                // where its cell is. One more position than glyphs gives
                // the run's total width, the end of its last cell.
                final int glyphs = gv.getNumGlyphs();
                final float[] positions = gv.getGlyphPositions(0, glyphs + 1, null);
                if (cellX == null || cellX.length < i - start + 1)
                    cellX = new double[textArray.length + 1];
                for (int g = 0; g < glyphs; g++) {
                    final int c0 = gv.getGlyphCharIndex(g);
                    final int c1 = g + 1 < glyphs ? gv.getGlyphCharIndex(g + 1) : i - start;
                    final double gx = positions[g * 2];
                    final double w = (positions[(g + 1) * 2] - gx) / (c1 - c0);
                    for (int c = c0; c < c1; c++)
                        cellX[c] = gx + (c - c0) * w;
                }
                // A run's marks are drawn as one shaped string, so a
                // font that ligates the mark glyphs ligates them here
                // too, the way it ligates text. The shaped glyphs are
                // clipped to the span of the cells they mark: a
                // ligature joins its neighbors inside those cells and
                // can never push a later mark off its own cell.
                if (markText == null || markText.length < i - start)
                    markText = new char[textArray.length];
                int k = start;
                while (k < i) {
                    // A kind whose glyph the font lacks resolves to 0,
                    // and a tab with no fill glyph marks its fill cells
                    // with nothing to draw: either one ends the span, so
                    // no empty glyph is ever shaped into the run.
                    if (marks[k] == 0 || whitespaceGlyphs[marks[k]] == 0) {
                        ++k;
                        continue;
                    }
                    final int first = k - start;
                    int n = 0;
                    do {
                        markText[n++] = whitespaceGlyphs[marks[k]];
                        ++k;
                    } while (k < i && marks[k] != 0 && whitespaceGlyphs[marks[k]] != 0);
                    final double x1 = k < i ? cellX[k - start] : positions[glyphs * 2];
                    drawMarkRun(g2d, font, frc, markText, n, cellX, first, x + cellX[first], x + x1, y, style, color);
                }
            }
            x += runWidth(formatter, format, gv, frc, textArray, formatArray, x - gutterWidth, start, i);
        }
        // The cell past the line's last character, when it is on screen:
        // where the walk ended, or, with nothing drawn, where it would
        // have been. A line truncated at maxCols ends short of its own
        // end, and then the mark is not drawn.
        if (eolKind != 0 && editor.getBuffer().getCol(line, line.length()) - shift <= totalChars) {
            final double eolX = totalChars > 0
                    ? x
                    : gutterWidth + (editor.getBuffer().getCol(line, line.length()) - shift) * spaceWidth;
            drawMark(g2d, whitespaceGlyphs[eolKind], eolX, y, TextStyle.PLAIN, controlAdvance(), color);
        }
    }

    /**
     * The mark for each cell of line as laid out in textArray: cell i is
     * column shift + i, and 0 means no mark. The raw line is walked once,
     * tracking columns the way colorBrackets does, so tab spans and the
     * trailing run survive the detabbing.
     */
    byte[] marksFor(Line line, int totalChars) {
        final WhitespaceStyle style = whitespaceStyle;
        if (style == null)
            return new byte[totalChars];
        final int tabWidth = editor.getBuffer().getTabWidth();
        final int length = line.length();
        // The first offset of the line's run of trailing spaces and tabs.
        int trailStart = length;
        while (trailStart > 0) {
            final char c = line.charAt(trailStart - 1);
            if (c != ' ' && c != '\t')
                break;
            --trailStart;
        }
        final byte[] marks = new byte[totalChars];
        int col = 0;
        int i = 0;
        while (i < length) {
            final char c = line.charAt(i);
            if (c == '\t' && tabWidth > 0) {
                final int span = tabWidth - col % tabWidth;
                final boolean trail = i >= trailStart && style.trail() != 0;
                final byte first = (byte) (trail ? WhitespaceStyle.TRAIL : WhitespaceStyle.TAB);
                final byte fill = (byte) (trail ? WhitespaceStyle.TRAIL : WhitespaceStyle.FILL);
                for (int k = 0; k < span; k++) {
                    final int cell = col + k - shift;
                    if (cell >= 0 && cell < totalChars)
                        // The first visible cell of a tab scrolled half
                        // off the left takes the tab's mark, not the fill.
                        marks[cell] = (k == 0 || col + k == shift) ? first : fill;
                }
                col += span;
                ++i;
                continue;
            }
            if (c == ' ') {
                final int cell = col - shift;
                if (cell >= 0 && cell < totalChars) {
                    if (i >= trailStart) {
                        if (style.trail() != 0)
                            marks[cell] = WhitespaceStyle.TRAIL;
                    } else if (style.space() != 0)
                        marks[cell] = WhitespaceStyle.SPACE;
                }
            }
            ++col;
            ++i;
        }
        // Concealed markup takes no mark.
        for (int k = 0; k < totalChars; k++)
            if ((formatArray[k] & HIDDEN) != 0)
                marks[k] = 0;
        return marks;
    }

    /**
     * Test seam: the marks of line as it would be laid out from column 0,
     * after a paint has set the display's style: the drawn glyph per cell,
     * 0 for none.
     */
    synchronized char[] whitespaceMarksForTest(Line line) {
        final int total = formatLine(line, 0, textArray.length);
        final byte[] kinds = marksFor(line, total);
        final char[] glyphs = new char[total];
        if (whitespaceGlyphs != null)
            for (int k = 0; k < total; k++)
                glyphs[k] = kinds[k] == 0 ? 0 : whitespaceGlyphs[kinds[k]];
        return glyphs;
    }

    /**
     * The kind of mark for the cell at absolute column col of line, or 0:
     * the classifier for one cell, for the caret, which cannot keep the
     * array. Kinds, not glyphs, so two kinds sharing a glyph still draw
     * their own fallback.
     */
    int markAt(Line line, int col) {
        final WhitespaceStyle style = whitespaceStyle;
        if (style == null)
            return 0;
        final Buffer buffer = editor.getBuffer();
        final int length = line.length();
        final int endCol = buffer.getCol(line, length);
        if (col >= endCol)
            return col == endCol && style.eol() != 0 ? WhitespaceStyle.EOL : 0;
        final int tabWidth = buffer.getTabWidth();
        int trailStart = length;
        while (trailStart > 0) {
            final char c = line.charAt(trailStart - 1);
            if (c != ' ' && c != '\t')
                break;
            --trailStart;
        }
        int c0 = 0;
        int i = 0;
        while (i < length) {
            final char c = line.charAt(i);
            if (c == '\t' && tabWidth > 0) {
                final int span = tabWidth - c0 % tabWidth;
                if (col < c0 + span) {
                    final boolean trail = i >= trailStart && style.trail() != 0;
                    if (col == c0 || (c0 < shift && col == shift))
                        return trail ? WhitespaceStyle.TRAIL : WhitespaceStyle.TAB;
                    return trail ? WhitespaceStyle.TRAIL : WhitespaceStyle.FILL;
                }
                c0 += span;
                ++i;
                continue;
            }
            if (col == c0) {
                if (c != ' ')
                    return 0;
                if (i >= trailStart)
                    return style.trail() != 0 ? WhitespaceStyle.TRAIL : 0;
                return style.space() != 0 ? WhitespaceStyle.SPACE : 0;
            }
            ++c0;
            ++i;
        }
        return 0;
    }

    // One mark glyph in its cell of the given width at (x, y), clipped to
    // the cell like a control's picture, on the run's baseline so small
    // text's mark sits with its text. The glyph is already resolved: a
    // kind the font lacks took its ASCII fallback when the paint began.
    private void drawMark(Graphics2D g2d, char mark, double x, int y, int style, int width, Color color) {
        if (mark == 0)
            return;
        final int left = (int) Math.round(x);
        if (left < gutterWidth || left + width > getWidth())
            return;
        final Shape oldClip = g2d.getClip();
        g2d.clip(new Rectangle(left, y, width, charHeight));
        g2d.setColor(color);
        g2d.setFont(plainFont);
        MARK_BUF[0] = mark;
        g2d.drawChars(MARK_BUF, 0, 1, left, baseline(y, style));
        g2d.setClip(oldClip);
    }

    // One run's marked span as a single shaped string, the same
    // layoutGlyphVector call text takes, so a font that ligates the
    // mark glyphs ligates them here too. When no ligature formed, each
    // glyph is moved onto its own cell: a mark glyph is not the width
    // of the space it stands for, and a proportional font would drift.
    // The glyphs are clipped to the span of the cells they mark, so a
    // ligature joins its neighbors inside those cells and never pushes
    // a later mark off its own cell.
    private void drawMarkRun(
            Graphics2D g2d,
            Font font,
            FontRenderContext frc,
            char[] marks,
            int n,
            double[] cellX,
            int first,
            double x0,
            double x1,
            int y,
            int style,
            Color color) {
        final int left = (int) Math.round(x0);
        final int width = Math.max(1, (int) Math.round(x1 - x0));
        if (left + width < gutterWidth || left > getWidth())
            return;
        GlyphVector gv =
                ligatures
                        ? font.layoutGlyphVector(frc, marks, 0, n, Font.LAYOUT_LEFT_TO_RIGHT)
                        : font.createGlyphVector(frc, java.util.Arrays.copyOf(marks, n));
        if (gv.getNumGlyphs() == n) {
            final java.awt.geom.Point2D.Double at = new java.awt.geom.Point2D.Double();
            for (int j = 1; j < n; j++) {
                at.x = cellX[first + j] - cellX[first];
                at.y = 0;
                gv.setGlyphPosition(j, at);
            }
        }
        final Shape oldClip = g2d.getClip();
        g2d.clip(new Rectangle(left, y, width, charHeight));
        g2d.setColor(color);
        g2d.drawGlyphVector(gv, left, baseline(y, style));
        g2d.setClip(oldClip);
    }

    /**
     * @param breakCol a column at which to end a run even though the format
     *     has not changed, so that a ligature straddling it comes apart, or -1
     *     for none. Used to show the caret's own character inside a ligature.
     * @param textColor the whole line's color in place of its formats', or null
     */
    private void drawText(
            Graphics2D g2d,
            char[] textArray,
            int length,
            int[] formatArray,
            int y,
            int breakCol,
            Color textColor) {
        int i = 0;
        double x = gutterWidth;
        final Formatter formatter = editor.getFormatter();
        while (i < length) {
            int format = formatArray[i];
            int start = i;
            if (isControlCell(textArray[start])) {
                // One fixed plain-font cell, isolated from the shaped run:
                // its picture, or a box where the font lacks it. Consume
                // only the control, so the text after it is still drawn.
                if ((format & BAR) != 0) {
                    g2d.setColor(colorOf(formatter, format));
                    g2d.fillRect((int) x + 1, y, 2, charHeight);
                }
                if ((format & HIDDEN) == 0) {
                    final int style = formatter.getStyle(formatterFormat(format));
                    final Color color =
                            textColor != null && (format & HOVER) == 0 ? textColor : specialCharColor(formatter);
                    drawControlCell(g2d, textArray[start], x, y, style, color);
                }
                if ((format & HIDDEN) == 0 || (format & BAR) != 0)
                    x += controlAdvance();
                ++i;
                continue;
            }
            ++i;
            if (isBoxCell(textArray[i - 1])) {
                // Geometry, not glyphs: the arms reach the cell edges, so
                // bars join across rows and junctions meet at the center.
                g2d.setColor(colorOf(formatter, format));
                drawBoxCell(g2d, textArray[i - 1], x, y);
                x += controlAdvance();
                continue;
            }
            // A run that ends on its column is never broken: its width is the whole run's.
            final boolean onColumn = formatter.endsOnColumn(formatterFormat(format));
            while (i < length
                    && formatArray[i] == format
                    && (i != breakCol || onColumn)
                    && !isControlCell(textArray[i])
                    && !isBoxCell(textArray[i]))
                ++i;
            if ((format & BAR) != 0) {
                // The full height of the line, so that a quote's bars join
                // from line to line.
                g2d.setColor(colorOf(formatter, format));
                g2d.fillRect((int) x + 1, y, 2, charHeight);
            }
            if ((format & (HIDDEN | BAR)) == HIDDEN)
                continue; // No room at all.
            // A layer's color for the whole line, but for a link under the mouse.
            g2d.setColor(textColor != null && (format & HOVER) == 0 ? textColor : colorOf(formatter, format));
            final int style = formatter.getStyle(formatterFormat(format));
            final Font font = fontFor(style);
            GlyphVector gv = glyphs(font, g2d.getFontRenderContext(), textArray, start, i);
            final double width = runWidth(
                formatter,
                format,
                gv,
                g2d.getFontRenderContext(),
                textArray,
                formatArray,
                x - gutterWidth,
                start,
                i);
            final int base = baseline(y, style);
            if ((format & HIDDEN) != 0) {
                x += width; // The bar in the character's room.
                continue;
            }
            // A format may ask for its own background, drawn under the
            // run: an error cell's light red, say.
            final Color runBackground = formatter.getBackground(formatterFormat(format));
            if (runBackground != null) {
                g2d.setColor(runBackground);
                g2d.fillRect((int) x, y, (int) Math.ceil(width), charHeight);
                g2d.setColor(textColor != null && (format & HOVER) == 0 ? textColor : colorOf(formatter, format));
            }
            if ((style & TextStyle.BOLD) != 0) {
                if (boldFont == plainFont) {
                    if (underlineBold)
                        g2d.drawLine((int) x, base + 1, (int) (x + width), base + 1);
                    else
                        g2d.drawGlyphVector(gv, (int) x + 1, base);
                } else if (emulateBold)
                    g2d.drawGlyphVector(gv, (float) x + 1, base);
            }
            if (formatter.getUnderline(formatterFormat(format)) || (format & HOVER) != 0)
                g2d.drawLine((int) x, base + 1, (int) (x + width), base + 1);
            if ((style & TextStyle.STRIKETHROUGH) != 0) {
                // Through the middle of the lower case letters.
                final int strikeY = base - strikethroughRise(style);
                g2d.drawLine((int) x, strikeY, (int) (x + width), strikeY);
            }
            g2d.drawGlyphVector(gv, (float) x, base);
            x += width;
        }
    }

    private int measureLine(Graphics2D g2d, char[] textArray, int length, int[] formatArray) {
        if (length == 0)
            return 0;
        final int limit = Math.min(length, textArray.length);
        double totalWidth = 0;
        int i = 0;
        Formatter formatter = editor.getFormatter();
        // Without graphics, as a display not yet shown, the font's own.
        final FontRenderContext frc =
                g2d != null ? g2d.getFontRenderContext() : Utilities.getFontMetrics(plainFont).getFontRenderContext();
        while (i < limit) {
            int format = formatArray[i];
            int startCol = i;
            if (isControlCell(textArray[startCol])) {
                // Consume the control before any continue, so a hidden
                // one cannot spin the loop. It takes a cell unless hidden
                // with no bar, as drawText leaves it no room.
                if ((format & (HIDDEN | BAR)) != HIDDEN)
                    totalWidth += controlAdvance();
                ++i;
                continue;
            }
            if (isBoxCell(textArray[startCol])) {
                // One fixed cell, as drawText draws it.
                totalWidth += controlAdvance();
                ++i;
                continue;
            }
            while (i < limit && formatArray[i] == format && !isControlCell(textArray[i]) && !isBoxCell(textArray[i]))
                ++i;
            if ((format & (HIDDEN | BAR)) == HIDDEN)
                continue;
            final Font font = fontFor(formatter.getStyle(formatterFormat(format)));
            GlyphVector gv = glyphs(font, frc, textArray, startCol, i);
            totalWidth += runWidth(formatter, format, gv, frc, textArray, formatArray, totalWidth, startCol, i);
        }
        return (int) totalWidth;
    }

    // The width of a run from start to end, which begins at x: its glyphs',
    // or for one that ends on its column, its share of the whole run's, which
    // ends where the text up to it would all plain, a space's at least. The
    // share is even across its columns, so that no one column takes it all.
    private double runWidth(
            Formatter formatter,
            int format,
            GlyphVector gv,
            FontRenderContext frc,
            char[] textArray,
            int[] formatArray,
            double x,
            int start,
            int end) {
        if (!formatter.endsOnColumn(formatterFormat(format)))
            return gv.getLogicalBounds().getWidth();
        int runEnd = end;
        while (runEnd < formatArray.length && formatArray[runEnd] == format)
            ++runEnd;
        final double whole = Math.max(plainWidth(frc, textArray, runEnd) - x, spaceWidth);
        return whole * (end - start) / (runEnd - start);
    }

    // The last plain width measured, as a line is measured over and over by
    // the caret and clicks.
    private String plainText;
    private FontRenderContext plainFrc;
    private double plainTextWidth;

    // How wide textArray's first end characters are in the plain font. A
    // control or box cell takes its fixed cell, not its glyph's advance, so
    // that an endsOnColumn run's share agrees with how the cell is drawn.
    private double plainWidth(FontRenderContext frc, char[] textArray, int end) {
        for (int c = 0; c < end; c++)
            if (isControlCell(textArray[c]) || isBoxCell(textArray[c]))
                return plainWidthWithControls(frc, textArray, end);
        final String text = new String(textArray, 0, end);
        if (!text.equals(plainText) || !frc.equals(plainFrc)) {
            plainTextWidth = glyphs(plainFont, frc, textArray, 0, end).getLogicalBounds().getWidth();
            plainText = text;
            plainFrc = frc;
        }
        return plainTextWidth;
    }

    // The plain width with controls and box cells as fixed cells: per run
    // of ordinary characters, plus a cell for each.
    private double plainWidthWithControls(FontRenderContext frc, char[] textArray, int end) {
        double total = 0;
        int i = 0;
        while (i < end) {
            if (isControlCell(textArray[i]) || isBoxCell(textArray[i])) {
                total += controlAdvance();
                ++i;
                continue;
            }
            final int start = i;
            while (i < end && !isControlCell(textArray[i]) && !isBoxCell(textArray[i]))
                ++i;
            total += glyphs(plainFont, frc, textArray, start, i).getLogicalBounds().getWidth();
        }
        return total;
    }

    @Override
    public void paintComponent(Graphics g) {
        final Buffer buffer = editor.getBuffer();
        if (!Editor.displayReady()) {
            if (buffer != null && buffer.getModeId() == IMAGE_MODE)
                g.setColor(ImageBuffer.getDefaultBackgroundColor());
            else
                g.setColor(editor.getFormatter().getBackgroundColor());
            g.fillRect(0, 0, getWidth(), getHeight());
            return;
        }
        try {
            buffer.lockRead();
        }
        catch (InterruptedException e) {
            Log.error(e);
            return;
        }
        try {
            if (buffer.getModeId() == IMAGE_MODE)
                paintImage(g);
            else
                paintComponentInternal(g);
        }
        finally {
            buffer.unlockRead();
        }
    }

    private void paintImage(Graphics g) {
        ImageBuffer ib = (ImageBuffer) editor.getBuffer();
        g.setColor(ib.getBackgroundColor());
        g.fillRect(0, 0, getWidth(), getHeight());
        Image image = ib.getImage();
        if (image != null) {
            int imageWidth = image.getWidth(null);
            int imageHeight = image.getHeight(null);
            int x = 0;
            int y = 0;
            if (imageWidth > 0 && imageHeight > 0) {
                if (imageWidth < getWidth())
                    x = (getWidth() - imageWidth) / 2;
                if (imageHeight < getHeight())
                    y = (getHeight() - imageHeight) / 2;
            }
            if (x < getImageBorderWidth())
                x = getImageBorderWidth();
            if (y < getImageBorderHeight())
                y = getImageBorderHeight();
            g.drawImage(image, x - shift * charWidth, y - pixelsAboveTopLine, this);
        }
    }

    private synchronized void paintComponentInternal(Graphics g) {
        if (!gutterOnRight()) {
            paintLaidOut(g);
            return;
        }
        // Laid out as with the gutter at the left, painted twice: the text
        // moved left over it, then the gutter moved right past the text.
        final int gutter = getGutterWidth(editor.getBuffer());
        final int text = getWidth() - gutter;
        for (int[] part : new int[][] { { 0, text, -gutter }, { text, gutter, text } }) {
            final Graphics2D g2d = (Graphics2D) g.create();
            try {
                g2d.clipRect(part[0], 0, part[1], getHeight());
                g2d.translate(part[2], 0);
                paintLaidOut(g2d);
            }
            finally {
                g2d.dispose();
            }
        }
    }

    // Paints g's clip as laid out, the gutter at the left.
    private void paintLaidOut(Graphics g) {
        initializePaint();
        Graphics2D g2d = (Graphics2D) g;
        setRenderingHints(g2d);
        final Rectangle clipBounds = g2d.getClipBounds();
        final int displayWidth = getWidth();
        final int maxCols = getMaxCols();

        // Selection.
        final Region r = selectionRegion();

        // Current line.
        final Line currentLine = getCurrentLine();

        final Color colorBackground = editor.getFormatter().getBackgroundColor();
        // The gutter alone, as when it is painted at the right: no text.
        final boolean text = clipBounds.x + clipBounds.width > gutterWidth;
        int y = -pixelsAboveTopLine;
        Line line = topLine;
        while (line != null && y + rowHeight(line) < clipBounds.y) {
            y += rowHeight(line);
            line = line.nextVisible();
        }
        final int limit = clipBounds.y + clipBounds.height;
        while (line != null && y < limit) {
            final int rowTop = y;
            // A collapsed REPLACE paints its picture on the anchor only.
            final VirtualText rep = collapsedReplace(line);
            if (rep != null) {
                if (rep.line() == line)
                    paintReplace(rep, g2d, y);
                changedLines.remove(line);
                y = rowTop + rowHeight(line);
                line = line.nextVisible();
                continue;
            }
            y = paintRowsAbove(line, g2d, y);
            if (line instanceof ImageLine) {
                paintImageLine((ImageLine) line, g2d, y);
            } else {
                Color backgroundColor;
                if (line == currentLine) {
                    backgroundColor = editor.getFormatter().getCurrentLineBackgroundColor();
                } else
                    backgroundColor = colorBackground;
                drawBackgroundForLine(g2d, backgroundColor, line, y);
                if (!text) {
                    drawGutterText(g2d, line, y);
                    drawLineRules(g2d, line, y);
                    paintRowsBelow(line, g2d, y + line.getHeight());
                    y = rowTop + rowHeight(line);
                    line = line.nextVisible();
                    continue;
                }
                int totalChars = formatLine(line, shift, maxCols);
                drawRunBackgrounds(g2d, totalChars, y);
                drawControlShades(g2d, totalChars, y, caretBreakCol(line, totalChars));
                highlightSpans(line, g2d, y);
                highlightSearchMatches(line, g2d, y);
                if (r != null)
                    handleSelection(r, line, formatArray, g2d, y);
                else if (posMatch != null) {
                    if (posMatch.pos().getLine() == line)
                        highlightBracket(posMatch, line, formatArray, g2d, y);
                    if (posBracket != null && posBracket.pos().getLine() == line)
                        highlightBracket(posBracket, line, formatArray, g2d, y);
                }
                if (binaryByteIndex >= 0 && line == binaryCaretLine)
                    highlightBinaryByte(line, formatArray, g2d, y);
                drawGutterText(g2d, line, y);
                if (totalChars > 0) {
                    // Draw vertical rule first so it will be behind the text.
                    drawVerticalRule(g2d, y, line.getHeight());
                    drawText(
                        g2d,
                        textArray,
                        totalChars,
                        formatArray,
                        y,
                        caretBreakCol(line, totalChars),
                        shadeOf(line, true));
                } else
                    drawVerticalRule(g2d, y, line.getHeight());
                drawWhitespaceMarkers(g2d, line, totalChars, y, caretBreakCol(line, totalChars));
                drawEndOfLine(g2d, line, totalChars, y);
                drawLineRules(g2d, line, y);
                changedLines.remove(line);
            }
            paintRowsBelow(line, g2d, y + line.getHeight());
            y = rowTop + rowHeight(line);
            line = line.nextVisible();
        }
        if (y < limit) {
            g2d.setColor(colorBackground);
            g2d.fillRect(0, y, displayWidth, limit - y);
            drawVerticalRule(g2d, y, limit - y);
        }
        if (text)
            drawCaret(g2d);
        if (showLineNumbers && editor.getDot() != null)
            drawGutterBorder(g2d);
        updateFlag &= ~REPAINT;
    }

    private Line getCurrentLine() {
        if (editor.getDot() != null && editor.getMark() == null)
            return editor.getDotLine();
        return null;
    }

    /** Whether the selection paints whole lines, even at the end of the buffer. */
    private boolean isLinewiseSelection() {
        final InputHandler handler = editor.getInputHandler();
        return handler != null && handler.isLinewiseSelection();
    }

    private Region selectionRegion() {
        final Position mark = editor.getMark();
        final Position dot = editor.getDot();
        if (mark == null || dot == null)
            return null;
        if (!isLinewiseSelection()) {
            final Region selection = Region.ofSelection(editor);
            // Rectangular selections are painted separately by handleSelection.
            return selection != null ? selection : new Region(editor);
        }
        final boolean markFirst = mark.isBefore(dot);
        final Line first = markFirst ? mark.getLine() : dot.getLine();
        final Line last = markFirst ? dot.getLine() : mark.getLine();
        final Line after = last.nextVisible();
        return new Region(editor.getBuffer(),
                new Position(first, 0),
                after != null ? new Position(after, 0) : new Position(last, last.length()));
    }

    private void handleSelection(Region r, Line line, int[] formatArray, Graphics2D g2d, int y) {
        if (r == null)
            return;

        // A block: the input handler says where it falls on each line.
        final InputHandler handler = editor.getInputHandler();
        if (handler != null && handler.isBlockSelection()) {
            fillSpans(
                line,
                handler.getBlockSelection(editor, line),
                editor.getFormatter().getSelectionBackgroundColor(),
                g2d,
                y);
            return;
        }

        // A linewise selection ends at offset 0 of the line after it, which
        // lets the branches below fill each selected line. The last line of
        // the buffer has no line after it, so the region ends part way along
        // it and it would be filled only to the caret -- or not at all.
        //
        // Only when this line is really in the selection: a region ending at
        // offset 0 of this line means the line *after* the selection, and
        // filling that paints a line nobody selected.
        if (line.nextVisible() == null
                && isLinewiseSelection()
                && line.lineNumber() >= r.getBeginLineNumber()
                && line.lineNumber() <= r.getEndLineNumber()
                && (r.getEndOffset() > 0 || line == r.getBeginLine())) {
            g2d.setColor(editor.getFormatter().getSelectionBackgroundColor());
            g2d.fillRect(gutterWidth, y, getWidth(), charHeight);
            return;
        }

        int maxCols = getMaxCols();
        int fillWidth = 0;
        int beginCol = 0;
        int endCol = 0;
        int x = 0;

        if (r.isColumnRegion()) {
            if (line.lineNumber() >= r.getBeginLineNumber() && line.lineNumber() <= r.getEndLineNumber()) {
                beginCol = r.getBeginCol() - shift;
                endCol = r.getEndCol() - shift;

                if (beginCol < 0)
                    beginCol = 0;
                if (endCol < 0)
                    endCol = 0;
                if (endCol > maxCols)
                    endCol = maxCols;

                int x1 = measureLine(g2d, textArray, beginCol, formatArray);
                int x2 = measureLine(g2d, textArray, endCol, formatArray);
                fillWidth = x2 - x1;
                x = gutterWidth + x1;
            }
        } else if (line == r.getBeginLine()) {
            beginCol = r.getBeginCol() - shift;
            if (line == r.getEndLine())
                endCol = r.getEndCol() - shift;

            if (beginCol < 0)
                beginCol = 0;
            if (endCol < 0)
                endCol = 0;
            if (endCol > maxCols)
                endCol = maxCols;

            if (line == r.getEndLine()) {
                int x1 = measureLine(g2d, textArray, beginCol, formatArray);
                int x2 = measureLine(g2d, textArray, endCol, formatArray);
                fillWidth = x2 - x1;
                x = gutterWidth + x1;
            } else {
                fillWidth = getWidth();
                x = gutterWidth + measureLine(g2d, textArray, beginCol, formatArray);
            }
        } else if (line.lineNumber() > r.getBeginLineNumber() && line.lineNumber() < r.getEndLineNumber()) {
            // Entire line is selected.
            fillWidth = getWidth();
            x = gutterWidth;
        } else if (line == r.getEndLine()) {
            // Last line of selection that spans more than one line.
            endCol = r.getEndCol() - shift;

            if (endCol < 0)
                endCol = 0;
            if (endCol > maxCols)
                endCol = maxCols;

            int x1 = measureLine(g2d, textArray, beginCol, formatArray);
            int x2 = measureLine(g2d, textArray, endCol, formatArray);
            fillWidth = x2 - x1;
            x = gutterWidth + x1;
        }

        if (fillWidth > 0) {
            g2d.setColor(editor.getFormatter().getSelectionBackgroundColor());
            g2d.fillRect(x, y, fillWidth, charHeight);
        }
    }

    // The formatter's spans of the line, as a diff's words that differ.
    private void highlightSpans(Line line, Graphics2D g2d, int y) {
        final Formatter formatter = editor.getFormatter();
        final int[] spans = formatter.getSpans(line);
        if (spans != null && spans.length > 0)
            fillSpans(line, spans, formatter.getSpanColor(line), g2d, y);
        RegionFlash flash = regionFlash;
        if (flash == null || flash.buffer() != editor.getBuffer()
                || flash.revision() != flash.buffer().getTextRevision())
            return;
        int row = line.lineNumber();
        if (row < flash.firstLine() || row > flash.lastLine())
            return;
        int start = row == flash.firstLine() ? flash.firstOffset() : 0;
        int end = row == flash.lastLine() ? flash.lastOffset() : line.length() + 1;
        if (start < end) {
            regionFlashSpan[0] = start;
            regionFlashSpan[1] = end;
            fillSpans(line, regionFlashSpan, formatter.getCurrentSearchMatchBackgroundColor(), g2d, y);
        }
    }

    /**
     * The matches of the last search on the line, and over them the one a
     * search being typed is on, behind the text. Under them all, the caret's
     * word's occurrences, in their own subtler color. See
     * {@link Editor#getSearchMatches} and {@link Editor#getWordHighlightMatches}.
     */
    private void highlightSearchMatches(Line line, Graphics2D g2d, int y) {
        final Formatter formatter = editor.getFormatter();
        fillSpans(line, editor.getWordHighlightMatches(line),
                formatter.getWordHighlightBackgroundColor(), g2d, y);
        fillSpans(line, editor.getSearchMatches(line), formatter.getSearchMatchBackgroundColor(), g2d, y);
        fillSpans(line, editor.getCurrentSearchMatch(line), formatter.getCurrentSearchMatchBackgroundColor(), g2d, y);
    }

    /**
     * Fills spans of a line, offsets in pairs. An empty span, or the line end
     * a span takes in, is one character wide.
     */
    private void fillSpans(Line line, int[] spans, Color color, Graphics2D g2d, int y) {
        if (spans == null)
            return;
        final Buffer buffer = editor.getBuffer();
        final int length = line.length();
        final int maxCols = getMaxCols();
        g2d.setColor(color);
        // One left-to-right walk over the line for every span's columns:
        // getCol rescans from the line's start, and a line thick with
        // matches would cost every span the whole line. Spans come in
        // order; one out of its turn rescans itself.
        final int tabWidth = buffer.getTabWidth();
        int col = 0;
        int walked = 0;
        for (int i = 0; i + 1 < spans.length; i += 2) {
            final int start = Math.min(spans[i], length);
            final int end = spans[i + 1];
            int beginCol;
            if (start < walked)
                beginCol = Buffer.getCol(line, start, tabWidth);
            else {
                while (walked < start)
                    col = line.charAt(walked++) == '\t' ? col + tabWidth - col % tabWidth : col + 1;
                beginCol = col;
            }
            beginCol -= shift;
            int endCol;
            if (end > start) {
                final int at = Math.min(end, length);
                final int colAtEnd;
                if (at < walked)
                    colAtEnd = Buffer.getCol(line, at, tabWidth);
                else {
                    while (walked < at)
                        col = line.charAt(walked++) == '\t' ? col + tabWidth - col % tabWidth : col + 1;
                    colAtEnd = col;
                }
                endCol = colAtEnd - shift + (end > length ? 1 : 0);
            } else
                endCol = beginCol + 1;
            beginCol = Math.max(0, beginCol);
            endCol = Math.min(endCol, maxCols);
            if (endCol <= beginCol)
                continue;
            final int x1 = measureLine(g2d, textArray, beginCol, formatArray);
            final int x2 = measureLine(g2d, textArray, endCol, formatArray);
            if (x2 > x1)
                g2d.fillRect(gutterWidth + x1, y, x2 - x1, charHeight);
        }
    }

    private void highlightBracket(
            PairMatcher.Delimiter delimiter,
            Line line,
            int[] formatArray,
            Graphics2D g2d,
            int y) {
        final Position pos = delimiter.pos();
        if (pos.getLine() != line) {
            Debug.bug();
            return;
        }
        final Frame frame = editor.getFrame();
        if (frame != null && frame.getFocusedComponent() != this)
            return;
        int beginCol = editor.getBuffer().getCol(pos) - shift;
        if (beginCol < 0)
            return;
        int endCol = editor.getBuffer().getCol(line, pos.getOffset() + delimiter.length()) - shift;
        int x1 = measureLine(g2d, textArray, beginCol, formatArray);
        int x2 = measureLine(g2d, textArray, endCol, formatArray);
        int fillWidth = x2 - x1;
        int x = gutterWidth + x1;
        if (fillWidth > 0) {
            g2d.setColor(editor.getFormatter().getMatchingBracketBackgroundColor());
            g2d.fillRect(x, y, fillWidth, charHeight);
        }
    }

    // Marks the byte under the caret in both of its columns: its two hex
    // digits and its ASCII character, so the two representations of the
    // same byte are seen together. Painted like the bracket highlight, in
    // the matching-bracket background color.
    private void highlightBinaryByte(Line line, int[] formatArray, Graphics2D g2d, int y) {
        final Frame frame = editor.getFrame();
        if (frame != null && frame.getFocusedComponent() != this)
            return;
        final int hexBegin = BinaryFormatter.HEX_START + binaryByteIndex * 3 - shift;
        final int asciiBegin = BinaryFormatter.ASCII_START + binaryByteIndex - shift;
        final int lineLength = line.length();
        if (hexBegin >= 0 && hexBegin + 2 <= lineLength)
            fillColumns(g2d, formatArray, hexBegin, hexBegin + 2, y);
        if (asciiBegin >= 0 && asciiBegin + 1 <= lineLength)
            fillColumns(g2d, formatArray, asciiBegin, asciiBegin + 1, y);
    }

    // Fills the rectangle spanning columns [begin, end) of the line.
    private void fillColumns(Graphics2D g2d, int[] formatArray, int begin, int end, int y) {
        final int x1 = measureLine(g2d, textArray, begin, formatArray);
        final int x2 = measureLine(g2d, textArray, end, formatArray);
        final int fillWidth = x2 - x1;
        if (fillWidth > 0) {
            g2d.setColor(editor.getFormatter().getBinaryByteBackgroundColor());
            g2d.fillRect(gutterWidth + x1, y, fillWidth, charHeight);
        }
    }

    // Whether a popup in the window's layered pane is over this display.
    // Painting straight to the screen would then draw over it until it
    // painted itself again, a flash; repaint() keeps it on top.
    private boolean overlaid() {
        final JRootPane root = getRootPane();
        if (root == null || !isShowing())
            return false;
        final JLayeredPane layers = root.getLayeredPane();
        final Rectangle bounds = SwingUtilities.convertRectangle(this, new Rectangle(getSize()), layers);
        for (Component c : layers.getComponentsInLayer(JLayeredPane.POPUP_LAYER))
            if (c.isVisible() && c.getBounds().intersects(bounds))
                return true;
        return false;
    }

    // Moves what is on screen dy pixels up, or down when dy is negative.
    // The display's own graphics, so no asking where it is on the screen,
    // which a Wayland toolkit cannot know.
    private void blit(int dy) {
        if (!isShowing())
            return;
        final long start = System.nanoTime();
        final Graphics g = getGraphics();
        if (g == null)
            return;
        try {
            if (dy > 0)
                g.copyArea(0, dy, getWidth(), getHeight() - dy, 0, -dy);
            else
                g.copyArea(0, 0, getWidth(), getHeight() + dy, 0, -dy);
        }
        finally {
            g.dispose();
        }
        blitNanos = System.nanoTime() - start;
    }

    // How long the last blit took, for debugScrollTiming.
    private long blitNanos;

    long takeBlitNanos() {
        final long nanos = blitNanos;
        blitNanos = 0;
        return nanos;
    }

    /** The last line whose text is all on screen; its rows need not be. */
    public Line getBottomLine() {
        Line line = topLine;
        int y = rowHeight(line) - pixelsAboveTopLine;
        final int limit = getHeight();
        while (true) {
            Line next = line.nextVisible();
            if (next == null)
                break;
            if (y + contentHeight(next) > limit)
                break;
            y += rowHeight(next);
            line = next;
        }
        return line;
    }

    /**
     * The height of line's drawn content: its text under its rows of
     * virtual text, or, for a collapsed REPLACE, the picture's whole row.
     * An absorbed line has none.
     */
    private int contentHeight(Line line) {
        if (collapsedReplace(line) != null)
            return rowHeight(line);
        return aboveHeight(line) + line.getHeight();
    }

    public void up(boolean select) {
        if (editor.getDot() == null)
            return;

        if (select) {
            if (editor.getMark() == null)
                editor.addUndo(SimpleEdit.MOVE);
            else if (editor.getLastCommand() != COMMAND_UP)
                editor.addUndo(SimpleEdit.MOVE);
        } else {
            if (editor.getMark() != null) {
                boolean isLineBlock = (editor.getDotOffset() == 0 && editor.getMarkOffset() == 0);
                editor.addUndo(SimpleEdit.MOVE);
                MotionCommands.beginningOfBlock(editor);
                editor.setGoalColumn(editor.getDotCol());
                if (isLineBlock)
                    return;
            } else if (editor.getLastCommand() != COMMAND_UP)
                editor.addUndo(SimpleEdit.MOVE);
        }

        Line dotLine = editor.getDotLine();
        Line prevLine = dotLine.previousVisible();
        if (prevLine == null)
            return;
        if (prevLine instanceof ImageLine) {
            if (dotLine == topLine)
                windowUp();
        } else
            revealAtTop(prevLine);
        editor.updateDotLine();
        final Buffer buffer = editor.getBuffer();
        boolean selectLine = false;
        if (select && editor.getMark() == null) {
            Position savedDot = null;
            if (buffer.getBooleanProperty(Property.AUTO_SELECT_LINE)) {
                Line nextLine = editor.getDotLine().next();
                if (nextLine != null) {
                    selectLine = true;
                    savedDot = new Position(editor.getDot());
                    editor.getDot().moveTo(nextLine, 0);
                    caretCol = 0;
                }
            }
            if (selectLine) {
                // Make sure absMarkCol will be correct.
                int savedShift = shift;
                shift = 0;
                editor.setMarkAtDot();
                shift = savedShift;
            } else
                editor.setMarkAtDot();
            if (savedDot != null)
                editor.getSelection().setSavedDot(savedDot);
        }
        editor.getDot().setLine(prevLine);
        editor.updateDotLine();
        if (selectLine)
            editor.setGoalColumn(0);
        editor.moveDotToGoalCol();
    }

    public void down(boolean select) {
        if (editor.getDot() == null)
            return;
        if (select) {
            if (editor.getMark() == null)
                editor.addUndo(SimpleEdit.MOVE);
            else if (editor.getLastCommand() != COMMAND_DOWN)
                editor.addUndo(SimpleEdit.MOVE);
        } else {
            if (editor.getMark() != null) {
                boolean isLineBlock = (editor.getDotOffset() == 0 && editor.getMarkOffset() == 0);
                editor.addUndo(SimpleEdit.MOVE);
                MotionCommands.endOfBlock(editor);
                editor.setGoalColumn(editor.getDotCol());
                if (isLineBlock)
                    return;
            } else if (editor.getLastCommand() != COMMAND_DOWN)
                editor.addUndo(SimpleEdit.MOVE);
        }
        final Line dotLine = editor.getDotLine();
        final Line nextLine = dotLine.nextVisible();
        if (nextLine == null)
            return;
        final int below = getY(nextLine) + nextLine.getHeight() - getHeight();
        if (below > 0) {
            // Need to scroll.
            if (nextLine instanceof ImageLine)
                windowDown();
            else
                scrollByPixels(below);
        }
        editor.updateDotLine();
        final Buffer buffer = editor.getBuffer();
        boolean selectLine = false;
        if (select && editor.getMark() == null) {
            Position savedDot = null;
            if (buffer.getBooleanProperty(Property.AUTO_SELECT_LINE)) {
                selectLine = true;
                savedDot = new Position(editor.getDot());
                editor.getDot().setOffset(0);
                caretCol = 0;
            }
            if (selectLine) {
                // Make sure absMarkCol will be correct.
                int savedShift = shift;
                shift = 0;
                editor.setMarkAtDot();
                shift = savedShift;
            } else
                editor.setMarkAtDot();
            if (savedDot != null)
                editor.getSelection().setSavedDot(savedDot);
        }
        editor.getDot().setLine(nextLine);
        editor.updateDotLine();
        if (selectLine)
            editor.setGoalColumn(0);
        editor.moveDotToGoalCol();
    }

    /** Scrolls up one line, or to the top of a line partly scrolled off. */
    public void windowUp() {
        if (isTopLinePartlyHidden())
            scrollByPixels(-pixelsAboveTopLine);
        else if (topLine == null || topLine instanceof ImageLine && pixelsAboveTopLine > 0)
            scrollByPixels(-charHeight);
        else {
            // Past a collapsed REPLACE the lines above the picture have
            // zero height; step back over them to the first real row.
            Line prev = topLine.previousVisible();
            while (prev != null && rowHeight(prev) == 0)
                prev = prev.previousVisible();
            scrollByPixels(prev == null || prev instanceof ImageLine ? -charHeight : -rowHeight(prev));
        }
    }

    /**
     * Scrolls down one line, or to the top of the next when partly scrolled.
     * A line with rows of virtual text is one step, rows and all.
     */
    public void windowDown() {
        if (topLine == null || topLine instanceof ImageLine)
            scrollByPixels(charHeight);
        else {
            // A zero-height top line (an absorbed REPLACE line) would
            // scroll nowhere; step to the first line with a real row.
            int h = rowHeight(topLine);
            if (h == 0) {
                for (Line l = topLine.nextVisible(); l != null && (h = rowHeight(l)) == 0; l = l.nextVisible())
                    ;
            }
            scrollByPixels(h == 0 ? charHeight : h - pixelsAboveTopLine);
        }
    }

    /**
     * Scrolls dy pixels further into the buffer, or back toward its start
     * when dy is negative, stopping at either end. Returns how far it went.
     */
    public int scrollByPixels(int dy) {
        return scrollByPixels(dy, true);
    }

    /**
     * As scrollByPixels(dy), but with clampBottom false it may go on past
     * the point where the last line is at the bottom, as far as reframing
     * can put the window.
     */
    int scrollByPixels(int dy, boolean clampBottom) {
        if (topLine == null) {
            if (editor.getModeId() != IMAGE_MODE)
                return 0;
            final int old = pixelsAboveTopLine;
            final int max = Math.max(0, editor.getBuffer().getDisplayHeight() - getHeight());
            pixelsAboveTopLine = Math.max(0, Math.min(old + dy, Math.max(old, max)));
            repaint();
            return pixelsAboveTopLine - old;
        }
        dy = moveTop(dy, clampBottom);
        if (dy == 0)
            return 0;
        // A popup by the caret's line goes with it.
        if (editor.getCaretPopup() != null)
            editor.getCaretPopup().scrolled();
        final int height = getHeight();
        if (Math.abs(dy) >= height || !isShowing() || !editor.isShowing() || overlaid()) {
            setUpdateFlag(REPAINT);
            return dy;
        }
        blit(dy);
        // The strip the blit uncovered.
        final int top = dy > 0 ? height - dy : 0;
        final int bottom = dy > 0 ? height : -dy;
        int y = -pixelsAboveTopLine;
        for (Line l = topLine; l != null && y < bottom; l = l.nextVisible()) {
            if (y + rowHeight(l) > top)
                lineChanged(l);
            y += rowHeight(l);
        }
        return dy;
    }

    // Moves the top of the window dy pixels without painting. Scrolling down
    // stops where the last line is at the bottom, or with clampBottom false
    // at the top of the last line; scrolling up stops at the first line.
    // Returns how far it went.
    private int moveTop(int dy, boolean clampBottom) {
        if (dy > 0 && clampBottom) {
            final int need = pixelsAboveTopLine + dy + getHeight();
            int total = 0;
            for (Line l = topLine; l != null && total < need; l = l.nextVisible())
                total += rowHeight(l);
            if (total < need)
                dy = Math.max(0, total - getHeight() - pixelsAboveTopLine);
        }
        Line line = topLine;
        int offset = pixelsAboveTopLine + dy;
        while (offset < 0) {
            Line prev = line.previousVisible();
            if (prev == null) {
                dy -= offset;
                offset = 0;
                break;
            }
            line = prev;
            offset += rowHeight(prev);
        }
        while (offset >= rowHeight(line)) {
            Line next = line.nextVisible();
            if (next == null) {
                dy -= offset;
                offset = 0;
                break;
            }
            offset -= rowHeight(line);
            line = next;
        }
        final Line old = topLine;
        topLine = line;
        pixelsAboveTopLine = offset;
        topChanged(old);
        return dy;
    }

    private final SmoothScroller smoothScroller = new SmoothScroller(this);
    private final Momentum momentum = new Momentum(smoothScroller);

    // Where the window was when the command now running began.
    private Buffer commandBuffer;
    private int commandModCount;
    // Reloading replaces every line without counting as a change.
    private Line commandFirstLine;
    private Line commandTopLine;
    private int commandPixelsAboveTopLine;

    /**
     * Wheel scrolling: whole clicks of a wheel, eased when the buffer's
     * smoothScrolling is on, or a touchpad's fractions of one, which coast
     * on afterwards when momentumScrolling is on.
     */
    void wheelScroll(int dy, boolean animate) {
        smoothScroller.stopCoasting();
        final Buffer buffer = editor.getBuffer();
        if (!animate && isShowing() && buffer.getBooleanProperty(Property.MOMENTUM_SCROLLING))
            momentum.add(dy);
        else
            momentum.cancel();
        if (animate && smoothScrollingEnabled())
            smoothScroller.scrollBy(dy);
        else {
            scrollByPixels(dy);
            editor.maybeScrollCaret();
            editor.updateDisplay();
        }
    }

    boolean smoothScrollingEnabled() {
        final Buffer buffer = editor.getBuffer();
        return buffer != null && buffer.getBooleanProperty(Property.SMOOTH_SCROLLING) && isShowing();
    }

    int smoothScrollingDuration() {
        return editor.getBuffer().getIntegerProperty(Property.SMOOTH_SCROLLING_DURATION);
    }

    int momentumScrollingDuration() {
        return editor.getBuffer().getIntegerProperty(Property.MOMENTUM_SCROLLING_DURATION);
    }

    int wheelScrollDuration() {
        return editor.getBuffer().getIntegerProperty(Property.WHEEL_SCROLL_DURATION);
    }

    Editor getEditor() {
        return editor;
    }

    /**
     * A key or menu command is about to run: finish any scroll in progress,
     * so it starts from where it was going, and remember where the window
     * is, so endCommand can ease from there to wherever the command puts it.
     */
    void beginCommand() {
        commandBuffer = null;
        momentum.cancel();
        if (!smoothScrollingEnabled()) {
            smoothScroller.finish();
            return;
        }
        // endCommand eases from where the window is now, not from the end of
        // the scroll under way, which finish jumps to.
        final Line top = topLine;
        final int pixels = pixelsAboveTopLine;
        smoothScroller.finish();
        recordCommandStart(top, pixels);
    }

    void recordCommandStart(Line top, int pixels) {
        if (top == null || top.isHidden())
            return;
        commandBuffer = editor.getBuffer();
        commandModCount = commandBuffer.getModCount();
        commandFirstLine = commandBuffer.getFirstLine();
        commandTopLine = top;
        commandPixelsAboveTopLine = pixels;
    }

    void forgetCommand() {
        commandBuffer = null;
        commandTopLine = null;
        commandFirstLine = null;
    }

    /**
     * A mouse press: stop where the window is, so the click lands on what
     * shows. A command's scroll cut short may leave the caret off screen,
     * so the window is reframed once the press is handled.
     */
    void stopScrolling() {
        momentum.cancel();
        if (smoothScroller.stop())
            setUpdateFlag(REFRAME);
    }

    /**
     * Called once the command has run and the window is reframed. If the
     * command scrolled without changing the buffer, the window goes back to
     * where it was and eases to where the command put it. A scroll further
     * than a few windows covers only the last window's height.
     */
    void endCommand() {
        final Buffer buffer = commandBuffer;
        final Line from = commandTopLine;
        final Line firstLine = commandFirstLine;
        forgetCommand();
        if (buffer == null
                || buffer != editor.getBuffer()
                || buffer.getModCount() != commandModCount
                || buffer.getFirstLine() != firstLine)
            return;
        if (topLine == null || from.isHidden())
            return;
        final int height = getHeight();
        final int limit = height * 5 / 2;
        int distance = distanceTo(from, commandPixelsAboveTopLine, limit);
        if (distance == Integer.MIN_VALUE)
            distance = from.lineNumber() < topLine.lineNumber() ? height : -height;
        if (Math.abs(distance) < 2 * charHeight)
            return;
        // Reframing may have put the window past where scrolling stops, and
        // the window may have started there; neither end is clamped.
        distance = -moveTop(-distance, false);
        setUpdateFlag(REPAINT);
        smoothScroller.animate(distance);
    }

    // Pixels from (line, pixels) down to the window's top, negative when
    // that is above it; MIN_VALUE when they are further apart than limit.
    private int distanceTo(Line line, int pixels, int limit) {
        int y = -pixels;
        for (Line l = line; l != null && Math.abs(y) <= limit; l = l.nextVisible()) {
            if (l == topLine)
                return y + pixelsAboveTopLine;
            y += rowHeight(l);
        }
        y = -pixels;
        for (Line l = line.previousVisible(); l != null && Math.abs(y) <= limit; l = l.previousVisible()) {
            y -= rowHeight(l);
            if (l == topLine)
                return y + pixelsAboveTopLine;
        }
        return Integer.MIN_VALUE;
    }

    /**
     * Scrolls up just far enough for the whole of line to show, when it is
     * the top line or the one above it. A line further up is left for
     * reframing to center.
     */
    private void revealAtTop(Line line) {
        // Its rows over it too, if the text still fits under them.
        final int keep = Math.max(0, aboveHeight(line) + line.getHeight() - getHeight());
        if (line == topLine) {
            if (pixelsAboveTopLine > keep)
                scrollByPixels(keep - pixelsAboveTopLine);
        } else if (line == topLine.previousVisible())
            scrollByPixels(keep - pixelsAboveTopLine - rowHeight(line));
    }

    // A text line partly scrolled off the top: its text, not just rows of
    // virtual text over it. An image line taller than the window is
    // scrolled through, so it does not count.
    private boolean isTopLinePartlyHidden() {
        return topLine != null && pixelsAboveTopLine > aboveHeight(topLine) && !(topLine instanceof ImageLine);
    }

    /** The first line whose top is on screen. */
    public Line getFirstWholeLine() {
        if (isTopLinePartlyHidden()) {
            Line next = topLine.nextVisible();
            if (next != null)
                return next;
        }
        return topLine;
    }

    public void windowLeft(int characters) {
        int absCaretCol = getShift() + getCaretCol();
        if (getShift() - characters < 0)
            characters = getShift();
        setShift(getShift() - characters);
        setCaretCol(absCaretCol - getShift());
        repaint();
        editor.updateScrollBars();
    }

    public void windowRight(final int characters) {
        int absCaretCol = getShift() + getCaretCol();
        setShift(getShift() + characters);
        setCaretCol(absCaretCol - getShift());
        repaint();
        editor.updateScrollBars();
    }

    public void setUpdateFlag(int mask) {
        updateFlag |= mask;
    }

    // Whether a full repaint is owed, and a way to settle it without
    // painting. For the headless tests, which never paint: a command that
    // changes what is on screen without changing any line -- clearing a
    // selection, say -- is otherwise indistinguishable from one that does
    // nothing at all.
    boolean isRepaintPending() {
        return (updateFlag & REPAINT) == REPAINT;
    }

    void clearRepaintPending() {
        updateFlag &= ~REPAINT;
    }

    private int reframeParam = 0;

    public void setReframe(int n) {
        reframeParam = n;
    }

    public void reframe() {
        if (!Editor.displayReady())
            return;
        if (editor.getDot() == null)
            return;
        if (getHeight() == 0)
            return; // Not visible yet.
        if (topLine == null || (updateFlag & REFRAME) != 0) {
            final Buffer buffer = editor.getBuffer();
            try {
                buffer.lockRead();
            }
            catch (InterruptedException e) {
                Log.error(e);
                return;
            }
            try {
                reframeHorizontally();
                reframeVertically();
            }
            finally {
                buffer.unlockRead();
            }
            updateFlag &= ~REFRAME;
        }
    }

    private void reframeVertically() {
        // The caret's line partly scrolled off the top comes back whole.
        if (isTopLinePartlyHidden() && topLine == editor.getDotLine()) {
            pixelsAboveTopLine = aboveHeight(topLine);
            setUpdateFlag(REPAINT);
        }

        if (topLine != null && topLine.isHidden()) {
            Line prev = topLine.previousVisible();
            setTopLine(prev != null ? prev : topLine.nextVisible());
            setUpdateFlag(REPAINT);
        }

        if (topLine == null || mustReframe()) {
            Line top = findNewTopLine(editor.getDotLine());
            setTopLine(top);
            setUpdateFlag(REPAINT);
        }

        keepMargin();

        reframeParam = 0;

        // Now we need to check to make sure there's not unnecessary
        // whitespace at the bottom of the display.

        // If we can't go back any further, we have no choice.
        if (topLine.previousVisible() == null)
            return;

        int y = getAbsoluteY(topLine) + pixelsAboveTopLine;
        int limit = getTotalHeight() - getHeight() + charHeight;
        if (y > limit) {
            // We need to scroll back in the buffer a bit.
            Line top = lineFromAbsoluteY(limit);
            setTopLine(top);
            setUpdateFlag(REPAINT);
            reframeParam = 0;
        }
    }

    /**
     * The lines kept between the caret and the window's top and bottom,
     * where the buffer goes on past them, as vim's scrolloff: scrollMargin,
     * at most half the window.
     */
    public int scrollMargin() {
        final Buffer buffer = editor.getBuffer();
        final int margin = buffer == null ? 0 : buffer.getIntegerProperty(Property.SCROLL_MARGIN);
        return Math.max(0, Math.min(margin, (getRows() - 1) / 2));
    }

    // The line n visible lines over line, or the first.
    static Line linesAbove(Line line, int n) {
        for (int i = 0; i < n && line.previousVisible() != null; i++)
            line = line.previousVisible();
        return line;
    }

    // The line n visible lines under line, or the last.
    static Line linesBelow(Line line, int n) {
        for (int i = 0; i < n && line.nextVisible() != null; i++)
            line = line.nextVisible();
        return line;
    }

    // Scrolls the least that shows scrollMargin lines over and under the caret's line.
    private void keepMargin() {
        final int margin = scrollMargin();
        if (margin == 0)
            return;
        final Line top = linesAbove(editor.getDotLine(), margin);
        if (top.isBefore(getFirstWholeLine())) {
            setTopLine(top);
            setUpdateFlag(REPAINT);
            return;
        }
        final Line bottom = linesBelow(editor.getDotLine(), margin);
        if (getBottomLine().isBefore(bottom)) {
            setTopLine(topFor(bottom));
            setUpdateFlag(REPAINT);
        }
    }

    // Returns true if necessary to reframe vertically.
    private boolean mustReframe() {
        final int height = getHeight();
        final Line dotLine = editor.getDotLine();
        Line line = topLine;
        int y = -pixelsAboveTopLine;
        while (y < height) {
            if (line == dotLine) {
                // Whole line must fit; its rows of virtual text need not.
                return y + aboveHeight(line) + line.getHeight() > height;
            }
            Line next = line.nextVisible();
            if (next == null)
                return true;
            y += rowHeight(line);
            line = next;
        }
        return true;
    }

    // Helper for reframeVertically().
    private Line findNewTopLine(final Line dotLine) {
        int y;
        if (reframeParam == 0)
            y = getHeight() / 2; // Default.
        else if (reframeParam > 0)
            y = (reframeParam - 1) * charHeight;
        else // reframeParam < 0
            y = getHeight() + reframeParam * charHeight;

        Line line = dotLine;
        while (true) {
            Line prev = line.previousVisible();
            if (prev == null)
                break;
            y -= rowHeight(prev);
            if (y < 0)
                break;
            line = prev;
        }

        return line;
    }

    private void reframeHorizontally() {
        if (editor.getDot() == null)
            return;
        if (editor.getDotLine() instanceof ImageLine)
            return;
        final int absCaretCol = caretCol + shift;
        Debug.assertTrue(absCaretCol >= 0);
        ensureColumnVisible(editor.getDotLine(), absCaretCol);
        caretCol = absCaretCol - shift;
    }

    public synchronized void ensureColumnVisible(Line line, int absCol) {
        final int oldShift = shift;
        if (absCol < 50)
            shift = 0;
        int col = absCol - shift;
        if (col < 0) {
            do {
                shift -= 8;
                if (shift < 0)
                    shift = 0;
                col = absCol - shift;
            } while (col < 0);
        } else {
            if (col > getMaxCols()) {
                shift = absCol - getMaxCols();
                col = absCol - shift;
                Debug.assertTrue(col == getMaxCols());
            }
            Graphics2D g2d = (Graphics2D) getGraphics();
            if (g2d == null) {
                Log.error("ensureColumnVisible g2d is null");
                return;
            }
            formatLine(line, shift, col);
            int x = measureLine(g2d, textArray, col, formatArray);
            final int maxWidth = getWidth() - gutterWidth - charWidth;
            // col > 0: a window too narrow for any of the line, as one being
            // laid out can be, would otherwise never stop shifting; and never
            // past the caret's own column.
            while (x > maxWidth && col > 0) {
                shift = Math.min(shift + 8, absCol);
                col = absCol - shift;
                formatLine(line, shift, col);
                x = measureLine(g2d, textArray, col, formatArray);
            }
        }
        if (shift != oldShift)
            setUpdateFlag(REPAINT);
    }

    public void toCenter() {
        setTopLine(lineAbove(editor.getDotLine(), getHeight() / 2));
        setUpdateFlag(REPAINT);
    }

    /**
     * The top line a page up shows: the one that puts the top line now at
     * the bottom of the window, rows of virtual text and all.
     */
    public Line pageAbove() {
        final Line line = topFor(topLine);
        return line == topLine && topLine.previousVisible() != null ? topLine.previousVisible() : line;
    }

    /** The top line that shows bottom as the last whole line: rows of virtual text and all. */
    public Line topFor(Line bottom) {
        // lineAbove measures to the text, below the rows over it.
        return lineAbove(bottom, getHeight() - rowHeight(bottom) + aboveHeight(bottom));
    }

    // The line to put at the top for line's text to start about y down:
    // whole rows, of lines and their virtual text, above it.
    private Line lineAbove(Line line, int y) {
        y -= aboveHeight(line);
        while (true) {
            Line prev = line.previousVisible();
            if (prev == null || y - rowHeight(prev) < 0)
                return line;
            y -= rowHeight(prev);
            line = prev;
        }
    }

    /** Scrolls so the caret's line is at the top, but for scrollMargin lines over it, or one. */
    public void toTop() {
        final Line goal = linesAbove(editor.getDotLine(), Math.max(1, scrollMargin()));
        if (topLine != goal || pixelsAboveTopLine != 0) {
            setTopLine(goal);
            setUpdateFlag(REPAINT);
        }
    }

    /** Scrolls so the caret's line is at the bottom, but for scrollMargin lines under it. */
    public void toBottom() {
        final Line line = topFor(linesBelow(editor.getDotLine(), scrollMargin()));
        if (topLine != line) {
            setTopLine(line);
            setUpdateFlag(REPAINT);
        }
    }

    // Does nothing if entire region is already visible.
    public void centerRegion(Line begin, Line end) {
        if (begin == null)
            return;
        if (end != null) {
            if (isLineVisible(begin) && isLineVisible(end))
                return; // Entire region is already visible.
        }
        Line newTopLine = null;
        int linesInRegion = 0;
        if (end != null) {
            for (Line line = begin; line != null && line.isBefore(end); line = line.nextVisible())
                ++linesInRegion;
        } else {
            for (Line line = begin; line != null; line = line.nextVisible())
                ++linesInRegion;
        }
        int numRows = getRows();
        if (numRows > linesInRegion) {
            int linesAbove = (numRows - linesInRegion) / 2;
            newTopLine = begin;
            do {
                Line prev = newTopLine.previousVisible();
                if (prev != null)
                    newTopLine = prev;
                else
                    break;
                --linesAbove;
            } while (linesAbove > 0);
        }
        if (newTopLine == null) {
            Line prev = begin.previousVisible();
            newTopLine = prev != null ? prev : begin;
        }
        if (topLine != newTopLine) {
            setTopLine(newTopLine);
            setUpdateFlag(REPAINT);
        }
    }

    // Whether line's text is in the window, by pixels, as the bottom line's is.
    private boolean isLineVisible(Line line) {
        return line.lineNumber() >= getTopLineNumber() && line.lineNumber() <= getBottomLine().lineNumber();
    }

    private final int getMaxCols() {
        // We need some slack here (runs of italics tend to get compressed).
        // An extra 25% should be plenty.
        return (getWidth() / charWidth) * 5 / 4;
    }

    public final int getColumns() {
        return (getWidth() - getGutterWidth(editor.getBuffer())) / charWidth - 1;
    }

    public final int getRows() {
        return getHeight() / charHeight;
    }

    public void moveCaretToPoint(Point point) {
        final Position dot = editor.getDot();
        if (dot == null)
            return;
        final Line line = lineFromY(point.y);
        if (line == null)
            return;
        // The column under the point as the line shows now: moving the dot
        // first would show markup the caret is in on that line, and move
        // the text under the point.
        final int col = Math.max(getColumn(line, point.x), 0);
        if (line != dot.getLine()) {
            editor.updateDotLine();
            dot.setLine(line);
        }
        caretCol = col;
        editor.moveDotToCol(caretCol + shift);
    }

    public synchronized Position positionFromPoint(Point point, int shift) {
        int savedShift = this.shift;
        this.shift = shift;
        Position pos = positionFromPoint(point);
        this.shift = savedShift;
        return pos;
    }

    public Position positionFromPoint(Point point) {
        return positionFromPoint(point.x, point.y);
    }

    public Position positionFromPoint(int x, int y) {
        Line line = lineFromY(y);
        if (line == null)
            return null;
        Position pos = new Position(line, 0);
        int col = getColumn(line, x);
        pos.moveToCol(col + shift, editor.getBuffer().getTabWidth());
        return pos;
    }

    // y is offset from top of window.
    public Line lineFromY(int y) {
        if (topLine == null)
            return null;
        Line line = topLine;
        int total = -pixelsAboveTopLine;
        final int limit = getHeight();
        while (true) {
            total += rowHeight(line);
            if (total > y)
                break;
            if (total > limit)
                break;
            Line next = line.nextVisible();
            if (next == null)
                break;
            line = next;
        }
        return line;
    }

    // y is absolute offset from start of buffer.
    private Line lineFromAbsoluteY(int y) {
        Line line = editor.getBuffer().firstVisibleLine();
        if (line != null) {
            int total = 0;
            while (true) {
                total += rowHeight(line);
                if (total > y)
                    break;
                Line next = line.nextVisible();
                if (next != null)
                    line = line.nextVisible();
                else
                    break;
            }
        }
        return line;
    }

    /**
     * How far into the text shown of line, in pixels, its column col is
     * drawn, as scrolled sideways now: for tests.
     */
    public synchronized int measure(Line line, int col) {
        formatLine(line, shift, col - shift);
        final Graphics2D g2d = (Graphics2D) getGraphics();
        try {
            return measureLine(g2d, textArray, col - shift, formatArray);
        }
        finally {
            if (g2d != null)
                g2d.dispose();
        }
    }

    public synchronized int getColumn(Line line, int x) {
        if (line instanceof ImageLine)
            return 0;
        int maxCols = getMaxCols();
        formatLine(line, shift, maxCols);
        // Hidden markup takes no width: search as many columns as cover
        // maxCols of what shows, padding included.
        int end = 0;
        for (int visible = 0; end < textArray.length && visible < maxCols; end++)
            if ((formatArray[end] & HIDDEN) == 0)
                visible++;
        Graphics2D g2d = (Graphics2D) getGraphics();
        int begin = 0;
        while (end - begin > 4) {
            int pivot = (begin + end) / 2;
            int width = measureLine(g2d, textArray, pivot, formatArray);
            if (width + gutterWidth > x)
                end = pivot + 1;
            else
                begin = pivot - 1;
        }
        for (int i = begin; i < end; i++) {
            int width = measureLine(g2d, textArray, i, formatArray);
            if (width + gutterWidth > x)
                return i - 1;
        }
        return 0; // Shouldn't happen.
    }

    @Override
    public boolean isOpaque() {
        return true;
    }

    public synchronized final void lineChanged(Line line) {
        // A null line would go into the map as a null key and never be found.
        if (line == null) {
            Debug.bug("lineChanged line is null");
            return;
        }
        changedLines.put(line, line);
    }

    public static void resetDisplay() {
        if (plainFont == null)
            return; // Not initialized yet. Nothing to do.
        initializeStaticValues();
        for (Editor ed : Editor.getEditorList()) {
            Display display = ed.getDisplay();
            display.initialize();
            display.repaint();
        }
    }

    private static Object getDesktopAntialiasingHint() {
        try {
            Object hints = Toolkit.getDefaultToolkit().getDesktopProperty("awt.font.desktophints");
            if (hints instanceof Map<?, ?> map) {
                Object value = map.get(RenderingHints.KEY_TEXT_ANTIALIASING);
                // A desktop with antialiasing switched off still leaves j's
                // own antialias preference in charge, so ignore OFF here.
                if (value != null
                        && value != RenderingHints.VALUE_TEXT_ANTIALIAS_OFF
                        && value != RenderingHints.VALUE_TEXT_ANTIALIAS_DEFAULT)
                    return value;
            }
        }
        catch (RuntimeException e) {
            Log.error(e);
        }
        return null;
    }

    /**
     * Applies j's text rendering settings to a Graphics.
     *
     * <p>Fractional metrics stay off everywhere. The editor needs that because
     * charWidth and all the column arithmetic built on it are whole pixels. Text
     * fields need it for a subtler reason: Swing paints their glyphs with the
     * hints set here, but works out where the caret and the selection go from a
     * Graphics it fetches separately, which carries the defaults. Turning
     * fractional metrics on for the painting alone leaves the two disagreeing,
     * and the error accumulates along the string until the caret sits visibly
     * inside the wrong character.
     */
    public static void setRenderingHints(Graphics g) {
        if (!antialias)
            return;
        Graphics2D g2d = (Graphics2D) g;
        Object hint = desktopAntialiasingHint;
        g2d.setRenderingHint(
            RenderingHints.KEY_TEXT_ANTIALIASING,
            hint != null ? hint : RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2d.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
    }

    // Whether the buffer's gutter is drawn at the right of its text: laid
    // out as at the left, painted and clicked where it shows.
    private boolean gutterOnRight() {
        final Buffer buffer = editor.getBuffer();
        return buffer != null && buffer.isGutterOnRight();
    }

    /** Where x, as laid out with the gutter at the left, shows. */
    public int toScreenX(int x) {
        if (!gutterOnRight())
            return x;
        final int gutter = getGutterWidth(editor.getBuffer());
        return x < gutter ? x + getWidth() - gutter : x - gutter;
    }

    // x as laid out of x where it shows.
    private int toLayoutX(int x) {
        if (!gutterOnRight())
            return x;
        final int gutter = getGutterWidth(editor.getBuffer());
        final int text = getWidth() - gutter;
        return x >= text ? x - text : x + gutter;
    }

    // The rows of the lines shown that which takes, and the caret's then
    // and now, to be painted as Swing paints, the gutter's two passes and
    // all, in place of painting them straight to the screen.
    private void repaintRows(java.util.function.Predicate<Line> which) {
        int y = -pixelsAboveTopLine;
        for (Line line = topLine; line != null && y < getHeight(); line = line.nextVisible()) {
            if (which.test(line) || line == caretLine || line == editor.getDotLine())
                repaint(0, y, getWidth(), rowHeight(line));
            y += rowHeight(line);
        }
        // And below the last, as the line-at-a-time paint fills it.
        if (y < getHeight())
            repaint(0, y, getWidth(), getHeight() - y);
    }

    // The gutter, where it shows.
    private void repaintGutter() {
        final int gutter = getGutterWidth(editor.getBuffer());
        repaint(gutterOnRight() ? getWidth() - gutter : 0, 0, gutter, getHeight());
    }

    // Mouse events to their listeners, the dispatcher's among them, as laid out.
    @Override
    protected void processMouseEvent(MouseEvent e) {
        final MouseEvent laid = laidOut(e);
        super.processMouseEvent(laid);
        if (laid.isConsumed())
            e.consume();
    }

    @Override
    protected void processMouseMotionEvent(MouseEvent e) {
        final MouseEvent laid = laidOut(e);
        super.processMouseMotionEvent(laid);
        if (laid.isConsumed())
            e.consume();
    }

    // A drag over the gutter at the right goes on past the text's end, as
    // past the right edge, not into the gutter laid out at the left.
    private MouseEvent laidOut(MouseEvent e) {
        final int text = gutterOnRight() ? getWidth() - getGutterWidth(editor.getBuffer()) : -1;
        final int x = e.getID() == MouseEvent.MOUSE_DRAGGED && text >= 0 && e.getX() >= text
                ? getWidth() + e.getX() - text
                : toLayoutX(e.getX());
        if (x == e.getX())
            return e;
        return new MouseEvent(e.getComponent(),
                e.getID(),
                e.getWhen(),
                e.getModifiersEx(),
                x,
                e.getY(),
                e.getXOnScreen(),
                e.getYOnScreen(),
                e.getClickCount(),
                e.isPopupTrigger(),
                e.getButton());
    }

    // A tool tip below the pointer, where it shows, as Swing places one.
    @Override
    public Point getToolTipLocation(MouseEvent e) {
        return gutterOnRight() ? new Point(toScreenX(e.getX()), e.getY() + 20) : null;
    }

    @Override
    public String getToolTipText(MouseEvent e) {
        final VirtualText.Run run = virtualRunAt(e.getX(), e.getY());
        if (run != null && run.tooltip() != null)
            return multiline(run.tooltip());
        if (inGutterColumn(e.getX())) {
            final GutterColumn.At at = gutterColumnAt(e.getX(), e.getY());
            return at == null ? null : multiline(at.column().getToolTipText(at.line(), at.x(), at.y()));
        }
        return multiline(editor.getMode().getToolTipText(editor, e));
    }

    /**
     * tip as Swing shows several lines, HTML, when it has them; its spaces
     * kept, tabs to every 8th column.
     */
    static String multiline(String tip) {
        if (tip == null || tip.indexOf('\n') < 0 || tip.regionMatches(true, 0, "<html>", 0, 6))
            return tip;
        return toHtml(tip);
    }

    /**
     * text as a tool tip shows it, escaped: its lines, spaces and tabs
     * kept. For text that isn't the caller's: multiline would pass it on
     * as HTML if it began with <html>.
     */
    public static String toHtml(String text) {
        return "<html>" + escapeHtml(text) + "</html>";
    }

    /** text as toHtml gives it, without the html around it: for a part of a tool tip's HTML. */
    public static String escapeHtml(String text) {
        final StringBuilder html = new StringBuilder();
        int column = 0;
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            switch (c) {
                case '\n' -> html.append("<br>");
                case '\t' -> html.append("&nbsp;".repeat(8 - column % 8));
                case ' ' -> html.append("&nbsp;");
                case '&' -> html.append("&amp;");
                case '<' -> html.append("&lt;");
                case '>' -> html.append("&gt;");
                default -> html.append(c);
            }
            column = c == '\n' ? 0 : c == '\t' ? column + 8 - column % 8 : column + 1;
        }
        return html.toString();
    }

    /** The tool tip under the pointer, if it shows, asked for again: its text may have changed. */
    public void refreshToolTip() {
        final Point p = isShowing() ? getMousePosition() : null;
        if (p != null)
            ToolTipManager.sharedInstance()
                    .mouseMoved(
                        new MouseEvent(this,
                                MouseEvent.MOUSE_MOVED,
                                System.currentTimeMillis(),
                                0,
                                toLayoutX(p.x),
                                p.y,
                                0,
                                false));
    }

    /** Whether x is in one of the buffer's gutter columns. */
    public boolean inGutterColumn(int x) {
        final int right = getGutterWidth(editor.getBuffer());
        return x >= right - width(editor.getBuffer().getGutterColumns()) && x < right;
    }

    /** Where x and y are in the buffer's gutter columns, or null if not on a line's part of one. */
    public GutterColumn.At gutterColumnAt(int x, int y) {
        final Line line = lineFromY(y);
        if (!inGutterColumn(x) || line == null)
            return null;
        final int top = y - getY(line);
        if (top < 0 || top >= line.getHeight())
            return null;
        final List<GutterColumn> columns = editor.getBuffer().getGutterColumns();
        int left = getGutterWidth(editor.getBuffer()) - width(columns);
        for (GutterColumn column : columns) {
            if (x < left + column.width())
                return new GutterColumn.At(column, line, x - left, top);
            left += column.width();
        }
        return null;
    }
}
