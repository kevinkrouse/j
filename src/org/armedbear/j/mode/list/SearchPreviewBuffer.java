/*
 * SearchPreviewBuffer.java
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
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j.mode.list;

import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.Line;
import org.armedbear.j.Search;
import org.armedbear.j.TextLine;
import org.armedbear.j.ViewBuffer;

/**
 * A file's text in the window bound under a results list, read-only, with
 * the search's matches highlighted: what the list's caret is on, shown
 * where it is. A copy of the file's lines, made when the caret comes to
 * it; edits to the file show again when the caret visits it anew.
 */
public final class SearchPreviewBuffer extends ViewBuffer {
    private final ListOccurrencesBuffer list;
    private final File file;

    // Where the caret was when this was last shown, so showing it again
    // for the same place does not move the caret back to its top.
    private Line dotLine;
    private Line topLine;

    SearchPreviewBuffer(ListOccurrencesBuffer list, File file, Buffer source) {
        super(source.getMode(), file.getName(), "Loading...");
        this.list = list;
        this.file = file;
        setOwner(list);
        setTransient(true);
    }

    @Override
    public boolean isSecondary() {
        return list.getPreviewBuffer() == this;
    }

    // A side pane beside the listing, with no location bar of its own.
    @Override
    public boolean secondaryVertical() {
        return true;
    }

    @Override
    public boolean hidesLocationBar() {
        return true;
    }

    @Override
    public String getFileNameForDisplay() {
        return file.getName();
    }

    /** The file this previews. */
    public File previewFile() {
        return file;
    }

    // The lines copied from source, so the preview is a snapshot and its
    // positions belong to no live buffer.
    private static List<Line> copy(Buffer source) {
        final List<Line> out = new ArrayList<>();
        source.withReadLock(() -> {
            for (Line line = source.getFirstLine(); line != null; line = line.next())
                out.add(new TextLine(line.getText()));
        });
        return out;
    }

    /**
     * Shows source's text, caret on dotLine (the source line the list's
     * caret is on) with its matches highlighted; keeps the view where it
     * was when shown again for the same line.
     */
    void show(Buffer source, Line dot) {
        final List<Line> lines = copy(source);
        final int n = dot == null ? 0 : dot.lineNumber();
        setLines(lines);
        // The copied lines are numbered only once they are in the buffer, so
        // the caret line is picked from what setLines put in place.
        final Line newDot = lines.isEmpty() ? null : lines.get(Math.min(n, lines.size() - 1));
        final boolean same = newDot != null && newDot.lineNumber() == (dotLine == null ? -1 : dotLine.lineNumber());
        if (!same) {
            dotLine = newDot;
            topLine = null;
        }
        // The matches of the list's search, as the file's mode reads them.
        final Search s = (Search) list.getSearch().clone();
        for (Editor ed : windows())
            ed.setLastSearch(s);
        if (!same)
            placeWindows();
    }

    // Caret on the match line, the window framed around it.
    private void placeWindows() {
        if (dotLine == null)
            return;
        if (topLine == null) {
            Line top = dotLine;
            for (int i = 6; i > 0 && top.previous() != null; --i)
                top = top.previous();
            topLine = top;
        }
        for (Editor ed : windows())
            place(ed, dotLine, topLine);
    }

    /** The window showing this, or null. */
    Editor window() {
        final List<Editor> ws = windows();
        return ws.isEmpty() ? null : ws.get(0);
    }

    /** The list this previews for. */
    ListOccurrencesBuffer getList() {
        return list;
    }
}
