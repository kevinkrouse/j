/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import org.armedbear.j.mode.clojure.ClojureReader;
import org.junit.jupiter.api.Test;

class ClojureMacroexpansionTest {
    @Test
    void expandsTheInnerCallRatherThanTheSurroundingDefinition() {
        String source = "(defn f [x] (when x\n  (g x)))";
        var index = ClojureReader.parse(source);
        String call = "(when x\n  (g x))";
        assertEquals(call, ClojureMacroexpansion.formAtPoint(index, source.indexOf("when")));
        assertEquals(call, ClojureMacroexpansion.formAtPoint(index, source.length() - 1));
    }

    @Test
    void doesNotExpandDiscardedOrUnfinishedMacroCode() {
        String source = "(do #_(bad-macro) (incomplete";
        var index = ClojureReader.parse(source);
        assertThrows(IllegalArgumentException.class, () -> ClojureMacroexpansion.formAtPoint(index, source.indexOf("bad")));
        assertThrows(IllegalArgumentException.class, () -> ClojureMacroexpansion.formAtPoint(index, source.indexOf("incomplete")));
    }
}
