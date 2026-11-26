/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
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
     * endpoint the user is prompted (a project port hint is offered). A
     * profile given here is stored for this project and endpoint; otherwise
     * the stored profile, else {@code auto}, applies.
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
        Optional<Path> directory = projectDirectory(editor);
        if (directory.isEmpty()) {
            // A REPL or console buffer has no file of its own; fall back to
            // the project key it carries, which is the project directory
            // path, so cljConnect can reconnect from inside the REPL.
            directory = projectKeyFor(editor).map(Path::of);
        }
        if (directory.isEmpty()) {
            MessageDialog.showMessageDialog(editor, "No project directory for this buffer.", "Clojure Connect");
            return;
        }
        Optional<EndpointHints.Hint> hint = EndpointHints.hint(directory.get());
        Resolution resolution = options.get().endpoint().isPresent()
                ? Resolution.of(options.get())
                : resolveEndpoint(editor, hint, options.get().profile());
        if (resolution.cancelled())
            return;
        if (resolution.endpoint() == null) {
            MessageDialog.showMessageDialog(editor, "No usable nREPL endpoint.", "Clojure Connect");
            return;
        }
        NreplConnection.Endpoint endpoint = resolution.endpoint();
        EndpointSource source = ClojureConnect.sourceOf(endpoint, hint);
        String key = ProjectDiscovery.key(directory.get());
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
                + (saveFailure == null ? "" : " (runtime profile not saved: " + saveFailure + ")"));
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
        if (runtime.outputConsole(key.get()).isEmpty()) {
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
     * Explicit host/port wins; a blank answer accepts the hint; cancel is
     * reported as cancelled. The answer may also name a profile; one already
     * given as the command's argument must not be contradicted.
     */
    private static Resolution resolveEndpoint(Editor editor, Optional<EndpointHints.Hint> hint,
            Optional<RuntimeProfile> given) {
        String suggestion = hint.map(h -> Integer.toString(h.port())).orElse(null);
        String answer = InputDialog.showInputDialog(editor,
                "nREPL host:port [profile]" + (suggestion != null ? " [" + suggestion + "]" : "") + ":",
                "Clojure Connect", suggestion);
        if (answer == null)
            return Resolution.cancel();
        if (answer.isBlank())
            return hint.isPresent()
                    ? new Resolution(new NreplConnection.Endpoint("127.0.0.1", hint.get().port()), given, false)
                    : Resolution.invalid();
        Optional<ClojureConnect.Options> parsed = ClojureConnect.parseOptions(answer);
        if (parsed.isEmpty())
            return Resolution.invalid();
        Optional<RuntimeProfile> profile = parsed.get().profile().or(() -> given);
        if (given.isPresent() && !profile.equals(given))
            return Resolution.invalid();
        Optional<NreplConnection.Endpoint> endpoint = parsed.get().endpoint();
        if (endpoint.isEmpty() && hint.isPresent())
            endpoint = Optional.of(new NreplConnection.Endpoint("127.0.0.1", hint.get().port()));
        return endpoint.isPresent() ? new Resolution(endpoint.get(), profile, false) : Resolution.invalid();
    }

    private static Optional<Path> projectDirectory(Editor editor) {
        Buffer buffer = editor.getBuffer();
        if (buffer == null || buffer.getFile() == null || buffer.getFile().isRemote())
            return Optional.empty();
        return ClojureConnect.projectDirectory(buffer.getFile().canonicalPath());
    }

    /**
     * The project key for the active buffer. A Clojure console carries its own
     * key, so the show and disconnect commands work when run from a console
     * window (which has no file). Otherwise the key comes from the buffer's
     * local file. Remote files have no local project.
     */
    public static Optional<String> projectKeyFor(Editor editor) {
        Buffer buffer = editor.getBuffer();
        if (buffer instanceof ClojureReplBuffer repl)
            return Optional.of(repl.projectKey());
        if (buffer instanceof ClojureConsole) {
            String key = ((ClojureConsole) buffer).projectKey();
            return Optional.ofNullable(key);
        }
        Optional<Path> directory = projectDirectory(editor);
        return directory.map(ProjectDiscovery::key);
    }

    private static String cause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null)
            cause = cause.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
