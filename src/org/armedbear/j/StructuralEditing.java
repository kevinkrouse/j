/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

public interface StructuralEditing {
    enum Operation {
        FORWARD_SEXP, BACKWARD_SEXP, MARK_SEXP, DOWN_LIST, BACKWARD_UP_LIST, CONTAINING_FORM,
        DELETE_BACKWARD, DELETE_FORWARD, WRAP_SELECTION, SLURP_FORWARD, SLURP_BACKWARD,
        BARF_FORWARD, BARF_BACKWARD, RAISE_SEXP, SPLICE_SEXP, SPLICE_KILLING_FORWARD,
        SPLICE_KILLING_BACKWARD, SPLIT_SEXP, JOIN_SEXP, WRAP_PARENS, WRAP_BRACKETS, WRAP_BRACES, WRAP_QUOTES,
        DRAG_SEXP_FORWARD, DRAG_SEXP_BACKWARD, INSERT_AT_HEAD, INSERT_AT_TAIL,
        ELEMENTS
    }

    StructuralEditing NONE = operation -> false;

    /** The command's space-separated words: {@code form tail insert}. */
    record Args(boolean form, boolean tail, boolean insert) {
        public static final Args NONE = new Args(false, false, false);

        /** Whether the command passed any word at all; without one the caret keeps its old place. */
        public boolean any() {
            return form || tail || insert;
        }

        public static Args parse(String args) {
            if (args == null || args.isBlank())
                return NONE;
            boolean form = false, tail = false, insert = false;
            for (String word : args.split("\\s+")) {
                switch (word) {
                    case "form" -> form = true;
                    case "tail" -> tail = true;
                    case "insert" -> insert = true;
                    default -> {
                    }
                }
            }
            return new Args(form, tail, insert);
        }
    }

    boolean supports(Operation operation);

    /** Queries run under the owning buffer's read lock and must not mutate the supplied position. */
    default Position move(Buffer buffer, Position position, Operation operation) {
        throw new UnsupportedOperationException(operation.toString());
    }

    /** Whether Vim's sentence keys should traverse reader forms in this mode. */
    default boolean sexpSentenceMotions() {
        return false;
    }

    /**
     * Runs under the buffer's write lock; the backend owns validation and undo. The
     * command's space-separated argument words, such as {@code form tail}, may be null:
     * {@code form} acts on the enclosing form rather than the element or selection,
     * {@code tail} leaves the caret before the new closer, and {@code insert} readies the
     * caret for typing. A backend that knows no words ignores the argument.
     */
    default void edit(Editor editor, Operation operation, String args) {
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

    /** A reader-backed selection: the form's begin and end, begin before end. */
    record Selection(Position begin, Position end) {}

    /**
     * The form to select for one use of {@code expandSelection}: the form at or beside the
     * caret when nothing is selected, else the form enclosing the selection. Null when the
     * reader sees the text and declines: the selection stays. Throws
     * UnsupportedOperationException where there is no reader view of the text, as on a
     * REPL transcript; the caller then uses bracket matching. Runs under the buffer's
     * read lock and must not mutate the editor.
     */
    default Selection expandSelection(Buffer buffer, Position dot, Position mark) {
        throw new UnsupportedOperationException("EXPAND_SELECTION");
    }

    /** What an element is to the element motions and text objects. */
    enum ElementKind { FORM, STRING, COMMENT, ATOM }

    /**
     * One element as the reader sees it, in offsets of the backend's source, half open.
     * {@code start} takes in any reader prefixes ({@code 'x}, {@code #_x}); {@code open} is
     * where the datum itself starts, its opening delimiter or quote. The inner span is a
     * form's or string's contents; an atom's is the atom.
     */
    record Element(int start, int open, int innerStart, int innerEnd, int end, ElementKind kind, boolean complete) {}

    /** A form, or the top level when {@code form} is null, and the elements directly inside it. */
    record Level(Element form, java.util.function.Supplier<java.util.List<Element>> elements) {
        /** A level whose children are listed once, on first use. */
        public static Level lazy(Element form, java.util.function.Supplier<java.util.List<Element>> compute) {
            var memo = new java.util.concurrent.atomic.AtomicReference<java.util.List<Element>>();
            return new Level(form, () -> {
                java.util.List<Element> children = memo.get();
                if (children == null)
                    memo.set(children = compute.get());
                return children;
            });
        }

        public java.util.List<Element> children() { return elements.get(); }
    }

    /**
     * The reader's view around a position: the string or comment the caret is in, if any,
     * and its enclosing forms innermost first, ending with the top level. Offsets resolve
     * through {@code position}; {@code space} says whether a source offset is whitespace.
     * Valid only while the read lock it was made under is held.
     */
    record Structure(int caret, Element literal, java.util.List<Level> levels,
            java.util.function.IntFunction<Position> position, java.util.function.IntPredicate space) {}

    /**
     * The structure around {@code position} for {@link Operation#ELEMENTS}, under the
     * buffer's read lock; null when the reader has no current, valid view of it.
     */
    default Structure structure(Buffer buffer, Position position) {
        throw new UnsupportedOperationException("ELEMENTS");
    }
}
