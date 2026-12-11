/*
 * VimStructureExamples.java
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
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Region;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * vim-sexp's element motions and text objects, as nvim with vim-sexp and
 * tpope's mappings does them, in every mode with reader forms: each dialect's
 * test extends this with its own buffer. Only parentheses, quote and strings
 * appear here, which every dialect reads alike.
 */
public abstract class VimStructureExamples {
    protected EditorHarness h;

    /** A Vim-mode buffer of the dialect under test, holding the text. */
    protected abstract EditorHarness open(String text);

    /** Whether the dialect reads {@code 'x} as a quoted datum; EDN has no quote. */
    protected boolean quotes() {
        return true;
    }

    /** Whether the dialect reads {@code [b]} as a form, for the bracket wraps. */
    protected boolean brackets() {
        return false;
    }

    @AfterEach
    public void closeHarness() {
        if (h != null)
            h.close();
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

    protected void selected(String expected) {
        assertSame(VimMode.VISUAL, h.vimState().getMode());
        assertEquals(expected, Region.ofSelection(h.editor()).toString());
    }

    // -------------------------------------------------------------- W B E gE

    @Test
    public void capitalWGoesToElementHeadsWithinTheForm() {
        vim("(a (b c) d)").cursor(0, 1).keys("W");
        at(0, 3);
        h.keys("W");
        at(0, 9);
        h.keys("W");
        at(0, 9);
    }

    @Test
    public void lowercaseWStillGoesByWords() {
        vim("(a (b c) d)").cursor(0, 1).keys("w");
        at(0, 3);
        h.keys("w");
        at(0, 4);
    }

    @Test
    public void capitalEGoesToElementTails() {
        vim("(a (b c) d)").cursor(0, 1).keys("E");
        at(0, 7);
        h.keys("E");
        at(0, 9);
        h.keys("E");
        at(0, 9);
    }

    // A tail search starts past the whole character: c + 1 is inside the
    // owl's surrogate pair, whose element is the caret's own.
    @Test
    public void capitalEStepsOverAWholeCharacter() {
        vim("(abc\uD83E\uDD89 d)").cursor(0, 4).keys("E");
        at(0, 7);
        vim("(abc\uD83E\uDD89 d)").cursor(0, 4).keys("dE");
        is("(abc)");
    }

    // Inclusive with nowhere to go, E and gE still take the caret's own
    // character, as vim-sexp's do; never the form's closer.
    @Test
    public void dEAndDgETakeTheCaretsElementAtTheFormsEdges() {
        vim("(a b)").cursor(0, 3).keys("dE");
        is("(a )");
        vim("(a b)").cursor(0, 1).keys("dgE");
        is("( b)");
        vim("(a b)").cursor(0, 4).keys("dE");
        is("(a b)");
    }

    @Test
    public void gEAndBGoBack() {
        vim("(a (b c) d)").cursor(0, 9).keys("gE");
        at(0, 7);
        h.keys("gE");
        at(0, 1);
        h.cursor(0, 9).keys("B");
        at(0, 3);
        h.keys("B");
        at(0, 1);
        h.keys("B");
        at(0, 1);
    }

    @Test
    public void elementMotionsTakeACount() {
        vim("(a (b c) d)").cursor(0, 1).keys("2W");
        at(0, 9);
        h.cursor(0, 1).keys("3W");
        at(0, 9);
        h.cursor(0, 9).keys("2gE");
        at(0, 1);
    }

    @Test
    public void aDelimiterIsOnItsForm() {
        // On the inner ( or ), the caret is on (b c), an element of the outer form.
        vim("(a (b c) d)").cursor(0, 3).keys("W");
        at(0, 9);
        h.cursor(0, 7).keys("B");
        at(0, 3);
        h.cursor(0, 3).keys("E");
        at(0, 7);
        h.cursor(0, 7).keys("E");
        at(0, 9);
    }

    @Test
    public void atTheTopLevelWStopsOnTheLastFormsTail() {
        vim("(a) (b) c").cursor(0, 0).keys("W");
        at(0, 4);
        h.keys("W");
        at(0, 8);
        vim("(a (b c) d)").cursor(0, 0).keys("W");
        at(0, 10);
        h.keys("W");
        at(0, 10);
        h.keys("gE");
        at(0, 0);
    }

    @Test
    public void operatorsTakeElementMotionsAsWordMotions() {
        vim("(a (b c) d)").cursor(0, 1).keys("dW");
        is("((b c) d)");
        vim("(a (b c) d)").cursor(0, 1).keys("dE");
        is("( d)");
        vim("(a (b c) d)").cursor(0, 9).keys("dB");
        is("(a d)");
        vim("(a (b c) d)").cursor(0, 9).keys("dgE");
        is("(a (b c)");
        vim("(a (b c) d)").cursor(0, 1).keys("d2W");
        is("(d)");
        vim("(a (b c) d)").cursor(0, 1).keys("d2E");
        is("()");
    }

    @Test
    public void cWHasNoChangeWordRuleBetweenElements() {
        vim("(a (b c) d)").cursor(0, 1).keys("cWX<Esc>");
        is("(X(b c) d)");
    }

    @Test
    public void dWOnTheLastElementTakesIt() {
        vim("(a (b c) d)").cursor(0, 9).keys("dW");
        is("(a (b c) )");
        vim("(a (b c) d)").cursor(0, 0).keys("dW");
        is("");
        vim("(a (b c) d)").cursor(0, 10).keys("dW");
        is("(a (b c) d)");
    }

    @Test
    public void dWOverALineTakesWholeLines() {
        vim("(a)\n(b)\nc").cursor(0, 0).keys("dW");
        is("(b)\nc");
    }

    @Test
    public void visualElementMotionsExtendTheSelection() {
        vim("(a (b c) d)").cursor(0, 1).keys("vE");
        selected("a (b c)");
        vim("(a (b c) d)").cursor(0, 9).keys("vB");
        selected("(b c) d");
    }

    @Test
    public void elementMotionsCrossLines() {
        vim("(a\n  (b c)\n  d)").cursor(0, 1).keys("W");
        at(1, 2);
        h.keys("W");
        at(2, 2);
        h.keys("gE");
        at(1, 6);
    }

    @Test
    public void quotedElementsMoveWhole() {
        assumeTrue(quotes());
        vim("(a 'b c)").cursor(0, 1).keys("W");
        at(0, 3);
        h.keys("W");
        at(0, 6);
        h.cursor(0, 1).keys("E");
        at(0, 4);
    }

    // --------------------------------------------------------- opaque lines

    @Test
    public void inACommentElementMotionsAreWordMotions() {
        vim("(f\n ; foo bar.baz\n x)").cursor(1, 3).keys("W");
        at(1, 7);
        h.keys("E");
        at(1, 13);
        h.keys("B");
        at(1, 7);
        h.keys("gE");
        at(1, 5);
    }

    @Test
    public void inACommentOperatorsKeepTheirWordRules() {
        vim("(f\n ; foo bar baz\n x)").cursor(1, 3).keys("dW");
        is("(f\n ; bar baz\n x)");
        vim("(f\n ; foo bar baz\n x)").cursor(1, 3).keys("cWX<Esc>");
        is("(f\n ; X bar baz\n x)");
    }

    @Test
    public void insideAStringElementMotionsAreWordMotions() {
        vim("(f \"hello world\" x)").cursor(0, 5).keys("W");
        at(0, 10);
        h.cursor(0, 5).keys("E");
        at(0, 8);
        // On a quote the caret is on the string, an element.
        h.cursor(0, 3).keys("W");
        at(0, 17);
    }

    // ---------------------------------------------------------------- [[ ]]

    @Test
    public void bracketsGoToTopLevelFormHeads() {
        vim("(1 (a b))\n(d (c d) 2)").cursor(1, 9).keys("[[");
        at(1, 0);
        h.keys("[[");
        at(0, 0);
        h.keys("]]");
        at(1, 0);
    }

    @Test
    public void bracketsGoByTheReaderOnOneLine() {
        vim("(1 (a b)) (d (c d) 2)").cursor(0, 19).keys("[[");
        at(0, 10);
        h.keys("[[");
        at(0, 0);
        h.keys("]]");
        at(0, 10);
        h.cursor(0, 19).keys("2[[");
        at(0, 0);
    }

    @Test
    public void inACommentOrStringBracketsAreSectionMotions() {
        // No { in the first column: the section motion goes to the top of the buffer.
        vim("(a)\n(b\n ; foo bar\n x)").cursor(2, 3).keys("[[");
        at(0, 0);
        vim("(a)\n(b \"x y\" c)").cursor(1, 4).keys("[[");
        at(0, 0);
        // On the string's quote the caret is on an element: the reader decides.
        vim("(a)\n(b \"x y\" c)").cursor(1, 3).keys("[[");
        at(1, 0);
    }

    @Test
    public void bracketsUnderAnOperator() {
        vim("(1 (a b))\n(d (c d) 2)").cursor(1, 9).keys("d[[");
        is("(1 (a b))\n2)");
        vim("(1 (a b)) (d (c d) 2)").cursor(0, 19).keys("d[[");
        is("(1 (a b)) 2)");
        // ]] from the last form stops on its tail, and takes it.
        vim("(a (b (c d) e) f)").cursor(0, 6).keys("d]]");
        is("(a (b ");
    }

    // --------------------------------------------------------------- [e ]e

    @Test
    public void bracketESelectsTheNextElement() {
        vim("(a (b c) d)").cursor(0, 1).keys("]e");
        selected("(b c)");
        h.keys("]e");
        selected("d");
        h.keys("[e");
        selected("(b c)");
    }

    @Test
    public void bracketEFromNormalModeAtTheEdges() {
        vim("(a (b c) d)").cursor(0, 9).keys("]e");
        selected("d");
        vim("(a (b c) d)").cursor(0, 1).keys("[e");
        selected("a");
        vim("(a (b c) d)").cursor(0, 9).keys("[e");
        selected("(b c)");
        vim("(a  (b c) d)").cursor(0, 2).keys("]e");
        selected("(b c)");
    }

    @Test
    public void bracketEUnderAnOperator() {
        vim("(a (b c) d)").cursor(0, 1).keys("d]e");
        is("(a  d)");
        vim("(a (b c) d)").cursor(0, 9).keys("d[e");
        is("(a  d)");
        vim("(a (b c) d)").cursor(0, 9).keys("d2[e");
        is("( d)");
        vim("(a (b c) d)").cursor(0, 1).keys("c]eX<Esc>");
        is("(a X d)");
    }

    // An unclosed form's provisional end runs to the end of the buffer: an
    // operator must not take it, as d2ie does not.
    @Test
    public void bracketERefusesAnUnclosedForm() {
        vim("x (unfinished\n(foo bar)").cursor(0, 0).keys("d]e");
        is("x (unfinished\n(foo bar)");
    }

    @Test
    public void visualBracketESelectsJustThatElement() {
        vim("(a (b c) d)").cursor(0, 1).keys("v]e");
        selected("(b c)");
        vim("(a (b c) d)").cursor(0, 9).keys("v[e");
        selected("(b c)");
    }

    // From V or CTRL-V the selection becomes characterwise, as vim-sexp's.
    @Test
    public void bracketEFromLinewiseOrBlockVisualIsCharacterwise() {
        vim("(a (b c) d)").cursor(0, 1).keys("V]e");
        selected("(b c)");
        h.keys("d");
        is("(a  d)");
        vim("(a (b c) d)").cursor(0, 1).keys("<C-v>]ed");
        is("(a  d)");
    }

    // ---------------------------------------------------------------- if af

    @Test
    public void ifTakesTheEnclosingFormsContents() {
        vim("(a (b c) d)").cursor(0, 6).keys("vif");
        selected("b c");
        vim("(a (b c) d)").cursor(0, 6).keys("vaf");
        selected("(b c)");
        vim("(a (b c) d)").cursor(0, 6).keys("dif");
        is("(a () d)");
        vim("(a (b c) d)").cursor(0, 6).keys("daf");
        is("(a  d)");
    }

    @Test
    public void ifOnADelimiterTakesThatForm() {
        vim("(a (b c) d)").cursor(0, 3).keys("vif");
        selected("b c");
        vim("(a (b c) d)").cursor(0, 7).keys("vif");
        selected("b c");
        vim("(a (b c) d)").cursor(0, 3).keys("vaf");
        selected("(b c)");
    }

    @Test
    public void ifCountsOutward() {
        vim("(a (b c) d)").cursor(0, 6).keys("v2if");
        selected("a (b c) d");
        vim("(a (b c) d)").cursor(0, 6).keys("v2af");
        selected("(a (b c) d)");
        vim("(a (b c) d)").cursor(0, 6).keys("v3if");
        selected("a (b c) d");
    }

    @Test
    public void ifOutsideAnyFormTakesTheElement() {
        vim("x (a b)").cursor(0, 0).keys("vif");
        selected("x");
        vim("x  (a b)").cursor(0, 1).keys("vaf");
        selected("(a b)");
    }

    @Test
    public void ifNeverTakesTheSpaceInsideTheDelimiters() {
        vim("(a\n  (b\n   c)\n  d)").cursor(2, 3).keys("vif");
        selected("b\n   c");
        vim("( b c )").cursor(0, 2).keys("vif");
        selected("b c");
    }

    @Test
    public void ifOfAnEmptyFormIsEmpty() {
        vim("(a () d)").cursor(0, 4).keys("dif");
        is("(a () d)");
        vim("(a () d)").cursor(0, 4).keys("cifX<Esc>");
        is("(a (X) d)");
    }

    // ---------------------------------------------------------------- iF aF

    @Test
    public void capitalFTakesTheTopLevelForm() {
        vim("(a (b c) d)").cursor(0, 6).keys("viF");
        selected("a (b c) d");
        vim("(a (b c) d)").cursor(0, 6).keys("vaF");
        selected("(a (b c) d)");
        vim("(x) (a (b c) d) (y)").cursor(0, 10).keys("daF");
        is("(x)  (y)");
        vim("(a (b c) d)").cursor(0, 0).keys("viF");
        selected("a (b c) d");
        vim("x (a b)").cursor(0, 0).keys("viF");
        selected("x");
    }

    // ---------------------------------------------------------------- is as

    @Test
    public void sTakesTheString() {
        vim("(f \"hello world\" x)").cursor(0, 5).keys("vis");
        selected("hello world");
        vim("(f \"hello world\" x)").cursor(0, 5).keys("vas");
        selected("\"hello world\"");
        vim("(f \"hello world\" x)").cursor(0, 3).keys("vis");
        selected("hello world");
        vim("(f \"hello world\" x)").cursor(0, 5).keys("das");
        is("(f  x)");
        vim("(f \"hello world\" x)").cursor(0, 5).keys("dis");
        is("(f \"\" x)");
        vim("(f \"ab\ncd\" x)").cursor(1, 0).keys("vis");
        selected("ab\ncd");
    }

    @Test
    public void sOutsideAStringTakesNothing() {
        vim("(f x \"y\")").cursor(0, 3).keys("dis");
        is("(f x \"y\")");
    }

    // ---------------------------------------------------------------- ie ae

    @Test
    public void ieTakesTheElement() {
        vim("(a (b c) d)").cursor(0, 4).keys("vie");
        selected("b");
        vim("(a (b c) d)").cursor(0, 3).keys("vie");
        selected("(b c)");
        vim("(a (b c) d)").cursor(0, 7).keys("vie");
        selected("(b c)");
        vim("(a  b c)").cursor(0, 2).keys("vie");
        selected("b");
        vim("(f \"hello world\" x)").cursor(0, 7).keys("vie");
        selected("\"hello world\"");
        vim("x (a b)").cursor(0, 0).keys("vie");
        selected("x");
    }

    @Test
    public void ieTakesAQuotedDatumWhole() {
        assumeTrue(quotes());
        vim("(a 'b c)").cursor(0, 3).keys("vie");
        selected("'b");
        vim("(a 'b c)").cursor(0, 4).keys("vie");
        selected("'b");
        vim("(a '(b) c)").cursor(0, 4).keys("vie");
        selected("'(b)");
    }

    @Test
    public void ieTakesTheCommentAtTheCaret() {
        vim("(f ; hi there\n x)").cursor(0, 6).keys("vie");
        selected("; hi there");
        vim("(f ; hi there\n x)").cursor(0, 6).keys("vae");
        selected("; hi there\n ");
    }

    @Test
    public void aeTakesTheSpaceADeletionShould() {
        vim("(a (b c) d)").cursor(0, 4).keys("vae");
        selected("b ");
        vim("(a (b c) d)").cursor(0, 6).keys("vae");
        selected(" c");
        vim("(a (b c) d)").cursor(0, 3).keys("vae");
        selected("(b c) ");
        vim("(a b c d)").cursor(0, 3).keys("dae");
        is("(a c d)");
        vim("(a b c d)").cursor(0, 7).keys("dae");
        is("(a b c)");
        vim("(a b c d)").cursor(0, 1).keys("dae");
        is("(b c d)");
        vim("(a)").cursor(0, 1).keys("dae");
        is("()");
        vim("( a b)").cursor(0, 2).keys("vae");
        selected(" a ");
    }

    @Test
    public void aeAcrossLines() {
        vim("(a\n  b\n  c)").cursor(1, 2).keys("dae");
        is("(a\n  c)");
        vim("(a\n  b\n  c)").cursor(2, 2).keys("dae");
        is("(a\n  b)");
        vim("(a b\n c)").cursor(0, 3).keys("dae");
        is("(a c)");
        vim("(\n a b)").cursor(1, 1).keys("dae");
        is("(b)");
    }

    @Test
    public void aeAtTheTopLevelKeepsLines() {
        vim("x (a b)").cursor(0, 0).keys("vae");
        selected("x ");
        vim("x (a b) y").cursor(0, 8).keys("vae");
        selected(" y");
        vim("(a) (b)\n(c)").cursor(0, 4).keys("vae");
        selected(" (b)");
        vim("(a)\n(b)\n(c)").cursor(1, 0).keys("dae");
        is("(a)\n\n(c)");
    }

    @Test
    public void elementCounts() {
        vim("(a b c d)").cursor(0, 3).keys("v2ie");
        selected("b c");
        vim("(a b c d)").cursor(0, 3).keys("v2ae");
        selected("b c ");
        vim("(a b c d)").cursor(0, 3).keys("d2ae");
        is("(a d)");
    }

    @Test
    public void repeatedAeInVisualModeExtendsByAnElement() {
        vim("(a b c d)").cursor(0, 3).keys("vae");
        selected("b ");
        h.keys("ae");
        selected("b c ");
        // At the last element, ae takes the space before it instead.
        h.keys("ae");
        selected(" b c d");
    }

    // A one-character selection has mark and caret alike, as a fresh v's:
    // only the ae that made it is extended.
    @Test
    public void aeAfterAOneCharacterAeExtendsIt() {
        vim("(a(b)c)").cursor(0, 1).keys("vae");
        selected("a");
        h.keys("ae");
        selected("a(b)");
        h.keys("d");
        is("(c)");
        vim("(a(b)c)").cursor(0, 1).keys("vae<Esc>vae");
        selected("a");
    }

    // A selection that does not come of an ae takes whole the elements its
    // ends touch, at the innermost level holding both, as vim-sexp's does.
    @Test
    public void visualAeAcrossLevelsTakesWholeElementsWhereBothEndsMeet() {
        vim("(x(ab)c)").cursor(0, 1).keys("vlleaed");
        is("(c)");
        vim("(x(ab)c)").cursor(0, 4).keys("vhhhaed");
        is("(c)");
        vim("(x (ab) c d)").cursor(0, 1).keys("vlllae");
        selected("x (ab) ");
        vim("(x (ab) c d)").cursor(0, 1).keys("vlll2ae");
        selected("x (ab) c ");
        vim("(x a b c)").cursor(0, 1).keys("vlae");
        selected("x ");
    }

    // On the blanks after a form's last element, or the last top-level one,
    // there is no element: vim-sexp's refuse rather than take the one before.
    @Test
    public void noElementOnTheBlanksAfterTheLast() {
        for (String keys : new String[] {"die", "dae", "d]e"}) {
            vim("(ab cd )").cursor(0, 6).keys(keys);
            is("(ab cd )");
            vim("top (a b)  ").cursor(0, 10).keys(keys);
            is("top (a b)  ");
        }
        vim("(ab cd)").cursor(0, 3).keys("die");
        is("(ab )");
        vim("(ab cd )").cursor(0, 6).keys("d[e");
        is("(ab  )");
    }

    // A count too big for an index, or for the product of two counts,
    // takes as many as there are.
    @Test
    public void hugeCountsTakeAllThereAre() {
        vim("(a b c d)").cursor(0, 5).keys("d2147483647ie");
        is("(a b )");
        vim("(a b c d)").cursor(0, 3).keys("d2147483647]e");
        is("(a b )");
        vim("(a b c d)").cursor(0, 5).keys("d2147483647[e");
        is("( c d)");
        vim("(a b c d)").cursor(0, 5).keys("50000d50000if");
        is("()");
    }

    // $ leaves the caret standing for the line's end; a text object after
    // it selects its own span, never the newline.
    @Test
    public void aTextObjectAfterDollarLeavesTheNewline() {
        for (String keys : new String[] {"$[ed", "v$[ed", "V$[ed"}) {
            vim("a b c\ntail").cursor(0, 1).keys(keys);
            is("a  c\ntail");
        }
        vim("(a b c)\n(p q)").cursor(0, 1).keys("v$ied");
        is("\n(p q)");
    }

    // vim-sexp's objects select in Visual mode, where d keeps a span that
    // crosses lines characterwise.
    @Test
    public void dOfAStructuralObjectAcrossLinesStaysCharacterwise() {
        vim("a\n(b\n c)\nd").cursor(0, 0).keys("d]e");
        is("a\n\nd");
        vim("(f\n \"ab\ncd\"\n z)").cursor(1, 0).keys("d]e");
        is("(f\n \n z)");
    }

    // aF takes the top-level element with its prefixes, so the quote does
    // not stay behind to quote the next datum.
    @Test
    public void aFTakesTheTopLevelFormsPrefixes() {
        assumeTrue(quotes());
        vim("'(a b) foo").cursor(0, 5).keys("daF");
        is(" foo");
        vim("'(a (b)) foo").cursor(0, 6).keys("daF");
        is(" foo");
        vim("'(a b) foo").cursor(0, 2).keys("diF");
        is("'() foo");
    }

    // ------------------------------------------------------------ wrapping

    // The keys, not only the commands: each row enters Insert mode inside
    // its wrap, and the wrap and the typing undo as one step.
    @Test
    public void elementWrapRowsTypeIntoTheWrapAndUndoInOneStep() {
        vim("(a b c)").cursor(0, 3).keys("\\w");
        assertSame(VimMode.INSERT, h.vimState().getMode());
        is("(a ( b) c)");
        at(0, 4);
        h.keys("x<Esc>u");
        is("(a b c)");
        vim("(a b c)").cursor(0, 3).keys("\\W");
        assertSame(VimMode.INSERT, h.vimState().getMode());
        is("(a (b) c)");
        at(0, 5);
        h.keys("x<Esc>");
        is("(a (bx) c)");
        h.keys("u");
        is("(a b c)");
    }

    @Test
    public void bracketWrapRowsTypeIntoTheWrapAndUndoInOneStep() {
        assumeTrue(brackets());
        vim("(a b c)").cursor(0, 3).keys("\\e[");
        assertSame(VimMode.INSERT, h.vimState().getMode());
        is("(a [ b] c)");
        at(0, 4);
        h.keys("x<Esc>");
        is("(a [x b] c)");
        h.keys("u");
        is("(a b c)");
        vim("(a b c)").cursor(0, 3).keys("\\e]");
        assertSame(VimMode.INSERT, h.vimState().getMode());
        is("(a [b] c)");
        at(0, 5);
        h.keys("x<Esc>u");
        is("(a b c)");
    }

    @Test
    public void wordObjectsStayWordObjects() {
        vim("(a (b c) d)").cursor(0, 3).keys("viw");
        selected("(");
    }
}
