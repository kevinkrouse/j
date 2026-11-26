/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.armedbear.j.Editor;
import org.armedbear.j.InputDialog;

/**
 * The source-evaluation commands ({@code cljEvalRegion}, {@code cljEvalDefn},
 * {@code cljEvalLastExpression}, {@code cljLoadFile}) and the runtime
 * classification commands ({@code cljSetRuntimeProfile},
 * {@code cljVerifySession}, {@code cljSetSessionDialect}).
 *
 * <p>Each source command captures, synchronously on invocation, the exact
 * source snapshot, local file path and name, 1-based line and 0-based editor
 * column, the project key and that project's session. A ready session gets
 * the request at once, with its current namespace; a session still
 * connecting gets it when its handshake completes. Either way an editor
 * switch afterwards cannot redirect the request. The session's
 * {@code Evaluation} converts the editor column to nREPL's 1-based column
 * exactly once.
 *
 * <p>The dialect gate is atomic at dispatch: the requests go through
 * {@link NreplSession#evalSource} and {@link NreplSession#loadFileSource},
 * which, under the session lock and before writing anything, refuse a
 * {@code .cljs} file (no CLJS session selection exists before Phase 6) and a
 * session whose dialect is not CLJ. A refusal never reaches the server; its
 * message, naming {@code cljVerifySession} and {@code cljSetSessionDialect},
 * becomes the status. Output and values route to the project's REPL through
 * the session's user-role events; the status bar shows the quick result.
 */
public final class ClojureSourceCommands {
    private ClojureSourceCommands() {}

    /** A project's live session, captured with its key at invocation. */
    private record Target(String key, NreplSession session) {}

    /** {@code cljEvalRegion}: send the selected source exactly; no selection is an error. */
    public static void evalRegion() {
        evalSource(ClojureSourceCapture.Kind.REGION);
    }

    /**
     * {@code cljEvalDefn}: send the complete outermost top-level form
     * containing the caret, or the {@code comment} child it selects, exactly.
     */
    public static void evalDefn() {
        evalSource(ClojureSourceCapture.Kind.DEFN);
    }

    /** {@code cljEvalLastExpression}: send the complete reader form immediately before the caret. */
    public static void evalLastExpression() {
        evalSource(ClojureSourceCapture.Kind.LAST_EXPRESSION);
    }

    /**
     * {@code cljLoadFile}: send the entire current buffer, exactly, through the
     * advertised {@code load-file} operation with its path and name. There is
     * no eval fallback; a server without the operation is reported.
     */
    public static void loadFile() {
        Editor editor = Editor.currentEditor();
        Optional<ClojureSourceCapture.Captured> captured = capture(editor, ClojureSourceCapture.Kind.FILE);
        if (captured.isEmpty())
            return;
        Optional<Target> target = sourceTarget(editor);
        if (target.isEmpty())
            return;
        ClojureSourceCapture.Captured source = captured.get();
        whenReady(editor, target.get(), "Load " + source.filename(), session -> {
            // Capabilities are known only once the handshake is done.
            if (!session.capabilities().contains("load-file")) {
                editor.status("Server does not advertise load-file; cannot load " + source.filename());
                return;
            }
            NreplSession.Request request = session.loadFileSource(NreplSession.Role.USER,
                    source.source(), source.path(), source.filename());
            report(editor, target.get(), request, "Load " + source.filename());
        });
    }

    /** {@code cljSetRuntimeProfile}: prompt for the endpoint's profile. */
    public static void setRuntimeProfile() {
        setRuntimeProfile(null);
    }

