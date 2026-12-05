/*
 * ListOccurrences.java
 *
 * Copyright (C) 2000-2005 Peter Graves
 * Copyright (C) 2013-2026 Kevin Krouse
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
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j.mode.list;

import static org.armedbear.j.Constants.REFRAME;
import static org.armedbear.j.Constants.REPAINT;

import java.awt.AWTEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.Timer;
import org.armedbear.j.Buffer;
import org.armedbear.j.Debug;
import org.armedbear.j.Directories;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.FindInFiles;
import org.armedbear.j.Line;
import org.armedbear.j.Log;
import org.armedbear.j.Mode;
import org.armedbear.j.OccurrenceLine;
import org.armedbear.j.Position;
import org.armedbear.j.Replacement;
import org.armedbear.j.Search;
import org.armedbear.j.SearchCommands;
import org.armedbear.j.WindowCommands;
import org.armedbear.j.transients.FilterBar;
import org.armedbear.j.transients.Transient.Item;
import org.armedbear.j.transients.Transient.Option;
import org.armedbear.j.transients.Transient.Switch;
import org.armedbear.j.util.Utilities;

public class ListOccurrencesBuffer extends Buffer {
    // How long the caret settles before the preview follows it, as the log's does.
    private static final int FOLLOW_DELAY = 100;

    protected final Search search;
    private final Buffer sourceBuffer;

    // Whether a window bound under this one's shows the file the caret is
    // on; the preview follows the caret while it is on.
    private boolean preview;
    private SearchPreviewBuffer previewBuffer;
    private final Timer followPreview = new Timer(FOLLOW_DELAY, e -> previewAtDot());
    private Line lastPreviewLine;

    protected ListOccurrencesBuffer(Search search) {
        this.search = search;
        sourceBuffer = null;
        init();
    }

    private ListOccurrencesBuffer(Search search, Buffer sourceBuffer) {
        this.search = search;
        this.sourceBuffer = sourceBuffer;
        init();
        if (sourceBuffer.getFile() != null)
            title = sourceBuffer.getFile().getName() + " \"" + search.getPattern() + "\"";
        else
            title = sourceBuffer.getTitle() + " \"" + search.getPattern() + "\"";
        setTabWidth(sourceBuffer.getTabWidth());
        if (!withWriteLock(() -> {
            if (sourceBuffer.getFile() != null)
                appendLine("File: " + sourceBuffer.getFile().netPath());
            else
                appendLine("Buffer: " + sourceBuffer.getTitle());
        }))
            return;
        setInitialized(true);
    }

    private void init() {
        initializeUndo();
        type = TYPE_LIST_OCCURRENCES;
        mode = ListOccurrencesMode.getMode();
        setFormatter(mode.getFormatter(this));
        readOnly = true;
        setTransient(true);
        setInitialized(true);
    }

    // The "Pattern found in ..." line, kept at the top of the listing and
    // updated in place when the search runs again. The filter bar shows the
    // pattern and options, so the listing no longer repeats them.
    private ListOccurrencesStatusLine statusLine;

    /** Puts line first, above what is there. Caller holds the write lock. */
    private void prependLine(Line line) {
        final Line first = getFirstLine();
        line.setPrevious(null);
        line.setNext(first);
        if (first != null)
            first.setPrevious(line);
        else
            setLastLine(line);
        setFirstLine(line);
    }

    public Mode getParentMode() {
        if (search instanceof FindInFiles findInFiles)
            return findInFiles.getMode();
        if (sourceBuffer != null)
            return sourceBuffer.getMode();
        return null;
    }

    public static ListOccurrencesBuffer findBuffer(Buffer sourceBuffer, Search search) {
        for (Buffer buf : Editor.getBufferList()) {
            if (buf instanceof ListOccurrencesBuffer lo) {
                if (lo.search.equals(search) && lo.sourceBuffer == sourceBuffer)
                    return lo;
            }
        }
        return null;
    }

    private static ListOccurrencesBuffer createBuffer(Buffer sourceBuffer, Search search) {
        ListOccurrencesBuffer listOccurrences = null;
        Position pos = new Position(sourceBuffer.getFirstLine(), 0);
        int count = 0;
        while ((pos = search.find(sourceBuffer.getMode(), pos)) != null) {
            if (listOccurrences == null)
                listOccurrences = new ListOccurrencesBuffer(search, sourceBuffer);
            listOccurrences.appendOccurrenceLine(pos.getLine());
            ++count;
            Line next = pos.getNextLine();
            if (next != null)
                pos.moveTo(next, 0);
            else
                break;
        }
        if (count > 0) {
            StringBuilder sb = new StringBuilder("Pattern found in ");
            sb.append(count);
            sb.append(" line");
            if (count > 1)
                sb.append('s');
            listOccurrences.appendStatusLine(sb.toString());
        }
        if (listOccurrences != null) {
            listOccurrences.renumber();
            listOccurrences.setLoaded(true);
        }
        return listOccurrences;
    }

    public static ListOccurrencesBuffer getBuffer(Buffer sourceBuffer, Search search) {
        ListOccurrencesBuffer lo = findBuffer(sourceBuffer, search);
        if (lo != null)
            return lo;
        else
            return createBuffer(sourceBuffer, search);
    }

    public final Buffer getSourceBuffer() {
        return sourceBuffer;
    }

    public final boolean isPreview() {
        return preview;
    }

    public final SearchPreviewBuffer getPreviewBuffer() {
        return previewBuffer;
    }

    @Override
    public Buffer getSecondary() {
        return previewBuffer;
    }

    // Every line here is a match: marks for them on the scroll bar say
    // nothing, they just fill it.
    @Override
    public boolean showsSearchScrollMarks() {
        return false;
    }

    /** Shows or hides the preview window; shown, it follows the caret. */
    public void setPreview(Editor editor, boolean on) {
        if (on == preview)
            return;
        preview = on;
        if (!on) {
            closePreview();
            return;
        }
        previewAtDot();
    }

    private void closePreview() {
        followPreview.stop();
        lastPreviewLine = null;
        if (previewBuffer == null)
            return;
        final SearchPreviewBuffer p = previewBuffer;
        previewBuffer = null;
        final Editor w = p.window();
        if (w != null && w.getFrame() != null)
            w.getFrame().closeEditor(w);
        if (Editor.getBufferList().contains(p))
            p.kill();
    }

    // The caret settled: show the file it is on, if there is one.
    private void previewAtDot() {
        if (!preview)
            return;
        final Editor list = Editor.windowShowing(this);
        if (list == null || list.getFrame() == null || list.getDot() == null)
            return;
        final Line dot = list.getDotLine();
        if (dot == lastPreviewLine && previewBuffer != null && previewBuffer.window() != null)
            return;
        lastPreviewLine = dot;
        final Occurrence occurrence = occurrenceAt(dot);
        if (occurrence == null || occurrence.file() == null)
            return; // keep the last file shown, as the log's diff does
        Buffer source = Editor.getBufferList().findBuffer(occurrence.file());
        if (source == null)
            source = Editor.getBuffer(occurrence.file());
        if (source == null)
            return;
        if (!source.isLoaded()) {
            if (!source.initialized())
                source.initialize();
            source.load();
            if (!source.isLoaded())
                return;
        }
        final Line sourceLine = occurrence.line() != null && source.contains(occurrence.line())
                ? occurrence.line()
                : source.getLine(occurrence.lineNumber());
        if (previewBuffer == null || !occurrence.file().equals(previewBuffer.previewFile())) {
            final SearchPreviewBuffer old = previewBuffer;
            previewBuffer = new SearchPreviewBuffer(this, occurrence.file(), source);
            list.getFrame().showSecondary(list, previewBuffer, false);
            if (old != null && Editor.getBufferList().contains(old))
                old.kill();
        }
        previewBuffer.show(source, sourceLine);
    }

    // What the caret's line points at: the file and line to show.
    private record Occurrence(File file, Line line, int lineNumber) {}

    private Occurrence occurrenceAt(Line line) {
        if (line instanceof FileLine f)
            return new Occurrence(File.getInstance(f.getCanonicalPath()), null, 0);
        if (line instanceof OccurrenceLine o) {
            final Line source = o.getSourceLine();
            if (source != null && sourceBuffer != null && sourceBuffer.getFile() != null)
                return new Occurrence(sourceBuffer.getFile(), source, source.lineNumber());
            // A find in files occurrence: "N: text" under its "File: path" line.
            if (search instanceof FindInFiles)
                for (Line ln = line; ln != null; ln = ln.previous())
                    if (ln.getText().startsWith("File: ")) {
                        final int n = Utilities.parseInt(line.getText()) - 1;
                        return new Occurrence(File.getInstance(ln.getText().substring(6)), null, n);
                    }
        }
        return null;
    }

    /**
     * The search's values changed from the bar. The listing itself is not
     * touched -- rerun re-executes the search -- but the formatter matches
     * with the new pattern, and every window lays its chips out again.
     */
    public void searchChanged() {
        setFormatter(mode.getFormatter(this));
        for (Editor ed : Editor.getEditorList())
            if (ed.getBuffer() == this)
                ed.updateFilterBar();
    }

    @Override
    public void afterCommand(Editor editor) {
        if (!preview)
            return;
        if (editor.getBuffer() != this || editor.getDot() == null)
            return;
        if (editor.getDotLine() == lastPreviewLine)
            return;
        followPreview.restart();
    }

    @Override
    public synchronized void kill() {
        closePreview();
        super.kill();
    }

    /** Rerun the search this buffer lists, clearing the listing and filling it again. */
    public void rerun(Editor editor) {
        if (search instanceof FindInFiles findInFiles && this instanceof ListOccurrencesInFilesBuffer out) {
            FindInFiles.rerun(editor, findInFiles, out);
            return;
        }
        if (sourceBuffer == null)
            return;
        Buffer source = sourceBuffer;
        if (!Editor.getBufferList().contains(source))
            source.relink();
        if (!source.isLoaded()) {
            if (!source.initialized())
                source.initialize();
            source.load();
        }
        if (!source.isLoaded()) {
            editor.status("Unable to load " + source.getTitle());
            return;
        }
        empty();
        final int[] count = { 0 };
        withWriteLock(() -> {
            if (source.getFile() != null)
                appendLine("File: " + source.getFile().netPath());
            else
                appendLine("Buffer: " + source.getTitle());
            Position pos = new Position(source.getFirstLine(), 0);
            while ((pos = search.find(source.getMode(), pos)) != null) {
                appendOccurrenceLine(pos.getLine());
                ++count[0];
                final Line next = pos.getNextLine();
                if (next != null)
                    pos.moveTo(next, 0);
                else
                    break;
            }
            if (count[0] > 0) {
                final StringBuilder sb = new StringBuilder("Pattern found in ");
                sb.append(count[0]);
                sb.append(" line");
                if (count[0] > 1)
                    sb.append('s');
                appendStatusLine(sb.toString());
            } else
                appendStatusLine("Pattern not found");
        });
        setFormatter(mode.getFormatter(this));
        renumber();
        setLoaded(true);
        for (Editor ed : Editor.getEditorList())
            if (ed.getBuffer() == this) {
                ed.setTopLine(getFirstLine());
                ed.setDot(getInitialDotPos());
                ed.moveCaretToDotCol();
                ed.setUpdateFlag(REFRAME | REPAINT);
                ed.updateDisplay();
            }
        editor.status(count[0] > 0 ? "Search rerun" : "Pattern not found");
    }

    public static void rerunSearch() {
        final Editor editor = Editor.currentEditor();
        if (editor.getBuffer() instanceof ListOccurrencesBuffer list)
            list.rerun(editor);
    }

    public static void listOccurrencesFilter(Editor editor) {
        editor.status("Press p pattern, i ignore case, x regex, v preview; Ctrl R reruns");
    }

    public static void listOccurrencesFilter(Editor editor, String name) {
        if (!(editor.getBuffer() instanceof ListOccurrencesBuffer list))
            return;
        final Item item = name == null ? null : ListOccurrencesFilters.named(name.strip());
        final Editor shown = Editor.windowShowing(list);
        final FilterBar bar = shown == null ? null : shown.getFilterBar();
        if (item == null || bar == null) {
            if (name != null)
                editor.status("No filter " + name.strip());
            return;
        }
        switch (item) {
            case Option o -> bar.choose(o.name());
            case Switch s -> {
                s.binding().set(editor, !Boolean.TRUE.equals(s.binding().get(editor)));
                FilterBar.refreshAll(list);
            }
            default -> {}
        }
    }

    @Override
    public File getCurrentDirectory() {
        if (sourceBuffer != null)
            return sourceBuffer.getCurrentDirectory();
        else
            return Directories.getUserHomeDirectory();
    }

    public void findOccurrenceAtDot(Editor editor, boolean killList) {
        Position pos = editor.getDotCopy();
        if (pos == null)
            return;
        final Line line = pos.getLine();
        if (!(line instanceof OccurrenceLine occurrenceLine))
            return;
        Buffer buf = null;
        for (Buffer b : Editor.getBufferList()) {
            if (b == sourceBuffer) {
                buf = b;
                break;
            }
        }
        if (buf == null) {
            sourceBuffer.relink();
            buf = sourceBuffer;
        }
        if (!buf.isLoaded()) {
            Log.debug("findOccurrence reloading source buffer");
            buf.load();
            if (!buf.isLoaded()) {
                editor.status("Unable to load buffer");
                return;
            }
        }
        final Line sourceLine = occurrenceLine.getSourceLine();
        Debug.assertTrue(sourceLine != null);
        Line target;
        if (buf.contains(sourceLine))
            target = sourceLine;
        else
            target = buf.getLine(sourceLine.lineNumber());
        if (target != null)
            gotoSource(editor, buf, target, killList);
    }

    protected void gotoSource(Editor editor, Buffer buf, Line target, boolean killList) {
        if (target != null) {
            Editor ed;
            if (editor.getFrame().getEditorCount() > 1) {
                editor.getOtherEditor().makeNext(buf);
                ed = editor.activateInOtherWindow(buf);
            } else {
                ed = editor;
                ed.makeNext(buf);
                ed.activate(buf);
            }
            // A copy: a find in files may still be running with this one, on its thread.
            final Search s = (Search) search.clone();
            if (s.highlightsMatches())
                ed.setLastSearch(s);
            ed.beginMotion();
            ed.update(ed.getDotLine());
            ed.setDot(target, 0);
            Position found = s.find(buf.getMode(), ed.getDot());
            if (found != null) {
                ed.setDot(found);
                SearchCommands.markFoundPattern(ed, s);
            } else {
                ed.moveCaretToDotCol();
            }
            ed.update(ed.getDotLine());
            ed.updateDisplay();

            if (killList)
                ed.getFrame().closeList(this);
        }
    }

    public final void appendOccurrenceLine(Line sourceLine) {
        appendLine(new OccurrenceLine(sourceLine));
    }

    public final void appendOccurrenceLine(String s, int lineNumber) {
        appendLine(new OccurrenceLine(s, lineNumber));
    }

    public final void appendStatusLine(String s) {
        withWriteLock(() -> {
            if (statusLine != null && getFirstLine() == statusLine) {
                statusLine.setText(s);
                for (Editor ed : Editor.getEditorList())
                    if (ed.getBuffer() == this)
                        ed.update(statusLine);
            } else {
                statusLine = new ListOccurrencesStatusLine(s);
                prependLine(statusLine);
            }
        });
    }

    public final Search getSearch() {
        return search;
    }

    @Override
    public Position getInitialDotPos() {
        for (Line line = getFirstLine(); line != null; line = line.next()) {
            if (line instanceof OccurrenceLine)
                return new Position(line, 0);
        }
        return new Position(getFirstLine(), 0);
    }

    public Position getInitialDotPos(Line sourceLine, int sourceOffs) {
        for (Line line = getFirstLine(); line != null; line = line.next()) {
            if (line instanceof OccurrenceLine) {
                if (((OccurrenceLine) line).getSourceLine() == sourceLine) {
                    int index = line.getText().indexOf(':');
                    if (index >= 0)
                        return new Position(line, index + 1 + sourceOffs);
                    else
                        return new Position(line, sourceOffs);
                }
            }
        }
        return getInitialDotPos();
    }

    @Override
    public String getFileNameForDisplay() {
        if (sourceBuffer == null || sourceBuffer.getFile() == null)
            return "";
        else
            return sourceBuffer.getFile().getName();
    }

    public static final void listOccurrences() {
        listOccurrences(Editor.currentEditor());
    }

    public static void listOccurrences(Editor editor) {
        final Search search = editor.getLastSearch();
        if (search != null) {
            editor.setWaitCursor();
            ListOccurrencesBuffer buf = getBuffer(editor.getBuffer(), search);
            editor.setDefaultCursor();
            if (buf != null) {
                Editor ed = editor.activateInOtherWindow(buf);

                ed.setDot(buf.getInitialDotPos());
                ed.moveCaretToDotCol();
                ed.updateDisplay();
            } else
                search.notFound(editor);
        }
    }

    public static void listOccurrencesOfPatternAtDot() {
        final Editor editor = Editor.currentEditor();
        final Search search = SearchCommands.getSearchAtDot(editor);
        if (search != null) {
            editor.setLastSearch(search);
            editor.setWaitCursor();
            ListOccurrencesBuffer buf = getBuffer(editor.getBuffer(), search);
            editor.setDefaultCursor();
            if (buf != null) {
                Editor ed = editor.activateInOtherWindow(buf);
                ed.setDot(buf.getInitialDotPos(editor.getDotLine(), editor.getDotOffset()));
                ed.moveCaretToDotCol();
                ed.updateDisplay();
            } else
                search.notFound(editor);
        }
    }

    public static void findOccurrenceAtDot() {
        final Editor editor = Editor.currentEditor();
        final Buffer buffer = editor.getBuffer();
        if (buffer instanceof ListOccurrencesBuffer listOccurrencesBuffer)
            listOccurrencesBuffer.findOccurrenceAtDot(editor, false);
    }

    public static void findOccurrenceAtDotAndKillList() {
        final Editor editor = Editor.currentEditor();
        final Buffer buffer = editor.getBuffer();
        if (buffer instanceof ListOccurrencesBuffer listOccurrencesBuffer)
            listOccurrencesBuffer.findOccurrenceAtDot(editor, true);
    }

    public static void mouseFindOccurrence() {
        final Editor editor = Editor.currentEditor();
        final Buffer buffer = editor.getBuffer();
        if (buffer instanceof ListOccurrencesBuffer listOccurrencesBuffer) {
            AWTEvent e = editor.getDispatcher().getLastEvent();
            if (e instanceof MouseEvent mouseEvent) {
                editor.mouseMoveDotToPoint(mouseEvent);
                listOccurrencesBuffer.findOccurrenceAtDot(editor, false);
            }
        }
    }
}
