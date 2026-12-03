/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.awt.event.MouseEvent;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.Expression;
import org.armedbear.j.FollowLink;
import org.armedbear.j.Position;
import org.armedbear.j.TagCommands;
import org.armedbear.j.TextLink;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureToken;
import org.armedbear.j.mode.clojure.ClojureTokenRole;

/**
 * Go to definition: where the connected runtime says a var is defined, else
 * the tags. For hover links the runtime's answers are kept per buffer text
 * revision and session route, so a link shows without touching the socket;
 * hovering over a symbol not asked about yet only starts a lookup in the
 * background. Following a link asks the runtime again, so a reload that
 * moved the definition is never followed to its old line.
 */
public final class ClojureDefinitions {
    private ClojureDefinitions() {}

    // How long a symbol the runtime could not place stays unasked: an eval
    // or load can define it without changing this buffer's text.
    private static final long MISSING_NANOS = TimeUnit.SECONDS.toNanos(10);

    /** A symbol's place in a buffer: its line number and the column it starts at. */
    private record Key(int line, int start) {}

    private record Link(ClojureCompletionContext.Target route, TextLink link) {}

    /** What hover lookups found for one revision of a buffer. EDT only. */
    private static final class Cached {
        final long revision;
        final Map<Key, Link> links = new HashMap<>();
        final Map<Key, Long> missing = new HashMap<>();
        Key pending;
        CancellationToken.Source token;

        Cached(long revision) {
            this.revision = revision;
        }
    }

    // Weak: a closed buffer's answers go with it.
    private static final Map<Buffer, Cached> CACHE = new WeakHashMap<>();

    private record Found(ClojureCompletionContext.Target route, NreplSession.Definition definition, String target) {}

    /**
     * A definition link for the symbol starting at start, named name, if a
     * lookup for this revision and a still current route placed it; null
     * otherwise, after starting that lookup in the background. Never blocks.
     */
    public static TextLink cachedLink(Editor editor, Position start, String name) {
        if (!SwingUtilities.isEventDispatchThread())
            return null;
        Buffer buffer = editor.getBuffer();
        Cached cached = CACHE.get(buffer);
        if (cached == null || cached.revision != buffer.getTextRevision()) {
            if (cached != null && cached.token != null)
                cached.token.cancel();
            cached = new Cached(buffer.getTextRevision());
            CACHE.put(buffer, cached);
        }
        Key key = new Key(start.getLine().lineNumber(), start.getOffset());
        Link link = cached.links.get(key);
        if (link != null) {
            if (link.route().isCurrent())
                return link.link();
            cached.links.remove(key);
        }
        Long until = cached.missing.get(key);
        if (until != null && until - System.nanoTime() > 0 || key.equals(cached.pending))
            return null;
        background(buffer, cached, new Position(start), key, name);
        return null;
    }

    private static void background(Buffer buffer, Cached cached, Position start, Key key, String name) {
        var input = ClojureToolingInput.capture(buffer, start, null);
        if (input == null)
            return;
        if (cached.token != null)
            cached.token.cancel();
        var token = new CancellationToken.Source();
        cached.pending = key;
        cached.token = token;
        CompletionCommands.computeAsync(() -> resolve(input, name, token), token).thenCompose(stage -> stage)
                .whenComplete((found, failure) -> SwingUtilities.invokeLater(() -> {
                    if (cached.token == token) {
                        cached.pending = null;
                        cached.token = null;
                    }
                    if (token.isCancelled() || CACHE.get(buffer) != cached || buffer.getTextRevision() != cached.revision)
                        return;
                    if (found != null && found.route().isCurrent() && !declaredHere(buffer, key, found.target()))
                        cached.links.put(key, new Link(found.route(),
                                TextLink.definition(name, start.getOffset(), start.getOffset() + name.length())));
                    else if (found != null || ClojureDocumentation.unwrap(failure) instanceof CompletionCommands.Unavailable)
                        cached.missing.put(key, System.nanoTime() + MISSING_NANOS);
                }));
    }

