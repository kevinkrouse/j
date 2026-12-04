/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.armedbear.j.Constants.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureModes;
import org.armedbear.j.mode.clojure.EdnMode;
import org.junit.jupiter.api.Test;

public class EdnModeTest {
    @Test
    void ednHasIndependentFileNameAndFenceClaimsWithAnAbsentExtensionFallback() {
        ModeList modes = ModeList.newWithBuiltins();
        assertNull(modes.getModeFromModeName("edn"));
        assertEquals(-1, modes.getModeIdForFenceName("edn"));
        for (String file : List.of("deps.edn", "bb.edn", "shadow-cljs.edn", "ordinary.edn"))
            assertEquals(-1, modes.getModeIdForFileName(file));
        assertEquals(LISP_MODE, modes.getModeIdForFenceName("clj"));

        modes.register(new ClojureModes());
        Mode edn = modes.getModeFromModeName("edn");
        assertInstanceOf(EdnMode.class, edn);
        assertSame(edn, modes.getModeFromModeName("EDN"));
        for (String file : List.of("deps.edn", "bb.edn", "shadow-cljs.edn", "ordinary.edn", "DATA.EDN"))
            assertSame(edn, modes.getModeForFileName(file), file);
        assertEquals(edn.getId(), modes.getModeIdForFenceName("edn"));
        Mode clojure = modes.getModeFromModeName("clojure");
        assertInstanceOf(ClojureMode.class, clojure);
        for (String suffix : List.of("clj", "cljs", "cljc")) {
            assertSame(clojure, modes.getModeForFileName("source." + suffix));
            assertEquals(clojure.getId(), modes.getModeIdForFenceName(suffix));
        }
        assertNotEquals(edn.getId(), modes.getModeIdForFileName("data.ednx"));
        assertEquals(LISP_MODE, modes.getModeIdForFenceName("common-lisp"));
        assertEquals(JAVA_MODE, modes.getModeIdForFenceName("java"));
        assertEquals(PYTHON_MODE, modes.getModeIdForFenceName("py"));
        assertEquals(MARKDOWN_MODE, modes.getModeIdForFileName("readme.md"));
    }

    @Test
    void codeLookingDataDoesNotBecomeSourceAnalysisOrCompletionInput() {
        EditorHarness h = EditorHarness.create("(ns app)\n(defn data [x] x)").mode(EdnMode.create(90061)).cursor(1, 7);
        try {
            Mode mode = h.editor().getMode();
            assertFalse(h.buffer().isTaggable());
            assertNull(mode.getTagger(h.buffer()));
            assertNull(mode.getSidebarComponent(h.editor()));
            assertNull(mode.getExpressionAtDot(h.editor(), true));
            assertNull(mode.getExpressionAtDot(h.editor(), false));
            assertFalse(mode.supportsCompletions());
            assertNull(mode.getCompletionRequest(h.editor()));
            assertEquals("data", mode.getIdentifier(h.editor().getDot().getLine(), 7));
            assertEquals("()[]{}\"\"", mode.getPairs());
            assertFalse(h.buffer().getBooleanProperty(Property.ELECTRIC_PAIRS_OPEN_LINE));
        }
        finally { h.close(); }
    }
}
