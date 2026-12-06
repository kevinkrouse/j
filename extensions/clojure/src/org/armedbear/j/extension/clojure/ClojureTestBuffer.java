/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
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
    private Thread pendingJump;
    /** The failure each listing line belongs to, by line number; null for other lines. */
    private List<ClojureTestReport.Failure> owners = List.of();

    private record Caret(Editor editor, int line, int column) {}

    /**
     * Shows {@code report} in the project's listing, reusing an open one. The
     * listing comes forward only when {@code editor} still shows
     * {@code parent}; otherwise it is updated where it is, or left in the
     * buffer list for later.
     */
    static void show(Editor editor, Buffer parent, String project, ClojureTestReport report) {
        ClojureTestBuffer listing = null;
        List<Caret> visible = null;
        for (Buffer buffer : Editor.getBufferList()) {
            if (buffer instanceof ClojureTestBuffer existing && existing.project.equals(project)) {
                listing = existing;
                for (Editor other : Editor.getEditorList())
                    if (other.getBuffer() == listing) {
                        if (visible == null)
                            visible = new ArrayList<>();
                        visible.add(new Caret(other, other.getDotLineNumber(), other.getDot().getOffset()));
                    }
                break;
            }
        }
        if (listing == null)
            listing = new ClojureTestBuffer(project);
        listing.setParentBuffer(parent);
        listing.cancelJump();
        listing.render(report);
        if (visible != null)
            for (Caret caret : visible)
                listing.placeCaret(caret.editor(), Math.min(caret.line(), listing.owners.size() - 1), caret.column());
        if (Editor.currentEditor() == editor && editor.getBuffer() == parent) {
            Editor shown = editor.show(listing);
            listing.placeCaret(shown);
        }
    }

    private ClojureTestBuffer(String project) {
        this.project = project;
        type = TYPE_OUTPUT;
        supportsUndo = false;
        readOnly = true;
        setTransient(true);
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
            line(text, lines, failure.type().toUpperCase(Locale.ROOT) + " "
                    + (failure.namespace() == null ? "" : failure.namespace() + "/") + failure.var() + where, failure);
            for (var details = failure.detail().lines().iterator(); details.hasNext();)
                line(text, lines, "  " + details.next(), failure);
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
        int first = 2;
        while (first < owners.size() && owners.get(first) == null)
            first++;
        placeCaret(editor, first < owners.size() ? first : 1, 0);
    }

    private void placeCaret(Editor editor, int line, int column) {
        editor.setDot(line, Math.min(column, getLine(line).length()));
        editor.moveCaretToDotCol();
        editor.setUpdateFlag(org.armedbear.j.Constants.REPAINT);
    }

    void visitAtCaret() {
        Editor editor = Editor.currentEditor();
        if (editor == null || editor.getBuffer() != this || editor.getDotLine() == null)
            return;
        cancelJump();
        int line = editor.getDotLine().lineNumber();
        var failure = line < owners.size() ? owners.get(line) : null;
        if (failure == null) {
            editor.status("Place the caret on a failure to visit its source");
            return;
        }
        pendingJump = Thread.startVirtualThread(() -> {
            Path source = resolve(failure);
            Thread lookup = Thread.currentThread();
            SwingUtilities.invokeLater(() -> {
                if (pendingJump != lookup)
                    return;
                pendingJump = null;
                if (Editor.currentEditor() == editor && editor.getBuffer() == this && editor.getDotLineNumber() == line)
                    visit(editor, failure, source);
            });
        });
    }

    private static void visit(Editor editor, ClojureTestReport.Failure failure, Path source) {
        if (source == null) {
            editor.status("No unambiguous project source for " + (failure.file() == null ? failure.var() : failure.file()));
            return;
        }
        Buffer buffer = Editor.getBuffer(File.getInstance(source.toString()));
        if (buffer == null)
            return;
        Editor shown = editor.show(buffer);
        shown.jumpToLine(failure.line() - 1);
    }

    /**
     * A basename must identify one file in the project and agree with the
     * test namespace. The runtime can omit the package of a helper's file.
     */
    Path resolve(ClojureTestReport.Failure failure) {
        if (failure.file() == null || failure.file().isBlank() || failure.line() < 1)
            return null;
        try {
            Path root = Path.of(project).toRealPath();
            Path reported = Path.of(failure.file());
            if (reported.isAbsolute())
                return inside(root, reported);
            Path relative = reported.normalize();
            if (relative.startsWith(".."))
                return null;
            boolean basename = relative.getNameCount() == 1;
            if (basename) {
                String namespace = failure.namespace();
                if (namespace == null)
                    return null;
                String base = namespace.replace('-', '_').replace('.', '/');
                String leaf = base.substring(base.lastIndexOf('/') + 1);
                String name = relative.toString();
                if (!name.equals(leaf + ".clj") && !name.equals(leaf + ".cljc") && !name.equals(leaf + ".bb"))
                    return null;
                relative = Path.of(base + name.substring(leaf.length()));
            }
            return uniqueSource(root, relative, basename);
        } catch (IOException | InvalidPathException ignored) {
            // The project or the reported path no longer resolves.
        }
        return null;
    }

    private static Path uniqueSource(Path root, Path relative, boolean basename) throws IOException {
        class Search extends SimpleFileVisitor<Path> {
            private final Path matchName = basename ? relative.getFileName() : relative;
            private Path match;

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (Thread.currentThread().isInterrupted())
                    return FileVisitResult.TERMINATE;
                return !dir.equals(root) && dir.getFileName().toString().equals(".git")
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (Thread.currentThread().isInterrupted())
                    return FileVisitResult.TERMINATE;
                if (attrs.isRegularFile() && file.endsWith(matchName)) {
                    if (match != null) {
                        match = null;
                        return FileVisitResult.TERMINATE;
                    }
                    match = file;
                }
                return FileVisitResult.CONTINUE;
            }
        }
        Search search = new Search();
        Files.walkFileTree(root, search);
        Path file = search.match;
        return file != null && file.endsWith(relative) ? inside(root, file) : null;
    }

    private void cancelJump() {
        if (pendingJump != null) {
            pendingJump.interrupt();
            pendingJump = null;
        }
    }

    private static Path inside(Path root, Path candidate) {
        if (!Files.isRegularFile(candidate))
            return null;
        try {
            Path real = candidate.toRealPath();
            return real.startsWith(root) ? real : null;
        } catch (IOException gone) {
            return null;
        }
    }

    private void quit() {
        Editor editor = Editor.currentEditor();
        if (editor != null && editor.getBuffer() == this) {
            cancelJump();
            editor.closeTransient();
        }
    }
}
