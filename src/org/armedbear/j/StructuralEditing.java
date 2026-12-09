/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

public interface StructuralEditing {
    enum Operation {
        FORWARD_SEXP, BACKWARD_SEXP, MARK_SEXP, DOWN_LIST, BACKWARD_UP_LIST, CONTAINING_FORM,
        DELETE_BACKWARD, DELETE_FORWARD, WRAP_SELECTION, SLURP_FORWARD, SLURP_BACKWARD,
        BARF_FORWARD, BARF_BACKWARD, RAISE_SEXP, SPLICE_SEXP, SPLICE_KILLING_FORWARD,
        SPLICE_KILLING_BACKWARD, SPLIT_SEXP, JOIN_SEXP, WRAP_PARENS, WRAP_BRACKETS, WRAP_BRACES, WRAP_QUOTES
    }

    StructuralEditing NONE = operation -> false;

    boolean supports(Operation operation);

    /** Queries run under the owning buffer's read lock and must not mutate the supplied position. */
    default Position move(Buffer buffer, Position position, Operation operation) {
        throw new UnsupportedOperationException(operation.toString());
    }

    /** Whether Vim's sentence keys should traverse reader forms in this mode. */
    default boolean sexpSentenceMotions() {
        return false;
    }

    /** Runs under the buffer's write lock; the backend owns validation and undo. */
    default void edit(Editor editor, Operation operation) {
        throw new UnsupportedOperationException(operation.toString());
    }

    /** True means performed or refused. Replacements request token safety without delimiter protection. */
    default boolean delete(Editor editor, boolean backward, boolean protectStructure) {
        throw new UnsupportedOperationException(backward ? "DELETE_BACKWARD" : "DELETE_FORWARD");
    }

    /** Called after pair normalization; the backend owns selection direction and one undo step. */
    default boolean wrapSelection(Editor editor, char opener, char closer) {
        throw new UnsupportedOperationException("WRAP_SELECTION");
    }
}
