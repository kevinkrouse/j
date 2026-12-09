/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.scheme;

import org.armedbear.j.Buffer;
import org.armedbear.j.DelimitedSexpEditing;
import org.armedbear.j.Line;
import org.armedbear.j.Position;

final class SchemeStructuralEditing extends DelimitedSexpEditing {
    static final SchemeStructuralEditing INSTANCE = new SchemeStructuralEditing();
    private SchemeStructuralEditing() {}

    @Override
    protected SchemeForms snapshot(Buffer buffer) {
        return buffer.getFormatter() instanceof SchemeFormatter formatter ? formatter.structuralForms() : null;
    }

    @Override
    protected SchemeForms parse(String source) { return new SchemeForms(source); }

    @Override
    protected boolean bracketCollections() { return true; }

    @Override
    protected String structuralDeletionChars() { return "()[]{}\";'`,|"; }

    @Override
    protected int escapeEnd(String source, int slash, int limit) {
        int p = slash + 1;
        if (p < limit && source.charAt(p) == 'x') {
            int digits = p;
            while (++p < limit && Character.digit(source.charAt(p), 16) >= 0) {}
            if (p == digits)
                return super.escapeEnd(source, slash, limit); // no digits: not a hex escape
            return p < limit && source.charAt(p) == ';' ? p + 1 : p;
        }
        while (p < limit && horizontal(source.charAt(p)))
            ++p;
        if (p < limit && (source.charAt(p) == '\r' || source.charAt(p) == '\n')) {
            if (source.charAt(p++) == '\r' && p < limit && source.charAt(p) == '\n')
                ++p;
            while (p < limit && horizontal(source.charAt(p)))
                ++p;
            return p;
        }
        return super.escapeEnd(source, slash, limit);
    }

    @Override
    protected boolean canJoinStrings(String source, int leftClose, int rightOpen) {
        if (!horizontal(source.charAt(rightOpen + 1)))
            return true;
        // A line continuation would consume the next literal's leading horizontal whitespace.
        int p = leftClose;
        while (p > 0 && horizontal(source.charAt(p - 1)))
            --p;
        if (p == 0 || "\r\n".indexOf(source.charAt(--p)) < 0)
            return true;
        if (p > 0 && source.charAt(p) == '\n' && source.charAt(p - 1) == '\r')
            --p;
        while (p > 0 && horizontal(source.charAt(p - 1)))
            --p;
        int slash = p;
        while (slash > 0 && source.charAt(slash - 1) == '\\')
            --slash;
        return (p - slash) % 2 == 0;
    }

    private static boolean horizontal(char c) { return c == ' ' || c == '\t'; }

    @Override
    public Position move(Buffer buffer, Position position, Operation operation) {
        SchemeForms forms = snapshot(buffer);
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
