/*
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */
package org.armedbear.j.mode.clojure;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.armedbear.j.Buffer;
import org.armedbear.j.Formatter;
import org.armedbear.j.Line;
import org.armedbear.j.Mode;

/** The caller holds the text lock until close; only private anchors move, never published reader spans. */
final class ClojureIndentation implements Mode.IndentationScope, ClojureIndentationModel.Columns {
    record Cost(long tokenVisits, long characterVisits, int changedLines, boolean aborted) {}

    private static final class Row {
        final Line line;
        final int number;
        final int start;
        final String original;
        final int originalLeading;
        String text;
        int firstAnchor = -1;
        int afterAnchor;
        int firstSignificant = -1;
        boolean onlyClosers = true;
        boolean literal;
        int context;
        boolean protectedComment;

        Row(Line line, int number, int start) {
            this.line = line;
            this.number = number;
            this.start = start;
            original = text = line.getText();
            originalLeading = leading(text);
        }
    }

    private Buffer buffer;
    private Mode mode;
    private Formatter owner;
    private ClojureFormatter primary;
    private ClojureIndex index;
    private ClojureIndentationModel model;
    private Row[] rows;
    private IdentityHashMap<Line, Row> byLine;
    private int[] tokenRows;
    private int[] tokenColumns;
    private int[] openedForms;
    private int[] closedForms;
    private final long generation;
    private long revision;
    private final int tabWidth;
    private final boolean enabled;
    private final boolean indentComments;
    private boolean aborted;
    private boolean closed;
    private long tokenVisits;
    private long characterVisits;
    private int changedLines;

    /** Pin indentation and comment settings independently of Clojure preferences. */
    static final ClojureIndentSpec DATA_SPEC = ClojureIndentSpec.parse("{:indents {}}");

    ClojureIndentation(Mode mode, Buffer buffer, ClojureIndentSpec spec, boolean dataOnly) {
        this.buffer = buffer;
        this.mode = mode;
        enabled = spec.indentationEnabled();
        indentComments = spec.indentLineComments();
        owner = buffer.getFormatter();
        generation = buffer.getFormatterGeneration();
        tabWidth = buffer.getTabWidth();
        revision = buffer.getTextRevision();
        // A primary formatter left over from the other policy would lay out code as data or vice versa.
        if (owner == null || buffer.getMode() != mode || Thread.currentThread().isInterrupted()
                || owner instanceof ClojureFormatter formatter && formatter.isDataOnly() != dataOnly) {
            aborted = true;
            return;
        }
        if (!enabled) {
            if (owner instanceof ClojureFormatter formatter)
                primary = formatter;
            return;
        }
        try {
            if (owner instanceof ClojureFormatter formatter) {
                primary = formatter;
                ClojureIndexProvider.Snapshot snapshot = formatter.index();
                if (snapshot == null || snapshot.buffer() != buffer || snapshot.generation() != generation
                        || !snapshot.isCurrent()) {
                    aborted = true;
                    return;
                }
                index = snapshot.index();
            } else {
                ClojureSource source = new ClojureSource(buffer.getText(), revision);
                index = ClojureIncrementalReader.update(source, null,
                        () -> Thread.currentThread().isInterrupted() || !sameOwner()).index();
            }
            if (!current() || index.revision() != revision) {
                aborted = true;
                return;
            }
            String filename = buffer.getFile() == null ? "" : buffer.getFile().getName();
            String dialect = dataOnly ? null
                    : filename.regionMatches(true, Math.max(0, filename.length() - 5), ".cljs", 0, 5)
                    ? "cljs" : "clj";
            model = new ClojureIndentationModel(index, spec, dialect, dataOnly);
            buildRows();
            if (!aborted)
                buildAnchors();
        }
        catch (CancellationException e) {
            aborted = true;
        }
    }

    private static int leading(String text) {
        int i = 0;
        while (i < text.length() && Character.isWhitespace(text.charAt(i)))
            ++i;
        return i;
    }

