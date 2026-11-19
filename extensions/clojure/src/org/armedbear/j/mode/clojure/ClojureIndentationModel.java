/*
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */
package org.armedbear.j.mode.clojure;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

final class ClojureIndentationModel {
    private static final ClojureIndentSpec.IndentRule BODY =
            new ClojureIndentSpec.IndentRule(ClojureIndentSpec.Kind.BODY, 0);
    private static final ClojureIndentSpec.IndentRule FUNCTION =
            new ClojureIndentSpec.IndentRule(ClojureIndentSpec.Kind.FUNCTION, 0);
    private static final ClojureIndentSpec.IndentRule ALIGN =
            new ClojureIndentSpec.IndentRule(ClojureIndentSpec.Kind.ALIGN, 0);
    private final ClojureForms forms;
    private final ClojureIndentSpec.IndentRule[] rules;
    private final int[] leading;
    private final int[] alignment;

    ClojureIndentationModel(ClojureIndex index, ClojureIndentSpec spec, String dialect) {
        forms = index.logicalForms();
        int count = index.forms().size();
        rules = new ClojureIndentSpec.IndentRule[count];
        leading = new int[count];
        alignment = new int[count];
        java.util.Arrays.fill(alignment, -1);
        new Builder(index, spec, ClojureNamespaceEnvironment.from(forms, dialect)).run();
    }

    int alignmentToken(ClojureForm form) {
        return alignment[form.formIndex()];
    }

    int continuation(ClojureForm form, int sourceOffset) {
        if (form.open() == null)
            return 0;
        int id = form.formIndex();
        return switch (rules[id].kind()) {
            case ALIGN -> -1;
            case BODY, TYPE, PROTOCOL, PROXY, EXTEND -> 2;
            case FUNCTION, LETFN, BLOCK -> {
                int count = leading[id];
                if (count == 0)
                    yield 2;
                List<ClojureForms.Value> values = forms.values(form);
                if (values.size() <= count)
                    yield 4;
                ClojureForms.Value last = values.get(count);
                yield sourceOffset < last.end() || sourceOffset == last.end() && !last.complete() ? 4 : 2;
            }
        };
    }

    private static boolean plain(ClojureForms.Value value) {
        return value.hasOnlyMetadataPrefixes();
    }

    private static String symbol(ClojureForms.Value value) {
        return value != null && plain(value) ? value.symbol() : null;
    }

    private static boolean conditional(ClojureForms.Value value) {
        return value.readerConditionalRole() != null;
    }

    private record Change(int offset, List<String> names, int delta) implements Comparable<Change> {
        @Override
        public int compareTo(Change other) {
            int order = Integer.compare(offset, other.offset);
            return order != 0 ? order : Integer.compare(delta, other.delta);
        }
    }

    private final class Builder {
        private static final byte LOCAL = 1, METHOD = 2, ARITY = 3, SIGNATURE = 4;
        private final ClojureIndex index;
        private final ClojureIndentSpec spec;
        private final ClojureNamespaceEnvironment environment;
        private final PriorityQueue<Change> changes = new PriorityQueue<>();
        private final Map<String, Integer> counts = new HashMap<>();
        private final Set<String> shadowed = counts.keySet();
        private final ArrayDeque<ClojureForms.Value> patterns = new ArrayDeque<>();
        private final LinkedHashSet<String> names = new LinkedHashSet<>();
        private final ArrayDeque<ClojureForms.Value> candidates = new ArrayDeque<>();
        private final byte[] special;
        private final boolean[] literal;
        private final int[] syntaxDepth;
        private final List<String>[] methodFields;

        @SuppressWarnings("unchecked")
        Builder(ClojureIndex index, ClojureIndentSpec spec, ClojureNamespaceEnvironment environment) {
            this.index = index;
            this.spec = spec;
            this.environment = environment;
            int count = index.forms().size();
            special = new byte[count];
            literal = new boolean[count];
            syntaxDepth = new int[count];
            methodFields = (List<String>[]) new List<?>[count];
        }

