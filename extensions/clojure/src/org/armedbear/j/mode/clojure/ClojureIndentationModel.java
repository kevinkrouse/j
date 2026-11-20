/*
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */
package org.armedbear.j.mode.clojure;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

final class ClojureIndentationModel {
    interface Columns {
        int column(int tokenIndex);
    }

    private static final class Plan {
        final List<ClojureForms.Value> values;
        // cljfmt uses raw siblings for anchors, but excludes discards from argument indices.
        final List<ClojureForms.Value> rawValues;
        final boolean collection;
        final int argumentIndent;
        final int firstArgument;
        ClojureIndentSpec.Rule rule;
        boolean bodyStartsLine;

        Plan(List<ClojureForms.Value> values, List<ClojureForms.Value> rawValues,
                boolean collection, int argumentIndent, int firstArgument) {
            this.values = values;
            this.rawValues = rawValues;
            this.collection = collection;
            this.argumentIndent = argumentIndent;
            this.firstArgument = firstArgument;
        }
    }

    private final ClojureIndex index;
    private final ClojureForms forms;
    private final Plan[] plans;
    private final int[] formContexts;
    private final int[][] ancestors;
    private final int[] depths;
    private final int[] slots;
    private final boolean[][] contextMatches;
    private final boolean[] unmatched;
    private final ClojureNamespaceEnvironment environment;
    private final ClojureIndentSpec spec;
    private final Map<String, boolean[]> selectorMatches;
    private int nextContext = 1;

    private final boolean dataOnly;

    ClojureIndentationModel(ClojureIndex index, ClojureIndentSpec spec, String dialect, boolean dataOnly) {
        this.index = index;
        this.spec = spec;
        this.dataOnly = dataOnly;
        if (dataOnly) {
            // Data alignment needs only opener columns: no namespace environment, plans or rule tables.
            forms = null;
            plans = null;
            formContexts = depths = slots = null;
            ancestors = null;
            contextMatches = null;
            unmatched = null;
            environment = null;
            selectorMatches = null;
            return;
        }
        forms = index.logicalForms();
        selectorMatches = new HashMap<>();
        environment = spec.entries().isEmpty() ? null : ClojureNamespaceEnvironment.from(forms, dialect);
        List<ClojureForm> all = index.forms();
        plans = new Plan[all.size()];
        formContexts = new int[all.size()];
        int capacity = all.size();
        int maximumDepth = 0;
        for (ClojureIndentSpec.Entry entry : spec.entries())
            maximumDepth = Math.max(maximumDepth, entry.maxInnerDepth());
        for (ClojureForm form : all)
            for (ClojureToken prefix : form.prefixes())
                if (wrapper(prefix.role()))
                    ++capacity;
        int levels = Math.max(1, 32 - Integer.numberOfLeadingZeros(Math.min(maximumDepth, capacity)));
        ancestors = new int[levels][capacity];
        depths = new int[capacity];
        slots = new int[capacity];
        contextMatches = new boolean[capacity][];
        unmatched = new boolean[spec.entries().size()];
        int[] childSlots = new int[all.size()];
        Arrays.fill(childSlots, -1);
        boolean hasDiscards = false;
        for (ClojureToken token : index.tokens())
            if (token.role() == ClojureTokenRole.DISCARD) {
                hasDiscards = true;
                break;
            }
        ClojureForms.Cursor rawCursor = hasDiscards ? forms.cursor(index.root()) : null;
        for (ClojureForm form : all) {
            interrupted();
            List<ClojureForms.Value> values = forms.values(form);
            List<ClojureForms.Value> raw = hasDiscards ? rawValues(form, values, rawCursor) : values;
            int firstArgument = raw.size() > 1 ? token(raw.get(1)) : -1;
            plans[form.formIndex()] = new Plan(values, raw,
                    form.delimiter() != '(' || conditional(form), argumentIndent(raw), firstArgument);
            int slot = 0;
            for (ClojureForms.Value value : raw) {
                boolean discarded = value.hasPrefix(ClojureTokenRole.DISCARD);
                if (value.form() != null)
                    childSlots[value.form().formIndex()] = discarded ? slot - 1 : slot;
                if (!discarded)
                    ++slot;
            }
        }
        contextMatches[0] = selectors(head(index.root()));
        for (ClojureForm form : all) {
            interrupted();
            if (form.open() == null)
                continue;
            int parent = formContexts[form.parent().formIndex()];
            int slot = childSlots[form.formIndex()];
            // Prefix nodes are absent from ClojureForm.parent but count in cljfmt ancestor depths.
            for (ClojureToken prefix : form.prefixes()) {
                if (!wrapper(prefix.role()))
                    continue;
                parent = context(parent, slot, wrapperHead(prefix));
                slot = switch (prefix.role()) {
                    case METADATA, TAG, READER_CONDITION, READER_CONDITION_SPLICE -> 1;
                    default -> 0;
                };
            }
            int current = context(parent, slot, head(form));
            formContexts[form.formIndex()] = current;
            compile(form, current);
        }
    }

