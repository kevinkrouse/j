/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.scheme;

import org.armedbear.j.ClipboardCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Property;
import org.armedbear.j.vim.VimIndentExamples;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** ==, =- and Visual = over forms, and the indent preferences, in Scheme. */
public class SchemeVimIndentTest extends VimIndentExamples {
    @BeforeAll
    static void registerModes() { Editor.getModeList().register(new SchemeModes()); }

    @AfterEach
    void forgetIndentStrings() {
        Editor.preferences().removeProperty(Property.INDENT_STRINGS.key());
    }

    @Override
    protected EditorHarness open(String text) {
        return EditorHarness.create().mode(SchemeMode.getMode()).vim().value(text);
    }

    // ------------------------------------------------------- brackets

    @Test
    public void bracketsCountAsListDelimiters() {
        vim("(let ([x 1]\n   [y 2])\n x)").cursor(0, 0).keys("=-");
        is("(let ([x 1]\n      [y 2])\n  x)");
    }

    @Test
    public void condClausesInBracketsIndentAsLists() {
        vim("(cond [(a) 1]\n   [else\n   2])").cursor(0, 0).keys("=-");
        is("(cond [(a) 1]\n      [else\n       2])");
    }

    // ------------------------------------------- special forms and data

    @Test
    public void aSpecialFormIndentsItsBodyByTheIndentSize() {
        vim("(when x\n(y)\nz)").cursor(0, 0).keys("=-");
        is("(when x\n  (y)\n  z)");
    }

    @Test
    public void doIndentsTheEndTestUnderTheVariableList() {
        vim("(do ((i 0 (+ i 1)))\n((= i 3) i)\n(display i))").cursor(0, 0).keys("=-");
        is("(do ((i 0 (+ i 1)))\n    ((= i 3) i)\n  (display i))");
    }

    @Test
    public void doIndentsAVariableListOnItsOwnLineInsideTheForm() {
        // Emacs indents do's two leading arguments twice the indent size.
        final String indented = "(do\n    ((i 0 (+ i 1)))\n    ((= i 3))\n  (display i))";
        vim("(do\n((i 0 (+ i 1)))\n((= i 3))\n(display i))").cursor(0, 0).keys("=G");
        is(indented);
        vim("(do\n        ((i 0 (+ i 1)))\n        ((= i 3))\n(display i))").cursor(0, 0).keys("=G");
        is(indented);
    }

    @Test
    public void quotedDataIndentsOnePastTheDelimiter() {
        vim("'(a\nb)").cursor(0, 0).keys("=-");
        is("'(a\n  b)");
        vim("`(c\nd)").cursor(1, 0).keys("=-");
        is("`(c\n  d)");
    }

    @Test
    public void aDiscardSkipsTheEntirePrefixedDatumIncludingTrivia() {
        vim("(foo #;' (gone) x\ny)").keys("ggVG=");
        is("(foo #;' (gone) x\n                y)");
        vim("(foo #;' #| note |# (gone) x\ny)").keys("ggVG=");
        is("(foo #;' #| note |# (gone) x\n                           y)");
    }

    // ------------------------------------- strings and block comments

    @Test
    public void aMultiLineStringKeepsItsText() {
        vim("(define (f)\n  \"Doc one\n   two\"\n  1)").cursor(0, 0).keys("=-");
        is("(define (f)\n  \"Doc one\n   two\"\n  1)");
        vim("(define s \"a\n    b\")").cursor(0, 0).keys("=G");
        is("(define s \"a\n    b\")");
    }

    @Test
    public void indentStringsPullsAStringLineUnderItsOpeningQuote() {
        prefer(Property.INDENT_STRINGS);
        vim("(define s \"a\n    b\")").cursor(0, 0).keys("=G");
        is("(define s \"a\n           b\")");
    }

    @Test
    public void aBlockCommentKeepsItsText() {
        vim("#|\n   Usage:\n     (foo 1)\n|#").cursor(0, 0).keys("=G");
        is("#|\n   Usage:\n     (foo 1)\n|#");
    }

    @Test
    public void thePreferencesLeaveAStringAndABlockCommentAlone() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        vim("(f\n#|  (  a  )  \n   b ; not a comment\n\n\n\n c |#\n d) ; two").cursor(0, 0).keys("=-");
        is("(f\n"
                + " #|  (  a  )  \n"
                + "   b ; not a comment\n"
                + "\n"
                + "\n"
                + "\n"
                + " c |#\n"
                + " d)  ; two");
    }

    @Test
    public void thePreferencesLeaveABarIdentifierAlone() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(f '|a  )|)").cursor(0, 0).keys("=G");
        is("(f '|a  )|)");
        // A '"' in one opens no string.
        vim("(f '|\"|)\n(g \"(  a  )\")").cursor(0, 0).keys("=G");
        is("(f '|\"|)\n(g \"(  a  )\")");
        // One that goes on to the next line keeps that line as it is.
        vim("(f '|a\n(  b  )  |)").cursor(0, 0).keys("=G");
        is("(f '|a\n(  b  )  |)");
    }

    @Test
    public void aLinePasteKeepsStringsAndBlockComments() {
        h = open("x\n(g)\n");
        h.cursor(1, 0);
        ClipboardCommands.paste(h.editor(), "(define s \"a\n   b\")\n#|\n   Usage:\n     (foo 1)\n|#\n");
        is("x\n(define s \"a\n   b\")\n#|\n   Usage:\n     (foo 1)\n|#\n(g)\n");
    }

    @Test
    public void aLineOfCommentsAloneKeepsItsPlace() {
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        vim("(foo a ; c\n#| a much longer block comment |# ; y\nbb) ; d").cursor(0, 0).keys("=-");
        is("(foo a    ; c\n     #| a much longer block comment |# ; y\n     bb)  ; d");
    }

    @Test
    public void argumentsAlignPastInlineComments() {
        vim("(foo #| ( |# a\nb)").cursor(0, 0).keys("=-");
        is("(foo #| ( |# a\n             b)");
        vim("(foo #;x a\nb)").cursor(0, 0).keys("=-");
        is("(foo #;x a\n         b)");
        vim("(foo #;(bar baz) a\nb)").cursor(0, 0).keys("=-");
        is("(foo #;(bar baz) a\n                 b)");
    }

    @Test
    public void argumentsAlignPastADatumCommentOnABytevectorOrSyntaxQuote() {
        vim("(foo #;#u8(1 2) a\nb)").cursor(0, 0).keys("=G");
        is("(foo #;#u8(1 2) a\n                b)");
        vim("(foo #;#'(x y) a\nb)").cursor(0, 0).keys("=G");
        is("(foo #;#'(x y) a\n               b)");
        vim("(foo #;#,@(x y) a\nb)").cursor(0, 0).keys("=G");
        is("(foo #;#,@(x y) a\n" + " ".repeat(16) + "b)");
    }

    @Test
    public void doFindsItsVariableListPastAComment() {
        vim("(do #| c |# ((i 0 (+ i 1)))\n((= i 3))\n(display i))").cursor(0, 0).keys("=-");
        is("(do #| c |# ((i 0 (+ i 1)))\n            ((= i 3))\n  (display i))");
    }
}
