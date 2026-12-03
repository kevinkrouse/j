/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCandidate;
import org.armedbear.j.CompletionRequest;
import org.armedbear.j.extension.clojure.NreplSession.Evaluation;
import org.armedbear.j.extension.clojure.NreplSession.Event;
import org.armedbear.j.extension.clojure.NreplSession.Kind;
import org.armedbear.j.extension.clojure.NreplSession.Reply;
import org.armedbear.j.extension.clojure.NreplSession.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Wire contracts that cannot be established by a simulated nREPL server. */
public class RealNreplTest {
    private static final Duration WAIT = Duration.ofSeconds(30);
    private static final String NS_FORM = "(ns app.core (:require [clojure.string :as str]))";

    @TempDir
    Path tempDir;

    private RealNreplServer server;
    private NreplSession session;
    private final List<Event> events = new ArrayList<>();

    @BeforeEach
    void connect() throws Exception {
        server = RealNreplServer.start(tempDir);
        session = NreplSession.connect(server.endpoint(), WAIT, new NreplJournal(), this::record);
        value(session.ready());
    }

    @AfterEach
    void disconnect() throws Exception {
        try {
            if (session != null) {
                session.close();
                value(session.closed());
            }
        }
        finally {
            if (server != null)
                server.close();
        }
    }

    @Test
    void namespaceBootstrapScopedEvalAndPersistentSwitch() throws Exception {
        assertEquals("user", value(eval(Role.USER, "(ns-name *ns*)", null)).value());
        assertEquals("false", value(eval(Role.TOOLING, "(boolean (find-ns 'app.core))", "user")).value());
        String tooling = session.sessionId(Role.TOOLING).orElseThrow();
        try (ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor()) {
            NamespaceSetup setup = new NamespaceSetup(session, Runnable::run, timer, WAIT, WAIT, ignored -> {});
            try {
                value(setup.ensure("app.core", NS_FORM, false));
            } finally {
                setup.invalidate();
            }
        }
        synchronized (events) {
            assertTrue(events.stream().anyMatch(e -> e.kind() == Kind.NAMESPACE && e.role() == Role.TOOLING
                    && tooling.equals(e.sessionId()) && "app.core".equals(e.text())), "setup ran on the tooling clone");
        }
        Reply scoped = value(eval(Role.USER, "[(str/join \"-\" [1 2]) (ns-name *ns*)]", "app.core"));
        assertEquals("[\"1-2\" app.core]", scoped.value());
        assertEquals("user", session.namespace(Role.USER).orElseThrow());
        assertEquals("user", value(eval(Role.USER, "(ns-name *ns*)", null)).value());
        assertFalse(value(eval(Role.USER, "(in-ns 'app.core)", null)).error());
        assertEquals("app.core", session.namespace(Role.USER).orElseThrow());
        assertEquals("app.core", value(eval(Role.USER, "(ns-name *ns*)", null)).value());
    }

    private static final CancellationToken active = new CancellationToken() {
        public boolean isCancelled() { return false; }
        public AutoCloseable onCancel(Runnable callback) { return () -> {}; }
    };

    @Test
    void bareDocumentationResolvesAliasesWithoutCreatingNamespaces() throws Exception {
        String tooling = session.sessionId(Role.TOOLING).orElseThrow();
        var init = eval(Role.USER, "(do (require '[clojure.string :as s]) :ready)", null);
        assertFalse(value(init).error());
        String doc = value(session.documentation(tooling, "user", "s/join", active)).markdown();
        assertTrue(doc.startsWith("# clojure.string/join\n\n```clojure\n"), doc);
        assertTrue(doc.contains("[coll]"), doc);
        assertTrue(doc.contains("separator"), doc);
        String signature = value(session.signature(tooling, "user", "s/join", active));
        assertTrue(signature.startsWith("clojure.string/join "), signature);
        assertTrue(signature.contains("[coll]") && signature.contains("[separator coll]"), signature);
        assertFalse(signature.contains("\n") || signature.contains("Returns"), signature);
        assertThrows(ExecutionException.class, () -> value(session.documentation(tooling, "user", "absent-var", active)));
        assertInstanceOf(NreplSession.MissingCompletionNamespace.class, assertThrows(ExecutionException.class,
                () -> value(session.documentation(tooling, "absent.doc", "map", active))).getCause());
        assertEquals("nil", value(eval(Role.USER, "(find-ns 'absent.doc)", null)).value());
    }

    @Test
    void javaClassesResolveThroughImportsAndQualifiedNames() throws Exception {
        String tooling = session.sessionId(Role.TOOLING).orElseThrow();
        var integer = value(session.javaClass(tooling, "user", "Integer", active));
        assertEquals("java.lang.Integer", integer.name());
        assertFalse(integer.javaVersion().isBlank());
        assertEquals("java.util.ArrayList", value(session.javaClass(tooling, "user", "java.util.ArrayList", active)).name());
        assertEquals("java.util.Map$Entry", value(session.javaClass(tooling, "user", "java.util.Map$Entry", active)).name());
        org.junit.jupiter.api.Assertions.assertNull(value(session.javaClass(tooling, "user", "map", active)));
        org.junit.jupiter.api.Assertions.assertNull(value(session.javaClass(tooling, "user", "no.such.Klass", active)));
        String home = value(session.javaHome(tooling, "user", active));
        assertTrue(java.nio.file.Files.isDirectory(java.nio.file.Path.of(home)), home);
    }

