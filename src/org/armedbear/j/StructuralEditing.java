/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

public interface StructuralEditing {
    enum Operation {
        FORWARD_SEXP, BACKWARD_SEXP, MARK_SEXP, DOWN_LIST, BACKWARD_UP_LIST,
        CONTAINING_FORM, DELETE_BACKWARD, DELETE_FORWARD, WRAP_SELECTION
    }

    StructuralEditing NONE = operation -> false;

    boolean supports(Operation operation);

    /** Queries run under the owning buffer's read lock and must not mutate the supplied position. */
    default Position move(Buffer buffer, Position position, Operation operation) {
        throw new UnsupportedOperationException(operation.toString());
    }

    /** True means performed or refused; false leaves ordinary deletion to the coordinator. */
    default boolean delete(Editor editor, boolean backward) {
        throw new UnsupportedOperationException(backward ? "DELETE_BACKWARD" : "DELETE_FORWARD");
    }

    /** Called after pair normalization; the backend owns selection direction and one undo step. */
    default boolean wrapSelection(Editor editor, char opener, char closer) {
        throw new UnsupportedOperationException("WRAP_SELECTION");
    }
}
