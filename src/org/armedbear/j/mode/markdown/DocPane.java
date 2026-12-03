/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.markdown;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JTextPane;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import org.armedbear.j.Buffer;
import org.armedbear.j.Display;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegment;
import org.armedbear.j.LineSequence;
import org.armedbear.j.TextLine;
import org.armedbear.j.TextLink;
import org.armedbear.j.TextStyle;
import org.armedbear.j.util.Utilities;

/** A non-focusable Markdown view using the same formatter and links as an editor buffer. */
public final class DocPane extends JTextPane {
    private record Source(Line line, int offsetDelta) {}
    private final MarkdownFormatter formatter;
    private final int tabWidth;
    private Line first;

    public DocPane(Buffer context, Color background, Color foreground, Consumer<String> follow) {
        formatter = new MarkdownFormatter(context);
        tabWidth = context.getTabWidth();
        setEditable(false);
        setFocusable(false);
        setBackground(background);
        setForeground(foreground);
        setFont(Display.getPlainFont());
        setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        if (getCaret() instanceof DefaultCaret caret)
            caret.setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getButton() == MouseEvent.BUTTON1) {
                    TextLink link = linkAt(event);
                    if (link != null && link.getTarget() != null)
                        follow.accept(link.getTarget());
                }
            }

            @Override
            public void mouseMoved(MouseEvent event) {
                TextLink link = linkAt(event);
                setCursor(Cursor.getPredefinedCursor(link != null && link.getTarget() != null
                        ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    private TextLink linkAt(MouseEvent event) {
        int pos = viewToModel2D(event.getPoint());
        var doc = getStyledDocument();
        if (pos < 0 || pos >= doc.getLength())
            return null;
        var attributes = doc.getCharacterElement(pos).getAttributes();
        return attributes.getAttribute(Source.class) instanceof Source source
                ? MarkdownLinks.find(first, source.line(), pos + source.offsetDelta()) : null;
    }

    /** Format detached lines. Never registers a scratch buffer or touches the source buffer's line flags. */
    public void setMarkdown(String markdown) {
        var lines = new LineSequence();
        markdown.lines().forEach(s -> lines.appendLine(new TextLine(Utilities.detab(s, tabWidth))));
        first = lines.getFirstLine();
        MarkdownFormatter.scan(first, Line::setFlags);
        var doc = getStyledDocument();
        try {
            doc.remove(0, doc.getLength());
            boolean started = false;
            for (Line line = first; line != null; line = line.next()) {
                var runs = formatter.formatLine(line, true, true);
                if (runs.size() == 1 && runs.getSegment(0).isHidden()
                        && runs.getSegment(0).getItem() == LineSegment.BLOCK)
                    continue;
                if (started)
                    doc.insertString(doc.getLength(), "\n", null);
                started = true;
                Color blockBackground = formatter.getLineBackground(line);
                for (int i = 0; i < runs.size(); i++) {
                    var run = runs.getSegment(i);
                    if (run.isHidden() || run.length() == 0)
                        continue;
                    int format = run.getFormat();
                    var style = new SimpleAttributeSet();
                    Color fg = formatter.getColor(format);
                    if (fg != null)
                        StyleConstants.setForeground(style, fg);
                    Color bg = blockBackground != null ? blockBackground : formatter.getRunBackground(format);
                    if (bg != null)
                        StyleConstants.setBackground(style, bg);
                    int face = formatter.getStyle(format);
                    StyleConstants.setBold(style, (face & TextStyle.BOLD) != 0);
                    StyleConstants.setItalic(style, (face & TextStyle.ITALIC) != 0);
                    StyleConstants.setUnderline(style, formatter.getUnderline(format));
                    StyleConstants.setStrikeThrough(style, (face & TextStyle.STRIKETHROUGH) != 0);
                    style.addAttribute(Source.class, new Source(line, run.getBegin() - doc.getLength()));
                    doc.insertString(doc.getLength(), run.getText(), style);
                }
            }
            setCaretPosition(0);
            scrollRectToVisible(new java.awt.Rectangle(0, 0, 1, 1));
        } catch (BadLocationException e) {
            throw new IllegalStateException(e); // only offsets obtained from this document, on the EDT
        }
    }
}
