/*
 * ClojureReplSourceView.java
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

import java.util.List;

/**
 * A versioned, prompt-free view of the REPL's current editable code input.
 *
 * <p>The physical REPL buffer interleaves prompt, output and input lines and
 * reserves {@link org.armedbear.j.Line#flags()} for the command-interpreter
 * INPUT/OUTPUT/PROMPT contract, so the *language* state of the editable input
 * lives here instead: prompt-stripped source, its own reader index, and the
 * source-column-to-display-column mapping. Line 0 is the text after the prompt
 * and shows at display column {@code origin + c}; continuation lines map one to
 * one from column zero, so their leading whitespace is real submitted input.
 *
 * <p>Immutable once built; the REPL rebuilds it on every input change and never
 * touches physical transcript flags or positions.
 */
public final class ClojureReplSourceView {
    /** The prompt-free source lines: index 0 is the text after the prompt. */
    private final List<String> lines;
    /** The display column where the first source line's code begins. */
    private final int origin;
    /** The revision of the source text this view was built from. */
    private final long revision;
    /** The reader index over the joined source text. */
    private final ClojureIndex index;
    /** Display column of each token, by token index. */
    private final int[] tokenColumns;
    /** The source line each token belongs to, by token index. */
    private final int[] tokenLines;
    /** The enclosing form index for each source line, by line index. */
    private final int[] lineContext;
    /** The lexical state entering each source line, by line index (ClojureLineScanner state). */
    private final int[] lineStates;
    /** The indentation model, or null when indentation is disabled. */
    private final ClojureIndentationModel model;
    private final int tabWidth;

    private ClojureReplSourceView(List<String> lines, int origin, long revision,
            ClojureIndex index, int[] tokenColumns, int[] tokenLines,
            int[] lineContext, int[] lineStates, ClojureIndentationModel model, int tabWidth) {
        this.lines = lines;
        this.origin = origin;
        this.revision = revision;
        this.index = index;
        this.tokenColumns = tokenColumns;
        this.tokenLines = tokenLines;
        this.lineContext = lineContext;
        this.lineStates = lineStates;
        this.model = model;
        this.tabWidth = tabWidth;
    }

    /**
     * Build a view over the given prompt-free source lines.
     *
     * @param lines   the editable source lines; index 0 is the text after the
     *                prompt, the rest are continuation lines verbatim
     * @param origin  the display column where line 0's code begins (prompt width)
     * @param revision the source revision, carried through for staleness checks
     * @param spec    the indentation spec, or null to disable indentation
     * @param dialect the Clojure dialect for the indent model ("clj"/"cljs")
     * @param tabWidth the buffer tab width, for display-column arithmetic
     */
    public static ClojureReplSourceView build(List<String> lines, int origin, long revision,
            ClojureIndentSpec spec, String dialect, int tabWidth) {
        String joined = String.join("\n", lines);
        ClojureIndex index = ClojureReader.parse(new ClojureSource(joined, revision));
        int[] tokenColumns = new int[index.tokens().size()];
        int[] tokenLines = new int[index.tokens().size()];
        buildTokenColumns(index, lines, origin, tabWidth, tokenColumns, tokenLines);
        int[] lineContext = buildLineContext(index, lines);
        int[] lineStates = buildLineStates(lines);
        ClojureIndentationModel model = spec != null && spec.indentationEnabled()
                ? new ClojureIndentationModel(index, spec, dialect, false)
                : null;
        return new ClojureReplSourceView(List.copyOf(lines), origin, revision, index,
                tokenColumns, tokenLines, lineContext, lineStates, model, tabWidth);
    }

    /**
     * The lexical state entering each source line, carried forward with the
     * line scanner so a string or comment that spans lines is recognized on
     * every line it covers.
     */
    private static int[] buildLineStates(List<String> lines) {
        int[] states = new int[lines.size()];
        int state = 0;
        for (int i = 0; i < lines.size(); i++) {
            states[i] = state;
            state = ClojureLineScanner.scan(lines.get(i), state).nextState() & 7;
        }
        return states;
    }

    /** The lexical state entering the given source line. */
    public int lineState(int sourceLine) {
        return lineStates[sourceLine];
    }

    /**
     * Compute each token's display column. Line 0's columns are offset by the
     * prompt origin; continuation lines map one to one. Tabs advance to the
     * next tab stop in display space.
     */
    private static void buildTokenColumns(ClojureIndex index, List<String> lines, int origin,
            int tabWidth, int[] tokenColumns, int[] tokenLines) {
        // Line start offsets in the joined source.
        int[] lineStart = new int[lines.size()];
        int acc = 0;
        for (int i = 0; i < lines.size(); i++) {
            lineStart[i] = acc;
            acc += lines.get(i).length() + 1;
        }
        for (ClojureToken token : index.tokens()) {
            int line = lineOfOffset(lineStart, token.start());
            tokenLines[token.index()] = line;
            int base = line == 0 ? origin : 0;
            String text = lines.get(line);
            int column = base;
            for (int i = 0; i < token.start() - lineStart[line]; i++)
                column = advance(column, text.charAt(i), tabWidth);
            tokenColumns[token.index()] = column;
        }
    }

