/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiPredicate;
import javax.swing.SwingUtilities;
import org.armedbear.j.ConfirmDialog;
import org.armedbear.j.Constants;
import org.armedbear.j.Editor;

/**
 * The runtime reload commands {@code cljReload}, {@code cljReloadAll} and
 * {@code cljReloadClear} (Conjure's local-leader {@code rr}, {@code ra} and
 * {@code rc}).
 *
 * <p>Each command sends the advertised modern CIDER operation or its legacy
 * spelling: {@code cider/refresh} or {@code refresh},
 * {@code cider/refresh-all} or {@code refresh-all},
 * {@code cider/refresh-clear} or {@code refresh-clear}. The operation is
 * chosen at dispatch through {@link NreplSession#userOperation}, so an
 * operation the server never advertised is never sent. A refresh takes no
 * buffer path: the middleware reloads what changed on disk, and nothing loads
 * the current file implicitly.
 *
 * <p>Ordering: a submission joins the generation's ordered source queue
 * ({@link NamespaceSetup#submit}), so it never overtakes an earlier eval, load
 * or reload, and a session still connecting waits for its handshake. It also
 * takes a turn on the setup chain ({@link NamespaceSetup#beforeRefresh}), so
 * it waits for earlier namespace setups and loads, and every setup requested
 * after it waits for its outcome. A refresh that was sent drops every
 * namespace's readiness evidence whatever its outcome (a failed refresh may
 * have reloaded some namespaces first), so each namespace's next evaluation
 * reruns its {@code ns} form; one refused before dispatch changes nothing.
 * The sent request is registered as the source buffer's interruptible load
 * and as a source request for REPL stdin, like a source eval.
 *
 * <p>Only {@code cljReload} offers a fallback when no refresh operation is
 * advertised: a clearly labeled {@code cljLoadFile} of the current buffer,
 * run only after the user explicitly confirms it, through the ordinary load
 * path with its own queue place and evidence handling. {@code cljReloadAll}
 * and {@code cljReloadClear} report the unavailable capability and send
 * nothing: loading one buffer implements neither action.
 *
 * <p>A refresh error is reported on the status bar and in the project's
 * messages buffer with the failing namespace, from the reply's {@code error}
 * and {@code error-ns} fields.
 */
public final class ClojureReload {
    private ClojureReload() {}

    /** A project's live session, captured with its key at invocation. */
    private record Target(String key, NreplSession session) {}

    /**
     * Asks the user to confirm {@code cljReload}'s current-buffer fallback for
     * the named file; the load runs only when it answers true. Tests replace it.
     */
    static BiPredicate<Editor, String> fallbackConfirmation = (editor, filename) ->
            ConfirmDialog.showConfirmDialog(editor,
                    "The server advertises no refresh operation, so it cannot reload changed namespaces.\n\n"
                            + "Load the current buffer " + filename + " instead (cljLoadFile)? Only this file "
                            + "is loaded; namespaces that depend on it are not reloaded.",
                    "Clojure Reload") == Constants.RESPONSE_YES;

    /**
     * {@code cljReload}: reload the runtime's changed namespaces with the
     * advertised {@code cider/refresh} or legacy {@code refresh}. Without
     * either, the user may explicitly confirm a labeled load of the current
     * buffer instead; without that confirmation nothing is sent.
     */
    public static void reload() {
        run("Reload", "refresh", true);
    }

    /**
     * {@code cljReloadAll}: reload every namespace with the advertised
     * {@code cider/refresh-all} or legacy {@code refresh-all}; without either,
     * report the missing capability and send nothing.
     */
    public static void reloadAll() {
        run("Reload all", "refresh-all", false);
    }

    /**
     * {@code cljReloadClear}: clear the runtime's reload state with the
     * advertised {@code cider/refresh-clear} or legacy {@code refresh-clear};
     * without either, report the missing capability and send nothing.
     */
    public static void reloadClear() {
        run("Clear reload state", "refresh-clear", false);
    }

