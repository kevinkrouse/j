/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** What the help command reads its argument as, before it opens a page. */
final class HelpTargetTest {
    @Test
    void aPageWithoutItsExtensionGetsOne() {
        assertEquals("structural-editing.html#quoted-insert", Help.target("structural-editing#quoted-insert"));
    }

    @Test
    void otherArgumentsPassThrough() {
        assertEquals("structural-editing.html#quoted-insert", Help.target("structural-editing.html#quoted-insert"));
        assertEquals("quotedInsert", Help.target("quotedInsert"));
        assertEquals("commands.html", Help.target("commands.html"));
        assertNull(Help.target(null));
    }
}
