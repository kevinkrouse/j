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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Static namespace facts only: unknown imports never trigger project loading. */
final class ClojureNamespaceEnvironment {
    private static final String TEST_NS = "clojure.test";
    private static final List<String> TEST_MACROS = List.of("deftest", "deftest-");
    private static final ClojureNamespaceEnvironment EMPTY =
            new ClojureNamespaceEnvironment(null, Map.of(), Map.of(), Set.of(), true);

    private final String namespace;
    private final Map<String, String> aliases;
    private final Map<String, String> referred;
    private final Set<String> testRefers;
    private final boolean coreCommentAvailable;

    private ClojureNamespaceEnvironment(String namespace, Map<String, String> aliases,
            Map<String, String> referred, Set<String> testRefers, boolean coreCommentAvailable) {
        this.namespace = namespace;
        this.aliases = aliases;
        this.referred = referred;
        this.testRefers = testRefers;
        this.coreCommentAvailable = coreCommentAvailable;
    }

    static ClojureNamespaceEnvironment from(ClojureForms forms, String dialect) {
        Expanded roots = new Expanded(forms, forms.index().root(), dialect);
        return from(forms, roots.nextNamespace(), dialect);
    }

    static ClojureNamespaceEnvironment from(ClojureForms forms, ClojureForm ns, String dialect) {
        if (ns == null)
            return EMPTY;
        Builder builder = new Builder();
        parseNs(forms, ns, dialect, builder);
        return builder.build();
    }

    boolean testMacro(String head) {
        if (head == null)
            return false;
        int slash = head.indexOf('/');
        if (slash < 0)
            return testRefers.contains(head);
        String qualifier = head.substring(0, slash);
        return TEST_NS.equals(aliases.getOrDefault(qualifier, qualifier))
                && TEST_MACROS.contains(head.substring(slash + 1));
    }

    boolean ownsVar(String qualifier) {
        return qualifier.equals(namespace);
    }

    boolean coreCommentAvailable() {
        return coreCommentAvailable;
    }

    String canonical(String head, Map<String, String> configuredAliases, Map<String, String> configuredRefers) {
        int slash = head.indexOf('/');
        if (slash > 0) {
            String qualifier = head.substring(0, slash);
            String resolved = configuredAliases.getOrDefault(qualifier, aliases.get(qualifier));
            return resolved == null ? head : resolved + head.substring(slash);
        }
        String configured = configuredRefers.get(head);
        if (configured != null)
            return configured + "/" + head;
        String resolved = referred.get(head);
        return resolved != null ? resolved : namespace == null ? null : namespace + "/" + head;
    }

    static boolean plain(ClojureForms.Value value) {
        return value != null && value.hasOnlyMetadataPrefixes() && value.token() != null
                && value.token().state() == ClojureTokenState.COMPLETE;
    }

    static String symbol(ClojureForms.Value value) {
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
        builder.namespace = values.size() > 1 ? symbol(values.get(1)) : null;
        for (int i = 1; i < values.size(); ++i) {
            ClojureForms.Value clause = values.get(i);
            if (!plain(clause) || !clause.collection('('))
                continue;
            List<ClojureForms.Value> elements = expandedValues(forms, clause.form(), dialect);
            String directive = elements.isEmpty() ? null : keyword(elements.get(0));
            if ("require".equals(directive) || "require-macros".equals(directive) || "use".equals(directive))
                parseRequire(forms, elements, dialect, "use".equals(directive), builder);
            else if ("refer-clojure".equals(directive))
                parseReferClojure(forms, elements, dialect, builder);
        }
    }

    private static void parseReferClojure(ClojureForms forms, List<ClojureForms.Value> elements,
            String dialect, Builder builder) {
        // clojure.core/refer applies filters as a set, not in source order: :only
        // restricts the refer, :exclude and :rename still remove from it.
        Boolean onlyComment = null;
        boolean excludedComment = false;
        boolean renamedComment = false;
        String renamedTo = null;
        for (int i = 1; i + 1 < elements.size(); i += 2) {
            String option = keyword(elements.get(i));
            ClojureForms.Value argument = elements.get(i + 1);
            if ("exclude".equals(option) && sequence(argument)) {
                for (ClojureForms.Value value : expandedValues(forms, argument.form(), dialect))
                    if ("comment".equals(symbol(value)))
                        excludedComment = true;
            } else if ("only".equals(option) && sequence(argument)) {
                boolean listed = false;
                for (ClojureForms.Value value : expandedValues(forms, argument.form(), dialect))
                    if ("comment".equals(symbol(value)))
                        listed = true;
                onlyComment = listed;
            } else if ("rename".equals(option) && argument.collection('{')) {
                List<ClojureForms.Value> entries = expandedValues(forms, argument.form(), dialect);
                for (int j = 0; j + 1 < entries.size(); j += 2) {
                    if ("comment".equals(symbol(entries.get(j)))) {
                        renamedComment = true;
                        String renamed = symbol(entries.get(j + 1));
                        if (renamed != null)
                            renamedTo = renamed;
                    }
                }
            }
        }
        if (onlyComment != null)
            builder.coreCommentAvailable = onlyComment;
        if (excludedComment || renamedComment)
            builder.coreCommentAvailable = false;
        if (renamedTo != null && !excludedComment && !Boolean.FALSE.equals(onlyComment))
            builder.refer(renamedTo, "clojure.core/comment");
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
            String dialect, boolean use, Builder builder) {
        ArrayDeque<Requires> stack = new ArrayDeque<>();
        stack.push(new Requires(clause, null));
        while (!stack.isEmpty()) {
            Requires current = stack.peek();
            if (current.position == current.values.size()) {
                stack.pop();
                continue;
            }
            ClojureForms.Value spec = current.values.get(current.position++);
            List<ClojureForms.Value> elements = sequence(spec) ? expandedValues(forms, spec.form(), dialect) : List.of();
            String library = elements.isEmpty() ? symbol(spec) : symbol(elements.getFirst());
            if (library == null)
                continue;
            if (current.prefix != null)
                library = current.prefix + "." + library;
            if (elements.size() > 1 && keyword(elements.get(1)) == null)
                stack.push(new Requires(elements, library));
            else
                parseLibSpec(forms, elements, library, dialect, use, builder);
        }
    }

