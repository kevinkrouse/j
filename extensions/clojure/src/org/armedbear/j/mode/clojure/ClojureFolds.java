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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.FoldCommands;
import org.armedbear.j.Line;
import org.armedbear.j.SimpleEdit;

/**
 * The reader index identifies top-level {@code (comment ...)} forms to fold
 * under their first line. Text in strings and line comments does not count;
 * quoted and discarded forms are excluded. Other folds use indentation.
 * Folding everything leaves the first line of each top-level form visible.
 */
final class ClojureFolds {
    private ClojureFolds() {}

    static boolean isFoldStart(Buffer buffer, Line line) {
        return commentEnd(buffer, line, false) != null || FoldCommands.isIndentedBelow(buffer, line);
    }

    static Line[] getFoldBelow(Buffer buffer, Line line) {
        final Line[] body = commentBody(buffer, line, false);
        return body != null ? body : FoldCommands.indentedBelow(buffer, line);
    }

    /** A comment form's body when line heads one; else null, to fold what line is in. */
    static Line[] getFoldRange(Buffer buffer, Line line) {
        return commentBody(buffer, line, true);
    }

    /** The comment forms' bodies, when the preference closes them as a file opens. */
    static List<Line[]> openFolds(Buffer buffer) {
        if (!ClojureMode.foldCommentForms())
            return List.of();
        final CommentBodies comments = commentBodies(buffer, true);
        if (comments == null || comments.ends().isEmpty())
            return List.of();
        final List<Line[]> bodies = new ArrayList<>(comments.ends().size());
        comments.ends().forEach((head, end) -> bodies.add(new Line[] { head.next(), end }));
        return bodies;
    }

    /** Folds the body of every top-level form, comment forms among them, as one undoable fold. */
    static void foldAll(Editor editor) {
        final Buffer buffer = editor.getBuffer();
        final List<Line[]> bodies = bodies(buffer);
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

    record CommentBodies(long revision, Map<Line, Line> ends) {}

    private static Line[] commentBody(Buffer buffer, Line line, boolean immediate) {
        final Line end = commentEnd(buffer, line, immediate);
        return end == null ? null : new Line[] { line.next(), end };
    }

    private static Line commentEnd(Buffer buffer, Line line, boolean immediate) {
        final CommentBodies comments = commentBodies(buffer, immediate);
        return comments == null ? null : comments.ends().get(line);
    }

    private static CommentBodies commentBodies(Buffer buffer, boolean immediate) {
        if (!(buffer.getFormatter() instanceof ClojureFormatter formatter))
            return null;
        final CommentBodies cached = formatter.commentBodies;
        if (cached != null && cached.revision() == buffer.getTextRevision())
            return cached;
        if (immediate) {
            final CommentBodies read = readCommentBodies(buffer, formatter);
            if (read == null || read.revision() != buffer.getTextRevision() || buffer.getFormatter() != formatter)
                return null;
            installCommentBodies(buffer, formatter, read);
            return read;
        }
        // Gutter queries only read the published map. Coalesce misses while the reader catches up.
        if (formatter.readingCommentBodies.compareAndSet(false, true)) {
            Thread.ofVirtual().name("clojure-comment-folds").start(() -> {
                CommentBodies read = null;
                try {
                    read = readCommentBodies(buffer, formatter);
                } finally {
                    final CommentBodies finished = read;
                    SwingUtilities.invokeLater(() -> {
                        formatter.readingCommentBodies.set(false);
                        if (buffer.getFormatter() != formatter)
                            return;
                        if (finished != null && finished.revision() == buffer.getTextRevision()) {
                            installCommentBodies(buffer, formatter, finished);
                        } else {
                            // The text changed while the job ran; a cached miss must be asked again.
                            buffer.foldsChanged();
                            buffer.repaint();
                        }
                    });
                }
            });
        }
        return null;
    }

    private static void installCommentBodies(Buffer buffer, ClojureFormatter formatter, CommentBodies read) {
        final CommentBodies cached = formatter.commentBodies;
        if (cached != null && cached.revision() == read.revision())
            return;
        formatter.commentBodies = read;
        buffer.foldsChanged();
        buffer.repaint();
    }

    private static CommentBodies readCommentBodies(Buffer buffer, ClojureFormatter formatter) {
        final ClojureIndex index = currentIndex(buffer);
        if (index == null)
            return null;
        final CommentBodies[] result = new CommentBodies[1];
        buffer.withReadLock(() -> {
            if (buffer.getTextRevision() != index.revision() || buffer.getFormatter() != formatter)
                return;
            final Map<Line, Line> ends = new LinkedHashMap<>();
            forEachBody(buffer, index, true, ends::put);
            result[0] = new CommentBodies(index.revision(), ends);
        });
        return result[0];
    }

    // The body lines of each top-level form that spans lines, or of each
    // comment form, in one walk of the lines alongside the forms, which are
    // in source order. The outline takes the root's children whole, so a
    // #_-discarded form folds too; a metadata descriptor is not a form.
    private static List<Line[]> bodies(Buffer buffer) {
        final ClojureIndex index = currentIndex(buffer);
        if (index == null)
            return List.of();
        final List<Line[]> bodies = new ArrayList<>();
        buffer.withReadLock(() -> {
            if (buffer.getTextRevision() != index.revision())
                return;
            forEachBody(buffer, index, false, (head, end) -> bodies.add(new Line[] { head.next(), end }));
        });
        return bodies;
    }

    private static void forEachBody(Buffer buffer, ClojureIndex index, boolean commentsOnly,
            BiConsumer<Line, Line> body) {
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
                body.accept(head, line);
        }
    }

    private static ClojureIndex currentIndex(Buffer buffer) {
        if (!(buffer.getFormatter() instanceof ClojureFormatter formatter))
            return null;
        final ClojureIndexProvider.Snapshot snapshot = formatter.index();
        return snapshot != null && snapshot.buffer() == buffer && snapshot.isCurrent() ? snapshot.index() : null;
    }

    // A closed, unprefixed list headed by comment: the macro call whose body
    // a file load reads but never evaluates. A quoted one is data.
    private static boolean isComment(ClojureIndex index, ClojureForm form) {
        if (form.delimiter() != '(' || !form.prefixes().isEmpty() || !form.isComplete() || form.isDiscarded())
            return false;
        final ClojureForms.Value first = index.logicalForms().cursor(form).next();
        final String head = first == null ? null : first.symbol();
        return "comment".equals(head) || "clojure.core/comment".equals(head);
    }
}
