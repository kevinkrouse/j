/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */

package org.armedbear.j.mode.clojure;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Exact source spans for the evaluation commands: pure selection over an
 * immutable index, never evaluation and never source mutation.
 *
 * <p>{@link #defn} selects the outermost complete top-level form containing
 * the caret, start boundary included; a caret immediately after a closing
 * delimiter belongs to the preceding form unless a new form starts at that
 * same offset. Core {@code comment} forms introduce a virtual top level: the
 * selection descends to the complete direct child containing the caret,
 * recursively for nested comment forms.
 *
 * <p>{@link #lastExpression} selects the complete reader form immediately
 * before the caret, skipping only whitespace and comments, including its
 * reader prefixes. {@link #currentForm} selects the innermost collection
 * containing the caret.
 *
 * <p>A selection that is itself discarded data (a {@code #_} wrapper, its
 * operand, or anything inside one) is refused; a discard nested inside a
 * live selected form stays in the returned span for the server's reader to
 * drop. Both commands throw {@link IllegalArgumentException} with a useful
 * reason instead of selecting an earlier or larger form.
 */
public final class ClojureSourceSelection {
    /** Half-open UTF-16 span {@code [start, end)} of source to send verbatim. */
    public record Selection(int start, int end) {
    }

    private static final String CORE_COMMENT = "clojure.core/comment";
    private static final String DIALECT = "clj";
    /** A spelling no ns can refer; reveals the current-namespace fallback in {@code canonical}. */
    private static final String NS_FALLBACK_PROBE = "j-clj-source-selection-probe";

    private ClojureSourceSelection() {
    }

    /**
     * The outermost top-level form containing {@code caret}, or the direct
     * child (recursively) of a recognized core {@code comment} form whose
     * virtual top level contains it.
     *
     * @throws IllegalArgumentException when no form contains the caret, the
     *         selected form is incomplete, or the selected form is discarded
     */
    public static Selection defn(ClojureIndex index, int caret) {
        checkOffset(index, caret);
        ClojureForms forms = index.logicalForms();
        ClojureNamespaceEnvironment environment = ClojureNamespaceEnvironment.from(forms, DIALECT);
        List<ClojureForms.Value> level = rawValues(forms, index.root());
        while (true) {
            ClojureForms.Value value = containing(level, caret);
            if (value == null)
                throw new IllegalArgumentException("no form at caret " + caret);
            if (isDiscarded(value))
                throw new IllegalArgumentException("form at caret " + caret + " is discarded");
            // The completeness check precedes the comment descent: an unclosed
            // (comment swallows every later top-level form as a child, and an
            // incomplete outermost form is never sent, however complete the
            // child under the caret looks.
            if (!value.complete())
                throw new IllegalArgumentException("form at caret " + caret + " is not complete");
            if (isCoreComment(forms, environment, value)) {
                level = commentChildren(forms, value.form());
                continue;
            }
            return new Selection(value.start(), value.end());
        }
    }

    /**
     * The complete reader form immediately before {@code caret}, skipping
     * only whitespace and comments, including its reader prefixes.
     *
     * @throws IllegalArgumentException when no complete form precedes the
     *         caret, the immediate candidate is incomplete, or it is discarded
     */
    public static Selection lastExpression(ClojureIndex index, int caret) {
        checkOffset(index, caret);
        ClojureForms forms = index.logicalForms();
        List<ClojureForms.Value> level = rawValues(forms, containerBefore(index, caret));
        ClojureForms.Value containing = null;
        ClojureForms.Value before = null;
        for (ClojureForms.Value value : level) {
            if (value.start() < caret && caret < value.end()) {
                containing = value;
                break;
            }
            if (value.end() <= caret)
                before = value;
        }
        if (containing != null) {
            if (isDiscarded(containing))
                throw new IllegalArgumentException("form before caret " + caret + " is discarded");
            if (!containing.complete())
                throw new IllegalArgumentException("form before caret " + caret + " is not complete");
            throw new IllegalArgumentException("caret " + caret + " is inside a form; no complete form ends before it");
        }
        if (before == null)
            throw new IllegalArgumentException("no form before caret " + caret);
        if (isDiscarded(before))
            throw new IllegalArgumentException("form before caret " + caret + " is discarded");
        if (!before.complete())
            throw new IllegalArgumentException("form before caret " + caret + " is not complete");
        return new Selection(before.start(), before.end());
    }

    /** The var named by the top-level deftest at the caret, on the JVM branch of .cljc source. */
    public static Selection testVar(ClojureIndex index, int caret) {
        checkOffset(index, caret);
        ClojureForms forms = index.logicalForms();
        var roots = new ClojureNamespaceEnvironment.Expanded(forms, index.root(), DIALECT);
        ClojureForms.Value selected = null;
        for (ClojureForms.Value root; (root = roots.next()) != null && root.start() <= caret;)
            if (caret < root.end())
                selected = root;
        if (selected != null && selected.complete() && selected.hasOnlyMetadataPrefixes()
                && selected.collection('(') && !selected.form().isAnonymousFunction()) {
            var header = new ClojureNamespaceEnvironment.Expanded(forms, selected.form(), DIALECT);
            String head = ClojureNamespaceEnvironment.symbol(header.next());
            ClojureForms.Value name = header.next();
            var ns = ClojureNamespaceEnvironment.from(forms, ClojureSourceNamespace.governingForm(forms, caret), DIALECT);
            String var = ClojureNamespaceEnvironment.symbol(name);
            if (ns.testMacro(head) && var != null) {
                int slash = var.equals("/") ? -1 : var.indexOf('/');
                if (slash < 0 || ns.ownsVar(var.substring(0, slash)))
                    return new Selection(name.token().start() + slash + 1, name.token().end());
            }
        }
        throw new IllegalArgumentException("Place the caret in a top-level deftest to run the current test");
    }

    /**
     * The innermost complete collection form containing {@code caret}, with
     * its reader prefixes, as Conjure's current form: a caret on an opening
     * delimiter or prefix belongs to that form, as vim's cursor on it does,
     * and one just past a closer does not. An atom under the caret selects
     * its enclosing form.
     *
     * @throws IllegalArgumentException when no collection contains the
     *         caret, or the innermost one is incomplete or discarded
     */
    public static Selection currentForm(ClojureIndex index, int caret) {
        checkOffset(index, caret);
        ClojureForms forms = index.logicalForms();
        ClojureForms.Value innermost = null;
        ClojureForms.Cursor cursor = forms.cursor(index.root());
        for (;;) {
            ClojureForms.Value value;
            do {
                value = cursor.nextRaw();
            } while (value != null && value.end() <= caret);
            if (value == null || caret < value.start())
                break;
            if (isDiscarded(value))
                throw new IllegalArgumentException("form at caret " + caret + " is discarded");
            if (value.form() == null || value.form().open() == null)
                break;
            innermost = value;
            cursor.reset(value.form());
        }
        if (innermost == null)
            throw new IllegalArgumentException("no form contains caret " + caret);
        if (!innermost.complete())
            throw new IllegalArgumentException("form at caret " + caret + " is not complete");
        return new Selection(innermost.start(), innermost.end());
    }

    private static void checkOffset(ClojureIndex index, int caret) {
        if (index == null)
            throw new IllegalArgumentException("index is null");
        if (caret < 0 || caret > index.length())
            throw new IllegalArgumentException("caret " + caret + " is outside source [0," + index.length() + "]");
    }

    /** Every value at this level, discarded data included; the gate rejects those later. */
    private static List<ClojureForms.Value> rawValues(ClojureForms forms, ClojureForm form) {
        List<ClojureForms.Value> result = new ArrayList<>();
        ClojureForms.Cursor cursor = forms.cursor(form);
        for (ClojureForms.Value value; (value = cursor.nextRaw()) != null;)
            result.add(value);
        return result;
    }

    /**
     * The value containing the caret, start boundary included; when the caret
     * sits on no value's interior, the value ending exactly at the caret,
     * which covers "after a closing delimiter belongs to the preceding form"
     * while a form starting at the caret wins through containment.
     */
    private static ClojureForms.Value containing(List<ClojureForms.Value> level, int caret) {
        ClojureForms.Value ending = null;
        for (ClojureForms.Value value : level) {
            if (value.start() <= caret && caret < value.end())
                return value;
            if (value.end() == caret)
                ending = value;
        }
        return ending;
    }

    private static boolean isDiscarded(ClojureForms.Value value) {
        if (value.hasPrefix(ClojureTokenRole.DISCARD))
            return true;
        ClojureForm form = value.form();
        if (form != null && form.isDiscarded())
            return true;
        ClojureToken token = value.token();
        return token != null && token.isDiscarded();
    }

    /** True when {@code value} is a list whose head resolves to {@code clojure.core/comment}. */
    private static boolean isCoreComment(ClojureForms forms, ClojureNamespaceEnvironment environment,
            ClojureForms.Value value) {
        ClojureForm form = value.form();
        if (form == null || form.delimiter() != '(' || form.isAnonymousFunction()
                || !value.hasOnlyMetadataPrefixes())
            return false;
        ClojureForms.Value head = forms.cursor(form).next();
        String symbol = head == null || !head.hasOnlyMetadataPrefixes() ? null : head.symbol();
        return symbol != null && isCoreCommentName(environment, symbol);
    }

    /**
     * Static resolution only: a fully qualified or alias-resolved
     * {@code clojure.core/comment} head, or an unqualified {@code comment}
     * that the environment does not resolve to another library. The probe
     * distinguishes the current-namespace fallback (core auto-refer) from an
     * explicit {@code :refer [comment]} shadow.
     */
    private static boolean isCoreCommentName(ClojureNamespaceEnvironment environment, String head) {
        if (CORE_COMMENT.equals(head))
            return true;
        if (head.indexOf('/') > 0)
            return CORE_COMMENT.equals(environment.canonical(head, Map.of(), Map.of()));
        String canonical = environment.canonical(head, Map.of(), Map.of());
        if (CORE_COMMENT.equals(canonical))
            return true;
        if (!"comment".equals(head))
            return false;
        if (!environment.coreCommentAvailable())
            return false;
        if (canonical == null)
            return true;
        String probe = environment.canonical(NS_FALLBACK_PROBE, Map.of(), Map.of());
        if (probe == null)
            return false;
        int slash = probe.indexOf('/');
        return slash > 0 && canonical.equals(probe.substring(0, slash) + "/comment");
    }

    /** The comment form's direct children as a virtual top level; the head itself is not a child. */
    private static List<ClojureForms.Value> commentChildren(ClojureForms forms, ClojureForm form) {
        List<ClojureForms.Value> result = new ArrayList<>();
        ClojureForms.Cursor cursor = forms.cursor(form);
        cursor.next(); // the comment head; discards before it are not children
        for (ClojureForms.Value value; (value = cursor.nextRaw()) != null;)
            result.add(value);
        return result;
    }

    /**
     * The innermost complete form strictly containing the caret, or the root:
     * an unclosed form never becomes the container, so its own incomplete
     * span is the candidate at the parent level.
     */
    private static ClojureForm containerBefore(ClojureIndex index, int caret) {
        if (caret == 0)
            return index.root();
        for (ClojureForm form = index.formAt(caret - 1); form != null; form = form.parent())
            if (form.open() != null && form.isComplete() && form.open().start() < caret && caret < form.end())
                return form;
        return index.root();
    }
}
