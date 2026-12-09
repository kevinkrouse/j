/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.lisp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.DelimitedSexpEditing.Datum;
import org.armedbear.j.DelimitedSexpEditing.Lexeme;
import org.armedbear.j.DelimitedSexpEditing.Reader;
import org.armedbear.j.DelimitedSexpEditing.Role;

/** Reader boundaries for the standard Common Lisp readtable, without invoking reader macros. */
final class LispStructuralReader implements Reader {
    private record Span(int start, int end) {}
    private record Token(Role role, int start, int end, boolean complete, int operands, int vectorLength) implements Lexeme {
        Token(Role role, int start, int end, boolean complete) { this(role, start, end, complete, 0, -1); }
    }
    private record Form(int start, int end, int open, int close, boolean vector, boolean dot,
                        boolean complete, List<Form> children, boolean suppressed) implements Datum {
        Form prefixed(Token prefix, boolean valid, boolean suppressed) {
            return new Form(prefix.start(), end, open, close, vector, dot, valid, children, suppressed);
        }
    }
    private static final class Frame {
        final Token token;
        final List<Form> children = new ArrayList<>();
        int remaining;
        boolean valid = true;
        /** True inside a feature conditional: the reader may skip this frame entirely. */
        boolean suppressed;
        Frame(Token token, String source) {
            this(token, source, false);
        }

        Frame(Token token, String source, boolean inherited) {
            this.token = token;
            remaining = token == null ? 0 : token.operands();
            // A feature conditional reads at most one operand: the other is read with
            // read-suppression on, so token errors inside it do not count.
            suppressed = inherited || token != null && token.role() == Role.PREFIX && token.end() > token.start() + 1
                    && source.charAt(token.start()) == '#'
                    && (source.charAt(token.start() + 1) == '+' || source.charAt(token.start() + 1) == '-');
        }
        boolean prefix() { return remaining > 0; }
    }

    private final String source;
    private final List<Token> tokens;
    private final List<Form> roots;
    private final List<Span> errors;

    LispStructuralReader(String source) {
        this.source = source;
        ArrayList<Token> scanned = new ArrayList<>();
        ArrayList<Span> bad = new ArrayList<>();
        ArrayDeque<Frame> stack = new ArrayDeque<>();
        stack.push(new Frame(null, source));
        for (int at = 0; at < source.length();) {
            Token token = scan(source, at);
            at = token.end();
            scanned.add(token);
            switch (token.role()) {
                case SPACE -> {}
                case COMMENT -> {
                    if (!token.complete() && !stack.peek().suppressed) {
                        bad.add(new Span(token.start(), token.end()));
                        stack.peek().valid = false;
                    }
                }
                case PREFIX, OPEN -> stack.push(new Frame(token, source, stack.peek().suppressed));
                case CLOSE -> {
                    boolean complete = true;
                    while (stack.peek().prefix()) {
                        Frame skipped = stack.pop();
                        if (!skipped.suppressed)
                            bad.add(new Span(skipped.token.start(), token.start()));
                        complete = false;
                    }
                    if (stack.size() == 1) {
                        bad.add(new Span(token.start(), token.end()));
                        continue;
                    }
                    Frame frame = stack.pop();
                    emit(stack, collection(frame, token.start(), token.end(), complete), bad);
                }
                default -> {
                    boolean dot = token.end() == token.start() + 1 && source.charAt(token.start()) == '.';
                    emit(stack, new Form(token.start(), token.end(), -1, -1, false, dot, token.complete(),
                            List.of(), stack.peek().suppressed), bad);
                }
            }
        }
        while (stack.size() > 1) {
            Frame frame = stack.pop();
            if (frame.prefix()) {
                if (!frame.suppressed) {
                    bad.add(new Span(frame.token.start(), source.length()));
                    stack.peek().valid = false;
                }
            } else
                emit(stack, collection(frame, source.length(), source.length(), false), bad);
        }
        this.tokens = List.copyOf(scanned);
        this.roots = List.copyOf(stack.peek().children);
        this.errors = List.copyOf(bad);
    }

    @Override
    public String source() { return source; }

    @Override
    public List<Form> roots() { return roots; }

    @Override
    public List<Token> tokens() { return tokens; }

    @Override
    public boolean hasError(int begin, int end) {
        for (Span error : errors)
            if (begin < error.end() && error.start() < end)
                return true;
        return false;
    }

    private Form collection(Frame frame, int close, int end, boolean closed) {
        Token opener = frame.token;
        boolean vector = source.charAt(opener.start()) == '#';
        // A form under a feature conditional may never be read: its shape is not checked.
        boolean valid = closed && frame.valid
                && (frame.suppressed || validChildren(frame.children, vector, opener.vectorLength()));
        return new Form(opener.start(), end, opener.end() - 1, close, vector, false, valid,
                List.copyOf(frame.children), frame.suppressed);
    }

