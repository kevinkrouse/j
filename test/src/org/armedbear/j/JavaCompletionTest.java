/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.armedbear.j.mode.c.CMode;
import org.armedbear.j.mode.java.JavaMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
public class JavaCompletionTest {
    private EditorHarness h;
    private CompletionRequest request;
    private static final CancellationToken ACTIVE = new CancellationToken() {
        public boolean isCancelled() {
            return false;
        }

        public AutoCloseable onCancel(Runnable action) {
            return () -> {};
        }
    };

    private void source(String marked) throws Exception {
        int caret = marked.indexOf('|');
        assertTrue(caret >= 0);
        String source = marked.substring(0, caret) + marked.substring(caret + 1);
        SwingUtilities.invokeAndWait(() -> {
            if (h != null) {
                h.editor().closeCaretPopup();
                h.close();
            }
            h = EditorHarness.create(source).mode(JavaMode.getMode());
            h.buffer().setProperty(Property.EDIT_MODE, "simple");
            h.editor().setDot(h.buffer().getPosition(caret));
            h.editor().moveCaretToDotCol();
            request = h.editor().getMode().getCompletionRequest(h.editor());
        });
    }

    private List<CompletionCandidate> candidates() throws Exception {
        assertNotNull(request);
        return JavaMode.getMode().getCompletions(request, ACTIVE).toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private List<String> words() throws Exception {
        return candidates().stream().map(CompletionCandidate::text).toList();
    }

    @AfterEach
    public void close() throws Exception {
        if (h != null)
            SwingUtilities.invokeAndWait(() -> {
                h.editor().closeCaretPopup();
                h.close();
            });
    }

    @Test
    public void offersKeywordsAndBufferIdentifiersSortedWithoutDuplicates() throws Exception {
        source("class Sample { int stateCount; void startTask(int startArg) { startTask(startArg); sta| } }");
        List<CompletionCandidate> candidates = candidates();
        assertEquals(
            List.of("startArg", "startTask", "stateCount", "static"),
            candidates.stream().map(CompletionCandidate::text).toList());
        assertEquals("keyword", candidates.getLast().detail());
        assertEquals("buffer identifier", candidates.getFirst().detail());
    }

    @Test
    public void excludesCommentsStringsCharactersTextBlocksAndNumericSuffixes() throws Exception {
        source(
            "// zzComment\n/* zzBlock\nzzContinuation */\n"
                    + "String s = \"zzString\"; char c = 'z'; String t = \"\"\"\nzzTextBlock\n\"\"\";\n"
                    + "int zzReal; zz|");
        assertEquals(List.of("zzReal"), words());
        source("double n = 1e10; long m = 0xFFFFL; e|");
        assertFalse(words().contains("e10"));
        source("double n = 1e10; long m = 0xFFFFL; x|");
        assertFalse(words().contains("xFFFFL"));
    }

    @Test
    public void commentsAndLiteralsDoNotOfferLanguageCompletion() throws Exception {
        for (String marked : List.of(
            "// ret|",
            "/* ret| */",
            "String s = \"ret|\";",
            "String s = \"\"\"\nret|\n\"\"\";",
            "char c = 'r|';")) {
            source(marked);
            assertNull(request, marked);
        }
    }

    @Test
    public void unfinishedOrdinaryQuotesDoNotHideIdentifiersOnLaterLines() throws Exception {
        for (String quote : List.of("\"unfinished", "'x", "\"escaped\\")) {
            source("String s = " + quote + "\nint zzReal; zz|");
            assertEquals(List.of("zzReal"), words(), quote);
        }
        source("/* unfinished\nint zzHidden;\n*/ int zzReal; zz|");
        assertEquals(List.of("zzReal"), words());
        source("String s = \"\"\"\nint zzHidden;\n\"\"\"; int zzReal; zz|");
        assertEquals(List.of("zzReal"), words());
    }

    @Test
    public void numericFractionsExponentsAndSuffixesNeverSupplyIdentifiers() throws Exception {
        for (String number : List
                .of("0x1.F00p0", "0X1.ABCP+2F", "0x.abcP-2D", "1.e10F", ".5e+10D", "1_000.5E-10f", "0b101L", "12L")) {
            source("double number = " + number + "; | ");
            List<CompletionCandidate> candidates = candidates();
            assertEquals(
                List.of("number"),
                candidates.stream()
                        .filter(c -> c.detail().equals("buffer identifier"))
                        .map(CompletionCandidate::text)
                        .toList(),
                number);
        }
    }

    @Test
    public void supplementaryPrefixIsCapturedAndReplacedAsAWholeCodePoint() throws Exception {
        source("int 𐐀Count; 𐐀|");
        assertEquals("𐐀", request.prefix());
        assertEquals(List.of("𐐀Count"), words());
        openPopup();
        SwingUtilities.invokeAndWait(() -> {
            h.keys("<Enter>");
            h.assertText("int 𐐀Count; 𐐀Count\n");
            h.keys("<C-z>");
            h.assertText("int 𐐀Count; 𐐀\n");
        });
    }

    @Test
    public void memberPrefixOffersBufferNamesWithoutKeywordsOrTypeResolution() throws Exception {
        source("int format; void foo() {} void f() { for (;;) {} object.fo|; }");
        assertEquals(List.of("foo", "format"), words());
    }

    @Test
    public void identifiersIncludeDollarAndUnicodeAndThePrefixAloneIsNotACandidate() throws Exception {
        source("int $field; int $file; $f|");
        assertEquals(List.of("$field", "$file"), words());
        source("int πCount; int πCounter; πC|");
        assertEquals(List.of("πCount", "πCounter"), words());
        source("int variable; varia|ble");
        assertEquals(List.of("variable"), words());
        source("int onlySelf; onlySelf|");
        assertTrue(words().isEmpty());
    }

    @Test
    public void javaSubclassDoesNotAcquireJavaCompletion() throws Exception {
        source("ret|");
        SwingUtilities.invokeAndWait(() -> {
            h.mode(CMode.getMode());
            assertNull(h.editor().getMode().getCompletionRequest(h.editor()));
        });
    }

    @Test
    public void controlSpaceUsesSharedPopupAndAcceptsKeywordWithOneUndo() throws Exception {
        source("ret|");
        openPopup();
        SwingUtilities.invokeAndWait(() -> {
            h.keys("<Tab>");
            h.assertText("return\n");
            assertNull(h.editor().getCaretPopup());
            h.keys("<C-z>");
            h.assertText("ret\n");
        });
    }

    @Test
    public void acceptingInsideAnIdentifierReplacesItsExistingSuffix() throws Exception {
        source("int variable; varia|ble");
        openPopup();
        SwingUtilities.invokeAndWait(() -> {
            h.keys("<Enter>");
            h.assertText("int variable; variable\n");
            assertEquals(h.editor().getDotLine().length(), h.editor().getDotOffset());
        });
    }

    private void openPopup() throws Exception {
        CompletableFuture<Void> ready = new CompletableFuture<>();
        SwingUtilities.invokeAndWait(() -> {
            h.keys("<C-Space>");
            assertInstanceOf(CompletionCommands.Popup.class, h.editor().getCaretPopup());
            Timer poll = new Timer(10, null);
            poll.addActionListener(e -> {
                CaretPopup popup = h.editor().getCaretPopup();
                if (popup instanceof CompletionCommands.Popup panel) {
                    JScrollPane scroll = (JScrollPane) panel.getComponent(0);
                    JList<?> list = (JList<?>) scroll.getViewport().getView();
                    if (list.getModel().getSize() > 0) {
                        poll.stop();
                        ready.complete(null);
                    }
                }
                if (ready.isDone())
                    poll.stop();
            });
            poll.start();
            ready.whenComplete((value, error) -> SwingUtilities.invokeLater(poll::stop));
        });
        try {
            ready.get(5, TimeUnit.SECONDS);
        }
        finally {
            ready.complete(null);
        }
    }
}
