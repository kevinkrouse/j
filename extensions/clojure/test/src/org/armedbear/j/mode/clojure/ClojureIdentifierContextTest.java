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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.stream.Stream;
import org.armedbear.j.ClipboardCommands;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Expression;
import org.armedbear.j.FollowLink;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureIdentifierContextTest {
    @ParameterizedTest
    @ValueSource(strings = {"\"", "#\""})
    public void expressionLookupRefreshesEditedMultilineContextBeforeIdle(String delimiter) {
        ClojureMode mode = ClojureMode.create(90014);
        EditorHarness h = EditorHarness.create("ordinary\ncontinuation").mode(mode);
        try {
            h.buffer().refreshParse();
            h.buffer().setText(delimiter + "open\ncontinuation");
            h.cursor(1, 2);
            assertNull(mode.getExpressionAtDot(h.editor(), true));

            h.cursor(0, h.buffer().getFirstLine().length());
            ClipboardCommands.paste(h.editor(), "\"");
            h.cursor(1, 2);
            Expression expression = mode.getExpressionAtDot(h.editor(), true);
            assertNotNull(expression);
            assertEquals("continuation", expression.getName());
        }
        finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"", "#\""})
    public void definitionLinksRefreshEditedMultilineContextBeforeIdle(String delimiter) {
        ClojureMode mode = ClojureMode.create(90014);
        EditorHarness h = EditorHarness.create("(def continuation 1)\nordinary\ncontinuation").mode(mode);
        try {
            h.buffer().refreshParse();
            h.buffer().setText("(def continuation 1)\n" + delimiter + "open\ncontinuation");
            h.cursor(2, 2);
            assertNull(FollowLink.definitionAt(h.editor(), h.editor().getDot()));

            h.cursor(1, h.buffer().getFirstLine().next().length());
            ClipboardCommands.paste(h.editor(), "\"");
            h.cursor(2, 2);
            assertNotNull(FollowLink.definitionAt(h.editor(), h.editor().getDot()));
        }
        finally {
            h.close();
        }
    }

    static Stream<Arguments> nearbyExpressions() {
        return Stream.of(
                Arguments.of(":config/key next", 3, ":config/key"),
                Arguments.of("left right", 4, "left"),
                Arguments.of("left right", 10, "right"),
                Arguments.of("(   right)", 0, "right"),
                Arguments.of("left \"literal\" right", 9, "left"),
                Arguments.of("\"literal\" right", 3, "right"),
                Arguments.of("\"literal\" ; comment", 4, null));
    }

    @ParameterizedTest
    @MethodSource("nearbyExpressions")
    public void expressionLookupKeepsCaretThenLeftThenRightPrecedence(String text, int offset, String expected) {
        ClojureMode mode = ClojureMode.create(90014);
        EditorHarness h = EditorHarness.create(text).mode(mode);
        try {
            h.cursor(0, offset);
            Expression expression = mode.getExpressionAtDot(h.editor(), false);
            if (expected == null)
                assertNull(expression);
            else {
                assertNotNull(expression);
                assertEquals(expected, expression.getName());
            }
        }
        finally {
            h.close();
        }
    }
}
