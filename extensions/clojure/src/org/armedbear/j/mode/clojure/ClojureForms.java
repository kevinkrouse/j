/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Reader-owned operand spans keep metadata descriptors and discards out of argument lists. */
final class ClojureForms {
    static final class Value {
        private final ClojureSource source;
        private final int start;
        private final int end;
        private final int nextToken;
        private final ClojureToken token;
        private final ClojureForm form;
        private final long prefixMask;
        private final boolean complete;
        private final Value atom;
        private volatile String atomText;

        private Value(ClojureSource source, int start, int end, int nextToken,
                ClojureToken token, ClojureForm form, long prefixMask, boolean complete, Value atom) {
            this.source = source;
            this.start = start;
            this.end = end;
            this.nextToken = nextToken;
            this.token = token;
            this.form = form;
            this.prefixMask = prefixMask;
            this.complete = complete;
            this.atom = atom;
        }

        int start() { return start; }
        int end() { return end; }
        ClojureToken token() { return token; }
        ClojureForm form() { return form; }
        boolean complete() { return complete; }
        String text() { return source.text(start, end); }
        boolean hasPrefix(ClojureTokenRole role) { return (prefixMask & (1L << role.ordinal())) != 0; }
        boolean hasOnlyMetadataPrefixes() {
            return (prefixMask & ~(1L << ClojureTokenRole.METADATA.ordinal())) == 0;
        }
        ClojureTokenRole readerConditionalRole() {
            long allowed = (1L << ClojureTokenRole.METADATA.ordinal())
                    | (1L << ClojureTokenRole.READER_CONDITION.ordinal())
                    | (1L << ClojureTokenRole.READER_CONDITION_SPLICE.ordinal());
            if ((prefixMask & ~allowed) != 0)
                return null;
            if (hasPrefix(ClojureTokenRole.READER_CONDITION_SPLICE))
                return ClojureTokenRole.READER_CONDITION_SPLICE;
            return hasPrefix(ClojureTokenRole.READER_CONDITION) ? ClojureTokenRole.READER_CONDITION : null;
        }
        boolean collection(char opener) { return form != null && form.delimiter() == opener; }
        boolean mapLiteral() {
            long allowed = (1L << ClojureTokenRole.METADATA.ordinal())
                    | (1L << ClojureTokenRole.NAMESPACED_MAP.ordinal())
                    | (1L << ClojureTokenRole.AUTO_NAMESPACED_MAP.ordinal());
            return collection('{') && !form.isSetLiteral() && (prefixMask & ~allowed) == 0;
        }

        String atomText() {
            if (atom != null)
                return atom.atomText();
            if (token == null)
                return null;
            String text = atomText;
            if (text == null) {
                synchronized (this) {
                    text = atomText;
                    if (text == null)
                        atomText = text = token.text();
                }
            }
            return text;
        }

        String symbol() {
            if (token == null)
                return null;
            return switch (token.role()) {
                case SYMBOL, QUALIFIED_SYMBOL, ARG -> atomText();
                default -> null;
            };
        }

        boolean keyword(String spelling) {
            return token != null && token.role() == ClojureTokenRole.KEYWORD
                    && source.contentEquals(token.start(), token.end(), spelling);
        }
    }

    final class Cursor {
        private int position;
        private int limit;

        Cursor reset(ClojureForm form) {
            position = form.open() == null ? 0 : form.open().index() + 1;
            limit = form.close() == null ? tokenAfter(form.end()) : form.close().index();
            return this;
        }

        Value next() {
            for (Value value; (value = nextRaw()) != null;)
                if (!value.hasPrefix(ClojureTokenRole.DISCARD))
                    return value;
            return null;
        }

        Value nextRaw() {
            while (position < limit) {
                Value value = valueAt(position);
                position = value == null ? position + 1 : value.nextToken;
                if (value != null)
                    return value;
            }
            return null;
        }
    }

    private final ClojureIndex index;
    private final Value[] values;
    private final ArrayList<ClojureToken> pending = new ArrayList<>();
    private final AtomicReferenceArray<List<Value>> children;
    private volatile Value rootValue;

    ClojureForms(ClojureIndex index) {
        this.index = index;
        values = new Value[index.tokens().size()];
        children = new AtomicReferenceArray<>(index.forms().size());
    }

    ClojureIndex index() { return index; }
    Cursor cursor(ClojureForm form) { return new Cursor().reset(form); }

    Value metadataDescriptor(ClojureToken prefix) {
        ClojureToken descriptor = prefix.hasDescriptor() ? index.tokenAt(prefix.descriptorStart()) : null;
        return descriptor == null ? null : valueAt(descriptor.index());
    }

    Value metadataTarget(ClojureToken prefix) {
        ClojureToken target = prefix.hasTarget() ? index.tokenAt(prefix.targetStart()) : null;
        return target == null ? null : valueAt(target.index());
    }

    List<Value> values(ClojureForm form) {
        List<Value> result = children.get(form.formIndex());
        if (result != null)
            return result;
        synchronized (this) {
            result = children.get(form.formIndex());
            if (result == null) {
                ArrayList<Value> collected = new ArrayList<>();
                Cursor cursor = cursor(form);
                for (Value value; (value = cursor.next()) != null;)
                    collected.add(value);
                result = List.copyOf(collected);
                children.set(form.formIndex(), result);
            }
        }
        return result;
    }

    Value valueForForm(ClojureForm form) {
        if (form.open() == null) {
            Value root = rootValue;
            if (root == null) {
                synchronized (this) {
                    root = rootValue;
                    if (root == null)
                        rootValue = root = new Value(index.source(), 0, index.length(), index.tokens().size(),
                                null, form, 0, index.isInputComplete(), null);
                }
            }
            return root;
        }
        if (!form.prefixes().isEmpty()) {
            Value outer = valueAt(form.prefixes().get(0).index());
            if (outer.form() == form)
                return outer;
        }
        return valueAt(form.open().index());
    }

