/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Container;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import org.armedbear.j.mode.markdown.DocPane;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
public class CompletionTest {
    private EditorHarness h;
    private final TestMode mode = new TestMode();

    private record Call(CompletionRequest request, CancellationToken token,
            ObservedResult<List<CompletionCandidate>> result, boolean onEdt) {}
    private record PreviewCall(CompletionRequest request, CompletionCandidate candidate,
            CancellationToken token, ObservedResult<String> result) {}

    private static final class ObservedResult<T> extends CompletableFuture<T> {
        final CountDownLatch subscribed = new CountDownLatch(1);

        @Override
        public CompletableFuture<T> whenComplete(BiConsumer<? super T, ? super Throwable> action) {
            CompletableFuture<T> next = super.whenComplete(action);
            subscribed.countDown();
            return next;
        }
    }

    private static final class TestMode extends AbstractMode {
        final BlockingQueue<Call> calls = new LinkedBlockingQueue<>();
        final AtomicInteger captures = new AtomicInteger();
        String namespace = "user";
        boolean allowed = true;

        TestMode() {
            super(-711, "Completion Test");
        }

        @Override
        protected void setKeyMapDefaults(KeyMap map) {
            map.mapKey(KeyEvent.VK_F5, 0, "completeAtPoint");
        }

        @Override
        public boolean isIdentifierPart(int codePoint) {
            return Character.isJavaIdentifierPart(codePoint);
        }

        @Override
        public CompletionRequest getCompletionRequest(Editor editor) {
            captures.incrementAndGet();
            return allowed ? CompletionCommands.capture(editor, Map.of("namespace", namespace)) : null;
        }

        @Override
        public CompletionStage<List<CompletionCandidate>> getCompletions(
                CompletionRequest request,
                CancellationToken token) {
            ObservedResult<List<CompletionCandidate>> result = new ObservedResult<>();
            calls.add(new Call(request, token, result, SwingUtilities.isEventDispatchThread()));
            return result;
        }

        BlockingQueue<PreviewCall> previews;
        final CompletableFuture<String> quickDoc = new CompletableFuture<>();

        @Override
        public CompletionStage<String> getQuickDocumentation(Editor editor, CancellationToken token) {
            return quickDoc;
        }

        @Override
        public CompletionStage<String> getCompletionDocumentation(CompletionRequest request,
                CompletionCandidate candidate, CancellationToken token) {
            if (previews == null)
                return super.getCompletionDocumentation(request, candidate, token);
            assertFalse(SwingUtilities.isEventDispatchThread());
            var result = new ObservedResult<String>();
            previews.add(new PreviewCall(request, candidate, token, result));
            return result;
        }
    }

    private void on(boolean vim) throws Exception {
        edt(() -> {
            h = EditorHarness.create("fo\n").mode(mode).cursor(0, 2);
            if (vim)
                h.vim().keys("a");
            else
                h.buffer().setProperty(Property.EDIT_MODE, "simple");
            h.editor().moveCaretToDotCol();
            assertNotNull(mode.getCompletionRequest(h.editor()), "captured before dispatch");
            h.keys("<F5>");
            assertNotNull(h.editor().getCaretPopup(), "explicit command retained pending popup");
        });
    }

    private static void edt(Runnable action) throws Exception {
        SwingUtilities.invokeAndWait(action);
    }

    private Call call() throws Exception {
        Call call = mode.calls.poll(5, TimeUnit.SECONDS);
        assertNotNull(call, "provider was called");
        assertFalse(call.onEdt(), "provider must not block the EDT");
        assertTrue(call.result().subscribed.await(5, TimeUnit.SECONDS), "result callback installed before replying");
        return call;
    }

    private void complete(Call call, String... words) throws Exception {
        call.result().complete(java.util.Arrays.stream(words).map(CompletionCandidate::new).toList());
        edt(() -> {});
    }

    @AfterEach
    public void close() throws Exception {
        Editor.setRecordingMacro(false);
        if (h != null)
            edt(() -> {
                h.editor().closeCaretPopup();
                h.close();
            });
    }

    private PreviewCall previewCall(String candidate) throws Exception {
        PreviewCall call = mode.previews.poll(5, TimeUnit.SECONDS);
        assertNotNull(call, "preview provider was called");
        assertEquals(candidate, call.candidate().text());
        assertTrue(call.result().subscribed.await(5, TimeUnit.SECONDS));
        return call;
    }

