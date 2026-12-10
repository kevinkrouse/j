/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import org.armedbear.j.Buffer;
import org.armedbear.j.DelimitedSexpEditing;
import org.armedbear.j.Editor;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.Region;
import org.armedbear.j.StructuralEditing;
import org.armedbear.j.extension.clojure.ClojureReplBuffer;

final class ClojureStructuralEditing implements StructuralEditing {
    static final ClojureStructuralEditing INSTANCE = new ClojureStructuralEditing();
    private ClojureStructuralEditing() {}

    @Override
    public boolean supports(Operation operation) {
        return switch (operation) {
            case FORWARD_SEXP, BACKWARD_SEXP, MARK_SEXP, DOWN_LIST, BACKWARD_UP_LIST,
                    CONTAINING_FORM, DELETE_BACKWARD, DELETE_FORWARD, WRAP_SELECTION,
                    SLURP_FORWARD, SLURP_BACKWARD, BARF_FORWARD, BARF_BACKWARD, RAISE_SEXP,
                    SPLICE_SEXP, SPLICE_KILLING_FORWARD, SPLICE_KILLING_BACKWARD, SPLIT_SEXP,
                    JOIN_SEXP, WRAP_PARENS, WRAP_BRACKETS, WRAP_BRACES, WRAP_QUOTES,
                    DRAG_SEXP_FORWARD, DRAG_SEXP_BACKWARD, INSERT_AT_HEAD, INSERT_AT_TAIL -> true;
            case ELEMENTS -> true;
            default -> false;
        };
    }

    @Override
    public boolean sexpSentenceMotions() {
        return true;
    }

    @Override
    public Structure structure(Buffer buffer, Position position) {
        Source source = Source.capture(buffer);
        int caret = source == null ? -1 : source.offset(position);
        if (caret < 0 || caret > source.index().length())
            return null;
        ClojureIndex index = source.index();
        ClojureForms forms = index.logicalForms();
        ClojureForm inner = forms.containingCollection(caret);
        if (inner.open() != null && (!inner.isComplete() || !forms.validSpan(inner.start(), inner.end())))
            return null;
        java.util.ArrayList<Level> levels = new java.util.ArrayList<>();
        for (ClojureForm form = inner;; form = forms.containingCollection(form.open().start())) {
            ClojureForm level = form;
            if (form.open() == null) {
                levels.add(Level.lazy(null, () -> elements(forms, level)));
                break;
            }
            levels.add(Level.lazy(element(forms.valueForForm(form)), () -> elements(forms, level)));
        }
        ClojureSource text = index.source();
        ClojureToken token = caret < index.length() ? index.tokenAt(caret) : null;
        Element literal = null;
        if (token != null && (token.role() == ClojureTokenRole.STRING || token.role() == ClojureTokenRole.REGEX)) {
            boolean complete = !token.isProvisional() && !token.isInvalid();
            literal = new Element(token.start(), token.start(),
                    token.start() + (token.role() == ClojureTokenRole.REGEX ? 2 : 1),
                    complete ? token.end() - 1 : token.end(), token.end(), ElementKind.STRING, complete);
        } else if (token != null && token.role() == ClojureTokenRole.COMMENT) {
            int end = token.end();
            while (end > token.start() && (text.charAt(end - 1) == '\n' || text.charAt(end - 1) == '\r'))
                --end;
            literal = new Element(token.start(), token.start(), token.start(), end, end, ElementKind.COMMENT, true);
        }
        return new Structure(caret, literal, java.util.List.copyOf(levels), source::position,
                p -> p >= 0 && p < text.length() && (Character.isWhitespace(text.charAt(p)) || text.charAt(p) == ','));
    }

    /** Every value directly inside a form, discarded ones too: {@code #_x} is an element to the motions. */
    private static java.util.List<Element> elements(ClojureForms forms, ClojureForm form) {
        java.util.ArrayList<Element> elements = new java.util.ArrayList<>();
        ClojureForms.Cursor cursor = forms.cursor(form);
        for (ClojureForms.Value value; (value = cursor.nextRaw()) != null;)
            elements.add(element(value));
        return elements;
    }

    private static Element element(ClojureForms.Value value) {
        ClojureForm form = value.form();
        if (form != null && form.open() != null) {
            int innerEnd = form.close() == null ? form.end() : form.close().start();
            return new Element(value.start(), form.open().start(), form.open().end(), innerEnd, value.end(),
                    ElementKind.FORM, value.complete());
        }
        ClojureToken token = value.token();
        int open = token == null ? value.start() : token.start();
        if (token != null && (token.role() == ClojureTokenRole.STRING || token.role() == ClojureTokenRole.REGEX))
            return new Element(value.start(), open, open + (token.role() == ClojureTokenRole.REGEX ? 2 : 1),
                    value.complete() ? value.end() - 1 : value.end(), value.end(), ElementKind.STRING, value.complete());
        return new Element(value.start(), open, open, value.end(), value.end(), ElementKind.ATOM, value.complete());
    }