    /** The enclosing form index at each source line's leading offset. */
    private static int[] buildLineContext(ClojureIndex index, List<String> lines) {
        int[] lineStart = new int[lines.size()];
        int acc = 0;
        for (int i = 0; i < lines.size(); i++) {
            lineStart[i] = acc;
            acc += lines.get(i).length() + 1;
        }
        int[] openedForms = new int[index.tokens().size()];
        int[] closedForms = new int[index.tokens().size()];
        for (ClojureForm form : index.forms()) {
            if (form.open() != null)
                openedForms[form.open().index()] = form.formIndex();
            if (form.close() != null)
                closedForms[form.close().index()] = form.formIndex();
        }
        int[] context = new int[lines.size()];
        int tokenIndex = 0;
        int current = 0;
        List<ClojureToken> tokens = index.tokens();
        for (int line = 0; line < lines.size(); line++) {
            int leading = leading(lines.get(line));
            int point = lineStart[line] + leading;
            while (tokenIndex < tokens.size() && tokens.get(tokenIndex).start() < point) {
                ClojureToken token = tokens.get(tokenIndex++);
                while (current != 0 && index.formByIndex(current).end() <= token.start())
                    current = index.formByIndex(current).parent().formIndex();
                if (token.role() == ClojureTokenRole.OPEN)
                    current = openedForms[token.index()];
                else if (token.role() == ClojureTokenRole.CLOSE && closedForms[token.index()] != 0)
                    current = index.formByIndex(closedForms[token.index()]).parent().formIndex();
            }
            context[line] = current;
        }
        return context;
    }

    private static int lineOfOffset(int[] lineStart, int offset) {
        int lo = 0;
        int hi = lineStart.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (lineStart[mid] <= offset)
                lo = mid;
            else
                hi = mid - 1;
        }
        return lo;
    }

    private static int advance(int column, char c, int tabWidth) {
        return c == '\t' ? column + tabWidth - column % tabWidth : column + 1;
    }

    private static int leading(String text) {
        int i = 0;
        while (i < text.length() && Character.isWhitespace(text.charAt(i)))
            ++i;
        return i;
    }

    public long revision() {
        return revision;
    }

    public int origin() {
        return origin;
    }

    public int lineCount() {
        return lines.size();
    }

    public String line(int i) {
        return lines.get(i);
    }

    public ClojureIndex index() {
        return index;
    }

    /** Whether the whole input is a complete set of reader forms. */
    public boolean isInputComplete() {
        return index.isInputComplete();
    }

    /** Whether the input has reader errors. */
    public boolean hasErrors() {
        return index.hasErrors();
    }

    /**
     * The display column a continuation source line should be indented to.
     * Returns the current leading width unchanged when indentation is disabled
     * or the line has no enclosing form.
     *
     * @param sourceLine the source line index (0 is the prompt line; callers
     *                 must not reindent it)
     */
    public int correctIndentColumn(int sourceLine) {
        if (model == null || sourceLine <= 0 || sourceLine >= lines.size()) {
            // Out of range: no enclosing form to consult. Return the current
            // leading of the nearest valid line, unchanged.
            if (lines.isEmpty())
                return 0;
            int clamped = Math.max(0, Math.min(sourceLine, lines.size() - 1));
            return leading(lines.get(clamped));
        }
        ClojureForm form = index.formByIndex(lineContext[sourceLine]);
        if (form == null || form.open() == null)
            return leading(lines.get(sourceLine));
        int leading = leading(lines.get(sourceLine));
        int sourceOffset = sourceOffset(sourceLine, leading);
        // As in files: a line of closers below the opener's next line lines
        // up with the opener, as an opted-in pair expansion leaves it.
        ClojureForm closed = closedByCloserLine(sourceOffset, sourceOffset - leading + lines.get(sourceLine).length());
        if (closed != null && tokenLines[closed.open().index()] < sourceLine - 1)
            return tokenColumns[closed.open().index()];
        return model.indentation(form, sourceOffset, this::displayColumn);
    }

    /** The form closed by the first token of a line holding only closers and trivia, else null. */
    private ClojureForm closedByCloserLine(int start, int end) {
        ClojureToken at = index.tokenAt(start);
        if (at == null)
            return null;
        List<ClojureToken> tokens = index.tokens();
        ClojureToken first = null;
        for (int i = at.index(); i < tokens.size() && tokens.get(i).start() < end; i++) {
            ClojureToken token = tokens.get(i);
            if (token.role().isTrivia())
                continue;
            if (token.role() != ClojureTokenRole.CLOSE)
                return null;
            if (first == null)
                first = token;
        }
        if (first == null)
            return null;
        ClojureForm form = index.formAt(first.start());
        return form != null && form.close() == first && form.open() != null ? form : null;
    }

    /** The display column of a token, by token index. */
    public int displayColumn(int tokenIndex) {
        return tokenColumns[tokenIndex];
    }

    /** The source offset (in the joined source) of a source line's offset. */
    public int sourceOffset(int sourceLine, int offsetInLine) {
        int acc = 0;
        for (int i = 0; i < sourceLine; i++)
            acc += lines.get(i).length() + 1;
        return acc + offsetInLine;
    }

    /**
     * The lexical context at a source offset, for matching and pairing.
     * Literals (strings, comments) report non-NEUTRAL so pairing and matching
     * skip them.
     */
    public org.armedbear.j.LexicalContext contextAtSource(int sourceOffset) {
        // Map the source offset to a line and offset-in-line, then scan.
        int acc = 0;
        for (int i = 0; i < lines.size(); i++) {
            int len = lines.get(i).length();
            if (sourceOffset <= acc + len)
                return ClojureLineScanner.contextAt(lines.get(i), lineStates[i], sourceOffset - acc);
            acc += len + 1;
        }
        return org.armedbear.j.LexicalContext.NEUTRAL;
    }

    /** The eligible reader token's prefix, including when the caret is inside the token. */
    public String identifierPrefix(int sourceOffset) {
        return ClojureCompletionCapture.prefix(index, sourceOffset);
    }
}
