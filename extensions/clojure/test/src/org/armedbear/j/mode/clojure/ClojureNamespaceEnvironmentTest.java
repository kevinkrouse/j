package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureNamespaceEnvironmentTest {
    private static ClojureNamespaceEnvironment env(String source) {
        return env(source, "clj");
    }

    private static ClojureNamespaceEnvironment env(String source, String dialect) {
        return ClojureNamespaceEnvironment.from(ClojureReader.parse(source).logicalForms(), dialect);
    }

    private static final String RICH =
            "(ns my.app (:require [my.dep :as tx] [my.dep :as-alias da]"
            + " [my.other :refer [f]] [my.app :refer [/]]))";

    @ParameterizedTest
    @CsvSource(value = {
        "clojure.core/when, clojure.core/when",
        "when, clojure.core/when",
        "app/when, app/when",
        "tx/f, my.dep/f",
        "da/g, my.dep/g",
        "f, my.other/f",
        "/, my.app//",
        "tx/foo/bar, my.dep/foo/bar",
        "frobnicate, null",
        "unknown.ns/x, unknown.ns/x",
    }, nullValues = "null")
    void richNamespaceResolvesHeads(String head, String expected) {
        assertEquals(expected, env(RICH).canonical(head, Set.of()));
    }

    @ParameterizedTest
    @CsvSource(value = {
        "when, clojure.core/when",
        "f, null",
    }, nullValues = "null")
    void noNsFormKeepsCoreDefaults(String head, String expected) {
        assertEquals(expected, env("(def x 1)").canonical(head, Set.of()));
    }

    @ParameterizedTest
    @CsvSource(value = {
        "f, null",
        "my.other/f, my.other/f",
        "tx/f, my.dep/f",
    }, nullValues = "null")
    void localShadowBlocksOnlyBareNames(String head, String expected) {
        assertEquals(expected, env(RICH).canonical(head, Set.of("f")));
    }

    @Test
    void shadowedBareCoreNameResolvesNull() {
        assertNull(env(RICH).canonical("when", Set.of("when")));
    }

    @Test
    void coreExclusionSuppressesBareWhen() {
        ClojureNamespaceEnvironment e = env("(ns my.app (:refer-clojure :exclude [when]))");
        assertNull(e.canonical("when", Set.of()));
        assertTrue(e.blocksBuiltin("when"));
        assertEquals("clojure.core/if", e.canonical("if", Set.of()));
    }

    @Test
    void coreRenameMapsNewNameAndBlocksOld() {
        ClojureNamespaceEnvironment e = env("(ns my.app (:refer-clojure :rename {when whenever}))");
        assertEquals("clojure.core/when", e.canonical("whenever", Set.of()));
        assertNull(e.canonical("when", Set.of()));
        assertTrue(e.blocksBuiltin("when"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "(ns my.app (:refer-clojure :exclude [when]) (:require [my.app :refer [when]]))",
        "(ns my.app (:require [my.app :refer [when]]) (:refer-clojure :exclude [when]))",
    })
    void explicitCustomReferBeatsCoreExclusion(String source) {
        assertEquals("my.app/when", env(source).canonical("when", Set.of()));
    }

    @ParameterizedTest
    @CsvSource(value = {
        "f, null",
        "when, null",
        "my.lib/f, my.lib/f",
    }, nullValues = "null")
    void referAllNeverGuessesNames(String head, String expected) {
        assertEquals(expected, env("(ns my.app (:require [my.lib :refer :all]))").canonical(head, Set.of()));
    }

    @Test
    void conflictingRefersStayBlockedAcrossThirdNamespace() {
        ClojureNamespaceEnvironment e = env(
                "(ns my.app (:require [a.b :refer [f]] [c.d :refer [f]] [e.g :refer [f]]))");
        assertNull(e.canonical("f", Set.of()));
        assertTrue(e.blocksBuiltin("f"));
    }

    @Test
    void conflictingAliasesStayLiteral() {
        ClojureNamespaceEnvironment e = env("(ns my.app (:require [a.b :as x] [c.d :as x]))");
        assertEquals("x/f", e.canonical("x/f", Set.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "(ns my.app (:require (my.app [lib :as x] [other :as y])))",
        "(ns my.app (:require [my.app [lib :as x] [other :as y]]))",
    })
    void prefixGroupsQualifyWithDots(String source) {
        ClojureNamespaceEnvironment e = env(source);
        assertEquals("my.app.lib/f", e.canonical("x/f", Set.of()));
        assertEquals("my.app.other/f", e.canonical("y/f", Set.of()));
    }

    @Test
    void rootConditionalSelectsDialectBranch() {
        String source = "#?(:clj (ns my.app (:require [a.b :as x])) :cljs (ns other (:require [c.d :as y])))";
        assertEquals("a.b/f", env(source, "clj").canonical("x/f", Set.of()));
        assertEquals("c.d/f", env(source, "cljs").canonical("y/f", Set.of()));
        assertEquals("x/f", env(source, "cljs").canonical("x/f", Set.of()));
    }

    @Test
    void clauseConditionalSelectsDialectBranch() {
        String source = "(ns my.app #?(:clj (:require [a :as x]) :cljs (:require [b :as y])))";
        assertEquals("a/f", env(source, "clj").canonical("x/f", Set.of()));
        assertEquals("b/f", env(source, "cljs").canonical("y/f", Set.of()));
    }

    @Test
    void libspecOptionConditionalSelectsDialectBranch() {
        String source = "(ns my.app (:require [my.lib :refer #?(:clj [f] :cljs [g])]))";
        assertEquals("my.lib/f", env(source, "clj").canonical("f", Set.of()));
        assertEquals("my.lib/g", env(source, "cljs").canonical("g", Set.of()));
    }

    @Test
    void spliceConditionalAddsSelectedLibspecs() {
        String source = "(ns my.app (:require #?@(:clj [[a :as x]] :cljs [[b :as y]])))";
        assertEquals("a/f", env(source, "clj").canonical("x/f", Set.of()));
        assertEquals("b/f", env(source, "cljs").canonical("y/f", Set.of()));
    }

    @Test
    void nestedConditionalsResolve() {
        String source = "(ns my.app (:require #?(:clj #?(:clj [a :as x] :cljs [z :as q]) :cljs [b :as y])))";
        assertEquals("a/f", env(source, "clj").canonical("x/f", Set.of()));
        assertEquals("b/f", env(source, "cljs").canonical("y/f", Set.of()));
    }

    @Test
    void defaultBranchWinsWhenMatchedFirst() {
        String source = "(ns my.app (:require #?(:default [a :as x] :clj [b :as y])))";
        assertEquals("a/f", env(source, "clj").canonical("x/f", Set.of()));
    }

    @Test
    void dialectBranchWinsBeforeDefault() {
        String source = "(ns my.app (:require #?(:clj [a :as x] :default [b :as y])))";
        assertEquals("a/f", env(source, "clj").canonical("x/f", Set.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "'(ns my.app) '(ns evil (:require [wicked :as w]))",
        "(ns my.app (:require '[evil :as e]))",
        "(ns my.app (:require #tag [evil :as e]))",
    })
    void quotedOrTaggedLibspecsCreateNoAliases(String source) {
        assertEquals("w/f", env(source).canonical("w/f", Set.of()));
        assertEquals("e/f", env(source).canonical("e/f", Set.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "'(ns my.app (:require [a :as x]))",
        "#tag(ns my.app (:require [a :as x]))",
        "@(ns my.app (:require [a :as x]))",
    })
    void decoratedNsFormsAreNotRealNamespaces(String source) {
        ClojureNamespaceEnvironment e = env(source);
        assertEquals("x/f", e.canonical("x/f", Set.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "(ns ^{:doc \"d\"} my.app (:require [a :as x]))",
        "(ns ^:no-doc my.app (:require [a :as x]))",
    })
    void metadataOnNsIsAllowed(String source) {
        assertEquals("a/f", env(source).canonical("x/f", Set.of()));
    }

    @Test
    void requireMacrosAliasResolvesInCljs() {
        ClojureNamespaceEnvironment e =
                env("(ns my.app (:require-macros [my.macros :as m]))", "cljs");
        assertEquals("my.macros/f", e.canonical("m/f", Set.of()));
    }

    @Test
    void referMacrosResolvesInCljs() {
        ClojureNamespaceEnvironment e =
                env("(ns my.app (:require [my.lib :refer-macros [f]]))", "cljs");
        assertEquals("my.lib/f", e.canonical("f", Set.of()));
    }

    @Test
    void malformedNsFabricatesNoAlias() {
        ClojureNamespaceEnvironment e = env("(ns my.app (:require [ :as ]) [x :refer])");
        assertEquals("x/f", e.canonical("x/f", Set.of()));
        assertFalse(e.blocksBuiltin("f"));
    }
}
