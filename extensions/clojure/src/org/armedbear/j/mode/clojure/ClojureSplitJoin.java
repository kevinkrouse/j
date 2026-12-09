/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import org.armedbear.j.StructuralEditing.Operation;

/**
 * Pure planners for {@code splitSexp} and {@code joinSexp}. Each returns the
 * reader-span edit for a valid transform, or null when the caret is not at a
 * boundary the operation can use. The caller reparses the candidate in its
 * context before applying it.
 */
final class ClojureSplitJoin {
    private ClojureSplitJoin() {}

    static ClojureStructuralEdit plan(ClojureIndex index, int caret, Operation operation) {
        if (index == null || caret < 0 || caret >= index.length())
            return null;
        return switch (operation) {
            case SPLIT_SEXP -> split(index, caret);
            case JOIN_SEXP -> join(index, caret);
            default -> null;
        };
    }

    /**
     * Split a collection at a reader value boundary, duplicating its prefixes
     * onto the new right-hand collection, or split a string literal between
     * escapes. A caret inside any value cuts a token, a prefix operand, or a
     * nested form, so it is refused; a map must keep even entries on both sides.
     */
    private static ClojureStructuralEdit split(ClojureIndex index, int caret) {
        ClojureForms forms = index.logicalForms();
        ClojureForm parent = forms.containingCollection(caret);
        ClojureForms.Value containing = null;
        int leftValues = 0;
        ClojureForms.Cursor cursor = forms.cursor(parent);
        for (ClojureForms.Value value; (value = cursor.nextRaw()) != null;) {
            if (value.start() < caret && caret < value.end()) {
                containing = value;
                break;
            }
            if (value.start() >= caret)
                break;
            if (!value.complete())
                return null;
            if (!value.hasPrefix(ClojureTokenRole.DISCARD))
                ++leftValues;
        }
        if (containing != null)
            return splitString(containing, caret);
        if (parent.open() == null || parent.close() == null || !parent.isComplete())
            return null;
        // A reader conditional consumes its arguments positionally (feature, value, ...), so any
        // split changes which branch is selected or strands a feature keyword; a tag decorates the
        // whole form, and copying it onto both halves re-runs its read function. The same holds
        // one level down: splitting a branch's own collection changes the branch's arity.
        ClojureForm grand = parent.parent();
        if (ClojureWrapping.conditional(parent) || hasTag(parent)
                || grand != null && (ClojureWrapping.conditional(grand) || hasTag(grand)))
            return null;
        if (!plainPrefix(index, parent) || touchesComment(index, caret))
            return null;
        if (parent.delimiter() == '{' && !parent.isSetLiteral()
                && (parent.isOddMapEntries() || leftValues % 2 != 0))
            return null;
        String prefix = index.source().text(parent.start(), parent.open().start());
        // Move adjacent horizontal separators outside the split. Never move
        // a newline that terminates a comment, or indentation on another line.
        int begin = caret, end = caret;
        ClojureToken gap = index.tokenAt(caret);
        if (gap == null || gap.role() != ClojureTokenRole.WHITESPACE)
            gap = index.tokenEndingAt(caret);
        if (gap != null && gap.role() == ClojureTokenRole.WHITESPACE) {
            while (begin > gap.start() && horizontal(index.source().charAt(begin - 1)))
                --begin;
            while (end < gap.end() && horizontal(index.source().charAt(end)))
                ++end;
        }
        String separator = begin == end ? " " : index.source().text(begin, end);
        String replacement = parent.close().delimiter() + separator + prefix + parent.open().delimiter();
        return new ClojureStructuralEdit(begin, end, replacement, begin + 1 + separator.length());
    }

    /** Two literals whose decoded values concatenate to the original; escapes stay intact. */
    private static ClojureStructuralEdit splitString(ClojureForms.Value value, int caret) {
        ClojureToken token = value.token();
        if (token == null || token.role() != ClojureTokenRole.STRING || !value.complete())
            return null;
        if (token.isInvalid() || token.isProvisional())
            return null;
        if (value.start() != token.start())
            return null; // a reader prefix would decorate only the left half
        if (Character.isHighSurrogate(token.source().charAt(caret - 1))
                && Character.isLowSurrogate(token.source().charAt(caret)))
            return null;
        if (!ClojureStrings.escapeBoundaries(token, caret, caret))
            return null;
        return new ClojureStructuralEdit(caret, caret, "\" \"", caret + 2);
    }

