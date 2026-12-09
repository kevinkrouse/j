/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

final class ClojureStructuralValidation {
    private ClojureStructuralValidation() {}

    static boolean accepts(ClojureIndex index, ClojureStructuralEdit edit) {
        int begin = edit.begin(), end = edit.end();
        ClojureForm first = outermost(index.formAt(begin));
        ClojureForm last = outermost(index.formAt(Math.max(begin, end - 1)));
        int scopeStart = begin, scopeEnd = end;
        if (first != null && last != null && first.formIndex() == last.formIndex()
                && first.start() < begin && end < first.end()) {
            // Reparse the enclosing top-level form, not the whole file or an out-of-context child.
            scopeStart = first.start();
            scopeEnd = first.end();
        } else {
            // Edits at the root also need the values that touch the edited span, including their prefixes.
            ClojureForms.Cursor values = index.logicalForms().cursor(index.root());
            for (ClojureForms.Value value; (value = values.nextRaw()) != null;) {
                if (value.start() > end)
                    break;
                if (value.end() >= begin) {
                    scopeStart = Math.min(scopeStart, value.start());
                    scopeEnd = Math.max(scopeEnd, value.end());
                }
            }
        }
        if (!index.logicalForms().validSpan(scopeStart, scopeEnd))
            return false;
        String replacement = edit.replacement();
        ClojureSource source = index.source();
        StringBuilder candidate = new StringBuilder(scopeEnd - scopeStart - (end - begin) + replacement.length());
        source.appendTo(candidate, scopeStart, begin).append(replacement);
        source.appendTo(candidate, end, scopeEnd);
        ClojureIndex parsed = ClojureReader.parse(candidate.toString());
        if (!parsed.isInputComplete() || parsed.hasErrors())
            return false;

        int changedStart = begin - scopeStart, changedEnd = changedStart + replacement.length();
        if (!keepsTokenBoundary(index.tokenEndingAt(begin), parsed.tokenEndingAt(changedStart))
                || !keepsTokenBoundary(index.tokenStartingAt(end), parsed.tokenStartingAt(changedEnd)))
            return false;
        for (ClojureForm form : parsed.forms()) {
            if (form.isOddMapEntries())
                return false;
            // A stable nested collection still contributes one value to its parent in every dialect.
            if (affected(form, changedStart, changedEnd)
                    && (form.delimiter() == '{' && !form.isSetLiteral() || ClojureWrapping.conditional(form))
                    && ClojureWrapping.containsSplice(parsed.logicalForms(), form)
                    && !insideStableChild(parsed.logicalForms(), form, changedStart, changedEnd))
                return false;
        }
        return distinctEntries(index, parsed, scopeStart, begin, end, replacement.length());
    }

    private static boolean affected(ClojureForm form, int begin, int end) {
        return form.open() != null && form.start() < end && begin < form.end();
    }

    private static boolean insideStableChild(ClojureForms forms, ClojureForm parent, int begin, int end) {
        ClojureForms.Cursor children = forms.cursor(parent);
        for (ClojureForms.Value value; (value = children.nextRaw()) != null && value.start() <= begin;) {
            ClojureForm child = value.form();
            if (child != null && child.close() != null && child.open().end() <= begin && end <= child.close().start())
                return !ClojureWrapping.conditional(child);
        }
        return false;
    }

    /**
     * Whether the candidate's maps and sets hold only entries their originals held too. A
     * collision counts only when the edit introduced it: two entries that already lived in one
     * original map with the same qualification collided before, and the file's own defect is
     * not this edit's to refuse.
     */
    static boolean distinctEntries(ClojureIndex original, ClojureIndex parsed, int scopeBegin, int begin, int end,
            int replacementLength) {
        Candidate candidate = new Candidate(original, parsed, scopeBegin, begin, end, replacementLength);
        LiteralIds ids = null;
        for (ClojureForm form : parsed.forms()) {
            if (form.delimiter() != '{' || !affected(form, candidate.changedBegin(), candidate.changedEnd()))
                continue;
            if (ids == null)
                ids = new LiteralIds(parsed);
            if (!distinctEntries(parsed.logicalForms(), form, ids, candidate))
                return false;
        }
        return true;
    }