    /**
     * {@code cljSetRuntimeProfile auto|clj|switch-capable}: reclassify the
     * project's endpoint without reconnecting, so {@code *1}, {@code *e} and
     * session state survive, and store the profile for this project and
     * endpoint.
     */
    public static void setRuntimeProfile(String argument) {
        Editor editor = Editor.currentEditor();
        Optional<Target> target = target(editor);
        if (target.isEmpty())
            return;
        NreplSession session = target.get().session();
        String answer = argument != null && !argument.isBlank() ? argument.trim()
                : InputDialog.showInputDialog(editor, "Runtime profile (auto, clj, switch-capable):",
                        "Clojure Runtime Profile", RuntimeProfileStore.label(session.runtimeProfile()));
        if (answer == null)
            return;
        Optional<RuntimeProfile> profile = RuntimeProfile.parse(answer);
        if (profile.isEmpty()) {
            editor.status("Unknown runtime profile: " + answer + " (use auto, clj or switch-capable)");
            return;
        }
        ClojureRuntime runtime = ClojureExtension.runtime();
        String saved = "";
        try {
            runtime.setRuntimeProfile(target.get().key(), profile.get());
        }
        catch (IOException failure) {
            // The live session is already reclassified; only persistence failed.
            saved = " (not saved: " + cause(failure) + ")";
        }
        editor.status("Runtime profile " + RuntimeProfileStore.label(profile.get()) + saved
                + "; session dialect " + session.dialect(NreplSession.Role.USER).label());
    }

    /**
     * {@code cljVerifySession}: run the supported observation for the
     * project's user session. It never evaluates a probe there; without an
     * inspection adapter the session reports why and names the declaration.
     */
    public static void verifySession() {
        Editor editor = Editor.currentEditor();
        Optional<Target> target = target(editor);
        if (target.isEmpty())
            return;
        NreplSession session = target.get().session();
        Optional<String> reason = session.verifySession(NreplSession.Role.USER);
        // A non-UNKNOWN dialect may come from classification (CLJ-only) or
        // from the user's declaration, not from an observation; say which.
        editor.status(reason.orElseGet(() -> session.dialectDeclared(NreplSession.Role.USER)
                        ? "Session dialect declared " + session.dialect(NreplSession.Role.USER).label()
                                + "; no adapter observed it"
                        : "Session classified " + session.dialect(NreplSession.Role.USER).label() + "-only"));
    }

    /** {@code cljSetSessionDialect}: prompt for the user's declaration. */
    public static void setSessionDialect() {
        setSessionDialect(null);
    }

