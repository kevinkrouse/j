/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.armedbear.j.Constants.LOAD_COMPLETED;
import static org.armedbear.j.Constants.REPAINT;

import java.util.List;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.Line;
import org.armedbear.j.MotionCommands;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.Region;
import org.armedbear.j.View;
import org.armedbear.j.mode.text.PlainTextFormatter;
import org.armedbear.j.mode.text.PlainTextMode;

/**
 * A read-only, bounded append-only console for connection output or protocol
 * messages. Appends arrive from protocol threads and are coalesced into a single
 * EDT drain, so a burst cannot post one task per message. Retention is capped in
 * lines with an explicit drop marker; the buffer never reports modified.
 */
public final class ClojureConsole extends Buffer {
    /** A single line never grows past this; unbounded output is broken into lines. */
    static final int MAX_LINE_LENGTH = 10000;
    private final Position end;
    private final int lineCap;
    private final BoundedCoalescer<String> coalescer;
    private volatile boolean killed;
    private boolean lastWasCR;
    private volatile String projectKey;

    /** The project this console belongs to, so commands run from it resolve correctly. */
    public String projectKey() {
        return projectKey;
    }

    void setProjectKey(String projectKey) {
        this.projectKey = projectKey;
    }

    public ClojureConsole(String title, int lineCap) {
        this(title, lineCap, SwingUtilities::invokeLater);
    }

    public ClojureConsole(String title, int lineCap, Consumer<Runnable> scheduler) {
        if (lineCap < 2)
            throw new IllegalArgumentException("Line cap must be at least 2");
        this.lineCap = lineCap;
        supportsUndo = false;
        type = TYPE_OUTPUT;
        mode = PlainTextMode.getMode();
        setFormatterFactory(() -> new PlainTextFormatter(this));
        lineSeparator = System.getProperty("line.separator");
        readOnly = true;
        setTransient(true);
        setProperty(Property.VERTICAL_RULE, 0);
        setProperty(Property.SHOW_CHANGE_MARKS, false);
        setProperty(Property.SHOW_LINE_NUMBERS, false);
        setProperty(Property.HIGHLIGHT_MATCHING_BRACKET, false);
        setProperty(Property.HIGHLIGHT_BRACKETS, false);
        setTitle(title);
        if (!withWriteLock(() -> {
            appendLine("");
            renumber();
        }))
            throw new IllegalStateException("Console buffer could not initialize");
        end = new Position(getFirstLine(), 0);
        setInitialized(true);
        // The transient burst buffer is smaller than the retained window so an
        // overflow marker still fits within the lines we keep. The character cap
        // bounds the queued bytes independently of chunk count, so a flood of
        // large frames cannot queue gigabytes while the EDT lags.
        coalescer = new BoundedCoalescer<>(scheduler, Math.max(1, lineCap / 2),
                (long) lineCap * MAX_LINE_LENGTH, String::length, chunk -> true, this::deliver);
    }

    /** Thread-safe entry from protocol threads; coalesced onto the EDT. */
    public void append(String text) {
        if (text != null && !text.isEmpty())
            coalescer.accept(text);
    }

    private void deliver(long droppedChunks, List<String> batch) {
        if (killed)
            return;
        withWriteLock(() -> {
            if (droppedChunks > 0) {
                // Don't glue the marker onto a partial line, and route it
                // through the bounded insert so it can't overrun the line cap.
                if (end.getOffset() > 0)
                    insertString(end, "\n");
                insertBounded("[" + droppedChunks + " chunks dropped]\n");
            }
            long addedLines = 0;
            for (String chunk : batch) {
                addedLines += insertBounded(chunk);
                // Bound the transient: once the batch alone has added a full
                // window, trim before inserting more so the buffer never holds
                // more than about twice the cap at once.
                if (addedLines >= lineCap) {
                    renumber();
                    trimToCap();
                    addedLines = 0;
                }
            }
            if (needsRenumbering())
                renumber();
            trimToCap();
        });
        if (!killed)
            scrollToEnd();
    }

