/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import java.util.ArrayDeque;
import java.util.List;

final class ClojureStructuralDeletion {
    record Decision(int begin, int end, String refusal) {
        Decision(int begin, int end) { this(begin, end, null); }
    }
    private record Pairs(boolean balanced, int opener, int closer, boolean crossesSelection) {}
    private static final Pairs UNBALANCED = new Pairs(false, -1, -1, false);

    private ClojureStructuralDeletion() {}

    static Decision decide(ClojureIndex index, int caret, int anchor, boolean backward,
            boolean strict, boolean provisional) {
        if (anchor >= 0)
            return selection(index, Math.min(caret, anchor), Math.max(caret, anchor), strict);
        int target = backward ? caret - 1 : caret;
        ClojureToken token = index.tokenAt(target);
        if (token == null)
            return null;
        if (token.role() == ClojureTokenRole.CHARACTER && (target == token.start() || singleCharacterLiteral(token)))
            return new Decision(token.start(), token.end());
        if (!strict)
            return null;
        if (!delimiter(token, target)) {
            // Ordinary deletion may break the token around the target (an escape backslash,
            // a |symbol| bar), so reparse the enclosing form before allowing it, as core does.
            if (token.role() != ClojureTokenRole.STRING && token.role() != ClojureTokenRole.REGEX
                    && token.role() != ClojureTokenRole.SYMBOL && token.role() != ClojureTokenRole.QUALIFIED_SYMBOL
                    && token.role() != ClojureTokenRole.KEYWORD && token.role() != ClojureTokenRole.NUMBER)
                return null;
            return keepsToken(index, target) ? null
                    : new Decision(-1, -1, "Cannot delete part of a reader token; use a force deletion");
        }
        if (backward && provisional)
            return new Decision(target, target + 1);

        Pairs pairs = pairs(index, scope(index, target), token, target, -1, -1);
        if (!pairs.balanced() || pairs.opener() < 0) {
            // A lone delimiter inside a discarded datum would corrupt it; the whole-form
            // removal below is safe because it takes the discard prefix with the form.
            if (token.isDiscarded())
                return new Decision(-1, -1, "Use a force deletion to change a delimiter within a discarded datum");
            return new Decision(target, target + 1);
        }
        if (pairs.opener() < caret && caret <= pairs.closer() && empty(index, pairs, literal(token))) {
            ClojureForm form = literal(token) ? null : index.formAt(pairs.opener());
            List<ClojureToken> prefixes = form == null ? token.prefixes() : form.prefixes();
            int start = form == null ? token.start() : form.start();
            if (!prefixes.isEmpty()) {
                start = prefixes.getFirst().start();
                if (hasInterveningSource(index, start, pairs.opener(), prefixes))
                    return new Decision(-1, -1, "Empty form has a comment or discarded datum between its prefixes");
            }
            // Removing a form inside a discarded datum would corrupt it; removing the
            // discard's own construct is safe because the removal takes the prefix too.
            if (token.isDiscarded()
                    && (prefixes.isEmpty() || prefixes.getFirst().role() != ClojureTokenRole.DISCARD))
                return new Decision(-1, -1, "Use a force deletion to change a delimiter within a discarded datum");
            // A metadata descriptor carries no prefixes, and nothing outside a discard decorates
            // its operand: deleting the empty form would strand the prefix that reads it.
            ClojureToken preceding = index.tokenEndingAt(start);
            while (preceding != null && preceding.isTrivia())
                preceding = index.tokenEndingAt(preceding.start());
            if (preceding != null && preceding.isPrefix())
                return new Decision(-1, -1, "Deleting the empty form would strand a reader prefix");
            return new Decision(start, pairs.closer() + 1);
        }
        return new Decision(-1, -1, "Matched delimiter; use a structural command or force deletion");
    }

    /** Whether deleting one character at {@code target} keeps the enclosing form readable. */
    private static boolean keepsToken(ClojureIndex index, int target) {
        ClojureForm root = scope(index, target);
        if (root == null)
            return true;
        ClojureSource source = index.source();
        String candidate = source.text(root.start(), target) + source.text(target + 1, root.end());
        ClojureIndex revised = ClojureReader.parse(candidate);
        return revised.isInputComplete() && !revised.hasErrors();
    }

    private static boolean hasInterveningSource(ClojureIndex index, int start, int opener, List<ClojureToken> prefixes) {
        for (ClojureToken token = index.tokenAt(start); token != null && token.start() < opener;
                token = index.tokenStartingAt(token.end())) {
            if (token.role() == ClojureTokenRole.COMMENT)
                return true;
            if (token.role() == ClojureTokenRole.DISCARD) {
                boolean owned = false;
                for (ClojureToken prefix : prefixes)
                    owned |= prefix.index() == token.index();
                if (!owned)
                    return true;
            }
        }
        return false;
    }