    int indentation(ClojureForm form, int sourceOffset, Columns columns) {
        int opener = columns.column(form.open().index());
        if (dataOnly)
            return opener + 1;
        Plan plan = plans[form.formIndex()];
        if (plan.collection)
            return opener + 1;
        int child = childAt(plan.values, sourceOffset);
        ClojureIndentSpec.Rule rule = plan.rule;
        if (child > 0 && rule != null) {
            if (rule.kind() == ClojureIndentSpec.Kind.INNER
                    || rule.kind() == ClojureIndentSpec.Kind.BLOCK
                    && child > rule.depth() && plan.bodyStartsLine)
                return opener + 2;
        }
        return child > 1 && plan.firstArgument >= 0
                ? columns.column(plan.firstArgument) : opener + 1 + plan.argumentIndent;
    }

    private void compile(ClojureForm form, int current) {
        Plan plan = plans[form.formIndex()];
        if (plan.collection)
            return;
        for (int i = 0; i < spec.entries().size(); ++i) {
            ClojureIndentSpec.Entry entry = spec.entries().get(i);
            for (ClojureIndentSpec.Rule rule : entry.rules()) {
                int target = current;
                if (rule.kind() == ClojureIndentSpec.Kind.INNER) {
                    target = ancestor(current, rule.depth());
                    if (target < 0)
                        continue;
                    if (rule.argument() >= 0 && (rule.depth() == 0
                            || slots[ancestor(current, rule.depth() - 1)] != (long) rule.argument() + 1))
                        continue;
                }
                if (!contextMatches[target][i])
                    continue;
                plan.rule = rule;
                if (rule.kind() == ClojureIndentSpec.Kind.BLOCK) {
                    int leading = rule.depth();
                    plan.bodyStartsLine = leading >= plan.rawValues.size() - 1
                            || startsLine(plan.rawValues.get(leading + 1));
                }
                return;
            }
        }
    }

    private int context(int parent, int slot, String head) {
        int current = nextContext++;
        ancestors[0][current] = parent;
        depths[current] = depths[parent] + 1;
        slots[current] = slot;
        contextMatches[current] = selectors(head);
        for (int level = 1; level < ancestors.length; ++level)
            ancestors[level][current] = ancestors[level - 1][ancestors[level - 1][current]];
        return current;
    }

    private int ancestor(int current, int distance) {
        if (distance > depths[current])
            return -1;
        while (distance != 0) {
            int level = Integer.numberOfTrailingZeros(distance);
            current = ancestors[level][current];
            distance &= distance - 1;
        }
        return current;
    }

    private boolean[] selectors(String head) {
        if (head == null || spec.entries().isEmpty())
            return unmatched;
        boolean[] matches = selectorMatches.get(head);
        if (matches == null) {
            matches = new boolean[spec.entries().size()];
            String qualified = environment.canonical(head, spec.aliasMap(), spec.referMap());
            for (int i = 0; i < matches.length; ++i)
                matches[i] = spec.entries().get(i).matches(head, qualified);
            selectorMatches.put(head, matches);
        }
        return matches;
    }

    private List<ClojureForms.Value> rawValues(ClojureForm form, List<ClojureForms.Value> values,
            ClojureForms.Cursor cursor) {
        ArrayList<ClojureForms.Value> raw = null;
        int logical = 0;
        cursor.reset(form);
        for (ClojureForms.Value value; (value = cursor.nextRaw()) != null;) {
            boolean discarded = value.hasPrefix(ClojureTokenRole.DISCARD);
            if (discarded && raw == null) {
                raw = new ArrayList<>(values.size() + 1);
                for (int i = 0; i < logical; ++i)
                    raw.add(values.get(i));
            }
            if (raw != null)
                raw.add(value);
            if (!discarded)
                ++logical;
        }
        return raw == null ? values : raw;
    }

