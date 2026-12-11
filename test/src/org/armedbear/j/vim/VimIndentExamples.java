/*
 * VimIndentExamples.java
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
import static org.junit.jupiter.api.Assertions.assertSame;

import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * vim-sexp's ==, =- and Visual =, as nvim with vim-sexp does them, and the
 * indent preferences, in every mode with reader forms: each dialect's test
 * extends this with its own buffer. Only parentheses, strings and line
 * comments appear here, which every dialect reads and indents alike: a call
 * with nothing after its operator indents its arguments one column, else
 * under the first argument.
 */
public abstract class VimIndentExamples {
    protected EditorHarness h;

    /** A Vim-mode buffer of the dialect under test, holding the text. */
    protected abstract EditorHarness open(String text);

    @AfterEach
    public void closeHarness() {
        if (h != null)
            h.close();
        Editor.preferences().removeProperty(Property.INDENT_REMOVES_EXTRA_WHITESPACE.key());
        Editor.preferences().removeProperty(Property.INDENT_ALIGNS_COMMENTS.key());
    }

    protected EditorHarness vim(String text) {
        if (h != null)
            h.close();
        h = open(text);
        return h;
    }

    protected void at(int line, int offset) {
        assertEquals(line, h.lineNumber(), "line");
        assertEquals(offset, h.offset(), "offset");
    }

    protected void is(String expected) {
        assertEquals(expected, h.value());
    }

    protected static void prefer(Property property) {
        Editor.preferences().setProperty(property, "true");
    }

    private static final String DEEP = "(a\n(b\n(c\nd)))";

    // ------------------------------------------------------------- ==

    @Test
    public void doubledEqualsIndentsTheEnclosingFormAndKeepsTheCaret() {
        vim(DEEP).cursor(3, 0).keys("==");
        is("(a\n(b\n (c\n  d)))");
        at(3, 2);
    }

    @Test
    public void doubledEqualsCountsFormsOutward() {
        vim(DEEP).cursor(3, 0).keys("2==");
        is("(a\n (b\n  (c\n   d)))");
        at(3, 3);
        // A count past the top-level form stops at the top-level form.
        vim(DEEP).cursor(3, 0).keys("9==");
        is("(a\n (b\n  (c\n   d)))");
    }

    @Test
    public void doubledEqualsOnADelimiterTakesThatForm() {
        vim(DEEP).cursor(1, 0).keys("==");
        is("(a\n (b\n  (c\n   d)))");
        at(1, 1);
    }

    @Test
    public void doubledEqualsAtTheTopLevelTakesTheElement() {
        vim("  x\n(a\nb)").cursor(0, 2).keys("==");
        is("x\n(a\nb)");
        at(0, 0);
    }

    @Test
    public void doubledEqualsIsOneUndoStepAndRepeats() {
        vim("(a\nb)\n(c\nd)").cursor(1, 0).keys("==");
        is("(a\n b)\n(c\nd)");
        h.keys("u");
        is("(a\nb)\n(c\nd)");
        h.keys("==jj.");
        is("(a\n b)\n(c\n d)");
    }

    // ------------------------------------------------------------- =-

    @Test
    public void equalsMinusIndentsTheTopLevelForm() {
        vim("(a\n(b\nc))\n\n(d\ne)").cursor(2, 0).keys("=-");
        is("(a\n (b\n  c))\n\n(d\ne)");
        at(2, 2);
    }

    // A reader that cannot read the caret's form says so, as the other
    // structural refusals do.
    @Test
    public void doubledEqualsOnAnIncompleteFormRefusesWithAMessage() {
        vim("(defn f []\n(let [a 1]\n a)").cursor(0, 0).keys("==");
        is("(defn f []\n(let [a 1]\n a)");
        assertEquals("No complete form to reindent", h.status());
    }

    @Test
    public void equalsMinusAtTheTopLevelTakesTheElement() {
        vim("  x\n(a\nb)").cursor(0, 2).keys("=-");
        is("x\n(a\nb)");
    }

    // Only the reindent is the change: a refused =- leaves . repeating the
    // change before it.
    @Test
    public void aRefusedEqualsMinusKeepsTheLastChange() {
        vim("abcd\n(unclosed").cursor(0, 0).keys("xj0=-");
        assertEquals("No complete form to reindent", h.status());
        h.keys("k0.");
        is("cd\n(unclosed");
    }

    // ------------------------------------------------------ = and Visual =

    @Test
    public void equalsWithAMotionTakesJustTheLines() {
        vim("(a\nb\nc)").cursor(0, 1).keys("=j");
        is("(a\n b\nc)");
        at(0, 0);
    }

    @Test
    public void visualEqualsTakesWholeTheFormsItTakesPartOf() {
        // From the opener of (b ...) to c: the whole of that form.
        vim("(a\n(b\nc\nd))").cursor(2, 0).keys("vk=");
        is("(a\n (b\n  c\n  d))");
        assertSame(VimMode.NORMAL, h.vimState().getMode());
        at(1, 1);
    }

