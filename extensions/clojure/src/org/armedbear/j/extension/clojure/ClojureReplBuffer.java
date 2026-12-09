/*
 * ClojureReplBuffer.java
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
package org.armedbear.j.extension.clojure;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import org.armedbear.j.Buffer;
import org.armedbear.j.CommandInterpreterBuffer;
import org.armedbear.j.Display;
import org.armedbear.j.EditInputPolicy;
import org.armedbear.j.Editor;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.Region;
import org.armedbear.j.mode.clojure.ClojureReplFormatter;
import org.armedbear.j.mode.clojure.ClojureReplSourceView;

/**
 * The interactive Clojure REPL buffer. Extends {@link CommandInterpreterBuffer}
 * directly — never {@code LispShellBuffer}, which Common Lisp commands find by
 * {@code instanceof} and send to directly.
 *
 * <p>The buffer owns the protected input boundary, the language source view,
 * the CODE/RAW_STDIN edit policy, and the transcript-write path that inserts
 * async output above the live input while rebasing the pending undo records
 * that describe that input. Eval activity and input-wait state live here, not
 * in {@code Buffer.isBusy}: the dispatcher drops typed characters while that
 * flag is set, including during {@code need-input}.
 *
 * <p>The live input is the trailing editable region: the prompt line (prompt
 * text plus the first line of user code) followed by continuation lines;
 * everything above is protected transcript. The prompt line's code begins at
 * {@code promptOrigin}; its leading text is the protected prompt and is never
 * reindented.
 */
public final class ClojureReplBuffer extends CommandInterpreterBuffer {
    /** The behavior of the live input area. */
    public enum InputMode {
        /** Ordinary code input: pairing, indentation and completion apply. */
        CODE,
        /** Raw stdin: the runtime is awaiting input; no language behavior. */
        RAW_STDIN
    }

    private final String projectKey;
    /** Transcript line cap; output above the live input is trimmed past it. */
    private final int lineCap;
    /** Lexical state for protected transcript lines that contain known Clojure. */
    public record TranscriptStyle(int offset, int state) {}

    private static final TranscriptStyle CODE_START = new TranscriptStyle(0, 0);
    private final IdentityHashMap<Line, TranscriptStyle> transcriptStyles = new IdentityHashMap<>();

    private volatile InputMode inputMode = InputMode.CODE;
    private volatile boolean evaluating;
    /** The request id of the in-flight eval; DONE only finishes on a match. */
    private volatile String pendingEvalId;

    /** The prompt line: prompt text plus the first line of user input. Null when no live input. */
    private Line promptLine;
    // Only valid while there is no live input; user edits can replace its tail.
    private Position transcriptEnd;
    /** The display column where the first input line's code begins (the prompt width). */
    private int promptOrigin;
    /** The versioned source view of the editable input, rebuilt on change. */
    private volatile ClojureReplSourceView sourceView;

    /** Submitted inputs, oldest first, for Ctrl-P/Ctrl-N recall. */
    private final java.util.List<String> history = new java.util.ArrayList<>();
    /** Recall cursor: history.size() means "at the live input, nothing recalled". */
    private int historyIndex;
    /** The live input stashed when recall began, restored when recall ends. */
    private String pendingInput;

    /** The recalled inputs, oldest first. */
    public java.util.List<String> history() {
        return java.util.Collections.unmodifiableList(history);
    }

    /** Record a submitted input for recall, resetting the recall cursor. */
    public void addHistory(String source) {
        if (source == null || source.isEmpty())
            return;
        // Collapse consecutive duplicates the way a shell does.
        if (!history.isEmpty() && history.get(history.size() - 1).equals(source)) {
            historyIndex = history.size();
            return;
        }
        history.add(source);
        historyIndex = history.size();
    }

    /**
     * Recall the previous input (Ctrl-P). Returns the text to show, or null
     * when already at the oldest entry. Stashes the live input the first
     * time recall begins so Ctrl-N can restore it.
     */
    public String recallPrevious() {
        if (history.isEmpty())
            return null;
        if (historyIndex == history.size())
            pendingInput = currentInputSource();
        if (historyIndex == 0)
            return null;
        historyIndex--;
        return history.get(historyIndex);
    }

    /**
     * Recall the next input (Ctrl-N). Returns the text to show, or null when
     * already at the newest position. At the newest position the stashed
     * live input is restored.
     */
    public String recallNext() {
        if (historyIndex >= history.size())
            return null;
        historyIndex++;
        if (historyIndex == history.size())
            return pendingInput == null ? "" : pendingInput;
        return history.get(historyIndex);
    }

    /** Forget the recall cursor and stash; the live input is current again. */
    public void resetRecall() {
        historyIndex = history.size();
        pendingInput = null;
    }

    public ClojureReplBuffer(String projectKey) {
        this(projectKey, ClojureRuntime.DEFAULT_LINE_CAP);
    }

