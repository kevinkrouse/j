/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Property;
import org.armedbear.j.vim.VimIndentExamples;
import org.junit.jupiter.api.Test;

/** ==, =- and Visual = over forms, and the indent preferences, in Clojure. */
public class ClojureVimIndentTest extends VimIndentExamples {
    @Override
    protected EditorHarness open(String text) {
        return EditorHarness.create().mode(ClojureMode.create(90910)).vim().value(text);
    }

    @Test
    public void theSpecsWhitespaceExamples() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(defn f   []\n  (   foo a)\n  [  b  c  ]\n  {  :k  1  }\n  (a c   ))").keys("=-");
        is("(defn f   []\n  (foo a)\n  [b  c]\n  {:k  1}\n  (a c))");
    }

    @Test
    public void aCloserOnItsOwnLineMovesUp() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(defn f []\n  (a c\n    ))").keys("=-");
        is("(defn f []\n  (a c))");
    }

    @Test
    public void aCharacterLiteralKeepsItsSpace() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(str \\(   \\  )").keys("=-");
        is("(str \\(   \\ )");
    }

    @Test
    public void doubledEqualsWithTheFormatterOwnRules() {
        vim("(defn f []\n  (let [x 1]\n        x))").cursor(2, 8).keys("==");
        is("(defn f []\n  (let [x 1]\n    x))");
        at(2, 4);
        vim("(defn f []\n(let [x 1]\nx))").cursor(2, 0).keys("2==");
        is("(defn f []\n  (let [x 1]\n    x))");
    }
}
