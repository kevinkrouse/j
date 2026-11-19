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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.armedbear.j.Buffer;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.IndentCommands;
import org.armedbear.j.Line;
import org.armedbear.j.Mode;
import org.armedbear.j.MotionCommands;
import org.armedbear.j.Property;
import org.junit.jupiter.api.Test;

public class ClojureIndentationCostTest {
    private static EditorHarness on(String text) {
        EditorHarness h = EditorHarness.create(text).mode(ClojureMode.create(90005));
        h.buffer().setProperty(Property.USE_TABS, false);
        return h;
    }

    private static void indentAll(EditorHarness h) {
        MotionCommands.selectAll(h.editor());
        IndentCommands.indentRegion(h.editor());
    }

    @Test
    public void fiveThousandChangedLinesDoNotRebuildTheIndexPerLine() {
        String original = "(do\n" + "(f x)\n".repeat(5000) + ")\n";
        EditorHarness h = on(original);
        try {
            ClojureFormatter formatter = (ClojureFormatter) h.buffer().getFormatter();
            indentAll(h);
            h.assertText("(do\n" + "  (f x)\n".repeat(5000) + ")\n");
            ClojureIndentation.Cost cost = formatter.lastIndentationCost();
            assertFalse(cost.aborted());
            assertEquals(5000, cost.changedLines());
            ClojureIndexProvider provider = formatter.existingIndexProvider();
            assertTrue(provider.charactersRead() <= 2L * original.length(), "repeated reader construction");
            ClojureIndex current = formatter.index().index();
            assertTrue(cost.tokenVisits() <= 4L * current.tokens().size(), "repeated token traversal");
            assertTrue(cost.characterVisits() <= 12L * original.length(), "repeated source traversal");
            assertEquals(h.buffer().getText(), current.source().text());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void changedIndentationRecomputesTabDependentArgumentColumns() {
        EditorHarness h = on("  (do\n\t(foo\tbar\nz)\n)\n");
        try {
            h.buffer().setProperty(Property.TAB_WIDTH, 4);
            indentAll(h);
            h.assertText("(do\n  (foo\tbar\n        z)\n)\n");
            assertFalse(((ClojureFormatter) h.buffer().getFormatter()).lastIndentationCost().aborted());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void privateWhitespaceAnchorsDoNotMutatePublishedReaderSpans() {
        EditorHarness h = on("(do\n(defn f []\n1))\n");
        try {
            ClojureFormatter formatter = (ClojureFormatter) h.buffer().getFormatter();
            ClojureIndexProvider.Snapshot before = formatter.index();
            int oldDefinition = before.index().root().children().get(0).children().get(0).open().start();
            String source = before.index().source().text();
            indentAll(h);
            h.assertText("(do\n  (defn f []\n    1))\n");
            assertFalse(before.isCurrent());
            assertEquals(source, before.index().source().text());
            assertEquals(oldDefinition, before.index().root().children().get(0).children().get(0).open().start());
            ClojureIndex after = formatter.index().index();
            assertEquals(oldDefinition + 2, after.root().children().get(0).children().get(0).open().start());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void nonIndentationEditAbortsThePrivateModelAndNextReadRebuilds() {
        EditorHarness h = on("(do\n(f x)\n(g y))\n");
        try {
            Buffer buffer = h.buffer();
            Line changed = buffer.getFirstLine().next();
            Line later = changed.next();
            buffer.withWriteLock(() -> {
                try (Mode.IndentationScope scope = buffer.getMode().prepareIndentation(buffer)) {
                    assertEquals(2, scope.getCorrectIndentation(changed, buffer));
                    changed.setText("(new-head x)");
                    buffer.modified();
                    scope.indented(changed);
                    assertTrue(scope.preserve(later));
                    assertEquals(0, scope.getCorrectIndentation(later, buffer));
                }
            });
            ClojureFormatter formatter = (ClojureFormatter) buffer.getFormatter();
            assertTrue(formatter.lastIndentationCost().aborted());
            assertEquals("new-head", formatter.index().index().tokens().stream()
                    .filter(t -> t.role() == ClojureTokenRole.SYMBOL && t.text().equals("new-head"))
                    .findFirst().orElseThrow().text());
        }
        finally {
            h.close();
        }
    }
}
