/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

final class ClojureWrapping {
    /** A wrap's text, or why it is refused. */
    sealed interface Prepared permits Result, Refusal {}

    /** The opener is text's first prefixLength characters; a head space, if any, follows it before the content. */
    record Result(String text, int prefixLength, int contentLength) implements Prepared {}

    record Refusal(String reason) implements Prepared {}

    static final Refusal NOT_A_BOUNDARY = new Refusal("Selection is not a complete reader or literal boundary");
    static final Refusal ODD_MAP = new Refusal("Wrapping in {} would make a map with an odd number of forms");

    private ClojureWrapping() {}

    /**
     * The wrap of begin..end in opener and closer. allowOddMap accepts a new
     * map with an odd number of forms, as when the caret is left in it to
     * type the missing key or value; nothing else may become invalid.
     * headSpace puts a space after the opener; the result's text includes it,
     * so every check sees the replacement as it will be.
     */
    static Prepared prepare(ClojureIndex index, int begin, int end, char opener, char closer, boolean allowOddMap,
            boolean headSpace) {
        if (begin < 0 || begin >= end || end > index.length())
            return NOT_A_BOUNDARY;
        ClojureToken first = index.tokenAt(begin), last = index.tokenAt(end - 1);
        if (first == null || last == null)
            return NOT_A_BOUNDARY;
        boolean same = first.start() == last.start() && first.end() == last.end();
        if (same && first.role() == ClojureTokenRole.COMMENT && begin >= commentBody(index, first)) {
            Result result = spaced(literal(index.source().text(begin, end), opener, closer), headSpace);
            return sameLiteralExtent(index, first, begin, end, result) ? result : NOT_A_BOUNDARY;
        }
        if (same && first.role() == ClojureTokenRole.STRING
                && begin > first.start() && end < first.end()) {
            if (first.isInvalid() || first.isProvisional() || !ClojureStrings.escapeBoundaries(first, begin, end))
                return NOT_A_BOUNDARY;
            String selected = index.source().text(begin, end);
            Result result = spaced(opener == '"' && closer == '"'
                    ? new Result("\\\"" + selected + "\\\"", 2, selected.length())
                    : literal(selected, opener, closer), headSpace);
            if (!sameLiteralExtent(index, first, begin, end, result))
                return NOT_A_BOUNDARY;
            // The wrapped string is a new value: an enclosing map or set can gain a duplicate.
            ClojureForm scope = outermostMapAncestor(index.formAt(first.start()));
            if (scope != null) {
                int scopeBegin = scope.start();
                ClojureIndex candidate = ClojureReader.parse(
                        candidate(index, scopeBegin, scope.end(), begin, end, result.text()));
                if (!ClojureStructuralValidation.distinctEntries(index, candidate, scopeBegin, begin, end,
                        result.text().length()))
                    return NOT_A_BOUNDARY;
            }
            return result;
        }
        if (!boundary(index, begin) || !boundary(index, end) || last.role() == ClojureTokenRole.COMMENT)
            return NOT_A_BOUNDARY;
        ClojureToken preceding = index.tokenAt(begin);
        if (preceding.start() == begin)
            preceding = index.tokenEndingAt(begin);
        while (preceding != null && preceding.role() == ClojureTokenRole.WHITESPACE)
            preceding = index.tokenEndingAt(preceding.start());
        ClojureForms forms = index.logicalForms();
        // Edits retain physical ownership; only motions hide discarded forms.
        ClojureForm parent = index.formAt(begin);
        while (parent != null && (parent.open() == null || parent.open().start() >= begin))
            parent = parent.parent();
        if (parent == null)
            parent = index.root();
        int limit = parent.close() == null ? parent.end() : parent.close().start();
        if (end > limit || !forms.validSpan(begin, end))
            return NOT_A_BOUNDARY;
        ClojureForms.Cursor values = forms.cursor(parent);
        int contextBegin = begin, pendingBegin = begin;
        for (ClojureForms.Value value; (value = values.nextRaw()) != null;) {
            if (value.start() < end && value.end() > begin
                    && (value.start() < begin || value.end() > end || !value.complete()))
                return NOT_A_BOUNDARY;
            if (value.start() < begin) {
                contextBegin = value.start();
                if (!value.complete())
                    pendingBegin = Math.min(pendingBegin, value.start());
            }
        }
        contextBegin = Math.min(contextBegin, pendingBegin);
        if (!preservesSplicedMapParity(forms, parent, begin, end, opener))
            return NOT_A_BOUNDARY;
        String selected = index.source().text(begin, end);
        Result result;
        if (opener == '"' && closer == '"') {
            String encoded = ClojureStrings.encodeSourceLiteral(selected);
            result = new Result(encoded, 1, encoded.length() - 2);
        } else {
            result = literal(selected, opener, closer);
        }
        result = spaced(result, headSpace);
        // A splice branch list is valid only inside a collection, so parse it in its enclosing one.
        ClojureForm scope = parent;
        for (ClojureToken prefix : parent.prefixes())
            if (prefix.role() == ClojureTokenRole.READER_CONDITION_SPLICE
                    && parent.parent() != null && parent.parent().open() != null)
                scope = parent.parent();
        // The wrap changes the identity of every collection containing it, so an enclosing
        // map or set can gain a duplicate entry even when the wrapped value sits in a nested
        // collection. Reparse through the outermost live complete map/set ancestor so the
        // entry check below sees every collection whose entries the wrap can collide.
        ClojureForm widened = outermostMapAncestor(parent.isDiscarded() ? null : scope.parent());
        if (widened != null)
            scope = widened;
        int scopeBegin = scope.open() == null ? begin : scope.start();
        int scopeEnd = scope.open() == null ? end : scope.end();
        if (scope.open() == null && preceding != null)
            // Top-level pending prefixes and comments before the opener must be reparsed with it.
            scopeBegin = Math.min(contextBegin, preceding.start());
        ClojureIndex candidate = ClojureReader.parse(candidate(index, scopeBegin, scopeEnd, begin, end, result.text()));
        // Discards owned outside the reparsed scope are invisible there; compare with the reparsed parent.
        ClojureForm reparsed = parent.open() == null ? null : candidate.formAt(parent.open().start() - scopeBegin);
        if (!ownsWrapper(candidate, begin - scopeBegin, opener, reparsed != null && reparsed.isDiscarded()))
            return NOT_A_BOUNDARY;
        if (!ClojureStructuralValidation.distinctEntries(index, candidate, scopeBegin, begin, end, result.text().length()))
            return NOT_A_BOUNDARY;
        if (candidate.isInputComplete() && !candidate.hasErrors())
            return result;
        // The wrapper's opener ends its prefix.
        ClojureForm wrapper = candidate.formAt(begin - scopeBegin + result.prefixLength() - 1);
        ClojureForm tolerated = null;
        if (wrapper != null && wrapper.open() != null && wrapper.isOddMapEntries()) {
            if (!allowOddMap || !wrapper.isComplete() || wrapper.isError())
                return ODD_MAP;
            tolerated = wrapper;
        }
        return preservesConditionalOperands(parent, forms, begin, end, opener)
                && preservesDefects(index, candidate, scopeBegin, begin, end, result.text().length(), tolerated)
                ? result : NOT_A_BOUNDARY;
    }

