/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.armedbear.j.Buffer;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.Position;
import org.armedbear.j.mode.clojure.ClojureCallHead;
import org.armedbear.j.mode.clojure.ClojureMode;

/** Only the active view owns a debounce timer, query and status hint. State lives on the EDT. */
final class ClojureEldoc implements Buffer.Follower {
    private static volatile ClojureEldoc active;
    private final ClojureRuntime runtime;
    private final Timer timer = new Timer(300, ignored -> query());
    private final Consumer<Editor> watcher = ignored -> refresh(false);
    private Editor editor;
    private Buffer buffer;
    private Position caret;
    private long revision;
    private CancellationToken.Source pending;
    private Hint last;
    private boolean shown;

    private record Hint(ClojureCompletionContext.Target target, String name, String signature) {}

    private ClojureEldoc(ClojureRuntime runtime) {
        this.runtime = runtime;
        timer.setRepeats(false);
    }

    static void install(ClojureRuntime runtime) {
        SwingUtilities.invokeLater(() -> {
            if (ClojureExtension.runtime() != runtime)
                return;
            if (active != null)
                active.detach();
            active = new ClojureEldoc(runtime);
            Editor.registerViewWatcher(active.watcher);
            active.refresh(false);
        });
    }

    static void remove(ClojureRuntime runtime) {
        SwingUtilities.invokeLater(() -> {
            if (active != null && active.runtime == runtime) {
                active.detach();
                active = null;
            }
        });
    }

    static void routeChanged(ClojureRuntime runtime) {
        ClojureEldoc current = active;
        if (current == null || current.runtime != runtime)
            return;
        SwingUtilities.invokeLater(() -> {
            if (active != null && active.runtime == runtime
                    && (active.pending != null || active.last == null || !active.last.target().isCurrent()))
                active.refresh(true);
        });
    }

    private void detach() {
        Editor.unregisterViewWatcher(watcher);
        cancel();
        follow(null);
    }

    private void cancel() {
        timer.stop();
        if (pending != null) {
            pending.cancel();
            pending = null;
        }
        if (shown) {
            if (editor.getStatusBar() != null)
                editor.getStatusBar().setContextHint(null);
            shown = false;
        }
    }

    private void follow(Buffer next) {
        if (buffer != next) {
            if (buffer != null)
                buffer.removeFollower(this);
            buffer = next;
            if (buffer != null)
                buffer.addFollower(this);
            last = null;
        }
    }

    @Override public void textChanged() { SwingUtilities.invokeLater(() -> refresh(false)); }
    @Override public void vcsChecked() {}

    private void refresh(boolean reroute) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> refresh(reroute));
            return;
        }
        if (this != active)
            return;
        Editor now = Editor.currentEditor();
        Buffer next = now == null || now.getStatusBar() == null || now.getMark() != null
                || now.getDot() == null || !runtime.hasConnections() ? null : now.getBuffer();
        if (next != null && !(next.getMode() instanceof ClojureMode)
                && !(next instanceof ClojureReplBuffer repl && repl.hasLiveInput() && repl.inputMode() == ClojureReplBuffer.InputMode.CODE))
            next = null;
        if (!reroute && editor == now && buffer == next && (next == null
                || revision == next.getTextRevision() && caret.equals(now.getDot())))
            return;
        cancel();
        follow(next);
        editor = now;
        if (next != null) {
            if (reroute || revision != next.getTextRevision())
                last = null;
            revision = next.getTextRevision();
            caret = now.getDotCopy();
            timer.restart();
        } else {
            caret = null;
        }
    }

    private boolean current() {
        return active == this && buffer != null && Editor.currentEditor() == editor && editor.getBuffer() == buffer && editor.getMark() == null
                && revision == buffer.getTextRevision() && caret.equals(editor.getDot())
                && (buffer.getMode() instanceof ClojureMode || buffer instanceof ClojureReplBuffer repl
                    && repl.hasLiveInput() && repl.inputMode() == ClojureReplBuffer.InputMode.CODE);
    }

    private void query() {
        if (!current())
            return;
        var input = ClojureToolingInput.capture(buffer, caret, null);
        if (input == null)
            return;
        var token = new CancellationToken.Source();
        pending = token;
        Hint cached = last;
        CompletionCommands.computeAsync(() -> {
            var index = input.index();
            String name = ClojureCallHead.at(index, input.offset());
            var target = name == null ? null : ClojureCompletionContext.resolve(input.context(), index, input.offset());
            if (target == null)
                return CompletableFuture.<Hint>completedStage(null);
            if (cached != null && cached.name().equals(name) && cached.target().equals(target))
                return CompletableFuture.completedStage(cached);
            return target.session().signature(target.toolingId(), target.namespace(), name, token)
                    .thenApply(text -> new Hint(target, name, text));
        }, token).thenCompose(stage -> stage).whenComplete((hint, error) -> SwingUtilities.invokeLater(() -> {
            if (pending != token)
                return;
            pending = null;
            if (error != null || hint == null || !current() || !hint.target().isCurrent())
                return;
            last = hint;
            if (!hint.signature().isBlank()) {
                editor.getStatusBar().setContextHint(hint.signature());
                shown = true;
            }
        }));
    }
}
