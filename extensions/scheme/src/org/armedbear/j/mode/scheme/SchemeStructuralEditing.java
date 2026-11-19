/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.scheme;

import org.armedbear.j.Buffer;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.StructuralEditing;

final class SchemeStructuralEditing implements StructuralEditing {
    static final SchemeStructuralEditing INSTANCE = new SchemeStructuralEditing();
    private SchemeStructuralEditing() {}

    @Override
    public boolean supports(Operation operation) {
        return switch (operation) {
            case FORWARD_SEXP, BACKWARD_SEXP, MARK_SEXP, DOWN_LIST, BACKWARD_UP_LIST, CONTAINING_FORM -> true;
            default -> false;
        };
    }

    @Override
    public Position move(Buffer buffer, Position position, Operation operation) {
        if (!(buffer.getFormatter() instanceof SchemeFormatter formatter))
            return null;
        SchemeForms forms = formatter.structuralForms();
        int offset = buffer.getAbsoluteOffset(position);
        int target = forms == null ? -1 : forms.move(offset, operation);
        return target < 0 ? null : buffer.getPosition(target);
    }

    static boolean delimiter(Buffer buffer, Line line, int offset, char delimiter) {
        if (!(buffer.getFormatter() instanceof SchemeFormatter formatter))
            return false;
        SchemeForms forms = formatter.structuralForms();
        if (forms == null || offset < 0 || offset >= line.length())
            return false;
        int absolute = offset;
        for (Line current = buffer.getFirstLine(); current != line; current = current.next()) {
            if (current == null)
                return false;
            absolute += current.length() + 1;
        }
        return forms.delimiter(absolute, delimiter);
    }
}