    public ClojureReplBuffer(String projectKey, int lineCap) {
        this.projectKey = projectKey;
        this.lineCap = Math.max(2, lineCap);
        type = TYPE_OUTPUT;
        setTitle("Clojure REPL [" + projectKey + "]");
        setTransient(true);
        supportsUndo = true;
        setProperty(Property.VERTICAL_RULE, 0);
        setProperty(Property.SHOW_LINE_NUMBERS, false);
        setProperty(Property.HIGHLIGHT_MATCHING_BRACKET, false);
        setProperty(Property.AUTO_PASTE_LINES, false);
        org.armedbear.j.mode.clojure.ClojureReplMode replMode =
                org.armedbear.j.mode.clojure.ClojureReplMode.getMode();
        if (replMode != null)
            mode = replMode;
        setFormatterFactory(() -> new ClojureReplFormatter(this));
        // The mode and formatter are set here, not by Buffer.initialize(): a
        // fileless buffer would default to Plain Text there, clobbering the
        // REPL mode and its keymap (Enter would insert a newline instead of
        // submitting). Mark the buffer initialized so initialize() is
        // skipped, as ShellBuffer does.
        setInitialized(true);
    }

    /**
     * Folding is disabled: a fold snapshot's saved geometry encodes
     * whole-buffer layout that a transcript insertion cannot rebase. With no
     * foldable lines the buffer records no fold snapshots of its own; one that
     * still goes pending (incremental find records one) is reported by
     * {@code rebaseUndo}, and the pending undo is then discarded.
     */
    @Override
    public org.armedbear.j.Folds getFolds() {
        return NO_FOLDS;
    }

    private static final org.armedbear.j.Folds NO_FOLDS = new org.armedbear.j.Folds() {
        @Override
        public Line[] getFoldRange(Editor editor, Line line) {
            return null;
        }

        @Override
        public boolean isFoldStart(Buffer buffer, Line line) {
            return false;
        }

        @Override
        public void foldAll(Editor editor) {
        }
    };

    /** The last line of the buffer, or null when empty. */
    public Line lastLine() {
        Line line = getFirstLine();
        if (line == null)
            return null;
        while (line.next() != null)
            line = line.next();
        return line;
    }

    public String projectKey() {
        return projectKey;
    }

    // The mode is installed by the mode list; the buffer reports its own.
    @Override
    public boolean isLisp() {
        return false;
    }

    @Override
    public Position getReadlineInputStart() {
        return promptLine == null ? null : new Position(promptLine, promptOrigin);
    }

    // ------------------------------------------------------------------
    // Edit policy
    // ------------------------------------------------------------------

    @Override
    public EditInputPolicy getEditInputPolicy() {
        // A stable snapshot of the current boundary and mode. The policy is
        // consulted by the core coordinators under the write lock.
        final Line boundary = promptLine;
        final int origin = promptOrigin;
        final InputMode mode = inputMode;
        return new EditInputPolicy() {
            @Override
            public boolean allowsEdit(Position start, Position end) {
                if (boundary == null)
                    return false; // No live input: the transcript is all protected.
                return withinInput(boundary, origin, start) && withinInput(boundary, origin, end);
            }

            @Override
            public boolean allowsAssists() {
                // Raw stdin is runtime input, not code: no completion,
                // pairing, indentation or structural editing. With no live
                // input there is nothing for an assist to apply to.
                return mode == InputMode.CODE && boundary != null;
            }
        };
    }

    /** Whether a position is at or after the editable input start. */
    private static boolean withinInput(Line boundary, int origin, Position pos) {
        if (pos == null)
            return false;
        Line line = pos.getLine();
        if (line == boundary)
            return pos.getOffset() >= origin;
        // The boundary line is the first editable line; anything before it is
        // protected transcript.
        return line.lineNumber() > boundary.lineNumber();
    }

    // ------------------------------------------------------------------
    // Source view
    // ------------------------------------------------------------------

    /** Rebuild the source view from the current editable input lines. */
    public void rebuildSourceView() {
        if (promptLine == null) {
            sourceView = null;
            return;
        }
        List<String> lines = new ArrayList<>();
        String promptText = promptLine.getText();
        lines.add(promptText.substring(Math.min(promptOrigin, promptText.length())));
        for (Line line = promptLine.next(); line != null; line = line.next())
            lines.add(line.getText());
        // The prompt's reader follows the session's declared evaluator, so
        // reader conditionals in CLJS input select their :cljs branch.
        String dialect = sessionDialect == Dialect.CLJS ? "cljs" : "clj";
        sourceView = org.armedbear.j.mode.clojure.ClojureMode
                .buildReplSourceView(lines, promptOrigin, getTextRevision(), dialect, getTabWidth());
    }

    ClojureReplSourceView cachedSourceView() {
        var view = sourceView;
        return view != null && view.revision() == getTextRevision() ? view : null;
    }

    public ClojureReplSourceView sourceView() {
        // Rebuild lazily when the text has changed since the view was built,
        // so typing, paste, undo and redo keep the view in step without a
        // rebuild at every edit site. The revision is bumped by every
        // modified(), so a mismatch means the view is stale.
        ClojureReplSourceView v = sourceView;
        if (v == null || v.revision() != getTextRevision() || (v == null) != (promptLine == null))
            rebuildSourceView();
        return sourceView;
    }

    /** The prompt line, or null when there is no live input. */
    public Line promptLine() {
        return promptLine;
    }

    /** The display column where the first input line's code begins. */
    public int promptOrigin() {
        return promptOrigin;
    }

