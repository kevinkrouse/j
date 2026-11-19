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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Compiled configuration is immutable; indentation never reads files or compiles patterns. */
final class ClojureIndentSpec {
    enum Kind { INNER, BLOCK, DEFAULT }

    /** INNER uses ancestor depth/optional argument; BLOCK uses depth as its leading count. */
    record Rule(Kind kind, int depth, int argument) {}

    record Entry(Selector selector, List<Rule> rules) {
        Entry {
            rules = List.copyOf(rules);
        }

        boolean matches(String literalHead, String canonicalHead) {
            return literalHead != null && selector.matches(literalHead, canonicalHead);
        }

        int maxInnerDepth() {
            int result = 0;
            for (Rule rule : rules)
                if (rule.kind() == Kind.INNER)
                    result = Math.max(result, rule.depth());
            return result;
        }
    }

    private record Part(String symbol, Pattern pattern, String printed) {
        boolean matches(String text, int start, int end) {
            if (text == null)
                return false;
            return pattern != null
                    ? pattern.matcher(text).region(start, end).find()
                    : symbol.length() == end - start && text.regionMatches(start, symbol, 0, symbol.length());
        }
    }

    record Selector(Part namespace, Part name, int rank, String keyText) {
        boolean matches(String literal, String canonical) {
            if (rank == 1)
                return keyText.equals(canonical);
            int slash = literal.indexOf('/');
            int start = slash > 0 ? slash + 1 : 0;
            if (!name.matches(literal, start, literal.length()))
                return false;
            if (rank != 0)
                return true;
            String qualified = canonical == null ? literal : canonical;
            int separator = qualified.indexOf('/');
            return separator > 0 && namespace.matches(qualified, 0, separator);
        }

        @Override
        public boolean equals(Object value) {
            return value instanceof Selector other && rank == other.rank && keyText.equals(other.keyText);
        }

        @Override
        public int hashCode() {
            return 31 * rank + keyText.hashCode();
        }
    }

    private static final Comparator<Entry> ENTRY_ORDER =
            Comparator.comparingInt((Entry entry) -> -entry.maxInnerDepth())
                    .thenComparingInt(entry -> entry.selector().rank())
                    .thenComparing(entry -> entry.selector().keyText());
    private static final int MAX_NESTING_DEPTH = 64;
    private static final Map<Selector, Entry> DEFAULT_INDENTS = buildDefaults();
    private static final ClojureIndentSpec DEFAULTS = new ClojureIndentSpec(
            sorted(DEFAULT_INDENTS), Map.of(), Map.of(), true, false, "community");

    private final List<Entry> entries;
    private final Map<String, String> aliasMap;
    private final Map<String, String> referMap;
    private final boolean indentationEnabled;
    private final boolean indentLineComments;
    private final String functionArgumentsIndentation;

    private ClojureIndentSpec(List<Entry> entries, Map<String, String> aliases, Map<String, String> refers,
            boolean enabled, boolean comments, String arguments) {
        this.entries = List.copyOf(entries);
        aliasMap = Map.copyOf(aliases);
        referMap = Map.copyOf(refers);
        indentationEnabled = enabled;
        indentLineComments = comments;
        functionArgumentsIndentation = arguments;
    }

    static ClojureIndentSpec defaults() { return DEFAULTS; }
    List<Entry> entries() { return entries; }
    Map<String, String> aliasMap() { return aliasMap; }
    Map<String, String> referMap() { return referMap; }
    boolean indentationEnabled() { return indentationEnabled; }
    boolean indentLineComments() { return indentLineComments; }
    String functionArgumentsIndentation() { return functionArgumentsIndentation; }


