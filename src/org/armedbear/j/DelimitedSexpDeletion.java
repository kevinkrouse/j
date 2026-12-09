/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.armedbear.j.DelimitedSexpEditing.*;

import java.util.ArrayDeque;
import java.util.List;

final class DelimitedSexpDeletion {
    private record Pairs(boolean balanced, int opener, int closer, boolean crossesSelection) {}
    private static final Pairs UNBALANCED = new Pairs(false, -1, -1, false);

    private DelimitedSexpDeletion() {}

    static boolean delete(DelimitedSexpEditing editing, Editor editor, Reader reader, boolean backward) {
        Buffer buffer = editor.getBuffer();
        boolean strict = buffer.getBooleanProperty(Property.STRICT_STRUCTURAL_EDITING);
        if (editor.getMark() != null)
            return deleteSelection(editing, editor, reader, strict);

        int caret = buffer.getAbsoluteOffset(editor.getDot());
        int target = backward ? caret - 1 : caret;
        Lexeme token = lexemeAt(reader, target);
        if (token == null)
            return false;
        if (token.role() == Role.CHARACTER && (target <= token.start() + 1
                || reader.source().codePointCount(token.start() + 2, token.end()) == 1))
            return remove(editor, token.start(), token.end());
        if (!strict)
            return false;
        if (!delimiter(token, target)) {
            // Ordinary deletion may break the token around the target (an escape
            // backslash, a |symbol| bar), so reparse before allowing it. A block
            // comment is protected the same way: its delimiters are #| and |#, not
            // a single matched character.
            if (token.role() != Role.STRING && token.role() != Role.ATOM && token.role() != Role.COMMENT)
                return false;
            return editing.validChange(reader, new Change(target, target + 1, "", target))
                    ? remove(editor, target, target + 1)
                    : refuse(editor, "Cannot delete part of a reader token; use a force deletion");
        }
        if (backward && buffer.isAfterProvisionalDelimiter(editor.getDot()))
            return remove(editor, target, target + 1);
        if (reader.isDiscarded(target))
            return refuse(editor, "Use a force deletion to change a delimiter within a discarded datum");

        List<? extends Datum> roots = reader.roots();
        int rootIndex = after(roots, target);
        if (rootIndex == roots.size() || roots.get(rootIndex).start() > target)
            return remove(editor, target, target + 1);
        Datum root = roots.get(rootIndex);
        Pairs pairs = checkPairs(reader, root, target, -1, -1);
        if (!pairs.balanced() || pairs.opener() < 0)
            return remove(editor, target, target + 1);
        if (pairs.opener() < caret && caret <= pairs.closer() && empty(reader, pairs, token.role() == Role.STRING)) {
            Datum owner;
            if (token.role() == Role.STRING)
                owner = current(reader, pairs.opener());
            else {
                Context context = collection(reader, pairs.opener(), true);
                owner = context != null && context.form().open() == pairs.opener() ? context.form() : null;
            }
            if (owner == null)
                return refuse(editor, "Cannot isolate the empty reader form");
            List<? extends Lexeme> tokens = reader.tokens();
            for (int i = tokenAfter(reader, owner.start()); i < tokens.size(); i++) {
                Lexeme prefix = tokens.get(i);
                if (prefix.start() >= pairs.opener())
                    break;
                if (prefix.role() == Role.COMMENT || reader.isDiscarded(prefix.end() - 1))
                    return refuse(editor, "Empty form has a comment or discarded datum between its prefixes");
            }
            return remove(editor, owner.start(), pairs.closer() + 1);
        }
        return refuse(editor, "Matched delimiter; use a structural command or force deletion");
    }

    private static boolean deleteSelection(DelimitedSexpEditing editing, Editor editor, Reader reader, boolean strict) {
        Region selection = Region.ofSelection(editor);
        if (selection == null) {
            // A column selection is ordinary block editing; only strict mode refuses it.
            if (!strict)
                return false;
            return refuse(editor, "Structural deletion requires a contiguous selection");
        }
        Buffer buffer = editor.getBuffer();
        int begin = buffer.getAbsoluteOffset(selection.getBegin()), end = buffer.getAbsoluteOffset(selection.getEnd());
        if (begin == end)
            return false;
        Lexeme first = lexemeAt(reader, begin), last = lexemeAt(reader, end);
        int start = role(first) == Role.CHARACTER ? first.start() : begin;
        int finish = role(last) == Role.CHARACTER && end != last.start() ? last.end() : end;
        if (strict) {
            if (reader.cutsDiscardedDatum(start, finish))
                return refuse(editor, "Selection splits a discarded datum");
            List<? extends Datum> roots = reader.roots();
            for (int i = after(roots, start); i < roots.size(); i++) {
                Datum root = roots.get(i);
                if (root.start() >= finish)
                    break;
                if (start <= root.start() && root.end() <= finish)
                    continue;
                Pairs pairs = checkPairs(reader, root, -1, start, finish);
                if (pairs.balanced() && pairs.crossesSelection())
                    return refuse(editor, "Selection splits a matched delimiter pair");
            }
            if (!editing.validChange(reader, new Change(start, finish, "", start)))
                return refuse(editor, "Selection breaks a reader token; use a force deletion");
        }
        return remove(editor, start, finish);
    }

    private static boolean empty(Reader reader, Pairs pairs, boolean string) {
        if (string)
            return pairs.opener() + 1 == pairs.closer();
        for (int i = pairs.opener() + 1; i < pairs.closer(); i++)
            if (!Character.isWhitespace(reader.source().charAt(i)))
                return false;
        return true;
    }

    private static boolean delimiter(Lexeme token, int target) {
        return switch (token.role()) {
            case OPEN -> target == token.end() - 1;
            case CLOSE -> target == token.start();
            case STRING -> target == token.start() || token.complete() && target == token.end() - 1;
            default -> false;
        };
    }

    private static Pairs checkPairs(Reader reader, Datum root, int target, int begin, int end) {
        // Dotted-list validity and pending prefixes do not participate in incremental deletion.
        ArrayDeque<Lexeme> stack = new ArrayDeque<>();
        List<? extends Lexeme> tokens = reader.tokens();
        String s = reader.source();
        int opener = -1, closer = -1;
        boolean crossing = false;
        for (int i = tokenAfter(reader, root.start()); i < tokens.size(); i++) {
            Lexeme token = tokens.get(i);
            if (token.start() >= root.end())
                break;
            int first, last;
            switch (token.role()) {
                case OPEN -> {
                    stack.push(token);
                    continue;
                }
                case CLOSE -> {
                    if (stack.isEmpty())
                        return UNBALANCED;
                    first = stack.pop().end() - 1;
                    last = token.start();
                    if (!(s.charAt(first) == '(' && s.charAt(last) == ')' || s.charAt(first) == '[' && s.charAt(last) == ']'))
                        return UNBALANCED;
                }
                case STRING -> {
                    if (!token.complete())
                        return UNBALANCED;
                    first = token.start();
                    last = token.end() - 1;
                }
                default -> { continue; }
            }
            if (target == first || target == last) {
                opener = first;
                closer = last;
            }
            if (begin >= 0 && (begin <= first && first < end) != (begin <= last && last < end))
                crossing = true;
        }
        return stack.isEmpty() ? new Pairs(true, opener, closer, crossing) : UNBALANCED;
    }

    private static boolean remove(Editor editor, int begin, int end) {
        apply(editor, new Change(begin, end, "", begin));
        return true;
    }

    private static boolean refuse(Editor editor, String reason) {
        editor.status(reason);
        return true;
    }
}