    private boolean sameOwner() {
        return buffer.getMode() == mode && buffer.getFormatter() == owner
                && buffer.getFormatterGeneration() == generation;
    }

    private boolean current() {
        return !closed && !aborted && sameOwner() && buffer.getTextRevision() == revision;
    }

    private void buildRows() {
        ClojureSource source = index.source();
        int count = 1;
        for (int i = 0; i < source.length(); ++i) {
            ++characterVisits;
            if (source.charAt(i) == '\n')
                ++count;
        }
        rows = new Row[count];
        byLine = new IdentityHashMap<>(count);
        int number = 0;
        int start = 0;
        for (Line line = buffer.getFirstLine(); line != null; line = line.next()) {
            if (number == count) {
                aborted = true;
                return;
            }
            Row row = new Row(line, number, start);
            rows[number++] = row;
            byLine.put(line, row);
            start += row.text.length() + 1;
        }
        aborted = number != count || start != source.length() + 1;
    }

    private void buildAnchors() {
        List<ClojureToken> tokens = index.tokens();
        tokenRows = new int[tokens.size()];
        tokenColumns = new int[tokens.size()];
        openedForms = new int[tokens.size()];
        closedForms = new int[tokens.size()];
        for (ClojureForm form : index.forms()) {
            if (form.open() != null)
                openedForms[form.open().index()] = form.formIndex();
            if (form.close() != null)
                closedForms[form.close().index()] = form.formIndex();
        }
        int rowNumber = 0;
        int raw = 0;
        int column = 0;
        for (ClojureToken token : tokens) {
            ++tokenVisits;
            while (rowNumber + 1 < rows.length && token.start() >= rows[rowNumber + 1].start) {
                ++rowNumber;
                raw = column = 0;
            }
            Row row = rows[rowNumber];
            int offset = token.start() - row.start;
            while (raw < offset) {
                column = advance(column, row.original.charAt(raw++));
                ++characterVisits;
            }
            tokenRows[token.index()] = rowNumber;
            tokenColumns[token.index()] = column;
            if (row.firstAnchor < 0)
                row.firstAnchor = token.index();
            row.afterAnchor = token.index() + 1;
            if (!token.role().isTrivia()) {
                if (row.firstSignificant < 0)
                    row.firstSignificant = token.index();
                row.onlyClosers &= token.role() == ClojureTokenRole.CLOSE;
            }
            if (token.role() == ClojureTokenRole.COMMENT && row.firstSignificant < 0) {
                int start = token.start();
                boolean lineComment = token.end() - start >= 2
                        && index.source().charAt(start) == ';' && index.source().charAt(start + 1) == ';'
                        && (token.end() - start == 2 || index.source().charAt(start + 2) != ';');
                row.protectedComment = !indentComments || !lineComment;
            }
            if (token.role() == ClojureTokenRole.STRING || token.role() == ClojureTokenRole.REGEX) {
                for (int continuation = rowNumber + 1;
                        continuation < rows.length && rows[continuation].start < token.end(); ++continuation)
                    rows[continuation].literal = true;
            }
        }
        int tokenIndex = 0;
        int context = 0;
        for (Row row : rows) {
            int point = row.start + row.originalLeading;
            while (tokenIndex < tokens.size() && tokens.get(tokenIndex).start() < point) {
                ClojureToken token = tokens.get(tokenIndex++);
                ++tokenVisits;
                while (context != 0 && index.formByIndex(context).end() <= token.start())
                    context = index.formByIndex(context).parent().formIndex();
                if (token.role() == ClojureTokenRole.OPEN)
                    context = openedForms[token.index()];
                else if (token.role() == ClojureTokenRole.CLOSE && closedForms[token.index()] != 0)
                    context = index.formByIndex(closedForms[token.index()]).parent().formIndex();
            }
            row.context = context;
        }
    }

    private int advance(int column, char c) {
        return c == '\t' ? column + tabWidth - column % tabWidth : column + 1;
    }

