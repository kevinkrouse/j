/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.scheme;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.DelimitedSexpEditing.Datum;
import org.armedbear.j.DelimitedSexpEditing.Reader;
import org.armedbear.j.StructuralEditing.Operation;

final class SchemeForms implements Reader {
    record Span(int start, int end) {}
    record Form(int start, int end, int open, int close, boolean vector, boolean dot,
            boolean complete, List<Form> children) implements Datum {
        boolean collection() { return open >= 0; }
        Form prefixed(int start, boolean complete) {
            return new Form(start, end, open, close, vector, dot, complete, children);
        }
    }

    private static final class Frame {
        final SchemeTokenScanner.Token token;
        final List<Form> children = new ArrayList<>();
        boolean valid = true;
        Frame(SchemeTokenScanner.Token token) { this.token = token; }
        boolean prefix() { return token != null && (token.kind() == SchemeTokenScanner.Kind.PREFIX
                || token.kind() == SchemeTokenScanner.Kind.DISCARD
                || token.kind() == SchemeTokenScanner.Kind.UNSUPPORTED_PREFIX); }
    }

    final String source;
    final List<SchemeTokenScanner.Token> tokens;
    final List<Form> roots;
    final List<Form> visible;
    final List<Span> discarded;
    private final List<Span> errors;

    SchemeForms(String source) {
        this.source = source;
        tokens = SchemeTokenScanner.scan(source);
        List<Span> rejected = new ArrayList<>();
        List<Span> discards = new ArrayList<>();
        ArrayDeque<Frame> stack = new ArrayDeque<>();
        stack.push(new Frame(null));
        for (SchemeTokenScanner.Token token : tokens) {
            switch (token.kind()) {
                case SPACE -> {}
                case COMMENT -> {
                    if (!token.complete()) {
                        rejected.add(new Span(token.start(), token.end()));
                        stack.peek().valid = false;
                    }
                }
                case PREFIX, DISCARD, UNSUPPORTED_PREFIX, OPEN -> stack.push(new Frame(token));
                case CLOSE -> {
                    boolean operands = true;
                    while (stack.peek().prefix()) {
                        rejected.add(new Span(stack.pop().token.start(), token.end()));
                        operands = false;
                    }
                    if (stack.size() == 1) {
                        rejected.add(new Span(token.start(), token.end()));
                        continue;
                    }
                    Frame frame = stack.pop();
                    boolean match = frame.token.delimiter() == '(' ? token.delimiter() == ')' : token.delimiter() == ']';
                    boolean vector = source.charAt(frame.token.start()) == '#';
                    boolean complete = operands && match && frame.valid && dotted(frame.children, vector);
                    Form form = new Form(frame.token.start(), token.end(), frame.token.end() - 1, token.start(),
                            vector, false, complete, List.copyOf(frame.children));
                    emit(stack, form, discards, rejected);
                }
                default -> {
                    Form form = new Form(token.start(), token.end(), -1, -1, false,
                            token.kind() == SchemeTokenScanner.Kind.ATOM && token.end() == token.start() + 1
                                    && source.charAt(token.start()) == '.',
                            token.complete(), List.of());
                    emit(stack, form, discards, rejected);
                }
            }
        }
        while (stack.size() > 1) {
            Frame frame = stack.pop();
            if (frame.prefix()) {
                rejected.add(new Span(frame.token.start(), source.length()));
                stack.peek().valid = false;
            } else {
                Form form = new Form(frame.token.start(), source.length(), frame.token.end() - 1, source.length(),
                        source.charAt(frame.token.start()) == '#', false, false, List.copyOf(frame.children));
                emit(stack, form, discards, rejected);
            }
        }
        roots = List.copyOf(stack.peek().children);
        ArrayList<Form> nodes = new ArrayList<>();
        ArrayDeque<Form> work = new ArrayDeque<>();
        for (int i = roots.size() - 1; i >= 0; --i)
            work.push(roots.get(i));
        while (!work.isEmpty()) {
            Form form = work.pop();
            nodes.add(form);
            for (int i = form.children().size() - 1; i >= 0; --i)
                work.push(form.children().get(i));
        }
        visible = List.copyOf(nodes);
        discarded = List.copyOf(discards);
        errors = List.copyOf(rejected);
    }

    @Override
    public String source() { return source; }

    @Override
    public List<Form> roots() { return roots; }

    @Override
    public List<SchemeTokenScanner.Token> tokens() { return tokens; }

    @Override
    public boolean hasError(int begin, int end) { return crossesError(begin, end); }

