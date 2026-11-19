/*
 * ClojureNamespaceEnvironment.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j.mode.clojure;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Static namespace facts only: unknown imports never trigger project loading. */
final class ClojureNamespaceEnvironment {
    private static final ClojureNamespaceEnvironment EMPTY =
            new ClojureNamespaceEnvironment(Map.of(), Map.of(), Set.of(), false);

    private final Map<String, String> aliases;
    private final Map<String, String> referred;
    private final Set<String> blocked;
    private final boolean unknownImports;

    private ClojureNamespaceEnvironment(Map<String, String> aliases, Map<String, String> referred,
            Set<String> blocked, boolean unknownImports) {
        this.aliases = aliases;
        this.referred = referred;
        this.blocked = blocked;
        this.unknownImports = unknownImports;
    }

    static ClojureNamespaceEnvironment from(ClojureForms forms, String dialect) {
        Expanded roots = new Expanded(forms, forms.index().root(), dialect);
        for (ClojureForms.Value value; (value = roots.next()) != null;) {
            if (!plain(value) || !value.collection('('))
                continue;
            String head = symbol(forms.cursor(value.form()).next());
            if ("ns".equals(head) || "clojure.core/ns".equals(head)) {
                Builder builder = new Builder();
                parseNs(forms, value.form(), dialect, builder);
                return builder.build();
            }
        }
        return EMPTY;
    }

    String canonical(String head, Set<String> shadowed) {
        int slash = head.indexOf('/');
        if (slash >= 0 && head.length() > 1) {
            String namespace = aliases.get(head.substring(0, slash));
            return namespace == null ? head : namespace + head.substring(slash);
        }
        if (shadowed.contains(head))
            return null;
        String canonical = referred.get(head);
        if (canonical != null)
            return canonical;
        // :refer :all hides canonical ownership, not spelling-based defaults.
        if (unknownImports)
            return null;
        if (!blocksBuiltin(head) && ClojureIndentSpec.coreBuiltinNames().contains(head))
            return "clojure.core/" + head;
        return null;
    }

    boolean blocksBuiltin(String head) {
        return blocked.contains(head);
    }

    private static boolean plain(ClojureForms.Value value) {
        return value != null && value.hasOnlyMetadataPrefixes() && value.token() != null
                && value.token().state() == ClojureTokenState.COMPLETE;
    }

    private static String symbol(ClojureForms.Value value) {
        return plain(value) ? value.symbol() : null;
    }

    private static String keyword(ClojureForms.Value value) {
        return plain(value) && value.token().role() == ClojureTokenRole.KEYWORD
                ? value.atomText().substring(1) : null;
    }

    private static boolean sequence(ClojureForms.Value value) {
        return plain(value) && (value.collection('(') || value.collection('['));
    }

    private static List<ClojureForms.Value> expandedValues(ClojureForms forms, ClojureForm form, String dialect) {
        List<ClojureForms.Value> raw = forms.values(form);
        boolean conditional = false;
        for (ClojureForms.Value value : raw)
            conditional |= value.readerConditionalRole() != null;
        if (!conditional)
            return raw;
        List<ClojureForms.Value> values = new ArrayList<>(raw.size());
        Expanded expanded = new Expanded(forms, form, dialect);
        for (ClojureForms.Value value; (value = expanded.next()) != null;)
            values.add(value);
        return values;
    }

    private static void parseNs(ClojureForms forms, ClojureForm ns, String dialect, Builder builder) {
        List<ClojureForms.Value> values = expandedValues(forms, ns, dialect);
        for (int i = 1; i < values.size(); ++i) {
            ClojureForms.Value clause = values.get(i);
            if (!plain(clause) || !clause.collection('('))
                continue;
            List<ClojureForms.Value> elements = expandedValues(forms, clause.form(), dialect);
            String directive = elements.isEmpty() ? null : keyword(elements.get(0));
            if ("require".equals(directive) || "require-macros".equals(directive))
                parseRequire(forms, elements, dialect, builder);
            else if ("refer-clojure".equals(directive))
                parseReferClojure(forms, elements, builder);
        }
    }

    private static final class Requires {
        final List<ClojureForms.Value> values;
        final String prefix;
        int position = 1;

        Requires(List<ClojureForms.Value> values, String prefix) {
            this.values = values;
            this.prefix = prefix;
        }
    }

    private static void parseRequire(ClojureForms forms, List<ClojureForms.Value> clause,
            String dialect, Builder builder) {
        ArrayDeque<Requires> stack = new ArrayDeque<>();
        stack.push(new Requires(clause, null));
        while (!stack.isEmpty()) {
            Requires current = stack.peek();
            if (current.position == current.values.size()) {
                stack.pop();
                continue;
            }
            ClojureForms.Value spec = current.values.get(current.position++);
            if (!sequence(spec))
                continue;
            List<ClojureForms.Value> elements = expandedValues(forms, spec.form(), dialect);
            String library = elements.isEmpty() ? null : symbol(elements.get(0));
            if (library == null)
                continue;
            if (current.prefix != null)
                library = current.prefix + "." + library;
            if (elements.size() > 1 && sequence(elements.get(1)))
                stack.push(new Requires(elements, library));
            else
                parseLibSpec(forms, elements, library, builder);
        }
    }

