/*
 * FilterBar.java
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

package org.armedbear.j.transients;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.ImageIcon;
import javax.swing.JComponent;
import javax.swing.JTextField;
import org.armedbear.j.Buffer;
import org.armedbear.j.DefaultTheme;
import org.armedbear.j.Display;
import org.armedbear.j.Editor;
import org.armedbear.j.Formatter;
import org.armedbear.j.transients.Transient.Button;
import org.armedbear.j.transients.Transient.Cycle;
import org.armedbear.j.transients.Transient.Item;
import org.armedbear.j.transients.Transient.Option;
import org.armedbear.j.transients.Transient.Pick;
import org.armedbear.j.transients.Transient.Switch;
import org.armedbear.j.util.Icons;
import org.armedbear.j.util.Utilities;

/**
 * A strip over a window of the filters on its view, as the log's branch and
 * author, from {@code Mode.getFilters}. An option is a label with its key's
 * letter lit and a shaded box after it, holding its value and a "▾" or, when
 * open, the field a value is typed in; a switch is its key and name, or its
 * icon alone, lit when set; a button is its icon alone. A click picks a
 * value or turns a switch over, as the popup does, and one on a chip's "×"
 * clears it. It never takes the focus but for the field a value is typed in.
 */
public final class FilterBar extends JComponent {
    private static final int PAD = 3;
    // The least a field over a chip is wide.
    private static final int FIELD_COLUMNS = 30;

    private final Editor editor;
    private List<Chip> chips = List.of();
    private OptionField optionField;
    private Option fieldOption;

    // A filter as drawn: its key, then the chip, then "×" when set. An
    // icon chip (a switch's or a button's) draws icon instead of text. A
    // field chip draws no key of its own: its label, with the key's letter
    // lit, stands in for it, and the shaded box after it holds the field.
    private record Chip(Item item, int keyX, int x, int width, int clearX, String text, String icon, boolean set,
            String label, int labelKey, int boxX, int boxWidth) {
        Chip(Item item, int keyX, int x, int width, int clearX, String text, String icon, boolean set) {
            this(item, keyX, x, width, clearX, text, icon, set, null, -1, 0, 0);
        }
    }

    // Whether the mouse is over the open field's box, which lights it.
    private boolean fieldHover;

    // Tab and Shift+Tab move between the fields, keeping what was typed.
    // They are taken here, ahead of the focus manager's own traversal,
    // which would move the focus out of the bar before it ever saw them.
    private final java.awt.KeyEventDispatcher tabKeys = e -> {
        final OptionField f = optionField;
        if (f == null
                || e.getID() != KeyEvent.KEY_PRESSED
                || e.getKeyCode() != KeyEvent.VK_TAB
                || e.getComponent() != f.field())
            return false;
        moveField(!e.isShiftDown());
        return true;
    };

