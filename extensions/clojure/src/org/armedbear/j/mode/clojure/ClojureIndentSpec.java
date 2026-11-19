/*
 * ClojureIndentSpec.java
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

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Canonical names let one preference survive alias and refer renames. */
final class ClojureIndentSpec {
    enum Kind {
        BODY, BLOCK, ALIGN, FUNCTION, LETFN, TYPE, PROTOCOL, PROXY, EXTEND
    }

    record IndentRule(Kind kind, int leading) {
    }

    private static final IndentRule BODY_RULE = new IndentRule(Kind.BODY, 0);
    private static final IndentRule ALIGN_RULE = new IndentRule(Kind.ALIGN, 0);
    private static final Set<String> TEST_BUILTINS = Set.of("deftest", "testing");
    private static final Map<String, IndentRule> BUILTINS = buildBuiltins();
    private static final Set<String> CORE_BUILTINS = buildCoreBuiltinNames();
    private static final ClojureIndentSpec DEFAULTS = new ClojureIndentSpec(Map.of());

    private final Map<String, IndentRule> overrides;

    private ClojureIndentSpec(Map<String, IndentRule> overrides) {
        this.overrides = overrides;
    }

    static ClojureIndentSpec defaults() {
        return DEFAULTS;
    }

    /** Unqualified names owned by clojure.core in the built-in table. */
    static Set<String> coreBuiltinNames() {
        return CORE_BUILTINS;
    }

    /** A null canonical head means static resolution was not possible. */
    IndentRule resolve(String literalHead, String canonicalHead, boolean allowUnqualifiedBuiltin) {
        if (canonicalHead != null) {
            IndentRule rule = overrides.get(canonicalHead);
            if (rule != null)
                return rule;
        }
        IndentRule rule = overrides.get(literalHead);
        if (rule != null)
            return rule;
        String unqualified = ClojureForms.unqualified(literalHead);
        if (!unqualified.equals(literalHead)) {
            rule = overrides.get(unqualified);
            if (rule != null)
                return rule;
        }
        if (canonicalHead != null) {
            rule = BUILTINS.get(canonicalHead);
            if (rule != null)
                return rule;
        }
        // A qualified non-core head must not inherit a core rule by spelling alone.
        if (canonicalHead == null && literalHead.indexOf('/') < 0 && allowUnqualifiedBuiltin) {
            rule = BUILTINS.get(literalHead);
            if (rule != null)
                return rule;
        }
        if (unqualified.startsWith("def") || unqualified.startsWith("with-"))
            return BODY_RULE;
        return ALIGN_RULE;
    }

