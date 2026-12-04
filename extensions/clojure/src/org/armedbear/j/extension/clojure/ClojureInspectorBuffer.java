/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.BufferCommands;
import org.armedbear.j.Command;
import org.armedbear.j.Editor;
import org.armedbear.j.KeyMap;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.mode.clojure.ClojureInspectorFormatter;
import org.armedbear.j.mode.text.PlainTextMode;

/**
 * Read-only popup for one CIDER inspector value. The server owns all inspector
 * state; this buffer holds only the latest rendering and issues navigation
 * against the session it was opened with, never another.
 *
 * <p>The rendering is an EDN <em>string</em> that is never evaluated: a tolerant
 * capped reader turns the flat directive sequence into text plus actionable
 * spans. Both the modern vector directives ({@code [:value "x" 3]},
 * {@code [:newline]}) and the legacy Orchard list directives
 * ({@code (list :value "x" 3)}, {@code (:newline)}) are understood; anything
 * unknown or malformed is skipped or stops parsing with a visible note, never
 * an exception and never unbounded work.</p>
 *
 * <p>Keys (buffer-local only, no global registration, and ahead of Vim's
 * normal mode): Enter pushes into the value under the caret, Backspace pops,
 * {@code n} next page, {@code p} previous page, {@code q} quits.</p>
 */
public final class ClojureInspectorBuffer extends Buffer {
    private final NreplSession session;
    private final KeyMap keys;
    private final KeyMap modalKeys = new KeyMap();
    private NreplSession.Inspection current;
    /** Spans of actionable values: {line, startColumn, endColumn, idx}. */
    private List<int[]> spans = List.of();
    private int navSeq;
    private boolean navigating;

