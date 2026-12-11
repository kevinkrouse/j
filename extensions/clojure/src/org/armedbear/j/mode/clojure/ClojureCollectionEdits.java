/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import java.util.List;
import org.armedbear.j.StructuralEditing.Args;
import org.armedbear.j.StructuralEditing.Operation;
import org.armedbear.j.mode.clojure.ClojureForms.Cursor;
import org.armedbear.j.mode.clojure.ClojureForms.Value;

/** Moves delimiters around whole reader values. Nothing here mutates the buffer. */
final class ClojureCollectionEdits {
    private ClojureCollectionEdits() {}

    static ClojureStructuralEdit plan(ClojureIndex index, int caret, Operation operation, Args words) {
        if (caret < 0 || caret > index.length())
            return null;
        ClojureForms forms = index.logicalForms();
        ClojureForm f = forms.containingCollection(caret);
        boolean dragging = operation == Operation.DRAG_SEXP_FORWARD || operation == Operation.DRAG_SEXP_BACKWARD;
        // A form-scoped operation, or insertion at a head or tail, takes the form whose
        // opener or reader prefix the caret is on as itself, as vim-sexp and lispy do.
        boolean formScoped = words.form() && (operation == Operation.RAISE_SEXP || dragging);
        if (operation == Operation.RAISE_SEXP && words.form() && onDiscard(index, caret))
            return null;
        if (formScoped || operation == Operation.INSERT_AT_HEAD || operation == Operation.INSERT_AT_TAIL) {
            ClojureForm opened = openedAt(forms, f, caret);
            if (opened != null) {
                if (!opened.isComplete() || opened.close() == null)
                    return null;
                return switch (operation) {
                    case RAISE_SEXP -> raiseForm(index, opened, caret);
                    case DRAG_SEXP_FORWARD, DRAG_SEXP_BACKWARD ->
                            drag(index, f, opened, caret, operation == Operation.DRAG_SEXP_FORWARD);
                    default -> insertAt(index, opened, operation == Operation.INSERT_AT_HEAD);
                };
            }
        }
        if (!dragging || !words.form()) {
            // A descriptor/discard nested inside a prefix is not a sibling of the decorated value.
            ClojureForm at = index.formAt(caret);
            if (!formScoped && at != null && at.formIndex() != f.formIndex() && at.open() != null
                    && at.open().start() < caret)
                return null;
        }
        if (operation == Operation.RAISE_SEXP || dragging) {
            ClojureToken token = index.tokenAt(caret);
            if (token != null && token.role() == ClojureTokenRole.COMMENT)
                return null;
        }
        if (f.open() == null || !f.isComplete() || f.close() == null)
            return dragging && !words.form() ? dragElement(index, f, caret, operation == Operation.DRAG_SEXP_FORWARD)
                    : null;
        return switch (operation) {
            case SLURP_FORWARD, SLURP_BACKWARD -> slurp(index, f, caret, operation == Operation.SLURP_FORWARD);
            case BARF_FORWARD, BARF_BACKWARD -> barf(index, f, caret, operation == Operation.BARF_FORWARD);
            case RAISE_SEXP -> words.form() ? raiseForm(index, f, caret) : raise(index, f, caret);
            case DRAG_SEXP_FORWARD, DRAG_SEXP_BACKWARD -> words.form()
                    ? drag(index, f.parent(), f, caret, operation == Operation.DRAG_SEXP_FORWARD)
                    : dragElement(index, f, caret, operation == Operation.DRAG_SEXP_FORWARD);
            case INSERT_AT_HEAD, INSERT_AT_TAIL -> insertAt(index, f, operation == Operation.INSERT_AT_HEAD);
            case SPLICE_SEXP, SPLICE_KILLING_FORWARD, SPLICE_KILLING_BACKWARD -> splice(index, f, caret, operation);
            default -> null;
        };
    }

    /**
     * The collection in parent whose opener, or a reader prefix before it, the caret is on;
     * else null. A form's own opener wins over the value it decorates, so a caret on a
     * discarded form's {@code #_} or on a metadata map's {@code {} takes that form.
     */
    static ClojureForm openedAt(ClojureForms forms, ClojureForm parent, int caret) {
        ClojureForm at = forms.index().formAt(caret);
        if (at != null && at.formIndex() != parent.formIndex() && at.open() != null
                && (at.isMetadataDescriptor() || at.start() <= caret && caret <= at.open().start()))
            return at;
        for (Value v : forms.values(parent)) {
            if (v.start() > caret)
                break;
            if (v.end() <= caret)
                continue;
            ClojureForm form = v.form();
            return form != null && form.open() != null && caret < form.open().end() ? form : null;
        }
        return null;
    }

