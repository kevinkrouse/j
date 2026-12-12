/*
 * VimIndentTest.java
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

import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.IndentCommands;
import org.armedbear.j.Mode;
import org.armedbear.j.Property;
import org.armedbear.j.mode.html.HtmlMode;
import org.armedbear.j.mode.java.JavaMode;
import org.armedbear.j.mode.js.JavaScriptMode;
import org.armedbear.j.mode.perl.PerlMode;
import org.armedbear.j.mode.python.PythonMode;
import org.armedbear.j.mode.xml.XmlMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The = operator in a mode without reader forms, where it is vim's: it
 * reindents lines through the mode's formatter, and == takes [count] lines.
 * And the indent preferences, which every mode has.
 */
public class VimIndentTest {
    private EditorHarness h;

    @AfterEach
    public void tearDown() {
        if (h != null)
            h.close();
        Editor.preferences().removeProperty(Property.INDENT_REMOVES_EXTRA_WHITESPACE.key());
        Editor.preferences().removeProperty(Property.INDENT_ALIGNS_COMMENTS.key());
    }

    private EditorHarness java(String text) {
        h = EditorHarness.create().mode(JavaMode.getMode()).vim().value(text);
        return h;
    }

    private static void prefer(Property property) {
        Editor.preferences().setProperty(property, "true");
    }

    private void is(String expected) {
        assertEquals(expected, h.value());
    }

    private static final String FLAT = "class A {\nvoid f() {\n      int x;\n}\n}";

    // ------------------------------------------------------------ =

    @Test
    public void equalsWithAMotionReindentsTheLinesItCovers() {
        java(FLAT).cursor(1, 5).keys("=j");
        is("class A {\n    void f() {\n        int x;\n}\n}");
        // Vim leaves the caret on the first non-blank of the first line.
        h.assertCursorAt(1, 4);
    }

    @Test
    public void equalsToTheEndSaysHowManyLines() {
        java(FLAT).cursor(1, 0).keys("=G");
        is("class A {\n    void f() {\n        int x;\n    }\n}");
        assertEquals("4 lines indented", h.status());
    }

    @Test
    public void equalsIsOneUndoStep() {
        java(FLAT).cursor(0, 0).keys("=G");
        h.keys("u");
        is(FLAT);
        h.keys("<C-r>");
        is("class A {\n    void f() {\n        int x;\n    }\n}");
    }

    @Test
    public void visualEqualsReindentsTheSelectedLines() {
        java(FLAT).cursor(2, 8).keys("Vk=");
        is("class A {\n    void f() {\n        int x;\n}\n}");
        h.assertCursorAt(1, 4);
        assertEquals(VimMode.NORMAL, h.vimState().getMode());
    }

    @Test
    public void doubledEqualsTakesCountLines() {
        java(FLAT).cursor(2, 8).keys("==");
        is("class A {\nvoid f() {\n    int x;\n}\n}");
        h.assertCursorAt(2, 4);
        java(FLAT).cursor(1, 2).keys("2==");
        is("class A {\n    void f() {\n        int x;\n}\n}");
    }

    @Test
    public void dotRepeatsIt() {
        java("class A {\nint x;\nint y;\n}").cursor(1, 0).keys("==j.");
        is("class A {\n    int x;\n    int y;\n}");
    }

    // ------------------------------------------------ extra whitespace

    @Test
    public void extraWhitespaceStaysByDefault() {
        java("class A {\nvoid f(   int a  ) {   \ng(  \"  x  \"  );\n}\n}").keys("=G");
        is("class A {\n    void f(   int a  ) {   \n        g(  \"  x  \"  );\n    }\n}");
    }