    /** The wrapper must be a new unprefixed value: no pending prefix, dispatch or comment may absorb it. */
    private static boolean ownsWrapper(ClojureIndex candidate, int at, char opener, boolean discarded) {
        // A waiting `^` takes its descriptor without decorating it, so prefix operands are checked directly.
        for (ClojureToken token : candidate.tokens())
            if (token.role().isPrefix()
                    && (token.operandStart() == at || token.descriptorStart() == at || token.targetStart() == at))
                return false;
        if (opener == '"') {
            ClojureToken token = candidate.tokenAt(at);
            return token != null && token.start() == at && token.role() == ClojureTokenRole.STRING
                    && token.prefixes().isEmpty() && token.isDiscarded() == discarded;
        }
        ClojureForm form = candidate.formAt(at);
        return form != null && form.start() == at && form.open() != null && form.open().start() == at
                && form.prefixes().isEmpty() && form.isDiscarded() == discarded;
    }

    /** The outermost live complete map or set ancestor of {@code from}, or null. */
    private static ClojureForm outermostMapAncestor(ClojureForm from) {
        ClojureForm outermost = null;
        for (ClojureForm ancestor = from;
                ancestor != null && ancestor.open() != null && ancestor.isComplete() && !ancestor.isDiscarded();
                ancestor = ancestor.parent())
            if (ancestor.delimiter() == '{')
                outermost = ancestor;
        return outermost;
    }

