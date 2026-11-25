/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalInt;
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

    /** A resolved endpoint, or a reason there is none: the user cancelled, or the answer was unusable. */
    private record Resolution(NreplConnection.Endpoint endpoint, boolean cancelled) {
        static Resolution of(NreplConnection.Endpoint endpoint) { return new Resolution(endpoint, false); }
        static Resolution cancel() { return new Resolution(null, true); }
        static Resolution invalid() { return new Resolution(null, false); }
    }

    public static void connect() {
        Editor editor = Editor.currentEditor();
        ClojureRuntime runtime = ClojureExtension.runtime();
        if (runtime == null) {
            MessageDialog.showMessageDialog(editor, "Clojure extension is not initialized.", "Clojure");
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
        Resolution resolution = resolveEndpoint(editor, directory.get());
        if (resolution.cancelled())
            return;
        if (resolution.endpoint() == null) {
            MessageDialog.showMessageDialog(editor, "No usable nREPL endpoint.", "Clojure Connect");
            return;
        }
        NreplConnection.Endpoint endpoint = resolution.endpoint();
        String key = ProjectDiscovery.key(directory.get());
        NreplSession connecting = runtime.connect(key, endpoint);
        editor.status("Connecting to " + endpoint.host() + ":" + endpoint.port() + " [" + key + "]");
        connecting.ready().whenComplete((session, failure) -> SwingUtilities.invokeLater(() -> {
            // A later connect or disconnect for the same key supersedes this
            // one; don't let its terminal status overwrite the newer state.
            if (!runtime.isCurrent(key, connecting))
                return;
            editor.status(failure == null
                    ? "Connected to " + endpoint.host() + ":" + endpoint.port()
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

    /** Explicit host/port wins; a blank answer accepts the hint; cancel is reported as cancelled. */
    private static Resolution resolveEndpoint(Editor editor, Path directory) {
        OptionalInt hinted = EndpointHints.read(directory);
        String suggestion = hinted.isPresent() ? Integer.toString(hinted.getAsInt()) : null;
        String answer = InputDialog.showInputDialog(editor,
                "nREPL host:port" + (suggestion != null ? " [" + suggestion + "]" : "") + ":",
                "Clojure Connect", suggestion);
        if (answer == null)
            return Resolution.cancel();
        if (answer.isBlank())
            return hinted.isPresent()
                    ? Resolution.of(new NreplConnection.Endpoint("127.0.0.1", hinted.getAsInt()))
                    : Resolution.invalid();
        return ClojureConnect.parseEndpoint(answer)
                .map(Resolution::of)
                .orElseGet(Resolution::invalid);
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