    private static <T> T component(Container parent, Class<T> type) {
        for (var child : parent.getComponents()) {
            if (type.isInstance(child))
                return type.cast(child);
            if (child instanceof Container container) {
                T nested = component(container, type);
                if (nested != null)
                    return nested;
            }
        }
        return null;
    }

    @Test
    public void escapeWhileDocumentationIsPendingDoesNotReopenPopup() throws Exception {
        edt(() -> {
            h = EditorHarness.create("foo").mode(mode);
            h.buffer().setProperty(Property.EDIT_MODE, "simple");
            h.keys("<C-q>");
            assertInstanceOf(QuickDoc.Popup.class, h.editor().getCaretPopup());
            h.keys("<Esc>");
        });
        mode.quickDoc.complete("# late reply");
        edt(() -> assertNull(h.editor().getCaretPopup()));
    }

    @Test
    public void scrollingAndDismissingQuickDocPreservesVimInsertionPoint() throws Exception {
        edt(() -> {
            h = EditorHarness.create("abc\ndef\n").mode(mode).vim().cursor(0, 1);
            h.keys("i<C-q>");
        });
        mode.quickDoc.complete("A long documentation line.\n".repeat(60));
        edt(() -> {
            var popup = assertInstanceOf(QuickDoc.Popup.class, h.editor().getCaretPopup());
            // The harness has no frame to lay out the popup.
            var pane = component(popup, javax.swing.JScrollPane.class);
            pane.setSize(240, 100);
            pane.doLayout();
            pane.getViewport().doLayout();
            var bar = pane.getVerticalScrollBar();
            h.keys("<Down>");
            int line = bar.getValue();
            assertTrue(line > 0);
            h.keys("<PageDown>");
            assertTrue(bar.getValue() > line);
            h.keys("<PageUp><Up>");
            assertEquals(0, bar.getValue());
            h.keys("<Esc>X");
            h.assertText("aXbc\ndef\n");
        });
    }

    @Test
    public void previewFollowsHighlightedCandidateAndIgnoresLateReplies() throws Exception {
        mode.previews = new LinkedBlockingQueue<>();
        on(false);
        complete(call(), "foo", "format");
        PreviewCall first = previewCall("foo");
        assertEquals("fo", first.request().prefix());
        edt(() -> h.keys("<C-n>"));
        PreviewCall second = previewCall("format");
        assertTrue(first.token().isCancelled());
        second.result().complete("```clojure\n[pattern args]\n```\n\nFormats a string.");
        first.result().complete("Old preview");
        edt(() -> {
            var popup = (Container) h.editor().getCaretPopup();
            var text = component(popup, DocPane.class);
            assertEquals("[pattern args]\n\nFormats a string.", text.getText());
            assertFalse(text.isFocusable());
            h.assertText("fo\n");
            h.keys("<C-p>");
            assertEquals("", text.getText(), "previous candidate is no longer previewed");
        });
        PreviewCall dismissed = previewCall("foo");
        edt(() -> h.keys("<Esc>"));
        assertTrue(dismissed.token().isCancelled());
        dismissed.result().complete("Should not reopen");
        edt(() -> assertNull(h.editor().getCaretPopup()));
    }

    @Test
    public void ctrlQTogglesTheDocumentationPreviewTheOptionLeavesOff() throws Exception {
        mode.previews = new LinkedBlockingQueue<>();
        Editor.preferences().setProperty(Property.COMPLETION_DOCUMENTATION, "false");
        try {
            on(false);
            complete(call(), "foo", "format");
            assertNull(mode.previews.poll(400, TimeUnit.MILLISECONDS), "completionDocumentation=false shows none");
            edt(() -> h.keys("<C-q>"));
            previewCall("foo").result().complete("Foo docs.");
            edt(() -> {
                var popup = assertInstanceOf(CompletionCommands.Popup.class, h.editor().getCaretPopup());
                var text = component(popup, DocPane.class);
                assertEquals("Foo docs.", text.getText());
                assertTrue(SwingUtilities.getAncestorOfClass(javax.swing.JScrollPane.class, text).isVisible());
                h.keys("<C-n>");
            });
            PreviewCall followed = previewCall("format");
            edt(() -> {
                h.keys("<C-q>");
                var popup = assertInstanceOf(CompletionCommands.Popup.class, h.editor().getCaretPopup(),
                        "hiding the documentation keeps the completion popup");
                var text = component(popup, DocPane.class);
                assertFalse(SwingUtilities.getAncestorOfClass(javax.swing.JScrollPane.class, text).isVisible());
                h.keys("<C-p>");
                h.assertText("fo\n");
            });
            assertTrue(followed.token().isCancelled());
            assertNull(mode.previews.poll(400, TimeUnit.MILLISECONDS), "hidden documentation stays hidden");
        } finally {
            Editor.preferences().removeProperty(Property.COMPLETION_DOCUMENTATION.key());
        }
    }