        void run() {
            for (ClojureForm form : index.forms()) {
                int id = form.formIndex();
                if (form.open() == null) {
                    rules[id] = BODY;
                    continue;
                }
                // Visibility starts after an initializer, not when its binding pattern is read.
                advanceBindings(form.open().start());
                int parent = form.parent().formIndex();
                // Ordinary collections still evaluate nested calls; only reader quoting propagates.
                literal[id] = literal[parent] || form.isMetadataDescriptor();
                syntaxDepth[id] = syntaxDepth[parent];
                for (ClojureToken prefix : form.prefixes()) {
                    switch (prefix.role()) {
                        case QUOTE, VAR_QUOTE -> literal[id] = true;
                        case SYNTAX_QUOTE -> ++syntaxDepth[id];
                        case UNQUOTE, UNQUOTE_SPLICING -> {
                            if (syntaxDepth[id] > 0)
                                --syntaxDepth[id];
                        }
                        default -> {}
                    }
                }
                boolean data = form.delimiter() != '(' || literal[id] || syntaxDepth[id] > 0
                        || conditional(forms.valueForForm(form));
                List<ClojureForms.Value> values = forms.values(form);
                String head = values.isEmpty() ? null : symbol(values.get(0));
                String canonical = data || head == null ? null : environment.canonical(head, shadowed);
                boolean allowBuiltin = head != null && !shadowed.contains(head) && !environment.blocksBuiltin(head);
                // Preserve lexical shadowing even when :refer :all hides canonical ownership.
                String languageHead = null;
                if (!data && special[id] == 0) {
                    if (canonical != null && canonical.startsWith("clojure.core/"))
                        languageHead = canonical.substring("clojure.core/".length());
                    else if (canonical == null && allowBuiltin && ClojureIndentSpec.coreBuiltinNames().contains(head))
                        languageHead = head;
                }
                ClojureIndentSpec.IndentRule rule;
                if (data)
                    rule = ALIGN;
                // A method named when is not a call to the macro of that name.
                else if (special[id] == LOCAL || special[id] == METHOD)
                    rule = FUNCTION;
                else if (special[id] == ARITY)
                    rule = BODY;
                else if (special[id] == SIGNATURE)
                    rule = ALIGN;
                else
                    rule = head == null ? ALIGN : spec.resolve(head, canonical, allowBuiltin);
                rules[id] = rule;
                leading[id] = rule.leading();
                if (rule.kind() == ClojureIndentSpec.Kind.FUNCTION
                        && "fn".equals(languageHead) && values.size() > 1 && symbol(values.get(1)) != null)
                    leading[id] = 1;
                int first = data ? 0 : 1;
                if (values.size() > first) {
                    ClojureToken token = index.tokenAt(values.get(first).start());
                    if (token != null)
                        alignment[id] = token.index();
                }
                if (data)
                    continue;
                if (special[id] == ARITY) {
                    if (!values.isEmpty() && values.get(0).collection('['))
                        parameters(values.get(0), form.end(), methodFields[id]);
                } else if (special[id] == LOCAL || special[id] == METHOD)
                    function(form, values, 0, false, methodFields[id]);
                else if (languageHead != null)
                    languageForm(form, values, languageHead);
            }
        }

        private void advanceBindings(int offset) {
            while (!changes.isEmpty() && changes.peek().offset() <= offset) {
                Change change = changes.remove();
                for (String name : change.names()) {
                    Integer old = counts.get(name);
                    int next = (old == null ? 0 : old) + change.delta();
                    if (next == 0)
                        counts.remove(name);
                    else
                        counts.put(name, next);
                }
            }
        }

        private void bind(List<String> bindings, int start, int end) {
            if (bindings.isEmpty() || start >= end)
                return;
            changes.add(new Change(start, bindings, 1));
            changes.add(new Change(end, bindings, -1));
        }