    private String head(ClojureForm form) {
        List<ClojureForms.Value> values = plans[form.formIndex()].rawValues;
        if (values.isEmpty())
            return null;
        ClojureForms.Value value = values.get(0);
        if (value.hasOnlyMetadataPrefixes())
            return value.symbol();
        if (value.readerConditionalRole() != null && value.form() != null) {
            List<ClojureForms.Value> pairs = plans[value.form().formIndex()].rawValues;
            for (int i = 0; i + 1 < pairs.size(); ++i)
                if (pairs.get(i).hasOnlyMetadataPrefixes() && !pairs.get(i).hasPrefix(ClojureTokenRole.METADATA)
                        && pairs.get(i).token() != null && pairs.get(i).token().role() == ClojureTokenRole.KEYWORD)
                    return pairs.get(i + 1).hasOnlyMetadataPrefixes() ? pairs.get(i + 1).symbol() : null;
        }
        return null;
    }

    private String wrapperHead(ClojureToken prefix) {
        return switch (prefix.role()) {
            case METADATA -> {
                ClojureForms.Value descriptor = forms.metadataDescriptor(prefix);
                yield descriptor != null && descriptor.hasOnlyMetadataPrefixes() ? descriptor.symbol() : null;
            }
            case TAG -> Edn.tagName(prefix);
            case READER_CONDITION -> "?";
            case READER_CONDITION_SPLICE -> "?@";
            default -> null;
        };
    }

    private int argumentIndent(List<ClojureForms.Value> values) {
        if (values.isEmpty() || spec.functionArgumentsIndentation().equals("community"))
            return 0;
        ClojureForms.Value head = values.get(0);
        if (spec.functionArgumentsIndentation().equals("cursive")) {
            if (head.form() == null)
                return 1;
            for (ClojureToken prefix : head.form().prefixes())
                if (prefix.role() != ClojureTokenRole.METADATA && prefix.role() != ClojureTokenRole.SET_LITERAL)
                    return 1;
            return 0;
        }
        if (!head.hasOnlyMetadataPrefixes() || head.hasPrefix(ClojureTokenRole.METADATA))
            return 0;
        if (head.form() != null)
            return head.collection('(') && !hasPrefix(head.form(), ClojureTokenRole.ANONYMOUS_FUNCTION) ? 1 : 0;
        if (head.token() == null)
            return 0;
        return switch (head.token().role()) {
            case SYMBOL, QUALIFIED_SYMBOL, ARG, KEYWORD, NUMBER, BOOLEAN, NIL, CHARACTER -> 1;
            case STRING -> singleLine(head.token()) ? 1 : 0;
            default -> 0;
        };
    }

    private boolean singleLine(ClojureToken token) {
        for (int i = token.start(); i < token.end(); ++i)
            if (index.source().charAt(i) == '\n' || index.source().charAt(i) == '\r')
                return false;
        return true;
    }

    private static boolean wrapper(ClojureTokenRole role) {
        return role.isPrefix() && role != ClojureTokenRole.ANONYMOUS_FUNCTION;
    }

    private static boolean hasPrefix(ClojureForm form, ClojureTokenRole role) {
        for (ClojureToken prefix : form.prefixes())
            if (prefix.role() == role)
                return true;
        return false;
    }

    private static boolean conditional(ClojureForm form) {
        return hasPrefix(form, ClojureTokenRole.READER_CONDITION)
                || hasPrefix(form, ClojureTokenRole.READER_CONDITION_SPLICE);
    }

    private static int childAt(List<ClojureForms.Value> values, int offset) {
        int low = 0;
        int high = values.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (values.get(middle).start() <= offset)
                low = middle + 1;
            else
                high = middle;
        }
        if (low == 0)
            return 0;
        ClojureForms.Value previous = values.get(low - 1);
        return offset >= previous.end() && previous.complete() ? low : low - 1;
    }

    private int token(ClojureForms.Value value) {
        ClojureToken token = index.tokenAt(value.start());
        return token == null ? -1 : token.index();
    }

    private boolean startsLine(ClojureForms.Value value) {
        for (int i = value.start() - 1; i >= 0; --i) {
            char c = index.source().charAt(i);
            if (c == '\n' || c == '\r')
                return true;
            if (!Character.isWhitespace(c) && c != ',')
                return false;
        }
        return true;
    }

    private static void interrupted() {
        if (Thread.currentThread().isInterrupted())
            throw new CancellationException();
    }
}