    /** The style of a committed code or value line, or null for plain output. */
    public TranscriptStyle transcriptStyle(Line line) {
        return transcriptStyles.get(line);
    }

    /**
     * The source line index (0-based) for a physical buffer line, or -1 when
     * the line is transcript (output, or above the live input). The prompt
     * line is source line 0; its following lines are source lines 1..n.
     */
    public int sourceLineIndexOf(Line physical) {
        if (promptLine == null || physical == null)
            return -1;
        if (physical == promptLine)
            return 0;
        int index = 1;
        for (Line line = promptLine.next(); line != null; line = line.next(), index++)
            if (line == physical)
                return index;
        return -1;
    }

    // ------------------------------------------------------------------
    // Input mode
    // ------------------------------------------------------------------

    public InputMode inputMode() {
        return inputMode;
    }

    public void setInputMode(InputMode mode) {
        this.inputMode = mode;
    }

    public boolean isEvaluating() {
        return evaluating;
    }

    /**
     * The REPL is transient (it opens in the panel) but the user types into
     * it, so the {@code q} close shortcut must not kill the session.
     */
    @Override
    public boolean closesOnTransientShortcuts() {
        return false;
    }

    // ------------------------------------------------------------------
    // Generic REPL command hooks (replEnter, replNewline, ...)
    // ------------------------------------------------------------------

    @Override
    protected void enter() {
        ClojureReplCommands.enter(Editor.currentEditor(), this);
    }

    @Override
    protected void previousInput() {
        ClojureReplCommands.previousInput(Editor.currentEditor(), this);
    }

    @Override
    protected void nextInput() {
        ClojureReplCommands.nextInput(Editor.currentEditor(), this);
    }

    @Override
    protected void onReplTab() {
        ClojureReplCommands.tab(Editor.currentEditor(), this);
    }

    @Override
    protected void onReplNewline() {
        ClojureReplCommands.newline(Editor.currentEditor(), this);
    }

    @Override
    protected void onReplEof() {
        ClojureReplCommands.eof(Editor.currentEditor(), this);
    }

    @Override
    protected void onReplInterrupt() {
        ClojureReplCommands.interrupt(Editor.currentEditor(), this);
    }

    /**
     * Handle a coalesced batch of session events on the EDT in order. A
     * drop marker is written first so the user sees output was lost, then
     * each event is handled as if it arrived alone. Control events are never
     * dropped by the queue, so a DONE always reaches its handler.
     */
    public void handleBatch(long droppedChunks, List<NreplSession.Event> batch) {
        if (killed)
            return;
        if (droppedChunks > 0)
            transcriptWrite("[" + droppedChunks + " output chunks dropped]\n");
        for (NreplSession.Event event : batch)
            handleEvent(event);
    }

