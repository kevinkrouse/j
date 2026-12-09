/*
 * Edn.java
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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Immutable EDN data; tags never invoke reader functions or evaluate code. */
public final class Edn {
    public record Symbol(String name) {
    }

    /** A keyword without its leading colon; qualification preserved. */
    public record Keyword(String name) {
    }

    /** Preserve spelling so schemas can choose their own numeric ranges. */
    public record Number(String text) {
    }

    public record Tagged(String tag, Object value) {
    }

    private Edn() {
    }

    /**
     * Read exactly one non-discard root value as immutable data.
     *
     * @throws IllegalArgumentException on reader errors, incomplete input,
     *         rejected constructs, or duplicate map/set keys
     */
    public static Object read(String text) {
        return decode(ClojureReader.parse(text));
    }

    static Object decode(ClojureIndex index) {
        return decode(index, false);
    }

    /** cljfmt's validated inert metadata must not relax ordinary EDN decoding. */
    static Object decode(ClojureIndex index, boolean ignoreMetadata) {
        if (index.hasErrors())
            throw new IllegalArgumentException("EDN input contains reader errors");
        if (!index.isInputComplete())
            throw new IllegalArgumentException("EDN input is incomplete");
        ClojureForms forms = index.logicalForms();
        List<ClojureForms.Value> roots = forms.values(index.root());
        if (roots.size() != 1)
            throw new IllegalArgumentException(
                    "EDN input must hold exactly one root value, found " + roots.size());
        // Preorder formIndex: reverse order converts every child before its parent.
        Object[] cache = new Object[index.forms().size()];
        List<ClojureForm> all = index.forms();
        for (int i = all.size() - 1; i >= 1; --i) {
            ClojureForm form = all.get(i);
            if (form.isDiscarded() || form.isMetadataDescriptor() && !ignoreMetadata)
                continue;
            cache[form.formIndex()] = collection(forms, form, cache, ignoreMetadata);
        }
        return value(roots.get(0), cache, ignoreMetadata);
    }

    private static Object collection(ClojureForms forms, ClojureForm form, Object[] cache, boolean ignoreMetadata) {
        List<ClojureForms.Value> children = forms.values(form);
        if (form.isSetLiteral()) {
            Set<Object> set = new LinkedHashSet<>();
            for (ClojureForms.Value child : children) {
                if (!set.add(value(child, cache, ignoreMetadata)))
                    throw new IllegalArgumentException("Duplicate set entry at offset "
                            + child.start() + " (span " + child.start() + ".." + child.end() + ")");
            }
            return Collections.unmodifiableSet(set);
        }
        if (form.delimiter() == '{') {
            if (form.isOddMapEntries())
                throw new IllegalArgumentException("Map with an odd number of entries at offset "
                        + form.start() + " (span " + form.start() + ".." + form.end() + ")");
            Map<Object, Object> map = new LinkedHashMap<>();
            for (int i = 0; i + 1 < children.size(); i += 2) {
                ClojureForms.Value key = children.get(i);
                Object mapped = value(key, cache, ignoreMetadata);
                if (map.containsKey(mapped))
                    throw new IllegalArgumentException("Duplicate map key at offset "
                            + key.start() + " (span " + key.start() + ".." + key.end() + ")");
                map.put(mapped, value(children.get(i + 1), cache, ignoreMetadata));
            }
            return Collections.unmodifiableMap(map);
        }
        // Lists and vectors share ordered-sequence equality.
        List<Object> list = new ArrayList<>(children.size());
        for (ClojureForms.Value child : children)
            list.add(value(child, cache, ignoreMetadata));
        return Collections.unmodifiableList(list);
    }

    private static Object value(ClojureForms.Value value, Object[] cache, boolean ignoreMetadata) {
        Object base = raw(value, cache, ignoreMetadata);
        ClojureForm form = value.form();
        List<ClojureToken> prefixes = form != null ? form.prefixes() : tokenPrefixes(value);
        // Prefixes are stored outermost first.
        for (int i = prefixes.size() - 1; i >= 0; --i) {
            ClojureToken prefix = prefixes.get(i);
            switch (prefix.role()) {
                case SET_LITERAL:
                    // The bottom-up collection pass already built the set.
                    break;
                case METADATA:
                    if (!ignoreMetadata)
                        throw reject(value, "METADATA prefix");
                    break;
                case TAG:
                    base = new Tagged(tagName(prefix), base);
                    break;
                case NAMESPACED_MAP:
                    base = qualifyMap(base, prefix.text().substring(2), prefix);
                    break;
                default:
                    throw reject(value, prefix.role() + " prefix");
            }
        }
        return base;
    }