        private void languageForm(ClojureForm form, List<ClojureForms.Value> values, String head) {
            switch (head) {
                case "fn" -> {
                    boolean named = values.size() > 1 && symbol(values.get(1)) != null;
                    function(form, values, named ? 1 : 0, named, null);
                }
                case "defn", "defn-", "defmacro" -> function(form, values, 1, false, null);
                case "defmethod" -> function(form, values, 2, false, null);
                case "let", "loop", "with-open", "with-local-vars", "when-let", "when-some", "when-first" -> {
                    if (values.size() > 1)
                        bindings(values.get(1), form.end(), false);
                }
                case "if-let", "if-some" -> {
                    if (values.size() > 2)
                        bindings(values.get(1), values.get(2).end(), false);
                }
                case "for", "doseq" -> {
                    if (values.size() > 1)
                        bindings(values.get(1), form.end(), true);
                }
                case "dotimes" -> {
                    if (values.size() > 1 && values.get(1).collection('[')) {
                        List<ClojureForms.Value> entries = forms.values(values.get(1).form());
                        if (entries.size() >= 2)
                            bind(names(entries.get(0)), entries.get(1).end(), form.end());
                    }
                }
                case "catch" -> {
                    if (values.size() > 2 && symbol(values.get(2)) != null)
                        bind(List.of(symbol(values.get(2))), values.get(2).end(), form.end());
                }
                case "as->" -> {
                    if (values.size() > 2 && symbol(values.get(2)) != null)
                        bind(List.of(symbol(values.get(2))), values.get(2).end(), form.end());
                }
                case "letfn" -> {
                    if (values.size() > 1 && values.get(1).collection('[')) {
                        ClojureForms.Value vector = values.get(1);
                        List<String> localNames = methods(forms.values(vector.form()), 0, LOCAL, null);
                        bind(localNames, vector.form().open().end(), form.end());
                    }
                }
                case "defrecord", "deftype" -> {
                    List<String> fields = values.size() > 2 && values.get(2).collection('[')
                            ? names(values.get(2)) : List.of();
                    methods(values, 3, METHOD, fields);
                }
                case "reify" -> methods(values, 1, METHOD, null);
                case "proxy" -> methods(values, 3, METHOD, null);
                case "extend-type", "extend-protocol" -> methods(values, 2, METHOD, null);
                case "defprotocol" -> methods(values, 2, SIGNATURE, null);
                default -> {}
            }
        }

        private void function(ClojureForm form, List<ClojureForms.Value> values, int mandatory,
                boolean self, List<String> fields) {
            if (self)
                bind(List.of(symbol(values.get(1))), values.get(1).end(), form.end());
            int argument = mandatory + 1;
            while (argument < values.size()) {
                ClojureForms.Value value = values.get(argument);
                if (value.token() != null && value.token().role() == ClojureTokenRole.STRING
                        || value.collection('{') && !value.form().isSetLiteral())
                    ++argument;
                else
                    break;
            }
            if (argument >= values.size())
                return;
            ClojureForms.Value first = values.get(argument);
            if (plain(first) && first.collection('[')) {
                parameters(first, form.end(), fields);
                return;
            }
            for (; argument < values.size(); ++argument) {
                ClojureForms.Value value = values.get(argument);
                if (!plain(value) || !value.collection('('))
                    break;
                List<ClojureForms.Value> clause = forms.values(value.form());
                if (clause.isEmpty() || !plain(clause.get(0)) || !clause.get(0).collection('['))
                    break;
                special[value.form().formIndex()] = ARITY;
                methodFields[value.form().formIndex()] = fields;
            }
        }

        private void parameters(ClojureForms.Value vector, int end, List<String> fields) {
            bind(names(vector), vector.end(), end);
            if (fields != null)
                bind(fields, vector.end(), end);
        }

        private void bindings(ClojureForms.Value vector, int end, boolean comprehension) {
            if (!plain(vector) || !vector.collection('['))
                return;
            List<ClojureForms.Value> entries = forms.values(vector.form());
            for (int i = 0; i + 1 < entries.size(); i += 2) {
                ClojureForms.Value pattern = entries.get(i);
                ClojureForms.Value initializer = entries.get(i + 1);
                if (comprehension && pattern.keyword(":let"))
                    bindings(initializer, end, false);
                else if (!comprehension || !pattern.keyword(":when") && !pattern.keyword(":while"))
                    bind(names(pattern), initializer.end(), end);
            }
        }

