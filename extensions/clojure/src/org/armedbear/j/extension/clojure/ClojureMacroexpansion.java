/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.OutputBuffer;
import org.armedbear.j.mode.clojure.ClojureForm;
import org.armedbear.j.mode.clojure.ClojureIndex;
import org.armedbear.j.mode.clojure.ClojureMode;

/** Explicit macro expansion on the tooling session. The selected form is never submitted as an eval. */
public final class ClojureMacroexpansion {
    private ClojureMacroexpansion() {}

    public static void expandOnce() { expand(true); }
    public static void expand() { expand(false); }

    static String formAtPoint(ClojureIndex index, int offset) {
        ClojureForm form = index.formAt(offset);
        // Just after a closer, prefer the list that ended there unless a new form begins here.
        if (offset > 0 && (form == null || form.start() != offset)) {
            var previous = index.formAt(offset - 1);
            if (previous != null && previous.end() == offset && previous.delimiter() == '(')
                form = previous;
        }
        var token = index.tokenAt(offset);
        if (token != null && token.isDiscarded())
            throw new IllegalArgumentException("Cannot expand discarded code");
        for (; form != null && form.open() != null; form = form.parent()) {
            if (form.isDiscarded() || form.isMetadataDescriptor())
                throw new IllegalArgumentException("Cannot expand discarded code or metadata");
            if (form.delimiter() == '(') {
                if (!form.isComplete())
                    throw new IllegalArgumentException("The list at point is incomplete");
                return form.text();
            }
        }
        throw new IllegalArgumentException("Place the caret in a Clojure list to expand it");
    }

    private static void expand(boolean once) {
        Editor editor = Editor.currentEditor();
        var buffer = editor.getBuffer();
        var caret = editor.getDotCopy();
        if (caret == null)
            return;
        var input = ClojureToolingInput.capture(buffer, caret, null);
        if (input == null) {
            editor.status("Macroexpansion requires connected JVM Clojure source or live REPL code");
            return;
        }
        var display = editor.getDisplay();
        if (display.getClientProperty(ClojureMacroexpansion.class) instanceof CancellationToken.Source previous)
            previous.cancel();
        var token = new CancellationToken.Source();
        display.putClientProperty(ClojureMacroexpansion.class, token);
        var revision = buffer.getTextRevision();
        BooleanSupplier current = () -> Editor.currentEditor() == editor && editor.getBuffer() == buffer
                && buffer.getTextRevision() == revision;
        // Leaving the buffer or editing it interrupts the request, so an
        // expansion that never ends cannot hold the tooling session.
        Consumer<Editor> watcher = ignored -> { if (!current.getAsBoolean()) token.cancel(); };
        Editor.registerViewWatcher(watcher);
        editor.status("Expanding macro ...");
        CompletionCommands.computeAsync(() -> {
            var index = input.index();
            String form = formAtPoint(index, input.offset());
            var target = ClojureCompletionContext.resolve(input.context(), index, input.offset());
            if (target == null)
                throw new IllegalStateException("Macroexpansion requires a connected CLJ tooling session and a known namespace");
            token.throwIfCancelled();
            return target.session().macroexpand(target.toolingId(), target.namespace(), form, once, token)
                    .thenApply(text -> new Expansion(target, text));
        }, token).thenCompose(stage -> stage).whenComplete((result, failure) -> SwingUtilities.invokeLater(() -> {
            Editor.unregisterViewWatcher(watcher);
            if (display.getClientProperty(ClojureMacroexpansion.class) != token)
                return;
            display.putClientProperty(ClojureMacroexpansion.class, null);
            if (token.isCancelled() || !current.getAsBoolean())
                return;
            if (failure != null) {
                editor.status("Macroexpansion: " + ClojureDocumentation.unwrap(failure).getMessage());
                return;
            }
            var runtime = ClojureExtension.runtime();
            if (runtime == null || !runtime.isCurrent(result.target().project(), result.target().session()))
                return;
            var popup = OutputBuffer.getOutputBuffer(result.text());
            popup.setMode(ClojureMode.getMode());
            popup.setTitle(once ? "Macroexpand-1" : "Macroexpand");
            popup.setParentBuffer(buffer);
            editor.show(popup);
        }));
    }

    private record Expansion(ClojureCompletionContext.Target target, String text) {}
}
