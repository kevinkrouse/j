package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureNamespaceEnvironmentTest {
    private static String resolve(String source, String dialect, String head) {
        return ClojureNamespaceEnvironment.from(ClojureReader.parse(source).logicalForms(), dialect)
                .canonical(head, Map.of(), Map.of());
    }

    @ParameterizedTest
    @CsvSource({"tx/f,my.dep/f", "da/g,my.dep/g", "f,my.other/f", "when,my.app/when",
            "unknown,my.app/unknown", "other/f,other/f", "tx/foo/bar,my.dep/foo/bar"})
    void aliasesExplicitRefersAndFileNamespaceResolveWithoutRuntimeOwnership(String head, String expected) {
        String source = "(ns my.app (:require [my.dep :as tx] [my.dep :as-alias da] [my.other :refer [f]]))";
        assertEquals(expected, resolve(source, "clj", head));
    }

    @Test
    void absentNamespaceDoesNotInventCanonicalCoreOwnership() {
        assertNull(resolve("(def x 1)", "clj", "when"));
        assertEquals("other/f", resolve("(def x 1)", "clj", "other/f"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "(ns my.app (:require (my.app [lib :as x] [other :as y])))",
        "(ns my.app (:require [my.app [lib :as x] [other :as y]]))"
    })
    void prefixLibspecGroupsQualifyChildren(String source) {
        assertEquals("my.app.lib/f", resolve(source, "clj", "x/f"));
        assertEquals("my.app.other/f", resolve(source, "clj", "y/f"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "#?(:clj (ns app (:require [a :as x])) :cljs (ns app (:require [b :as x])))",
        "(ns app #?(:clj (:require [a :as x]) :cljs (:require [b :as x])))",
        "(ns app (:require #?@(:clj [[a :as x]] :cljs [[b :as x]])))",
        "(ns app (:require #?(:clj #?(:clj [a :as x] :cljs [ignored :as x]) :cljs [b :as x])))"
    })
    void sourceDialectSelectsNamespaceFacts(String source) {
        assertEquals("a/f", resolve(source, "clj", "x/f"));
        assertEquals("b/f", resolve(source, "cljs", "x/f"));
    }

    @Test
    void conditionalReferNamesFollowSourceDialect() {
        String source = "(ns app (:require [lib :refer #?(:clj [f] :cljs [g])]))";
        assertEquals("lib/f", resolve(source, "clj", "f"));
        assertEquals("lib/g", resolve(source, "cljs", "g"));
        assertEquals("app/f", resolve(source, "cljs", "f"));
    }


    @ParameterizedTest
    @ValueSource(strings = {
        "'(ns app (:require [lib :as x]))", "#tag(ns app (:require [lib :as x]))",
        "@(ns app (:require [lib :as x]))", "(ns app (:require '[lib :as x]))",
        "(ns app (:require #tag [lib :as x]))", "(ns app (:require [ :as ]) [x :refer])"
    })
    void decoratedOrMalformedNamespaceDataDoesNotFabricateAliases(String source) {
        assertEquals("x/f", resolve(source, "clj", "x/f"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"^{:doc \"d\"}", "^:no-doc"})
    void metadataDoesNotHideTheNamespaceName(String metadata) {
        String source = "(ns " + metadata + " app (:require [lib :as x]))";
        assertEquals("lib/f", resolve(source, "clj", "x/f"));
        assertEquals("app/local", resolve(source, "clj", "local"));
    }
}