        private List<String> methods(List<ClojureForms.Value> values, int first, byte kind, List<String> fields) {
            ArrayList<String> localNames = kind == LOCAL ? new ArrayList<>() : null;
            for (int i = values.size() - 1; i >= first; --i)
                candidates.push(values.get(i));
            while (!candidates.isEmpty()) {
                ClojureForms.Value value = candidates.pop();
                if (conditional(value) && value.form() != null) {
                    List<ClojureForms.Value> branches = forms.values(value.form());
                    boolean splice = value.hasPrefix(ClojureTokenRole.READER_CONDITION_SPLICE);
                    for (int i = 1; i < branches.size(); i += 2) {
                        ClojureForms.Value branch = branches.get(i);
                        if (splice && (branch.collection('(') || branch.collection('['))) {
                            List<ClojureForms.Value> sequence = forms.values(branch.form());
                            for (int j = sequence.size() - 1; j >= 0; --j)
                                candidates.push(sequence.get(j));
                        } else if (!splice)
                            candidates.push(branch);
                    }
                } else if (plain(value) && value.collection('(')) {
                    List<ClojureForms.Value> method = forms.values(value.form());
                    String name = method.isEmpty() ? null : symbol(method.get(0));
                    if (name == null)
                        continue;
                    int id = value.form().formIndex();
                    special[id] = kind;
                    methodFields[id] = fields;
                    if (localNames != null)
                        localNames.add(name);
                }
            }
            return localNames == null ? List.of() : List.copyOf(localNames);
        }

        private List<String> names(ClojureForms.Value pattern) {
            names.clear();
            patterns.push(pattern);
            while (!patterns.isEmpty()) {
                ClojureForms.Value value = patterns.pop();
                if (!plain(value))
                    continue;
                String name = symbol(value);
                if (name != null) {
                    if (name.indexOf('/') < 0 || name.equals("/"))
                        names.add(name);
                } else if (value.collection('[')) {
                    List<ClojureForms.Value> entries = forms.values(value.form());
                    for (int i = entries.size() - 1; i >= 0; --i) {
                        ClojureForms.Value entry = entries.get(i);
                        if (!"&".equals(symbol(entry)) && !entry.keyword(":as"))
                            patterns.push(entry);
                    }
                } else if (value.collection('{')) {
                    List<ClojureForms.Value> entries = forms.values(value.form());
                    for (int i = 0; i + 1 < entries.size(); i += 2) {
                        ClojureForms.Value key = entries.get(i);
                        ClojureForms.Value lookup = entries.get(i + 1);
                        if (key.keyword(":or"))
                            continue;
                        if (key.keyword(":as")) {
                            patterns.push(lookup);
                            continue;
                        }
                        String keyword = key.token() != null && key.token().role() == ClojureTokenRole.KEYWORD
                                ? key.atomText() : null;
                        int nameStart = keyword != null && keyword.startsWith("::") ? 2 : 1;
                        String keywordName = keyword == null ? null : keyword.substring(
                                ClojureLexicon.unqualifiedStart(keyword, nameStart, keyword.length()));
                        if ("keys".equals(keywordName) || "syms".equals(keywordName) || "strs".equals(keywordName)) {
                            if (lookup.collection('[')) {
                                for (ClojureForms.Value entry : forms.values(lookup.form())) {
                                    String binding = symbol(entry);
                                    if (binding != null)
                                        names.add(ClojureForms.unqualified(binding));
                                    else if (entry.token() != null
                                            && entry.token().role() == ClojureTokenRole.KEYWORD
                                            && entry.token().state() == ClojureTokenState.COMPLETE) {
                                        String spelling = entry.atomText();
                                        int start = spelling.startsWith("::") ? 2 : 1;
                                        names.add(spelling.substring(ClojureLexicon.unqualifiedStart(
                                                spelling, start, spelling.length())));
                                    }
                                }
                            }
                        } else
                            patterns.push(key);
                    }
                }
            }
            return List.copyOf(names);
        }
    }
}
