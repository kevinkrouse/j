/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.Buffer;
import org.armedbear.j.BufferCommands;
import org.armedbear.j.Command;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.KeyMap;
import org.armedbear.j.Property;
import org.armedbear.j.mode.text.PlainTextMode;

/**
 * A project's latest {@code cljRunTests} results, read-only, one buffer per
 * project. Enter on a failure visits its source line when the reported file
 * resolves to an existing file inside the project directory; {@code q} quits.
 */
final class ClojureTestBuffer extends Buffer {
    private final String project;
    private final KeyMap keys;
    private final KeyMap modalKeys = new KeyMap();
    private String sourcePath;
    /** The failure each listing line belongs to, by line number; null for other lines. */
    private List<ClojureTestReport.Failure> owners = List.of();

    /**
     * Shows {@code report} in the project's listing, reusing an open one. The
     * listing comes forward only when {@code editor} still shows
     * {@code parent}; otherwise it is updated where it is, or left in the
     * buffer list for later.
     */
    static void show(Editor editor, Buffer parent, String project, String sourcePath, ClojureTestReport report) {
        ClojureTestBuffer listing = null;
        for (Buffer buffer : Editor.getBufferList())
            if (buffer instanceof ClojureTestBuffer existing && existing.project.equals(project))
                listing = existing;
        if (listing == null)
            listing = new ClojureTestBuffer(parent, project);
        listing.sourcePath = sourcePath;
        listing.render(report);
        if (Editor.currentEditor() == editor && editor.getBuffer() == parent) {
            Editor shown = editor.show(listing);
            listing.placeCaret(shown);
        } else {
            for (Editor other : Editor.getEditorList())
                if (other.getBuffer() == listing)
                    listing.placeCaret(other);
        }
    }

    private ClojureTestBuffer(Buffer parent, String project) {
        this.project = project;
        type = TYPE_OUTPUT;
        supportsUndo = false;
        readOnly = true;
        setTransient(true);
        setParentBuffer(parent);
        setTitle("Clojure Tests");
        setMode(PlainTextMode.getMode());
        setProperty(Property.SHOW_LINE_NUMBERS, false);
        setProperty(Property.VERTICAL_RULE, 0);
        lineSeparator = "\n";
        setInitialized(true);
        keys = super.getKeyMapForMode().copy();
        bind(keys);
        bind(modalKeys);
    }

    private void bind(KeyMap km) {
        km.mapKey(KeyEvent.VK_ENTER, 0, "clojureTestVisit", this::visitAtCaret);
        km.mapKey('q', new Command("clojureTestQuit", e -> quit()));
    }

    @Override
    public String getFileNameForDisplay() { return title; }

    @Override
    public KeyMap getKeyMapForMode() { return keys; }

    /** Vim's normal mode has its own Enter and q; the listing's win in this buffer. */
    @Override
    public KeyMap getModalKeyMapForMode() { return modalKeys; }

    private void render(ClojureTestReport report) {
        StringBuilder text = new StringBuilder();
        List<ClojureTestReport.Failure> lines = new ArrayList<>();
        line(text, lines, "Clojure tests: " + project, null);
        line(text, lines, report.summary(), null);
        for (var failure : report.failures()) {
            line(text, lines, "", null);
            String where = failure.file() == null ? "" : " (" + failure.file()
                    + (failure.line() > 0 ? ":" + failure.line() : "") + ")";
            line(text, lines, failure.type().toUpperCase(java.util.Locale.ROOT) + " "
                    + (failure.namespace() == null ? "" : failure.namespace() + "/") + failure.var() + where, failure);
            if (!failure.detail().isEmpty())
                for (String detail : failure.detail().split("\n", -1))
                    line(text, lines, "  " + detail, failure);
        }
        owners = lines;
        setText(text.toString());
    }

    private static void line(StringBuilder text, List<ClojureTestReport.Failure> lines, String line,
            ClojureTestReport.Failure owner) {
        if (!lines.isEmpty())
            text.append('\n');
        text.append(line);
        lines.add(owner);
    }

    /** The caret on the first failure, else the summary. */
    private void placeCaret(Editor editor) {
        int first = owners.indexOf(owners.stream().filter(o -> o != null).findFirst().orElse(null));
        editor.setDot(first < 0 ? 1 : first, 0);
        editor.moveCaretToDotCol();
        editor.setUpdateFlag(org.armedbear.j.Constants.REPAINT);
    }

    void visitAtCaret() {
        Editor editor = Editor.currentEditor();
        if (editor == null || editor.getBuffer() != this || editor.getDotLine() == null)
            return;
        int line = editor.getDotLine().lineNumber();
        var failure = line < owners.size() ? owners.get(line) : null;
        if (failure == null) {
            editor.status("Place the caret on a failure to visit its source");
            return;
        }
        Path source = resolve(failure);
        if (source == null) {
            editor.status("No source in the project for " + (failure.file() == null ? failure.var() : failure.file()));
            return;
        }
        Buffer buffer = Editor.getBuffer(File.getInstance(source.toString()));
        if (buffer == null)
            return;
        Editor shown = editor.show(buffer);
        shown.jumpToLine(Math.max(0, failure.line() - 1));
    }

    /**
     * The reported file inside the project: an absolute path as is, a
     * relative one against the project, and clojure.test's bare file name at
     * the failing namespace's path under the source file's enclosing
     * directories or the conventional roots. A fixed handful of checks, never
     * a directory walk.
     */
    Path resolve(ClojureTestReport.Failure failure) {
        if (failure.file() == null || failure.file().isBlank())
            return null;
        try {
            Path root = Path.of(project).toAbsolutePath().normalize();
            Path reported = Path.of(failure.file());
            if (reported.isAbsolute())
                return inside(root, reported);
            List<Path> candidates = new ArrayList<>();
            candidates.add(root.resolve(reported));
            if (reported.getNameCount() == 1 && failure.namespace() != null) {
                String namespace = failure.namespace();
                int dot = namespace.lastIndexOf('.');
                Path relative = dot < 0 ? reported
                        : Path.of(namespace.substring(0, dot).replace('-', '_').replace('.', '/')).resolve(reported);
                if (sourcePath != null)
                    for (Path dir = Path.of(sourcePath).toAbsolutePath().normalize().getParent();
                            dir != null && dir.startsWith(root); dir = dir.getParent())
                        candidates.add(dir.resolve(relative));
                for (String conventional : List.of("src", "test", "dev"))
                    candidates.add(root.resolve(conventional).resolve(relative));
            }
            for (Path candidate : candidates) {
                Path found = inside(root, candidate);
                if (found != null)
                    return found;
            }
        } catch (InvalidPathException ignored) {
            // A reported location that is no path names no source.
        }
        return null;
    }

    private static Path inside(Path root, Path candidate) {
        Path normal = candidate.toAbsolutePath().normalize();
        return normal.startsWith(root) && Files.isRegularFile(normal) ? normal : null;
    }

    private void quit() {
        Editor editor = Editor.currentEditor();
        if (editor != null && editor.getBuffer() == this)
            BufferCommands.killBuffer(editor);
    }
}
