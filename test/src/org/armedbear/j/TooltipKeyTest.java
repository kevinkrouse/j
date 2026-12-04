/*
 * TooltipKeyTest.java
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

import org.junit.jupiter.api.Test;

/**
 * The key a tooltip shows for a command: the label with the key when the
 * command has one, the label alone when it does not, and the Changes tab's
 * default key that makes its tooltip say anything at all.
 */
public class TooltipKeyTest {

    @Test
    public void theChangesTabHasAFocusKey() {
        final KeyMapping mapping = KeyMap.getGlobalKeyMap().getKeyMapping("sidebarListChanges");
        assertEquals("Shift Alt B", mapping.getKeyText());
    }

    @Test
    public void theLabelCarriesTheKeyWhenThereIsOne() {
        EditorHarness h = EditorHarness.create("x\n");
        try {
            Editor editor = h.editor();
            assertEquals("Buffers (Alt B)", Menu.labelWithKey(editor, "Buffers", "sidebarListBuffers"));
            assertEquals("Changes (Shift Alt B)", Menu.labelWithKey(editor, "Changes", "sidebarListChanges"));
            assertEquals("Nothing", Menu.labelWithKey(editor, "Nothing", "noSuchCommand"));
        }
        finally {
            h.close();
        }
    }

    @Test
    public void noEditorMeansNoKey() {
        assertEquals("Buffers", Menu.labelWithKey(null, "Buffers", "sidebarListBuffers"));
        // A button with no frame to ask: the label alone, no key, no throw.
        ToolBarButton button = new ToolBarButton(null, "save", e -> {});
        button.setToolTipText("Save");
        assertEquals("Save", button.getToolTipText());
    }
}
