/*
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.IndentCommands;
import org.armedbear.j.Line;
import org.armedbear.j.MotionCommands;
import org.armedbear.j.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureIndentationResolutionTest {
    private static void reindent(String source, String expected) {
        EditorHarness h = EditorHarness.create(source).mode(ClojureMode.create(90006));
        try {
            h.buffer().setProperty(Property.USE_TABS, false);
            MotionCommands.selectAll(h.editor());
            IndentCommands.indentRegion(h.editor());
            h.assertText(expected);
        }
        finally {
            h.close();
        }
    }

    private static int configured(String source, int row, String preference) {
        ClojureMode mode = ClojureMode.create(90006);
        EditorHarness h = EditorHarness.create(source).mode(mode);
        try {
            int[] result = new int[1];
            h.buffer().withWriteLock(() -> {
                Line line = h.buffer().getFirstLine();
                for (int i = 0; i < row; ++i)
                    line = line.next();
                try (ClojureIndentation scope = new ClojureIndentation(mode, h.buffer(),
                        ClojureIndentSpec.parse(preference))) {
                    result[0] = scope.getCorrectIndentation(line, h.buffer());
                }
            });
            return result[0];
        }
        finally {
            h.close();
        }
    }

    @Test
    public void letBindingIsAbsentFromItsInitializerAndVisibleInLaterOnes() {
        reindent("(let [when (when test\nvalue)\nlater (when test\nvalue)]\n(when test\nvalue))\n",
                "(let [when (when test\n             value)\n      later (when test\n                  value)]\n  (when test\n        value))\n");
    }

    @Test
    public void functionParameterShadowsCoreMacro() {
        reindent("(fn [when]\n(when test\nvalue))\n",
                "(fn [when]\n  (when test\n        value))\n");
    }

    @Test
    public void ifLetBindingDoesNotLeakIntoElse() {
        reindent("(if-let [when f]\n(when test\nvalue)\n(when test\nvalue))\n",
                "(if-let [when f]\n  (when test\n        value)\n  (when test\n    value))\n");
    }

    @Test
    public void asThreadBindingShadowsCoreMacroInItsSteps() {
        reindent("(as-> object when\n(when test\nvalue))\n",
                "(as-> object when\n  (when test\n        value))\n");
    }

    @Test
    public void typeFieldsShadowCoreNamesOnlyInsideMethodBodies() {
        reindent("(deftype T [when]\nObject\n(ordinary [this]\n(when test\nvalue)))\n",
                "(deftype T [when]\n  Object\n  (ordinary [this]\n    (when test\n          value)))\n");
    }

    @Test
    public void destructuringKeywordsIntroduceLocalsButDefaultKeysDoNot() {
        reindent("(let [{:keys [:foo/when]} m]\n(when test\nvalue))\n",
                "(let [{:keys [:foo/when]} m]\n  (when test\n        value))\n");
        reindent("(let [{:keys [x] :or {when fallback}} m]\n(when test\nvalue))\n",
                "(let [{:keys [x] :or {when fallback}} m]\n  (when test\n    value))\n");
    }

    @Test
    public void letfnNamesAreMutuallyVisibleWithoutTreatingTheirHeadersAsCalls() {
        reindent("(letfn [(when [x]\nx)\n(other [x]\n(when test\nvalue))]\n(when test\nvalue))\n",
                "(letfn [(when [x]\n          x)\n        (other [x]\n          (when test\n                value))]\n  (when test\n        value))\n");
    }

    @Test
    public void quotedListsAreDataAndUnquoteRestoresCodeOnlyInsideSyntaxQuote() {
        reindent("'(when test\nvalue)\n", "'(when test\n  value)\n");
        reindent("`(when test\n~(when test\nvalue))\n",
                "`(when test\n  ~(when test\n     value))\n");
        reindent("'(when test\n~(when test\nvalue))\n",
                "'(when test\n  ~(when test\n    value))\n");
    }

    @Test
    public void decoratedHeadExpressionsAreNotMacroInvocations() {
        reindent("('when test\nvalue)\n", "('when test\n       value)\n");
        reindent("(@when test\nvalue)\n", "(@when test\n       value)\n");
        reindent("(#'when test\nvalue)\n", "(#'when test\n        value)\n");
    }

    @Test
    public void explicitCoreQualificationAndCoreExclusionAreNotNameOnlyHeuristics() {
        reindent("(clojure.core/when test\nvalue)\n", "(clojure.core/when test\n  value)\n");
        reindent("(my.lib/when test\nvalue)\n", "(my.lib/when test\n             value)\n");
        reindent("(ns demo (:refer-clojure :exclude [when]))\n(when test\nvalue)\n",
                "(ns demo (:refer-clojure :exclude [when]))\n(when test\n      value)\n");
        reindent("(app/foo/when x\nbody)\n", "(app/foo/when x\n              body)\n");
    }

    @Test
    public void referAllTestFileUsesStandardTestLayout() {
        reindent("(ns my.app.core-test (:require [clojure.test :refer :all]))\n"
                + "(deftest adds\n(testing \"one plus one\"\n(is (= 2 (+ 1 1)))))\n"
                + "(let [x 1]\n(fn []\n(when x\nx)))\n",
                "(ns my.app.core-test (:require [clojure.test :refer :all]))\n"
                + "(deftest adds\n  (testing \"one plus one\"\n    (is (= 2 (+ 1 1)))))\n"
                + "(let [x 1]\n  (fn []\n    (when x\n      x)))\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"let [when f]", "fn [when]", "fn named [when]"})
    public void referAllFallbackProfilesStillTrackLexicalBindings(String bindingForm) {
        String ns = "(ns my.app.core-test (:require [clojure.test :refer :all]))\n";
        reindent(ns + "(" + bindingForm + "\n(when test\nvalue))\n",
                ns + "(" + bindingForm + "\n  (when test\n        value))\n");
    }

    @Test
    public void referAllNeverInfersCanonicalCoreOverrideButSpellingDefaultRemains() {
        String ns = "(ns my.app.core-test (:require [clojure.test :refer :all]))\n";
        assertEquals(2, configured(ns + "(when test\nbody)", 2,
                "{:version 1 :rules {clojure.core/when {:kind :align}}}"));
    }

    @Test
    public void canonicalAliasAndRenameOverridesBeatLiteralAndUnqualifiedPreferences() {
        String preference = "{:version 1 :rules {my.app/with-transaction {:kind :body} "
                + "tx/with-transaction {:kind :align} transact {:kind :align} with-transaction {:kind :align}}}";
        String ns = "(ns demo (:require [my.app :as tx :refer [with-transaction] "
                + ":rename {with-transaction transact}]))\n";
        assertEquals(2, configured(ns + "(tx/with-transaction x\nbody)", 2, preference));
        assertEquals(2, configured(ns + "(transact x\nbody)", 2, preference));
    }

    @Test
    public void underscoreIsARealLocalBindingAndBlocksCanonicalPreferenceResolution() {
        String source = "(ns demo (:require [my.app :refer [_]]))\n(let [_ f]\n  (_ test\nvalue))";
        assertEquals(5, configured(source, 3,
                "{:version 1 :rules {my.app/_ {:kind :body}}}"));
    }
}
