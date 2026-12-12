/*
 * ClojureFormatter.java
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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA 02111-1307, USA.
 */
package org.armedbear.j.mode.clojure;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.armedbear.j.Buffer;
import org.armedbear.j.FormatTable;
import org.armedbear.j.Formatter;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.util.Utilities;

public final class ClojureFormatter extends Formatter {
    static final int TEXT = 0, COMMENT = 1, STRING = 2, KEYWORD = 3, FUNCTION = 4,
            NUMBER = 5, CONSTANT = 6, DEFINITION = 7, ERROR = 8, READER = 9, CHARACTER = 10;
    private static final String[] DEFINERS = {
        "def", "defonce", "defn", "defn-", "defmacro", "definline", "defmulti", "defprotocol",
        "definterface", "defrecord", "deftype", "defstruct", "deftest", "deftest-", "defproject"
    };
    private static final int SINGLE = 0, METADATA = 1, DISCARD = 2;
    private record Prefix(int kind, boolean descriptor, Prefix outer) {}
    private record Frame(Frame parent, char opener, int values, boolean definer, boolean method, Prefix pending) {}
    private static final Frame ROOT = new Frame(null, '\0', 0, false, false, null);
    private record StyledSpan(int start, int end, int format) {}
    private record LineData(String text, int flags, Frame entering, Frame leaving, int nextFlags,
            List<StyledSpan> spans) {}

    private final Object parseLock = new Object();
    private final Object ownership = new Object();
    private volatile Map<Line, LineData> lines = Map.of();
    volatile ClojureFolds.CommentBodies commentBodies;
    final AtomicBoolean readingCommentBodies = new AtomicBoolean();
    private volatile boolean disposed;
    private volatile ClojureIndexProvider provider;
    private volatile ClojureIndentation.Cost lastIndentationCost;

    private final boolean dataOnly;

    public ClojureFormatter(Buffer buffer) {
        this(buffer, false);
    }

    ClojureFormatter(Buffer buffer, boolean dataOnly) {
        this.buffer = buffer;
        this.dataOnly = dataOnly;
    }

    boolean isDataOnly() {
        return dataOnly;
    }

    // A code/data policy must match the installed mode, so a formatter outliving a switch never publishes.
    private boolean policyMatchesMode() {
        return dataOnly ? buffer.getMode() instanceof EdnMode : buffer.getMode() instanceof ClojureMode;
    }

    void indentationFinished(ClojureIndentation.Cost cost) {
        if (!disposed)
            lastIndentationCost = cost;
    }

    ClojureIndentation.Cost lastIndentationCost() {
        return lastIndentationCost;
    }

    ClojureIndexProvider indexProvider() {
        synchronized (ownership) {
            if (disposed || buffer.getFormatter() != this || !policyMatchesMode())
                return null;
            if (provider == null)
                provider = new ClojureIndexProvider(buffer, this);
            return provider;
        }
    }

    ClojureIndexProvider existingIndexProvider() {
        return provider;
    }

    ClojureIndexProvider.Snapshot index() {
        ClojureIndexProvider current = indexProvider();
        return current == null ? null : current.index();
    }

    @Override
    public void dispose() {
        ClojureIndexProvider owned;
        synchronized (ownership) {
            if (disposed)
                return;
            disposed = true;
            owned = provider;
            provider = null;
            lines = Map.of();
            commentBodies = null;
        }
        if (owned != null)
            owned.close();
    }

    @Override
    public boolean parseBuffer() {
        if (disposed || !policyMatchesMode())
            return false;
        boolean[] changed = {false};
        // Writers parse reentrantly; never hold parseLock while waiting for their text lock.
        buffer.withReadLock(() -> {
            synchronized (parseLock) {
                long generation = buffer.getFormatterGeneration();
                Formatter installed = buffer.getFormatter();
                if (disposed || installed == null || !installed.usesParser(this))
                    return;
                Map<Line, LineData> before = lines;
                IdentityHashMap<Line, LineData> next = new IdentityHashMap<>();
                ArrayList<Line> flagChanges = null;
                boolean repaint = false;
                Frame frame = ROOT;
                int flags = 0;
                for (Line line = buffer.getFirstLine(); line != null; line = line.next()) {
                    if (disposed || buffer.getFormatterGeneration() != generation
                            || buffer.getFormatter() != installed)
                        return;
                    String text = line.getText();
                    LineData data = before.get(line);
                    boolean sameText = data != null && data.text().equals(text);
                    boolean sameContext = data != null && data.flags() == flags && equivalent(data.entering(), frame);
                    if (!sameText || !sameContext) {
                        LineData refreshed = scan(text, flags, frame);
                        if (!sameContext && (!sameText || !data.spans().equals(refreshed.spans())))
                            repaint = true;
                        data = refreshed;
                    }
                    next.put(line, data);
                    if (line.flags() != flags) {
                        if (flagChanges == null)
                            flagChanges = new ArrayList<>();
                        flagChanges.add(line);
                        repaint = true;
                    }
                    frame = data.leaving();
                    flags = data.nextFlags();
                }
                List<Line> changedFlags = flagChanges == null ? List.of() : flagChanges;
                synchronized (ownership) {
                    if (disposed)
                        return;
                    Boolean committed = buffer.publishForFormatter(installed, generation, () -> {
                        for (Line line : changedFlags)
                            line.setFlags(next.get(line).flags());
                        lines = Collections.unmodifiableMap(next);
                        buffer.setNeedsParsing(false);
                        return Boolean.TRUE;
                    });
                    if (Boolean.TRUE.equals(committed))
                        changed[0] = repaint;
                }
            }
        });
        return changed[0];
    }

