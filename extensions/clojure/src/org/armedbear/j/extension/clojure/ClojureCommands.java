/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.InputDialog;
import org.armedbear.j.MessageDialog;

/**
 * The {@code clj*} commands. Each captures its project key from the active
 * buffer before any asynchronous work, so an editor switch mid-connect cannot
 * redirect the request.
 */
public final class ClojureCommands {
    private ClojureCommands() {}

    /**
     * A resolved endpoint with any profile given alongside it, or a reason
     * there is none: the user cancelled, or the answer was unusable.
     */
    private record Resolution(NreplConnection.Endpoint endpoint, Optional<RuntimeProfile> profile, boolean cancelled) {
        static Resolution of(ClojureConnect.Options options) {
            return new Resolution(options.endpoint().orElseThrow(), options.profile(), false);
        }
        static Resolution cancel() { return new Resolution(null, Optional.empty(), true); }
        static Resolution invalid() { return new Resolution(null, Optional.empty(), false); }
    }

    public static void connect() {
        connect(null);
    }

    /**
     * {@code cljConnect [[host:]port] [auto|clj|switch-capable]}. Without an
     * endpoint the user is prompted (a project port hint, else the endpoint
     * associated with the buffer's directory, is offered). A buffer outside a
     * project first asks for the directory to associate with the endpoint;
     * buffers under it share the connection. A profile given here is stored
     * for this project and endpoint; otherwise the stored profile, else
     * {@code auto}, applies.
     */
    public static void connect(String argument) {
        Editor editor = Editor.currentEditor();
        ClojureRuntime runtime = ClojureExtension.runtime();
        if (runtime == null) {
            MessageDialog.showMessageDialog(editor, "Clojure extension is not initialized.", "Clojure");
            return;
        }
        Optional<ClojureConnect.Options> options = ClojureConnect.parseOptions(argument);
        if (options.isEmpty()) {
            MessageDialog.showMessageDialog(editor,
                    "Usage: cljConnect [[host:]port] [auto|clj|switch-capable]", "Clojure Connect");
            return;
        }
        Optional<ClojureConnect.ProjectKey> found = projectKey(editor);
        Path directory;
        boolean associate = false;
        if (found.isEmpty()) {
            // A REPL or console buffer has no file of its own; fall back to
            // the project key it carries, which is the project directory
            // path, so cljConnect can reconnect from inside the REPL.
            Optional<String> carried = projectKeyFor(editor);
            if (carried.isEmpty()) {
                MessageDialog.showMessageDialog(editor, "No project directory for this buffer.", "Clojure Connect");
                return;
            }
            directory = Path.of(carried.get());
        }
        else if (found.get().source() == ClojureConnect.KeySource.FALLBACK) {
            Optional<Path> chosen = chooseDirectory(editor, found.get().directory());
            if (chosen.isEmpty())
                return;
            directory = chosen.get();
            associate = true;
        }
        else
            directory = found.get().directory();
        Optional<ClojureAssociations> associations = ClojureAssociations.standard();
        Optional<NreplConnection.Endpoint> associated = associations.flatMap(store -> store.get(directory));
        Optional<EndpointHints.Hint> hint = EndpointHints.hint(directory);
        Resolution resolution = options.get().endpoint().isPresent()
                ? Resolution.of(options.get())
                : resolveEndpoint(editor, hint, associated, options.get().profile());
        if (resolution.cancelled())
            return;
        if (resolution.endpoint() == null) {
            MessageDialog.showMessageDialog(editor, "No usable nREPL endpoint.", "Clojure Connect");
            return;
        }
        NreplConnection.Endpoint endpoint = resolution.endpoint();
        EndpointSource source = ClojureConnect.sourceOf(endpoint, hint);
        String key = ProjectDiscovery.key(directory);
        String associationFailure = null;
        // A buffer keyed by an association re-saves it, so a malformed stored
        // endpoint (hand-edited or empty) is repaired by the endpoint just used.
        boolean fromAssociation = found.map(f -> f.source() == ClojureConnect.KeySource.ASSOCIATION).orElse(false);
        if (associate || associated.isPresent() || fromAssociation) {
            // Buffers under the directory key to it from now on; an existing
            // association follows the endpoint the user just chose.
            if (associations.isEmpty())
                associationFailure = "no state directory";
            else {
                try {
                    associations.get().put(directory, endpoint);
                }
                catch (IOException failure) {
                    associationFailure = cause(failure);
                }
            }
        }
        String saveFailure = null;
        if (resolution.profile().isPresent()) {
            try {
                runtime.saveProfile(key, endpoint, resolution.profile().get());
            }
            catch (IOException failure) {
                // The profile still applies to this connection; only its
                // persistence for later connects failed.
                saveFailure = cause(failure);
            }
        }
        NreplSession connecting = runtime.connect(key, endpoint, resolution.profile().orElse(null), source);
        editor.status("Connecting to " + endpoint.host() + ":" + endpoint.port() + " [" + key + "]"
                + (saveFailure == null ? "" : " (runtime profile not saved: " + saveFailure + ")")
                + (associationFailure == null ? "" : " (directory association not saved: " + associationFailure + ")"));
        connecting.ready().whenComplete((session, failure) -> SwingUtilities.invokeLater(() -> {
            // A later connect or disconnect for the same key supersedes this
            // one; don't let its terminal status overwrite the newer state.
            if (!runtime.isCurrent(key, connecting))
                return;
            editor.status(failure == null
                    ? "Connected to " + endpoint.host() + ":" + endpoint.port()
                            + " [" + connecting.dialect(NreplSession.Role.USER).label() + "]"
                    : "Connect failed: " + cause(failure));
        }));
    }

