/*
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import javax.swing.SwingUtilities;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureTagNavigationTest {
    @ParameterizedTest
    @ValueSource(strings = {"integrant.core/init-key", "integrant.core/init-key java.lang.String"})
    public void pickerFindsQualifiedMultifnOrExactDispatchLabel(String query) throws Exception {
        EditorHarness h = EditorHarness.create(
                "^:private (defmethod integrant.core/init-key java.lang.String [x] x)\n\n(start-here)\n")
                .mode(ClojureMode.create(90016));
        try {
            h.cursor(2, 1);
            SwingUtilities.invokeAndWait(() -> {
                FindTagTextFieldHandler handler = new FindTagTextFieldHandler(
                        h.editor(), new HistoryTextField(h.editor(), 20));
                handler.findTag(query);
            });
            assertSame(h.buffer().getFirstLine(), h.editor().getDotLine());
            assertEquals(10, h.editor().getDot().getOffset());
        }
        finally {
            h.close();
        }
    }
}
