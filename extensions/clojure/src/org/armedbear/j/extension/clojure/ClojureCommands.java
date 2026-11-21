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
        NreplClient.Handle handle = runtime.connect(key, endpoint);
        editor.status("Connecting to " + endpoint.host() + ":" + endpoint.port() + " [" + key + "]");
        handle.session().ready().whenComplete((session, failure) ->
                SwingUtilities.invokeLater(() -> editor.status(failure == null
                        ? "Connected to " + endpoint.host() + ":" + endpoint.port()
                        : "Connect failed: " + cause(failure))));
    }

    public static void disconnect() {
        Editor editor = Editor.currentEditor();
        ClojureRuntime runtime = ClojureExtension.runtime();
        Optional<Path> directory = projectDirectory(editor);
        if (runtime == null || directory.isEmpty()) {
            editor.status("No Clojure project for this buffer");
            return;
        }
        String key = ProjectDiscovery.key(directory.get());
        // Clean up whenever the runtime still holds the connection, even if the
        // session already dropped: otherwise its consoles and journal leak until
        // a reconnect.
        if (runtime.outputConsole(key).isEmpty()) {
            editor.status("Not connected: " + key);
            return;
        }
        runtime.disconnect(key);
        editor.status("Disconnected: " + key);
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
        Optional<Path> directory = projectDirectory(editor);
        if (runtime == null || directory.isEmpty()) {
            editor.status("No Clojure project for this buffer");
            return;
        }
        String key = ProjectDiscovery.key(directory.get());
        Optional<ClojureConsole> found = output
                ? runtime.outputConsole(key)
                : runtime.messagesConsole(key);
        if (found.isEmpty()) {
            editor.status((output ? "No output console" : "No messages console") + ": " + key);
            return;
        }
        if (!output)
            runtime.pumpMessages(key);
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
        if (buffer == null || buffer.getFile() == null)
            return Optional.empty();
        return ClojureConnect.projectDirectory(buffer.getFile().canonicalPath());
    }

    private static String cause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null)
            cause = cause.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
