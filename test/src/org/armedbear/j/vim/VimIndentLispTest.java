/*
 * VimIndentLispTest.java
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
import org.junit.jupiter.api.Test;

/** ==, =- and Visual = over forms, and the indent preferences, in a Lisp buffer. */
public class VimIndentLispTest extends VimIndentExamples {
    @Override
    protected EditorHarness open(String text) {
        return EditorHarness.create().mode(LispMode.getMode()).vim().value(text);
    }

    // A top-level comment is no element: == reindents the comment's own
    // line, not the next form.
    @Test
    public void doubledEqualsOnATopLevelCommentReindentsTheCommentLine() {
        vim("  ;; c\n(defn f []\n1)").cursor(0, 4).keys("==");
        is(";; c\n(defn f []\n1)");
        at(0, 2);
    }
}