    /** Children a feature conditional may drop do not count toward the list's shape. */
    private static int counted(List<Form> children) {
        int count = 0;
        for (Form child : children)
            if (!child.suppressed())
                ++count;
        return count;
    }

    private static boolean validChildren(List<Form> children, boolean vector, int length) {
        int count = counted(children);
        if (length >= 0 && (count > length || count == 0 && length > 0))
            return false;
        for (int i = 0, at = 0; i < children.size(); i++) {
            if (children.get(i).suppressed())
                continue;
            if (children.get(i).dot() && (vector || at == 0 || at != count - 2))
                return false;
            ++at;
        }
        return true;
    }

    private void emit(ArrayDeque<Frame> stack, Form value, List<Span> errors) {
        if (!value.complete() && !value.suppressed())
            errors.add(new Span(value.start(), value.end()));
        while (stack.peek().prefix()) {
            Frame prefix = stack.peek();
            prefix.valid &= value.complete() && !value.dot();
            // Feature reader macros have two inputs even though they expose at most one datum.
            if (--prefix.remaining > 0)
                return;
            stack.pop();
            value = prefixed(prefix, value, prefix.valid && prefix.token.complete());
            if (!value.complete() && !value.suppressed())
                errors.add(new Span(value.start(), value.end()));
        }
        Frame parent = stack.peek();
        if (parent.token == null && value.dot())
            errors.add(new Span(value.start(), value.end()));
        parent.children.add(value);
        if (!value.suppressed())
            parent.valid &= value.complete();
    }

    private Form prefixed(Frame frame, Form value, boolean complete) {
        Token prefix = frame.token;
        if (source.charAt(prefix.start()) == '#') {
            char dispatch = Character.toLowerCase(source.charAt(prefix.end() - 1));
            if ("acps".indexOf(dispatch) >= 0) {
                int count = counted(value.children());
                complete &= switch (dispatch) {
                    case 'p' -> source.charAt(value.start()) == '"';
                    case 'c' -> value.open() == value.start() && count == 2;
                    case 's' -> value.open() == value.start() && count % 2 == 1
                            && value.children().stream().noneMatch(child -> child.dot() && !child.suppressed());
                    default -> true;
                };
                // The payload describes one reader literal, not a list to transform in isolation.
                return new Form(prefix.start(), value.end(), -1, -1, false, false, complete, List.of(),
                        frame.suppressed);
            }
        }
        return value.prefixed(prefix, complete, frame.suppressed);
    }

    private static Token scan(String source, int at) {
        char c = source.charAt(at);
        int next = at + 1;
        if (Character.isWhitespace(c)) {
            while (next < source.length() && Character.isWhitespace(source.charAt(next)))
                ++next;
            return new Token(Role.SPACE, at, next, true);
        }
        if (c == ';') {
            while (next < source.length() && source.charAt(next) != '\n')
                ++next;
            return new Token(Role.COMMENT, at, next, true);
        }
        if (c == '(' || c == ')')
            return new Token(c == '(' ? Role.OPEN : Role.CLOSE, at, next, true);
        if (c == '"') {
            int end = quotedEnd(source, next, '"');
            return new Token(Role.STRING, at, end < 0 ? source.length() : end, end >= 0);
        }
        if (c == '\'' || c == '`' || c == ',') {
            if (c == ',' && next < source.length() && "@.".indexOf(source.charAt(next)) >= 0)
                ++next;
            return new Token(Role.PREFIX, at, next, true, 1, -1);
        }
        if (c == '#')
            return dispatch(source, at);
        int end = atomEnd(source, at);
        if (end < 0)
            return new Token(Role.ATOM, at, source.length(), false);
        boolean onlyDots = end > at + 1;
        for (int i = at; onlyDots && i < end; ++i)
            onlyDots = source.charAt(i) == '.';
        return new Token(Role.ATOM, at, end, !onlyDots);
    }

