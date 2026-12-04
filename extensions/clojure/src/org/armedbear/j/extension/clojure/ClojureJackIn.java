/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.InputDialog;

/**
 * {@code cljJackIn}, {@code cljRestart} and {@code cljShowProcess}. Project
 * files, the launch-choice store and the shadow port probe are read on a
 * background thread; the EDT only asks and confirms.
 */
public final class ClojureJackIn {
    private static final Duration READY_TIMEOUT = Duration.ofMinutes(2);

    private ClojureJackIn() {}

    public static void jackIn() { jackIn(null); }

    /**
     * {@code cljJackIn [TARGET | command ARGV... | auto]}: a target name
     * launches that target; {@code command} launches ARGV and makes it the
     * project's own command; {@code auto} forgets the project's command and
     * remembered targets first. A choice is saved only once confirmed.
     */
    public static void jackIn(String argument) {
        String text = argument == null ? "" : argument.strip();
        String given = text.startsWith(ClojureLaunchPlan.COMMAND + " ")
                ? text.substring(ClojureLaunchPlan.COMMAND.length()).strip() : null;
        boolean auto = text.equals("auto");
        String target = given != null ? ClojureLaunchPlan.COMMAND : auto || text.isEmpty() ? null : text;
        Editor editor = Editor.currentEditor();
        ClojureRuntime runtime = ClojureExtension.runtime();
        String key = ClojureCommands.projectKeyFor(editor).orElse(null);
        if (runtime == null || key == null) {
            editor.status("Jack-in needs a local Clojure project");
            return;
        }
        Buffer buffer = editor.getBuffer();
        String kind = buffer.getFile() != null
                && buffer.getFile().getName().toLowerCase(Locale.ROOT).endsWith(".cljs") ? "cljs" : "clj";
        background(editor, () -> {
            var store = ClojureLaunchPlan.LaunchTargetStore.standard();
            if (auto) {
                if (store.isEmpty())
                    throw new IOException("no state directory holds the project's launch choices");
                store.get().putCommand(key, null);
            }
            var choices = ClojureLaunchPlan.discover(Path.of(key), Editor.preferences()::getStringProperty,
                    store.orElse(null), kind, given);
            String chosen = target != null ? target : choices.preferred();
            SwingUtilities.invokeLater(() -> {
                if (!current(editor, buffer, runtime))
                    return;
                String name = chosen != null ? chosen : ask(editor, choices);
                if (name != null)
                    background(editor, () -> confirm(editor, buffer, runtime, key, choices, name));
            });
        });
    }

    private static String ask(Editor editor, ClojureLaunchPlan.Choices choices) {
        StringBuilder prompt = new StringBuilder("Launch target:");
        for (String name : choices.names())
            prompt.append("\n  ").append(name).append(" - ").append(choices.describe(name));
        String answer = InputDialog.showInputDialog(editor, prompt.toString(), "Clojure Jack-in");
        return answer == null || answer.isBlank() ? null : answer.strip();
    }

    /** Builds the plan off the EDT, then asks on it; a yes saves the choice off it again and launches. */
    private static void confirm(Editor editor, Buffer buffer, ClojureRuntime runtime, String key,
            ClojureLaunchPlan.Choices choices, String name) throws IOException {
        ClojureLaunchPlan plan = choices.plan(name);
        SwingUtilities.invokeLater(() -> {
            if (!current(editor, buffer, runtime))
                return;
            String question = runtime.isConnected(key) || runtime.ownedRunning(key)
                    ? "Replace this project's runtime connection?\n" : "Start this runtime?\n";
            if (!editor.confirm("Clojure Jack-in", question + plan.display()))
                return;
            start(editor, runtime, key, plan);
            background(editor, () -> choices.remember(name));
        });
    }

    private interface Work {
        void run() throws IOException;
    }

    private static void background(Editor editor, Work work) {
        Thread.ofVirtual().name("clojure-jack-in").start(() -> {
            try {
                work.run();
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> editor.status("Jack-in: " + failure.getMessage()));
            }
        });
    }

    private static boolean current(Editor editor, Buffer buffer, ClojureRuntime runtime) {
        return editor.getBuffer() == buffer && ClojureExtension.runtime() == runtime;
    }

    /** Stops the project's editor-owned server and starts the same target again, as a new connection. */
    public static void restart() {
        Editor editor = Editor.currentEditor();
        ClojureRuntime runtime = ClojureExtension.runtime();
        String key = ClojureCommands.projectKeyFor(editor).orElse(null);
        var plan = key == null || runtime == null ? null : runtime.ownedPlan(key).orElse(null);
        if (plan == null) {
            editor.status("Restart needs a runtime started with cljJackIn; a server j did not start is never restarted");
            return;
        }
        start(editor, runtime, key, plan);
    }

    private static void start(Editor editor, ClojureRuntime runtime, String key, ClojureLaunchPlan plan) {
        java.util.concurrent.CompletionStage<NreplSession> launching;
        try {
            launching = runtime.launch(plan, READY_TIMEOUT);
        } catch (IllegalStateException closed) {
            editor.status("Jack-in: " + closed.getMessage());
            return;
        }
        editor.status("Starting " + plan.target() + " for " + key + " (cljShowProcess shows its output)");
        launching.whenComplete((session, failure) -> SwingUtilities.invokeLater(() -> {
            if (runtime.ownedPlan(key).orElse(null) != plan)
                return;
            if (failure == null) {
                if (runtime.isCurrent(key, session))
                    editor.status("Connected to " + session.endpoint().host() + ":" + session.endpoint().port()
                            + " [" + session.dialect(NreplSession.Role.USER).label() + "]");
                return;
            }
            Throwable cause = failure;
            while (cause.getCause() != null && !(cause instanceof IOException))
                cause = cause.getCause();
            if (!(cause instanceof CancellationException))
                editor.status("Jack-in failed: " + firstLine(cause.getMessage()) + " (cljShowProcess for details)");
        }));
    }

    private static String firstLine(String message) {
        if (message == null)
            return "";
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }

    public static void showProcess() {
        Editor editor = Editor.currentEditor();
        ClojureRuntime runtime = ClojureExtension.runtime();
        var console = runtime == null ? null
                : ClojureCommands.projectKeyFor(editor).flatMap(runtime::processConsole).orElse(null);
        if (console == null) {
            editor.status("No runtime started by j for this buffer's project");
            return;
        }
        if (!Editor.getBufferList().contains(console))
            console.relink();
        editor.show(console);
    }
}