    @Test
    public void quickDocClosesWhenAnotherWindowBecomesCurrent() throws Exception {
        edt(() -> {
            h = EditorHarness.create("foo").mode(mode);
            h.buffer().setProperty(Property.EDIT_MODE, "simple");
            h.keys("<C-q>");
            assertInstanceOf(QuickDoc.Popup.class, h.editor().getCaretPopup());
            EditorHarness other = EditorHarness.create("bar");
            try {
                assertSame(other.editor(), Editor.currentEditor());
                assertNull(h.editor().getCaretPopup(), "its keys now go to another window");
            } finally {
                other.close();
            }
        });
    }

    @Test
    public void ranksExactThenPrefixThenStableSubsequencesAndUndoesFuzzyReplacement() throws Exception {
        on(false);
        complete(call(), "format", "froth", "from", "forest", "of", "fo", "foo");
        edt(() -> {
            var list = component((Container) h.editor().getCaretPopup(), JList.class);
            assertEquals(List.of("fo", "format", "forest", "foo", "froth", "from"),
                    java.util.stream.IntStream.range(0, list.getModel().getSize())
                            .mapToObj(i -> ((CompletionCandidate) list.getModel().getElementAt(i)).text()).toList());
            h.keys("<C-p><Tab>");
            h.assertText("from\n");
            h.buffer().withWriteLock(h.buffer()::undo);
            h.assertText("fo\n");
        });
        assertEquals(2, CompletionCommands.matchRank("str/jn", "str/join"));
        assertEquals(-1, CompletionCommands.matchRank("str/jn", "other/join"));
        assertEquals(-1, CompletionCommands.matchRank("str/j", "str/join/other"));
        assertEquals(1, CompletionCommands.matchRank("clojure.core/", "clojure.core//"));
        assertEquals(-1, CompletionCommands.matchRank("str/jn", "str/other/join"));
        assertArrayEquals(new int[] { 0, 1, 2, 3, 4, 7 }, CompletionCommands.matchPositions("str/jn", "str/join"));
        assertArrayEquals(new int[] { 0, 1 }, CompletionCommands.matchPositions("fo", "format"));
        assertArrayEquals(new int[] { 0, 3 }, CompletionCommands.matchPositions("fm", "format"));
        assertNull(CompletionCommands.matchPositions("str/jn", "other/join"));
    }

    @Test
    public void repeatedProviderHintDoesNotOverwriteStatusUntilTheContextChanges() throws Exception {
        on(false);
        String hint = "Initialize the namespace";
        call().result().completeExceptionally(new CompletionCommands.Unavailable(hint));
        edt(() -> {
            assertEquals(hint, h.status());
            h.editor().status("unrelated status");
            h.keys("<F5>");
        });
        call().result().completeExceptionally(new CompletionCommands.Unavailable(hint));
        edt(() -> {
            assertEquals("unrelated status", h.status());
            mode.namespace = "other";
            h.keys("<F5>");
        });
        call().result().completeExceptionally(new CompletionCommands.Unavailable(hint));
        edt(() -> assertEquals(hint, h.status()));
    }

    @Test
    public void acceptedCompletionRepeatsLiterallyWithoutCallingTheProvider() throws Exception {
        edt(() -> {
            h = EditorHarness.create("").mode(mode).vim();
            h.keys("ifo<F5>");
        });
        complete(call(), "format()");
        edt(() -> {
            h.keys("<Tab><Esc>0.");
            h.assertText("format()format()\n");
            assertNull(h.editor().getCaretPopup());
            assertTrue(mode.calls.isEmpty());
            h.keys("u");
            h.assertText("format()\n");
        });
    }