    private static void run(String label, String op, boolean mayFallBack) {
        Editor editor = Editor.currentEditor();
        Optional<Target> target = target(editor);
        if (target.isEmpty())
            return;
        Optional<NamespaceSetup> setup = setup(editor, target.get());
        if (setup.isEmpty())
            return;
        // The fallback load captures this buffer now, as every source command
        // does, so it is offered only when a ready session already shows the
        // refresh operation missing; the refresh itself is chosen at dispatch.
        NreplSession session = target.get().session();
        if (mayFallBack && session.state() == NreplSession.State.READY && session.userOperation(op) == null) {
            offerBufferFallback(editor, label);
            return;
        }
        submit(editor, target.get(), setup.get(), label, op, mayFallBack);
    }

    /**
     * Queues the action. Its chain turn is reserved now; the operation is
     * chosen at dispatch, after the handshake and every earlier submission,
     * and {@code finished} settles on every path so the chain moves on.
     */
    private static void submit(Editor editor, Target target, NamespaceSetup setup, String label, String op,
            boolean mayFallBack) {
        NreplSession session = target.session();
        CompletableFuture<Boolean> finished = new CompletableFuture<>();
        // Clearing the reload tracker changes no namespace: readiness evidence survives it.
        CompletionStage<NreplSession> prerequisite = setup.beforeRefresh(finished, !op.equals("refresh-clear"))
                .thenApply(ignored -> session);
        CompletableFuture<?> gate = prerequisite.toCompletableFuture();
        if (session.state() != NreplSession.State.READY)
            editor.status(label + ": waiting for connection to " + target.key());
        else if (!gate.isDone())
            editor.status(label + ": waiting for earlier namespace work");
        CompletionStage<Void> dispatched = setup.submit(prerequisite, ready -> {
            if (!current(target)) {
                finished.complete(null);
                editor.status(label + ": connection was replaced; not sent");
                return;
            }
            String wire = ready.userOperation(op);
            if (wire == null) {
                // Never a silent load: a cljReload queued while connecting
                // names its fallback for the user to choose explicitly.
                finished.complete(null);
                editor.status(label + ": the server does not advertise " + op + " or cider/" + op
                        + "; nothing sent (start the REPL with cider-nrepl middleware"
                        + (mayFallBack ? ", or run cljReload again to be offered a load of the current buffer)" : ")"));
                return;
            }
            NreplSession.Request request;
            try {
                // Clearing the tracker runs no code, so it keeps the session's dialect verification.
                request = ready.runtimeAction(wire, Map.of(), null, !op.equals("refresh-clear"));
            } catch (RuntimeException failure) {
                finished.complete(null);
                editor.status(label + ": " + cause(failure) + "; not sent");
                return;
            }
            setup.loadDispatched(request);
            report(editor, target, label, wire, request);
            request.result().whenComplete((reply, failure) -> finished.complete(request.sessionId() == null ? null
                    : failure == null && !reply.error() && !reply.interrupted()));
        }, failure -> {
            finished.complete(null);
            if (!current(target))
                editor.status(label + ": connection was replaced; not sent");
            else if (session.ready().toCompletableFuture().isCompletedExceptionally())
                editor.status(label + ": connect failed: " + cause(failure));
            else
                editor.status(label + ": " + cause(failure) + "; not sent");
        });
        setup.trackWait(editor.getBuffer(), dispatched, gate, true);
    }

    /**
     * {@code cljReload}'s explicit fallback: with the user's confirmation, the
     * ordinary {@code cljLoadFile} of the current buffer; otherwise nothing.
     */
    private static void offerBufferFallback(Editor editor, String label) {
        String filename = editor.getBuffer().getFile() == null ? null : editor.getBuffer().getFile().getName();
        if (filename == null || editor.getBuffer() instanceof ClojureReplBuffer) {
            editor.status(label + ": the server does not advertise refresh or cider/refresh; nothing sent "
                    + "(start the REPL with cider-nrepl middleware)");
            return;
        }
        if (!fallbackConfirmation.test(editor, filename)) {
            editor.status(label + ": the server does not advertise refresh; " + filename + " was not loaded");
            return;
        }
        ClojureSourceCommands.loadFile();
    }

