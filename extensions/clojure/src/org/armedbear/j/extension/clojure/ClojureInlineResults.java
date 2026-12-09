/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.Line;
import org.armedbear.j.VirtualText;
import org.armedbear.j.mode.clojure.ClojureMode;

/**
 * Shows the value of an explicitly evaluated form at the end of its last
 * line, as {@code => 42} end-of-line virtual text (Calva's inline results).
 * The buffer's text is never touched.
 *
 * <p>A reply is placed only while the buffer still has the text revision
 * captured with the form, so a reply arriving after an edit, undo or reload
 * is dropped. A buffer follower clears the annotation on every text change,
 * and the next evaluation in the buffer replaces it.
 *
 * <p>The follower is attached on a buffer's first result, pruned by a view
 * watcher once the buffer leaves the buffer list, and removed with the
 * watcher on extension shutdown. State is keyed weakly by buffer and holds
 * it weakly, so a closed buffer can be collected.
 */
final class ClojureInlineResults {
    /** The buffer's {@link org.armedbear.j.VirtualTextLayer} owner for these annotations. */
    static final String OWNER = "inlineEvalResults";

    private static final Map<Buffer, State> STATES = new WeakHashMap<>();
    private static final Consumer<Editor> PRUNE = ignored -> prune();
    private static boolean watching;

    private ClojureInlineResults() {}

    /**
     * Places {@code => value} on the last line of the evaluated form, if the
     * buffer still holds the text it was captured from. Called on the EDT.
     */
    static void publish(ClojureSourceCapture.Captured source, String value) {
        if (!ClojureMode.inlineEvalResults())
            return;
        String text = source.source();
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1)))
            end--;
        if (end == 0)
            return;
        // A region may end in blank lines; the value belongs after the form's last character.
        int offset = source.start() + end - 1;
        Buffer buffer = source.buffer();
        State state = stateFor(buffer);
        buffer.withReadLock(() -> {
            if (buffer.getTextRevision() == source.textRevision())
                state.place(source.textRevision(), buffer.getPosition(offset).getLine(), " => " + value);
        });
    }

    /** Clears the buffer's annotation: a new evaluation from it was sent. Called on the EDT. */
    static void retract(Buffer buffer) {
        State state;
        synchronized (STATES) {
            state = STATES.get(buffer);
        }
        if (state != null)
            state.clear(buffer);
    }

    /** Removes every follower, annotation and the watcher; the extension is shutting down. */
    static void shutdown() {
        List<Map.Entry<Buffer, State>> entries;
        synchronized (STATES) {
            entries = List.copyOf(STATES.entrySet());
            STATES.clear();
            if (watching)
                Editor.unregisterViewWatcher(PRUNE);
            watching = false;
        }
        for (Map.Entry<Buffer, State> e : entries)
            e.getValue().detach(e.getKey());
    }

    private static State stateFor(Buffer buffer) {
        synchronized (STATES) {
            State state = STATES.get(buffer);
            if (state == null) {
                state = new State(buffer);
                STATES.put(buffer, state);
                buffer.addFollower(state);
                if (!watching)
                    Editor.registerViewWatcher(PRUNE);
                watching = true;
            }
            return state;
        }
    }

    // A killed buffer switches its views away, so the watcher hears of it.
    private static void prune() {
        List<Map.Entry<Buffer, State>> gone;
        synchronized (STATES) {
            gone = STATES.entrySet().stream()
                    .filter(e -> !Editor.getBufferList().contains(e.getKey()))
                    .map(e -> Map.entry(e.getKey(), e.getValue()))
                    .toList();
            for (Map.Entry<Buffer, State> e : gone)
                STATES.remove(e.getKey());
        }
        for (Map.Entry<Buffer, State> e : gone)
            e.getValue().detach(e.getKey());
    }

    /** One buffer's annotation, at most one, and its follower. */
    private static final class State implements Buffer.Follower {
        private final WeakReference<Buffer> bufferRef;
        // The text revision the shown annotation was placed at; -1 for none.
        private long placedRevision = -1;

        State(Buffer buffer) {
            bufferRef = new WeakReference<>(buffer);
        }

        synchronized void place(long revision, Line line, String text) {
            Buffer buffer = bufferRef.get();
            if (buffer == null)
                return;
            placedRevision = revision;
            buffer.getVirtualText().set(OWNER, List.of(VirtualText.eol(line, List.of(VirtualText.Run.of(text)))));
        }

        // Followers may be told on any thread, inside the edit; the display
        // is changed on the EDT, and a result placed meanwhile for the new
        // text is kept.
        private void changed() {
            SwingUtilities.invokeLater(() -> {
                synchronized (this) {
                    Buffer buffer = bufferRef.get();
                    if (buffer != null && placedRevision >= 0 && placedRevision != buffer.getTextRevision())
                        clear(buffer);
                }
            });
        }

        private synchronized void clear(Buffer buffer) {
            placedRevision = -1;
            buffer.getVirtualText().clear(OWNER);
        }

        void detach(Buffer buffer) {
            buffer.removeFollower(this);
            clear(buffer);
        }

        @Override
        public void textChanged() {
            changed();
        }

        @Override
        public void vcsChecked() {}
    }
}