    @Test
    public void countedInsertRepeatsTheAcceptedReplacement() throws Exception {
        edt(() -> {
            h = EditorHarness.create("").mode(mode).vim();
            h.keys("2ifo<F5>");
        });
        complete(call(), "format");
        edt(() -> {
            h.keys("<Tab><Esc>");
            h.assertText("formatformat\n");
            assertTrue(mode.calls.isEmpty());
        });
    }

    @Test
    public void completionOfAnExistingPrefixRepeatsOnlyTheInsertedSuffix() throws Exception {
        edt(() -> {
            h = EditorHarness.create("fo\nABCDEFG").mode(mode).vim();
            h.keys("A<F5>");
        });
        complete(call(), "format");
        edt(() -> {
            h.keys("<Enter><Esc>j$.");
            h.assertText("format\nABCDEFGrmat\n");
            assertTrue(mode.calls.isEmpty());
        });
    }

    @Test
    public void pendingCompletionLeavesEnterAndTabToNormalInputInBothEditModes() throws Exception {
        for (boolean vim : new boolean[] { false, true })
            for (String key : List.of("<Enter>", "<Tab>")) {
                on(vim);
                Call pending = call();
                edt(() -> {
                    String before = h.text();
                    h.keys(key);
                    assertNotEquals(before, h.text(), "normal input must run before candidates exist");
                    assertNull(h.editor().getCaretPopup());
                    h.close();
                    h = null;
                });
                assertTrue(pending.token().isCancelled());
            }
    }

    @Test
    public void macroReplaysResolvedReplacementAndDoesNotOpenAnotherPopup() throws Exception {
        java.lang.reflect.Field field = Macro.class.getDeclaredField("macro");
        field.setAccessible(true);
        field.set(null, null);
        edt(() -> {
            h = EditorHarness.create("").mode(mode);
            h.buffer().setProperty(Property.EDIT_MODE, "simple");
            Macro.startMacro();
            h.keys("fo<F5>");
        });
        complete(call(), "format");
        edt(() -> {
            h.keys("<Enter>");
            Macro.endMacro();
            h.assertText("format\n");
            h.text("");
            h.editor().moveCaretToDotCol();
            mode.allowed = false;
            int capturesBeforePlayback = mode.captures.get();
            Macro.playbackMacro();
            h.assertText("format\n");
            assertNull(h.editor().getCaretPopup());
            assertTrue(mode.calls.isEmpty());
            assertEquals(capturesBeforePlayback, mode.captures.get(), "playback must not invoke completion at all");
        });
        field.set(null, null);
    }

    @Test
    public void surrogateEventsRetainPopupWithoutQueryingAnIncompletePrefix() throws Exception {
        on(false);
        complete(call(), "fo𐐀Count");
        edt(() -> {
            h.keys("\ud801");
            assertNotNull(h.editor().getCaretPopup());
        });
        assertNull(mode.calls.poll(200, TimeUnit.MILLISECONDS));
        edt(() -> h.keys("\udc00"));
        Call full = call();
        assertEquals("fo𐐀", full.request().prefix());
        complete(full, "fo𐐀Count");
        edt(() -> {
            h.keys("<BS>");
            assertNotNull(h.editor().getCaretPopup());
        });
        assertNull(mode.calls.poll(200, TimeUnit.MILLISECONDS));
        edt(() -> h.keys("\udc00"));
        Call restored = call();
        assertEquals("fo𐐀", restored.request().prefix());
        complete(restored, "fo𐐀Count");
        edt(() -> {
            h.keys("<Enter>");
            h.assertText("fo𐐀Count\n");
        });
    }

    @Test
    public void explicitCommandOpensAsynchronouslyAndAcceptsWithOneUndoInBothEditModes() throws Exception {
        for (boolean vim : new boolean[] { false, true }) {
            on(vim);
            Call call = call();
            assertEquals("fo", call.request().prefix());
            assertEquals("fo", call.request().source());
            assertEquals(2, call.request().caretOffset());
            assertEquals(Map.of("namespace", "user"), call.request().context());
            edt(() -> assertNotNull(h.editor().getCaretPopup()));
            complete(call, "foo", "format");
            edt(() -> {
                h.keys("<Down><C-p><C-n><Up><Down><Tab>");
                h.assertText("format\n");
                assertNull(h.editor().getCaretPopup());
                if (vim)
                    h.keys("<Esc>u");
                else
                    h.keys("<C-z>");
                h.assertText("fo\n");
                h.editor().closeCaretPopup();
                h.close();
                h = null;
            });
        }
    }