    static ClojureIndentSpec parse(String text) {
        ClojureIndex index = ClojureReader.parse(text);
        preflight(index);
        Object decoded = Edn.decode(index, true);
        if (!(decoded instanceof Map<?, ?> root))
            throw new IllegalArgumentException("indent configuration must be a map");
        for (Object key : root.keySet()) {
            if (!(key instanceof Edn.Keyword keyword))
                throw new IllegalArgumentException("indent configuration keys must be keywords");
            if (keyword.name().equals("version") || keyword.name().equals("rules"))
                throw new IllegalArgumentException("retired :" + keyword.name()
                        + " schema; use :indents or :extra-indents");
        }
        Edn.Keyword indents = new Edn.Keyword("indents");
        Edn.Keyword extraIndents = new Edn.Keyword("extra-indents");
        boolean legacyMerge = booleanOption(root, "legacy/merge-indents?", false);
        Map<Selector, Entry> custom = root.containsKey(indents) ? parseIndents(root.get(indents)) : Map.of();
        Map<Selector, Entry> extra = root.containsKey(extraIndents) ? parseIndents(root.get(extraIndents)) : Map.of();
        Map<Selector, Entry> merged = !root.containsKey(indents) || legacyMerge
                ? new LinkedHashMap<>(DEFAULT_INDENTS) : new LinkedHashMap<>();
        merged.putAll(custom);
        if (!legacyMerge)
            merged.putAll(extra);
        Object arguments = root.get(new Edn.Keyword("function-arguments-indentation"));
        String style = !root.containsKey(new Edn.Keyword("function-arguments-indentation")) ? "community"
                : arguments instanceof Edn.Keyword keyword ? keyword.name() : "";
        if (!style.equals("community") && !style.equals("cursive") && !style.equals("zprint"))
            throw new IllegalArgumentException(":function-arguments-indentation must be :community, :cursive or :zprint");
        return new ClojureIndentSpec(sorted(merged), stringMap(root, "alias-map"), stringMap(root, "refer-map"),
                booleanOption(root, "indentation?", true), booleanOption(root, "indent-line-comments?", false), style);
    }

    private static void preflight(ClojureIndex index) {
        // Edn map/set hashing is recursive even though the reader and decoder walks are iterative.
        ClojureForms forms = index.logicalForms();
        int[] depths = new int[index.forms().size()];
        for (ClojureForm form : index.forms()) {
            if (form.formIndex() == 0 || form.isDiscarded())
                continue;
            int depth = depths[form.parent().formIndex()] + 1;
            if (depth > MAX_NESTING_DEPTH)
                throw new IllegalArgumentException("indent configuration nesting exceeds " + MAX_NESTING_DEPTH);
            depths[form.formIndex()] = depth;
            for (ClojureToken prefix : form.prefixes())
                if (prefix.role() == ClojureTokenRole.TAG)
                    throw new IllegalArgumentException("#re requires a string payload");
        }
        for (ClojureToken token : index.tokens()) {
            if (token.isDiscarded())
                continue;
            if (token.role().isPrefix())
                switch (token.role()) {
                    case METADATA -> {
                        if (!metadataValue(forms.metadataDescriptor(token), true)
                                || !metadataValue(forms.metadataTarget(token), false))
                            throw new IllegalArgumentException("invalid configuration metadata");
                    }
                    case TAG, SET_LITERAL, NAMESPACED_MAP, DISCARD -> {}
                    default -> throw new IllegalArgumentException("unsupported configuration prefix " + token.role());
                }
            if (token.role() == ClojureTokenRole.TAG && !Edn.tagName(token).equals("re"))
                throw new IllegalArgumentException("only the #re data reader is supported");
            for (ClojureToken prefix : token.prefixes())
                if (prefix.role() == ClojureTokenRole.TAG
                        && (token.role() != ClojureTokenRole.STRING || token.prefixes().size() != 1))
                    throw new IllegalArgumentException("#re requires one string payload");
        }
        List<ClojureForms.Value> roots = forms.values(index.root());
        if (roots.size() != 1 || !roots.get(0).collection('{'))
            return;
        List<ClojureForms.Value> fields = forms.values(roots.get(0).form());
        for (int i = 0; i + 1 < fields.size(); i += 2) {
            String key = fields.get(i).atomText();
            ClojureForms.Value value = fields.get(i + 1);
            if (!(":indents".equals(key) || ":extra-indents".equals(key)) || !value.collection('{'))
                continue;
            List<ClojureForms.Value> rules = forms.values(value.form());
            for (int j = 0; j < rules.size(); j += 2)
                if (rules.get(j).collection('('))
                    throw new IllegalArgumentException("selector pairs must be vectors, not lists");
        }
    }

    private static boolean metadataValue(ClojureForms.Value value, boolean descriptor) {
        if (value == null || value.hasPrefix(ClojureTokenRole.TAG))
            return false;
        if (value.form() != null)
            return !descriptor || value.mapLiteral();
        if (!value.hasOnlyMetadataPrefixes() || value.token() == null)
            return false;
        return switch (value.token().role()) {
            case SYMBOL, QUALIFIED_SYMBOL, ARG -> true;
            case KEYWORD, STRING -> descriptor;
            default -> false;
        };
    }

