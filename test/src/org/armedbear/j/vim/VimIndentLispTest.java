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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Property;
import org.armedbear.j.mode.lisp.LispMode;
import org.armedbear.j.mode.lisp.LispShellMode;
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

    /** Asserts ggVG= gives the same text with the cleanup preferences on as with them off. */
    private void cleanupKeepsLiterals(String text) {
        vim(text).keys("ggVG=");
        final String plain = h.value();
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        vim(text).keys("ggVG=");
        is(plain);
    }

    @Test
    public void cleanupDoesNotTreatASymbolBracketAsADelimiter() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(list 'foo[  bar)").keys("ggVG=");
        is("(list 'foo[  bar)");
    }

    @Test
    public void cleanupPreservesTheNewlineQuotedByABackslash() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(list abc\\\n)").keys("ggVG=");
        assertTrue(h.value().startsWith("(list abc\\\n"), h.value());
        assertTrue(h.value().endsWith(")"), h.value());
    }

    @Test
    public void aBarSymbolIsLiteral() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(f '|a  )|)").keys("==");
        is("(f '|a  )|)");
        // One that goes on to the next line keeps that line as it is.
        vim("(f '|a\n(  b  )  |)").keys("ggVG=");
        is("(f '|a\n(  b  )  |)");
    }

    // Lisp's indentation still reads the '"' as opening a string, so this
    // compares with the preferences off.
    @Test
    public void aQuoteInABarSymbolOpensNoString() {
        cleanupKeepsLiterals("(f '|\"|)\n(g \"(  a  )\")");
        assertTrue(h.value().endsWith("(g \"(  a  )\")"), h.value());
    }

    @Test
    public void blockCommentsNest() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(f\n#| a #| b |# (  c  ) |#\nd)").keys("=-");
        is("(f\n #| a #| b |# (  c  ) |#\n d)");
        vim("(f\n#| a \\#| b |# (  c  ) |#\nd)").keys("=-");
        is("(f\n #| a \\#| b |# (  c  ) |#\n d)");
    }

    @Test
    public void aNestedBlockCommentsDepthCarriesToTheNextLine() {
        cleanupKeepsLiterals("(f #| a #| b\n|# (  c  )  \n|# d)");
        assertTrue(h.value().contains("|# (  c  )  \n"), h.value());
    }

    private String shell(String text) {
        if (h != null)
            h.close();
        h = EditorHarness.create().mode(LispShellMode.getMode()).vim().value(text);
        h.keys("ggVG=");
        return h.value();
    }

    // The shell's formatter gives no lexical contexts, so the preferences
    // are off there: a multi-line string, a block comment and the prompt's
    // trailing space all stay.
    @Test
    public void thePreferencesLeaveTheLispShellAlone() {
        final String[] texts = {"(format t \"a\n(  b  )  \")", "(f #| a\n(  b  )  \n|# c)", "* (foo)\n* "};
        final String[] plain = new String[texts.length];
        for (int i = 0; i < texts.length; i++)
            plain[i] = shell(texts[i]);
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        for (int i = 0; i < texts.length; i++)
            assertEquals(plain[i], shell(texts[i]));
        assertTrue(plain[0].contains("(  b  )  \")") && plain[1].contains("(  b  )  \n")
                && plain[2].endsWith("* "), String.join("|", plain));
    }
}