    private static ClojureIndexProvider.Snapshot snapshot(Buffer buffer) {
        if (!(buffer.getFormatter() instanceof ClojureFormatter formatter))
            return null;
        ClojureIndexProvider.Snapshot snapshot = formatter.index();
        return snapshot != null && snapshot.buffer() == buffer && snapshot.isCurrent() ? snapshot : null;
    }

    /** Offsets in the reader start at the prompt boundary, never at the start of the transcript. */
    private record Source(Buffer buffer, ClojureIndex index, ClojureIndexProvider.Snapshot file,
                          ClojureReplSourceView input) {
        static Source capture(Buffer buffer) {
            if (buffer instanceof ClojureReplBuffer repl) {
                if (!repl.hasLiveInput() || repl.inputMode() != ClojureReplBuffer.InputMode.CODE)
                    return null;
                var view = repl.sourceView();
                return view == null ? null : new Source(buffer, view.index(), null, view);
            }
            var file = snapshot(buffer);
            return file == null ? null : new Source(buffer, file.index(), file, null);
        }

        boolean isCurrent() {
            return file != null ? file.isCurrent() : ((ClojureReplBuffer) buffer).sourceView() == input;
        }

        int offset(Position pos) {
            return input == null ? buffer.getAbsoluteOffset(pos)
                    : ClojureReplPairMatcher.sourceOffset((ClojureReplBuffer) buffer, input, pos);
        }

        Position position(int offset) {
            return input == null ? buffer.getPosition(offset)
                    : ClojureReplPairMatcher.physicalPosition((ClojureReplBuffer) buffer, offset);
        }
    }

    static boolean insertCharacterLiteral(Editor editor, char c) {
        Position dot = editor.getDot();
        if ("()[]{}\"".indexOf(c) < 0 || dot.getOffset() == 0 || dot.getOffset() > dot.getLine().length()
                || dot.getLine().charAt(dot.getOffset() - 1) != '\\')
            return false;
        Source source = Source.capture(editor.getBuffer());
        int at = source == null ? -1 : source.offset(dot);
        ClojureToken token = at <= 0 ? null : source.index().tokenAt(at - 1);
        if (token == null || token.role() != ClojureTokenRole.CHARACTER || token.start() != at - 1)
            return false;
        editor.insertChar(c);
        return true;
    }

    @Override
    public Position move(Buffer buffer, Position position, Operation operation) {
        Source source = Source.capture(buffer);
        int caret = source == null ? -1 : source.offset(position);
        if (caret < 0)
            return null;
        int target = source.index().logicalForms().move(caret, operation);
        return target < 0 || !source.isCurrent() ? null : source.position(target);
    }

    @Override
    public void edit(Editor editor, Operation operation, String args) {
        Source source = Source.capture(editor.getBuffer());
        int caret = source == null ? -1 : source.offset(editor.getDot());
        if (caret < 0) {
            refuse(editor, "Structural editing needs a Clojure form in editable code");
            return;
        }
        Args words = Args.parse(args);
        switch (operation) {
            case WRAP_PARENS -> wrapForm(editor, source, caret, '(', ')', words);
            case WRAP_BRACKETS -> wrapForm(editor, source, caret, '[', ']', words);
            case WRAP_BRACES -> wrapForm(editor, source, caret, '{', '}', words);
            case WRAP_QUOTES -> wrapForm(editor, source, caret, '"', '"', words);
            default -> {
                if (editor.getMark() != null) {
                    refuse(editor, "Clear the selection before changing the enclosing form");
                    return;
                }
                ClojureStructuralEdit change = operation == Operation.SPLIT_SEXP || operation == Operation.JOIN_SEXP
                        ? ClojureSplitJoin.plan(source.index(), caret, operation)
                        : ClojureCollectionEdits.plan(source.index(), caret, operation, words);
                if (change == null || !ClojureStructuralValidation.accepts(source.index(), change)) {
                    refuse(editor, operation + " needs complete, compatible forms and reader boundaries");
                    return;
                }
                apply(editor, source, change.begin(), change.end(), change.replacement(), change.caret(), -1);
            }
        }
    }

