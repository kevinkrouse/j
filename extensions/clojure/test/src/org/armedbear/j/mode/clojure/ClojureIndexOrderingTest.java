/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

public class ClojureIndexOrderingTest {
    @Test
    public void queriesAgreeWithIndependentSpanOracle() {
        for (String source : new String[] {
                "", "(a) [b] {:c 1} #{d}", "(a (b [c]) d) (e)",
                "^{:tag [T]} (f) ^{:a {:b 1}} [x]",
                "(a #_(b [c]) ^{:tag T} [d])",
                "(a [b {c", "(a [b) (later)", "#_^{:a 1} (x) (y)"}) {
            ClojureIndex index = ClojureReader.parse(source);
            for (int offset = 0; offset <= source.length(); ++offset) {
                ClojureForm at = null;
                ClojureForm before = null;
                ClojureForm after = null;
                for (ClojureForm form : index.forms()) {
                    if (form == index.root())
                        continue;
                    if (form.containsOffset(offset)
                            && (at == null || form.start() > at.start()
                                || form.start() == at.start() && form.end() >= at.end()))
                        at = form;
                    if (!motionTarget(form))
                        continue;
                    if (form.end() <= offset
                            && (before == null || form.end() > before.end()
                                || form.end() == before.end() && form.start() < before.start()))
                        before = form;
                    if (form.start() >= offset
                            && (after == null || form.start() < after.start()
                                || form.start() == after.start() && form.end() < after.end()))
                        after = form;
                }
                String where = source + " at " + offset;
                assertSame(at, index.formAt(offset), where);
                assertSame(before, index.formBefore(offset), where);
                assertSame(after, index.formAfter(offset), where);
            }
        }
    }

    private static boolean motionTarget(ClojureForm form) {
        for (ClojureForm current = form; current != null; current = current.parent())
            if (current.isDiscarded() || current.isMetadataDescriptor())
                return false;
        return true;
    }

    @Test
    public void closedAndUnclosedNestedFormsKeepBackwardTieOrder() {
        int depth = 4000;
        ClojureIndex closed = ClojureReader.parse("(".repeat(depth) + "x" + ")".repeat(depth));
        ClojureIndex open = ClojureReader.parse("(".repeat(depth) + "x");
        assertEquals(0, closed.formBefore(closed.length()).start());
        assertEquals(0, open.formBefore(open.length()).start());
        assertEquals(depth - 1, closed.formAt(depth).start());
        assertEquals(depth - 1, open.formAt(depth).start());
    }

    @Test
    public void repeatedShortCloseRunsHaveLinearConstructionWork() {
        ClojureIndex smaller = ClojureReader.parse("(())".repeat(2000));
        ClojureIndex larger = ClojureReader.parse("(())".repeat(4000));
        assertTrue(larger.operationCount() <= smaller.operationCount() * 5 / 2,
                () -> smaller.operationCount() + " -> " + larger.operationCount());
        assertEquals(2000, smaller.topLevelForms().size());
        assertEquals(4000, larger.topLevelForms().size());
        assertEquals(15996, larger.formBefore(larger.length()).start());
    }
}