    @Test
    public void extraWhitespaceGoesInsideBracketsAndAtLineEnds() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        java("class A {\nvoid f(   int a,  int b  ) {   \ng(  a[  i  ],  \"  ( x )  \"  );\n}\n}").keys("=G");
        // Runs between elements are alignment and stay; strings are untouched.
        is("class A {\n    void f(int a,  int b) {\n        g(a[i],  \"  ( x )  \");\n    }\n}");
    }

    @Test
    public void cleanupStopsAtAJavaUnicodeEscape() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        final String literal = "String s = \\uu0022(   data   )\\u0022;";
        java("class A {\nint[] a = {  1  };\n" + literal + "\n}").keys("ggVG=");
        is("class A {\n    int[] a = {1};\n    " + literal + "\n}");
    }

    @Test
    public void cleanupLeavesCarriedUnicodeContextAloneEvenWhenIndentStartsBelowIt() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        final String text = "class A {\n\\u002f\\u002a\n(   comment   )\n*/\n}";
        java(text).cursor(2, 0).keys("==");
        assertTrue(h.value().contains("(   comment   )"), h.value());
    }

    @Test
    public void bracesAreDelimitersButKeepTheirLines() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        java("class A {\nint[] a = {  1,  2  };\nvoid f() {\nint x;\n}\n}").keys("=G");
        is("class A {\n    int[] a = {1,  2};\n    void f() {\n        int x;\n    }\n}");
    }

    @Test
    public void twoBlankLinesStayAndMoreShrinkToTwo() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        java("class A {\nint x;\n\n\nint y;\n\n  \n\nint z;\n}").keys("=G");
        is("class A {\n    int x;\n\n\n    int y;\n\n\n    int z;\n}");
    }

    @Test
    public void blockCommentsAreUntouched() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        java("class A {\n/*  (  a  )  \n\n\n\n */\nint x;   \n}").keys("=G");
        // The formatter lines up the comment's end; its text stays as it was.
        is("class A {\n    /*  (  a  )  \n\n\n\n     */\n    int x;\n}");
    }

    @Test
    public void indentRegionCleansUpToo() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        java("class A {\nvoid f(   ) {  \n}\n}");
        h.editor().setMark(new org.armedbear.j.Position(h.editor().getBuffer().getFirstLine(), 0));
        h.cursor(3, 1);
        IndentCommands.indentRegion(h.editor());
        is("class A {\n    void f() {\n    }\n}");
    }

    // ------------------------------------------------------- comments

    @Test
    public void commentsStayWhereTheyAreByDefault() {
        java("class A {\nint a; // one\nint bbbbbb; // two\n}").keys("=G");
        is("class A {\n    int a; // one\n    int bbbbbb; // two\n}");
    }

    @Test
    public void commentsAlignTwoSpacesAfterTheLongestCodeLine() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        java("class A {\nint a; // one\nint bbbbbb;    // two\nint longUncommented = 1;\n// a whole line\nString s = \"//\"; // three\n}")
                .keys("=G");
        is("class A {\n"
                + "    int a;                    // one\n"
                + "    int bbbbbb;               // two\n"
                + "    int longUncommented = 1;\n"
                + "    // a whole line\n"
                + "    String s = \"//\";          // three\n"
                + "}");
    }

    @Test
    public void aBlankLineStartsANewCommentBlock() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        java("class A {\nint a; // one\nint bbbbbb; // two\n\nint c; // three\nint dd; // four\n}").keys("=G");
        is("class A {\n"
                + "    int a;       // one\n"
                + "    int bbbbbb;  // two\n"
                + "\n"
                + "    int c;   // three\n"
                + "    int dd;  // four\n"
                + "}");
    }

    @Test
    public void linesOutsideTheCommentedSpanDoNotCount() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        String doc = "String doc = \"" + "d".repeat(80) + "\";";
        java("class A {\n" + doc + "\nint a; // one\nint bb; // two\nint trailingUncommentedButLong = 1234567;\n}").keys("=G");
        is("class A {\n"
                + "    " + doc + "\n"
                + "    int a;   // one\n"
                + "    int bb;  // two\n"
                + "    int trailingUncommentedButLong = 1234567;\n"
                + "}");
    }

    @Test
    public void aLineReachingTheWrapColumnSplitsTheGroup() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        String wide = "String s = \"" + "s".repeat(80) + "\";";
        java("class A {\nint a; // one\n" + wide + "\nint bb; // two\nint ccc; // three\n}").keys("=G");
        is("class A {\n"
                + "    int a;  // one\n"
                + "    " + wide + "\n"
                + "    int bb;   // two\n"
                + "    int ccc;  // three\n"
                + "}");
    }

    @Test
    public void aFullLineBlockCommentDoesNotSetTheColumn() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        // The javadoc between the two commented lines is full-line: it
        // neither moves nor counts, so the comments stay two after the code.
        java("class A {\nint a; // one\n/** A rather long javadoc comment for the field b, yes indeed. */\nint b; // two\n}").keys("=G");
        is("class A {\n"
                + "    int a;  // one\n"
                + "    /** A rather long javadoc comment for the field b, yes indeed. */\n"
                + "    int b;  // two\n"
                + "}");
    }

    @Test
    public void aOneLineRegionCleansUpToo() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        java("class A {\n  int x;   \n}");
        h.cursor(1, 2);
        h.editor().setMark(h.editor().getDot().copy());
        IndentCommands.indentRegion(h.editor());
        is("class A {\n    int x;\n}");
        assertEquals(4, h.offset(), "the caret stays on its character");
    }

    @Test
    public void aLineOfCommentsAloneKeepsItsPlace() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        // A block comment wider than the column, then a line comment: moving
        // it would take the space before the line comment.
        java("class A {\nint a; // one\n/* a long full-line block comment here */ // two\nint b; // three\n}").keys("=G");
        is("class A {\n"
                + "    int a;  // one\n"
                + "    /* a long full-line block comment here */ // two\n"
                + "    int b;  // three\n"
                + "}");
    }

    private void in(Mode mode, String text) {
        if (h != null)
            h.close();
        h = EditorHarness.create().mode(mode).vim().value(text);
        h.keys("=G");
    }

    @Test
    public void thePreferencesLeaveLiteralsTheModeCannotSeeAlone() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        // JavaScript's template strings and regexes read as code to j.
        final String js = "var re = /[ ]/;\nvar t = `(  x  )`;\nvar u = `http://x`; // c\nvar longer = 1; // d";
        in(JavaScriptMode.getMode(), js);
        is(js);
        in(PerlMode.getMode(), "$s =~ s/(  a)/b/;");
        is("$s =~ s/(  a)/b/;");
        // Python 3.12's f-strings may reuse their quote inside {}.
        in(PythonMode.getMode(), "x = f\"{d[\"(  k  )\"]}\"");
        is("x = f\"{d[\"(  k  )\"]}\"");
    }

    @Test
    public void markupTextIsNotCleanedInsideParentheses() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        in(XmlMode.getMode(), "<doc>\n<p>Use the form (  see below  ) here.</p>\n<pre>[  a  ]</pre>\n</doc>");
        assertTrue(h.value().contains("(  see below  )") && h.value().contains("<pre>[  a  ]</pre>"), h.value());
        in(HtmlMode.getMode(), "<pre>  x = [  1,  2  ]  </pre>");
        assertTrue(h.value().contains("[  1,  2  ]  </pre>"), h.value());
    }
}
