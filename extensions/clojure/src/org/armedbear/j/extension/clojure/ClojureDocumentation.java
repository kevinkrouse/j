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
import org.armedbear.j.DocLinks;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.JDKHelp;
import org.armedbear.j.JdkDocs;
import org.armedbear.j.Position;
import org.armedbear.j.mode.clojure.ClojureIndex;
import org.armedbear.j.mode.clojure.ClojureTokenRole;

/** One explicit lookup at a time. Only the invoking editor may display its result. */
public final class ClojureDocumentation {
    private ClojureDocumentation() {}

    public static void show() { show(Editor.currentEditor()); }

    private record Result(ClojureCompletionContext.Target target, Described described, Throwable error) {}

    /** Markdown plus its lookup namespace, or the JDK page for a full Java lookup. */
    record Described(String text, String name, File javadoc, String anchor) {}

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
        Described plain = new Described(doc.markdown(), doc.name(), null, null);
        if (doc.name() == null || !ClojureDocs.enabled())
            return CompletableFuture.completedStage(plain);
        // Community docs are supplemental: without them, show the server's.
        return ClojureDocs.index().handle((index, failure) -> index == null ? plain
                : new Described(ClojureDocs.append(plain.text(), index.get(doc.name()), full), doc.name(), null, null));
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
                    String text = JdkDocs.markdown(page, member);
                    if (text == null)
                        throw new CompletionCommands.Unavailable("No JDK documentation for " + name);
                    return new Described(text, null, page, member == null ? null : JdkDocs.anchor(page, member));
                });
    }

    static Throwable unwrap(Throwable failure) {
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
        CompletionCommands.computeAsync(() -> lookup(input, true, token), token).thenCompose(stage -> stage)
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
                        editor.show(new ClojureDocBuffer(buffer, result.target(), result.described()));
                    }
                }));
    }

    /** Same lookup as cljDoc, using the shorter completion-preview form. */
    public static CompletionStage<String> quick(Editor editor, CancellationToken token) {
        var input = capture(editor);
        return CompletionCommands.computeAsync(() -> lookup(input, false, token), token).thenCompose(stage -> stage)
                .thenApply(result -> {
                    if (!result.target().isCurrent())
                        throw new CancellationException();
                    if (result.error() != null)
                        throw new CompletionException(unwrap(result.error()));
                    return result.described().text();
                });
    }

    private static ClojureToolingInput capture(Editor editor) {
        return ClojureToolingInput.capture(editor.getBuffer(), editor.getDot(), message -> {
            throw new CompletionCommands.Unavailable(message);
        });
    }

    /** Links from a popup stay on the captured source/REPL connection. */
    public static CompletionStage<String> linked(Editor editor, String link, CancellationToken token) {
        if (!link.startsWith("clj:"))
            return null;
        try {
            var input = capture(editor);
            return CompletionCommands.computeAsync(() -> target(input), token)
                    .thenCompose(route -> linked(route, link, false, token)).thenApply(Described::text);
        } catch (CompletionCommands.Unavailable e) {
            return CompletableFuture.failedStage(e);
        }
    }

    static CompletionStage<Described> linked(ClojureCompletionContext.Target route, String link, boolean full,
            CancellationToken token) {
        if (!route.isCurrent())
            return CompletableFuture.failedStage(new CompletionCommands.Unavailable("Clojure session is no longer current"));
        int separator = link.indexOf('#', 4);
        String symbol = DocLinks.decodeField(link.substring(4, separator < 0 ? link.length() : separator));
        var context = separator < 0 ? route : new ClojureCompletionContext.Target(route.project(), route.session(),
                DocLinks.decodeField(link.substring(separator + 1)), route.toolingId(), false);
        return describe(context, symbol, full, token).thenApply(described -> {
            token.throwIfCancelled();
            if (!route.isCurrent())
                throw new CancellationException();
            return described;
        });
    }

    private static CompletionStage<Result> lookup(ClojureToolingInput input, boolean full, CancellationToken token) {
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
        var target = target(input, index);
        return describe(target, symbol.text(), full, token).handle((described, error) -> new Result(target, described, error));
    }

    private static ClojureCompletionContext.Target target(ClojureToolingInput input) {
        return target(input, input.index());
    }

    private static ClojureCompletionContext.Target target(ClojureToolingInput input, ClojureIndex index) {
        var target = ClojureCompletionContext.resolve(input.context(), index, input.offset());
        if (target == null)
            throw new CompletionCommands.Unavailable("Documentation requires a connected Clojure session and a known namespace");
        return target;
    }
}
