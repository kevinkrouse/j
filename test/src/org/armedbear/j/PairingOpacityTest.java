/*
 * PairingOpacityTest.java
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
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */

package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.armedbear.j.mode.c.CMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Pairing opacity is the formatter's to declare, not a numeric flag
 * core reads off every line. A line whose flags happen to equal C's
 * STATE_DISABLED (14) is NEUTRAL for a formatter that does not use
 * that encoding; a disabled C line is OPAQUE for CFormatter. Both
 * the point query and the bulk query must agree.
 */
public class PairingOpacityTest {
    private static final int C_STATE_DISABLED = 14;
    private EditorHarness h;

    @AfterEach
    public void tearDown() {
        if (h != null)
            h.close();
    }

    /**
     * A formatter that answers both queries with NEUTRAL at every
     * offset and never declares a line opaque: the default contract a
     * non-C formatter gets.
     */
    private static final class NeutralFormatter extends Formatter {
        NeutralFormatter(Buffer buffer) {
            this.buffer = buffer;
        }

        @Override
        public LineSegmentList formatLine(Line line) {
            clearSegmentList();
            addSegment(getDetabbedText(line), 0);
            return segmentList;
        }

        @Override
        public FormatTable getFormatTable() {
            if (formatTable == null) {
                formatTable = new FormatTable(null);
                formatTable.addEntryFromPrefs(0, "text");
            }
            return formatTable;
        }

        @Override
        public Optional<LexicalContext> lexicalContextAt(Line line, int offset) {
            return Optional.of(LexicalContext.NEUTRAL);
        }

        @Override
        public Optional<LexicalContext[]> lexicalContexts(Line line, int end) {
            final int upto = Math.min(end, line.length());
            final LexicalContext[] out = new LexicalContext[upto + 1];
            java.util.Arrays.fill(out, LexicalContext.NEUTRAL);
            return Optional.of(out);
        }
    }

    /** A mode handing out {@link NeutralFormatter}, so the buffer is not C. */
    private static final class NeutralMode extends AbstractMode {
        NeutralMode() {
            super(9991, "PairingOpacityTest Neutral");
        }

        @Override
        public Formatter getFormatter(Buffer buffer) {
            return new NeutralFormatter(buffer);
        }
    }

    private static final Mode NEUTRAL_MODE = new NeutralMode();

    /** A buffer in the neutral mode, with the first line's flags forced to 14. */
    private void openNeutralWithFlags14() {
        h = EditorHarness.create("x = (1 + 2)\nsecond\n").mode(NEUTRAL_MODE);
        h.buffer().refreshParse();
        final Line line = h.buffer().getFirstLine();
        line.setFlags(C_STATE_DISABLED);
    }

    @Test
    public void flags14IsNeutralForANonCFormatter_point() {
        openNeutralWithFlags14();
        final Line line = h.buffer().getFirstLine();
        assertEquals(C_STATE_DISABLED, line.flags(), "fixture: flags are 14");
        assertEquals(LexicalContext.NEUTRAL,
                NEUTRAL_MODE.lexicalContext(h.buffer(), new Position(line, 5)));
        assertEquals(LexicalContext.NEUTRAL,
                NEUTRAL_MODE.lexicalContext(h.buffer(), new Position(line, 0)));
    }

    @Test
    public void flags14IsNeutralForANonCFormatter_bulk() {
        openNeutralWithFlags14();
        final Line line = h.buffer().getFirstLine();
        assertEquals(C_STATE_DISABLED, line.flags(), "fixture: flags are 14");
        final LexicalContext[] bulk =
                NEUTRAL_MODE.lexicalContexts(h.buffer(), line, line.length()).orElse(null);
        assertTrue(bulk != null, "the neutral formatter answers in bulk");
        for (int off = 0; off <= line.length(); ++off)
            assertEquals(LexicalContext.NEUTRAL, bulk[off],
                    "bulk at " + off + " on a flags-14 non-C line");
    }

    @Test
    public void disabledCLineIsOpaque_point() {
        h = EditorHarness.create("#if 0\nint x = \"s\"; /* c */ (1);\n#endif\n").mode(CMode.getMode());
        h.buffer().refreshParse();
        final Line line = h.buffer().getLine(1);
        assertEquals(C_STATE_DISABLED, line.flags(), "fixture: C disabled line");
        // A completed string and a closed block comment on the disabled
        // line must not make any position NEUTRAL: the whole line is OPAQUE.
        assertEquals(LexicalContext.OPAQUE,
                CMode.getMode().lexicalContext(h.buffer(), new Position(line, 9)));
        assertEquals(LexicalContext.OPAQUE,
                CMode.getMode().lexicalContext(h.buffer(), new Position(line, 18)));
        assertEquals(LexicalContext.OPAQUE,
                CMode.getMode().lexicalContext(h.buffer(), new Position(line, 24)));
    }

    @Test
    public void disabledCLineIsOpaque_bulk() {
        h = EditorHarness.create("#if 0\nint x = \"s\"; /* c */ (1);\n#endif\n").mode(CMode.getMode());
        h.buffer().refreshParse();
        final Line line = h.buffer().getLine(1);
        assertEquals(C_STATE_DISABLED, line.flags(), "fixture: C disabled line");
        final LexicalContext[] bulk =
                CMode.getMode().lexicalContexts(h.buffer(), line, line.length()).orElse(null);
        assertTrue(bulk != null, "C answers in bulk");
        for (int off = 0; off <= line.length(); ++off)
            assertEquals(LexicalContext.OPAQUE, bulk[off],
                    "bulk at " + off + " on a disabled C line");
    }

    @Test
    public void enabledCLineIsNotOpaque() {
        h = EditorHarness.create("int x = 1;\n").mode(CMode.getMode());
        final Line line = h.buffer().getFirstLine();
        assertTrue(line.flags() != C_STATE_DISABLED, "fixture: enabled C line");
        assertEquals(LexicalContext.NEUTRAL,
                CMode.getMode().lexicalContext(h.buffer(), new Position(line, 8)));
    }
}