    private static void parseLibSpec(ClojureForms forms, List<ClojureForms.Value> elements,
            String library, String dialect, boolean use, Builder builder) {
        ClojureForms.Value refer = null, only = null, exclude = null, rename = null;
        for (int i = 1; i + 1 < elements.size(); i += 2) {
            String option = keyword(elements.get(i));
            ClojureForms.Value argument = elements.get(i + 1);
            if ("as".equals(option) || "as-alias".equals(option)) {
                String alias = symbol(argument);
                if (alias != null)
                    builder.alias(alias, library);
            } else if ("refer".equals(option) || "refer-macros".equals(option)) {
                refer = argument;
            } else if ("only".equals(option)) {
                only = argument;
            } else if ("exclude".equals(option)) {
                exclude = argument;
            } else if ("rename".equals(option)) {
                rename = argument;
            }
        }
        if (sequence(refer)) {
            for (ClojureForms.Value value : expandedValues(forms, refer.form(), dialect)) {
                String original = symbol(value);
                if (original != null)
                    builder.refer(original, library + "/" + original);
            }
        }
        if (TEST_NS.equals(library) && (use || refer != null)) {
            var included = refer == null ? only : "all".equals(keyword(refer)) ? null : refer;
            var includeNames = included == null ? null : collectionValues(forms, included, dialect);
            var excludeNames = collectionValues(forms, exclude, dialect);
            var renames = collectionValues(forms, rename, dialect);
            // Indentation deliberately keeps the original spelling. Only
            // current-test selection needs the actual referred macro name.
            for (String macro : TEST_MACROS) {
                if (includeNames != null && !containsSymbol(includeNames, macro)
                        || containsSymbol(excludeNames, macro))
                    continue;
                String local = macro;
                for (int i = 0; i + 1 < renames.size(); i += 2)
                    if (macro.equals(symbol(renames.get(i)))) {
                        local = symbol(renames.get(i + 1));
                        break;
                    }
                if (local != null)
                    builder.referTest(local);
            }
        }
    }

    private static List<ClojureForms.Value> collectionValues(ClojureForms forms, ClojureForms.Value value,
            String dialect) {
        return plain(value) && value.form() != null ? expandedValues(forms, value.form(), dialect) : List.of();
    }

    private static boolean containsSymbol(List<ClojureForms.Value> values, String name) {
        for (var value : values)
            if (name.equals(symbol(value)))
                return true;
        return false;
    }

    static final class Expanded {
        private final ClojureForms forms;
        private final String dialect;
        private final ArrayDeque<ClojureForms.Cursor> stack = new ArrayDeque<>();

        Expanded(ClojureForms forms, ClojureForm form, String dialect) {
            this.forms = forms;
            this.dialect = dialect;
            stack.push(forms.cursor(form));
        }

        ClojureForm nextNamespace() {
            for (ClojureForms.Value value; (value = next()) != null;) {
                if (!plain(value) || !value.collection('('))
                    continue;
                ClojureForms.Value first = forms.cursor(value.form()).next();
                String head = symbol(first != null && first.readerConditionalRole() != null
                        ? new Expanded(forms, value.form(), dialect).next() : first);
                if ("ns".equals(head) || "clojure.core/ns".equals(head))
                    return value.form();
            }
            return null;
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
        Set<String> testRefers;
        String namespace;
        boolean coreCommentAvailable = true;

        void alias(String name, String library) {
            aliases.put(name, library);
        }

        void refer(String name, String canonical) {
            referred.put(name, canonical);
        }

        void referTest(String name) {
            if (testRefers == null)
                testRefers = new HashSet<>();
            testRefers.add(name);
        }

        ClojureNamespaceEnvironment build() {
            return namespace == null && aliases.isEmpty() && referred.isEmpty() && testRefers == null
                    && coreCommentAvailable ? EMPTY
                    : new ClojureNamespaceEnvironment(namespace, Map.copyOf(aliases), Map.copyOf(referred),
                            testRefers == null ? Set.of() : Set.copyOf(testRefers), coreCommentAvailable);
        }
    }
}
