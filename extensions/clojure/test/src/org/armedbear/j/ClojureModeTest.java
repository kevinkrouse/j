/*
 * ClojureModeTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j;

import static org.armedbear.j.Constants.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import org.armedbear.j.extension.ModeDescriptor;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureModes;
import org.junit.jupiter.api.Test;

public class ClojureModeTest {
    private static final class TestMode extends AbstractMode {
        TestMode(int id) {
            super(id, "ClojureModeTest Other");
        }
    }

    @Test
    public void registrationResolvesNamesFilesAndFences() {
        ModeList modes = ModeList.newWithBuiltins();
        assertEquals(LISP_MODE, modes.getModeIdForFenceName("clojure"));
        assertEquals(LISP_MODE, modes.getModeIdForFenceName("clj"));

        modes.register(new ClojureModes());
        Mode mode = modes.getModeFromModeName(ClojureMode.NAME);
        assertInstanceOf(ClojureMode.class, mode);
        int id = mode.getId();
        assertNotEquals(LISP_MODE, id);
        assertSame(mode, modes.getModeFromModeName("CLOJURE"));
        for (String alias : List.of("clj", "cljs", "cljc")) {
            assertSame(mode, modes.getModeFromModeName(alias), alias);
            assertSame(mode, modes.getModeFromModeName(alias.toUpperCase(Locale.ROOT)), alias);
            assertSame(mode, modes.getModeForFileName("sample." + alias), alias);
            assertSame(mode, modes.getModeForFileName("sample." + alias.toUpperCase(Locale.ROOT)), alias);
            assertEquals(id, modes.getModeIdForFenceName(alias), alias);
        }
        assertEquals(id, modes.getModeIdForFenceName("clojure"));
        assertNotEquals(id, modes.getModeIdForFileName("sample.cljx"));
        assertEquals(LISP_MODE, modes.getModeIdForFenceName("common-lisp"));
        assertNotSame(mode, modes.getModeFromModeName("edn"));
        assertNotEquals(id, modes.getModeIdForFileName("deps.edn"));
        assertNotEquals(id, modes.getModeIdForFenceName("edn"));
    }

    @Test
    public void separateRegistriesKeepTheirOwnInstancesAndIds() {
        ModeList first = ModeList.newWithBuiltins();
        first.register(new ClojureModes());
        ModeList second = ModeList.newWithBuiltins();
        second.register(() -> List.of(new ModeDescriptor(
                0,
                "ClojureModeTest Other",
                TestMode.class,
                TestMode::new,
                true,
                null,
                List.of(),
                List.of())));
        second.register(new ClojureModes());

        Mode a = first.getModeFromModeName(ClojureMode.NAME);
        Mode b = second.getModeFromModeName(ClojureMode.NAME);
        assertInstanceOf(ClojureMode.class, a);
        assertInstanceOf(ClojureMode.class, b);
        assertNotSame(a, b);
        assertNotEquals(a.getId(), b.getId());
        assertEquals(first.getModeIdFromModeName(ClojureMode.NAME), a.getId());
        assertEquals(second.getModeIdFromModeName(ClojureMode.NAME), b.getId());
        assertSame(a, first.getMode(a.getId()));
        assertSame(b, second.getMode(b.getId()));
    }


    @Test
    public void identifiersUseClojureSymbolCharacters() {
        ClojureMode mode = ClojureMode.create(1000);
        for (char c : "*+!-_?<>=$%&./:#'aZ09λ中".toCharArray()) {
            assertTrue(mode.isIdentifierStart(c), Character.toString(c));
            assertTrue(mode.isIdentifierPart(c), Character.toString(c));
        }
        for (char c : "()[]{}\\\" \t\n,;@^`~".toCharArray()) {
            assertFalse(mode.isIdentifierStart(c), Character.toString(c));
            assertFalse(mode.isIdentifierPart(c), Character.toString(c));
        }
    }

}
