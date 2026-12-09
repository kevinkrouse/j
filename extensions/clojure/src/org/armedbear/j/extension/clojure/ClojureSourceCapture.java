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
    enum Kind { REGION, DEFN, CURRENT_FORM, LAST_EXPRESSION, TEST_VAR, FILE, NAMESPACE }

    /**
     * {@code namespace} is the ns form governing {@code source}'s start, or null
     * when the file has none; {@code declarations} lists every ns form of a FILE
     * capture, in order, and is empty for other kinds.
     */
    record Captured(Buffer buffer, String source, String path, String filename, int line, int column,
            int start, long textRevision,
            ClojureSourceNamespace.Declared namespace, List<ClojureSourceNamespace.Declared> declarations) {}

    record TestTarget(Buffer buffer, String path, String namespace, String var) {}

    static TestTarget testTarget(Editor editor, String scope) {
        Buffer buffer = editor.getBuffer();
        File file = localSourceFile(buffer);
        String path = file.canonicalPath();
        if (path.toLowerCase(java.util.Locale.ROOT).endsWith(".cljs"))
            throw new IllegalArgumentException("Run Tests requires Clojure source; no CLJS test target is selected");
        // A project run needs neither the buffer text nor a reader index.
        if (scope.equals("project"))
            return new TestTarget(buffer, path, null, null);
        boolean current = scope.equals("current");
        Captured capture = capture(editor, current ? Kind.TEST_VAR : Kind.NAMESPACE, buffer, file);
        var declared = capture.namespace();
        if (declared == null || !declared.complete() || declared.name() == null)
            throw new IllegalArgumentException("Run Tests needs a complete, named ns form in " + file.getName());
        return new TestTarget(buffer, path, declared.name(), current ? capture.source() : null);
    }

    private ClojureSourceCapture() {}

    static Captured capture(Editor editor, Kind kind) {
        Objects.requireNonNull(editor);
        Buffer buffer = editor.getBuffer();
        return capture(editor, kind, buffer, localSourceFile(buffer));
    }

    private static File localSourceFile(Buffer buffer) {
        if (buffer == null || !(buffer.getMode() instanceof ClojureMode))
            throw new IllegalArgumentException("Not in a Clojure source buffer");
        File file = buffer.getFile();
        if (file == null || file.isRemote() || file.canonicalPath() == null)
            throw new IllegalArgumentException("Clojure source must have a local file");
        return file;
    }

    private static Captured capture(Editor editor, Kind kind, Buffer buffer, File file) {
        String text;
        int caret;
        int anchor;
        long textRevision;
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
            textRevision = buffer.getTextRevision();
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
            case DEFN, CURRENT_FORM, LAST_EXPRESSION, TEST_VAR -> {
                ClojureSourceSelection.Selection selected = switch (kind) {
                    case DEFN -> ClojureSourceSelection.defn(index, caret);
                    case CURRENT_FORM -> ClojureSourceSelection.currentForm(index, caret);
                    case TEST_VAR -> ClojureSourceSelection.testVar(index, caret);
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
                start - lineStart, start, textRevision,
                ClojureSourceNamespace.find(index, kind == Kind.NAMESPACE ? caret : start).orElse(null),
                kind == Kind.FILE ? ClojureSourceNamespace.declarations(index) : List.of());
    }
}