    @Test
    public void visualEqualsInsideAFormTakesItsElements() {
        // b and c are whole elements of (b c d): d's line stays.
        vim("(a\n(b\nc\nd))").cursor(1, 1).keys("vj=");
        is("(a\n (b\n  c\nd))");
    }

    @Test
    public void visualLineEqualsTakesWholeTheFormsItTakesPartOf() {
        vim("(a\n(b\nc\nd))").cursor(1, 0).keys("V=");
        is("(a\n (b\n  c\n  d))");
    }

    // ------------------------------------------------ extra whitespace

    @Test
    public void extraWhitespaceStaysByDefault() {
        vim("(f\n(   g a)   \n(a c   ))").keys("=-");
        is("(f\n (   g a)   \n (a c   ))");
    }

    @Test
    public void extraWhitespaceGoesJustInsideDelimiters() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(f\n(   g a)   \n(a   c   ))").keys("=-");
        // Runs between elements are alignment and stay.
        is("(f\n (g a)\n (a   c))");
    }

    @Test
    public void aCloserMovesUpToTheElementBeforeIt() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(f\n(a c\n\n    ))\n(g)").cursor(0, 0).keys("=-");
        is("(f\n (a c))\n(g)");
    }

    @Test
    public void anOpenerEndingItsLineTakesUpTheNextElement() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(f\n(\ng a))").keys("=-");
        is("(f\n (g a))");
    }

    @Test
    public void aCommentKeepsTheCloserOnItsOwnLine() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(f\n(a ; c\n))").keys("=-");
        is("(f\n (a ; c\n  ))");
    }

    @Test
    public void stringsAreUntouched() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(f\n(a \"  ( x )  \"   ))").keys("=-");
        is("(f\n (a \"  ( x )  \"))");
    }

    @Test
    public void twoBlankLinesStayAndMoreShrinkToTwo() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(f\na\n\n\nb\n\n  \n\nc)").keys("=-");
        is("(f\n a\n\n\n b\n\n\n c)");
    }

    // ------------------------------------------------------- comments

    @Test
    public void commentsStayWhereTheyAreByDefault() {
        vim("(f\na ; one\nbbbbbb) ; two").keys("=-");
        is("(f\n a ; one\n bbbbbb) ; two");
    }

    @Test
    public void commentsAlignTwoSpacesAfterTheLongestCodeLine() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        vim("(f\na ; one\nbbbbbb    ; two\n ;; a whole line\na-long-uncommented-line\n\"; not a comment\" ; three\nc) ; four")
                .keys("=-");
        // Column 26: two after the uncommented line, the longest.
        is("(f\n"
                + String.format("%-26s; one\n", " a")
                + String.format("%-26s; two\n", " bbbbbb")
                + " ;; a whole line\n"
                + " a-long-uncommented-line\n"
                + String.format("%-26s; three\n", " \"; not a comment\"")
                + String.format("%-26s; four", " c)"));
    }

    @Test
    public void aBlankLineStartsANewCommentBlock() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        vim("(f\na ; one\nbbbbbb ; two\n\nc ; three\ndd) ; four").keys("=-");
        is("(f\n"
                + " a       ; one\n"
                + " bbbbbb  ; two\n"
                + "\n"
                + " c    ; three\n"
                + " dd)  ; four");
    }

    @Test
    public void linesOutsideTheCommentedSpanDoNotCount() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        // A docstring above the comments and a long line after them, as in a
        // defn: vim-sexp aligns only from the first comment to the last.
        String docstring = "\"" + "d".repeat(90) + "\"";
        vim("(f\n" + docstring + "\na ; one\nbb ; two\nccc ; three\na-long-trailing-uncommented-line)").keys("=-");
        is("(f\n"
                + " " + docstring + "\n"
                + " a    ; one\n"
                + " bb   ; two\n"
                + " ccc  ; three\n"
                + " a-long-trailing-uncommented-line)");
    }

    @Test
    public void aLineReachingTheWrapColumnSplitsTheGroup() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        // From nvim with vim-sexp, which splits these comments around the
        // long string too, rather than pushing both past it.
        String string = "\"" + "s".repeat(80) + "\"";
        vim("(f\na ; one\n" + string + "\nbb ; two\nccc) ; three").keys("=-");
        is("(f\n"
                + " a  ; one\n"
                + " " + string + "\n"
                + " bb    ; two\n"
                + " ccc)  ; three");
    }

    @Test
    public void aCommentedLinePastTheWrapColumnAlignsAlone() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        String wide = "x".repeat(80);
        vim("(f\na ; one\n" + wide + " ; two\nbb ; three\nc)").keys("=-");
        is("(f\n"
                + " a  ; one\n"
                + " " + wide + "  ; two\n"
                + " bb  ; three\n"
                + " c)");
    }
}
