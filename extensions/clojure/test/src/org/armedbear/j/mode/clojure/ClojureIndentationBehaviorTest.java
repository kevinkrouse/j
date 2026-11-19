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

import java.util.stream.Stream;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.IndentCommands;
import org.armedbear.j.MotionCommands;
import org.armedbear.j.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureIndentationBehaviorTest {
    private static EditorHarness on(String text) {
        EditorHarness h = EditorHarness.create(text).mode(ClojureMode.create(90007));
        h.buffer().setProperty(Property.USE_TABS, false);
        h.buffer().setProperty(Property.RESTRICT_CARET, true);
        return h;
    }

    private static void reindent(String source, String expected) {
        EditorHarness h = on(source);
        try {
            MotionCommands.selectAll(h.editor());
            IndentCommands.indentRegion(h.editor());
            h.assertText(expected);
        }
        finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"do", "comment", "try", "finally", "delay", "future"})
    public void bodyFormsUseTwoColumns(String head) {
        reindent("(" + head + "\nbody)\n", "(" + head + "\n  body)\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "def value", "defonce value", "defmulti dispatch", "when test", "when-not test",
            "when-first [x xs]", "while test", "if test", "if-not test", "let [x 1]", "loop [x 1]",
            "binding [v 1]", "for [x xs]", "doseq [x xs]", "dotimes [i 10]", "with-open [r reader]",
            "with-local-vars [v 1]", "with-redefs [v 1]", "locking monitor", "when-let [x result]",
            "if-let [x result]", "when-some [x result]", "if-some [x result]", "doto object",
            "as-> object value", "cond-> object", "cond->> object", "deftest sample", "testing \"context\"",
            "case value", "condp = value", "defwidget value", "with-widget value"
    })
    public void completedLeadingArgumentsLeaveTheBodyAtTwoColumns(String header) {
        reindent("(" + header + "\nbody)\n", "(" + header + "\n  body)\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"withdraw", "with"})
    public void ordinaryWithSpellingsAlignUnderTheFirstArgument(String head) {
        reindent("(" + head + " first\nsecond)\n",
                "(" + head + " first\n" + " ".repeat(head.length() + 2) + "second)\n");
    }

    @Test
    public void taggedPayloadsDoNotQuoteNestedFunctionBodies() {
        reindent("#js {:f (fn [x]\nbody)}\n", "#js {:f (fn [x]\n          body)}\n");
    }

    static Stream<Arguments> headers() {
        return Stream.of(
                Arguments.of("(when\ntest\nbody)\n", "(when\n    test\n  body)\n"),
                Arguments.of("(let\n[x 1]\nbody)\n", "(let\n    [x 1]\n  body)\n"),
                Arguments.of("(catch\nException\nerror\nbody)\n", "(catch\n    Exception\n    error\n  body)\n"),
                Arguments.of("(as->\nobject\nvalue\nbody)\n", "(as->\n    object\n    value\n  body)\n"),
                Arguments.of("(defn\nf\n[x]\nbody)\n", "(defn\n    f\n  [x]\n  body)\n"),
                Arguments.of("(defn- f [x]\nbody)\n", "(defn- f [x]\n  body)\n"),
                Arguments.of("(defmacro f [x]\nbody)\n", "(defmacro f [x]\n  body)\n"),
                Arguments.of("(fn\nname\n[x]\nbody)\n", "(fn\n    name\n  [x]\n  body)\n"),
                Arguments.of("(fn\n[x]\nbody)\n", "(fn\n  [x]\n  body)\n"),
                Arguments.of("(defmethod\nf\n[:dispatch]\n[x]\nbody)\n", "(defmethod\n    f\n    [:dispatch]\n  [x]\n  body)\n"),
                Arguments.of("(defn f\n\"doc\"\n{:private true}\n[x]\nbody)\n", "(defn f\n  \"doc\"\n  {:private true}\n  [x]\n  body)\n"),
                Arguments.of("(defn f\n([x]\nx)\n([x y]\ny))\n", "(defn f\n  ([x]\n    x)\n  ([x y]\n    y))\n"),
                Arguments.of("(ns demo\n(:require [example :as ex]))\n", "(ns demo\n  (:require [example :as ex]))\n"));
    }

    @ParameterizedTest
    @MethodSource("headers")
    public void functionAndLeadingHeaderShapesHaveExplicitColumns(String source, String expected) {
        reindent(source, expected);
    }

    @ParameterizedTest
    @CsvSource({"->, 4", "->>, 5", "some->, 8", "some->>, 9"})
    public void threadStepsAlignUnderTheirFirstArgument(String head, int column) {
        reindent("(" + head + " value\nstep\nnext)\n",
                "(" + head + " value\n" + " ".repeat(column) + "step\n" + " ".repeat(column) + "next)\n");
    }

    static Stream<Arguments> structuralForms() {
        return Stream.of(
                Arguments.of("(let [x 1\ny 2]\n(f x y))\n", "(let [x 1\n      y 2]\n  (f x y))\n"),
                Arguments.of("(letfn [(f [x]\n(inc x))\n(g [x]\n(f x))]\n(g 1))\n", "(letfn [(f [x]\n          (inc x))\n        (g [x]\n          (f x))]\n  (g 1))\n"),
                Arguments.of("(letfn [(f\n([x]\nx)\n([x y]\ny))]\n(f 1))\n", "(letfn [(f\n          ([x]\n            x)\n          ([x y]\n            y))]\n  (f 1))\n"),
                Arguments.of("{:a 1\n:b [2\n3]}\n", "{:a 1\n :b [2\n     3]}\n"),
                Arguments.of("(cond\n(ready?) :yes\n:else :no)\n", "(cond\n  (ready?) :yes\n  :else :no)\n"),
                Arguments.of("(try\n(work)\n(catch Exception e\n(recover e)))\n", "(try\n  (work)\n  (catch Exception e\n    (recover e)))\n"),
                Arguments.of("(defrecord Person [name]\nObject\n(ordinary [this]\nname))\n", "(defrecord Person [name]\n  Object\n  (ordinary [this]\n    name))\n"),
                Arguments.of("(deftype Person [name]\nObject\n(ordinary [this]\nname))\n", "(deftype Person [name]\n  Object\n  (ordinary [this]\n    name))\n"),
                Arguments.of("(reify Object\n(ordinary [this]\nvalue))\n", "(reify Object\n  (ordinary [this]\n    value))\n"),
                Arguments.of("(proxy [Object] []\n(ordinary [this]\nvalue))\n", "(proxy [Object] []\n  (ordinary [this]\n    value))\n"),
                Arguments.of("(extend-type Object\nProtocol\n(ordinary [this]\nvalue))\n", "(extend-type Object\n  Protocol\n  (ordinary [this]\n    value))\n"),
                Arguments.of("(extend-protocol Protocol\nObject\n(ordinary [this]\nvalue))\n", "(extend-protocol Protocol\n  Object\n  (ordinary [this]\n    value))\n"),
                Arguments.of("(defprotocol Protocol\n(ordinary [this]\n[this x]))\n", "(defprotocol Protocol\n  (ordinary [this]\n            [this x]))\n"),
                Arguments.of("#?(:clj (when test\nbody)\n:cljs (let [x 1]\nbody))\n", "#?(:clj (when test\n          body)\n   :cljs (let [x 1]\n           body))\n"));
    }

    @ParameterizedTest
    @MethodSource("structuralForms")
    public void collectionsBindingsMethodsAndConditionalsKeepTheirStructuralRoles(String source, String expected) {
        reindent(source, expected);
    }

    static Stream<Arguments> closers() {
        return Stream.of(
                Arguments.of("(defn f []\n)\n", "(defn f []\n  )\n"),
                Arguments.of("(foo bar\n)\n", "(foo bar\n     )\n"),
                Arguments.of("[x\n]\n", "[x\n ]\n"),
                Arguments.of("{:x 1\n}\n", "{:x 1\n }\n"),
                Arguments.of("#{:x\n}\n", "#{:x\n  }\n"),
                Arguments.of("(foo bar\n\n  )\n", "(foo bar\n\n)\n"),
                Arguments.of("(\n\n  )\n", "(\n\n)\n"),
                Arguments.of("[\n\n  ]\n", "[\n\n]\n"),
                Arguments.of("{\n\n  }\n", "{\n\n}\n"),
                Arguments.of("#{\n\n  }\n", "#{\n\n }\n"),
                Arguments.of("(do\n[x\n])\n", "(do\n  [x\n   ])\n"),
                Arguments.of("(do\n[\n\n])\n", "(do\n  [\n\n  ])\n"));
    }

    @ParameterizedTest
    @MethodSource("closers")
    public void closingLineUsesContinuationOrOpenerAccordingToPhysicalInterior(String source, String expected) {
        EditorHarness h = on(source);
        try {
            MotionCommands.selectAll(h.editor());
            IndentCommands.indentRegion(h.editor());
            h.assertText(expected);
            h.editor().setMark(null);
            int closerLine = (int) source.chars().filter(c -> c == '\n').count() - 1;
            h.cursor(closerLine, 0).keys("<Tab>");
            h.assertText(expected);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void enterBeforeDefnCloserStartsAtBodyAndUndoRestoresTheSource() {
        String header = "(defn f []";
        EditorHarness h = on(header + ")\n");
        try {
            h.cursor(0, header.length()).keys("<Enter>");
            h.assertText(header + "\n  )\n");
            assertEquals(1, h.lineNumber());
            assertEquals(2, h.offset());
            assertEquals(header + "\n  )", h.buffer().getText());
            assertEquals(h.buffer().getText(), ((ClojureFormatter) h.buffer().getFormatter()).index().index().source().text());
            h.keys("<C-z>");
            h.assertText(header + ")\n");
        }
        finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"", "#\""})
    public void enterInsideLiteralDoesNotRewriteItsRemainingContent(String delimiter) {
        String begin = "(def value " + delimiter + "left";
        EditorHarness h = on(begin + "  right\")\n");
        try {
            h.cursor(0, begin.length()).keys("<Enter>");
            h.assertText(begin + "\n  right\")\n");
            assertEquals(0, h.offset());
            h.keys("<C-z>");
            h.assertText(begin + "  right\")\n");
        }
        finally {
            h.close();
        }
    }

    @Test
    public void tabAndRegionPreserveEveryByteOfMultilineLiteralIndentation() {
        String source = "(do\n(def text \"first\n \t  \nlast\")\n(def pattern #\"first\n\t    \nlast\")\n(work))\n";
        EditorHarness h = on(source);
        try {
            h.buffer().setProperty(Property.INDENT_LINE_FIX_WHITESPACE, true);
            h.cursor(2, 0).keys("<Tab>");
            h.cursor(5, 0).keys("<Tab>");
            h.assertText(source);
            MotionCommands.selectAll(h.editor());
            IndentCommands.indentRegion(h.editor());
            h.assertText("(do\n  (def text \"first\n \t  \nlast\")\n  (def pattern #\"first\n\t    \nlast\")\n  (work))\n");
        }
        finally {
            h.close();
        }
    }

    @Test
    public void malformedChildDoesNotStealFollowingTopLevelIndentation() {
        reindent("(do\n[x)\n)\n(next)\n", "(do\n  [x)\n)\n(next)\n");
    }
}