    /** Registers the request for REPL stdin and reports its outcome once it settles. */
    private static void report(Editor editor, Target target, String label, String wire,
            NreplSession.Request request) {
        if (request.sessionId() != null)
            ClojureExtension.runtime().replConsole(target.key()).ifPresent(repl -> {
                repl.trackSourceRequest(request.id());
                request.result().whenComplete((reply, failure) ->
                        SwingUtilities.invokeLater(() -> repl.clearSourceRequest(request.id())));
            });
        editor.status(label + " (" + wire + ") ...");
        request.result().whenComplete((reply, failure) -> SwingUtilities.invokeLater(() -> {
            if (!current(target))
                return;
            if (failure != null)
                reportFailure(editor, target, label + ": " + cause(failure));
            else if (reply.interrupted())
                reportFailure(editor, target, label + ": interrupted");
            else if (reply.error())
                reportError(editor, target, label, reply);
            else
                editor.status(label + ": " + summary(reply));
        }));
    }

    /** The failing namespace and message, on the status bar and in the project's messages buffer. */
    private static void reportError(Editor editor, Target target, String label, NreplSession.Reply reply) {
        reportFailure(editor, target, errorMessage(label, reply));
    }

    private static void reportFailure(Editor editor, Target target, String message) {
        editor.status(oneLine(message) + " (see cljShowMessages)");
        ClojureRuntime runtime = ClojureExtension.runtime();
        if (runtime != null)
            runtime.messagesConsole(target.key()).ifPresent(messages -> messages.append(message + "\n"));
    }

    /**
     * "label failed in NS: error", with the whole error the middleware sent:
     * its text, or the classes and messages of CIDER's analyzed cause chain.
     */
    static String errorMessage(String label, NreplSession.Reply reply) {
        String namespace = reply.data().get("error-ns") instanceof String ns && !ns.isBlank() ? ns : null;
        String detail = describe(reply.data().get("error"));
        if (detail == null)
            detail = reply.exception() != null ? reply.exception()
                    : "failed with status " + String.join(", ", reply.status());
        return label + " failed" + (namespace == null ? "" : " in " + namespace) + ": " + detail;
    }

    private static String describe(Object error) {
        if (error instanceof String text && !text.isBlank())
            return text.strip();
        if (!(error instanceof List<?> causes) || causes.isEmpty())
            return null;
        StringBuilder text = new StringBuilder();
        for (Object cause : causes) {
            if (!(cause instanceof Map<?, ?> fields))
                continue;
            if (!text.isEmpty())
                text.append("\nCaused by: ");
            text.append(fields.get("class") instanceof String c ? c : "error");
            if (fields.get("message") instanceof String m && !m.isBlank())
                text.append(": ").append(m.strip());
        }
        return text.isEmpty() ? null : text.toString();
    }

    /** The namespaces the middleware said it reloaded, when it said. */
    static String summary(NreplSession.Reply reply) {
        if (reply.data().get("reloading") instanceof List<?> names) {
            if (names.isEmpty())
                return "nothing to reload";
            return "reloaded " + names.size() + (names.size() == 1 ? " namespace" : " namespaces");
        }
        return "done";
    }

    /** The active buffer's project and its ready or still-connecting session, or empty after reporting why. */
    private static Optional<Target> target(Editor editor) {
        ClojureRuntime runtime = ClojureExtension.runtime();
        Optional<String> key = ClojureCommands.projectKeyFor(editor);
        if (runtime == null || key.isEmpty()) {
            editor.status("No Clojure project for this buffer");
            return Optional.empty();
        }
        Optional<NreplSession> session = runtime.session(key.get())
                .filter(s -> s.state() == NreplSession.State.READY || s.state() == NreplSession.State.CONNECTING);
        if (session.isEmpty()) {
            editor.status("Not connected: " + key.get() + " (use cljConnect)");
            return Optional.empty();
        }
        return Optional.of(new Target(key.get(), session.get()));
    }

    /** The setup gate and source queue of the target's generation, or empty after reporting why. */
    private static Optional<NamespaceSetup> setup(Editor editor, Target target) {
        ClojureRuntime runtime = ClojureExtension.runtime();
        Optional<NamespaceSetup> setup = runtime == null ? Optional.empty()
                : runtime.namespaceSetup(target.key(), target.session());
        if (setup.isEmpty())
            editor.status("Not connected: " + target.key() + " (use cljConnect)");
        return setup;
    }

    private static boolean current(Target target) {
        ClojureRuntime runtime = ClojureExtension.runtime();
        return runtime != null && runtime.isCurrent(target.key(), target.session());
    }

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