    /**
     * {@code cljSetSessionDialect clj|cljs}: record the user's explicit
     * dialect for the project's user session. It lasts until the next request
     * that could switch the evaluator, like any verification.
     */
    public static void setSessionDialect(String argument) {
        Editor editor = Editor.currentEditor();
        Optional<Target> target = target(editor);
        if (target.isEmpty())
            return;
        NreplSession session = target.get().session();
        String answer = argument != null && !argument.isBlank() ? argument.trim()
                : InputDialog.showInputDialog(editor, "Session dialect (clj, cljs):",
                        "Clojure Session Dialect", "clj");
        if (answer == null)
            return;
        Optional<Dialect> dialect = Dialect.parse(answer);
        if (dialect.isEmpty()) {
            editor.status("Unknown dialect: " + answer + " (use clj or cljs)");
            return;
        }
        try {
            session.declareSessionDialect(NreplSession.Role.USER, dialect.get());
        }
        catch (IllegalArgumentException | IllegalStateException failure) {
            editor.status(failure.getMessage());
            return;
        }
        editor.status("Session dialect declared " + dialect.get().label() + ": " + target.get().key());
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private static void evalSource(ClojureSourceCapture.Kind kind) {
        Editor editor = Editor.currentEditor();
        Optional<ClojureSourceCapture.Captured> captured = capture(editor, kind);
        if (captured.isEmpty())
            return;
        Optional<Target> target = sourceTarget(editor);
        if (target.isEmpty())
            return;
        ClojureSourceCapture.Captured source = captured.get();
        String label = source.filename() + ":" + source.line();
        whenReady(editor, target.get(), label, session -> {
            // Before Phase 4's file-namespace awareness, source evaluation
            // uses the user session's current namespace: read now when the
            // session is ready at invocation, else as soon as the captured
            // session's handshake observes it. A session that has observed
            // none sends none rather than inventing one.
            String namespace = session.namespace(NreplSession.Role.USER).orElse(null);
            NreplSession.Request request = session.evalSource(NreplSession.Role.USER,
                    new NreplSession.Evaluation(source.source(), namespace, source.path(), source.line(), source.column()));
            report(editor, target.get(), request, label);
        });
    }

    /** The exact source and coordinates, or empty after reporting why there are none. */
    private static Optional<ClojureSourceCapture.Captured> capture(Editor editor, ClojureSourceCapture.Kind kind) {
        try {
            return Optional.of(ClojureSourceCapture.capture(editor, kind));
        }
        catch (IllegalArgumentException | IllegalStateException failure) {
            editor.status(failure.getMessage());
            return Optional.empty();
        }
    }

    /** The active buffer's project and its ready session, or empty after reporting why. */
    private static Optional<Target> target(Editor editor) {
        return target(editor, false);
    }

    /** The active buffer's project and its ready or still-connecting session. */
    private static Optional<Target> sourceTarget(Editor editor) {
        return target(editor, true);
    }

    private static Optional<Target> target(Editor editor, boolean connecting) {
        ClojureRuntime runtime = ClojureExtension.runtime();
        Optional<String> key = ClojureCommands.projectKeyFor(editor);
        if (runtime == null || key.isEmpty()) {
            editor.status("No Clojure project for this buffer");
            return Optional.empty();
        }
        Optional<NreplSession> session = runtime.session(key.get())
                .filter(s -> s.state() == NreplSession.State.READY
                        || connecting && s.state() == NreplSession.State.CONNECTING);
        if (session.isEmpty()) {
            editor.status("Not connected: " + key.get() + " (use cljConnect)");
            return Optional.empty();
        }
        return Optional.of(new Target(key.get(), session.get()));
    }

    /**
     * Runs {@code send} on the captured session: at once when it is ready,
     * otherwise once its handshake completes, on the EDT. Everything the
     * request carries was captured at invocation, so an editor switch while
     * awaiting the connection cannot redirect it; a connect that fails or is
     * superseded reports that instead of sending anywhere else. The dialect
     * gate applies atomically at the send itself.
     */
    private static void whenReady(Editor editor, Target target, String label, Consumer<NreplSession> send) {
        NreplSession session = target.session();
        if (session.state() == NreplSession.State.READY) {
            send.accept(session);
            return;
        }
        editor.status(label + ": waiting for connection to " + target.key());
        session.ready().whenComplete((ready, failure) -> SwingUtilities.invokeLater(() -> {
            ClojureRuntime runtime = ClojureExtension.runtime();
            if (runtime == null || !runtime.isCurrent(target.key(), session))
                editor.status(label + ": connection was replaced; not sent");
            else if (failure != null)
                editor.status(label + ": connect failed: " + cause(failure));
            else
                send.accept(session);
        }));
    }

    /**
     * The quick-eval status: the dialect captured at dispatch, then the
     * terminal outcome. A request refused at dispatch never reached the server
     * and its message is the status. A superseded session's outcome is not
     * reported over the newer connection's state.
     */
    private static void report(Editor editor, Target target, NreplSession.Request request, String label) {
        String prefix = "[" + request.dialect().label() + "] " + label;
        editor.status(prefix + " ...");
        // The project's REPL may open a raw stdin prompt for this request's
        // need-input; register its id before the EDT can deliver the event.
        ClojureExtension.runtime().replConsole(target.key())
                .ifPresent(repl -> repl.trackSourceRequest(request.id()));
        request.result().whenComplete((reply, failure) -> SwingUtilities.invokeLater(() -> {
            ClojureRuntime runtime = ClojureExtension.runtime();
            if (runtime == null)
                return;
            runtime.replConsole(target.key()).ifPresent(repl -> repl.clearSourceRequest(request.id()));
            if (!runtime.isCurrent(target.key(), target.session()))
                return;
            editor.status(outcome(prefix, reply, failure));
        }));
    }

    static String outcome(String prefix, NreplSession.Reply reply, Throwable failure) {
        if (failure != null)
            return prefix + ": " + cause(failure);
        if (reply.interrupted())
            return prefix + ": interrupted";
        if (reply.error())
            return prefix + ": " + (reply.exception() != null ? oneLine(reply.exception()) : "error") + " (see REPL)";
        return prefix + (reply.value() != null ? " => " + oneLine(reply.value()) : ": done");
    }

    /** A value for the status bar: its first line, bounded; the REPL shows it whole. */
    private static String oneLine(String value) {
        int newline = value.indexOf('\n');
        String line = newline < 0 ? value : value.substring(0, newline) + " ...";
        return line.length() <= 200 ? line : line.substring(0, 200) + " ...";
    }

    private static String cause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null)
            cause = cause.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