    // A name at its own definition links nowhere, as the tags' links don't.
    private static boolean declaredHere(Buffer buffer, Key key, String target) {
        File file = buffer.getFile();
        return file != null && FollowLink.fileTarget(file, "L" + (key.line() + 1)).equals(target);
    }

    /** cljFollowLink, for the current editor. */
    public static void followLink() {
        followLink(Editor.currentEditor());
    }

    /** cljGoToDefinition, for the current editor. */
    public static void goTo() {
        goTo(Editor.currentEditor());
    }

    /**
     * cljFollowLink, Ctrl+click in Clojure buffers: a link as followLink
     * follows it, else the definition of the symbol clicked, which the
     * runtime need not have placed for a hover yet.
     */
    public static void followLink(Editor editor) {
        if (editor == null)
            return;
        if (editor.getDispatcher().getLastEvent() instanceof MouseEvent click)
            editor.mouseMoveDotToPoint(click);
        if (editor.getDot() == null)
            return;
        if (editor.getBuffer().getLinkAt(editor, editor.getDot()) != null)
            FollowLink.followLink();
        else if (ClojureMode.isSymbolAt(editor.getDot()))
            goTo(editor);
        else
            editor.status("No link here");
    }

    /**
     * cljGoToDefinition and the Clojure modes' findDefinitionAtDot: the
     * runtime's location for the symbol at the caret, else the tags'.
     */
    public static void goTo(Editor editor) {
        if (editor == null)
            return;
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> goTo(editor));
            return;
        }
        var display = editor.getDisplay();
        if (display.getClientProperty(ClojureDefinitions.class) instanceof CancellationToken.Source previous)
            previous.cancel();
        Buffer buffer = editor.getBuffer();
        Position caret = editor.getDotCopy();
        if (caret == null)
            return;
        var input = ClojureToolingInput.capture(buffer, caret, null);
        if (input == null) {
            // The REPL's transcript has no tags to fall back on.
            if (buffer.getMode().isTaggable())
                TagCommands.findDefinitionAtDot(editor);
            else
                editor.status(buffer instanceof ClojureReplBuffer ? "Definitions are found in live REPL code"
                        : "No definition here");
            return;
        }
        long revision = buffer.getTextRevision();
        var mode = buffer.getMode();
        var token = new CancellationToken.Source();
        display.putClientProperty(ClojureDefinitions.class, token);
        BooleanSupplier current = () -> Editor.currentEditor() == editor && editor.getBuffer() == buffer
                && buffer.getMode() == mode && buffer.getTextRevision() == revision && caret.equals(editor.getDot());
        Consumer<Editor> watcher = ignored -> {
            if (!current.getAsBoolean())
                token.cancel();
        };
        Editor.registerViewWatcher(watcher);
        CompletionCommands.computeAsync(() -> resolve(input, null, token), token).thenCompose(stage -> stage)
                .whenComplete((found, failure) -> SwingUtilities.invokeLater(() -> {
                    Editor.unregisterViewWatcher(watcher);
                    if (display.getClientProperty(ClojureDefinitions.class) != token)
                        return;
                    display.putClientProperty(ClojureDefinitions.class, null);
                    if (token.isCancelled() || !current.getAsBoolean())
                        return;
                    if (found != null && found.route().isCurrent()) {
                        FollowLink.follow(editor, found.target());
                        return;
                    }
                    Throwable error = ClojureDocumentation.unwrap(failure);
                    if (found != null || error instanceof CancellationException)
                        return;
                    // The tags may know a name the runtime cannot place.
                    if (tagged(editor))
                        TagCommands.findDefinitionAtDot(editor);
                    else if (error instanceof NreplSession.MissingCompletionNamespace)
                        editor.status(error.getMessage() + "; use cljInitializeNamespace");
                    else
                        editor.status(error == null || error.getMessage() == null ? "Definition lookup failed"
                                : error.getMessage());
                }));
    }

    // Whether the tags know the name findDefinitionAtDot would read at the caret.
    private static boolean tagged(Editor editor) {
        Expression name = editor.getMode().getExpressionAtDot(editor, true);
        if (name == null)
            return false;
        var tags = TagCommands.findMatchingTags(editor.getBuffer(), name);
        return tags != null && !tags.isEmpty();
    }

    /**
     * The symbol at the input's offset, its route, and where the runtime says
     * it is defined. name, when given, must be the token's text: a hover asks
     * about what it would underline.
     */
    private static CompletionStage<Found> resolve(ClojureToolingInput input, String name, CancellationToken token) {
        token.throwIfCancelled();
        var index = input.index();
        if (input.offset() < 0 || input.offset() > index.length())
            throw new CompletionCommands.Unavailable("No Clojure symbol under the caret");
        var symbol = input.offset() == index.length() || index.source().charAt(input.offset()) == '\n'
                ? index.tokenEndingAt(input.offset()) : index.tokenAt(input.offset());
        // A caret just after a symbol, as in (helper|), means that symbol, as the tags read it.
        if (name == null && !isSymbol(symbol) && isSymbol(index.tokenEndingAt(input.offset())))
            symbol = index.tokenEndingAt(input.offset());
        if (!isSymbol(symbol) || name != null && !name.equals(symbol.text()))
            throw new CompletionCommands.Unavailable("No Clojure symbol under the caret");
        for (var form = index.formAt(symbol.start()); form != null; form = form.parent())
            if (form.isDiscarded())
                throw new CompletionCommands.Unavailable("No Clojure symbol under the caret");
        var route = ClojureCompletionContext.resolve(input.context(), index, input.offset());
        if (route == null)
            throw new CompletionCommands.Unavailable(
                    "Definition lookup requires a connected Clojure session and a known namespace");
        return route.session().definition(route.toolingId(), route.namespace(), symbol.text(), token)
                .thenApply(definition -> {
                    token.throwIfCancelled();
                    String target = target(definition.file(), definition.line());
                    if (target == null)
                        throw new CompletionCommands.Unavailable(
                                "No source file for " + definition.name() + ": " + definition.file());
                    return new Found(route, definition, target);
                });
    }

    private static boolean isSymbol(ClojureToken token) {
        return token != null && !token.isInvalid() && !token.isDiscarded()
                && (token.role() == ClojureTokenRole.SYMBOL || token.role() == ClojureTokenRole.QUALIFIED_SYMBOL);
    }

    /**
     * A followLink target for a definition's file and line: a path, a file:
     * URL or a jar: URL, as io/resource gives them. Null for what names no
     * file here, as NO_SOURCE_PATH or a classpath-relative name.
     */
    static String target(String file, int line) {
        String anchor = line > 0 ? "L" + line : null;
        String path = file;
        if (file.startsWith("jar:") || file.startsWith("file:")) {
            try {
                path = new URI(file).getSchemeSpecificPart();
            }
            catch (URISyntaxException e) {
                path = file.substring(file.indexOf(':') + 1);
            }
        }
        if (file.startsWith("jar:")) {
            int bang = path.lastIndexOf("!/");
            if (bang < 0 || !path.startsWith("file:"))
                return null;
            Path archive = local(path.substring("file:".length(), bang));
            return archive == null ? null
                    : FollowLink.jarTarget(File.getInstance(archive.toString()), path.substring(bang + 2), anchor);
        }
        Path local = local(path);
        return local == null ? null : FollowLink.fileTarget(File.getInstance(local.toString()), anchor);
    }

    // An absolute local path, without a file URL's "//" authority; null for a relative name.
    private static Path local(String path) {
        if (path.startsWith("//")) {
            int slash = path.indexOf('/', 2);
            if (slash < 0)
                return null;
            path = path.substring(slash);
        }
        try {
            Path p = Path.of(path);
            return p.isAbsolute() ? p : null;
        }
        catch (RuntimeException e) {
            return null;
        }
    }
}