    public static void disconnect() {
        Editor editor = Editor.currentEditor();
        ClojureRuntime runtime = ClojureExtension.runtime();
        Optional<String> key = projectKeyFor(editor);
        if (runtime == null || key.isEmpty()) {
            editor.status("No Clojure project for this buffer");
            return;
        }
        // Clean up whenever the runtime still holds the connection, even if the
        // session already dropped: otherwise its consoles and journal leak until
        // a reconnect.
        if (runtime.outputConsole(key.get()).isEmpty() && runtime.processConsole(key.get()).isEmpty()) {
            editor.status("Not connected: " + key.get());
            return;
        }
        runtime.disconnect(key.get());
        editor.status("Disconnected: " + key.get());
    }

    public static void showOutput() {
        showConsole(true);
    }

    public static void showMessages() {
        showConsole(false);
    }

    private static void showConsole(boolean output) {
        Editor editor = Editor.currentEditor();
        ClojureRuntime runtime = ClojureExtension.runtime();
        Optional<String> key = projectKeyFor(editor);
        if (runtime == null || key.isEmpty()) {
            editor.status("No Clojure project for this buffer");
            return;
        }
        Optional<ClojureConsole> found = output
                ? runtime.outputConsole(key.get())
                : runtime.messagesConsole(key.get());
        if (found.isEmpty()) {
            editor.status((output ? "No output console" : "No messages console") + ": " + key.get());
            return;
        }
        if (!output)
            runtime.pumpMessages(key.get());
        ClojureConsole console = found.get();
        // Escape closes a transient console by killing it; the runtime still
        // holds it, so bring it back before showing it again.
        if (!Editor.getBufferList().contains(console))
            console.relink();
        editor.show(console);
    }

    /**
     * Explicit host/port wins; a blank answer accepts the offered endpoint
     * (the project port hint, else the directory's associated endpoint);
     * cancel is reported as cancelled. The answer may also name a profile;
     * one already given as the command's argument must not be contradicted.
     */
    private static Resolution resolveEndpoint(Editor editor, Optional<EndpointHints.Hint> hint,
            Optional<NreplConnection.Endpoint> associated, Optional<RuntimeProfile> given) {
        Optional<NreplConnection.Endpoint> offered = hint
                .map(h -> new NreplConnection.Endpoint("127.0.0.1", h.port()))
                .or(() -> associated);
        String suggestion = hint.isPresent()
                ? Integer.toString(hint.get().port())
                : associated.map(e -> e.host() + ":" + e.port()).orElse(null);
        String answer = InputDialog.showInputDialog(editor,
                "nREPL host:port [profile]" + (suggestion != null ? " [" + suggestion + "]" : "") + ":",
                "Clojure Connect", suggestion);
        if (answer == null)
            return Resolution.cancel();
        if (answer.isBlank())
            return offered.isPresent() ? new Resolution(offered.get(), given, false) : Resolution.invalid();
        Optional<ClojureConnect.Options> parsed = ClojureConnect.parseOptions(answer);
        if (parsed.isEmpty())
            return Resolution.invalid();
        Optional<RuntimeProfile> profile = parsed.get().profile().or(() -> given);
        if (given.isPresent() && !profile.equals(given))
            return Resolution.invalid();
        Optional<NreplConnection.Endpoint> endpoint = parsed.get().endpoint().or(() -> offered);
        return endpoint.isPresent() ? new Resolution(endpoint.get(), profile, false) : Resolution.invalid();
    }

