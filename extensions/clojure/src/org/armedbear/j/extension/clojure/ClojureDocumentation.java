/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.OutputBuffer;
import org.armedbear.j.Position;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureReader;
import org.armedbear.j.mode.clojure.ClojureTokenRole;

/** One explicit lookup at a time. Only the invoking editor may display its result. */
public final class ClojureDocumentation {
    private ClojureDocumentation() {}

    public static void show() { show(Editor.currentEditor()); }

    private record Input(String text, int offset, Map<String, String> context) {}
    private record Result(ClojureCompletionContext.Target target, String text, Throwable error) {}

    public static void show(Editor editor) {
        if (editor == null)
            return;
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> show(editor));
            return;
        }
        var display = editor.getDisplay();
        if (display.getClientProperty(ClojureDocumentation.class) instanceof CancellationToken.Source previous)
            previous.cancel();
        Buffer buffer = editor.getBuffer();
        Position caret = editor.getDotCopy();
        if (caret == null)
            return;
        long revision = buffer.getTextRevision();
        var mode = buffer.getMode();
        Input input;
        if (buffer instanceof ClojureReplBuffer repl) {
            var prompt = repl.promptLine();
            if (!repl.hasLiveInput() || repl.inputMode() != ClojureReplBuffer.InputMode.CODE || prompt == null
                    || caret.getLine() == prompt && caret.getOffset() < repl.promptOrigin()) {
                editor.status("Documentation is available only in live REPL code");
                return;
            }
            int offset = caret.getOffset() - repl.promptOrigin();
            for (var line = caret.getLine(); line != prompt;) {
                line = line.previous();
                if (line == null) {
                    editor.status("Documentation is available only in live REPL code");
                    return;
                }
                offset += line.length() + 1;
            }
            input = new Input(repl.currentInputSource(), offset, ClojureCompletionContext.replContext(repl));
        } else if (mode instanceof ClojureMode) {
            var file = buffer.getFile();
            if (file == null || file.isRemote() || file.getName().toLowerCase(Locale.ROOT).endsWith(".cljs")) {
                editor.status("Runtime documentation requires a local JVM Clojure source file");
                return;
            }
            input = new Input(buffer.getText(), buffer.getAbsoluteOffset(caret), ClojureCompletionContext.sourceContext(file.canonicalPath()));
        } else {
            editor.status("cljDoc requires Clojure source or live REPL code");
            return;
        }
        var token = new CancellationToken.Source();
        display.putClientProperty(ClojureDocumentation.class, token);
        java.util.function.BooleanSupplier current = () -> Editor.currentEditor() == editor && editor.getBuffer() == buffer
                && buffer.getMode() == mode && buffer.getTextRevision() == revision && caret.equals(editor.getDot())
                && (!(buffer instanceof ClojureReplBuffer repl) || repl.hasLiveInput() && repl.inputMode() == ClojureReplBuffer.InputMode.CODE);
        Consumer<Editor> watcher = ignored -> { if (!current.getAsBoolean()) token.cancel(); };
        Editor.registerViewWatcher(watcher);
        CompletionCommands.computeAsync(() -> lookup(input, token), token).thenCompose(stage -> stage)
                .whenComplete((result, failure) -> SwingUtilities.invokeLater(() -> {
                    Editor.unregisterViewWatcher(watcher);
                    if (display.getClientProperty(ClojureDocumentation.class) != token)
                        return;
                    display.putClientProperty(ClojureDocumentation.class, null);
                    if (token.isCancelled() || !current.getAsBoolean() || result != null && !result.target().isCurrent())
                        return;
                    Throwable error = failure == null ? result.error() : failure;
                    while (error instanceof CompletionException && error.getCause() != null)
                        error = error.getCause();
                    if (error instanceof NreplSession.MissingCompletionNamespace)
                        editor.status(error.getMessage() + "; use cljInitializeNamespace");
                    else if (error != null) {
                        if (!(error instanceof CancellationException))
                            editor.status(error.getMessage() == null ? "Documentation lookup failed" : error.getMessage());
                    } else {
                        OutputBuffer help = OutputBuffer.getOutputBuffer(result.text());
                        help.setTitle("Clojure Documentation");
                        help.setParentBuffer(buffer);
                        editor.show(help);
                    }
                }));
    }

    private static CompletionStage<Result> lookup(Input input, CancellationToken token) {
        token.throwIfCancelled();
        var index = ClojureReader.parse(input.text());
        var symbol = index.tokenAt(input.offset());
        if (input.offset() == input.text().length()
                || input.offset() >= 0 && input.text().charAt(input.offset()) == '\n')
            symbol = index.tokenEndingAt(input.offset());
        if (symbol == null || symbol.isInvalid() || symbol.isDiscarded()
                || symbol.role() != ClojureTokenRole.SYMBOL && symbol.role() != ClojureTokenRole.QUALIFIED_SYMBOL)
            throw new CompletionCommands.Unavailable("No Clojure symbol under the caret");
        for (var form = index.formAt(symbol.start()); form != null; form = form.parent())
            if (form.isDiscarded())
                throw new CompletionCommands.Unavailable("No Clojure symbol under the caret");
        var target = ClojureCompletionContext.resolve(input.context(), index, input.offset());
        if (target == null)
            throw new CompletionCommands.Unavailable("Documentation requires a connected Clojure session and a known namespace");
        return target.session().documentation(target.toolingId(), target.namespace(), symbol.text(), token)
                .handle((text, error) -> new Result(target, text, error));
    }
}
