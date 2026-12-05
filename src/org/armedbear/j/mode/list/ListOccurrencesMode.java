/*
 * ListOccurrencesMode.java
 *
 * Copyright (C) 2000-2005 Peter Graves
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

package org.armedbear.j.mode.list;

import static org.armedbear.j.Constants.*;

import java.awt.event.KeyEvent;
import java.util.List;
import javax.swing.JPopupMenu;
import org.armedbear.j.AbstractMode;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.Formatter;
import org.armedbear.j.KeyMap;
import org.armedbear.j.Mode;
import org.armedbear.j.Property;
import org.armedbear.j.transients.Transient;

public final class ListOccurrencesMode extends AbstractMode implements Mode {
    private static final ListOccurrencesMode mode = new ListOccurrencesMode();

    private ListOccurrencesMode() {
        super(LIST_OCCURRENCES_MODE, LIST_OCCURRENCES_MODE_NAME);
        setProperty(Property.VERTICAL_RULE, 0);
        setProperty(Property.SHOW_LINE_NUMBERS, false);
        setProperty(Property.SHOW_CHANGE_MARKS, false);
        setProperty(Property.HIGHLIGHT_MATCHING_BRACKET, false);
        setProperty(Property.HIGHLIGHT_BRACKETS, false);
    }

    public static final ListOccurrencesMode getMode() {
        return mode;
    }

    @Override
    public JPopupMenu getContextMenu(Editor editor) {
        return null;
    }

    @Override
    public Formatter getFormatter(Buffer buffer) {
        return new ListOccurrencesFormatter(buffer);
    }

    @Override
    public String getTransientTag() {
        return "Results";
    }

    // The search's chips over the listing: pattern, files, switches, preview, rerun.
    @Override
    public List<Transient.Item> getFilters(Editor editor) {
        return ListOccurrencesFilters.of(editor);
    }

    @Override
    protected void setKeyMapDefaults(KeyMap km) {
        km.mapKey(VK_DOUBLE_MOUSE_1, 0, "mouseFindOccurrence");
        km.mapKey(VK_MOUSE_2, 0, "mouseFindOccurrence");
        listKeys(km);
    }

    // Enter visits, Ctrl Enter or Ctrl R reruns, Ctrl Shift Enter visits and
    // kills the list, and a letter picks a chip: p pattern, i ignore case,
    // ... These are the modal keys too: the listing is read-only, so in
    // vim's normal mode they win over vim's, as the log's do.
    private static void listKeys(KeyMap km) {
        km.mapKey(KeyEvent.VK_ENTER, 0, "findOccurrenceAtDot");
        km.mapKey(KeyEvent.VK_G, CTRL_MASK | SHIFT_MASK, "findOccurrenceAtDot");
        km.mapKey(KeyEvent.VK_ENTER, CTRL_MASK | SHIFT_MASK, "findOccurrenceAtDotAndKillList");
        km.mapKey('p', "listOccurrencesFilter pattern");
        km.mapKey('r', "listOccurrencesFilter replace");
        km.mapKey('f', "listOccurrencesFilter files");
        km.mapKey('s', "listOccurrencesFilter search in");
        km.mapKey('x', "listOccurrencesFilter regex");
        km.mapKey('i', "listOccurrencesFilter ignore case");
        km.mapKey('w', "listOccurrencesFilter whole words");
        km.mapKey('l', "listOccurrencesFilter list occurrences");
        km.mapKey('v', "listOccurrencesFilter preview");
        km.mapKey(KeyEvent.VK_ENTER, CTRL_MASK, "rerunSearch");
        km.mapKey(KeyEvent.VK_R, CTRL_MASK, "rerunSearch");
    }

    private static KeyMap modalKeyMap;

    @Override
    public synchronized KeyMap getModalKeyMap() {
        if (modalKeyMap == null) {
            modalKeyMap = new KeyMap();
            listKeys(modalKeyMap);
        }
        return modalKeyMap;
    }
}