    private static List<ClojureToken> tokenPrefixes(ClojureForms.Value value) {
        ClojureToken token = value.token();
        return token == null ? List.of() : token.prefixes();
    }

    private static Object raw(ClojureForms.Value value, Object[] cache, boolean ignoreMetadata) {
        ClojureForm form = value.form();
        if (form == null)
            return atom(value);
        if (form.isDiscarded() || form.isMetadataDescriptor() && !ignoreMetadata)
            throw reject(value, "discarded or descriptor-only value");
        return cache[form.formIndex()];
    }

    static Object atom(ClojureForms.Value value) {
        ClojureToken token = value.token();
        if (token == null)
            throw reject(value, "empty value");
        switch (token.role()) {
            case STRING:
                return ClojureStrings.decodeLiteral(token);
            case CHARACTER:
                return ClojureStrings.decodeCharacter(token);
            case NUMBER:
                return new Number(value.atomText());
            case BOOLEAN:
                return Boolean.valueOf(value.atomText());
            case NIL:
                return null;
            case SYMBOL:
            case QUALIFIED_SYMBOL:
            case ARG:
                return new Symbol(value.atomText());
            case KEYWORD: {
                String text = value.atomText();
                if (text.startsWith("::"))
                    throw reject(value, "auto-resolved keyword '" + text + "'");
                return new Keyword(text.substring(1));
            }
            default:
                throw reject(value, token.role() + " literal");
        }
    }

    static String tagName(ClojureToken token) {
        String text = token.text();
        int i = 1;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == ';') {
                while (i < text.length() && text.charAt(i) != '\n' && text.charAt(i) != '\r')
                    ++i;
            }
            else if (c == '#' && i + 1 < text.length() && text.charAt(i + 1) == '!') {
                while (i < text.length() && text.charAt(i) != '\n' && text.charAt(i) != '\r')
                    ++i;
            }
            else if (c == ',' || Character.isWhitespace(c)) {
                ++i;
            }
            else {
                break;
            }
        }
        return text.substring(i);
    }

    private static Object qualifyMap(Object data, String namespace, ClojureToken prefix) {
        if (namespace.startsWith(":"))
            throw reject(prefix.start(), prefix.end(), "auto-resolved namespace");
        if (!(data instanceof Map<?, ?> map))
            throw reject(prefix.start(), prefix.end(),
                    "namespaced-map prefix '" + namespace + "' over a non-map");
        Map<Object, Object> qualified = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object key = qualifyMapKey(entry.getKey(), namespace);
            if (qualified.containsKey(key))
                throw reject(prefix.start(), prefix.end(),
                        "namespaced-map key collision for '" + key + "'");
            qualified.put(key, entry.getValue());
        }
        return Collections.unmodifiableMap(qualified);
    }

    static Object qualifyMapKey(Object key, String namespace) {
        if (key instanceof Symbol symbol) {
            String name = qualify(symbol.name(), namespace);
            return name == symbol.name() ? key : new Symbol(name);
        }
        if (key instanceof Keyword keyword) {
            String name = qualify(keyword.name(), namespace);
            return name == keyword.name() ? key : new Keyword(name);
        }
        return key;
    }

    private static String qualify(String name, String namespace) {
        if (name.startsWith("_/"))
            return name.substring(2);
        if (ClojureLexicon.unqualifiedStart(name, 0, name.length()) != 0)
            return name;
        return namespace + "/" + name;
    }

    private static IllegalArgumentException reject(ClojureForms.Value value, String what) {
        return reject(value.start(), value.end(), what);
    }

    private static IllegalArgumentException reject(int start, int end, String what) {
        return new IllegalArgumentException("EDN rejects " + what + " at offset "
                + start + " (span " + start + ".." + end + ")");
    }
}
