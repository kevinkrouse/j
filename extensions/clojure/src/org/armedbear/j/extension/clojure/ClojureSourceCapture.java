/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.List;
import java.util.Objects;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.Position;
import org.armedbear.j.Region;
import org.armedbear.j.mode.clojure.ClojureIndex;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureReader;
import org.armedbear.j.mode.clojure.ClojureSourceNamespace;
import org.armedbear.j.mode.clojure.ClojureSourceSelection;

/**
 * Captures the editor's exact source, coordinates and governing {@code ns}
 * form before any asynchronous work, all from one buffer text snapshot.
 */
final class ClojureSourceCapture {
    enum Kind { REGION, DEFN, CURRENT_FORM, LAST_EXPRESSION, FILE, NAMESPACE }

    /**
     * {@code namespace} is the ns form governing {@code source}'s start, or null
     * when the file has none; {@code declarations} lists every ns form of a FILE
     * capture, in order, and is empty for other kinds.
     */
    record Captured(Buffer buffer, String source, String path, String filename, int line, int column,
            ClojureSourceNamespace.Declared namespace, List<ClojureSourceNamespace.Declared> declarations) {}

    private ClojureSourceCapture() {}

    static Captured capture(Editor editor, Kind kind) {
        Objects.requireNonNull(editor);
        Buffer buffer = editor.getBuffer();
        if (buffer == null || !(buffer.getMode() instanceof ClojureMode))
            throw new IllegalArgumentException("Not in a Clojure source buffer");
        File file = buffer.getFile();
        if (file == null || file.isRemote() || file.canonicalPath() == null)
            throw new IllegalArgumentException("Clojure source must have a local file");
        String text;
        int caret;
        int anchor;
        try {
            buffer.lockRead();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Source capture interrupted", interrupted);
        }
        try {
            Position dot = editor.getDot();
            if (dot == null)
                throw new IllegalArgumentException("No source position");
            // The selection as the user sees it: vim's includes the character
            // under the caret, or whole lines.
            Region region = kind == Kind.REGION ? Region.ofSelection(editor) : null;
            if (kind == Kind.REGION && region == null)
                throw new IllegalArgumentException("Select a contiguous source region first");
            text = buffer.getText();
            caret = region == null ? buffer.getAbsoluteOffset(dot) : buffer.getAbsoluteOffset(region.getEnd());
            anchor = region == null ? caret : buffer.getAbsoluteOffset(region.getBegin());
        } finally {
            buffer.unlockRead();
        }
        ClojureIndex index = ClojureReader.parse(text);
        int start;
        int end;
        switch (kind) {
            case REGION -> {
                start = Math.min(caret, anchor);
                end = Math.max(caret, anchor);
                if (start == end)
                    throw new IllegalArgumentException("Select a non-empty source region first");
            }
            case FILE, NAMESPACE -> { start = 0; end = text.length(); }
            case DEFN, CURRENT_FORM, LAST_EXPRESSION -> {
                ClojureSourceSelection.Selection selected = switch (kind) {
                    case DEFN -> ClojureSourceSelection.defn(index, caret);
                    case CURRENT_FORM -> ClojureSourceSelection.currentForm(index, caret);
                    default -> ClojureSourceSelection.lastExpression(index, caret);
                };
                start = selected.start();
                end = selected.end();
            }
            default -> throw new IllegalStateException("Unknown source request");
        }
        int line = 1;
        int lineStart = 0;
        for (int i = 0; i < start; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                lineStart = i + 1;
            }
        }
        return new Captured(buffer, text.substring(start, end), file.canonicalPath(), file.getName(), line,
                start - lineStart, ClojureSourceNamespace.find(index, kind == Kind.NAMESPACE ? caret : start).orElse(null),
                kind == Kind.FILE ? ClojureSourceNamespace.declarations(index) : List.of());
    }
}
