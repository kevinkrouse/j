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