    /** Versioning rejects future schemas rather than silently changing indentation. */
    static ClojureIndentSpec parse(String edn) {
        ClojureIndex index = ClojureReader.parse(edn);
        // Reject unsupported tags before their recursive record hashes can overflow.
        for (ClojureToken token : index.tokens()) {
            if (token.role() == ClojureTokenRole.TAG && !token.isDiscarded())
                throw new IllegalArgumentException(
                        "indent spec must not contain a tagged literal at offset " + token.start());
        }
        // Only root, rules and rule maps are valid: reject deeper data before collection-key hashing.
        for (ClojureForm form : index.forms()) {
            if (form.isDiscarded())
                continue;
            ClojureForm ancestor = form;
            for (int depth = 0; depth < 3 && ancestor != null; ++depth)
                ancestor = ancestor.parent();
            if (ancestor != null && ancestor.open() != null)
                throw new IllegalArgumentException("indent spec exceeds schema nesting at offset " + form.start());
        }
        Object root = Edn.decode(index);
        if (!(root instanceof Map<?, ?> map))
            throw new IllegalArgumentException("indent spec root must be a map, found " + shape(root));
        for (Object key : map.keySet()) {
            if (!(key instanceof Edn.Keyword keyword)
                    || !(keyword.name().equals("version") || keyword.name().equals("rules")))
                throw new IllegalArgumentException("indent spec has unexpected root field " + shape(key));
        }
        Object version = map.get(new Edn.Keyword("version"));
        if (version == null)
            throw new IllegalArgumentException("indent spec is missing :version");
        if (boundedInt(version, ":version") != 1)
            throw new IllegalArgumentException("indent spec :version must be 1, found " + shape(version));
        Object rules = map.get(new Edn.Keyword("rules"));
        if (rules == null)
            throw new IllegalArgumentException("indent spec is missing :rules");
        if (!(rules instanceof Map<?, ?> ruleMap))
            throw new IllegalArgumentException("indent spec :rules must be a map, found " + shape(rules));
        Map<String, IndentRule> overrides = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : ruleMap.entrySet()) {
            if (!(entry.getKey() instanceof Edn.Symbol head))
                throw new IllegalArgumentException(
                        "indent rule key must be a symbol, found " + shape(entry.getKey()));
            overrides.put(head.name(), parseRule(head.name(), entry.getValue()));
        }
        return new ClojureIndentSpec(Map.copyOf(overrides));
    }

    private static IndentRule parseRule(String head, Object value) {
        if (!(value instanceof Map<?, ?> map))
            throw new IllegalArgumentException("rule for '" + head + "' must be a map, found " + shape(value));
        Object kindValue = map.get(new Edn.Keyword("kind"));
        if (!(kindValue instanceof Edn.Keyword kind))
            throw new IllegalArgumentException("rule for '" + head + "' is missing :kind");
        switch (kind.name()) {
            case "body":
                requireOnlyFields(head, map, "kind");
                return BODY_RULE;
            case "align":
                requireOnlyFields(head, map, "kind");
                return ALIGN_RULE;
            case "block": {
                requireOnlyFields(head, map, "kind", "leading");
                Object leading = map.get(new Edn.Keyword("leading"));
                if (leading == null)
                    throw new IllegalArgumentException("block rule for '" + head + "' is missing :leading");
                return new IndentRule(Kind.BLOCK, boundedInt(leading, "leading of '" + head + "'"));
            }
            default:
                throw new IllegalArgumentException("rule for '" + head + "' has unknown kind ':" + kind.name() + "'");
        }
    }

    private static void requireOnlyFields(String head, Map<?, ?> map, String... allowed) {
        outer:
        for (Object key : map.keySet()) {
            if (!(key instanceof Edn.Keyword keyword))
                throw new IllegalArgumentException("rule for '" + head + "' has a non-keyword field " + shape(key));
            for (String name : allowed)
                if (keyword.name().equals(name))
                    continue outer;
            throw new IllegalArgumentException(
                    "rule for '" + head + "' has unexpected field ':" + keyword.name() + "'");
        }
    }

    /** Accumulate digits directly so an oversized integer does not allocate a BigInteger. */
    private static int boundedInt(Object value, String field) {
        if (!(value instanceof Edn.Number number))
            throw new IllegalArgumentException(field + " must be an integer, found " + shape(value));
        String text = number.text();
        if (text.endsWith("N"))
            text = text.substring(0, text.length() - 1);
        if (text.startsWith("-"))
            throw new IllegalArgumentException(field + " must be nonnegative, found " + number.text());
        if (text.startsWith("+"))
            text = text.substring(1);
        int radix = 10;
        if (text.length() > 2 && text.charAt(0) == '0'
                && (text.charAt(1) == 'x' || text.charAt(1) == 'X')) {
            radix = 16;
            text = text.substring(2);
        }
        else {
            int r = text.indexOf('r');
            if (r > 0) {
                radix = Integer.parseInt(text.substring(0, r));
                if (radix < 2 || radix > 36)
                    throw new IllegalArgumentException(field + " has radix out of range: " + number.text());
                text = text.substring(r + 1);
            }
            else if (text.length() > 1 && text.charAt(0) == '0') {
                radix = 8;
            }
        }
        long accumulated = 0;
        if (text.isEmpty())
            throw new IllegalArgumentException(field + " has no digits: " + number.text());
        for (int i = 0; i < text.length(); ++i) {
            int digit = Character.digit(text.charAt(i), radix);
            if (digit < 0)
                throw new IllegalArgumentException(field + " is not an integer: " + number.text());
            if (accumulated > (Integer.MAX_VALUE - digit) / radix)
                throw new IllegalArgumentException(field + " exceeds the int range: " + number.text());
            accumulated = accumulated * radix + digit;
        }
        return (int) accumulated;
    }

    private static String shape(Object value) {
        if (value == null)
            return "nil";
        if (value instanceof Edn.Number number)
            return "number " + number.text();
        if (value instanceof Edn.Keyword keyword)
            return "keyword :" + keyword.name();
        if (value instanceof Edn.Symbol symbol)
            return "symbol " + symbol.name();
        if (value instanceof Edn.Tagged tagged)
            return "tagged " + tagged.tag();
        return value.getClass().getSimpleName();
    }

    private static Map<String, IndentRule> buildBuiltins() {
        Map<String, IndentRule> table = new LinkedHashMap<>();
        function(table, 1, "defn", "defn-", "defmacro");
        function(table, 0, "fn");
        function(table, 2, "defmethod");
        String[] block1 = {
            "def", "defonce", "defmulti", "ns", "when", "when-not", "when-first",
            "while", "if", "if-not", "let", "loop", "binding", "for", "doseq",
            "dotimes", "with-open", "with-local-vars", "with-redefs", "locking",
            "when-let", "if-let", "when-some", "if-some", "doto", "cond->",
            "cond->>", "case",
        };
        for (String name : block1)
            block(table, 1, name);
        block(table, 2, "catch", "condp", "as->");
        block(table, 0, "cond");
        for (String name : new String[] {"do", "comment", "try", "finally", "delay", "future"})
            table.put(name, BODY_RULE);
        for (String name : new String[] {"->", "->>", "some->", "some->>"})
            table.put(name, ALIGN_RULE);
        table.put("letfn", new IndentRule(Kind.LETFN, 1));
        for (String name : new String[] {"defrecord", "deftype", "reify"})
            table.put(name, new IndentRule(Kind.TYPE, 0));
        table.put("defprotocol", new IndentRule(Kind.PROTOCOL, 0));
        table.put("proxy", new IndentRule(Kind.PROXY, 0));
        for (String name : new String[] {"extend-type", "extend-protocol"})
            table.put(name, new IndentRule(Kind.EXTEND, 0));
        // Mirror core-qualified spellings so canonical lookup matches.
        Map<String, IndentRule> mirrored = new LinkedHashMap<>();
        for (Map.Entry<String, IndentRule> entry : table.entrySet()) {
            mirrored.put("clojure.core/" + entry.getKey(), entry.getValue());
            mirrored.put(entry.getKey(), entry.getValue());
        }
        for (String name : TEST_BUILTINS) {
            IndentRule rule = new IndentRule(Kind.BLOCK, 1);
            mirrored.put(name, rule);
            mirrored.put("clojure.test/" + name, rule);
            mirrored.put("cljs.test/" + name, rule);
        }
        return Map.copyOf(mirrored);
    }

    private static void function(Map<String, IndentRule> table, int leading, String... names) {
        for (String name : names)
            table.put(name, new IndentRule(Kind.FUNCTION, leading));
    }

    private static void block(Map<String, IndentRule> table, int leading, String... names) {
        for (String name : names)
            table.put(name, new IndentRule(Kind.BLOCK, leading));
    }

    private static Set<String> buildCoreBuiltinNames() {
        Set<String> names = new LinkedHashSet<>();
        for (String key : BUILTINS.keySet())
            if (key.indexOf('/') < 0 && !TEST_BUILTINS.contains(key))
                names.add(key);
        return Set.copyOf(names);
    }
}