    @Test
    void definitionsPlaceJarAndLoadedFileVars(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        String tooling = session.sessionId(Role.TOOLING).orElseThrow();
        var map = value(session.definition(tooling, "user", "map", active));
        assertEquals("clojure.core/map", map.name());
        assertTrue(map.file().startsWith("jar:file:") && map.file().endsWith("!/clojure/core.clj"), map.file());
        assertTrue(map.line() > 0);
        String target = ClojureDefinitions.target(map.file(), map.line());
        assertTrue(target.startsWith("jar:file:") && target.endsWith("!/clojure/core.clj#L" + map.line()), target);

        java.nio.file.Path source = java.nio.file.Files.writeString(dir.resolve("defs.clj"),
                "(ns app.defs)\n\n(defn here [] 1)\n");
        assertFalse(value(eval(Role.USER, "(load-file \"" + source.toString().replace("\\", "\\\\") + "\")", null)).error());
        var here = value(session.definition(tooling, "user", "app.defs/here", active));
        assertEquals("app.defs/here", here.name());
        assertEquals(3, here.line());
        assertEquals(org.armedbear.j.FollowLink.fileTarget(org.armedbear.j.File.getInstance(source.toString()), "L3"),
                ClojureDefinitions.target(here.file(), here.line()));
        assertThrows(ExecutionException.class, () -> value(session.definition(tooling, "user", "absent-var", active)));
    }