    /**
     * Asks which directory to associate with the endpoint for a buffer outside
     * a project, defaulting to {@code start}, the buffer's own directory. The
     * answer must be an existing directory at or above {@code start}, so the
     * buffer keys to it. Empty if cancelled or unusable.
     */
    private static Optional<Path> chooseDirectory(Editor editor, Path start) {
        String answer = InputDialog.showInputDialog(editor,
                "No project marker; directory to associate with the endpoint:",
                "Clojure Connect", start.toString());
        if (answer == null)
            return Optional.empty();
        // A relative answer resolves against the buffer's own directory, not
        // the JVM's working directory.
        Path chosen;
        try {
            chosen = answer.isBlank() ? start : ProjectDiscovery.canonical(start.resolve(answer.trim()));
        }
        catch (java.nio.file.InvalidPathException invalid) {
            MessageDialog.showMessageDialog(editor, "Not a valid path: " + answer.trim(), "Clojure Connect");
            return Optional.empty();
        }
        if (!Files.isDirectory(chosen) || !start.startsWith(chosen)) {
            MessageDialog.showMessageDialog(editor,
                    "Not a directory containing this buffer: " + answer.trim(), "Clojure Connect");
            return Optional.empty();
        }
        return Optional.of(chosen);
    }

    private static Optional<ClojureConnect.ProjectKey> projectKey(Editor editor) {
        Buffer buffer = editor.getBuffer();
        if (buffer == null || buffer.getFile() == null || buffer.getFile().isRemote())
            return Optional.empty();
        Optional<ClojureAssociations> associations = ClojureAssociations.standard();
        return ClojureConnect.projectKey(buffer.getFile().canonicalPath(),
                start -> associations.flatMap(store -> store.associatedDirectory(start)));
    }

    /**
     * The project key for the active buffer. A Clojure console carries its own
     * key, so the show and disconnect commands work when run from a console
     * window (which has no file). Otherwise the key comes from the buffer's
     * local file: its project marker or associated directory. Remote files
     * have no local project.
     */
    public static Optional<String> projectKeyFor(Editor editor) {
        Buffer buffer = editor.getBuffer();
        if (buffer instanceof ClojureReplBuffer repl)
            return Optional.of(repl.projectKey());
        if (buffer instanceof ClojureConsole) {
            String key = ((ClojureConsole) buffer).projectKey();
            return Optional.ofNullable(key);
        }
        return projectKey(editor).map(found -> ProjectDiscovery.key(found.directory()));
    }

    /**
     * The java.home of the project's connected JVM; without a ready
     * connection, the default JDK (see JdkDocs.defaultJdkHome).
     */
    public static java.util.concurrent.CompletionStage<Path> projectJdkHome(Editor editor) {
        ClojureRuntime runtime = ClojureExtension.runtime();
        Optional<NreplSession> session = runtime == null ? Optional.empty()
                : projectKeyFor(editor).flatMap(runtime::session).filter(s -> s.state() == NreplSession.State.READY);
        NreplSession.CompletionRoute route = session.map(NreplSession::completionRoute).orElse(null);
        if (route == null)
            return java.util.concurrent.CompletableFuture.completedStage(org.armedbear.j.JdkDocs.defaultJdkHome());
        String namespace = route.userNamespace() == null ? "user" : route.userNamespace();
        return session.get().javaHome(route.toolingId(), namespace, new org.armedbear.j.CancellationToken.Source())
                .thenApply(home -> home == null ? org.armedbear.j.JdkDocs.defaultJdkHome() : Path.of(home));
    }

    private static String cause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null)
            cause = cause.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
