/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.junit.jupiter.api.Test;

public class ClojureRuntimeTest {
    private static final class Deferred {
        final ClojureRuntime runtime;
        final List<Runnable> drains = new ArrayList<>();
        Deferred() {
            runtime = new ClojureRuntime(drains::add, 100);
        }
        void drainAll() {
            while (!drains.isEmpty())
                drains.remove(0).run();
        }
    }

    private static String text(Buffer buffer) {
        StringBuilder sb = new StringBuilder();
        var line = buffer.getFirstLine();
        while (line != null) {
            sb.append(line.getText());
            if (line.next() != null)
                sb.append('\n');
            line = line.next();
        }
        return sb.toString();
    }

    @Test
    void sessionEventsRouteToTheOutputConsole() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplClient.Handle handle = d.runtime.connect("proj", server.endpoint());
                handle.session().ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NreplSession.Request eval = handle.session().eval(NreplSession.Role.USER,
                        new NreplSession.Evaluation("(println \"hi\")"));
                server.send(FakeNreplServer.reply(server.next("eval"),
                        Map.of("out", "hi\n", "value", "nil", "status", List.of("done"))));
                eval.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                d.drainAll();
                String rendered = text(d.runtime.outputConsole("proj").orElseThrow());
                assertTrue(rendered.contains("hi"), "stdout routed: " + rendered);
                assertTrue(rendered.contains("nil"), "value routed: " + rendered);
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void journalTraceAndDiagnosticsPumpToTheMessagesConsole() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplClient.Handle handle = d.runtime.connect("proj", server.endpoint());
                handle.session().ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                NreplJournal journal = handle.journal();
                journal.setTracing(true);
                journal.trace("conn-1", true, Map.of("op", "eval", "code", "(+ 1 2)"));
                journal.diagnostic("conn-1", "something noteworthy");
                d.runtime.pumpMessages("proj");
                d.drainAll();
                String rendered = text(d.runtime.messagesConsole("proj").orElseThrow());
                assertTrue(rendered.contains("TRACE"), "trace routed: " + rendered);
                assertTrue(rendered.contains("eval"), "trace content: " + rendered);
                assertTrue(rendered.contains("something noteworthy"), "diagnostic routed: " + rendered);
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void repeatedPumpsDoNotReplayAlreadyDeliveredMessages() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplClient.Handle handle = d.runtime.connect("proj", server.endpoint());
                handle.session().ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                handle.journal().diagnostic("c", "only-once");
                d.runtime.pumpMessages("proj");
                d.runtime.pumpMessages("proj");
                d.drainAll();
                String rendered = text(d.runtime.messagesConsole("proj").orElseThrow());
                assertEquals(1, occurrences(rendered, "only-once"), "cursor prevents replay: " + rendered);
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void disconnectRemovesConsolesAndClosesConnection() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplClient.Handle handle = d.runtime.connect("proj", server.endpoint());
                handle.session().ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                d.runtime.disconnect("proj");
                handle.session().closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                assertFalse(d.runtime.isConnected("proj"));
                assertFalse(d.runtime.outputConsole("proj").isPresent());
                assertFalse(d.runtime.messagesConsole("proj").isPresent());
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void reconnectReplacesConsolesAndResetsMessageCursor() throws Exception {
        try (FakeNreplServer first = new FakeNreplServer(); FakeNreplServer second = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplClient.Handle old = d.runtime.connect("proj", first.endpoint());
                old.session().ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                old.journal().diagnostic("c", "old-message");
                d.runtime.pumpMessages("proj");
                d.drainAll();
                ClojureConsole oldMessages = d.runtime.messagesConsole("proj").orElseThrow();
                oldMessages.relink(); // put it in the buffer list so the retire below is observable
                NreplClient.Handle fresh = d.runtime.connect("proj", second.endpoint());
                fresh.session().ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                d.drainAll(); // let the retire of the replaced consoles run
                assertFalse(Editor.getBufferList().contains(oldMessages),
                        "the replaced console is retired, not left in the list");
                oldMessages.append("late-to-old\n");
                assertFalse(text(oldMessages).contains("late-to-old"),
                        "the retired old console drops late appends");
                fresh.journal().diagnostic("c", "fresh-message");
                d.runtime.pumpMessages("proj");
                d.drainAll();
                String rendered = text(d.runtime.messagesConsole("proj").orElseThrow());
                assertTrue(rendered.contains("fresh-message"), "new console shows new: " + rendered);
            }
            finally {
                d.runtime.close();
            }
        }
    }

    @Test
    void replBufferReceivesRoutedEventsAndIsRetiredOnDisconnect() throws Exception {
        try (FakeNreplServer server = new FakeNreplServer()) {
            Deferred d = new Deferred();
            try {
                NreplClient.Handle handle = d.runtime.connect("proj", server.endpoint());
                handle.session().ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
                ClojureReplBuffer repl = d.runtime.replConsole("proj").orElseThrow();
                repl.showPrompt("user");
                NreplSession.Request eval = handle.session().eval(NreplSession.Role.USER,
                        new NreplSession.Evaluation("(println \"hi\")"));
                server.send(FakeNreplServer.reply(server.next("eval"),
                        Map.of("out", "hi\n", "value", "nil", "status", List.of("done"))));
                eval.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                d.drainAll();
                String rendered = text(repl);
                assertTrue(rendered.contains("hi"), "stdout routed to repl: " + rendered);
                assertTrue(rendered.contains("nil"), "value routed to repl: " + rendered);
                // The done event cleared evaluating and re-showed the prompt.
                assertFalse(repl.isEvaluating());
                assertTrue(repl.hasLiveInput());
                // Disconnect retires the repl buffer.
                repl.relink();
                d.runtime.disconnect("proj");
                handle.session().closed().toCompletableFuture().get(4, TimeUnit.SECONDS);
                d.drainAll();
                assertFalse(Editor.getBufferList().contains(repl),
                        "the repl buffer is retired on disconnect");
                repl.transcriptWrite("late\n");
                assertFalse(text(repl).contains("late"),
                        "the retired repl drops late writes");
            }
            finally {
                d.runtime.close();
            }
        }
    }

    private static int occurrences(String haystack, String needle) {
        int count = 0;
        for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + needle.length()))
            ++count;
        return count;
    }
}