    public FilterBar(Editor editor) {
        this.editor = editor;
        setLayout(null);
        setFocusable(false);
        setToolTipText("");
        final MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (e.getButton() == MouseEvent.BUTTON1)
                    clicked(e.getX());
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                final boolean on = chipAt(e.getX()) != null;
                setCursor(Cursor.getPredefinedCursor(on ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    /** Lays the chips out again from the mode's filters and their values. */
    public void refresh() {
        final List<? extends Item> items = editor.getMode().getFilters(editor);
        final Font plain = Display.getPlainFont();
        final FontMetrics fm = Utilities.getFontMetrics(plain);
        final FontMetrics bfm = Utilities.getFontMetrics(plain.deriveFont(Font.BOLD));
        final int cw = Display.getCharWidth();
        final List<Chip> out = new ArrayList<>();
        int x = cw;
        for (Item item : items == null ? List.<Item>of() : items) {
            final boolean set;
            final String text;
            final String icon;
            switch (item) {
                case Switch sw when sw.binding() != null -> {
                    set = Boolean.TRUE.equals(sw.binding().get(editor));
                    text = sw.description();
                    icon = sw.icon();
                }
                case Option o when o.binding() != null -> {
                    final String value = o.binding().get(editor);
                    final boolean has = value != null && !value.isEmpty();
                    set = has && !(o.chooser() instanceof Cycle c && value.equals(c.values().get(0)));
                    text = has ? o.description() + ": " + value + " ▾" : o.description() + " ▾";
                    icon = null;
                }
                case Button b -> {
                    set = true; // A button is always there to click: no "×".
                    text = b.description();
                    icon = b.icon();
                }
                default -> {
                    continue;
                }
            }
            // An icon chip is as wide as the icon, with a little room.
            final int iconWidth = icon == null ? -1 : Display.getCharHeight() + cw / 2;
            final boolean option = item instanceof Option && icon == null;
            final boolean open = item == fieldOption && option;
            final String label = option ? item.description() + ":" : null;
            final int labelKey = option ? label.indexOf(item.key()) : -1;
            final int labelWidth = option ? fm.stringWidth(label) + cw / 2 : 0;
            final int boxWidth = option
                    ? open ? FIELD_COLUMNS * cw : fm.stringWidth(boxText(item, text)) + cw
                    : 0;
            final int boxX = option ? x + labelWidth : 0;
            final int width = icon != null ? iconWidth : option ? labelWidth + boxWidth : fm.stringWidth(text) + cw;
            final int keyX = x;
            if (!option && icon == null)
                x += bfm.stringWidth(item.key()) + cw / 2;
            // An icon chip is never cleared: a switch's own click turns it back off.
            final int clearX = set && icon == null && !(item instanceof Button) ? x + width + cw / 2 : -1;
            out.add(new Chip(item, keyX, x, width, clearX, text, icon, set, label, labelKey, boxX, boxWidth));
            x += width + (clearX >= 0 ? cw / 2 + fm.stringWidth("×") : 0) + 2 * cw;
        }
        chips = out;
        if (optionField != null)
            for (Chip c : out)
                if (c.item() == fieldOption)
                    optionField.field()
                            .setBounds(
                                c.boxX() + 2,
                                PAD + 1,
                                c.boxWidth() - arrowWidth(fm) - 4,
                                Display.getCharHeight() - 2);
        revalidate();
        repaint();
    }

    // The "▾" at the right of the field's box, which the field leaves clear.
    private static int arrowWidth(FontMetrics fm) {
        return fm.stringWidth("▾") + Display.getCharWidth() / 2;
    }

    // What a closed option's box holds: its value and arrow, not its label.
    private static String boxText(Item item, String text) {
        final String prefix = item.description() + ": ";
        return text.startsWith(prefix) ? text.substring(prefix.length()) : "▾";
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(super.getPreferredSize().width, Display.getCharHeight() + 2 * PAD);
    }

    private Formatter formatter() {
        return editor.getFormatter();
    }

    @Override
    protected void paintComponent(Graphics g) {
        final Graphics2D g2d = (Graphics2D) g;
        Display.setRenderingHints(g2d);
        final Formatter f = formatter();
        final Color bg = f.getBackgroundColor();
        final Color text = f.getColor(0);
        g2d.setColor(DefaultTheme.blend(bg, text, 0.04));
        g2d.fillRect(0, 0, getWidth(), getHeight());
        g2d.setColor(DefaultTheme.blend(bg, text, 0.2));
        g2d.drawLine(0, getHeight() - 1, getWidth(), getHeight() - 1);
        final Font plain = Display.getPlainFont();
        final FontMetrics fm = Utilities.getFontMetrics(plain);
        final int ascent = fm.getAscent();
        final int ch = Display.getCharHeight();
        final int cw = Display.getCharWidth();
        for (Chip c : chips) {
            if (c.label() != null) {
                // The box lights on hover only when its field is open.
                g2d.setFont(plain);
                g2d.setColor(DefaultTheme.blend(bg, text, 0.7));
                final String label = c.label();
                if (c.labelKey() < 0)
                    g2d.drawString(label, c.x() + cw / 2, PAD + ascent);
                else {
                    g2d.drawString(label.substring(0, c.labelKey()), c.x() + cw / 2, PAD + ascent);
                    final int keyOffset = fm.stringWidth(label.substring(0, c.labelKey()));
                    final String keyChar = label.substring(c.labelKey(), c.labelKey() + 1);
                    g2d.setFont(plain.deriveFont(Font.BOLD));
                    g2d.setColor(f.getHoverLinkColor());
                    g2d.drawString(keyChar, c.x() + cw / 2 + keyOffset, PAD + ascent);
                    g2d.setFont(plain);
                    g2d.drawString(
                        label.substring(c.labelKey() + 1),
                        c.x() + cw / 2 + keyOffset + fm.stringWidth(keyChar),
                        PAD + ascent);
                }
                final boolean open = c.item() == fieldOption;
                Display.fillChip(
                    g2d,
                    DefaultTheme.blend(bg, text, open && fieldHover ? 0.22 : c.set() ? 0.14 : 0.07),
                    c.boxX(),
                    PAD,
                    c.boxWidth(),
                    ch);
                if (!open) {
                    g2d.setColor(c.set() ? text : DefaultTheme.blend(bg, text, 0.6));
                    g2d.drawString(boxText(c.item(), c.text()), c.boxX() + cw / 2, PAD + ascent);
                }
            } else {
                if (c.icon() == null) {
                    g2d.setFont(plain.deriveFont(Font.BOLD));
                    g2d.setColor(f.getHoverLinkColor());
                    g2d.drawString(c.item().key(), c.keyX(), PAD + ascent);
                }
                Display.fillChip(g2d, DefaultTheme.blend(bg, text, c.set() ? 0.14 : 0.07), c.x(), PAD, c.width(), ch);
                if (c.icon() != null) {
                    final ImageIcon icon = Icons.getIconFromFile(
                        c.icon(),
                        ch - 2 * PAD,
                        c.set() ? text : DefaultTheme.blend(bg, text, 0.5));
                    if (icon != null)
                        icon.paintIcon(
                            this,
                            g2d,
                            c.x() + (c.width() - icon.getIconWidth()) / 2,
                            PAD + (ch - icon.getIconHeight()) / 2);
                } else {
                    g2d.setFont(plain);
                    g2d.setColor(c.set() ? text : DefaultTheme.blend(bg, text, 0.5));
                    g2d.drawString(c.text(), c.x() + cw / 2, PAD + ascent);
                }
            }
            if (c.set() && c.clearX() >= 0) {
                g2d.setFont(plain);
                g2d.setColor(DefaultTheme.blend(bg, text, 0.5));
                g2d.drawString("×", c.clearX(), PAD + ascent);
            }
        }
    }

    // Clicks.

    private Chip chipAt(int x) {
        for (Chip c : chips)
            if (x >= c.keyX() && x < c.x() + c.width()
                    || c.clearX() >= 0 && x >= c.clearX() && x < c.clearX() + clearWidth())
                return c;
        return null;
    }

    private static int clearWidth() {
        return Utilities.getFontMetrics(Display.getPlainFont()).stringWidth("×");
    }

    /** A click at x: a chip picks its value, or turns its switch over; its "×" clears it. */
    void clicked(int x) {
        final Chip c = chipAt(x);
        if (c == null)
            return;
        final boolean clear = c.clearX() >= 0 && c.set() && x >= c.clearX();
        switch (c.item()) {
            case Switch sw -> {
                closeField();
                sw.binding().set(editor, !clear && !c.set());
                refreshAll(editor.getBuffer());
            }
            case Option o -> {
                if (clear) {
                    // Its field closed first, as closing would set what it holds.
                    closeField();
                    set(o, o.chooser() instanceof Cycle cycle ? cycle.values().get(0) : "");
                } else
                    choose(o);
            }
            case Button b -> run(b);
            default -> {}
        }
    }

    // Runs a button's command, as the popup runs a command's.
    private void run(Button b) {
        closeField();
        editor.getDispatcher().actionPerformed(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, b.command()));
    }

    /** Picks the value of the option of that name, as choose does; false if the bar has none. */
    public boolean choose(String name) {
        for (Chip c : chips)
            if (c.item() instanceof Option o && o.name().equals(name)) {
                choose(o);
                return true;
            }
        return false;
    }

    /** Picks option's value: the next of a cycle, else typed in a field over its chip. */
    public void choose(Option o) {
        closeField();
        if (o.chooser() instanceof Cycle cycle) {
            final List<String> values = cycle.values();
            final int i = values.indexOf(o.binding().get(editor));
            set(o, values.get((i + 1) % values.size()));
            return;
        }
        Chip chip = null;
        for (Chip c : chips)
            if (c.item() == o)
                chip = c;
        if (chip == null)
            return;
        fieldOption = o;
        optionField =
                new OptionField(o, editor, o.binding().get(editor), this::acceptField, v -> set(o, v), this::escape);
        final JTextField field = optionField.field();
        final OptionField mine = optionField;
        field.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                // Only this field's own loss closes it: moving to the next
                // field closes this one first, and the old field's focus
                // loss arrives after the new one is open.
                if (!e.isTemporary() && optionField == mine)
                    closeField();
            }
        });
        // Tab and Shift+Tab move to the next and previous field, taken
        // ahead of the focus manager, which would eat them as traversal.
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(tabKeys);
        // A mouse-over state on the box: the field is editable, unlike the
        // chips, and the box lights when the mouse is on it.
        field.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                fieldHover = true;
                repaint();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                fieldHover = false;
                repaint();
            }
        });
        add(field);
        // Lays the chips out around the field, and places it.
        refresh();
        optionField.start();
    }

    // Tab from the open field: the next or previous field chip, keeping
    // what was typed. A checklist's value is told as it changes and on
    // close; a plain field's is only what Enter keeps, so keep it here.
    private void moveField(boolean forward) {
        final Option o = fieldOption;
        final OptionField f = optionField;
        if (o == null || f == null)
            return;
        final Option next = neighbour(o, forward);
        final String value = f.field().getText();
        final boolean checklist = o.chooser() instanceof Pick p && p.several();
        closeField();
        if (next != null) {
            if (!checklist)
                set(o, value.strip());
            choose(next);
        } else
            editor.setFocusToDisplay();
    }

    // The next or previous option whose value is typed in a field, from o,
    // or null when none is; a cycle's value is picked, not typed, so it is
    // skipped.
    private Option neighbour(Option o, boolean forward) {
        final List<Chip> list = chips;
        int i = 0;
        for (; i < list.size(); ++i)
            if (list.get(i).item() == o)
                break;
        for (int j = i + (forward ? 1 : -1); j >= 0 && j < list.size(); j += forward ? 1 : -1)
            if (list.get(j).item() instanceof Option n && !(n.chooser() instanceof Cycle))
                return n;
        return null;
    }

    /** Sets the filter whose field is open to value, and closes the field. */
    public void acceptField(String value) {
        final Option o = fieldOption;
        closeField();
        if (o != null)
            set(o, value == null ? "" : value.strip());
        editor.setFocusToDisplay();
    }

    private void escape() {
        closeField();
        editor.setFocusToDisplay();
    }

    private void closeField() {
        if (optionField == null)
            return;
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(tabKeys);
        final OptionField f = optionField;
        optionField = null;
        fieldOption = null;
        fieldHover = false;
        f.close();
        // Removing a focused field sends the focus to the next component,
        // as a location bar, which would take it for an instant.
        if (f.field().isFocusOwner())
            editor.setFocusToDisplay();
        remove(f.field());
        refresh();
    }

    // Sets a filter, then every window on the buffer shows it.
    private void set(Option o, String value) {
        o.binding().set(editor, value);
        refreshAll(editor.getBuffer());
    }

    /** What a change to buffer's values asks of every window on it: its filter bar laid out again, and its text shown. */
    public static void refreshAll(Buffer buffer) {
        for (Editor ed : Editor.getEditorList())
            if (ed.getBuffer() == buffer) {
                ed.updateFilterBar();
                ed.updateDisplay();
            }
    }

    /** The field a value is being typed in, or null. */
    public JTextField getField() {
        return optionField == null ? null : optionField.field();
    }

    /** Where option's chip is drawn, for tests to click. */
    public Rectangle boundsOf(Item o) {
        for (Chip c : chips)
            if (c.item() == o)
                return new Rectangle(c.x(), PAD, c.width(), Display.getCharHeight());
        return null;
    }

    /** Where option's "×" is drawn, or null when it is unset or has none. */
    public Rectangle clearBoundsOf(Item o) {
        for (Chip c : chips)
            if (c.item() == o && c.set() && c.clearX() >= 0)
                return new Rectangle(c.clearX(), PAD, clearWidth(), Display.getCharHeight());
        return null;
    }

    /** The filters drawn, in order, for tests. */
    List<Item> items() {
        final List<Item> out = new ArrayList<>();
        for (Chip c : chips)
            out.add(c.item());
        return out;
    }

    /** The chips as text, for tests: "-b branch ▾", "-a author: kk ▾ ×". */
    public List<String> text() {
        final List<String> out = new ArrayList<>();
        for (Chip c : chips)
            out.add(c.item().key() + " " + c.text() + (c.clearX() >= 0 ? " ×" : ""));
        return out;
    }

    @Override
    public String getToolTipText(MouseEvent e) {
        final Chip c = chipAt(e.getX());
        if (c == null)
            return null;
        if (c.clearX() >= 0 && c.set() && e.getX() >= c.clearX())
            return "Clear " + c.item().description();
        // The keybinding, as the chip shows it: a letter for a filter, a
        // named key for the rerun button.
        return c.item().description() + " (" + c.item().key() + ')';
    }
}