    ClojureForm containingCollection(int offset) {
        return containingCollection(offset, false);
    }

    // Element wraps use the descriptor's own children once the caret has crossed its opener.
    ClojureForm containingCollection(int offset, boolean includeMetadataDescriptors) {
        // EOF lies inside every unclosed form, whose end is the input length.
        int probe = offset == index.length() && offset > 0 ? offset - 1 : offset;
        for (ClojureForm form = index.formAt(probe); form != null; form = form.parent())
            if (form.open() != null && form.open().start() < offset
                    && (offset < form.end() || form.close() == null)
                    && !form.isDiscarded() && (includeMetadataDescriptors || !form.isMetadataDescriptor()))
                return form;
        return index.root();
    }

    int move(int offset, org.armedbear.j.StructuralEditing.Operation operation) {
        if (offset < 0 || offset > index.length())
            return -1;
        ClojureForm parent = containingCollection(offset);
        switch (operation) {
            case BACKWARD_UP_LIST, CONTAINING_FORM:
                return parent.open() != null && validSpan(parent.start(), parent.end()) ? parent.start() : -1;
            case DOWN_LIST:
                ClojureForm next = null;
                int limit = parent.close() == null ? parent.end() : parent.close().start();
                // Children are in source order; deeper collections lie inside an earlier child.
                for (ClojureForm form : parent.children())
                    if (form.open() != null && form.open().start() >= offset && form.open().start() < limit
                            && !form.isDiscarded() && !form.isMetadataDescriptor()) {
                        next = form;
                        break;
                    }
                if (next == null || !validSpan(offset, next.end()))
                    return -1;
                List<Value> children = values(next);
                return children.isEmpty() ? next.close().start() : children.getFirst().start();
            case FORWARD_SEXP, MARK_SEXP:
                for (Value value : values(parent))
                    if (value.end() > offset)
                        return value.complete() && validSpan(Math.min(offset, value.start()), value.end())
                                ? value.end() : -1;
                return -1;
            case BACKWARD_SEXP:
                List<Value> siblings = values(parent);
                for (int i = siblings.size() - 1; i >= 0; --i) {
                    Value value = siblings.get(i);
                    if (value.start() < offset)
                        return value.complete() && validSpan(value.start(), Math.max(offset, value.end()))
                                ? value.start() : -1;
                }
                return -1;
            default:
                throw new UnsupportedOperationException(operation.toString());
        }
    }

    boolean validSpan(int begin, int end) {
        ClojureToken first = index.tokenAt(begin);
        if (first == null)
            return begin == end;
        for (int i = first.index(); i < index.tokens().size(); ++i) {
            ClojureToken token = index.tokens().get(i);
            if (token.start() >= end)
                break;
            if (token.isInvalid() || token.isProvisional())
                return false;
            if (token.role() == ClojureTokenRole.OPEN) {
                ClojureForm form = index.formAt(token.start());
                if (form == null || !form.isComplete() || form.isOddMapEntries())
                    return false;
            } else if (token.role() == ClojureTokenRole.CLOSE) {
                ClojureForm form = index.formAt(token.start());
                if (form == null || form.close() == null || form.close().start() != token.start() || !form.isComplete())
                    return false;
            }
        }
        return true;
    }

    private static boolean prefix(ClojureToken token) {
        return token.isPrefix() || token.role() == ClojureTokenRole.SET_LITERAL;
    }

    private synchronized Value valueAt(int tokenIndex) {
        Value value = values[tokenIndex];
        if (value != null)
            return value;
        int at = tokenIndex;
        try {
            while ((value = values[at]) == null) {
                ClojureToken token = index.tokens().get(at);
                if (token.isTrivia() || token.role() == ClojureTokenRole.CLOSE)
                    return null;
                if (prefix(token) && token.operandStart() >= 0) {
                    pending.add(token);
                    at = index.tokenAt(token.operandStart()).index();
                    continue;
                }
                ClojureForm form = token.role() == ClojureTokenRole.OPEN ? index.formAt(token.start()) : null;
                int end = form == null ? Math.max(token.end(), token.descriptorEnd()) : form.end();
                int next = form != null ? form.close() == null ? tokenAfter(form.end()) : form.close().index() + 1
                        : end == token.end() ? token.index() + 1 : tokenAfter(end);
                value = new Value(index.source(), token.start(), end, next, token, form,
                        prefix(token) ? 1L << token.role().ordinal() : 0,
                        !prefix(token) && (form == null ? !token.isProvisional() : form.isComplete()), null);
                values[at] = value;
            }
            // Operand starts always move right; unwinding explicitly also handles very deep prefix chains.
            for (int i = pending.size() - 1; i >= 0; --i) {
                ClojureToken token = pending.get(i);
                value = new Value(index.source(), token.start(), value.end, value.nextToken,
                        value.token, value.form, value.prefixMask | (1L << token.role().ordinal()),
                        value.complete && !token.isProvisional(), value.atom == null ? value : value.atom);
                values[token.index()] = value;
            }
            return value;
        }
        finally {
            pending.clear();
        }
    }

    private int tokenAfter(int offset) {
        ClojureToken next = index.tokenAt(offset);
        return next == null ? index.tokens().size() : next.index();
    }

    static String unqualified(String symbol) {
        return symbol.substring(ClojureLexicon.unqualifiedStart(symbol, 0, symbol.length()));
    }
}