    private static boolean equivalent(Frame a, Frame b) {
        while (a != b) {
            if (a == null || b == null || a.opener() != b.opener() || a.values() != b.values()
                    || a.definer() != b.definer() || a.method() != b.method())
                return false;
            Prefix x = a.pending(), y = b.pending();
            while (x != y) {
                if (x == null || y == null || x.kind() != y.kind() || x.descriptor() != y.descriptor())
                    return false;
                x = x.outer();
                y = y.outer();
            }
            a = a.parent();
            b = b.parent();
        }
        return true;
    }

    private LineData scan(String text, int flags, Frame entering) {
        ClojureLineScanner.Result result = ClojureLineScanner.scan(text, flags);
        // Data faces depend only on lexical state, not nesting or pending code prefixes.
        SemanticCursor cursor = dataOnly ? null : new SemanticCursor(entering);
        List<StyledSpan> styled = new ArrayList<>(result.spans().size());
        for (ClojureLineScanner.Span span : result.spans())
            styled.add(new StyledSpan(span.start(), span.end(),
                    cursor == null ? lexicalFormat(span.role(), true) : cursor.consume(text, span)));
        return new LineData(text, flags, dataOnly ? ROOT : entering, cursor == null ? ROOT : cursor.freeze(),
                result.nextState(), List.copyOf(styled));
    }

    private static int lexicalFormat(ClojureTokenRole role, boolean dataOnly) {
        if (role.isPrefix() || role == ClojureTokenRole.SET_LITERAL)
            return READER;
        return switch (role) {
            case COMMENT -> COMMENT;
            case STRING, REGEX -> STRING;
            case CHARACTER -> CHARACTER;
            case KEYWORD -> KEYWORD;
            case NUMBER -> NUMBER;
            case BOOLEAN, NIL -> CONSTANT;
            // Percent-prefixed symbols have no argument-literal meaning in data.
            case ARG -> dataOnly ? TEXT : READER;
            case INVALID -> ERROR;
            default -> TEXT;
        };
    }

    static final class SemanticCursor {
        Frame parent;
        char opener;
        int values;
        boolean definer;
        boolean method;
        Prefix pending;

        /** A standalone form, as printed in an inspector value. */
        SemanticCursor() { this(ROOT); }

        SemanticCursor(Frame frame) { load(frame); }

        void load(Frame frame) {
            parent = frame.parent();
            opener = frame.opener();
            values = frame.values();
            definer = frame.definer();
            method = frame.method();
            pending = frame.pending();
        }

        Frame freeze() {
            return parent == null && pending == null ? ROOT
                    : new Frame(parent, opener, values, definer, method, pending);
        }

        boolean target() {
            for (Prefix p = pending; p != null; p = p.outer())
                if (p.kind() == DISCARD || p.kind() == METADATA && p.descriptor())
                    return false;
            return true;
        }

        void value() {
            while (pending != null) {
                Prefix p = pending;
                pending = p.outer();
                if (p.kind() == METADATA && p.descriptor()) {
                    pending = new Prefix(METADATA, false, pending);
                    return;
                }
                if (p.kind() == DISCARD)
                    return;
            }
            if (parent != null && values < 2)
                ++values;
        }