    private static Map<Selector, Entry> parseIndents(Object value) {
        Map<Selector, Entry> result = new LinkedHashMap<>();
        if (!(value instanceof Map<?, ?> map))
            throw new IllegalArgumentException(":indents and :extra-indents must be maps");
        for (Map.Entry<?, ?> item : map.entrySet()) {
            Selector selector = selector(item.getKey());
            if (!(item.getValue() instanceof List<?> specs) || specs.isEmpty())
                throw new IllegalArgumentException("selector " + selector.keyText() + " requires a nonempty rule vector");
            List<Rule> rules = new ArrayList<>(specs.size());
            for (Object spec : specs)
                rules.add(rule(spec));
            result.put(selector, new Entry(selector, rules));
        }
        return result;
    }

    private static Selector selector(Object value) {
        if (value instanceof Edn.Symbol symbol) {
            String name = symbol.name();
            return new Selector(null, symbolPart(name), name.indexOf('/') > 0 ? 1 : 2, name);
        }
        if (value instanceof Edn.Tagged tag) {
            Part part = regexPart(tag);
            return new Selector(null, part, 3, part.pattern().pattern());
        }
        if (value instanceof List<?> parts && parts.size() == 2) {
            Part namespace = part(parts.get(0));
            Part name = part(parts.get(1));
            return new Selector(namespace, name, 0, "[" + namespace.printed() + " " + name.printed() + "]");
        }
        throw new IllegalArgumentException("selector must be a symbol, #re pattern or [namespace name] vector");
    }

    private static Part part(Object value) {
        if (value instanceof Edn.Symbol symbol)
            return symbolPart(symbol.name());
        if (value instanceof Edn.Tagged tag)
            return regexPart(tag);
        throw new IllegalArgumentException("selector parts must be symbols or #re patterns");
    }

    private static Part symbolPart(String text) {
        int slash = text.indexOf('/');
        return new Part(slash > 0 ? text.substring(slash + 1) : text, null, text);
    }

    private static Part regexPart(Edn.Tagged tag) {
        if (!tag.tag().equals("re") || !(tag.value() instanceof String text))
            throw new IllegalArgumentException("#re requires a string payload");
        try {
            return new Part(null, Pattern.compile(text), "#\"" + text.replace("\"", "\\\"") + "\"");
        }
        catch (PatternSyntaxException failure) {
            throw new IllegalArgumentException("invalid #re pattern: " + failure.getDescription());
        }
    }

    private static Rule rule(Object value) {
        if (!(value instanceof List<?> parts) || parts.isEmpty() || !(parts.get(0) instanceof Edn.Keyword kind))
            throw new IllegalArgumentException("rule must be a vector beginning with :inner, :block or :default");
        return switch (kind.name()) {
            case "inner" -> {
                if (parts.size() < 2 || parts.size() > 3)
                    throw new IllegalArgumentException(":inner requires depth and an optional argument index");
                yield new Rule(Kind.INNER, integer(parts.get(1)), parts.size() == 3 ? integer(parts.get(2)) : -1);
            }
            case "block" -> {
                if (parts.size() != 2)
                    throw new IllegalArgumentException(":block requires one leading-argument count");
                yield new Rule(Kind.BLOCK, integer(parts.get(1)), -1);
            }
            case "default" -> {
                if (parts.size() != 1)
                    throw new IllegalArgumentException(":default takes no arguments");
                yield new Rule(Kind.DEFAULT, 0, -1);
            }
            default -> throw new IllegalArgumentException("unknown indentation rule :" + kind.name());
        };
    }

