/*
 * ClojureFolds.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */

package org.armedbear.j.mode.clojure;

import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.FoldCommands;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.SimpleEdit;

/**
 * The folds of a Clojure source buffer, by the reader's index rather than
 * the text: a top-level {@code (comment ...)} form folds its body, its
 * first line staying in sight; a comment head in a string, a line comment,
 * a quoted or a discarded form is none. Other lines fold by indentation, as
 * every mode's do by default. Folding everything leaves an outline: each
 * top-level form's first line.
 */
final class ClojureFolds {
    private ClojureFolds() {}

    static boolean isFoldStart(Buffer buffer, Line line) {
        return commentBody(buffer, line) != null || FoldCommands.isIndentedBelow(buffer, line);
    }

    static Line[] getFoldBelow(Buffer buffer, Line line) {
        final Line[] body = commentBody(buffer, line);
        return body != null ? body : FoldCommands.indentedBelow(buffer, line);
    }

    /** A comment form's body when line heads one; else null, to fold what line is in. */
    static Line[] getFoldRange(Buffer buffer, Line line) {
        return commentBody(buffer, line);
    }

    /** The comment forms' bodies, when the preference closes them as a file opens. */
    static List<Line[]> openFolds(Buffer buffer) {
        if (!ClojureMode.foldCommentForms())
            return List.of();
        return bodies(buffer, true);
    }

    /** Folds the body of every top-level form, comment forms among them, as one undoable fold. */
    static void foldAll(Editor editor) {
        final Buffer buffer = editor.getBuffer();
        final List<Line[]> bodies = bodies(buffer, false);
        if (bodies.isEmpty()) {
            editor.status("Nothing to fold");
            return;
        }
        editor.addUndo(SimpleEdit.FOLD);
        for (Line line = buffer.getFirstLine(); line != null; line = line.next())
            line.show();
        for (Line[] body : bodies)
            for (Line l = body[0]; l != body[1].next(); l = l.next())
                l.hide();
        buffer.renumber();
        FoldCommands.unhideDotInAllFrames(buffer);
    }

    // The lines after line through a top-level comment form's closer when
    // line starts that form; null otherwise, or when it is one line.
    private static Line[] commentBody(Buffer buffer, Line line) {
        // The reader decides; a line without the word cannot head the form,
        // so the gutter's per-line query skips the offset walk.
        if (!line.getText().contains("comment"))
            return null;
        final ClojureIndex index = currentIndex(buffer);
        if (index == null)
            return null;
        final Line[][] result = new Line[1][];
        buffer.withReadLock(() -> {
            if (buffer.getTextRevision() != index.revision())
                return;
            final int lineStart = buffer.getAbsoluteOffset(new Position(line, 0));
            final ClojureForm form = lineStart < 0 ? null : index.formAfter(lineStart);
            if (form == null || form.start() > lineStart + line.length() || !isTopLevel(form)
                    || !isComment(index, form))
                return;
            final Line last = lineOf(line, lineStart, form.end() - 1);
            if (last != line)
                result[0] = new Line[] { line.next(), last };
        });
        return result[0];
    }

    // The body lines of each top-level form that spans lines, or of each
    // comment form, in one walk of the lines alongside the forms, which are
    // in source order. The outline takes the root's children whole, so a
    // #_-discarded form folds too; a metadata descriptor is not a form.
    private static List<Line[]> bodies(Buffer buffer, boolean commentsOnly) {
        final ClojureIndex index = currentIndex(buffer);
        if (index == null)
            return List.of();
        final List<Line[]> bodies = new ArrayList<>();
        buffer.withReadLock(() -> {
            if (buffer.getTextRevision() != index.revision())
                return;
            Line line = buffer.getFirstLine();
            int lineStart = 0;
            for (ClojureForm form : index.root().children()) {
                if (line == null)
                    break;
                if (form.isMetadataDescriptor() || commentsOnly && !isComment(index, form))
                    continue;
                while (line.next() != null && lineStart + line.length() < form.start()) {
                    lineStart += line.length() + 1;
                    line = line.next();
                }
                final Line head = line;
                while (line.next() != null && lineStart + line.length() < form.end() - 1) {
                    lineStart += line.length() + 1;
                    line = line.next();
                }
                if (line != head)
                    bodies.add(new Line[] { head.next(), line });
            }
        });
        return bodies;
    }

    // The line holding offset, walking down from line, which starts at lineStart.
    private static Line lineOf(Line line, int lineStart, int offset) {
        while (line.next() != null && lineStart + line.length() < offset) {
            lineStart += line.length() + 1;
            line = line.next();
        }
        return line;
    }

    private static ClojureIndex currentIndex(Buffer buffer) {
        if (!(buffer.getFormatter() instanceof ClojureFormatter formatter))
            return null;
        final ClojureIndexProvider.Snapshot snapshot = formatter.index();
        return snapshot != null && snapshot.buffer() == buffer && snapshot.isCurrent() ? snapshot.index() : null;
    }

    private static boolean isTopLevel(ClojureForm form) {
        final ClojureForm parent = form.parent();
        return parent != null && parent.formIndex() == 0;
    }

    // A closed, unprefixed list headed by comment: the macro call whose body
    // a file load reads but never evaluates. A quoted one is data.
    private static boolean isComment(ClojureIndex index, ClojureForm form) {
        if (form.delimiter() != '(' || !form.prefixes().isEmpty() || !form.isComplete() || form.isDiscarded())
            return false;
        final List<ClojureForms.Value> values = index.logicalForms().values(form);
        if (values.isEmpty())
            return false;
        final String head = values.get(0).symbol();
        return "comment".equals(head) || "clojure.core/comment".equals(head);
    }
}
