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
import org.armedbear.j.Property;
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

    @Test
    public void thePreferencesLeaveABlockCommentAlone() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        vim("(f\na ; one\n#|  (  a  )  \n\n\n\n   b |#\nc) ; two").keys("=-");
        // The block comment's text and its blank lines stay; the line
        // comments move, and the block comment between them does not set
        // their column.
        is("(f\n"
                + " a  ; one\n"
                + " #|  (  a  )  \n"
                + "\n"
                + "\n"
                + "\n"
                + " b |#\n"
                + " c)  ; two");
    }

    @Test
    public void aFullLineBlockCommentDoesNotSetTheColumn() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        vim("(f\na ; one\n#| a long full-line block comment here |#\nb) ; two").keys("=-");
        is("(f\n"
                + " a   ; one\n"
                + " #| a long full-line block comment here |#\n"
                + " b)  ; two");
    }

    @Test
    public void bracesAreNotLispBrackets() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        // Lisp's pairs are () and []: a brace is a constituent character.
        vim("(f {  a  } (  b  ))").keys("=-");
        is("(f {  a  } (b))");
    }
}