    @Test
    public void enterIsConsumedOnceAndBindingsReturnAfterDismissal() throws Exception {
        on(false);
        complete(call(), "foo");
        edt(() -> {
            h.keys("<Enter>");
            h.assertText("foo\n");
            h.keys("<Enter>");
            h.assertText("foo\n\n");
        });
    }

    @Test
    public void prefixTypingAndDeletionRetainPopupAcrossCommandBoundariesInBothModes() throws Exception {
        for (boolean vim : new boolean[] { false, true }) {
            on(vim);
            Call original = call();
            complete(original, "foo", "format");
            edt(() -> {
                h.keys("o");
                h.assertText("foo\n");
                assertNotNull(h.editor().getCaretPopup());
            });
            Call typed = call();
            assertEquals("foo", typed.request().prefix());
            assertTrue(original.token().isCancelled());
            complete(typed, "foobar");
            edt(() -> {
                h.keys("<BS>");
                h.assertText("fo\n");
                assertNotNull(h.editor().getCaretPopup());
            });
            Call deleted = call();
            assertTrue(typed.token().isCancelled());
            complete(deleted, "format");
            edt(() -> {
                h.keys("<Enter>");
                h.assertText("format\n");
                h.close();
                h = null;
            });
        }
    }

    @Test
    public void supersededAndDismissedRequestsCannotInstallLateResults() throws Exception {
        on(false);
        Call first = call();
        AtomicInteger cancelled = new AtomicInteger();
        first.token().onCancel(cancelled::incrementAndGet);
        edt(() -> h.keys("<F5>"));
        Call second = call();
        assertTrue(first.token().isCancelled());
        assertEquals(1, cancelled.get());
        complete(first, "fossil");
        complete(second, "format");
        edt(() -> {
            h.keys("<Esc>");
            assertNull(h.editor().getCaretPopup());
        });
        assertTrue(second.token().isCancelled());
        complete(first, "fossil");
        edt(() -> {
            assertNull(h.editor().getCaretPopup());
            h.assertText("fo\n");
        });
    }

    @Test
    public void motionScrollNamespaceChangeAndEditorSwitchDiscardResults() throws Exception {
        on(false);
        Call first = call();
        edt(() -> h.keys("<Left>"));
        complete(first, "foo");
        edt(() -> {
            assertNull(h.editor().getCaretPopup());
            h.cursor(0, 2);
            h.editor().moveCaretToDotCol();
            h.keys("<F5>");
        });
        Call scrolled = call();
        edt(() -> h.editor().getCaretPopup().scrolled());
        complete(scrolled, "foo");
        edt(() -> {
            assertNull(h.editor().getCaretPopup());
            h.keys("<F5>");
        });
        Call renamed = call();
        edt(() -> {
            mode.namespace = "other";
            Editor.viewChanged(h.editor());
            assertNull(h.editor().getCaretPopup());
            h.keys("<F5>");
        });
        Call switched = call();
        edt(() -> {
            Editor other = new Editor();
            Editor.setCurrentEditor(other);
            Editor.viewChanged(other);
            assertNull(h.editor().getCaretPopup());
            Editor.getEditorList().remove(other);
            Editor.setCurrentEditor(h.editor());
        });
        complete(renamed, "foo");
        complete(switched, "foo");
        edt(() -> assertNull(h.editor().getCaretPopup()));
    }

    @Test
    public void editsFromAnotherThreadInvalidatePendingResults() throws Exception {
        on(false);
        Call first = call();
        CompletableFuture.runAsync(() -> h.buffer().setText("else\n")).get(5, TimeUnit.SECONDS);
        complete(first, "foo");
        assertTrue(first.token().isCancelled());
        edt(() -> {
            assertNull(h.editor().getCaretPopup());
            h.assertText("else\n");
        });
    }