    @Override
    public boolean isDiscarded(int offset) {
        // The span includes the discard marker's own start: a caret on the # of #;
        // sits on the discard, not on the datum after it.
        for (Span span : discarded)
            if (span.start() <= offset && offset < span.end())
                return true;
        return false;
    }

    @Override
    public boolean cutsDiscardedDatum(int begin, int end) {
        for (Span span : discarded)
            if (begin < span.end() && span.start() < end && (begin > span.start() || end < span.end()))
                return true;
        return false;
    }

    private static boolean dotted(List<Form> children, boolean vector) {
        int dot = -1;
        for (int i = 0; i < children.size(); ++i) {
            if (!children.get(i).complete())
                return false;
            if (children.get(i).dot()) {
                if (dot >= 0 || vector)
                    return false;
                dot = i;
            }
        }
        return dot < 0 || dot > 0 && dot == children.size() - 2;
    }

    private static void emit(ArrayDeque<Frame> stack, Form form, List<Span> discarded, List<Span> errors) {
        if (!form.complete())
            errors.add(new Span(form.start(), form.end()));
        while (stack.peek().prefix()) {
            Frame prefix = stack.pop();
            if (prefix.token.kind() == SchemeTokenScanner.Kind.DISCARD) {
                // A discarded datum is not an operand: an outer #; still awaits its own datum.
                discarded.add(new Span(prefix.token.start(), form.end()));
                return;
            }
            boolean supported = prefix.token.kind() != SchemeTokenScanner.Kind.UNSUPPORTED_PREFIX && !form.dot();
            form = form.prefixed(prefix.token.start(), form.complete() && supported);
            if (!supported)
                errors.add(new Span(form.start(), form.end()));
        }
        Frame parent = stack.peek();
        if (form.dot() && parent.token == null) {
            errors.add(new Span(form.start(), form.end()));
            parent.valid = false;
        }
        parent.children.add(form);
        parent.valid &= form.complete();
    }

    private Form context(int offset) {
        Form result = null;
        for (Form form : visible)
            if (form.collection() && form.open() < offset && offset < form.end()
                    && (result == null || form.open() > result.open()))
                result = form;
        return result;
    }

    private boolean crossesError(int first, int second) {
        int begin = Math.min(first, second), end = Math.max(first, second);
        for (Span span : errors)
            if (begin < span.end() && end > span.start() || begin == end && begin > span.start() && begin < span.end())
                return true;
        return false;
    }

    int move(int offset, Operation operation) {
        if (offset < 0 || offset > source.length() || crossesError(offset, offset))
            return -1;
        Form parent = context(offset);
        if (operation == Operation.CONTAINING_FORM || operation == Operation.BACKWARD_UP_LIST)
            return parent != null && parent.complete() && !crossesError(offset, parent.start()) ? parent.start() : -1;
        if (operation == Operation.DOWN_LIST) {
            int limit = parent == null ? source.length() : parent.close();
            Form next = null;
            for (Form form : visible)
                if (form.collection() && form.open() >= offset && form.open() < limit
                        && (next == null || form.open() < next.open()))
                    next = form;
            if (next == null || !next.complete() || crossesError(offset, next.open()))
                return -1;
            return next.children().isEmpty() ? next.close() : next.children().get(0).start();
        }
        List<Form> siblings = parent == null ? roots : parent.children();
        if (operation == Operation.FORWARD_SEXP || operation == Operation.MARK_SEXP) {
            for (Form form : siblings)
                if (form.end() > offset)
                    return form.complete() && !crossesError(offset, form.end()) ? form.end() : -1;
            return -1;
        }
        if (operation == Operation.BACKWARD_SEXP) {
            for (int i = siblings.size() - 1; i >= 0; --i) {
                Form form = siblings.get(i);
                if (form.start() < offset)
                    return form.complete() && !crossesError(form.start(), offset) ? form.start() : -1;
            }
            return -1;
        }
        throw new UnsupportedOperationException(operation.toString());
    }

    boolean delimiter(int offset, char delimiter) {
        for (SchemeTokenScanner.Token token : tokens) {
            if (offset < token.start())
                break;
            if (offset >= token.end())
                continue;
            if (token.kind() == SchemeTokenScanner.Kind.OPEN)
                return offset == token.end() - 1 && delimiter == token.delimiter();
            if (token.kind() == SchemeTokenScanner.Kind.CLOSE || token.kind() == SchemeTokenScanner.Kind.PAIR_DELIMITER)
                return offset == token.start() && delimiter == token.delimiter();
            return token.kind() == SchemeTokenScanner.Kind.STRING && token.complete() && delimiter == '"'
                    && (offset == token.start() || offset == token.end() - 1);
        }
        return false;
    }
}
