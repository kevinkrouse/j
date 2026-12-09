/*
 * VimSexpPhase6Test.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.vim;

import static org.junit.jupiter.api.Assertions.assertSame;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.mode.lisp.LispMode;
import org.junit.jupiter.api.Test;

/** The Phase 6 structural rows and the thenInsert flag in a Lisp buffer. */
public class VimSexpPhase6Test {
    private EditorHarness h;

    private EditorHarness lisp(String text) {
        h = EditorHarness.create().mode(LispMode.getMode()).vim().value(text);
        return h;
    }

    @Test
    void wrapRowsEditAndEnterInsertModeAtTheCaret() {
        lisp("(a b c)").cursor(0, 3);
        h.keys("\\w");
        assertSame(VimMode.INSERT, h.vimState().getMode());
        h.assertText("(a ( b) c)\n");
        h.assertCursorAt(0, 4);
        h.keys("x");
        h.assertText("(a (x b) c)\n");
    }

    @Test
    void dotRepeatsTheCommandWithTheTypedTextAsOneChange() {
        lisp("(a b c d)").cursor(0, 3);
        h.keys("\\wx");
        h.keys("<Esc>");
        h.assertText("(a (x b) c d)\n");
        h.cursor(0, 11);
        h.keys(".");
        h.assertText("(a (x b) c (x d))\n");
        h.keys("<Esc>");
        assertSame(VimMode.NORMAL, h.vimState().getMode());
    }

    @Test
    void undoTakesBackTheWrapAndTheTypedTextInOneStep() {
        lisp("(a b c)").cursor(0, 3);
        h.keys("\\wx");
        h.keys("<Esc>");
        h.keys("u");
        h.assertText("(a b c)\n");
        assertSame(VimMode.NORMAL, h.vimState().getMode());
    }

    @Test
    void headAndTailInsertionRowsEnterInsertModeInsideTheForm() {
        lisp("(a b)").cursor(0, 3);
        h.keys("\\h");
        assertSame(VimMode.INSERT, h.vimState().getMode());
        h.assertText("( a b)\n");
        h.assertCursorAt(0, 1);
        h.keys("<Esc>");
        h.keys("\\l");
        assertSame(VimMode.INSERT, h.vimState().getMode());
        h.assertCursorAt(0, 5);
        h.keys("z");
        h.assertText("( a bz)\n");
    }

    @Test
    void visualWrapWrapsTheSelectionAndEntersInsertMode() {
        lisp("(a b c)").cursor(0, 3);
        h.keys("vw\\i");
        assertSame(VimMode.INSERT, h.vimState().getMode());
        h.assertText("(a ( b c))\n");
    }

    @Test
    void aRefusedWrapStaysInNormalModeWithoutAnUndoStep() {
        lisp("a b").cursor(0, 0);
        h.keys("\\i");
        assertSame(VimMode.NORMAL, h.vimState().getMode());
        h.assertText("a b\n");
        h.keys("u");
        h.assertText("a b\n");
    }

    @Test
    void dragAndSlurpRowsRepeatWithACount() {
        lisp("(1 2 3 4)").cursor(0, 1);
        h.keys("2>e");
        h.assertText("(2 3 1 4)\n");
        h.assertCursorAt(0, 5);
        lisp("(1 (2 3) 4 5)").cursor(0, 4);
        h.keys("2>)");
        h.assertText("(1 (2 3 4 5))\n");
    }

    @Test
    void raiseRepeatsWithACountAndSpliceDoesNot() {
        lisp("(0 (1 (2 3) 4))").cursor(0, 7);
        h.keys("2\\o");
        h.assertText("(2 3)\n");
        lisp("(0 (1 (2 3) 4))").cursor(0, 7);
        h.keys("2\\@");
        h.assertText("(0 (1 2 3 4))\n");
    }

    @Test
    void theOperatorStillFallsBackWhereNoRowMatches() {
        lisp("(a b)\n(c d)").cursor(0, 0);
        h.keys(">j");
        assertSame(VimMode.NORMAL, h.vimState().getMode());
        h.assertText("  (a b)\n  (c d)\n");
    }
}