    private static Map<String, String> stringMap(Map<?, ?> root, String name) {
        Object value = root.get(new Edn.Keyword(name));
        if (value == null)
            return Map.of();
        if (!(value instanceof Map<?, ?> map))
            throw new IllegalArgumentException(":" + name + " must be a map");
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> item : map.entrySet())
            result.put(string(item.getKey()), string(item.getValue()));
        return result;
    }

    private static String string(Object value) {
        if (value instanceof Edn.Symbol symbol)
            return symbol.name();
        if (value instanceof String text)
            return text;
        throw new IllegalArgumentException("namespace mappings require symbols or strings");
    }

    private static boolean booleanOption(Map<?, ?> root, String name, boolean fallback) {
        Edn.Keyword key = new Edn.Keyword(name);
        if (!root.containsKey(key))
            return fallback;
        Object value = root.get(key);
        if (value == null)
            return false;
        if (value instanceof Boolean flag)
            return flag;
        throw new IllegalArgumentException(":" + name + " must be a boolean");
    }

    private static int integer(Object value) {
        if (!(value instanceof Edn.Number number))
            throw new IllegalArgumentException("rule arguments must be nonnegative integers");
        String text = number.text();
        if (text.endsWith("N"))
            text = text.substring(0, text.length() - 1);
        boolean negative = text.startsWith("-");
        if (negative || text.startsWith("+"))
            text = text.substring(1);
        int radix = 10;
        int separator = Math.max(text.indexOf('r'), text.indexOf('R'));
        if (text.startsWith("0x") || text.startsWith("0X")) {
            radix = 16;
            text = text.substring(2);
        } else if (separator > 0) {
            radix = Integer.parseInt(text.substring(0, separator));
            if (radix < 2 || radix > 36)
                throw new IllegalArgumentException("integer radix must be between 2 and 36");
            text = text.substring(separator + 1);
        } else if (text.length() > 1 && text.charAt(0) == '0')
            radix = 8;
        if (text.isEmpty())
            throw new IllegalArgumentException("rule integer has no digits");
        int result = 0;
        for (int i = 0; i < text.length(); ++i) {
            int digit = Character.digit(text.charAt(i), radix);
            if (digit < 0 || result > (Integer.MAX_VALUE - digit) / radix)
                throw new IllegalArgumentException("rule argument is not an int-range integer");
            result = result * radix + digit;
        }
        if (negative && result != 0)
            throw new IllegalArgumentException("rule arguments must be nonnegative");
        return result;
    }


    private static List<Entry> sorted(Map<Selector, Entry> values) {
        List<Entry> result = new ArrayList<>(values.values());
        result.sort(ENTRY_ORDER);
        return result;
    }

    private static Map<Selector, Entry> buildDefaults() {
        Map<Selector, Entry> result = new LinkedHashMap<>();
        add(result, List.of(new Rule(Kind.INNER, 0, -1)),
                "bound-fn", "def", "defmacro", "defmethod", "defmulti", "defn", "defn-", "defonce",
                "deftest", "fdef", "fn", "use-fixtures", "ANY", "DELETE", "GET", "HEAD", "OPTIONS",
                "PATCH", "POST", "PUT", "context", "defroutes", "rfn");
        add(result, List.of(new Rule(Kind.BLOCK, 0, -1)),
                "alt!", "alt!!", "comment", "cond", "delay", "do", "finally", "future", "go",
                "thread", "try", "with-out-str");
        add(result, List.of(new Rule(Kind.BLOCK, 1, -1)),
                "binding", "case", "cond->", "cond->>", "defstruct", "doseq", "dotimes", "doto",
                "extend", "for", "go-loop", "if", "if-let", "if-not", "if-some", "let", "let*",
                "locking", "loop", "match", "ns", "struct-map", "testing", "when", "when-first",
                "when-let", "when-not", "when-some", "while", "with-local-vars", "with-open",
                "with-precision", "with-redefs", "let-routes");
        add(result, List.of(new Rule(Kind.BLOCK, 2, -1)), "are", "as->", "catch", "condp");
        add(result, List.of(new Rule(Kind.BLOCK, 1, -1), new Rule(Kind.INNER, 2, 0)), "letfn");
        add(result, List.of(new Rule(Kind.BLOCK, 1, -1), new Rule(Kind.INNER, 1, -1)),
                "defprotocol", "extend-protocol", "extend-type");
        add(result, List.of(new Rule(Kind.BLOCK, 2, -1), new Rule(Kind.INNER, 1, -1)),
                "defrecord", "deftype", "proxy");
        add(result, List.of(new Rule(Kind.INNER, 0, -1), new Rule(Kind.INNER, 1, -1)), "reify");
        for (String pattern : new String[] {"^def(?!ault)(?!late)(?!er)", "^with-"}) {
            Selector key = selector(new Edn.Tagged("re", pattern));
            result.put(key, new Entry(key, List.of(new Rule(Kind.INNER, 0, -1))));
        }
        return result;
    }

    private static void add(Map<Selector, Entry> target, List<Rule> rules, String... names) {
        for (String name : names) {
            Selector key = selector(new Edn.Symbol(name));
            target.put(key, new Entry(key, rules));
        }
    }
}