        int consume(String text, ClojureLineScanner.Span span) {
            ClojureTokenRole role = span.role();
            if (role == ClojureTokenRole.WHITESPACE)
                return TEXT;
            if (role == ClojureTokenRole.COMMENT)
                return COMMENT;
            if (role == ClojureTokenRole.OPEN) {
                Frame enclosing = freeze();
                parent = enclosing;
                opener = text.charAt(span.start());
                values = 0;
                definer = method = false;
                pending = null;
                return TEXT;
            }
            if (role == ClojureTokenRole.CLOSE) {
                if (parent != null) {
                    load(parent);
                    value();
                }
                return TEXT;
            }
            if (role.isPrefix() || role == ClojureTokenRole.SET_LITERAL) {
                int kind = role == ClojureTokenRole.METADATA ? METADATA
                        : role == ClojureTokenRole.DISCARD ? DISCARD : SINGLE;
                pending = new Prefix(kind, kind == METADATA, pending);
                return READER;
            }
            int format = lexicalFormat(role, false);
            boolean symbol = role == ClojureTokenRole.SYMBOL || role == ClojureTokenRole.QUALIFIED_SYMBOL;
            if (opener == '(' && target()) {
                if (values == 0 && symbol) {
                    definer = definer(text, span.start(), span.end());
                    method = named(text, span.start(), span.end(), "defmethod");
                    format = definer ? KEYWORD : FUNCTION;
                }
                else if (values == 1 && (symbol || role == ClojureTokenRole.KEYWORD)) {
                    if (definer)
                        format = DEFINITION;
                    else if (method && symbol)
                        format = FUNCTION;
                }
            }
            if ((role != ClojureTokenRole.STRING && role != ClojureTokenRole.REGEX)
                    || span.state() != ClojureTokenState.PROVISIONAL)
                value();
            return format;
        }
    }

    private static boolean named(String text, int start, int end, String name) {
        int first = ClojureLexicon.unqualifiedStart(text, start, end);
        return end - first == name.length() && text.regionMatches(first, name, 0, name.length());
    }

    private static boolean definer(String text, int start, int end) {
        for (String name : DEFINERS)
            if (named(text, start, end, name))
                return true;
        return false;
    }

    @Override
    public LineSegmentList formatLine(Line line) {
        clearSegmentList();
        if (line == null || line.getText() == null) {
            addSegment("", TEXT);
            return segmentList;
        }
        String text = line.getText();
        Map<Line, LineData> cached = lines;
        LineData data = cached.get(line);
        if (data == null || !data.text().equals(text) || data.flags() != (line.flags() & 7)) {
            Line previousLine = line.previous();
            LineData previous = previousLine == null ? null : cached.get(previousLine);
            Frame entering = previous != null ? previous.leaving() : data != null ? data.entering() : ROOT;
            int flags = previous != null ? previous.nextFlags() : line.flags() & 7;
            data = scan(text, flags, entering);
        }
        int tabWidth = buffer.getTabWidth();
        String display = Utilities.detab(text, tabWidth);
        int raw = 0, column = 0;
        for (StyledSpan span : data.spans()) {
            int first = column;
            while (raw < span.end()) {
                column += text.charAt(raw++) == '\t' ? tabWidth - column % tabWidth : 1;
            }
            addSegment(display, first, column, span.format());
        }
        if (data.spans().isEmpty())
            addSegment("", TEXT);
        return segmentList;
    }

    @Override
    public Optional<LexicalContext> lexicalContextAt(Line line, int offset) {
        return Optional.of(ClojureLineScanner.contextAt(line.getText(), line.flags(), offset));
    }

    @Override
    public Optional<LexicalContext[]> lexicalContexts(Line line, int end) {
        return Optional.of(ClojureLineScanner.contexts(line.getText(), line.flags(), end));
    }

    @Override
    public FormatTable getFormatTable() {
        if (formatTable == null)
            formatTable = syntaxTable(dataOnly);
        return formatTable;
    }

    static FormatTable syntaxTable(boolean dataOnly) {
        FormatTable table = new FormatTable(dataOnly ? "EdnMode" : "ClojureMode");
        table.addEntryFromPrefs(TEXT, "text");
        table.addEntryFromPrefs(COMMENT, "comment");
        table.addEntryFromPrefs(STRING, "string");
        table.addEntryFromPrefs(KEYWORD, "keyword");
        table.addEntryFromPrefs(FUNCTION, "function");
        table.addEntryFromPrefs(NUMBER, "number");
        table.addEntryFromPrefs(CONSTANT, "constant", "keyword");
        table.addEntryFromPrefs(DEFINITION, "definition", "function");
        table.addEntryFromPrefs(ERROR, "error", "text");
        table.addEntryFromPrefs(READER, "punctuation", "text");
        table.addEntryFromPrefs(CHARACTER, "string");
        return table;
    }
}
