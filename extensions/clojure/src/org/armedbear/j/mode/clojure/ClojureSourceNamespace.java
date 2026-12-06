/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */

package org.armedbear.j.mode.clojure;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Reader-backed source namespace facts: pure extraction over an immutable
 * index, never evaluation and never source mutation.
 *
 * <p>Only top-level {@code ns} forms qualify, as in
 * {@link ClojureNamespaceEnvironment}: an {@code ns} nested inside another
 * form ({@code comment} included), a quoted or otherwise non-metadata
 * prefixed form, and discarded data never govern source.
 */
public final class ClojureSourceNamespace {
    /** A top-level ns declaration: its namespace name (null when the form names none) and its exact source text. */
    public record Declared(String name, String form, boolean complete) {
    }

    private ClojureSourceNamespace() {
    }

    /**
     * The ns form governing source starting at {@code offset}: the nearest
     * top-level ns form starting at or before offset, else the first one after it;
     * empty when the file has none.
     */
    public static Optional<Declared> find(ClojureIndex index, int offset) {
        ClojureForms forms = index.logicalForms();
        ClojureForm governing = governingForm(forms, offset);
        return governing == null ? Optional.empty() : Optional.of(declared(forms, governing));
    }

    static ClojureForm governingForm(ClojureForms forms, int offset) {
        // Source evaluation targets the JVM; select its branch of .cljc reader conditionals.
        var roots = new ClojureNamespaceEnvironment.Expanded(forms, forms.index().root(), "clj");
        ClojureForm governing = null;
        for (ClojureForm ns; (ns = roots.nextNamespace()) != null;) {
            if (ns.start() > offset) {
                if (governing == null)
                    governing = ns;
                break;
            }
            governing = ns;
        }
        return governing;
    }

    /** Every top-level ns declaration in source order, as a whole-file load would run them. */
    public static List<Declared> declarations(ClojureIndex index) {
        ClojureForms forms = index.logicalForms();
        var roots = new ClojureNamespaceEnvironment.Expanded(forms, index.root(), "clj");
        List<Declared> declared = new ArrayList<>();
        for (ClojureForm ns; (ns = roots.nextNamespace()) != null;)
            declared.add(declared(forms, ns));
        return declared;
    }

    private static Declared declared(ClojureForms forms, ClojureForm form) {
        var values = new ClojureNamespaceEnvironment.Expanded(forms, form, "clj");
        values.next(); // ns
        String name = ClojureNamespaceEnvironment.symbol(values.next());
        return new Declared(name, form.text(), form.isComplete());
    }
}