    /** Maps candidate offsets back to the snapshot the edit was built from. */
    private record Candidate(ClojureIndex original, ClojureIndex parsed, int scopeBegin, int begin, int end,
            int replacementLength) {
        int changedBegin() { return begin - scopeBegin; }
        int changedEnd() { return changedBegin() + replacementLength; }

        /** The original offset of candidate text outside the replacement, or null when the text is new. */
        private Integer originalOf(int position) {
            if (position < changedBegin())
                return position + scopeBegin;
            if (position >= changedEnd())
                return position + scopeBegin + (end - begin) - replacementLength;
            return null;
        }

        /** True unless both entries already collided in one original map with the same qualification. */
        private boolean collidesNow(ClojureForm map, ClojureForms.Value previous, ClojureForms.Value value) {
            // An entry the edit itself rewrote (a wrap that made it equal a sibling, a join that
            // merged it) is a new collision even though its start maps back cleanly.
            if (rewrote(previous) || rewrote(value))
                return true;
            Integer open = originalOf(map.open().start());
            Integer left = originalOf(previous.start());
            Integer right = originalOf(value.start());
            if (open == null || left == null || right == null)
                return true; // new text: the map, the opener's qualification, or an entry itself
            ClojureForm originalMap = original.formAt(open);
            if (originalMap == null || originalMap.open() == null || originalMap.open().start() != open)
                return true;
            if (left < originalMap.start() || originalMap.end() <= left
                    || right < originalMap.start() || originalMap.end() <= right)
                return true; // the entries came from different maps, which the edit merged
            return !original.source().text(originalMap.start(), originalMap.open().start())
                    .equals(parsed.source().text(map.start(), map.open().start()));
        }

        private boolean rewrote(ClojureForms.Value value) {
            return value.start() < changedEnd() && changedBegin() < value.end();
        }
    }

    private static boolean distinctEntries(ClojureForms forms, ClojureForm form, LiteralIds ids, Candidate candidate) {
        String namespace = mapNamespace(form);
        ClojureForms.Cursor entries = forms.cursor(form);
        var seen = new HashMap<Integer, ClojureForms.Value>();
        for (ClojureForms.Value value; (value = entries.next()) != null;) {
            if (!form.isSetLiteral()) {
                ClojureForms.Value mapped = entries.next();
                if (mapped == null || value.readerConditionalRole() != null || mapped.readerConditionalRole() != null)
                    return true; // Keys beyond a conditional are dialect dependent.
            }
            int key = ids.id(value, namespace);
            if (key <= 0)
                continue;
            ClojureForms.Value previous = seen.put(key, value);
            if (previous != null && candidate.collidesNow(form, previous, value))
                return false;
        }
        return true;
    }

    private static String mapNamespace(ClojureForm form) {
        for (ClojureToken prefix : form.prefixes())
            if (prefix.role() == ClojureTokenRole.NAMESPACED_MAP)
                return prefix.text().substring(2);
        return null;
    }

    /** Intern each literal by its atoms or immediate child IDs, never by recursive Java collections. */
    private static final class LiteralIds {
        private static final int UNKNOWN = -1;
        private final ClojureForms forms;
        private final List<ClojureForm> preorder;
        private final Map<Object, Integer> known = new HashMap<>();
        private int[] collections;

        LiteralIds(ClojureIndex index) {
            forms = index.logicalForms();
            preorder = index.forms();
        }

        int id(ClojureForms.Value value, String namespace) {
            ClojureForm form = value.form();
            if (form != null && value.complete()) {
                if (collections == null)
                    collections = new int[preorder.size()];
                int first = form.formIndex();
                if (collections[first] == 0) {
                    // Descendants follow their parent and open before its closing token.
                    int past = first + 1;
                    while (past < preorder.size() && preorder.get(past).open().start() < form.close().start())
                        ++past;
                    for (int i = past - 1; i >= first; --i)
                        if (collections[i] == 0)
                            collections[i] = collectionId(preorder.get(i));
                }
            }
            return cachedId(value, namespace);
        }

        private int cachedId(ClojureForms.Value value, String namespace) {
            if (!value.complete())
                return UNKNOWN;
            if (value.form() != null)
                return collections[value.form().formIndex()];
            ClojureToken token = value.token();
            if (!value.hasOnlyMetadataPrefixes() || token == null || token.isInvalid() || token.isProvisional())
                return UNKNOWN;
            return switch (token.role()) {
                case SYMBOL, QUALIFIED_SYMBOL, KEYWORD -> {
                    if (value.atomText().startsWith("::"))
                        yield UNKNOWN;
                    Object atom = Edn.atom(value);
                    yield intern(namespace == null ? atom : Edn.qualifyMapKey(atom, namespace));
                }
                case STRING, CHARACTER, BOOLEAN, NIL -> intern(Edn.atom(value));
                case NUMBER -> intern(numberIdentity(value.atomText()));
                default -> UNKNOWN;
            };
        }