    private static void wrapForm(Editor editor, Source source, int caret, char opener, char closer,
            Args words) {
        if (editor.getMark() != null) {
            // A selection is wrapped as it stands; form has no extra meaning there.
            Region selection = Region.ofSelection(editor);
            if (selection == null) {
                refuse(editor, "Wrapping requires a contiguous selection of complete forms or literal text");
                return;
            }
            // Vim's visual selection is always forward, so with a word tail alone tells
            // head from tail; without one the caret keeps the direction-derived place.
            boolean forward = source.offset(editor.getMark()) <= caret;
            wrap(editor, source, source.offset(selection.getBegin()), source.offset(selection.getEnd()),
                    opener, closer, true, forward, words.any() ? words.tail() : forward,
                    words.insert() && !words.tail(), words.insert());
            return;
        }

        ClojureToken token = source.index().tokenAt(caret);
        if (token != null && (token.role() == ClojureTokenRole.COMMENT || token.isDiscarded())) {
            refuse(editor, "Select the text to wrap it within a comment or discarded form");
            return;
        }
        ClojureForms forms = source.index().logicalForms();
        ClojureForm parent = forms.containingCollection(caret);
        if (words.form()) {
            // The enclosing form itself is wrapped; the caret may sit on its opener or
            // on a reader prefix before it.
            ClojureForm opened = ClojureCollectionEdits.openedAt(forms, parent, caret);
            ClojureForm form = opened != null ? opened : parent;
            if (form.open() == null || !form.isComplete() || form.close() == null) {
                refuse(editor, "No complete form to wrap");
                return;
            }
            wrap(editor, source, form.start(), form.end(), opener, closer, false, true, words.tail(),
                    words.insert() && !words.tail(), words.insert());
            return;
        }
        ClojureForms.Value value = null;
        for (var candidate : forms.values(parent)) {
            if (candidate.end() > caret) {
                if (value == null || candidate.start() <= caret)
                    value = candidate;
                break;
            }
            if (candidate.end() == caret)
                value = candidate;
        }
        if (value == null && parent.open() != null)
            value = forms.valueForForm(parent);
        if (value == null || !value.complete()) {
            refuse(editor, "No complete form to wrap");
            return;
        }
        wrap(editor, source, value.start(), value.end(), opener, closer, false, true, words.tail(),
                words.insert() && !words.tail(), words.insert());
    }

    @Override
    public Selection expandSelection(Buffer buffer, Position dot, Position mark) {
        Source source = Source.capture(buffer);
        int caret = source == null ? -1 : source.offset(dot);
        // Transcript text, or input the reader cannot see, is the bracket fallback's.
        if (caret < 0)
            throw new UnsupportedOperationException("No reader view at the caret");
        ClojureForms forms = source.index().logicalForms();
        if (mark == null || mark.equals(dot)) {
            // First use: the form whose opener or prefix the caret is on, else the form
            // just closed before it, else the innermost form containing it, else the
            // top-level form after it.
            ClojureForm parent = forms.containingCollection(caret);
            ClojureForm form = ClojureCollectionEdits.openedAt(forms, parent, caret);
            if (form == null) {
                for (ClojureForms.Value v : forms.values(parent)) {
                    if (v.end() == caret && v.form() != null)
                        form = v.form();
                    else if (v.end() > caret)
                        break;
                }
            }
            if (form == null)
                form = parent;
            if (form.open() == null) {
                // The top-level value under the caret, an atom included, before any later collection.
                for (ClojureForms.Value v : forms.values(form)) {
                    if (v.start() > caret)
                        break;
                    if (v.end() > caret)
                        return v.complete() ? new Selection(source.position(v.start()), source.position(v.end()))
                                : null;
                }
                ClojureForm next = null;
                for (ClojureForm child : source.index().root().children())
                    if (child.open() != null && child.end() > caret) {
                        next = child;
                        break;
                    }
                form = next != null ? next : source.index().formBefore(caret);
                if (form == null || form.open() == null)
                    return null;
            }
            if (!form.isComplete() || form.isDiscarded())
                return null;
            return new Selection(source.position(form.start()), source.position(form.end()));
        }
        // Grow to the form enclosing the whole selection, climbing until one covers it.
        // A selection grown to whole lines reaches past its form's closer, so the
        // outermost form still containing its start is the fallback.
        int begin = source.offset(mark.isBefore(dot) ? mark : dot);
        int end = source.offset(mark.isBefore(dot) ? dot : mark);
        if (begin < 0 || end < 0)
            throw new UnsupportedOperationException("No reader view of the selection");
        Selection best = null;
        for (int probe = begin;;) {
            ClojureForm form = forms.containingCollection(probe);
            if (form.open() == null)
                break;
            if (form.start() <= begin && form.end() >= end && (form.start() < begin || form.end() > end))
                return new Selection(source.position(form.start()), source.position(form.end()));
            best = new Selection(source.position(form.start()), source.position(form.end()));
            if (form.start() >= probe)
                break;
            probe = form.start();
        }
        return best != null && !(source.offset(best.begin()) == begin && source.offset(best.end()) == end)
                ? best : null;
    }