    /**
     * Handle one session event on the EDT. Output appends as transcript above
     * the live input; {@code need-input} switches the input area to raw stdin;
     * {@code done} clears the evaluating state and shows the next prompt. The
     * event carries the namespace observation for the user session.
     */
    public void handleEvent(NreplSession.Event event) {
        if (killed)
            return;
        switch (event.kind()) {
            case OUT:
            case ERR:
                transcriptWrite(event.text());
                break;
            case VALUE:
                transcriptWrite(event.text(), true);
                break;
            case ERROR:
                transcriptWrite("ERROR: " + event.text() + "\n");
                break;
            case NEED_INPUT:
                // The in-flight eval's need-input opens a raw prompt. A
                // source-eval command (cljEvalDefn on a (read-line) child,
                // cljLoadFile reading stdin) registers its request id: with
                // no tracked REPL eval, that id is adopted so the session's
                // stdin wait can be answered. A late NEED_INPUT from an eval
                // abandoned by relink (its pendingEvalId cleared) must not
                // re-point promptLine at a new input> line: that would freeze
                // the user's half-typed code as transcript without committing
                // it or discarding its undo records, so a later undo edits
                // protected text.
                if (pendingEvalId == null) {
                    if (event.requestId() == null || !event.requestId().equals(sourceEvalId))
                        break;
                    pendingEvalId = event.requestId();
                    evaluating = true;
                    // A live code prompt (the ready prompt, or half-typed
                    // input) must be committed before the raw prompt replaces
                    // it: moving promptLine without committing would freeze
                    // the text as transcript with its undo records intact,
                    // letting a later undo edit protected text.
                    if (hasLiveInput())
                        commitInputAsTranscript();
                }
                else if (!pendingEvalId.equals(event.requestId()))
                    break;
                // Idempotent: a server may repeat need-input for the same
                // waiting eval (a second (read-line) after the first stdin
                // was queued, or a re-sent status). The raw prompt is already
                // open; stacking another would orphan the user's half-entered
                // raw input as uncommitted transcript whose undo records then
                // reach protected text.
                if (inputMode == InputMode.RAW_STDIN && hasLiveInput())
                    break;
                inputMode = InputMode.RAW_STDIN;
                // The runtime awaits raw stdin: make the prompt the live
                // editable input so typed characters are accepted.
                showLiveInput(event.text() == null || event.text().isEmpty()
                        ? "input> " : event.text());
                break;
            case NAMESPACE:
                if (event.persistentNamespace()) {
                    currentNamespace = event.text();
                    // Like a dialect change: an idle prompt already on screen
                    // keeps its protected text, and a transcript note says
                    // where the next input will run. Compared with the label
                    // on screen, not currentNamespace, which completions
                    // refresh from the session ahead of this event.
                    if (hasLiveInput() && !evaluating && !java.util.Objects.equals(event.text(), promptNamespace)) {
                        promptNamespace = event.text();
                        transcriptWrite("(namespace: " + event.text() + ")\n");
                    }
                }
                break;
            case DONE:
                // Completion re-reads the session namespace: a load clears it
                // without an event, and the namespace observation may race it.
                refreshNamespace();
                // Only the in-flight eval's DONE ends the evaluation. A DONE
                // from a stdin or interrupt reply carries a different id and
                // must not finish the eval early. When no eval is tracked, a
                // DONE is stray (an idle interrupt's reply, say) and must be
                // ignored: committing live input on it would freeze half-typed
                // code into the transcript.
                if (pendingEvalId != null && pendingEvalId.equals(event.requestId())) {
                    pendingEvalId = null;
                    if (event.requestId().equals(sourceEvalId))
                        sourceEvalId = null;
                    evaluating = false;
                    // A raw-stdin prompt left open (interrupt or EOF during a
                    // read) must be retired before the code prompt shows, or
                    // it becomes the code prompt.
                    if (hasLiveInput())
                        commitInputAsTranscript();
                    inputMode = InputMode.CODE;
                    showPrompt(currentNamespace);
                }
                break;
            case DISCONNECTED:
                evaluating = false;
                // The abandoned eval's DONE must not match a later tracked
                // id; clear it. A live raw-stdin prompt left open would
                // otherwise linger as a CODE-mode input; retire it to the
                // transcript. No new prompt: there is no session to eval.
                pendingEvalId = null;
                sourceEvalId = null;
                if (hasLiveInput())
                    commitInputAsTranscript();
                inputMode = InputMode.CODE;
                transcriptWrite("(disconnected: " + event.text() + ")\n");
                break;
            case DIALECT:
                // The event's label was read under the session lock but may
                // be delivered after a newer change (a response downgrade
                // racing a declaration on the EDT). Re-read the live session's
                // dialect; the event only signals that it changed. Fall back
                // to the label when no session answers (tests, disconnect).
                ClojureRuntime runtime = ClojureExtension.runtime();
                Dialect observed = runtime == null ? null
                        : runtime.session(projectKey())
                                .map(s -> s.dialect(NreplSession.Role.USER)).orElse(null);
                observeDialect(observed != null ? observed
                        : Dialect.valueOf(event.text().toUpperCase(java.util.Locale.ROOT)));
                break;
            default:
                break;
        }
    }

    /** The user session's persistent namespace; null while the context is unknown. */
    private String currentNamespace;
    /** The user session's classified dialect; null before the session reports one. */
    private volatile Dialect sessionDialect;
    /**
     * The request id of a source-eval command's in-flight request. Its
     * need-input may open the raw prompt when no REPL eval is tracked;
     * {@link ClojureSourceCommands} registers it before the request can be
     * answered, and it is cleared when that request finishes or the session
     * goes away.
     */
    private volatile String sourceEvalId;

    /** A source-eval command's request: its need-input may open the raw prompt. */
    void trackSourceRequest(String requestId) {
        sourceEvalId = requestId;
    }

    /** Drop the tracked source request when it finishes without a DONE event. */
    void clearSourceRequest(String requestId) {
        if (requestId.equals(sourceEvalId))
            sourceEvalId = null;
    }

    /** The namespace the prompt shows; null while no server metadata has resolved one. */
    public String currentNamespace() {
        return currentNamespace;
    }

    /**
     * Re-read the user session's persistent namespace, following the DIALECT
     * handler: the event stream is not the only writer (a load clears the
     * session namespace without an event), so the buffer re-reads on submit
     * and on completion. With no runtime or session answering, the last
     * observed value is kept; a session that knows no namespace leaves the
     * context unknown.
     */
    public void refreshNamespace() {
        ClojureRuntime runtime = ClojureExtension.runtime();
        if (runtime != null)
            runtime.session(projectKey()).ifPresent(this::refreshNamespace);
    }

    /** Take the prompt namespace from {@code session}'s user-session metadata. */
    void refreshNamespace(NreplSession session) {
        currentNamespace = session.namespace(NreplSession.Role.USER).orElse(null);
    }

    /** The classified dialect shown in the prompt; null before the session reports one. */
    public Dialect sessionDialect() {
        return sessionDialect;
    }

    /**
     * Record the user session's classification (handshake, request
     * invalidation, profile, verification or declaration). The next prompt
     * carries it. An idle live prompt already on screen, including one that
     * survived a reconnect, gets a transcript note rather than a rewrite of
     * its protected text.
     */
    public void observeDialect(Dialect dialect) {
        if (killed || dialect == null || dialect == sessionDialect)
            return;
        sessionDialect = dialect;
        if (hasLiveInput() && !evaluating)
            transcriptWrite("(session dialect: " + dialect.label() + ")\n");
    }

    private volatile boolean killed;

    /** The runtime's teardown: drop late events and remove the buffer from the list. */
    public synchronized void retire() {
        killed = true;
        if (Editor.getBufferList().contains(this))
            super.kill();
    }

