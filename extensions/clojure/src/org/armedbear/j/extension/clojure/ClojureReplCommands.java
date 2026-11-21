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
import org.armedbear.j.Editor;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.mode.clojure.ClojureReplSourceView;

/**
 * The interactive REPL commands: Enter, Ctrl-J, Tab, EOF, history recall,
 * interrupt and show. Each captures the REPL buffer before any asynchronous
 * work, so an editor switch cannot redirect the request.
 */
public final class ClojureReplCommands {
    private ClojureReplCommands() {}

    /**
     * Enter in the REPL. In raw stdin, send the entered line plus a newline
     * to the runtime. In code input, submit only with no selection, the caret
     * at the end of the editable input, and complete reader forms; otherwise
     * insert a newline locally.
     */
    public static void enter() {
        Editor editor = Editor.currentEditor();
        ClojureReplBuffer repl = replFor(editor);
        if (repl == null) {
            editor.status("Not in a Clojure REPL");
            return;
        }
        if (repl.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN) {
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

    /** Ctrl-J: always a local newline, never a submit. */
    public static void newline() {
        Editor editor = Editor.currentEditor();
        ClojureReplBuffer repl = replFor(editor);
        if (repl == null) {
            editor.status("Not in a Clojure REPL");
            return;
        }
        newline(editor, repl);
    }

    /**
     * Tab in the REPL. In raw stdin, insert a literal tab. In code input,
     * reindent a continuation line and leave the first line alone.
     */
    public static void tab() {
        Editor editor = Editor.currentEditor();
        ClojureReplBuffer repl = replFor(editor);
        if (repl == null) {
            editor.status("Not in a Clojure REPL");
            return;
        }
        if (repl.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN) {
            editor.insertString("\t");
            return;
        }
        int sourceLine = repl.sourceLineIndexOf(editor.getDotLine());
        if (sourceLine <= 0) {
            // The first line's leading text is the protected prompt; insert a
            // literal tab rather than reindenting it.
            editor.insertString("\t");
            return;
        }
        ClojureReplSourceView view = repl.sourceView();
        if (view == null)
            return;
        int target = view.correctIndentColumn(sourceLine);
        Line line = editor.getDotLine();
        int current = line.getIndentation();
        if (target != current) {
            editor.getBuffer().withWriteLock(() -> {
                editor.addUndo(org.armedbear.j.SimpleEdit.LINE_EDIT);
                editor.getBuffer().setIndentation(line, target);
                editor.getBuffer().modified();
            });
        }
        editor.moveCaretToDotCol();
    }

    /** Ctrl-D in raw stdin: send the runtime's EOF indication. */
    public static void eof() {
        Editor editor = Editor.currentEditor();
        ClojureReplBuffer repl = replFor(editor);
        if (repl == null) {
            editor.status("Not in a Clojure REPL");
            return;
        }
        if (repl.inputMode() != ClojureReplBuffer.InputMode.RAW_STDIN) {
            editor.status("Not waiting for input");
            return;
        }
        Optional<NreplSession> session = sessionFor(repl);
        if (session.isEmpty()) {
            editor.status("Not connected");
            return;
        }
        session.get().stdin(NreplSession.Role.USER, "");
        // Retire the raw-stdin input; the mode returns to CODE only when the
        // eval's DONE arrives, so no second eval can start meanwhile.
        repl.commitInputAsTranscript();
        editor.status("EOF sent");
    }

    /** Ctrl-C Ctrl-C: interrupt the running evaluation. */
    public static void interrupt() {
        Editor editor = Editor.currentEditor();
        ClojureReplBuffer repl = replFor(editor);
        if (repl == null) {
            editor.status("Not in a Clojure REPL");
            return;
        }
        Optional<NreplSession> session = sessionFor(repl);
        if (session.isEmpty()) {
            editor.status("Not connected");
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
        Optional<String> key = projectKeyFor(editor);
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
    public static void previousInput() {
        Editor editor = Editor.currentEditor();
        ClojureReplBuffer repl = replFor(editor);
        if (repl == null) {
            editor.status("Not in a Clojure REPL");
            return;
        }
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
    public static void nextInput() {
        Editor editor = Editor.currentEditor();
        ClojureReplBuffer repl = replFor(editor);
        if (repl == null) {
            editor.status("Not in a Clojure REPL");
            return;
        }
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
        if (!repl.hasLiveInput())
            return;
        Line last = repl.lastLine();
        Position start = new Position(repl.promptLine(), repl.promptOrigin());
        Position end = new Position(last, last.length());
        editor.deleteRegion(start, end);
        if (text != null && !text.isEmpty())
            editor.insertString(text);
        repl.rebuildSourceView();
        editor.moveCaretToDotCol();
    }

    private static void submit(Editor editor, ClojureReplBuffer repl) {
        // An empty input is not a submission: keep the prompt, do nothing.
        String pending = repl.currentInputSource();
        if (pending == null || pending.isEmpty())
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
        NreplSession.Evaluation evaluation = new NreplSession.Evaluation(source,
                repl.currentNamespace(), null, 1, 0);
        NreplSession.Request request = session.get().eval(NreplSession.Role.USER, evaluation);
        repl.setPendingEvalId(request.id());
        // A rejected request (closed session, missing capability) fails its
        // future and never emits a DONE; recover the prompt on the EDT so the
        // REPL is not left stuck in "evaluating".
        request.result().whenComplete((reply, failure) -> {
            if (failure != null || (reply != null && reply.error()))
                javax.swing.SwingUtilities.invokeLater(() -> {
                    if (repl.isEvaluating() && request.id().equals(repl.pendingEvalId())) {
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
            repl.transcriptWrite("(not connected)\n");
            repl.showPrompt(repl.currentNamespace());
            return;
        }
        repl.commitInputAsTranscript();
        session.get().stdin(NreplSession.Role.USER, text + "\n");
    }

    private static void newline(Editor editor, ClojureReplBuffer repl) {
        // Route through the gated, undo-recorded newline so a stray Enter in
        // the transcript or before the prompt origin is refused rather than
        // splitting protected text.
        org.armedbear.j.EditCommands.newline(editor);
        repl.rebuildSourceView();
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

    private static Optional<String> projectKeyFor(Editor editor) {
        Buffer buffer = editor.getBuffer();
        if (buffer instanceof ClojureReplBuffer repl)
            return Optional.of(repl.projectKey());
        if (buffer instanceof ClojureConsole console && console.projectKey() != null)
            return Optional.of(console.projectKey());
        return ClojureCommands.projectKeyFor(editor);
    }
}