        private int collectionId(ClojureForm form) {
            if (!form.isComplete() || form.isDiscarded() || form.isMetadataDescriptor())
                return UNKNOWN;
            for (ClojureToken prefix : form.prefixes()) {
                switch (prefix.role()) {
                    case METADATA, SET_LITERAL, NAMESPACED_MAP:
                        break;
                    default:
                        return UNKNOWN; // Read-time data, e.g. tags or automatic namespaces.
                }
            }
            ClojureForms.Cursor entries = forms.cursor(form);
            if (form.delimiter() == '{' && !form.isSetLiteral()) {
                String namespace = mapNamespace(form);
                var map = new HashMap<Integer, Integer>();
                for (ClojureForms.Value key; (key = entries.next()) != null;) {
                    ClojureForms.Value mapped = entries.next();
                    if (mapped == null)
                        return UNKNOWN;
                    int k = cachedId(key, namespace), v = cachedId(mapped, null);
                    if (k <= 0 || v <= 0 || map.put(k, v) != null)
                        return UNKNOWN;
                }
                return intern(map);
            }
            Collection<Integer> items = form.isSetLiteral() ? new HashSet<>() : new ArrayList<>();
            for (ClojureForms.Value value; (value = entries.next()) != null;) {
                int item = cachedId(value, null);
                if (item <= 0 || !items.add(item))
                    return UNKNOWN;
            }
            return intern(items); // Lists and vectors share sequential equality.
        }

        private int intern(Object key) {
            return known.computeIfAbsent(key, k -> known.size() + 1);
        }
    }

    private record Ratio(BigInteger numerator, BigInteger denominator) {}

    private static Object numberIdentity(String text) {
        try {
            if (text.equals("##NaN"))
                return new Object(); // NaN never equals another, even one spelled alike.
            if (text.equals("##Inf"))
                return Double.POSITIVE_INFINITY;
            if (text.equals("##-Inf"))
                return Double.NEGATIVE_INFINITY;
            int first = text.startsWith("-") || text.startsWith("+") ? 1 : 0;
            int end = text.length() - (text.endsWith("N") ? 1 : 0);
            if (text.startsWith("0x", first) || text.startsWith("0X", first))
                return signedInteger(text, first + 2, end, 16);
            int split = first;
            while (split < text.length() && text.charAt(split) >= '0' && text.charAt(split) <= '9')
                ++split;
            if (split == end && split > first) {
                int radix = end - first > 1 && text.charAt(first) == '0' ? 8 : 10;
                return signedInteger(text, first, end, radix);
            }
            switch (text.charAt(split)) {
                case 'r', 'R':
                    return signedInteger(text, split + 1, text.length(), Integer.parseInt(text, first, split, 10));
                case '/':
                    BigInteger numerator = new BigInteger(text.substring(0, split));
                    BigInteger denominator = new BigInteger(text.substring(split + 1));
                    BigInteger gcd = numerator.gcd(denominator);
                    denominator = denominator.divide(gcd);
                    numerator = numerator.divide(gcd);
                    return denominator.equals(BigInteger.ONE) ? numerator : new Ratio(numerator, denominator);
                case '.', 'e', 'E', 'M':
                    if (text.endsWith("M"))
                        return new BigDecimal(text.substring(0, text.length() - 1)).stripTrailingZeros();
                    double number = Double.parseDouble(text);
                    return number == 0.0 ? 0.0 : number;
                default:
                    break;
            }
        } catch (NumberFormatException | ArithmeticException unrepresentable) {
            // The lexer also accepts numbers beyond the Java runtime's scale limit.
        }
        return new Edn.Number(text);
    }

    private static BigInteger signedInteger(String text, int first, int end, int radix) {
        BigInteger integer = new BigInteger(text.substring(first, end), radix);
        return text.charAt(0) == '-' ? integer.negate() : integer;
    }

    private static boolean keepsTokenBoundary(ClojureToken original, ClojureToken adjacent) {
        return original == null || original.role() == ClojureTokenRole.WHITESPACE
                || adjacent != null && original.role() == adjacent.role()
                && original.end() - original.start() == adjacent.end() - adjacent.start();
    }

    private static ClojureForm outermost(ClojureForm form) {
        if (form == null)
            return null;
        for (ClojureForm parent = form.parent(); parent != null && parent.open() != null; parent = form.parent())
            form = parent;
        return form;
    }
}
