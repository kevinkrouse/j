/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import org.armedbear.j.mode.lisp.LispMode;
import org.armedbear.j.mode.text.PlainTextMode;
import org.junit.jupiter.api.Test;

public class SexpCommandsTest {
    @Test
    void lispApiWrappersAndNamedCommandsKeepTheirMotionAndSelectionBehavior() {
        EditorHarness h = EditorHarness.create("(alpha beta) tail").mode(LispMode.getMode());
        try {
            LispMode.forwardSexp();
            assertEquals(12, h.editor().getDotOffset());
            LispMode.backwardSexp();
            assertEquals(0, h.editor().getDotOffset());
            h.editor().executeCommand("downList");
            assertEquals(1, h.editor().getDotOffset());
            LispMode.backwardUpList();
            assertEquals(0, h.editor().getDotOffset());
            LispMode.markSexp();
            assertEquals(0, h.editor().getMark().getOffset());
            assertEquals(12, h.editor().getDotOffset());
            assertEquals(12, h.editor().getDisplay().getCaretCol());
            h.assertText("(alpha beta) tail\n");
        }
        finally { h.close(); }
    }

    @Test
    void unsupportedModeDoesNotBorrowCommonLispOrDestroySelection() {
        EditorHarness h = EditorHarness.create("(alpha) tail").mode(PlainTextMode.getMode()).cursor(0, 2);
        try {
            Position mark = new Position(h.buffer().getFirstLine(), 1);
            h.editor().setMark(mark);
            h.editor().executeCommand("forwardSexp");
            assertEquals(2, h.editor().getDotOffset());
            assertSame(mark, h.editor().getMark());
            assertEquals(1, mark.getOffset());
            h.assertText("(alpha) tail\n");
        }
        finally { h.close(); }
    }
}
