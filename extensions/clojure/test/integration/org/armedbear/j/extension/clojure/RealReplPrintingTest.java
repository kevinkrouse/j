/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.armedbear.j.extension.clojure.NreplSession.Evaluation;
import org.armedbear.j.extension.clojure.NreplSession.Event;
import org.armedbear.j.extension.clojure.NreplSession.Kind;
import org.armedbear.j.extension.clojure.NreplSession.Request;
import org.armedbear.j.extension.clojure.NreplSession.Role;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RealReplPrintingTest {
    private static final String FORM = """
            (array-map :first "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                       :second "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                       :third "cccccccccccccccccccccccccccccc")
            """;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interactiveRequestsPrettyPrintValuesButNotOutput(boolean cider, @TempDir Path directory) throws Exception {
        var events = new ConcurrentLinkedQueue<Event>();
        try (var server = RealNreplServer.start(directory, cider);
             var session = NreplSession.connect(server.endpoint(), Duration.ofSeconds(15), new NreplJournal(), events::add)) {
            await(session.ready());
            String value = value(session.evalInteractive(new Evaluation("""
                    (do (println ":stdout 123")
                        (binding [*out* *err*] (println ":stderr 456"))
                    """ + FORM + ")")));
            assertTrue(value.startsWith("{:first \"aaa"), value);
            assertTrue(value.lines().anyMatch(line -> line.stripLeading().startsWith(":second \"bbb")), value);
            assertTrue(value.lines().anyMatch(line -> line.stripLeading().startsWith(":third \"ccc")), value);
            assertEquals(":stdout 123\n", text(events, Kind.OUT));
            assertEquals(":stderr 456\n", text(events, Kind.ERR));

            String file = directory.resolve("source.clj").toString();
            assertEquals(value, value(session.evalInteractiveSource(new Evaluation(FORM, "user", file, 1, 0))));
            assertEquals(value, value(session.loadFileInteractive(FORM, file, "source.clj")));
            assertEquals("{:first \"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\", :second \"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\","
                    + " :third \"cccccccccccccccccccccccccccccc\"}", value(session.eval(Role.USER, new Evaluation(FORM))),
                    "the raw API still returns the single-line representation");

            Request large = session.evalInteractive(new Evaluation("(.repeat \"x\" 1100000)"));
            String preview = value(large);
            assertTrue(preview.startsWith("\"xxx") && preview.length() < 1100000,
                    "keep a preview of the value instead of dropping or returning it in full");
            assertTrue(events.stream().anyMatch(event -> event.kind() == Kind.ERR
                    && large.id().equals(event.requestId()) && event.text().contains("truncated")),
                    "truncation is visible in the REPL");
            assertEquals("42", value(session.evalInteractive(new Evaluation("(+ 40 2)"))));
        }
    }

    private static String text(ConcurrentLinkedQueue<Event> events, Kind kind) {
        return events.stream().filter(event -> event.kind() == kind).map(Event::text).collect(Collectors.joining());
    }

    private static String value(Request request) throws Exception {
        var reply = await(request.result());
        assertFalse(reply.error(), reply.status().toString());
        assertNotNull(reply.value());
        return reply.value();
    }

    private static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(15, TimeUnit.SECONDS);
    }
}
