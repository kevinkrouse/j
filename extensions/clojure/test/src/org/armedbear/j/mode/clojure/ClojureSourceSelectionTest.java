/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ClojureSourceSelectionTest {
    private static String defn(String text, int caret) {
        var selection = ClojureSourceSelection.defn(ClojureReader.parse(text), caret);
        return text.substring(selection.start(), selection.end());
    }

    private static String last(String text, int caret) {
        var selection = ClojureSourceSelection.lastExpression(ClojureReader.parse(text), caret);
        return text.substring(selection.start(), selection.end());
    }

    private static String current(String text, int caret) {
        var selection = ClojureSourceSelection.currentForm(ClojureReader.parse(text), caret);
        return text.substring(selection.start(), selection.end());
    }

    @Test
    void currentTestSelectsOnlyTheNameOfALiveJvmTest() {
        String source = "(ns docs (:require [docs :as t]))\n(ns mine (:require [clojure.test :as t]))\n"
                + "#_(deftest skipped) '(deftest quoted) (comment (deftest example)) (docs/deftest not-code)\n"
                + "#?(:cljs (deftest js-only) :clj (t/deftest ^:slow #_old actual (is true))); trailing";
        var index = ClojureReader.parse(source);
        var span = ClojureSourceSelection.testVar(index, source.indexOf("(is true)"));
        assertEquals("actual", source.substring(span.start(), span.end()));
        for (String data : new String[]{"skipped", "quoted", "example", "not-code", "js-only", "; trailing"})
            assertThrows(IllegalArgumentException.class, () -> ClojureSourceSelection.testVar(index, source.indexOf(data)));
    }

    @Test
    void currentTestResolvesTheJvmNamespaceAndItsReferredTestMacros() {
        for (String clause : new String[] {
                ":require [clojure.test :refer [#?(:clj deftest)] :rename {deftest check}]",
                ":use [clojure.test :only [deftest] :rename {deftest check}]",
                ":require (clojure set [test :as t])",
                ":require [clojure.test :refer :all]",
                ":use clojure.test"
        }) {
            String macro = clause.contains("check") ? "check" : clause.contains(":as t") ? "t/deftest" : "deftest";
            String text = "(ns first)\n(#?(:clj ns) second (" + clause + "))\n(" + macro + " second/works)";
            var index = ClojureReader.parse(text);
            var span = ClojureSourceSelection.testVar(index, text.indexOf("works"));
            assertEquals("works", text.substring(span.start(), span.end()), clause);
            assertEquals("second", ClojureSourceNamespace.find(index, span.start()).orElseThrow().name(), clause);
        }
        String slash = "(ns app (:refer-clojure :exclude [/]) (:require [clojure.test :refer [deftest]])) (deftest /)";
        var span = ClojureSourceSelection.testVar(ClojureReader.parse(slash), slash.lastIndexOf('/'));
        assertEquals("/", slash.substring(span.start(), span.end()));
    }

    @Test
    void currentTestRejectsAnUnrelatedDeftestAndAForeignQualifiedVar() {
        for (String text : new String[] {
                "(ns app)\n(defn deftest [n] n)\n(deftest not-a-test)",
                "(ns app (:require [helper :refer [#?(:clj deftest)]]))\n(deftest not-a-test)",
                "(ns app (:use [clojure.test :exclude [deftest]]))\n(deftest not-a-test)",
                "(ns app)\n(clojure.test/deftest foreign/not-a-test)"
        }) {
            var index = ClojureReader.parse(text);
            assertThrows(IllegalArgumentException.class,
                    () -> ClojureSourceSelection.testVar(index, text.indexOf("not-a-test")), text);
        }
    }

    // Conjure's current form, with vim's cursor on a character.
    @Test
    void currentFormIsTheInnermostCollectionUnderTheCaret() {
        String text = "(defn f [x] (+ x #{1 2} '(a)))  ";
        assertEquals("(+ x #{1 2} '(a))", current(text, text.indexOf("+ x")), "an atom selects its form");
        assertEquals("(+ x #{1 2} '(a))", current(text, text.indexOf("(+")), "on its opener");
        assertEquals("#{1 2}", current(text, text.indexOf("#{")), "on its prefix, which it keeps");
        assertEquals("#{1 2}", current(text, text.indexOf("2}") + 1), "on its closer");
        assertEquals("'(a)", current(text, text.indexOf("a)")));
        assertEquals("[x]", current(text, text.indexOf("x]")));
        assertEquals("(defn f [x] (+ x #{1 2} '(a)))", current(text, text.indexOf("defn")));
        assertThrows(IllegalArgumentException.class, () -> current(text, text.indexOf("  ")), "past the closer");
        assertThrows(IllegalArgumentException.class, () -> current("atom", 1), "no collection");
    }

    @Test
    void currentFormRefusesDiscardedAndIncompleteForms() {
        String text = "(do #_(skip me) (keep))";
        assertThrows(IllegalArgumentException.class, () -> current(text, text.indexOf("me")));
        assertThrows(IllegalArgumentException.class, () -> current(text, text.indexOf("#_")), "its discard prefix too");
        String atom = "(do #_ignored (keep))";
        assertThrows(IllegalArgumentException.class, () -> current(atom, atom.indexOf("ignored")));
        assertEquals("(keep)", current(text, text.indexOf("keep")));
        assertThrows(IllegalArgumentException.class, () -> current("(open (closed)", 2));
    }

    @Test
    void outerFormAndAdjacentBoundaries() {
        String text = "(defn f [] (work))(+ 1 2)  ";
        assertEquals("(defn f [] (work))", defn(text, text.indexOf("work")));
        assertEquals("(+ 1 2)", defn(text, text.indexOf("(+")));
        assertEquals("(+ 1 2)", defn(text, text.indexOf("  ")));
        assertThrows(IllegalArgumentException.class, () -> defn(text, text.length()));
    }

    @Test
    void commentChildrenAndDiscards() {
        String text = "(comment (def a 1) (comment '(+ 1 2)) (defn f [] #_(debug) (work)))";
        assertEquals("(def a 1)", defn(text, text.indexOf("def a")));
        assertEquals("'(+ 1 2)", defn(text, text.indexOf("+ 1")));
        assertEquals("(defn f [] #_(debug) (work))", defn(text, text.indexOf("debug")));
        assertThrows(IllegalArgumentException.class, () -> defn(text, text.indexOf("comment")));
        String discarded = "(comment #_(hidden) (live))";
        assertThrows(IllegalArgumentException.class, () -> defn(discarded, discarded.indexOf("hidden")));
        assertEquals("(live)", defn(discarded, discarded.indexOf("live")));
    }

    @Test
    void quotedCommentFormsAreDataNotVirtualTopLevel() {
        String quoted = "'(comment (danger))";
        assertEquals(quoted, defn(quoted, quoted.indexOf("danger")));
        String quotedHead = "('comment (danger))";
        assertEquals(quotedHead, defn(quotedHead, quotedHead.indexOf("danger")));
        String function = "#(comment (danger))";
        assertEquals(function, defn(function, function.indexOf("danger")));
        String referred = "(ns example (:require [other :refer [comment]]))\n(comment (danger))";
        assertEquals("(comment (danger))", defn(referred, referred.indexOf("danger")));
        String excluded = "(ns example (:refer-clojure :exclude [comment]))\n(comment (danger))";
        assertEquals("(comment (danger))", defn(excluded, excluded.indexOf("danger")));
        String only = "(ns example (:refer-clojure :only [inc]))\n(comment (danger))";
        assertEquals("(comment (danger))", defn(only, only.indexOf("danger")));
        String renamed = "(ns example (:refer-clojure :rename {comment core-comment}))\n(comment (danger))";
        assertEquals("(comment (danger))", defn(renamed, renamed.indexOf("danger")));
        String renamedCore = "(ns example (:refer-clojure :rename {comment core-comment}))\n(core-comment (live))";
        assertEquals("(live)", defn(renamedCore, renamedCore.indexOf("live")));
        String aliased = "(ns example (:require [clojure.core :as core]))\n(core/comment (live))";
        assertEquals("(live)", defn(aliased, aliased.indexOf("live")));
        String renameBeforeOnly =
                "(ns example (:refer-clojure :rename {comment core-comment} :only [comment]))\n(comment (danger))";
        assertEquals("(comment (danger))", defn(renameBeforeOnly, renameBeforeOnly.indexOf("danger")));
        String excludeBeforeOnly =
                "(ns example (:refer-clojure :exclude [comment] :only [comment]))\n(comment (danger))";
        assertEquals("(comment (danger))", defn(excludeBeforeOnly, excludeBeforeOnly.indexOf("danger")));
        String excludedRename =
                "(ns example (:refer-clojure :exclude [comment] :rename {comment c}))\n(c (danger))";
        assertEquals("(c (danger))", defn(excludedRename, excludedRename.indexOf("danger")));
    }

    @Test
    void lastExpressionRejectsFormsInsideDiscardedData() {
        String text = "#_(outer (inner))";
        assertThrows(IllegalArgumentException.class, () -> last(text, text.indexOf("))") + 1));
    }

    @Test
    void lastExpressionRetainsPrefixesAndRefusesDiscard() {
        String text = "'alpha ; comment\n#_(ignored) '(+ 1 2)  ";
        assertEquals("'(+ 1 2)", last(text, text.length()));
        assertThrows(IllegalArgumentException.class, () -> last(text, text.indexOf(" '(+")));
        assertEquals("'alpha", last(text, text.indexOf(" ;")));
        String incomplete = "(complete) (unfinished";
        assertThrows(IllegalArgumentException.class, () -> last(incomplete, incomplete.length()));
        String dangling = "(a) #_";
        assertThrows(IllegalArgumentException.class, () -> last(dangling, dangling.length()));
        String incompleteDiscard = "(a) #_(b";
        assertThrows(IllegalArgumentException.class, () -> last(incompleteDiscard, incompleteDiscard.length()));
        String doubleDiscard = "#_ #_ a b";
        assertThrows(IllegalArgumentException.class, () -> last(doubleDiscard, doubleDiscard.length()));
        assertThrows(IllegalArgumentException.class, () -> last(doubleDiscard, doubleDiscard.indexOf("a ") + 1));
        String prefixed = "#_'x y";
        assertEquals("y", last(prefixed, prefixed.length()));
        assertThrows(IllegalArgumentException.class, () -> last(prefixed, prefixed.indexOf("'x") + 2));
    }

    @Test
    void unclosedCommentRefusesAndDiscardBeforeHeadIsNotAChild() {
        String unclosed = "(comment (a)\n(defn g [] 1)";
        assertThrows(IllegalArgumentException.class, () -> defn(unclosed, unclosed.indexOf("defn")));
        String discardedHead = "(#_x comment (a))";
        assertThrows(IllegalArgumentException.class, () -> defn(discardedHead, discardedHead.indexOf("comment")));
        assertEquals("(a)", defn(discardedHead, discardedHead.indexOf("a)")));
    }

    @Test
    void incompleteSelectionIsRejected() {
        String text = "(defn broken [x] (+ x 1)";
        assertThrows(IllegalArgumentException.class, () -> defn(text, text.indexOf("broken")));
        assertThrows(IllegalArgumentException.class, () -> last(text, text.length()));
    }
}