    @Test
    public void unsupportedContextsAndProviderFailuresFinishWithoutPopup() throws Exception {
        on(false);
        Call failed = call();
        failed.result().completeExceptionally(new IllegalStateException("offline"));
        edt(() -> {
            assertNull(h.editor().getCaretPopup());
            mode.allowed = false;
            h.keys("<F5>");
            assertNull(h.editor().getCaretPopup());
            assertTrue(mode.calls.isEmpty());
        });
    }

    @Test
    public void pendingKeySequencePrecedesPopupAndExistingPopupsDoNotTakeTextKeys() throws Exception {
        on(false);
        complete(call(), "foo");
        edt(() -> {
            AtomicInteger ran = new AtomicInteger();
            KeyMap prefix = new KeyMap();
            prefix.mapKey(KeyEvent.VK_N, Constants.CTRL_MASK, "sequence", ran::incrementAndGet);
            mode.getKeyMap().mapKey("Ctrl X", prefix);
            h.keys("<C-x><C-n>");
            assertEquals(1, ran.get());
            assertNull(h.editor().getCaretPopup());
            KeyMap oldKeys = new KeyMap();
            oldKeys.mapKey(KeyEvent.VK_TAB, 0, "oldPopup", ran::incrementAndGet);
            h.editor().showCaretPopup(new CaretPopup() {
                public void scrolled() {}

                public void removed() {}

                public KeyMap getKeyMap() {
                    return oldKeys;
                }
            });
            h.keys("<Tab>");
            assertEquals(1, ran.get(), "existing popups retain text-entry guard");
        });
    }

    @Test
    public void revisionDoesNotRepeatAfterUndoRedoResetOrReplacement() throws Exception {
        on(false);
        Call request = call();
        edt(() -> {
            long before = h.buffer().getTextRevision();
            h.keys("x");
            long edited = h.buffer().getTextRevision();
            assertTrue(edited > before);
            h.buffer().withWriteLock(h.buffer()::undo);
            long undone = h.buffer().getTextRevision();
            assertTrue(undone > edited);
            h.buffer().withWriteLock(h.buffer()::redo);
            long redone = h.buffer().getTextRevision();
            assertTrue(redone > undone);
            h.buffer().unmodified();
            assertEquals(redone, h.buffer().getTextRevision());
            h.buffer().setText("fo\n");
            assertTrue(h.buffer().getTextRevision() > redone);
        });
        assertTrue(request.token().isCancelled());
    }

    @Test
    public void removedWatchersDoNotReceiveNotifications() throws Exception {
        AtomicInteger count = new AtomicInteger();
        Consumer<Editor> watcher = editor -> count.incrementAndGet();
        edt(() -> {
            Editor.registerViewWatcher(watcher);
            try {
                Editor.viewChanged(null);
                assertEquals(1, count.get());
            }
            finally {
                Editor.unregisterViewWatcher(watcher);
            }
            Editor.viewChanged(null);
            assertEquals(1, count.get());
        });
    }

    @Test
    public void cancellationReleasesProviderResourcesAndEditorRemovalCleansUp() throws Exception {
        on(false);
        Call pending = call();
        AtomicInteger released = new AtomicInteger();
        AutoCloseable unsubscribed = pending.token().onCancel(() -> released.addAndGet(100));
        unsubscribed.close();
        pending.token().onCancel(released::incrementAndGet);
        edt(() -> Editor.removeEditor(h.editor()));
        assertTrue(pending.token().isCancelled());
        assertEquals(1, released.get());
        pending.token().onCancel(released::incrementAndGet);
        assertEquals(2, released.get(), "late subscriptions receive cancellation immediately");
        complete(pending, "foo");
        edt(() -> assertNull(h.editor().getCaretPopup()));
    }

    @Test
    public void reloadAdvancesRevisionAndRejectsOldLinesAndResults() throws Exception {
        on(false);
        Call pending = call();
        java.nio.file.Path file = java.nio.file.Path.of(h.buffer().getFile().canonicalPath());
        java.nio.file.Files.writeString(file, "replacement\n");
        try {
            edt(() -> h.buffer().reload());
            assertTrue(h.buffer().getTextRevision() > pending.request().revision());
            complete(pending, "foo");
            edt(() -> {
                assertNull(h.editor().getCaretPopup());
                h.assertText("replacement\n\n");
            });
        }
        finally {
            java.nio.file.Files.deleteIfExists(file);
        }
    }
}
