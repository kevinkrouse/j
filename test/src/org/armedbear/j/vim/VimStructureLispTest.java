/*
 * VimStructureLispTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.vim;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.mode.lisp.LispMode;
import org.armedbear.j.mode.lisp.LispShellMode;
import org.armedbear.j.mode.text.PlainTextMode;
import org.junit.jupiter.api.Test;

/** The element motions and text objects in a Lisp buffer, and their absence elsewhere. */
public class VimStructureLispTest extends VimStructureExamples {
    @Override
    protected EditorHarness open(String text) {
        return EditorHarness.create().mode(LispMode.getMode()).vim().value(text);
    }

    @Test
    public void sharpQuoteIsAPrefix() {
        vim("(a #'b c)").cursor(0, 3).keys("vie");
        selected("#'b");
        h.keys("<Esc>").cursor(0, 1).keys("W");
        at(0, 3);
        h.keys("W");
        at(0, 7);
    }

    @Test
    public void aBlockCommentIsAComment() {
        vim("(f #| one two |# x)").cursor(0, 6).keys("W");
        at(0, 10);
        h.cursor(0, 6).keys("vie");
        selected("#| one two |#");
    }

    @Test
    public void aeKeepsTheNewlineEndingASurvivingComment() {
        vim("(a ; note\n b)").cursor(1, 1).keys("dae");
        is("(a ; note\n)");
        vim("(a ; note  \n b)").cursor(1, 1).keys("dae");
        is("(a ; note  \n)");
    }

    @Test
    public void aeDeletingACommentDoesNotMergeAtoms() {
        vim("(foo; note\n bar)").cursor(0, 5).keys("dae");
        is("(foo bar)");
    }

    @Test
    public void withoutAReaderTheKeysAreCoreOnes() {
        h = EditorHarness.create().mode(PlainTextMode.getMode()).vim().value("(a (b c) d)");
        h.cursor(0, 1).keys("WW");
        at(0, 6);
        h.cursor(0, 6).keys("vif");
        selected("c");
    }

    // The shell's backend has no element reader: the keys are the core ones,
    // and the text objects and [e ]e select nothing.
    @Test
    public void inALispShellTheKeysAreCoreOnes() {
        h = EditorHarness.create().mode(LispShellMode.getMode()).vim().value("(1 (a b))\n(d (c d) 2)");
        h.cursor(1, 1).keys("WW");
        at(1, 6);
        h.cursor(1, 9).keys("[[");
        at(0, 0);
        h.cursor(1, 4).keys("vif");
        selected("c");
        h.keys("<Esc>").cursor(1, 1).keys("]e");
        org.junit.jupiter.api.Assertions.assertSame(VimMode.NORMAL, h.vimState().getMode());
        h.cursor(1, 1).keys("dae");
        is("(1 (a b))\n(d (c d) 2)");
        // The shift operator is the core one, not a structural row.
        h.cursor(0, 0).keys(">j");
        is("  (1 (a b))\n  (d (c d) 2)");
    }
}
