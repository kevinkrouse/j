/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.armedbear.j.Constants.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.stream.Stream;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.LocalTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

public class ClojureTagMetadataTest {
    private static List<LocalTag> tags(EditorHarness h) {
        ClojureMode mode = ClojureMode.create(90013);
        h.mode(mode);
        mode.getTagger(h.buffer()).run();
        return h.buffer().getTags();
    }

    @Test
    public void declarationFormsDetermineFunctionVariableAndTypeIcons() {
        EditorHarness h = EditorHarness.create("(ns app)\n(def value 1)\n(defonce state {})\n"
                + "(defn run [] 1)\n(defn- hidden [] 1)\n(defmacro with-x [] 1)\n"
                + "(defmulti draw :kind)\n(defmethod draw :brief [x] x)\n"
                + "(deftest works (is true))\n(defprotocol P (f [x]))\n"
                + "(defrecord R [])\n(deftype T [])\n(user/deffoo custom 1)\n");
        try {
            List<LocalTag> result = tags(h);
            assertEquals(List.of("app", "value", "state", "run", "hidden", "with-x", "draw",
                    "draw", "works", "P", "R", "T", "custom"),
                    result.stream().map(LocalTag::getMethodName).toList());
            assertEquals(List.of(TAG_NAMESPACE, TAG_VAR, TAG_VAR, TAG_DEFUN, TAG_DEFUN, TAG_MACRO,
                    TAG_GENERIC_FUNCTION, TAG_METHOD, TAG_TEST, TAG_INTERFACE, TAG_CLASS, TAG_TYPE, TAG_VAR),
                    result.stream().map(LocalTag::getType).toList());
        }
        finally {
            h.close();
        }
    }

    static Stream<Arguments> privacyCases() {
        return Stream.of(
                Arguments.of("(def ^:private x 1)", true),
                Arguments.of("(defonce ^{:private true} x 1)", true),
                Arguments.of("(defn- ^{:private false} x [] 1)", true),
                Arguments.of("(deftest- ^{:private false} x 1)", true),
                Arguments.of("(def ^:private ^{:private false} x 1)", true),
                Arguments.of("(def ^{:private false} ^:private x 1)", false),
                Arguments.of("(def ^{:private nil} x 1)", false),
                Arguments.of("(def ^{:private 0} x 1)", true),
                Arguments.of("(def ^{:private :yes} x 1)", true),
                Arguments.of("(def ^{:private []} x 1)", true),
                Arguments.of("(def ^{:private #{}} x 1)", true),
                Arguments.of("(def ^{:private (boolean false)} x 1)", false),
                Arguments.of("(defn- x {:private (not true)} [] 1)", false),
                Arguments.of("(def ^{:private unknown-setting} x 1)", false),
                Arguments.of("(def ^:foo/private x 1)", false),
                Arguments.of("(def ^{:foo/private true} x 1)", false),
                Arguments.of("(def ^#:foo{:private true} x 1)", false),
                Arguments.of("(def ^#:foo{:_/private true} x 1)", true),
                Arguments.of("^:private (def x 1)", false),
                Arguments.of("(^:private defn x [] 1)", false),
                Arguments.of("(def x {:private true})", false),
                Arguments.of("(defn x [] {:private true})", false),
                Arguments.of("(defn x \"doc\" {:private true} [] 1)", true),
                Arguments.of("(defn ^:private x {:private false} [] 1)", false),
                Arguments.of("(defn- x {:private false} [] 1)", false),
                Arguments.of("(defn x ([] 1) {:private true})", true),
                Arguments.of("(defn x {:private true} ([] 1) {:private false})", false),
                Arguments.of("(defmulti x \"doc\" {:private true} :kind)", true),
                Arguments.of("(defmethod ^:private x :brief [v] v)", false),
                Arguments.of("(defrecord ^:private x [])", false),
                Arguments.of("(deftype ^:private x [])", false),
                Arguments.of("(definterface ^:private x)", false),
                Arguments.of("(defprotocol ^:private x (f [this]))", true),
                Arguments.of("(def ^{#?@(:clj [:a 1] :cljs [:a 1]) :doc :private true "
                        + "#?@(:clj [:c 2] :cljs [:c 2]) :e} x 1)", false),
                Arguments.of("(def ^#?(:clj {:private false} :cljs {:private false}) ^:private x 1)", false),
                Arguments.of("(def ^{#_:private :other true} x 1)", false),
                Arguments.of("(def ^{:private #_false true} x 1)", true));
    }

    @ParameterizedTest
    @MethodSource("privacyCases")
    public void privateBadgesFollowDeclarationMetadataNotBodyData(String source, boolean expected) {
        EditorHarness h = EditorHarness.create(source);
        try {
            List<LocalTag> result = tags(h);
            assertEquals(List.of("x"), result.stream().map(LocalTag::getMethodName).toList());
            assertEquals(expected, result.get(0).isPrivate(), source);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void deepMetadataChainsDoNotHideThePrivateAnnotation() {
        EditorHarness h = EditorHarness.create("(def " + "^:other ".repeat(12000) + "^:private x 1)");
        try {
            List<LocalTag> result = tags(h);
            assertEquals(List.of("x"), result.stream().map(LocalTag::getName).toList());
            assertEquals(true, result.get(0).isPrivate());
        }
        finally {
            h.close();
        }
    }
}