    /**
     * Bring a killed REPL back. An eval still in flight keeps its state: the
     * session is alive, so its NEED_INPUT or DONE opens the input again, and
     * clearing pendingEvalId here would make the strict gate ignore them and
     * leave the server blocked on stdin. Only an idle REPL without live input
     * gets a fresh prompt.
     */
    @Override
    public synchronized void relink() {
        killed = false;
        super.relink();
        if (!hasLiveInput() && pendingEvalId == null) {
            evaluating = false;
            inputMode = InputMode.CODE;
            // Deferred to the EDT: relink holds the monitor, and showLiveInput
            // takes the write lock.
            javax.swing.SwingUtilities.invokeLater(() -> {
                if (!killed && !hasLiveInput() && pendingEvalId == null)
                    showPrompt(currentNamespace);
            });
        }
    }

    /**
     * A reconnect replaced this REPL's session; the buffer, its transcript and
     * its history stay. An eval in flight on the old session can never finish,
     * so it is abandoned: a raw-stdin prompt it opened is retired to the
     * transcript, and the new session's ready handler shows a code prompt. A
     * half-typed code input stays live.
     */
    public void sessionReplaced() {
        if (killed)
            return;
        pendingEvalId = null;
        sourceEvalId = null;
        evaluating = false;
        if (inputMode == InputMode.RAW_STDIN && hasLiveInput())
            commitInputAsTranscript();
        inputMode = InputMode.CODE;
        // The new session reports its own classification and namespace;
        // never carry the old session's dialect (or declaration) or
        // namespace across a reconnect.
        sessionDialect = null;
        currentNamespace = null;
        transcriptWrite("(reconnected)\n");
    }

    /**
     * Escape in the REPL clears the typed live input back to the prompt; it
     * never closes the session. The inherited {@code escape} would route to
     * {@code escapeInternal}, which closes a transient buffer — wrong for a
     * buffer the user is typing into.
     */
    @Override
    protected void escape() {
        Editor editor = Editor.currentEditor();
        if (editor.getMark() != null) {
            // A marked block: just drop the mark.
            editor.setMark(null);
            editor.setUpdateFlag(org.armedbear.j.Constants.REPAINT);
            return;
        }
        Line prompt = promptLine;
        if (prompt == null)
            return;
        Position inputStart = new Position(prompt, promptOrigin);
        Position dot = editor.getDot();
        if (dot == null || dot.isBefore(inputStart))
            return; // Caret on the transcript: nothing to clear.
        if (currentInputSource().isEmpty())
            return; // Caret at the prompt with nothing typed: nothing to clear.
        Line last = lastLine();
        if (last == null)
            return;
        // Clear the typed live input back to the prompt; the session stays
        // open. deleteRegion is gated on the live-input footprint.
        withWriteLock(() -> {
            editor.setMark(inputStart);
            editor.setDot(last, last.length());
            editor.deleteRegion();
            editor.setMark(null);
            editor.setUpdateFlag(org.armedbear.j.Constants.REPAINT);
        });
    }

    // ------------------------------------------------------------------
    // Prompt and transcript
    // ------------------------------------------------------------------

    /**
     * Show a fresh prompt line for the given namespace and make it the live
     * editable input. Any previous live input has already been committed to
     * the transcript by the caller.
     */
    public void showPrompt(String namespace) {
        // A live prompt already open: don't stack another.
        if (hasLiveInput())
            return;
        // The prompt shows the session's classified dialect so a wrong
        // classification is visible: "user [clj]=> ", "user [unknown]=> ".
        // An unresolved namespace stays explicit: "?? [clj]=> ".
        Dialect dialect = sessionDialect;
        promptNamespace = namespace;
        showLiveInput((namespace == null ? UNKNOWN_NAMESPACE : namespace)
                + (dialect == null ? "" : " [" + dialect.label() + "]") + "=> ");
    }

    /** The prompt's namespace label before server metadata resolves one. */
    public static final String UNKNOWN_NAMESPACE = "??";

    /** The namespace the live prompt names, or the last one a transcript note announced. */
    private String promptNamespace;

    /**
     * Append {@code promptText} as a new line and make it the live editable
     * input, with the code area starting at the prompt's width. Used for the
     * code prompt and for the raw-stdin prompt alike.
     */
    public void showLiveInput(String promptText) {
        withWriteLock(() -> {
            transcriptEnd = null;
            ensureNewLineAtEnd();
            promptOrigin = promptText.length();
            appendTranscript(promptText);
            promptLine = lastLine();
            transcriptEnd = null;
            promptLine.setFlags(org.armedbear.j.Constants.STATE_PROMPT);
            // Give the prompt line a real number now: a queued key handled
            // before the next repaint would otherwise compare against -1 and
            // treat every transcript line as inside the input.
            renumber();
            rebuildSourceView();
            // Put the caret at the end of the prompt, inside the live input.
            // Without this the caret stays wherever the buffer was shown (often
            // offset 0, inside the protected prompt), so the first typed
            // character is refused and Enter finds no input.
            moveCaretToPromptEnd();
        });
    }

