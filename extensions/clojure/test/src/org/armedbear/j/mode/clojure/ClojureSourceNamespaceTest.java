/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class ClojureSourceNamespaceTest {
    private static Optional<ClojureSourceNamespace.Declared> find(String text, int offset) {
        return ClojureSourceNamespace.find(ClojureReader.parse(text), offset);
    }

    private static ClojureSourceNamespace.Declared declared(String text, int offset) {
        return find(text, offset).orElseThrow();
    }

    @Test
    void simpleNamespace() {
        String text = "(ns app.core\n  (:require [clojure.string :as str]))\n\n(defn f [] 1)\n";
        var ns = declared(text, text.indexOf("(defn"));
        assertEquals("app.core", ns.name());
        assertEquals("(ns app.core\n  (:require [clojure.string :as str]))", ns.form());
        assertTrue(ns.complete());
    }

    @Test
    void metadataOnNameAndForm() {
        String text = "(ns ^:no-doc ^{:author \"k\"} app.core)\n(f)";
        var ns = declared(text, text.indexOf("(f)"));
        assertEquals("app.core", ns.name());
        assertEquals("(ns ^:no-doc ^{:author \"k\"} app.core)", ns.form());

        String prefixed = "^:lint (ns app.prefixed)\n(f)";
        var outer = declared(prefixed, prefixed.indexOf("(f)"));
        assertEquals("app.prefixed", outer.name());
        assertEquals("^:lint (ns app.prefixed)", outer.form());
    }

    @Test
    void qualifiedCoreHead() {
        String text = "(clojure.core/ns app.qualified)\n(f)";
        var ns = declared(text, text.length());
        assertEquals("app.qualified", ns.name());
        assertEquals("(clojure.core/ns app.qualified)", ns.form());
    }

    @Test
    void noNamespaceFormIsEmpty() {
        assertTrue(find("(defn f [] 1)\n(nsx app)\n(other/ns app)", 3).isEmpty());
        assertTrue(find("", 0).isEmpty());
    }

    @Test
    void conditionalDeclarationUsesTheJvmBranchAndItsExactText() {
        String jvm = "(ns app.jvm (:require [clojure.string :as s]))";
        String text = "#?(:cljs (ns app.browser) :clj " + jvm + ")\n(f)";
        assertEquals(new ClojureSourceNamespace.Declared("app.jvm", jvm, true), declared(text, text.length()));
        assertEquals("app.shared", declared("#?(:cljs (ns app.browser) :default (ns app.shared))", 0).name());
        assertTrue(find("'#?(:clj (ns never))", 0).isEmpty());
    }

    @Test
    void declarationsListEveryTopLevelNsFormInOrderWithTheJvmBranch() {
        String text = "(ns app.a)\n'(ns quoted)\n#?(:cljs (ns app.web) :clj (ns app.b))\n(comment (ns nested))\n(ns app.a (:require x))\n(ns app.open";
        var all = ClojureSourceNamespace.declarations(ClojureReader.parse(text));
        assertEquals(4, all.size(), all.toString());
        assertEquals(new ClojureSourceNamespace.Declared("app.a", "(ns app.a)", true), all.get(0));
        assertEquals("app.b", all.get(1).name());
        assertEquals("(ns app.a (:require x))", all.get(2).form());
        assertEquals("app.open", all.get(3).name());
        assertFalse(all.get(3).complete());
        assertTrue(ClojureSourceNamespace.declarations(ClojureReader.parse("(def x 1)")).isEmpty());
    }

    @Test
    void nearestPrecedingNamespaceGoverns() {
        String text = "(ns first.one)\n(a)\n(ns second.one)\n(b)\n";
        assertEquals("first.one", declared(text, text.indexOf("(a)")).name());
        assertEquals("second.one", declared(text, text.indexOf("(ns second")).name());
        assertEquals("second.one", declared(text, text.indexOf("(b)")).name());
        assertEquals("second.one", declared(text, text.length()).name());
    }

    @Test
    void offsetBeforeFirstNamespaceUsesFirstFollowing() {
        String text = "; header\n(a)\n(ns first.one)\n(ns second.one)\n";
        assertEquals("first.one", declared(text, 0).name());
        assertEquals("first.one", declared(text, text.indexOf("(a)")).name());
        assertEquals("first.one", declared(text, text.indexOf("(ns first")).name());
    }

    @Test
    void incompleteNamespaceForm() {
        String text = "(ns app.open\n  (:require [clojure.string :as str]";
        var ns = declared(text, text.length());
        assertEquals("app.open", ns.name());
        assertEquals(text, ns.form());
        assertFalse(ns.complete());
    }

    @Test
    void missingOrNonSymbolNameIsNull() {
        var empty = declared("(ns)", 4);
        assertNull(empty.name());
        assertEquals("(ns)", empty.form());
        assertTrue(empty.complete());
        assertNull(declared("(ns \"app\")", 0).name());
        assertNull(declared("(ns :app)", 0).name());
        assertNull(declared("(ns 'app)", 0).name());
        assertNull(declared("(ns #_skipped)", 0).name());
        assertEquals("app.real", declared("(ns #_skipped app.real)", 0).name());
    }

    @Test
    void discardedAndQuotedNamespaceFormsIgnored() {
        assertTrue(find("#_(ns discarded)\n'(ns quoted)\n`(ns syntax)\n(f)", 0).isEmpty());
        String text = "#_(ns discarded)\n'(ns quoted)\n(ns real.one)\n(f)";
        var ns = declared(text, text.indexOf("(f)"));
        assertEquals("real.one", ns.name());
        assertEquals("(ns real.one)", ns.form());
        assertEquals("real.one", declared(text, 0).name());
    }

    @Test
    void nestedNamespaceFormsIgnored() {
        assertTrue(find("(comment\n  (ns inside.comment))\n(f)", 0).isEmpty());
        assertTrue(find("(do (ns inside.do))\n[(ns inside.vector)]", 0).isEmpty());
        String text = "(ns real.one)\n(comment (ns inside.comment))\n(f)";
        assertEquals("real.one", declared(text, text.indexOf("(f)")).name());
    }
}