    /**
     * Inserts a chunk, breaking any line that would exceed {@link #MAX_LINE_LENGTH},
     * and returns the number of line breaks added.
     */
    private int insertBounded(String chunk) {
        int offset = 0;
        int added = 0;
        // A CRLF split across two chunks: the previous chunk ended in \r and this
        // one starts with \n. Skip the lone \n so it does not add a blank line.
        if (lastWasCR && !chunk.isEmpty() && chunk.charAt(0) == '\n') {
            offset = 1;
            lastWasCR = false;
        }
        while (offset < chunk.length()) {
            char c = chunk.charAt(offset);
            // A line terminator closes the current line without forcing a break,
            // so a line of exactly the cap followed by its own newline does not
            // gain a spurious blank line.
            if (c == '\n') {
                insertString(end, "\n");
                ++added;
                offset += 1;
                continue;
            }
            if (c == '\r') {
                int take = offset + 1 < chunk.length() && chunk.charAt(offset + 1) == '\n' ? 2 : 1;
                insertString(end, chunk.substring(offset, offset + take));
                ++added;
                offset += take;
                continue;
            }
            int room = MAX_LINE_LENGTH - end.getLineLength();
            if (room <= 0) {
                insertString(end, "\n");
                ++added;
                continue;
            }
            int take = Math.min(room, chunk.length() - offset);
            // Never cut between the \r and \n of a CRLF: pull the \n along with
            // the \r so the pair stays together and no lone \n is left behind.
            if (chunk.charAt(offset + take - 1) == '\r'
                    && offset + take < chunk.length() && chunk.charAt(offset + take) == '\n')
                ++take;
            insertString(end, chunk.substring(offset, offset + take));
            offset += take;
        }
        lastWasCR = !chunk.isEmpty() && chunk.charAt(chunk.length() - 1) == '\r';
        return added;
    }

    private void trimToCap() {
        int excess = getLineCount() - lineCap;
        if (excess <= 0)
            return;
        Line line = getFirstLine();
        for (int i = 0; i < excess && line.next() != null; ++i)
            line = line.next();
        new Region(this, new Position(getFirstLine(), 0), new Position(line, 0)).deleteLines();
        // deleteLines marks the buffer stale; renumber now so the line count and
        // the status bar's "of N" are correct until the next batch.
        if (needsRenumbering())
            renumber();
    }

    private void scrollToEnd() {
        for (Editor editor : Editor.getEditorList()) {
            if (editor.getBuffer() == this) {
                MotionCommands.eob(editor);
                editor.getDisplay().setReframe(-2);
                editor.setUpdateFlag(REPAINT);
                editor.updateDisplay();
            } else {
                View view = editor.getView(this);
                if (view != null) {
                    view.setDot(end);
                    view.setMark(null);
                }
            }
        }
    }

    @Override
    public int load() {
        return LOAD_COMPLETED;
    }

    @Override
    public String getFileNameForDisplay() {
        return title != null ? title : "";
    }

    @Override
    public boolean isModified() {
        return false;
    }

    /**
     * The user's close (Esc/q). Does NOT set the dead flag: the runtime still
     * holds this console and will relink it, so output routed while it is hidden
     * is retained, not lost.
     */
    @Override
    public synchronized void kill() {
        super.kill();
    }

    /**
     * The runtime's teardown: marks the console dead so late appends and
     * scrolls are dropped, and removes it from the buffer list if present.
     */
    public synchronized void retire() {
        killed = true;
        if (Editor.getBufferList().contains(this))
            super.kill();
    }

    /** Brings a killed console back: clears the dead flag and re-adds it to the buffer list. */
    @Override
    public synchronized void relink() {
        killed = false;
        super.relink();
    }

    @Override
    public void dispose() {
        setFormatter(null);
    }
}