    private static Token dispatch(String source, int start) {
        int length = source.length(), p = start + 1, argument = -1;
        while (p < length && source.charAt(p) >= '0' && source.charAt(p) <= '9') {
            int digit = source.charAt(p++) - '0';
            argument = argument < 0 ? digit : (int) Math.min(Integer.MAX_VALUE, argument * 10L + digit);
        }
        if (p == length)
            return new Token(Role.OTHER, start, length, false);
        char macro = Character.toLowerCase(source.charAt(p++));
        return switch (macro) {
            case '(' -> new Token(Role.OPEN, start, p, true, 0, argument);
            case '|' -> blockComment(source, start, p, argument < 0);
            case '\\' -> character(source, start, p, argument < 0);
            case '+', '-' -> new Token(Role.PREFIX, start, p, argument < 0, 2, -1);
            case '\'', '.' -> new Token(Role.PREFIX, start, p, argument < 0, 1, -1);
            case '=' -> new Token(Role.PREFIX, start, p, argument >= 0, 1, -1);
            case '#' -> new Token(Role.ATOM, start, p, argument >= 0);
            case ':' -> dispatchAtom(source, start, p, argument < 0, false);
            case '*' -> bitVector(source, start, p, argument);
            case 'b' -> radix(source, start, p, argument < 0 ? 2 : 0);
            case 'o' -> radix(source, start, p, argument < 0 ? 8 : 0);
            case 'x' -> radix(source, start, p, argument < 0 ? 16 : 0);
            case 'r' -> radix(source, start, p, argument);
            case 'a' -> new Token(Role.PREFIX, start, p, argument >= 0, 1, -1);
            case 's', 'c', 'p' -> new Token(Role.PREFIX, start, p, argument < 0, 1, -1);
            case ';' -> new Token(Role.PREFIX, start, p, false, 1, -1);
            default -> dispatchAtom(source, start, p, false, true);
        };
    }

    private static Token radix(String source, int start, int body, int radix) {
        int end = atomEnd(source, body);
        if (end < 0)
            return new Token(Role.ATOM, start, source.length(), false);
        if (radix < 2 || radix > 36)
            return new Token(Role.ATOM, start, end, false);
        int at = body;
        if (at < end && (source.charAt(at) == '+' || source.charAt(at) == '-'))
            ++at;
        int digits = at;
        at = radixDigits(source, at, end, radix);
        boolean valid = at > digits;
        if (valid && at < end && source.charAt(at) == '/') {
            digits = ++at;
            at = radixDigits(source, at, end, radix);
            valid = at > digits;
            while (digits < at && source.charAt(digits) == '0')
                ++digits;
            valid &= digits < at;
        }
        return new Token(Role.ATOM, start, end, valid && at == end);
    }

    private static int radixDigits(String source, int at, int end, int radix) {
        while (at < end && source.charAt(at) < 128 && Character.digit(source.charAt(at), radix) >= 0)
            ++at;
        return at;
    }

    private static Token bitVector(String source, int start, int body, int length) {
        int end = atomEnd(source, body);
        if (end < 0)
            return new Token(Role.ATOM, start, source.length(), false);
        int digits = end - body;
        return new Token(Role.ATOM, start, end, radixDigits(source, body, end, 2) == end
                && (length < 0 || digits <= length && (digits > 0 || length == 0)));
    }

    private static Token dispatchAtom(String source, int start, int body, boolean valid, boolean emptyAllowed) {
        int end = atomEnd(source, body);
        return new Token(Role.ATOM, start, end < 0 ? source.length() : end,
                valid && end >= 0 && (emptyAllowed || end > body));
    }

    private static Token blockComment(String source, int start, int at, boolean valid) {
        int depth = 1;
        while (at < source.length() && depth != 0) {
            if (source.startsWith("#|", at)) {
                ++depth;
                at += 2;
            } else if (source.startsWith("|#", at)) {
                --depth;
                at += 2;
            } else
                ++at;
        }
        return new Token(Role.COMMENT, start, at, valid && depth == 0);
    }

    private static Token character(String source, int start, int at, boolean valid) {
        if (at == source.length())
            return new Token(Role.CHARACTER, start, at, false);
        int first = source.codePointAt(at);
        int end = at + Character.charCount(first);
        if (first <= Character.MAX_VALUE && !terminating((char) first) && first != '|' && first != '\\') {
            while (end < source.length() && !terminating(source.charAt(end)) && source.charAt(end) != '|')
                ++end;
        }
        return new Token(Role.CHARACTER, start, end, valid);
    }

    private static int atomEnd(String source, int at) {
        while (at < source.length() && !terminating(source.charAt(at))) {
            char c = source.charAt(at++);
            if (c == '\\') {
                if (at >= source.length())
                    return -1;
                at += Character.charCount(source.codePointAt(at));
            } else if (c == '|') {
                at = quotedEnd(source, at, '|');
                if (at < 0)
                    return -1;
            }
        }
        return at;
    }

    private static int quotedEnd(String source, int at, char quote) {
        while (at < source.length()) {
            char c = source.charAt(at++);
            if (c == quote)
                return at;
            if (c == '\\' && at < source.length())
                at += Character.charCount(source.codePointAt(at));
        }
        return -1;
    }

    private static boolean terminating(char c) {
        return Character.isWhitespace(c) || "()\";'`,".indexOf(c) >= 0;
    }
}