    @Override
    public boolean delete(Editor editor, boolean backward, boolean protectStructure) {
        Buffer buffer = editor.getBuffer();
        Region selection = Region.ofSelection(editor);
        if (editor.getMark() != null && selection == null)
            return refuse(editor, "Structural deletion requires a contiguous selection");
        Source source = Source.capture(buffer);
        if (source == null)
            return refuse(editor, "Reader context is unavailable; deletion refused");
        int caret = source.offset(selection == null ? editor.getDot() : selection.getEnd());
        int anchor = selection == null ? -1 : source.offset(selection.getBegin());
        if (caret < 0 || selection != null && anchor < 0)
            return refuse(editor, "Cannot edit protected transcript");
        if (anchor == caret)
            return false;
        var decision = ClojureStructuralDeletion.decide(source.index(), caret, anchor, backward,
                protectStructure && buffer.getBooleanProperty(Property.STRICT_STRUCTURAL_EDITING),
                backward && selection == null && buffer.isAfterProvisionalDelimiter(editor.getDot()));
        if (decision == null) {
            if (selection == null)
                return false;
            apply(editor, source, anchor, caret, "", anchor, -1);
            return true;
        }
        if (decision.refusal() != null)
            return refuse(editor, decision.refusal());
        apply(editor, source, decision.begin(), decision.end(), "", decision.begin(), -1);
        return true;
    }

    @Override
    public boolean wrapSelection(Editor editor, char opener, char closer) {
        if (editor.getMark() != null && editor.getMark().equals(editor.getDot()))
            return false;
        if (editor.getMark() == null || editor.isColumnSelection())
            return refuse(editor, "Wrapping requires a non-column selection");
        Buffer buffer = editor.getBuffer();
        Source snapshot = Source.capture(buffer);
        if (snapshot == null)
            return refuse(editor, "Reader context is unavailable; wrapping refused");
        int caret = snapshot.offset(editor.getDot()), anchor = snapshot.offset(editor.getMark());
        wrap(editor, snapshot, Math.min(caret, anchor), Math.max(caret, anchor), opener, closer, true,
                anchor < caret, anchor < caret, false, false);
        return true;
    }

    /** insert: the caret is left in the wrapper to type into, so a new map may lack its key or value. */
    private static void wrap(Editor editor, Source source, int begin, int end, char opener, char closer,
            boolean selected, boolean forward, boolean caretAfterCloser, boolean headSpace, boolean insert) {
        ClojureWrapping.Result result;
        switch (ClojureWrapping.prepare(source.index(), begin, end, opener, closer, insert, headSpace)) {
            case ClojureWrapping.Result prepared -> result = prepared;
            case ClojureWrapping.Refusal refusal -> {
                refuse(editor, refusal.reason());
                return;
            }
        }
        // The prepared text holds the separating space; at the head, the caret sits before it.
        int innerStart = begin + result.prefixLength() + (headSpace ? 1 : 0);
        int innerEnd = innerStart + result.contentLength();
        int caret = caretAfterCloser ? innerEnd : begin + result.prefixLength();
        // insert readies the caret for typing, so the selection is consumed: only the caret remains.
        int anchor = !selected || insert ? -1 : forward ? innerStart : innerEnd;
        apply(editor, source, begin, end, result.text(), caret, anchor);
    }

    private static void apply(Editor editor, Source source, int begin, int end, String replacement,
            int caret, int anchor) {
        if (!source.isCurrent()) {
            refuse(editor, "Reader context changed; edit refused");
            return;
        }
        DelimitedSexpEditing.apply(editor, source.position(begin), source.position(end), replacement,
                source::position, caret, anchor);
    }

    static boolean delimiter(Buffer buffer, Line line, int offset, char delimiter) {
        if (line == null || offset < 0 || offset >= line.length())
            return false;
        try {
            buffer.lockRead();
        }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            Source snapshot = Source.capture(buffer);
            if (snapshot == null)
                return false;
            int absolute = snapshot.offset(new Position(line, offset));
            if (absolute < 0 || absolute >= snapshot.index().length())
                return false;
            ClojureToken token = snapshot.index().tokenAt(absolute);
            if (token == null || snapshot.index().source().charAt(absolute) != delimiter)
                return false;
            if (token.role() == ClojureTokenRole.OPEN || token.role() == ClojureTokenRole.CLOSE)
                return token.delimiter() == delimiter;
            if (delimiter != '"' || token.isInvalid()
                    || token.role() != ClojureTokenRole.STRING && token.role() != ClojureTokenRole.REGEX)
                return false;
            int opening = token.start() + (token.role() == ClojureTokenRole.REGEX ? 1 : 0);
            return absolute == opening || !token.isProvisional() && absolute == token.end() - 1;
        }
        finally { buffer.unlockRead(); }
    }

    private static boolean refuse(Editor editor, String reason) {
        editor.status(reason);
        return true;
    }
}