    /**
     * The reader skips arity checks for a map or conditional receiving `#?@`. A wrap directly in such
     * a map must change its count evenly; other changes reaching these receivers have unknown counts.
     */
    private static boolean preservesSplicedMapParity(ClojureForms forms, ClojureForm parent, int begin, int end,
            char opener) {
        if (opener == '{')
            for (ClojureForms.Value value : forms.values(parent))
                if (value.start() >= begin && value.end() <= end
                        && value.hasPrefix(ClojureTokenRole.READER_CONDITION_SPLICE))
                    return false;
        boolean throughConditional = false;
        for (ClojureForm form = parent; form != null && form.open() != null; form = form.parent()) {
            if (conditional(form) && containsSplice(forms, form))
                return false;
            if (form.delimiter() == '{' && !form.isSetLiteral() && containsSplice(forms, form)) {
                if (throughConditional)
                    return false;
                int selected = 0;
                for (ClojureForms.Value value : forms.values(form))
                    if (value.start() >= begin && value.end() <= end) {
                        if (value.hasPrefix(ClojureTokenRole.READER_CONDITION_SPLICE))
                            return false;
                        ++selected;
                    }
                return selected % 2 == 1;
            }
            // Outside conditionals a collection stays one value, absorbing its interior change.
            if (!conditional(form) && (form.parent() == null || !conditional(form.parent())))
                return true;
            throughConditional = true;
        }
        return true;
    }

    static boolean containsSplice(ClojureForms forms, ClojureForm form) {
        ClojureForms.Cursor values = forms.cursor(form);
        for (ClojureForms.Value value; (value = values.nextRaw()) != null;)
            if (value.hasPrefix(ClojureTokenRole.READER_CONDITION_SPLICE))
                return true;
        return false;
    }

    static boolean conditional(ClojureForm form) {
        for (ClojureToken prefix : form.prefixes())
            if (prefix.role() == ClojureTokenRole.READER_CONDITION
                    || prefix.role() == ClojureTokenRole.READER_CONDITION_SPLICE)
                return true;
        return false;
    }

    private static boolean preservesConditionalOperands(ClojureForm parent, ClojureForms forms,
            int begin, int end, char opener) {
        for (ClojureToken prefix : parent.prefixes()) {
            if (!prefix.isInvalid() || prefix.role() != ClojureTokenRole.READER_CONDITION
                    && prefix.role() != ClojureTokenRole.READER_CONDITION_SPLICE)
                continue;
            // One invalid prefix can hide a second arity or operand error in the reader's state bit.
            var arguments = forms.values(parent);
            int before = 0, selected = 0;
            for (ClojureForms.Value value : arguments) {
                if (value.end() <= begin)
                    ++before;
                else if (value.start() >= begin && value.end() <= end)
                    ++selected;
            }
            // An even-width wrap shifts later branches between feature and value positions.
            if (before % 2 == 0 || selected % 2 == 0 && (before + selected < arguments.size() || arguments.size() % 2 == 0)
                    || prefix.role() == ClojureTokenRole.READER_CONDITION_SPLICE && opener != '(' && opener != '[')
                return false;
        }
        return true;
    }