    /** Restore unsent stdin after the session rejects its request. */
    void restoreRawInput(String prompt, String text) {
        withWriteLock(() -> {
            showLiveInput(prompt);
            Position end = new Position(promptLine, promptOrigin);
            insertString(end, text);
            if (needsRenumbering())
                renumber();
            rebuildSourceView();
            for (Editor editor : Editor.getEditorList()) {
                if (editor.getBuffer() == this) {
                    editor.setMark(null);
                    editor.setDot(end.getLine(), end.getOffset());
                    scrollCaretIntoView(editor);
                }
            }
        });
    }

    /** Move the caret to the end of the prompt line in every editor showing this buffer. */
    private void moveCaretToPromptEnd() {
        if (promptLine == null)
            return;
        for (Editor ed : Editor.getEditorList()) {
            if (ed.getBuffer() == this) {
                // Drop any selection first: a mark left in the transcript
                // would grow to cover the prompt, and checkEditAllowed then
                // refuses the first keystroke and Enter.
                ed.setMark(null);
                ed.setDot(promptLine, promptLine.length());
                scrollCaretIntoView(ed);
            }
        }
    }

    /**
     * Place the caret at the dot's column and scroll it into view.
     * moveCaretToDotCol syncs the caret column to the dot (reframe and
     * updateDisplay do NOT — they only scroll, leaving the caret at its old
     * column); the explicit reframe then makes the caret line visible, since
     * a prompt shown from a deferred task has no dispatcher pass afterwards
     * and would otherwise sit below the fold after a long eval.
     */
    private static void scrollCaretIntoView(Editor ed) {
        ed.moveCaretToDotCol();
        ed.getDisplay().setReframe(-2);
        ed.setUpdateFlag(org.armedbear.j.Constants.REPAINT);
        ed.updateDisplay();
    }

    /**
     * Restore the view, then snap the caret into the live input when the
     * restored position lands in protected text. A fresh or stale view
     * leaves the caret at offset 0, inside the prompt, where the first
     * keystroke would be refused; the user must land in the editable area.
     */
    @Override
    public void restoreView(Editor editor) {
        super.restoreView(editor);
        if (promptLine == null)
            return;
        Position dot = editor.getDot();
        if (!withinInput(promptLine, promptOrigin, dot)) {
            Line last = lastLine();
            if (last != null) {
                // A saved view may carry a transcript selection; drop it so
                // it cannot grow over the prompt and block the first edit.
                editor.setMark(null);
                editor.setDot(last, last.length());
                editor.moveCaretToDotCol();
            }
        }
    }

    /** End the last line if it is not already terminated, so the next append starts fresh. */
    private void ensureNewLineAtEnd() {
        Line last = lastLine();
        if (last != null && last.length() > 0)
            insertString(new Position(last, last.length()), "\n");
    }

    /**
     * Insert asynchronous transcript output above the live input without an
     * undo record, rebasing the pending undo records that describe the input
     * so their saved line numbers and saved whole-buffer line counts stay
     * correct. The live prompt, typed code, caret and selection move down
     * unchanged and stay editable.
     *
     * <p>When there is no live input (during evaluation, or before the first
     * prompt), the output appends at the end. Either way the line cap is
     * enforced on every write, so the buffer and the cost of finding its end
     * stay bounded however much an evaluation prints.
     */
    public void transcriptWrite(String text) {
        transcriptWrite(text, false);
    }

    private void transcriptWrite(String text, boolean code) {
        if (text == null || text.isEmpty() || killed)
            return;
        withWriteLock(() -> {
            boolean live = promptLine != null;
            if (!live && !code) {
                appendTranscript(text);
                if (needsRenumbering())
                    renumber();
                trimTranscriptToCap();
                scrollToEnd();
                return;
            }
            List<String> lines = splitTranscriptLines(text);
            if (lines.isEmpty())
                return;
            // The prompt line's number before the splice: the saved undo
            // records describe the input at this index, so the rebase must
            // compare against it, not the post-splice number. Renumber
            // first so the number is current, not a stale -1 from a line
            // created earlier in this event.
            if (live && needsRenumbering())
                renumber();
            int boundary = live ? promptLine.lineNumber() : 0;
            // Insert before the live prompt or the empty transcript tail;
            // neither the anchor's text nor its identity changes.
            Line anchor = live ? promptLine : transcriptTail();
            Line first = spliceLinesBefore(anchor, lines);
            if (code)
                styleTranscriptLines(first, anchor, 0);
            if (needsRenumbering())
                renumber();
            // The splice moved the prompt (and the input) down by the number
            // of lines added; the records still name the pre-splice index,
            // so shift those at or below `boundary`.
            if (live)
                rebaseUndoOrDiscard(boundary, lines.size());
            trimTranscriptToCap();
            // The input text did not change, so the source view is rebuilt
            // only to refresh its revision stamp.
            if (live)
                rebuildSourceView();
            scrollToEnd();
        });
    }

    /** A returned value starts on its own line, even after a partial stdout write. */
    private Line transcriptTail() {
        if (getFirstLine() == null)
            appendLine("");
        if (transcriptEnd == null)
            transcriptEnd = getEnd();
        if (transcriptEnd.getOffset() != 0)
            insertLineSeparator(transcriptEnd);
        return transcriptEnd.getLine();
    }