    @Override
    public boolean preserve(Line line) {
        if (!current()) {
            aborted = true;
            return true;
        }
        if (!enabled)
            return true;
        Row row = byLine.get(line);
        if (row == null) {
            aborted = true;
            return true;
        }
        return row.literal || row.protectedComment;
    }

    @Override
    public int getCorrectIndentation(Line line, Buffer requestedBuffer) {
        if (closed)
            throw new IllegalStateException("Indentation scope is closed");
        if (requestedBuffer != buffer)
            throw new IllegalArgumentException("Indentation scope belongs to another buffer");
        if (preserve(line))
            return buffer.getIndentation(line);
        Row row = byLine.get(line);
        ClojureForm form = index.formByIndex(row.context);
        if (row.onlyClosers && row.firstSignificant >= 0 && closedForms[row.firstSignificant] != 0) {
            form = index.formByIndex(closedForms[row.firstSignificant]);
            int opener = form.open().index();
            if (row.number > tokenRows[opener] + 1)
                return tokenColumns[opener];
        }
        if (form.open() == null)
            return 0;
        return model.indentation(form, row.start + row.originalLeading, this);
    }

    @Override
    public int column(int tokenIndex) {
        return tokenColumns[tokenIndex];
    }

    @Override
    public void indented(Line line) {
        if (closed || aborted || !enabled)
            return;
        Row row = byLine.get(line);
        if (!sameOwner() || row == null
                || line.previous() != (row.number == 0 ? null : rows[row.number - 1].line)
                || line.next() != (row.number + 1 == rows.length ? null : rows[row.number + 1].line)) {
            aborted = true;
            return;
        }
        String text = line.getText();
        long nextRevision = buffer.getTextRevision();
        if (text.equals(row.text) && nextRevision == revision)
            return;
        int prefix = leading(text);
        int bodyLength = row.original.length() - row.originalLeading;
        characterVisits += bodyLength;
        // Blank rows may round-trip to identical whitespace after a revision bump.
        if (text.length() - prefix != bodyLength
                || !text.regionMatches(prefix, row.original, row.originalLeading, bodyLength)
                || nextRevision == revision && !text.equals(row.text)
                || nextRevision != revision && text.equals(row.text) && bodyLength != 0) {
            aborted = true;
            return;
        }
        if (!text.equals(row.text)) {
            ++changedLines;
            updateAnchors(row, text, prefix);
            row.text = text;
        }
        revision = nextRevision;
    }

    private void updateAnchors(Row row, String text, int prefix) {
        if (row.firstAnchor < 0)
            return;
        int raw = 0;
        int column = 0;
        while (raw < prefix) {
            column = advance(column, text.charAt(raw++));
            ++characterVisits;
        }
        for (int i = row.firstAnchor; i < row.afterAnchor; ++i) {
            ++tokenVisits;
            int originalOffset = index.tokens().get(i).start() - row.start;
            if (originalOffset < row.originalLeading) {
                tokenColumns[i] = 0;
                continue;
            }
            int offset = prefix + originalOffset - row.originalLeading;
            while (raw < offset) {
                column = advance(column, text.charAt(raw++));
                ++characterVisits;
            }
            tokenColumns[i] = column;
        }
    }

    Cost cost() {
        return new Cost(tokenVisits, characterVisits, changedLines, aborted);
    }

    @Override
    public void close() {
        if (closed)
            return;
        if (!current())
            aborted = true;
        else if (enabled) {
            if (rows == null)
                aborted = true;
            else {
                Line line = buffer.getFirstLine();
                for (Row row : rows) {
                    if (line != row.line || !line.getText().equals(row.text)) {
                        aborted = true;
                        break;
                    }
                    line = line.next();
                }
                if (line != null)
                    aborted = true;
            }
        }
        if (primary != null)
            primary.indentationFinished(cost());
        closed = true;
        buffer = null;
        mode = null;
        owner = null;
        primary = null;
        index = null;
        model = null;
        rows = null;
        byLine = null;
        tokenRows = tokenColumns = openedForms = closedForms = null;
    }
}