    /** Opens the popup on the EDT; every later navigation stays on this session. */
    public static void show(Editor editor, NreplSession session, NreplSession.Inspection result) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> show(editor, session, result));
            return;
        }
        ClojureInspectorBuffer buffer = new ClojureInspectorBuffer(editor.getBuffer(), session, result);
        // show returns the window the popup went to, not necessarily editor's.
        buffer.placeCaret(editor.show(buffer));
    }

    ClojureInspectorBuffer(Buffer parent, NreplSession session, NreplSession.Inspection result) {
        this.session = session;
        this.current = result;
        type = TYPE_OUTPUT;
        supportsUndo = false;
        readOnly = true;
        setTransient(true);
        setParentBuffer(parent);
        setTitle("Clojure Inspector");
        setMode(PlainTextMode.getMode());
        setProperty(Property.SHOW_LINE_NUMBERS, false);
        setProperty(Property.VERTICAL_RULE, 0);
        lineSeparator = "\n";
        setInitialized(true);
        render();
        keys = super.getKeyMapForMode().copy();
        bindNavigation(keys);
        bindNavigation(modalKeys);
    }

    private void bindNavigation(KeyMap km) {
        km.mapKey(KeyEvent.VK_ENTER, 0, "clojureInspectorPush", this::pushAtCaret);
        km.mapKey(KeyEvent.VK_BACK_SPACE, 0, "clojureInspectorPop", this::pop);
        km.mapKey('n', new Command("clojureInspectorNextPage", e -> nextPage()));
        km.mapKey('p', new Command("clojureInspectorPrevPage", e -> previousPage()));
        km.mapKey('q', new Command("clojureInspectorQuit", e -> quit()));
    }

    @Override
    public String getFileNameForDisplay() { return title; }

    @Override
    public KeyMap getKeyMapForMode() { return keys; }

    /** Vim's normal mode has its own Backspace, n and p; the inspector's win in this buffer. */
    @Override
    public KeyMap getModalKeyMapForMode() { return modalKeys; }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    private void render() {
        Rendering rendering = Rendering.parse(current.rendering());
        StringBuilder text = new StringBuilder();
        text.append("Inspector: ").append(pathText(current.path())).append('\n');
        List<int[]> spans = new ArrayList<>();
        rendering.writeTo(text, spans, 1);
        if (rendering.note != null)
            text.append("\n[Inspector: ").append(rendering.note).append(']');
        this.spans = spans;
        setFormatterFactory(() -> new ClojureInspectorFormatter(this, spans));
        setText(text.toString());
    }

    private static String pathText(String path) {
        // cider-nrepl sends (pr-str (seq path)): "nil" at the root.
        String p = path == null ? "" : path.strip();
        return p.isEmpty() || p.equals("nil") || p.equals("()") ? "(root)" : p;
    }

    /** The idx of the actionable value covering the position, or -1. */
    int valueIndexAt(int line, int column) {
        for (int[] span : spans) {
            if (span[0] == line && span[1] <= column && column < span[2])
                return span[3];
        }
        return -1;
    }

    /** The first actionable position, or the header start when there is none. */
    int[] firstActionablePosition() {
        return spans.isEmpty() ? new int[] {0, 0} : new int[] {spans.get(0)[0], spans.get(0)[1]};
    }

    /**
     * setDot alone leaves the drawn caret at its old column; this runs from
     * deferred tasks with no dispatcher pass afterwards, so sync and repaint.
     */
    private void placeCaret(Editor editor) {
        int[] at = firstActionablePosition();
        editor.setDot(at[0], at[1]);
        editor.moveCaretToDotCol();
        editor.setUpdateFlag(org.armedbear.j.Constants.REPAINT);
        editor.updateDisplay();
    }

    // ------------------------------------------------------------------
    // Navigation
    // ------------------------------------------------------------------

    void pushAtCaret() {
        Editor editor = Editor.currentEditor();
        if (editor == null || editor.getBuffer() != this)
            return;
        Position dot = editor.getDot();
        if (dot == null || dot.getLine() == null)
            return;
        int idx = valueIndexAt(dot.getLine().lineNumber(), dot.getOffset());
        if (idx < 0) {
            status("No inspector value under the caret; place the caret on a value and press Enter");
            return;
        }
        navigate("inspect-push", idx);
    }

    void pop() { navigate("inspect-pop", 0); }

    void nextPage() { navigate("inspect-next-page", 0); }

    void previousPage() { navigate("inspect-prev-page", 0); }

    /** Sends one navigation op against the captured session; stale or failed replies never render. */
    private void navigate(String op, int idx) {
        if (navigating) {
            status("Inspector: navigation already in progress");
            return;
        }
        if (session.state() == NreplSession.State.CLOSED) {
            status("Inspector: the session it was opened on is closed");
            return;
        }
        NreplSession.Inspection previous = current;
        int seq = ++navSeq;
        navigating = true;
        try {
            session.inspectNavigation(previous, op, idx).whenComplete((next, failure) ->
                    SwingUtilities.invokeLater(() -> {
                        if (seq != navSeq)
                            return; // a newer navigation owns the buffer now
                        navigating = false;
                        if (failure != null) {
                            status("Inspector: " + message(failure));
                            return;
                        }
                        // A newer inspection start on the same session supersedes this popup.
                        if (!session.isCurrentInspection(next)) {
                            status("Inspector: superseded by a newer inspection on this session");
                            return;
                        }
                        current = next;
                        render();
                        // setText clears the dot in every window showing this buffer, focused or not.
                        for (Editor editor : Editor.getEditorList())
                            if (editor.getBuffer() == this)
                                placeCaret(editor);
                    }));
        }
        catch (RuntimeException failure) {
            navigating = false;
            status("Inspector: " + message(failure));
        }
    }

    private void quit() {
        Editor editor = Editor.currentEditor();
        if (editor != null && editor.getBuffer() == this)
            BufferCommands.killBuffer(editor);
    }

    private void status(String message) {
        Editor editor = Editor.currentEditor();
        if (editor != null && editor.getBuffer() == this)
            editor.status(message);
    }

    private static String message(Throwable failure) {
        Throwable cause = ClojureDocumentation.unwrap(failure);
        return cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
    }

    // ------------------------------------------------------------------
    // The flat rendering reader
    // ------------------------------------------------------------------

    /**
     * A parsed rendering: literal text, value segments with their idx, and an
     * optional note when input was truncated or malformed. Parsing never
     * evaluates EDN and never allocates past the caps below.
     */
    static final class Rendering {
        private static final int MAX_INPUT = 1 << 20;      // one MiB of EDN
        private static final int MAX_TEXT = 1 << 20;       // one MiB of display text
        private static final int MAX_ELEMENTS = 100_000;   // tokens read
        private static final int MAX_DEPTH = 32;           // nesting of containers
        private static final int MAX_SPANS = 50_000;       // actionable values
        private static final int MAX_INDENT = 1000;        // spaces from [:indent n]

        private final StringBuilder text = new StringBuilder();
        /** Value segments: {line, startColumn, endColumn, idx}. */
        private final List<int[]> segments = new ArrayList<>();
        private int line;
        private int column;
        private String note;

        /** Reads one flat rendering sequence; never throws, whatever the server sent. */
        static Rendering parse(String edn) {
            Rendering rendering = new Rendering();
            if (edn == null || edn.isEmpty()) {
                rendering.note = "the server sent no rendering";
                return rendering;
            }
            String input = edn;
            if (input.length() > MAX_INPUT) {
                input = input.substring(0, MAX_INPUT);
                rendering.note = "rendering truncated at " + MAX_INPUT + " characters";
            }
            EdnReader reader = new EdnReader(input);
            Object top = reader.value(0);
            if (top == null && !reader.stopped)
                rendering.note = "the server sent no rendering";
            else if (top instanceof List<?> elements) {
                // Whatever parsed before a malformation is shown; the note says where it stopped.
                for (Object element : elements)
                    rendering.directive(element);
            }
            else
                rendering.directive(top);
            if (reader.stopped && rendering.note == null)
                rendering.note = "malformed rendering: " + reader.reason;
            return rendering;
        }

        private void directive(Object element) {
            if (element instanceof String s) {
                literal(s);
                return;
            }
            if (!(element instanceof List<?> parts) || parts.isEmpty())
                return; // scalars and empty containers carry nothing to show
            int skip = 0;
            if (parts.get(0) instanceof Symbol) // legacy (list :value "x" 3)
                skip = 1;
            if (skip >= parts.size() || !(parts.get(skip) instanceof Keyword keyword))
                return;
            switch (keyword.name) {
                case "newline" -> newline();
                case "indent" -> {
                    long n = skip + 1 < parts.size() && parts.get(skip + 1) instanceof Long n0 ? n0 : 0;
                    literal(" ".repeat((int) Math.max(0, Math.min(n, MAX_INDENT))));
                }
                case "page" -> { } // pagination is the server's; the rendering already shows the page
                case "value" -> {
                    if (skip + 2 < parts.size() && parts.get(skip + 1) instanceof String s
                            && parts.get(skip + 2) instanceof Long idx && idx >= 0 && idx <= Integer.MAX_VALUE)
                        value(s, idx.intValue());
                    else if (skip + 1 < parts.size() && parts.get(skip + 1) instanceof String s)
                        literal(s); // a value with no usable index is still text
                }
                default -> { } // unknown directive: skip it
            }
        }

        private void literal(String s) {
            for (int i = 0; i < s.length(); ++i) {
                if (text.length() >= MAX_TEXT) {
                    truncated();
                    return;
                }
                char c = s.charAt(i);
                if (c == '\n') {
                    text.append('\n');
                    ++line;
                    column = 0;
                }
                else if (c != '\r') {
                    text.append(c);
                    ++column;
                }
            }
        }

        private void value(String s, int idx) {
            int startLine = line;
            int start = column;
            // A value is one actionable span on one line, whatever its printed form holds.
            literal(s.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' '));
            if (segments.size() < MAX_SPANS)
                segments.add(new int[] {startLine, start, column, idx});
            else if (note == null)
                note = "too many values to make them all actionable";
        }

        private void newline() {
            if (text.length() < MAX_TEXT) {
                text.append('\n');
                ++line;
                column = 0;
            }
            else
                truncated();
        }

        private void truncated() {
            if (note == null)
                note = "rendering truncated at " + MAX_TEXT + " characters";
        }

        /** Appends the parsed text and shifts the segment line numbers by {@code lineOffset}. */
        void writeTo(StringBuilder into, List<int[]> spans, int lineOffset) {
            into.append(text);
            for (int[] segment : segments)
                spans.add(new int[] {segment[0] + lineOffset, segment[1], segment[2], segment[3]});
        }

        /** Why the rendering is incomplete, or null when it was read whole. */
        String note() { return note; }
    }

    /** A tolerant EDN reader for the rendering subset: no evaluation, hard caps, no exceptions. */
    private static final class EdnReader {
        private final String s;
        private int pos;
        private int elements;
        boolean stopped;
        String reason;

        EdnReader(String s) { this.s = s; }

        private void stop(String why) { stopped = true; reason = why; }

        private void skipIgnored() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (Character.isWhitespace(c) || c == ',')
                    ++pos;
                else if (c == ';')
                    while (pos < s.length() && s.charAt(pos) != '\n')
                        ++pos;
                else if (c == '^' || c == '@') // metadata and deref never carry directives
                    ++pos;
                else
                    return;
            }
        }

        Object value(int depth) {
            if (stopped)
                return null;
            if (++elements > Rendering.MAX_ELEMENTS) {
                stop("more than " + Rendering.MAX_ELEMENTS + " elements");
                return null;
            }
            skipIgnored();
            if (pos >= s.length()) {
                stop("input ended mid-form");
                return null;
            }
            char c = s.charAt(pos);
            if (c == '[' || c == '(' || c == '{')
                return collection(c == '[' ? ']' : c == '(' ? ')' : '}', depth);
            if (c == '#' && pos + 1 < s.length() && s.charAt(pos + 1) == '{') {
                pos += 2;
                return collection('}', depth);
            }
            if (c == '"')
                return string();
            if (c == '-' || c == '+' || Character.isDigit(c))
                return number();
            if (c == ':')
                return new Keyword(token().substring(1));
            if (c == '\\') {
                ++pos;
                if (pos < s.length())
                    ++pos; // the character itself, even a delimiter as in \( or \"
                token(); // a character literal such as \newline is not a directive
                return null;
            }
            if (c == ']' || c == ')' || c == '}') {
                stop("unbalanced closer at " + pos);
                return null;
            }
            String t = token();
            if (t.isEmpty()) {
                stop("unexpected character '" + c + "' at " + pos);
                return null;
            }
            return new Symbol(t); // nil, true, list, anything else: inert
        }

        private List<Object> collection(char closer, int depth) {
            if (depth >= Rendering.MAX_DEPTH) {
                stop("nested deeper than " + Rendering.MAX_DEPTH);
                return null;
            }
            char opener = s.charAt(pos);
            List<Object> items = new ArrayList<>();
            ++pos;
            while (true) {
                skipIgnored();
                if (pos >= s.length()) {
                    stop("unterminated " + opener);
                    return items;
                }
                if (s.charAt(pos) == closer) {
                    ++pos;
                    return items;
                }
                Object item = value(depth + 1);
                if (item != null)
                    items.add(item); // a partial item, as a cut-off string, still shows
                if (stopped)
                    return items;
            }
        }

        private String string() {
            StringBuilder sb = new StringBuilder();
            ++pos; // opening quote
            while (true) {
                if (pos >= s.length()) {
                    stop("unterminated string");
                    return sb.toString();
                }
                char c = s.charAt(pos++);
                if (c == '"')
                    return sb.toString();
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
                if (pos >= s.length()) {
                    stop("unterminated escape");
                    return sb.toString();
                }
                char e = s.charAt(pos++);
                switch (e) {
                    case '\\' -> sb.append('\\');
                    case '"' -> sb.append('"');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case '/' -> sb.append('/');
                    case 'u' -> {
                        if (pos + 4 > s.length()) {
                            stop("truncated \\u escape");
                            return sb.toString();
                        }
                        String hex = s.substring(pos, pos + 4);
                        try {
                            sb.append((char) Integer.parseInt(hex, 16));
                        }
                        catch (NumberFormatException ignored) {
                            stop("bad \\u escape \\u" + hex);
                            return sb.toString();
                        }
                        pos += 4;
                    }
                    default -> {
                        stop("bad escape \\" + e);
                        return sb.toString();
                    }
                }
            }
        }

        private Object number() {
            String t = token();
            try {
                return Long.valueOf(t);
            }
            catch (NumberFormatException ignored) {
                return new Symbol(t); // ratios, floats, overflow: never an idx
            }
        }

        private String token() {
            int start = pos;
            while (pos < s.length() && !isDelimiter(s.charAt(pos)))
                ++pos;
            return s.substring(start, pos);
        }

        private static boolean isDelimiter(char c) {
            return Character.isWhitespace(c) || c == ',' || c == '"' || c == ';' || c == '[' || c == ']'
                    || c == '{' || c == '}' || c == '(' || c == ')';
        }
    }

    private record Keyword(String name) { }

    private record Symbol(String name) { }
}