    private void styleTranscriptLines(Line first, Line after, int offset) {
        int state = 0;
        for (Line line = first; line != after; line = line.next()) {
            transcriptStyles.put(line, offset == 0 && state == 0 ? CODE_START : new TranscriptStyle(offset, state));
            if (line.next() != after) {
                String text = line.getText();
                state = ClojureReplFormatter.nextLineState(offset == 0 ? text : text.substring(offset), state);
            }
            offset = 0;
        }
    }

    /**
     * Scroll every editor showing this buffer to the bottom so the newest
     * transcript output and the prompt below it are visible, without moving
     * the caret. The caret-driven reframe would not bring the new output
     * into view while the caret sits in the transcript during an eval, so
     * the top line is set directly to the window that ends on the last line.
     */
    private void scrollToEnd() {
        Line last = transcriptEnd != null ? transcriptEnd.getLine() : lastLine();
        if (last == null)
            return;
        for (Editor ed : Editor.getEditorList()) {
            if (ed.getBuffer() != this)
                continue;
            Display display = ed.getDisplay();
            if (display.getHeight() == 0)
                continue; // Not realized yet.
            Line top = display.topFor(last);
            if (top != display.getTopLine())
                display.setTopLine(top);
            // An unfocused view needs the new text painted even if it already fits.
            ed.repaintDisplay();
            ed.updateScrollBars();
        }
    }

    /**
     * Shift the pending undo records (and vim's remembered caret places) that
     * describe the live input; a record that cannot be shifted would later
     * undo onto the wrong line, so the pending history is dropped instead.
     */
    private void rebaseUndoOrDiscard(int fromLine, int delta) {
        if (rebaseUndo(fromLine, delta) > 0)
            getUndoManager().discardAllEdits();
    }

    /**
     * Trim the oldest transcript lines from the top so the buffer never grows
     * without bound. The live input is never touched: at least one transcript
     * line always stays above the prompt, because the trim keeps the first
     * line and gives it the text of the last line removed, so ending the trim
     * on the prompt would unlink it. If the live input alone exceeds the cap,
     * only that one transcript line remains. Pending undo records that
     * describe the live input are shifted up by the number of lines removed.
     * Caller holds the write lock.
     */
    private void trimTranscriptToCap() {
        int excess = getLineCount() - lineCap;
        if (excess <= 0)
            return;
        if (promptLine != null) {
            // Only transcript above the prompt may go; the live input stays.
            int promptBefore = promptLine.lineNumber();
            int trim = Math.min(excess, promptBefore - 1);
            if (trim <= 0)
                return;
            Line endLine = getFirstLine();
            for (int i = 0; i < trim && endLine.next() != null; ++i)
                endLine = endLine.next();
            deleteTopLines(endLine);
            renumber();
            rebaseUndoOrDiscard(promptBefore, -trim);
        } else {
            // No live input: the whole buffer is transcript, trim freely.
            Line endLine = getFirstLine();
            for (int i = 0; i < excess && endLine.next() != null; ++i)
                endLine = endLine.next();
            deleteTopLines(endLine);
            renumber();
        }
    }

    /**
     * Delete the lines after the first line through {@code endLine}, keeping
     * the first line (which takes {@code endLine}'s text).
     *
     * <p>{@link Region#deleteLines} adjusts every editor's caret except the
     * current one, so the current editor's dot and mark are adjusted here
     * first. A caret left on a removed line would dangle on an unlinked
     * {@link Line}: the caret freezes (down/up stop moving it), its line
     * number goes stale, and the next edit writes into a detached line.
     * Caller holds the write lock and the line numbers are current.
     */
    private void deleteTopLines(Line endLine) {
        Region region = new Region(this, new Position(getFirstLine(), 0), new Position(endLine, 0));
        Editor current = Editor.currentEditor();
        if (current != null && current.getBuffer() == this) {
            if (region.adjustMarker(current.getDot()))
                current.moveCaretToDotCol();
            if (region.adjustMarker(current.getMark()))
                current.setMark(null);
        }
        if (!transcriptStyles.isEmpty()) {
            // deleteLines keeps the physical first line but gives it endLine's text.
            TranscriptStyle kept = transcriptStyles.remove(endLine);
            for (Line line = getFirstLine(); line != endLine; line = line.next())
                transcriptStyles.remove(line);
            if (kept != null)
                transcriptStyles.put(getFirstLine(), kept);
        }
        region.deleteLines();
    }

