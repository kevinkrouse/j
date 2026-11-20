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
import org.armedbear.j.Line;
import org.junit.jupiter.api.Test;

public class ClojureIndentationResolutionTest {
    private static int configured(String source, int row, String configuration) {
        ClojureMode mode = ClojureMode.create(90006);
        EditorHarness harness = EditorHarness.create(source).mode(mode);
        try {
            int[] result = new int[1];
            harness.buffer().withWriteLock(() -> {
                Line line = harness.buffer().getFirstLine();
                for (int i = 0; i < row; ++i)
                    line = line.next();
                try (ClojureIndentation scope = new ClojureIndentation(mode, harness.buffer(),
                        ClojureIndentSpec.parse(configuration), false)) {
                    result[0] = scope.getCorrectIndentation(line, harness.buffer());
                }
            });
            return result[0];
        }
        finally {
            harness.close();
        }
    }

    @Test
    void explicitReferConfigurationCanStyleARenamedSourceSpelling() {
        String source = "(ns app (:require [lib :refer [original] :rename {original renamed}]))\n"
                + "(renamed x\nbody)";
        assertEquals(2, configured(source, 2,
                "{:refer-map {renamed lib} :extra-indents {lib/renamed [[:inner 0]]}}"));
    }

    @Test
    void aliasesDoNotAlsoMatchTheirLiteralQualifiedSpelling() {
        String source = "(ns app (:require [lib :as tx]))\n(tx/ordinary x\nbody)";
        String config = "{:indents {tx/ordinary [[:inner 0]]}}";
        assertEquals(13, configured(source, 2, config));
    }

    @Test
    void qualifiedRuleDoesNotInventReferAllOwnership() {
        String source = "(ns app (:require [lib :refer :all]))\n(ordinary x\nbody)";
        assertEquals(10, configured(source, 2, "{:indents {lib/ordinary [[:inner 0]]}}"));
    }
}