    private static Decision selection(ClojureIndex index, int begin, int end, boolean strict) {
        if (begin == end)
            return null;
        ClojureToken first = index.tokenAt(begin), last = index.tokenAt(end);
        int start = characterInterior(first, begin) ? first.start() : begin;
        int finish = characterInterior(last, end) ? last.end() : end;
        if (strict) {
            // Only scopes intersecting a selection endpoint can contain a split pair.
            ClojureForm left = scope(index, start), right = scope(index, finish - 1);
            if (crosses(index, left, start, start, finish)
                    || (left == null || right == null || left.formIndex() != right.formIndex())
                    && crosses(index, right, finish - 1, start, finish))
                return new Decision(-1, -1, "Selection splits a matched delimiter pair");
            for (ClojureForm form : index.forms())
                if (form.isDiscarded() && form.start() < finish && start < form.end()
                        && !(start <= form.start() && form.end() <= finish))
                    return new Decision(-1, -1, "Selection splits a discarded datum");
        }
        return strict || start != begin || finish != end ? new Decision(start, finish) : null;
    }

    private static boolean characterInterior(ClojureToken token, int at) {
        return token != null && token.role() == ClojureTokenRole.CHARACTER && token.containsOffset(at);
    }

    private static boolean singleCharacterLiteral(ClojureToken token) {
        int length = token.end() - token.start();
        return length == 2 || length == 3 && Character.isSurrogatePair(token.source().charAt(token.start() + 1),
                token.source().charAt(token.start() + 2));
    }

    private static boolean crosses(ClojureIndex index, ClojureForm root, int endpoint, int begin, int end) {
        if (root != null && begin <= root.start() && root.end() <= end)
            return false;
        Pairs pairs = pairs(index, root, index.tokenAt(endpoint), -1, begin, end);
        return pairs.balanced() && pairs.crossesSelection();
    }

    private static ClojureForm scope(ClojureIndex index, int offset) {
        ClojureForm inner = index.formAt(offset), root = inner;
        if (root == null)
            return null;
        for (ClojureForm parent = root.parent(); parent != null && parent.open() != null; parent = root.parent())
            root = parent;
        if (root.isComplete())
            return root;
        // A complete form beginning at column zero is a recovery boundary inside an unfinished form.
        ClojureForm recovered = root;
        for (ClojureForm candidate = inner; candidate.formIndex() != root.formIndex(); candidate = candidate.parent())
            if (candidate.isComplete() && candidate.start() > 0 && index.source().charAt(candidate.start() - 1) == '\n')
                recovered = candidate;
        return recovered;
    }

    private static boolean literal(ClojureToken token) {
        return token != null && (token.role() == ClojureTokenRole.STRING || token.role() == ClojureTokenRole.REGEX);
    }

    private static int quote(ClojureToken token) {
        return token.start() + (token.role() == ClojureTokenRole.REGEX ? 1 : 0);
    }

    private static boolean delimiter(ClojureToken token, int target) {
        return switch (token.role()) {
            case OPEN, CLOSE -> target == token.start();
            case STRING, REGEX -> target == quote(token) || !token.isProvisional() && target == token.end() - 1;
            default -> false;
        };
    }

    private static boolean empty(ClojureIndex index, Pairs pairs, boolean string) {
        if (string)
            return pairs.opener() + 1 == pairs.closer();
        ClojureToken next = index.tokenStartingAt(pairs.opener() + 1);
        return pairs.opener() + 1 == pairs.closer() || next != null
                && next.role() == ClojureTokenRole.WHITESPACE && next.end() == pairs.closer();
    }

    private static Pairs pairs(ClojureIndex index, ClojureForm root, ClojureToken token, int target, int begin, int end) {
        if (root == null) {
            if (!literal(token) || token.isProvisional())
                return UNBALANCED;
            int open = quote(token), close = token.end() - 1;
            return new Pairs(true, open, close, crossed(open, close, begin, end));
        }
        if (!root.isComplete())
            return UNBALANCED;
        // Form state alone misses mismatches in descendants. This scan ignores map entry counts
        // and prefix operands: incremental deletion protects delimiters, not complete programs.
        ArrayDeque<ClojureToken> opens = new ArrayDeque<>();
        List<ClojureToken> tokens = index.tokens();
        int opener = -1, closer = -1;
        boolean crossing = false;
        for (int i = index.tokenAt(root.start()).index(); i <= root.close().index(); ++i) {
            ClojureToken next = tokens.get(i);
            int open, close;
            switch (next.role()) {
                case OPEN -> {
                    opens.push(next);
                    continue;
                }
                case CLOSE -> {
                    if (opens.isEmpty())
                        return UNBALANCED;
                    ClojureToken opening = opens.pop();
                    if (!matches(opening.delimiter(), next.delimiter()))
                        return UNBALANCED;
                    open = opening.start();
                    close = next.start();
                }
                case STRING, REGEX -> {
                    if (next.isProvisional())
                        return UNBALANCED;
                    open = quote(next);
                    close = next.end() - 1;
                }
                default -> { continue; }
            }
            if (target == open || target == close) {
                opener = open;
                closer = close;
            }
            crossing |= crossed(open, close, begin, end);
        }
        return opens.isEmpty() ? new Pairs(true, opener, closer, crossing) : UNBALANCED;
    }

    private static boolean crossed(int open, int close, int begin, int end) {
        return begin >= 0 && (begin <= open && open < end) != (begin <= close && close < end);
    }

    private static boolean matches(char open, char close) {
        return open == '(' && close == ')' || open == '[' && close == ']' || open == '{' && close == '}';
    }
}
