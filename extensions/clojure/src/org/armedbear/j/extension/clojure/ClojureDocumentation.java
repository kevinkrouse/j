/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.JDKHelp;
import org.armedbear.j.JdkDocs;
import org.armedbear.j.OutputBuffer;
import org.armedbear.j.Position;
import org.armedbear.j.mode.clojure.ClojureTokenRole;

/** One explicit lookup at a time. Only the invoking editor may display its result. */
public final class ClojureDocumentation {
    private ClojureDocumentation() {}

    public static void show() { show(Editor.currentEditor()); }

    private record Result(ClojureCompletionContext.Target target, Described described, Throwable error) {}

    /** Text to show; a JDK page and its member anchor when the symbol names Java. */
    record Described(String text, File javadoc, String anchor) {}

    /**
     * Documentation for symbol in target's namespace: the server's, with
     * clojuredocs.org's examples when enabled, else, for a Java class or
     * member, the JDK documentation page. full shows every example.
     */
    static CompletionStage<Described> describe(ClojureCompletionContext.Target target, String symbol, boolean full,
            CancellationToken token) {
        return target.session().documentation(target.toolingId(), target.namespace(), symbol, token)
                .handle((doc, failure) -> {
                    Throwable cause = unwrap(failure);
                    if (doc != null)
                        return withClojureDocs(doc, full);
                    if (cause instanceof CompletionCommands.Unavailable unavailable)
                        return java(target, symbol, token, unavailable);
                    return CompletableFuture.<Described>failedStage(cause);
                })
                .thenCompose(stage -> stage);
    }

    private static CompletionStage<Described> withClojureDocs(NreplSession.Documentation doc, boolean full) {
        Described plain = new Described(doc.text(), null, null);
        if (doc.name() == null || !ClojureDocs.enabled())
            return CompletableFuture.completedStage(plain);
        // Community docs are supplemental: without them, show the server's.
        return ClojureDocs.index().handle((index, failure) -> index == null ? plain
                : new Described(ClojureDocs.append(doc.text(), index.get(doc.name()), full), null, null));
    }

    private static CompletionStage<Described> java(ClojureCompletionContext.Target target, String symbol,
            CancellationToken token, CompletionCommands.Unavailable missing) {
        String name = symbol.endsWith(".") ? symbol.substring(0, symbol.length() - 1) : symbol;
        int slash = name.indexOf('/');
        if (name.isEmpty() || name.startsWith(".") || slash == 0 || slash == name.length() - 1)
            return CompletableFuture.failedStage(missing);
        String className = slash < 0 ? name : name.substring(0, slash);
        String member = slash < 0 ? null : name.substring(slash + 1);
        return target.session().javaClass(target.toolingId(), target.namespace(), className, token)
                .thenApplyAsync(found -> {
                    token.throwIfCancelled();
                    if (found == null)
                        throw missing;
                    File page = JdkDocs.find(found.name(), found.javaVersion());
                    if (page == null)
                        throw new CompletionCommands.Unavailable("No JDK documentation for " + found.name()
                                + "; set jdkDocPath or run generateJdkDocs");
                    String text = JdkDocs.summary(page, found.name(), member);
                    if (text == null)
                        throw new CompletionCommands.Unavailable("No JDK documentation for " + name);
                    return new Described(text, page, member == null ? null : JdkDocs.anchor(page, member));
                });
    }

    private static Throwable unwrap(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null)
            failure = failure.getCause();
        return failure;
    }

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
        var input = ClojureToolingInput.capture(buffer, caret, editor::status);
        if (input == null)
            return;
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
                    Throwable error = unwrap(failure == null ? result.error() : failure);
                    if (error instanceof NreplSession.MissingCompletionNamespace)
                        editor.status(error.getMessage() + "; use cljInitializeNamespace");
                    else if (error != null) {
                        if (!(error instanceof CancellationException))
                            editor.status(error.getMessage() == null ? "Documentation lookup failed" : error.getMessage());
                    } else if (result.described().javadoc() != null) {
                        JDKHelp.show(editor, result.described().javadoc(), result.described().anchor());
                    } else {
                        OutputBuffer help = OutputBuffer.getOutputBuffer(result.described().text());
                        help.setTitle("Clojure Documentation");
                        help.setParentBuffer(buffer);
                        editor.show(help);
                    }
                }));
    }

    private static CompletionStage<Result> lookup(ClojureToolingInput input, CancellationToken token) {
        token.throwIfCancelled();
        var index = input.index();
        if (input.offset() < 0 || input.offset() > index.length())
            throw new CompletionCommands.Unavailable("No Clojure symbol under the caret");
        var symbol = input.offset() == index.length() || index.source().charAt(input.offset()) == '\n'
                ? index.tokenEndingAt(input.offset()) : index.tokenAt(input.offset());
        if (symbol == null || symbol.isInvalid() || symbol.isDiscarded()
                || symbol.role() != ClojureTokenRole.SYMBOL && symbol.role() != ClojureTokenRole.QUALIFIED_SYMBOL)
            throw new CompletionCommands.Unavailable("No Clojure symbol under the caret");
        for (var form = index.formAt(symbol.start()); form != null; form = form.parent())
            if (form.isDiscarded())
                throw new CompletionCommands.Unavailable("No Clojure symbol under the caret");
        var target = ClojureCompletionContext.resolve(input.context(), index, input.offset());
        if (target == null)
            throw new CompletionCommands.Unavailable("Documentation requires a connected Clojure session and a known namespace");
        return describe(target, symbol.text(), true, token).handle((described, error) -> new Result(target, described, error));
    }
}