    private static boolean onDiscard(ClojureIndex index, int caret) {
        ClojureToken token = index.tokenAt(caret);
        return token != null && (token.isDiscarded() || token.role() == ClojureTokenRole.DISCARD);
    }

    /**
     * Swaps the element at or beside the caret with its next or previous sibling, keeping
     * the text between them where it is and putting the caret at the head of the moved text.
     * A discarded value is no element: one under the caret refuses rather than moving another.
     */
    private static ClojureStructuralEdit dragElement(ClojureIndex index, ClojureForm f, int caret, boolean forward) {
        // Physical ownership first: a discard nested in a live value's prefix chain, as in
        // ' #_x a, belongs to no sibling the logical values below would offer.
        if (onDiscard(index, caret))
            return null;
        for (Cursor cursor = index.logicalForms().cursor(f);;) {
            Value v = cursor.nextRaw();
            if (v == null)
                break;
            if (v.start() > caret)
                break;
            if (v.hasPrefix(ClojureTokenRole.DISCARD) && caret < v.end())
                return null;
        }
        List<Value> children = index.logicalForms().values(f);
        Value selected = null;
        for (Value v : children) {
            if (v.end() == caret)
                selected = v;
            if (v.end() > caret) {
                if (selected == null || v.start() <= caret)
                    selected = v;
                break;
            }
        }
        return selected == null ? null : swap(index, children, children.indexOf(selected), forward);
    }

    /** Swaps the enclosing form with its next or previous sibling in the parent, the root included. */
    private static ClojureStructuralEdit drag(ClojureIndex index, ClojureForm parent, ClojureForm f, int caret,
            boolean forward) {
        if (parent == null)
            parent = index.root();
        if (!parent.isComplete() || parent.open() != null && parent.close() == null)
            return null;
        List<Value> siblings = index.logicalForms().values(parent);
        int i = 0;
        for (; i < siblings.size(); ++i)
            if (siblings.get(i).form() != null && siblings.get(i).form().formIndex() == f.formIndex())
                break;
        return swap(index, siblings, i, forward);
    }

    private static ClojureStructuralEdit swap(ClojureIndex index, List<Value> values, int i, boolean forward) {
        int j = forward ? i + 1 : i - 1;
        if (i < 0 || i >= values.size() || j < 0 || j >= values.size())
            return null;
        Value a = values.get(i), b = values.get(j);
        if (!a.complete() || !b.complete())
            return null;
        Value first = forward ? a : b, second = forward ? b : a;
        String gap = index.source().text(first.end(), second.start());
        String left = separator(index, first.start(), second.start());
        // The swap puts the values' inner edges together: where the gap was empty, the
        // boundary must separate them so they do not read as one token. A gap holding a
        // discard or comment keeps its text, but its own edges need the same check.
        String middle = gap.isEmpty() ? separator(index, second.end(), first.start())
                : separator(index, second.end(), first.end()) + gap + separator(index, second.start(), first.start());
        String right = separator(index, first.end(), second.end());
        String text = left + index.source().text(second.start(), second.end()) + middle
                + index.source().text(first.start(), first.end()) + right;
        // The caret follows the moved text: at its head, after the sibling and the gap
        // when it moved forward, just after the left separator when it moved back.
        int caret = forward ? first.start() + left.length() + (second.end() - second.start()) + middle.length()
                : first.start() + left.length();
        return new ClojureStructuralEdit(first.start(), second.end(), text, caret);
    }

    /** Replaces the parent with the enclosing form itself, caret at its head. */
    private static ClojureStructuralEdit raiseForm(ClojureIndex index, ClojureForm f, int caret) {
        ClojureForm parent = f.parent();
        if (parent == null || parent.open() == null || !parent.isComplete() || parent.close() == null)
            return null;
        return retain(index, parent, f.start(), f.end(), f.start());
    }

    /**
     * The caret just inside the enclosing form's opener or closer. At the head, a space
     * separates the opener from an element that follows it, so typing lands clear of it.
     */
    private static ClojureStructuralEdit insertAt(ClojureIndex index, ClojureForm f, boolean head) {
        if (!head)
            return new ClojureStructuralEdit(f.close().start(), f.close().start(), "", f.close().start());
        int after = f.open().end();
        String space = after < f.close().start() && !Character.isWhitespace(index.source().charAt(after)) ? " " : "";
        // The caret sits between the opener and the space, so typing lands before it.
        return new ClojureStructuralEdit(after, after, space, after);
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