    @Test
    void qualifiedPrefixesListAliasPublicsAndOnlyPublicClassStatics() throws Exception {
        String tooling = session.sessionId(Role.TOOLING).orElseThrow();
        assertFalse(value(eval(Role.USER, "(require '[clojure.string :as str])", "user")).error());
        var vars = value(session.complete(tooling, "user", "str/", active)).stream().map(CompletionCandidate::text).toList();
        assertTrue(vars.containsAll(List.of("str/join", "str/blank?", "str/upper-case")), vars.toString());
        assertTrue(vars.stream().allMatch(name -> name.startsWith("str/")));

        Set<String> expected = new HashSet<>();
        for (var method : Integer.class.getMethods())
            if (Modifier.isStatic(method.getModifiers()))
                expected.add("Integer/" + method.getName());
        for (var field : Integer.class.getFields())
            if (Modifier.isStatic(field.getModifiers()))
                expected.add("Integer/" + field.getName());
        var members = value(session.complete(tooling, "user", "Integer/", active));
        assertEquals(expected, members.stream().map(CompletionCandidate::text).collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void popupProviderFindsCandidatesMissedByTypedWireQueriesAndPreviewsTheSelection() throws Exception {
        assertFalse(value(eval(Role.USER, NS_FORM, null)).error());
        Path project = tempDir.toRealPath();
        Files.writeString(project.resolve("deps.edn"), "{}");
        String key = ProjectDiscovery.key(project);
        var runtimeField = ClojureExtension.class.getDeclaredField("runtime");
        runtimeField.setAccessible(true);
        Object previous = runtimeField.get(null);
        try (ClojureRuntime runtime = new ClojureRuntime(ignored -> {}, 100)) {
            runtimeField.set(null, runtime);
            NreplSession connected = runtime.connect(key, server.endpoint());
            value(connected.ready());
            String tooling = connected.sessionId(Role.TOOLING).orElseThrow();
            var context = ClojureCompletionContext.sourceContext(project.resolve("source.clj").toString());
            for (String[] pair : List.of(new String[]{"str/jn", "str/join"},
                    new String[]{"Integer/psInt", "Integer/parseInt"}, new String[]{"apv", "mapv"})) {
                String prefix = pair[0];
                String expected = pair[1];
                assertFalse(value(connected.complete(tooling, "app.core", prefix, active)).stream()
                        .anyMatch(candidate -> candidate.text().equals(expected)), "not a miss on the pinned server: " + prefix);

                String source = "(ns app.core)\n" + prefix;
                var request = new CompletionRequest(source, 1, source.length(), prefix, context);
                var candidates = value(ClojureCompletions.complete(request, active));
                var selected = candidates.stream().filter(candidate -> candidate.text().equals(expected)).findFirst();
                assertTrue(selected.isPresent(), () -> prefix + " did not find " + expected + ": " + candidates);
                int slash = prefix.indexOf('/');
                if (slash >= 0) {
                    String qualifier = prefix.substring(0, slash + 1);
                    assertTrue(candidates.stream().allMatch(candidate -> candidate.text().startsWith(qualifier)));
                }
                if (prefix.equals("str/jn")) {
                    String preview = value(ClojureCompletions.documentation(request, selected.orElseThrow(), active));
                    assertTrue(preview.startsWith("# clojure.string/join\n"), preview);
                    assertTrue(preview.contains("[separator coll]"), preview);
                    assertTrue(preview.contains("Returns"), preview);
                }
            }
        } finally {
            runtimeField.set(null, previous);
        }
    }

    @Test
    void bareCompletionUsesTheRequestedNamespaceAndNeverCreatesAMissingOne() throws Exception {
        String tooling = session.sessionId(Role.TOOLING).orElseThrow();
        assertFalse(value(eval(Role.USER, "(def j-only-in-user 1)", null)).error());
        var missing = assertThrows(ExecutionException.class,
                () -> value(session.complete(tooling, "absent.core", "j-only-in-", active)));
        assertInstanceOf(NreplSession.MissingCompletionNamespace.class, missing.getCause());
        assertEquals("nil", value(eval(Role.USER, "(find-ns 'absent.core)", null)).value());

        // A namespace can exist without its file ever having been loaded.
        assertFalse(value(eval(Role.USER, "(intern (create-ns 'partial.core) 'j-only-in-partial 2)", null)).error());
        var candidates = value(session.complete(tooling, "partial.core", "j-only-in-", active));
        assertTrue(candidates.stream().anyMatch(c -> c.text().equals("j-only-in-partial")));
        assertFalse(candidates.stream().anyMatch(c -> c.text().equals("j-only-in-user")));
        assertEquals("user", value(eval(Role.USER, "(ns-name *ns*)", null)).value());
    }

    @Test
    void readLineTakesInputThenAnswersNilAtEofAfterNeedInput() throws Exception {
        NreplSession.Request line = eval(Role.USER, "(read-line)", null);
        await(() -> seen(line.id(), Kind.NEED_INPUT), "read-line did not ask for input");
        assertTrue(session.inputWaiting(Role.USER));
        assertFalse(value(session.stdin(Role.USER, "hello\n")).error());
        assertEquals("\"hello\"", value(line).value());
        assertFalse(session.inputWaiting(Role.USER));

        NreplSession.Request eof = eval(Role.USER, "(read-line)", null);
        await(() -> seen(eof.id(), Kind.NEED_INPUT), "the second read-line did not ask for input");
        assertTrue(session.inputWaiting(Role.USER));
        // An empty stdin payload is the runtime's EOF, as the REPL's Ctrl-D sends it.
        assertFalse(value(session.stdin(Role.USER, "")).error());
        Reply answer = value(eof);
        assertFalse(answer.error());
        assertEquals("nil", answer.value());
        assertFalse(session.inputWaiting(Role.USER));
    }

    @Test
    void lateFutureOutputArrivesAfterDoneForOriginatingRequest() throws Exception {
        String userSession = session.sessionId(Role.USER).orElseThrow();
        NreplSession.Request origin = eval(Role.USER,
                "(do (def release (promise)) (future (print @release) (flush)) :started)", null);
        assertEquals(":started", value(origin).value());
        await(() -> seen(origin.id(), Kind.DONE), "the originating eval did not report DONE");
        // The future is parked on the promise, so none of its output can exist yet.
        assertEquals("", output(origin.id()));

        // A second eval releases the promise; its own reply carries none of the output.
        NreplSession.Request deliver = eval(Role.USER, "(deliver release \"late\")", null);
        assertFalse(value(deliver).error());
        await(() -> output(origin.id()).equals("late"),
                "the future's output never arrived for the originating request");
        synchronized (events) {
            assertEquals("", output(deliver.id()));
            for (Event event : events)
                if (event.kind() == Kind.OUT && origin.id().equals(event.requestId())) {
                    assertEquals(Role.USER, event.role());
                    assertEquals(userSession, event.sessionId());
                }
        }
    }

    private void record(Event event) {
        synchronized (events) {
            events.add(event);
            events.notifyAll();
        }
    }

    private NreplSession.Request eval(Role role, String code, String namespace) {
        return session.eval(role, new Evaluation(code, namespace, null, 1, 0));
    }

    private static Reply value(NreplSession.Request request) throws Exception {
        return value(request.result());
    }

    private static <T> T value(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
    }

    private boolean seen(String requestId, Kind kind) {
        synchronized (events) {
            for (Event event : events)
                if (event.kind() == kind && requestId.equals(event.requestId()))
                    return true;
            return false;
        }
    }

    /** Everything the request's stdout produced so far, in arrival order. */
    private String output(String requestId) {
        StringBuilder text = new StringBuilder();
        synchronized (events) {
            for (Event event : events)
                if (event.kind() == Kind.OUT && requestId.equals(event.requestId()))
                    text.append(event.text());
        }
        return text.toString();
    }

    /** Waits for the condition, woken by each event, failing after {@link #WAIT}. */
    private void await(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        synchronized (events) {
            while (!condition.getAsBoolean()) {
                long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remaining <= 0)
                    fail(message + " within " + WAIT);
                events.wait(remaining);
            }
        }
    }
}