    private static int commentBody(ClojureIndex index, ClojureToken comment) {
        ClojureSource source = index.source();
        int offset = comment.start();
        if (source.charAt(offset) == '#')
            return offset + 2;
        while (offset < comment.end() && source.charAt(offset) == ';')
            ++offset;
        return offset;
    }

    private static boolean preservesDefects(ClojureIndex original, ClojureIndex candidate,
            int scopeBegin, int begin, int end, int inserted, ClojureForm tolerated) {
        // Existing defects must retain their source owners, not merely their total count.
        for (ClojureToken token : candidate.tokens()) {
            boolean stray = token.role() == ClojureTokenRole.CLOSE && strayCloser(candidate, token);
            if (!token.isInvalid() && !token.isProvisional() && !stray)
                continue;
            int start = originalOffset(token.start(), scopeBegin, begin, end, inserted);
            int finish = originalOffset(token.end(), scopeBegin, begin, end, inserted);
            ClojureToken prior = start < 0 ? null : original.tokenAt(start);
            if (prior == null || prior.start() != start || prior.end() != finish
                    || prior.role() != token.role() || prior.state() != token.state()
                    || stray && !strayCloser(original, prior))
                return false;
        }
        for (ClojureForm form : candidate.forms()) {
            if (form.open() == null || form.isComplete() && !form.isOddMapEntries() || form == tolerated)
                continue;
            int opening = originalOffset(form.open().start(), scopeBegin, begin, end, inserted);
            ClojureForm prior = opening < 0 ? null : original.formAt(opening);
            if (prior == null || prior.open() == null || prior.open().start() != opening
                    || prior.delimiter() != form.delimiter()
                    || form.isError() && !prior.isError() || form.isIncomplete() && !prior.isIncomplete()
                    || form.isOddMapEntries() && !prior.isOddMapEntries())
                return false;
            if (form.close() == null) {
                if (prior.close() != null)
                    return false;
            } else if (prior.close() == null || prior.close().start()
                    != originalOffset(form.close().start(), scopeBegin, begin, end, inserted)) {
                return false;
            }
        }
        return true;
    }

    private static boolean strayCloser(ClojureIndex index, ClojureToken token) {
        ClojureForm owner = index.formAt(token.start());
        return owner == null || owner.close() == null || owner.close().start() != token.start();
    }

    private static int originalOffset(int offset, int scopeBegin, int begin, int end, int inserted) {
        int absolute = scopeBegin + offset;
        if (absolute <= begin)
            return absolute;
        return absolute >= begin + inserted ? absolute - inserted + end - begin : -1;
    }

    private static Result literal(String selected, char opener, char closer) {
        return new Result(new StringBuilder(selected.length() + 2).append(opener).append(selected).append(closer).toString(),
                1, selected.length());
    }

    private static Result spaced(Result result, boolean headSpace) {
        if (!headSpace)
            return result;
        String text = result.text();
        return new Result(text.substring(0, result.prefixLength()) + " " + text.substring(result.prefixLength()),
                result.prefixLength(), result.contentLength());
    }

    private static boolean boundary(ClojureIndex index, int offset) {
        ClojureToken token = index.tokenAt(offset);
        return token == null || token.start() == offset || token.role() == ClojureTokenRole.WHITESPACE;
    }

    private static boolean sameLiteralExtent(ClojureIndex index, ClojureToken original,
            int begin, int end, Result replacement) {
        String source = candidate(index, original.start(), original.end(), begin, end, replacement.text());
        ClojureIndex candidate = ClojureReader.parse(source);
        ClojureToken token = candidate.tokenAt(0);
        return token != null && token.role() == original.role() && token.end() == source.length()
                && !token.isInvalid() && !token.isProvisional() && !candidate.hasErrors();
    }

    private static String candidate(ClojureIndex index, int scopeBegin, int scopeEnd,
            int begin, int end, String replacement) {
        StringBuilder source = new StringBuilder(scopeEnd - scopeBegin + replacement.length() - (end - begin));
        index.source().appendTo(source, scopeBegin, begin).append(replacement);
        return index.source().appendTo(source, end, scopeEnd).toString();
    }
}
