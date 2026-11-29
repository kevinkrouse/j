/*
 * ClojureReplCommands.java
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

import java.util.Optional;
import org.armedbear.j.Buffer;
import org.armedbear.j.Display;
import org.armedbear.j.Editor;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.SimpleEdit;
import org.armedbear.j.mode.clojure.ClojureReplSourceView;

/**
 * The interactive REPL behavior: Enter, Ctrl-J, Tab, EOF, history recall,
 * interrupt and show. {@link ClojureReplBuffer} reaches the editing behavior
 * through the generic {@code repl*} command hooks; only {@code cljShowRepl}
 * and {@code cljInterrupt} are Clojure commands. Each captures the REPL
 * buffer before any asynchronous work, so an editor switch cannot redirect
 * the request.
 */
public final class ClojureReplCommands {
    private ClojureReplCommands() {}

    /**
     * Enter in the REPL. In raw stdin, send the entered line plus a newline
     * to the runtime. In code input, submit only with no selection, the caret
     * at the end of the editable input, and complete reader forms; otherwise
     * insert a newline locally.
     */
    static void enter(Editor editor, ClojureReplBuffer repl) {
        if (repl.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN) {
            if (!repl.hasLiveInput() || !inputEditAllowed(editor, repl))
                return;
            sendRawInput(editor, repl);
            return;
        }
        if (editor.getMark() != null || !repl.caretAtEndOfInput(editor)) {
            newline(editor, repl);
            return;
        }
        ClojureReplSourceView view = repl.sourceView();
        if (view == null || !view.isInputComplete()) {
            newline(editor, repl);
            return;
        }
        submit(editor, repl);
    }

    /**
     * Tab in the REPL. In raw stdin, insert a literal tab. In code input,
     * reindent a continuation line and leave the first line alone.
     */
    static void tab(Editor editor, ClojureReplBuffer repl) {
        if (repl.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN) {
            editor.insertString("\t");
            return;
        }
        int sourceLine = repl.sourceLineIndexOf(editor.getDotLine());
        if (sourceLine <= 0)
            return;
        ClojureReplSourceView view = repl.sourceView();
        if (view == null)
            return;
        if (view.contextAtSource(view.sourceOffset(sourceLine, 0)) != org.armedbear.j.LexicalContext.NEUTRAL)
            return;
        int target = view.correctIndentColumn(sourceLine);
        Line line = editor.getDotLine();
        Display display = editor.getDisplay();
        int shift = display.getShift();
        if (line.isBlank()) {
            // The common case: Enter on an incomplete form leaves an empty
            // continuation line. setIndentation would blank it and insert
            // nothing, so place the caret at the target column and fill to
            // it, as IndentCommands.applyLineIndentation does.
            repl.withWriteLock(() -> {
                editor.addUndo(SimpleEdit.LINE_EDIT);
                if (line.length() > 0) {
                    line.setText("");
                    repl.modified();
                }
                editor.getDot().setOffset(0);
                display.setCaretCol(target - shift);
            });
            if (repl.getBooleanProperty(Property.RESTRICT_CARET))
                editor.fillToCaret();
            Editor.updateInAllEditors(line);
            repl.rebuildSourceView();
            return;
        }
        // Display columns, not the character offset Line.getIndentation
        // returns, so tab-indented lines compare correctly.
        int oldIndent = repl.getIndentation(line);
        if (target == oldIndent) {
            // Already correct; pull the caret out of the indentation area.
            if (display.getCaretCol() + shift < target) {
                editor.addUndo(SimpleEdit.MOVE);
                display.setCaretCol(target - shift);
                editor.moveDotToCaretCol();
            }
            return;
        }
        // Keep the caret's distance from the first non-blank character, so a
        // reindent that shrinks the line cannot leave the dot past its end
        // and blow up the next insertChars.
        int existing = display.getCaretCol() + shift - oldIndent;
        int goal = existing < 0 ? target : existing + target;
        repl.withWriteLock(() -> {
            int i = 0;
            while (i < line.length() && Character.isWhitespace(line.charAt(i)))
                ++i;
            StringBuilder sb = repl.getCorrectIndentationString(target);
            sb.append(line.substring(i));
            editor.addUndo(SimpleEdit.LINE_EDIT);
            line.setText(sb.toString());
            repl.modified();
        });
        Editor.updateInAllEditors(line);
        display.setCaretCol(goal - shift);
        editor.moveDotToCaretCol();
        repl.rebuildSourceView();
    }

    /** Ctrl-D in raw stdin: send the runtime's EOF indication. */
    static void eof(Editor editor, ClojureReplBuffer repl) {
        if (repl.inputMode() != ClojureReplBuffer.InputMode.RAW_STDIN) {
            editor.status("Not waiting for input");
            return;
        }
        if (!repl.hasLiveInput() || !inputEditAllowed(editor, repl))
            return;
        if (!repl.currentInputSource().isEmpty()) {
            editor.status("Clear input before sending EOF");
            return;
        }
        Optional<NreplSession> session = sessionFor(repl);
        if (session.isEmpty()) {
            editor.status("Not connected");
            return;
        }
        sendStdin(repl, session.get(), "", true);
        editor.status("Sending EOF");
    }

