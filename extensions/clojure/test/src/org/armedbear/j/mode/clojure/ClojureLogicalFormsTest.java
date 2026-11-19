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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

public class ClojureLogicalFormsTest {
    private static List<String> texts(ClojureForms forms, ClojureForm form) {
        return forms.values(form).stream().map(ClojureForms.Value::text).toList();
    }

    @Test
    public void metadataDescriptorsAndTransparentDiscardsAreNotArguments() {
        ClojureIndex index = ClojureReader.parse("(defn ^{:doc \"x\"} #_ignored named #_junk [x] x)");
        ClojureForms forms = index.logicalForms();
        List<ClojureForms.Value> args = forms.values(index.root().children().get(0));
        assertEquals(List.of("defn", "named", "[x]", "x"),
                args.stream().map(value -> value.symbol() == null ? value.text() : value.symbol()).toList());
        assertTrue(args.get(1).hasPrefix(ClojureTokenRole.METADATA));
        assertEquals("named", args.get(1).symbol());
    }

    @Test
    public void discardedCodeStillHasItsOwnLogicalArguments() {
        ClojureIndex index = ClojureReader.parse("#_(defn hidden [x] x) visible");
        ClojureForms forms = index.logicalForms();
        assertEquals(List.of("visible"), texts(forms, index.root()));
        assertEquals(List.of("defn", "hidden", "[x]", "x"),
                texts(forms, index.root().children().get(0)));
    }

    @Test
    public void transparentNestedDiscardConsumesTheNextSurvivingOperand() {
        ClojureIndex index = ClojureReader.parse("foo #_ #_skip kept final");
        assertEquals(List.of("foo", "final"), texts(index.logicalForms(), index.root()));
    }

    @Test
    public void mismatchedChildStaysInsideItsClosedParent() {
        ClojureIndex index = ClojureReader.parse("(broken [a)) (defn good [] 1)");
        ClojureForms forms = index.logicalForms();
        ClojureForm broken = index.root().children().get(0);
        ClojureForm vector = broken.children().get(0);
        assertEquals(List.of("a"), texts(forms, vector));
        assertEquals(List.of("broken", "[a)"), texts(forms, broken));
        assertEquals(List.of("(broken [a))", "(defn good [] 1)"), texts(forms, index.root()));
    }

    @Test
    public void deepMetadataHasOneUnderlyingNameWithoutRecursiveUnwrapping() {
        ClojureIndex index = ClojureReader.parse("^:private ".repeat(12000) + "target");
        ClojureForms.Value value = index.logicalForms().cursor(index.root()).next();
        assertEquals("target", value.symbol());
        assertEquals(0, value.start());
        assertTrue(value.hasPrefix(ClojureTokenRole.METADATA));
    }
}
