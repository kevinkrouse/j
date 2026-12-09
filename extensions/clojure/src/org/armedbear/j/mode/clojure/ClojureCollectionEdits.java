/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import org.armedbear.j.StructuralEditing.Operation;
import org.armedbear.j.mode.clojure.ClojureForms.Cursor;
import org.armedbear.j.mode.clojure.ClojureForms.Value;

/** Moves delimiters around whole reader values. Nothing here mutates the buffer. */
final class ClojureCollectionEdits {
    private ClojureCollectionEdits() {}

    static ClojureStructuralEdit plan(ClojureIndex index, int caret, Operation operation) {
        if (caret < 0 || caret > index.length())
            return null;
        ClojureForms forms = index.logicalForms();
        ClojureForm f = forms.containingCollection(caret);
        if (f.open() == null || !f.isComplete() || f.close() == null)
            return null;
        // A descriptor/discard nested inside a prefix is not a sibling of the decorated value.
        ClojureForm at = index.formAt(caret);
        if (at != null && at.formIndex() != f.formIndex() && at.open().start() < caret)
            return null;
        ClojureToken token = index.tokenAt(caret);
        if (operation == Operation.RAISE_SEXP && token != null && token.role() == ClojureTokenRole.COMMENT)
            return null;
        return switch (operation) {
            case SLURP_FORWARD, SLURP_BACKWARD -> slurp(index, f, caret, operation == Operation.SLURP_FORWARD);
            case BARF_FORWARD, BARF_BACKWARD -> barf(index, f, caret, operation == Operation.BARF_FORWARD);
            case RAISE_SEXP -> raise(index, f, caret);
            case SPLICE_SEXP, SPLICE_KILLING_FORWARD, SPLICE_KILLING_BACKWARD -> splice(index, f, caret, operation);
            default -> null;
        };
    }

    private static ClojureStructuralEdit slurp(ClojureIndex index, ClojureForm f, int caret, boolean forward) {
        Cursor siblings = index.logicalForms().cursor(f.parent());
        Value previous = null;
        for (Value v; (v = siblings.nextRaw()) != null; previous = v) {
            if (v.form() == null || v.form().formIndex() != f.formIndex())
                continue;
            Value adjacent = forward ? siblings.nextRaw() : previous;
            if (adjacent == null || !adjacent.complete())
                return null;
            return forward ? move(index, f.close().start(), f.end(), adjacent.end(), caret)
                    : move(index, v.start(), f.open().end(), adjacent.start(), caret);
        }
        return null;
    }

    private static ClojureStructuralEdit barf(ClojureIndex index, ClojureForm f, int caret, boolean forward) {
        Cursor children = index.logicalForms().cursor(f);
        Value first = children.nextRaw();
        if (first == null || !first.complete())
            return null;
        Value next = children.nextRaw();
        if (!forward) {
            // The prefix travels with the opener, never with the expelled first child.
            return move(index, f.start(), f.open().end(), next == null ? f.close().start() : next.start(), caret);
        }
        int beforeLast = f.open().end();
        Value last = first;
        while (next != null) {
            beforeLast = last.end();
            last = next;
            next = children.nextRaw();
        }
        return last.complete() ? move(index, f.close().start(), f.end(), beforeLast, caret) : null;
    }

    /** Relocate [from,to) to a boundary outside it, leaving the text it crosses in order. */
    private static ClojureStructuralEdit move(ClojureIndex index, int from, int to, int dest, int caret) {
        int begin = Math.min(from, dest), mid = dest < from ? from : to, end = Math.max(to, dest);
        // Before: A B. After: B A. Check every newly exposed token edge, including outer ones.
        String left = separator(index, begin, mid), seam = separator(index, end, begin), right = separator(index, mid, end);
        StringBuilder text = new StringBuilder(end - begin + left.length() + seam.length() + right.length());
        index.source().appendTo(text.append(left), mid, end);
        index.source().appendTo(text.append(seam), begin, mid).append(right);
        // Stick to the source text, rather than following the relocated delimiter.
        if (caret >= end)
            caret += left.length() + seam.length() + right.length();
        else if (caret > begin)
            caret += left.length() + (from < dest ? -(to - from) : to - from + seam.length());
        return new ClojureStructuralEdit(begin, end, text.toString(), caret);
    }

    private static ClojureStructuralEdit raise(ClojureIndex index, ClojureForm f, int caret) {
        Cursor children = index.logicalForms().cursor(f);
        Value selected = null;
        for (Value v; (v = children.nextRaw()) != null;) {
            if (v.end() == caret)
                selected = v;
            if (v.end() > caret) {
                if (selected == null || v.start() <= caret)
                    selected = v;
                break;
            }
        }
        if (selected == null || !selected.complete())
            return null;
        return retain(index, f, selected.start(), selected.end(), Math.clamp(caret, selected.start(), selected.end()));
    }

    private static ClojureStructuralEdit splice(ClojureIndex index, ClojureForm f, int caret, Operation op) {
        // The # of a bare set is part of its delimiter. Other prefixes need an operand.
        if (f.start() != f.open().start() && !(f.isSetLiteral() && f.prefixes().size() == 1
                && f.prefixes().getFirst().role() == ClojureTokenRole.SET_LITERAL))
            return null;
        int lo = f.open().end(), hi = f.close().start();
        if (op != Operation.SPLICE_SEXP) {
            ClojureToken token = index.tokenAt(caret);
            if (token != null && token.role() != ClojureTokenRole.WHITESPACE && token.containsOffset(caret))
                return null;
            Cursor children = index.logicalForms().cursor(f);
            for (Value v; (v = children.nextRaw()) != null && v.start() < caret;)
                if (caret < v.end())
                    return null; // even trivia between ^metadata and its target belongs to that value
            if (op == Operation.SPLICE_KILLING_FORWARD)
                hi = caret;
            else
                lo = caret;
        }
        return retain(index, f, lo, hi, caret);
    }

    private static ClojureStructuralEdit retain(ClojureIndex index, ClojureForm f, int lo, int hi, int caret) {
        if (lo == hi)
            return new ClojureStructuralEdit(f.start(), f.end(), separator(index, f.start(), f.end()), f.start());
        String left = separator(index, f.start(), lo), right = separator(index, hi, f.end());
        StringBuilder text = new StringBuilder(left.length() + hi - lo + right.length());
        index.source().appendTo(text.append(left), lo, hi).append(right);
        return new ClojureStructuralEdit(f.start(), f.end(), text.toString(), f.start() + left.length() + caret - lo);
    }

    /** Separator for the token ending at left and source beginning at right, in that order. */
    private static String separator(ClojureIndex index, int left, int right) {
        if (left == 0 || right == index.length() || left == right)
            return "";
        ClojureToken token = index.tokenAt(left - 1);
        char c = index.source().charAt(right);
        return switch (token.role()) {
            case COMMENT -> c == '\n' || c == '\r' ? "" : "\n";
            case NUMBER -> (index.source().charAt(token.start()) == '#' ? ClojureLexicon.isTerminating(c)
                    : ClojureLexicon.isNumberTerminating(c)) ? "" : " ";
            case SYMBOL, QUALIFIED_SYMBOL, KEYWORD, ARG, BOOLEAN, NIL, CHARACTER, TAG,
                    NAMESPACED_MAP, AUTO_NAMESPACED_MAP -> ClojureLexicon.isTerminating(c) ? "" : " ";
            default -> "";
        };
    }
}