    /**
     * The {@code cljInterrupt} command: interrupt the project's running user
     * evaluation, from its REPL or from any of its source buffers, so a
     * source eval can be stopped without switching to the REPL. If the
     * invoking buffer is waiting for setup, target the tooling request or
     * tracked file load blocking it, not an unrelated user evaluation.
     */
    public static void interrupt() {
        Editor editor = Editor.currentEditor();
        ClojureReplBuffer repl = replFor(editor);
        if (repl == null) {
            ClojureRuntime runtime = ClojureExtension.runtime();
            repl = runtime == null ? null
                    : ClojureCommands.projectKeyFor(editor).flatMap(runtime::replConsole).orElse(null);
        }
        if (repl == null) {
            editor.status("No Clojure REPL for this buffer");
            return;
        }
        interrupt(editor, repl);
    }

    /** Prefer a blocking setup for its waiting source buffer, or when no user eval is running. */
    static void interrupt(Editor editor, ClojureReplBuffer repl) {
        Optional<NreplSession> session = sessionFor(repl);
        if (session.isEmpty()) {
            editor.status("Not connected");
            return;
        }
        ClojureRuntime runtime = ClojureExtension.runtime();
        Optional<NamespaceSetup> setup = runtime == null ? Optional.empty()
                : runtime.namespaceSetup(repl.projectKey(), session.get());
        if (setup.isPresent()) {
            NamespaceSetup.SourceBlocker blocking = setup.get().cancelBlockingSetup(editor.getBuffer());
            if (blocking != null) {
                if (blocking.loadId() != null) {
                    session.get().interrupt(NreplSession.Role.USER, blocking.loadId());
                    editor.status("Interrupt sent");
                    return;
                }
                if (ClojureSourceCommands.reportCancellation(editor, repl.projectKey(), session.get(), blocking.setup()))
                    return;
                editor.status("Source command is queued; no blocking namespace setup to interrupt");
                return;
            }
            if (!session.get().busy(NreplSession.Role.USER)
                    && ClojureSourceCommands.reportCancellation(editor, repl.projectKey(), session.get(), setup.get().cancel()))
                return;
        }
        session.get().interrupt(NreplSession.Role.USER, null);
        editor.status("Interrupt sent");
    }