    /**
     * Split transcript text into lines. A trailing newline terminates the
     * last line and adds no empty line; a trailing segment without one is
     * still a line of output.
     */
    private static List<String> splitTranscriptLines(String text) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n') {
                lines.add(text.substring(start, i));
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n')
                    i++;
                start = i + 1;
            }
            i++;
        }
        if (start < text.length())
            lines.add(text.substring(start));
        return lines;
    }

    /** Insert whole new lines immediately before {@code anchor}, leaving it untouched. */
    private Line spliceLinesBefore(Line anchor, List<String> lines) {
        Line prev = anchor.previous();
        Line first = null;
        Line last = null;
        for (String s : lines) {
            Line l = new org.armedbear.j.TextLine(s);
            l.setNew(true);
            if (first == null)
                first = l;
            if (last != null) {
                last.setNext(l);
                l.setPrevious(last);
            }
            last = l;
        }
        first.setPrevious(prev);
        if (prev != null)
            prev.setNext(first);
        else
            setFirstLine(first);
        last.setNext(anchor);
        anchor.setPrevious(last);
        needsRenumbering(true);
        modified();
        return first;
    }

    /** Append text at the end of the buffer as transcript (no live input). */
    private void appendTranscript(String text) {
        if (transcriptEnd == null)
            transcriptEnd = getEnd();
        if (transcriptEnd == null) {
            setText(text);
            transcriptEnd = getEnd();
            return;
        }
        insertString(transcriptEnd, text);
    }

    // ------------------------------------------------------------------
    // Submit
    // ------------------------------------------------------------------

    /**
     * Commit the current live input to the transcript as entered code and
     * return the prompt-free source, or null when there is no live input.
     * The caller sends the source to the session and then shows the next
     * prompt when the evaluation completes.
     */
    public String commitInputAsTranscript() {
        if (promptLine == null)
            return null;
        final List<String> lines = new ArrayList<>();
        withWriteLock(() -> {
            String promptText = promptLine.getText();
            lines.add(promptText.substring(Math.min(promptOrigin, promptText.length())));
            for (Line line = promptLine.next(); line != null; line = line.next())
                lines.add(line.getText());
            // Mark the entered lines as input transcript.
            promptLine.setFlags(org.armedbear.j.Constants.STATE_INPUT);
            for (Line line = promptLine.next(); line != null; line = line.next())
                line.setFlags(org.armedbear.j.Constants.STATE_INPUT);
            if (inputMode == InputMode.CODE) {
                // An empty trailing line remains the append target, not a code line.
                Line last = lastLine();
                styleTranscriptLines(promptLine, last.length() == 0 ? last : null,
                        Math.min(promptOrigin, promptText.length()));
            }
            // Terminate the last input line so output appended while there is
            // no live input starts on its own line, not glued to the input.
            ensureNewLineAtEnd();
            // The submitted input is now permanent transcript: its undo
            // records must not survive, or an undo during evaluation (when
            // there is no live input) would edit committed text.
            if (getUndoManager() != null)
                getUndoManager().discardAllEdits();
            // The live input is now transcript; there is no editable area
            // until the next prompt.
            promptLine = null;
            transcriptEnd = null;
            sourceView = null;
        });
        return String.join("\n", lines);
    }

    public void setEvaluating(boolean evaluating) {
        this.evaluating = evaluating;
    }

    /**
     * Undo, then re-anchor the prompt line. Core undo paths replace a line
     * with a copy rather than editing it in place, so after an undo that
     * touched the prompt line, the {@code promptLine} field would point at a
     * detached line. The transcript above the prompt is immutable (its undo
     * records were discarded on commit), so the prompt line keeps its number
     * across an undo of the live input; re-anchor by that number.
     */
    @Override
    public void undo() {
        if (promptLine == null) {
            super.undo();
            return;
        }
        withWriteLock(() -> {
            if (needsRenumbering())
                renumber();
            int n = promptLine.lineNumber();
            super.undo();
            reanchorPrompt(n);
        });
    }

    /** Redo, then re-anchor the prompt line, as {@link #undo} does. */
    @Override
    public void redo() {
        if (promptLine == null) {
            super.redo();
            return;
        }
        withWriteLock(() -> {
            if (needsRenumbering())
                renumber();
            int n = promptLine.lineNumber();
            super.redo();
            reanchorPrompt(n);
        });
    }

    /** Point the prompt at the line now occupying {@code lineNumber}, if any. */
    private void reanchorPrompt(int lineNumber) {
        Line l = getLine(lineNumber);
        if (l != null) {
            promptLine = l;
            promptLine.setFlags(org.armedbear.j.Constants.STATE_PROMPT);
        }
        rebuildSourceView();
    }

    /**
     * Record the in-flight eval's request id so DONE can match it. Recording
     * a submission re-reads the session namespace.
     */
    public void setPendingEvalId(String requestId) {
        this.pendingEvalId = requestId;
        if (requestId != null)
            refreshNamespace();
    }

    /** The in-flight eval's request id, or null. */
    public String pendingEvalId() {
        return pendingEvalId;
    }

    /** The current live input source, or null. */
    public String currentInputSource() {
        if (promptLine == null)
            return null;
        List<String> lines = new ArrayList<>();
        String promptText = promptLine.getText();
        lines.add(promptText.substring(Math.min(promptOrigin, promptText.length())));
        for (Line line = promptLine.next(); line != null; line = line.next())
            lines.add(line.getText());
        return String.join("\n", lines);
    }

    /** Whether the caret is at the end of the editable input. */
    public boolean caretAtEndOfInput(Editor editor) {
        if (promptLine == null)
            return false;
        Position dot = editor.getDot();
        Line last = lastLine();
        return dot.getLine() == last && dot.getOffset() == last.length();
    }

    /** Whether there is a live editable input. */
    public boolean hasLiveInput() {
        return promptLine != null;
    }

    @Override
    public void dispose() {
        // The text lines survive a kill, so the prompt reference stays valid
        // for a later relink. Dropping it here would leave a re-shown REPL
        // with no live input and no way to get one back.
        sourceView = null;
        super.dispose();
    }
}