    /**
     * Merge the values adjacent to the caret: same-kind collections with equal
     * prefixes, unprefixed strings, or unprefixed atoms. Whitespace alone may
     * separate the pair; a comment or any other token between them refuses.
     */
    private static ClojureStructuralEdit join(ClojureIndex index, int caret) {
        ClojureForms forms = index.logicalForms();
        ClojureForm parent = forms.containingCollection(caret);
        ClojureForms.Value left = null;
        ClojureForms.Value right = null;
        ClojureForms.Cursor cursor = forms.cursor(parent);
        for (ClojureForms.Value value; (value = cursor.nextRaw()) != null;) {
            if (value.end() <= caret)
                left = value;
            else if (value.start() >= caret) {
                right = value;
                break;
            } else
                return null; // the caret is inside a value
        }
        if (left == null || right == null || !left.complete() || !right.complete())
            return null;
        if (left.hasPrefix(ClojureTokenRole.DISCARD) || right.hasPrefix(ClojureTokenRole.DISCARD))
            return null;
        if (!gapIsWhitespace(index, left.end(), right.start()))
            return null;
        ClojureForm leftForm = left.form();
        ClojureForm rightForm = right.form();
        if (leftForm != null && rightForm != null)
            return joinCollections(index, left, right, leftForm, rightForm);
        if (leftForm != null || rightForm != null)
            return null; // mixed kinds
        ClojureToken first = left.token();
        ClojureToken second = right.token();
        if (first == null || second == null
                || left.start() != first.start() || right.start() != second.start())
            return null; // a reader prefix would be stranded or duplicated wrongly
        if (first.role() == ClojureTokenRole.STRING && second.role() == ClojureTokenRole.STRING) {
            if (first.isInvalid() || first.isProvisional() || second.isInvalid() || second.isProvisional())
                return null;
            return joinStrings(index.source(), first, second);
        }
        if (isAtom(first) && isAtom(second)) {
            // Joining can change lexical kind (e.g. a number into a symbol).
            // Include the next code unit: foo + 1 in `foo 1'x` must not eat 'x.
            int length = first.end() - first.start() + second.end() - second.start();
            int limit = Math.min(second.end() + 1, index.length());
            StringBuilder spelling = new StringBuilder(length + limit - second.end());
            index.source().appendTo(spelling, first.start(), first.end());
            index.source().appendTo(spelling, second.start(), limit);
            ClojureToken joined = ClojureReader.parse(spelling.toString()).tokenAt(0);
            if (joined == null || joined.end() != length || joined.isInvalid() || joined.isProvisional() || !isAtom(joined))
                return null;
            // Both boundary tokens intentionally change, not merely their gap.
            return new ClojureStructuralEdit(first.start(), second.end(), joined.text(), first.end());
        }
        return null;
    }

    private static ClojureStructuralEdit joinStrings(ClojureSource source, ClojureToken left, ClojureToken right) {
        int close = left.end() - 1, content = right.start() + 1;
        // A short octal escape at the end can absorb the first digit of the
        // right literal, or fail to terminate before a letter. Pad that escape
        // to three digits; an escaped backslash followed by digits is plain text.
        if (content < right.end() - 1 && !ClojureLexicon.isNumberTerminating(source.charAt(content))) {
            int digits = close;
            while (digits > left.start() + 1 && close - digits < 3
                    && ClojureLexicon.isOctalDigit(source.charAt(digits - 1)))
                --digits;
            int slash = digits;
            while (slash > left.start() + 1 && source.charAt(slash - 1) == '\\')
                --slash;
            if (((digits - slash) & 1) != 0 && digits < close && close - digits < 3) {
                String escaped = (close - digits == 1 ? "00" : "0") + source.text(digits, close);
                return new ClojureStructuralEdit(digits, content, escaped, digits + escaped.length());
            }
        }
        return new ClojureStructuralEdit(close, content, "", close);
    }

    private static ClojureStructuralEdit joinCollections(ClojureIndex index, ClojureForms.Value left,
            ClojureForms.Value right, ClojureForm leftForm, ClojureForm rightForm) {
        if (leftForm.delimiter() != rightForm.delimiter()
                || leftForm.isSetLiteral() != rightForm.isSetLiteral())
            return null;
        if (!plainPrefix(index, leftForm) || !plainPrefix(index, rightForm)
                || !prefixText(index, left).equals(prefixText(index, right)))
            return null;
        if (leftForm.delimiter() == '{' && !leftForm.isSetLiteral()
                && (leftForm.isOddMapEntries() || rightForm.isOddMapEntries()))
            return null;
        // The left prefix survives and now decorates the merged collection, so
        // only the closer, the gap, and the right opener (with its equal prefix) go.
        int begin = leftForm.close().start();
        boolean emptySide = begin == leftForm.open().end() || rightForm.open().end() == rightForm.close().start();
        String separator = emptySide ? "" : left.end() == right.start() ? " "
                : index.source().text(left.end(), right.start());
        return new ClojureStructuralEdit(begin, rightForm.open().end(), separator, begin + separator.length());
    }

    private static boolean horizontal(char c) {
        return c == ' ' || c == '\t' || c == ',';
    }

    private static boolean touchesComment(ClojureIndex index, int caret) {
        ClojureToken at = index.tokenAt(caret), previous = index.tokenEndingAt(caret);
        return at != null && at.role() == ClojureTokenRole.COMMENT && at.start() < caret
                || previous != null && previous.role() == ClojureTokenRole.COMMENT;
    }

    /** Never duplicate or erase unrelated discarded source or a prefix's comment. */
    private static boolean plainPrefix(ClojureIndex index, ClojureForm form) {
        if (form.prefixes().isEmpty())
            return true;
        for (int i = form.prefixes().getFirst().index(); i < form.open().index(); ++i) {
            ClojureTokenRole role = index.tokens().get(i).role();
            if (role == ClojureTokenRole.COMMENT || role == ClojureTokenRole.DISCARD)
                return false;
        }
        return true;
    }

    private static boolean hasTag(ClojureForm form) {
        for (ClojureToken prefix : form.prefixes())
            if (prefix.role() == ClojureTokenRole.TAG)
                return true;
        return false;
    }

    private static String prefixText(ClojureIndex index, ClojureForms.Value value) {
        return index.source().text(value.start(), value.token().start());
    }

    private static boolean gapIsWhitespace(ClojureIndex index, int begin, int end) {
        for (ClojureToken token = index.tokenAt(begin); token != null && token.start() < end;
                token = index.tokenAt(token.end()))
            if (token.role() != ClojureTokenRole.WHITESPACE)
                return false;
        return true;
    }

    /** Atoms whose raw concatenation is one token; character literals are not. */
    private static boolean isAtom(ClojureToken token) {
        return switch (token.role()) {
            case SYMBOL, QUALIFIED_SYMBOL, KEYWORD, NUMBER, BOOLEAN, NIL, ARG -> true;
            default -> false;
        };
    }
}