    /** Show this project's interactive REPL buffer. */
    public static void showRepl() {
        Editor editor = Editor.currentEditor();
        ClojureRuntime runtime = ClojureExtension.runtime();
        if (runtime == null) {
            editor.status("Clojure extension is not initialized");
            return;
        }
        Optional<String> key = ClojureCommands.projectKeyFor(editor);
        if (key.isEmpty()) {
            editor.status("No Clojure project for this buffer");
            return;
        }
        Optional<ClojureReplBuffer> repl = runtime.replConsole(key.get());
        if (repl.isEmpty()) {
            editor.status("No REPL: " + key.get());
            return;
        }
        ClojureReplBuffer buffer = repl.get();
        if (!Editor.getBufferList().contains(buffer))
            buffer.relink();
        editor.show(buffer);
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /** Ctrl-P: recall the previous submitted input. */
    static void previousInput(Editor editor, ClojureReplBuffer repl) {
        if (repl.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN) {
            editor.status("Raw input: no history recall");
            return;
        }
        if (!repl.hasLiveInput()) {
            editor.status("No live input to recall into");
            return;
        }
        String recalled = repl.recallPrevious();
        if (recalled == null) {
            editor.status("No earlier input");
            return;
        }
        replaceLiveInput(editor, repl, recalled);
    }

    /** Ctrl-N: recall the next submitted input, or the stashed live input. */
    static void nextInput(Editor editor, ClojureReplBuffer repl) {
        if (repl.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN) {
            editor.status("Raw input: no history recall");
            return;
        }
        if (!repl.hasLiveInput()) {
            editor.status("No live input to recall into");
            return;
        }
        String recalled = repl.recallNext();
        if (recalled == null) {
            editor.status("No later input");
            return;
        }
        replaceLiveInput(editor, repl, recalled);
    }

    /** Replace the live input's text with {@code text}, keeping the prompt. */
    private static void replaceLiveInput(Editor editor, ClojureReplBuffer repl, String text) {
        repl.withWriteLock(() -> {
            if (!repl.hasLiveInput())
                return;
            Line last = repl.lastLine();
            Position start = new Position(repl.promptLine(), repl.promptOrigin());
            Position end = new Position(last, last.length());
            if (!editor.checkEditAllowed(start, end))
                return;
            editor.setMark(null);
            javax.swing.undo.CompoundEdit edit = editor.beginCompoundEdit();
            try {
                editor.deleteRegion(start, end);
                if (text != null && !text.isEmpty())
                    editor.insertString(text);
            }
            finally {
                editor.endCompoundEdit(edit);
            }
            repl.rebuildSourceView();
            editor.moveCaretToDotCol();
        });
    }

    private static void submit(Editor editor, ClojureReplBuffer repl) {
        // An empty or whitespace-only input is not a submission: the reader
        // counts blank lines as complete, so without the blank check a
        // whitespace-only input would be frozen into the transcript, sent
        // as an eval and added to history.
        String pending = repl.currentInputSource();
        if (pending == null || pending.isBlank())
            return;
        String source = repl.commitInputAsTranscript();
        if (source == null || source.isEmpty())
            return;
        repl.addHistory(source);
        Optional<NreplSession> session = sessionFor(repl);
        if (session.isEmpty()) {
            repl.transcriptWrite("(not connected)\n");
            repl.showPrompt(repl.currentNamespace());
            return;
        }
        repl.setEvaluating(true);
        repl.setInputMode(ClojureReplBuffer.InputMode.CODE);
        // Send no explicit namespace: the session's own *ns* applies, so
        // (in-ns 'foo) and (ns ...) stick. An explicit ns marks the
        // observed namespace non-persistent, which would make the buffer
        // ignore the server's reply and keep sending the old ns.
        NreplSession.Evaluation evaluation = new NreplSession.Evaluation(source,
                null, null, 1, 0);
        NreplSession.Request request = session.get().eval(NreplSession.Role.USER, evaluation);
        repl.setPendingEvalId(request.id());
        // A rejected request (closed session, missing capability) fails its
        // future and never emits a DONE; recover the prompt on the EDT so the
        // REPL is not left stuck in "evaluating".
        request.result().whenComplete((reply, failure) -> {
            if (failure != null || (reply != null && reply.error()))
                javax.swing.SwingUtilities.invokeLater(() -> {
                    if (sessionFor(repl).equals(session) && repl.isEvaluating() && request.id().equals(repl.pendingEvalId())) {
                        repl.transcriptWrite("(eval failed: "
                                + (failure != null ? failure.getMessage() : "error") + ")\n");
                        repl.setPendingEvalId(null);
                        repl.setEvaluating(false);
                        repl.showPrompt(repl.currentNamespace());
                    }
                });
        });
    }

    private static void sendRawInput(Editor editor, ClojureReplBuffer repl) {
        String text = repl.currentInputSource();
        if (text == null)
            return;
        Optional<NreplSession> session = sessionFor(repl);
        if (session.isEmpty()) {
            editor.status("Not connected");
            return;
        }
        sendStdin(repl, session.get(), text, false);
    }

    private static void sendStdin(ClojureReplBuffer repl, NreplSession session, String text, boolean eof) {
        String evalId = repl.pendingEvalId();
        String prompt = repl.promptLine().getText().substring(0, repl.promptOrigin());
        repl.commitInputAsTranscript();
        NreplSession.Request request = session.stdin(NreplSession.Role.USER, eof ? "" : text + "\n");
        request.result().whenComplete((reply, failure) -> {
            if (failure == null && (reply == null || !reply.error()))
                return;
            javax.swing.SwingUtilities.invokeLater(() -> {
                if (evalId == null || !evalId.equals(repl.pendingEvalId())
                        || repl.inputMode() != ClojureReplBuffer.InputMode.RAW_STDIN
                        || repl.hasLiveInput() || !session.inputWaiting(NreplSession.Role.USER)
                        || sessionFor(repl).orElse(null) != session)
                    return;
                repl.transcriptWrite("(stdin not sent; retry)\n");
                repl.restoreRawInput(prompt, text);
            });
        });
    }

    private static boolean inputEditAllowed(Editor editor, ClojureReplBuffer repl) {
        try {
            repl.lockWrite();
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            return editor.checkEditAllowed();
        }
        finally {
            repl.unlockWrite();
        }
    }

    /** Ctrl-J: always a local newline, never a submit. */
    static void newline(Editor editor, ClojureReplBuffer repl) {
        repl.withWriteLock(() -> {
            if (!editor.checkEditAllowed())
                return;
            Line previous = editor.getDotLine();
            javax.swing.undo.CompoundEdit edit = editor.beginCompoundEdit();
            try {
                org.armedbear.j.EditCommands.newline(editor);
                repl.rebuildSourceView();
                if (repl.inputMode() == ClojureReplBuffer.InputMode.CODE
                        && editor.getDotLine() != previous)
                    tab(editor, repl);
            }
            finally {
                editor.endCompoundEdit(edit);
            }
        });
    }

    private static ClojureReplBuffer replFor(Editor editor) {
        Buffer buffer = editor.getBuffer();
        return buffer instanceof ClojureReplBuffer repl ? repl : null;
    }

    private static Optional<NreplSession> sessionFor(ClojureReplBuffer repl) {
        ClojureRuntime runtime = ClojureExtension.runtime();
        if (runtime == null)
            return Optional.empty();
        return runtime.session(repl.projectKey());
    }
}