    private static void parseLibSpec(ClojureForms forms, List<ClojureForms.Value> elements,
            String library, Builder builder) {
        ClojureForms.Value refer = null;
        Map<String, String> renames = Map.of();
        for (int i = 1; i + 1 < elements.size(); i += 2) {
            String option = keyword(elements.get(i));
            ClojureForms.Value argument = elements.get(i + 1);
            if ("as".equals(option) || "as-alias".equals(option)) {
                String alias = symbol(argument);
                if (alias != null)
                    builder.alias(alias, library);
            } else if ("refer".equals(option) || "refer-macros".equals(option)) {
                if ("all".equals(keyword(argument)))
                    builder.unknownImports = true;
                else if (plain(argument) && argument.collection('['))
                    refer = argument;
            } else if ("rename".equals(option))
                renames = renames(forms, argument);
        }
        if (refer != null) {
            for (ClojureForms.Value value : forms.values(refer.form())) {
                String original = symbol(value);
                if (original != null)
                    builder.refer(renames.getOrDefault(original, original), library + "/" + original);
            }
        }
    }

    private static Map<String, String> renames(ClojureForms forms, ClojureForms.Value value) {
        if (!plain(value) || !value.collection('{') || value.form().isSetLiteral())
            return Map.of();
        List<ClojureForms.Value> entries = forms.values(value.form());
        Map<String, String> names = new LinkedHashMap<>();
        for (int i = 0; i + 1 < entries.size(); i += 2) {
            String original = symbol(entries.get(i));
            String renamed = symbol(entries.get(i + 1));
            if (original != null && renamed != null)
                names.put(original, renamed);
        }
        return names;
    }

    private static void parseReferClojure(ClojureForms forms, List<ClojureForms.Value> elements, Builder builder) {
        for (int i = 1; i + 1 < elements.size(); i += 2) {
            String option = keyword(elements.get(i));
            ClojureForms.Value argument = elements.get(i + 1);
            if ("exclude".equals(option) && plain(argument) && argument.collection('[')) {
                for (ClojureForms.Value value : forms.values(argument.form())) {
                    String name = symbol(value);
                    if (name != null)
                        builder.blocked.add(name);
                }
            } else if ("rename".equals(option)) {
                for (Map.Entry<String, String> rename : renames(forms, argument).entrySet()) {
                    builder.refer(rename.getValue(), "clojure.core/" + rename.getKey());
                    builder.blocked.add(rename.getKey());
                }
            }
        }
    }

    private static final class Expanded {
        private final ClojureForms forms;
        private final String dialect;
        private final ArrayDeque<ClojureForms.Cursor> stack = new ArrayDeque<>();

        Expanded(ClojureForms forms, ClojureForm form, String dialect) {
            this.forms = forms;
            this.dialect = dialect;
            stack.push(forms.cursor(form));
        }

        ClojureForms.Value next() {
            while (!stack.isEmpty()) {
                ClojureForms.Value value = stack.peek().next();
                if (value == null) {
                    stack.pop();
                    continue;
                }
                while (value != null) {
                    ClojureTokenRole role = value.readerConditionalRole();
                    if (role == null)
                        return value;
                    ClojureForms.Value branch = branch(value);
                    if (role == ClojureTokenRole.READER_CONDITION_SPLICE) {
                        if (sequence(branch))
                            stack.push(forms.cursor(branch.form()));
                        break;
                    }
                    value = branch;
                }
            }
            return null;
        }

        private ClojureForms.Value branch(ClojureForms.Value conditional) {
            if (!conditional.collection('('))
                return null;
            List<ClojureForms.Value> pairs = forms.values(conditional.form());
            for (int i = 0; i + 1 < pairs.size(); i += 2) {
                String feature = keyword(pairs.get(i));
                if (dialect.equals(feature) || "default".equals(feature))
                    return pairs.get(i + 1);
            }
            return null;
        }
    }

    private static final class Builder {
        final Map<String, String> aliases = new LinkedHashMap<>();
        final Map<String, String> referred = new LinkedHashMap<>();
        final Set<String> blocked = new LinkedHashSet<>();
        Set<String> ambiguousAliases;
        Set<String> ambiguousRefers;
        boolean unknownImports;

        void alias(String name, String library) {
            if (ambiguousAliases != null && ambiguousAliases.contains(name))
                return;
            String previous = aliases.putIfAbsent(name, library);
            if (previous != null && !previous.equals(library)) {
                aliases.remove(name);
                if (ambiguousAliases == null)
                    ambiguousAliases = new LinkedHashSet<>();
                ambiguousAliases.add(name);
            }
        }

        void refer(String name, String canonical) {
            if (ambiguousRefers != null && ambiguousRefers.contains(name))
                return;
            String previous = referred.putIfAbsent(name, canonical);
            if (previous != null && !previous.equals(canonical)) {
                referred.remove(name);
                blocked.add(name);
                if (ambiguousRefers == null)
                    ambiguousRefers = new LinkedHashSet<>();
                ambiguousRefers.add(name);
            }
        }

        ClojureNamespaceEnvironment build() {
            if (aliases.isEmpty() && referred.isEmpty() && blocked.isEmpty() && !unknownImports)
                return EMPTY;
            return new ClojureNamespaceEnvironment(Map.copyOf(aliases), Map.copyOf(referred),
                    Set.copyOf(blocked), unknownImports);
        }
    }
}
