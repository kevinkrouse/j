/*
 * ClojureReplFormatter.java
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
package org.armedbear.j.mode.clojure;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.armedbear.j.FormatTable;
import org.armedbear.j.Editor;
import org.armedbear.j.Formatter;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegment;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.util.Utilities;

/**
 * The REPL transcript formatter. It colors the live input with the Clojure
 * lexer and leaves the transcript as plain text.
 *
 * <p>It never writes the physical {@link Line#flags()}: the command
 * interpreter owns those flags for its INPUT/OUTPUT/PROMPT contract. The
 * lexical state for a live input line comes from the buffer's source view,
 * which carries it across lines so a string or comment that spans lines is
 * recognized on every line it covers.
 */
public final class ClojureReplFormatter extends Formatter {
    /** Format codes for the REPL's own format table. */
    static final int TEXT = 0, COMMENT = 1, STRING = 2, KEYWORD = 3, FUNCTION = 4,
            NUMBER = 5, CONSTANT = 6, DEFINITION = 7, ERROR = 8, READER = 9, CHARACTER = 10,
            PROMPT = 11, OUTPUT = 12;

    private final org.armedbear.j.extension.clojure.ClojureReplBuffer repl;

    public ClojureReplFormatter(org.armedbear.j.extension.clojure.ClojureReplBuffer buffer) {
        this.buffer = buffer;
        this.repl = buffer;
    }

    @Override
    public boolean parseBuffer() {
        // The source view is rebuilt by the buffer on every input change; the
        // formatter never rewrites physical flags.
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
        int sourceLine = repl.sourceLineIndexOf(line);
        if (sourceLine < 0) {
            // Transcript: plain output.
            addSegment(text, OUTPUT);
            return segmentList;
        }
        if (sourceLine == 0) {
            // The prompt line: the prompt prefix, then the first input line.
            int origin = repl.promptOrigin();
            if (origin > 0)
                addSegment(text.substring(0, Math.min(origin, text.length())), PROMPT);
            if (origin < text.length())
                addStyled(text, 0, origin);
            else if (origin == 0)
                addSegment("", TEXT);
            return segmentList;
        }
        // A continuation line: the whole line is source, entering with the
        // state the source view carried to it.
        int state = repl.sourceView() != null ? repl.sourceView().lineState(sourceLine) : 0;
        addStyled(text, state, 0);
        return segmentList;
    }

    /**
     * Add the styled segments for a source line. {@code fullText} is the
     * whole line; the source begins at {@code offset} (the prompt width on
     * the prompt line, 0 on a continuation line). The whole line is detabbed
     * so display columns match what the core computes for the caret, and the
     * source's spans are mapped to those columns from the offset.
     */
    private void addStyled(String fullText, int state, int offset) {
        int tabWidth = buffer.getTabWidth();
        String display = Editor.tabsAreVisible() ? Utilities.makeTabsVisible(fullText, tabWidth)
                : Utilities.detab(fullText, tabWidth);
        int start = Math.min(offset, fullText.length());
        String source = fullText.substring(start);
        ClojureLineScanner.Result result = ClojureLineScanner.scan(source, state);
        // Display column where the source begins.
        int column = 0;
        for (int i = 0; i < start; i++)
            column += fullText.charAt(i) == '\t' ? tabWidth - column % tabWidth : 1;
        int raw = 0;
        for (ClojureLineScanner.Span span : result.spans()) {
            int first = column;
            while (raw < span.end())
                column += source.charAt(raw++) == '\t' ? tabWidth - column % tabWidth : 1;
            addSegment(display, first, column, formatFor(span.role()));
        }
        if (result.spans().isEmpty() && column < display.length())
            addSegment(display, column, display.length(), TEXT);
    }

    private static int formatFor(ClojureTokenRole role) {
        if (role.isPrefix() || role == ClojureTokenRole.SET_LITERAL)
            return READER;
        return switch (role) {
            case COMMENT -> COMMENT;
            case STRING, REGEX -> STRING;
            case CHARACTER -> CHARACTER;
            case KEYWORD -> KEYWORD;
            case NUMBER -> NUMBER;
            case BOOLEAN, NIL -> CONSTANT;
            case INVALID -> ERROR;
            default -> TEXT;
        };
    }

    /** Transcript lines and raw stdin are never code, for pairing and its balance scans alike. */
    @Override
    public boolean isPairingOpaqueLine(Line line) {
        return repl.inputMode() != org.armedbear.j.extension.clojure.ClojureReplBuffer.InputMode.CODE
                || repl.sourceLineIndexOf(line) < 0;
    }

    @Override
    public Optional<LexicalContext> lexicalContextAt(Line line, int offset) {
        int sourceLine = repl.sourceLineIndexOf(line);
        if (sourceLine < 0)
            return Optional.of(LexicalContext.OPAQUE);
        String text = line.getText();
        int origin = sourceLine == 0 ? Math.min(repl.promptOrigin(), text.length()) : 0;
        // The prompt is protected text, not the start of the code.
        if (offset < origin)
            return Optional.of(LexicalContext.OPAQUE);
        int state = repl.sourceView() != null ? repl.sourceView().lineState(sourceLine) : 0;
        return Optional.of(ClojureLineScanner.contextAt(text.substring(origin), state, offset - origin));
    }

    /** Indexed by physical offset, as the core's scans read it, with the prompt prefix OPAQUE. */
    @Override
    public Optional<LexicalContext[]> lexicalContexts(Line line, int end) {
        int sourceLine = repl.sourceLineIndexOf(line);
        if (sourceLine < 0)
            return Optional.empty();
        String text = line.getText();
        int origin = sourceLine == 0 ? Math.min(repl.promptOrigin(), text.length()) : 0;
        int state = repl.sourceView() != null ? repl.sourceView().lineState(sourceLine) : 0;
        LexicalContext[] code = ClojureLineScanner.contexts(text.substring(origin), state, Math.max(0, end - origin));
        if (origin == 0)
            return Optional.of(code);
        LexicalContext[] contexts = new LexicalContext[end + 1];
        Arrays.fill(contexts, 0, Math.min(origin, end + 1), LexicalContext.OPAQUE);
        if (end >= origin)
            System.arraycopy(code, 0, contexts, origin, end - origin + 1);
        return Optional.of(contexts);
    }

    @Override
    public FormatTable getFormatTable() {
        if (formatTable == null) {
            formatTable = new FormatTable("ClojureReplMode");
            formatTable.addEntryFromPrefs(TEXT, "text");
            formatTable.addEntryFromPrefs(COMMENT, "comment");
            formatTable.addEntryFromPrefs(STRING, "string");
            formatTable.addEntryFromPrefs(KEYWORD, "keyword");
            formatTable.addEntryFromPrefs(FUNCTION, "function");
            formatTable.addEntryFromPrefs(NUMBER, "number");
            formatTable.addEntryFromPrefs(CONSTANT, "constant", "keyword");
            formatTable.addEntryFromPrefs(DEFINITION, "definition", "function");
            formatTable.addEntryFromPrefs(ERROR, "error", "text");
            formatTable.addEntryFromPrefs(READER, "punctuation", "text");
            formatTable.addEntryFromPrefs(CHARACTER, "string");
            formatTable.addEntryFromPrefs(PROMPT, "keyword");
            formatTable.addEntryFromPrefs(OUTPUT, "text");
        }
        return formatTable;
    }
}
