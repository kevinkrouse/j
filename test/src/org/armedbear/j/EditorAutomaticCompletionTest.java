/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.event.KeyEvent;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(10)
public class EditorAutomaticCompletionTest {
    private final TestMode mode = new TestMode();
    private EditorHarness h;
    private Buffer input;

    private static final class TestMode extends AbstractMode {
        final BlockingQueue<String> prefixes = new LinkedBlockingQueue<>();
        boolean enabled = true;
        boolean hold;
        int delay = 200;
        String suffix = "obar";

        TestMode() {
            super(-712, "Automatic Completion Test");
        }

        @Override
        protected void setKeyMapDefaults(KeyMap map) {
            map.mapKey('x', new Command("testInsert", editor -> editor.insertChar('x')));
            map.mapKey(KeyEvent.VK_BACK_SPACE, Constants.SHIFT_MASK, "testDelete",
                () -> EditCommands.backspace(Editor.currentEditor()));
        }

        @Override
        public boolean completesAsYouType() {
            return enabled;
        }

        @Override
        public int completeAsYouTypeDelay() {
            return delay;
        }

        @Override
        public CompletionRequest getCompletionRequest(Editor editor) {
            return CompletionCommands.capture(editor, Map.of());
        }

        @Override
        public CompletionStage<List<CompletionCandidate>> getCompletions(CompletionRequest request,
                CancellationToken token) {
            prefixes.add(request.prefix());
            if (hold)
                return new CompletableFuture<>();
            return CompletableFuture.completedFuture(List.of(new CompletionCandidate(request.prefix() + suffix)));
        }
    }

    private void open(boolean vim) {
        h = EditorHarness.create("").mode(mode);
        if (vim)
            h.vim().keys("i");
        else
            h.buffer().setProperty(Property.EDIT_MODE, "simple");
    }

    private void expectRequest(String prefix) throws InterruptedException {
        assertEquals(prefix, mode.prefixes.poll(3, TimeUnit.SECONDS));
    }

    private void expectNoRequest() throws InterruptedException {
        assertNull(mode.prefixes.poll(600, TimeUnit.MILLISECONDS));
    }

    @AfterEach
    public void close() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            if (h == null)
                return;
            if (input != null) {
                h.editor().setBufferDirectly(h.buffer());
                input.dispose();
                Editor.getBufferList().remove(input);
            }
            h.close();
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void ordinaryTypedEventsDebounceAndBackspaceAlsoTriggers(boolean vim) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            open(vim);
            h.keys("fo");
            assertNull(h.editor().getCaretPopup(), "typing must not open synchronously");
        });
        expectRequest("fo");
        SwingUtilities.invokeAndWait(() -> {
            h.editor().closeCaretPopup();
            h.keys("<BS>");
            h.assertText("f\n");
        });
        expectRequest("f");
    }

    @Test
    public void pendingAutomaticRequestLeavesEscapeToVimInsert() throws Exception {
        mode.hold = true;
        SwingUtilities.invokeAndWait(() -> {
            open(true);
            h.keys("fo");
        });
        expectRequest("fo");
        SwingUtilities.invokeAndWait(() -> {
            assertNotNull(h.editor().getCaretPopup(), "request is still pending");
            h.keys("<Esc>");
            assertEquals(org.armedbear.j.vim.VimMode.NORMAL, h.vimState().getMode());
            assertNull(h.editor().getCaretPopup());
            h.assertText("fo\n");
        });
    }

    @Test
    public void requestWaitsForTheModesDelay() throws Exception {
        mode.delay = 900;
        SwingUtilities.invokeAndWait(() -> {
            open(false);
            h.keys("fo");
        });
        assertNull(mode.prefixes.poll(500, TimeUnit.MILLISECONDS), "opened before the delay");
        expectRequest("fo");
    }

    @ParameterizedTest
    @ValueSource(strings = { "<Esc>", "<Right>" })
    public void unrelatedKeyCancelsEvenWithoutChangingRevisionOrCaret(String key) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            open(false);
            h.keys("fo" + key);
            h.assertText("fo\n");
            h.assertCursorAt(0, 2);
        });
        expectNoRequest();
    }

    @Test
    public void characterAndBackspaceBindingsAreNotOrdinaryEdits() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            open(false);
            h.keys("fx");
            h.assertText("fx\n");
        });
        expectNoRequest();
        SwingUtilities.invokeAndWait(() -> {
            h.keys("<S-BS>");
            h.assertText("f\n");
        });
        expectNoRequest();
    }

    @Test
    public void vimRepeatAndNormalMotionDoNotTrigger() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            open(true);
            h.keys("a<Esc>l.");
            h.assertText("aa\n");
        });
        expectNoRequest();
    }

    @Test
    public void anExistingCaretPopupOwnsTheEditEvenWhenItCloses() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            open(false);
            h.keys("fo");
            h.editor().showCaretPopup(new CaretPopup() {
                @Override public void scrolled() {}
                @Override public void removed() {}
            });
            h.keys("o");
            h.assertText("foo\n");
            assertNull(h.editor().getCaretPopup());
        });
        expectNoRequest();
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void rawOrProtectedInputDoesNotTrigger(boolean raw) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            open(false);
            input = new Buffer(File.getInstance(h.buffer().getFile().canonicalPath() + ".input")) {
                @Override
                public EditInputPolicy getEditInputPolicy() {
                    return new EditInputPolicy() {
                        @Override
                        public boolean allowsEdit(Position start, Position end) {
                            return raw || start.getOffset() >= 3;
                        }

                        @Override
                        public boolean allowsAssists() {
                            return !raw;
                        }
                    };
                }
            };
            input.setMode(mode);
            input.autosaveEnabled = false;
            input.setProperty(Property.EDIT_MODE, "simple");
            input.setText("fo");
            Editor editor = h.editor();
            editor.setBufferDirectly(input);
            editor.setDot(input.getFirstLine(), 2);
            editor.getDisplay().setTopLine(input.getFirstLine());
            editor.moveCaretToDotCol();
            h.keys("o");
            assertEquals(raw ? "foo" : "fo", input.getText());
        });
        expectNoRequest();
    }

    @Test
    public void modeMustOptIn() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            mode.enabled = false;
            open(false);
            h.keys("fo");
            h.assertText("fo\n");
        });
        expectNoRequest();
    }

    @Test
    public void onlyTheTypedWordLeavesEnterToTheEditor() throws Exception {
        mode.suffix = "";
        SwingUtilities.invokeAndWait(() -> {
            open(false);
            h.keys("fo");
        });
        expectRequest("fo");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        boolean[] open = { true };
        while (open[0] && System.nanoTime() < deadline) {
            Thread.sleep(20);
            SwingUtilities.invokeAndWait(() -> open[0] = h.editor().getCaretPopup() != null);
        }
        assertFalse(open[0], "a popup offering only the typed word must close");
        SwingUtilities.invokeAndWait(() -> {
            h.keys("<Enter>");
            h.assertText("fo\n\n");
        });
    }
}
