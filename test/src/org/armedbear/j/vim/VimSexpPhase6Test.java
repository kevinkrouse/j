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

import static org.junit.jupiter.api.Assertions.assertNull;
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
        h.keys("<I");
        assertSame(VimMode.INSERT, h.vimState().getMode());
        h.assertText("( a b)\n");
        h.assertCursorAt(0, 1);
        h.keys("<Esc>");
        h.keys(">I");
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

    // A replay must not re-arm the change flag: afterCommand returns early
    // while replaying, so a stale flag would store "." as the last change and
    // every later "." would repeat nothing.
    @Test
    void dotRepeatsAWrapTwice() {
        lisp("(a b c d e)").cursor(0, 3);
        h.keys("\\wx");
        h.keys("<Esc>");
        h.assertText("(a (x b) c d e)\n");
        h.cursor(0, 9);
        h.keys(".");
        h.assertText("(a (x b) (x c) d e)\n");
        h.keys("<Esc>");
        h.cursor(0, 15);
        h.keys(".");
        h.assertText("(a (x b) (x c) (x d) e)\n");
        h.keys("<Esc>");
    }

    // The take over happens before the command runs; a refusal gives the
    // selection and the caret back, so the next structural key is not
    // refused for a selection that is gone.
    @Test
    void aRefusedVisualWrapLeavesNoSelectionAndRestoresTheCaret() {
        lisp("(a b) c").cursor(0, 0);
        h.keys("vl\\w");
        assertSame(VimMode.NORMAL, h.vimState().getMode());
        assertNull(h.editor().getMark());
        h.assertCursorAt(0, 1);
        h.assertText("(a b) c\n");
        h.keys(">e");
        h.assertText("(b a) c\n");
    }

    // A linewise selection wraps its text: the indentation and the newline
    // stay where they are.
    @Test
    void aLinewiseVisualWrapTakesTheTextNotTheIndentation() {
        lisp("(a\n (b c)\n d)").cursor(1, 1);
        h.keys("V\\i");
        assertSame(VimMode.INSERT, h.vimState().getMode());
        h.assertText("(a\n ( (b c))\n d)\n");
    }

    // The structural command rows are changes: "." repeats them, as
    // vim-sexp's repeat.vim does.
    @Test
    void dotRepeatsTheDragRow() {
        lisp("(1 2 3 4)").cursor(0, 1);
        h.keys(">e");
        h.assertText("(2 1 3 4)\n");
        h.keys(".");
        h.assertText("(2 3 1 4)\n");
    }

    @Test
    void dotRepeatsTheSlurpRow() {
        lisp("(a (b) c)\n(d (e) f)").cursor(0, 3);
        h.keys(">)");
        h.assertText("(a (b c))\n(d (e) f)\n");
        h.cursor(1, 3);
        h.keys(".");
        h.assertText("(a (b c))\n(d (e f))\n");
    }
}
