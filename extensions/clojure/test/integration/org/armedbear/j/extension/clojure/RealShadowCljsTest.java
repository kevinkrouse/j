/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.armedbear.j.extension.clojure.NreplSession.Evaluation;
import org.armedbear.j.extension.clojure.NreplSession.Reply;
import org.armedbear.j.extension.clojure.NreplSession.Request;
import org.armedbear.j.extension.clojure.NreplSession.Role;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * ClojureScript on a real shadow-cljs server: J_TEST_SHADOW_PROJECT names a
 * project whose shadow-cljs.edn has an {@code :app} {@code :node-script}
 * build with {@code demo.main} in {@code src/demo/main.cljs}. A server
 * already answering its {@code .shadow-cljs/nrepl.port} is reused, else
 * {@code npx shadow-cljs server} is started; the build's watch and a node
 * runtime are started when missing. J_TEST_SHADOW_NODE_PATH, when set, is
 * the runtime's NODE_PATH (the node-script output needs {@code ws}).
 */
class RealShadowCljsTest {
    private static final Duration WAIT = Duration.ofSeconds(120);

    @Test
    void cljsSourceEvaluatesOnTheSelectedBuildAndNeverOnTheJvmSession() throws Exception {
        String configured = System.getenv("J_TEST_SHADOW_PROJECT");
        Assumptions.assumeTrue(configured != null && !configured.isBlank(),
                "set J_TEST_SHADOW_PROJECT to a shadow-cljs project with an :app node-script build");
        Path project = Path.of(configured).toAbsolutePath();
        Path portFile = project.resolve(".shadow-cljs/nrepl.port");
        Process server = accepting(portFile) ? null : start(project, List.of("npx", "shadow-cljs", "server"));
        Process node = null;
        try {
            int port = awaitPort(portFile, server);
            try (var session = NreplSession.connect(new NreplConnection.Endpoint("127.0.0.1", port),
                    Duration.ofSeconds(15), RuntimeProfile.AUTO, EndpointSource.SHADOW_PORT_FILE, new NreplJournal(),
                    event -> {})) {
                await(session.ready());
                String userId = session.sessionId(Role.USER).orElseThrow();
                String watch = value(session.eval(Role.USER, new Evaluation("(shadow.cljs.devtools.api/watch :app)")));
                assertTrue(watch.equals(":watching") || watch.equals(":already-watching"), watch);
                if (runtimes(session) == 0)
                    node = start(project, List.of("node", "out/main.js"));
                long deadline = System.nanoTime() + WAIT.toNanos();
                while (runtimes(session) == 0) {
                    assertTrue(System.nanoTime() < deadline, "no :app runtime connected");
                    assertTrue(node == null || node.isAlive(), "the node runtime exited; set J_TEST_SHADOW_NODE_PATH");
                    Thread.sleep(250);
                }

                assertEquals("app", await(session.selectCljsBuild(":app")));
                String cljs = session.cljsSessionId().orElseThrow();
                assertNotEquals(userId, cljs);
                String file = project.resolve("src/demo/main.cljs").toString();
                Request sum = evalCljs(session, new Evaluation("(+ 40 2)", "demo.main", file, 1, 0));
                assertEquals("42", value(sum));
                assertEquals(cljs, sum.sessionId(), "CLJS source goes to the CLJS session");
                assertEquals("\"[object global]\"",
                        value(evalCljs(session, new Evaluation("(str js/global)", "demo.main", file, 1, 0))));
                assertEquals("2", value(evalCljs(session, new Evaluation("(js* \"1+1\")", "demo.main", file, 1, 0))));
                Reply thrown = await(evalCljs(session, new Evaluation("(throw (js/Error. \"boom\"))", "demo.main",
                        file, 1, 0)).result());
                assertTrue(thrown.error());
                assertEquals("boom", thrown.exception());

                Request keyword = evalCljs(session, new Evaluation("(identity :cljs/quit)", "demo.main", file, 1, 0));
                assertEquals(":cljs/quit", value(keyword));
                assertEquals("app", session.cljsBuild().orElseThrow());

                Reply malformed = await(evalCljs(session, new Evaluation("41 (", "demo.main", file, 1, 0)).result());
                assertTrue(malformed.error(), () -> "reader error reported as success: " + malformed);
                Reply compile = await(evalCljs(session,
                        new Evaluation("(if true 1 2 3)", "demo.main", file, 1, 0)).result());
                assertTrue(compile.error(), () -> "compiler error reported as success: " + compile);
                assertNull(compile.value());
                assertTrue(compile.exception().contains("Too many arguments to if"), compile.exception());

                // The JVM user session never received CLJS: it still runs Clojure, and refuses .cljs source.
                assertTrue(value(session.eval(Role.USER, new Evaluation("(clojure-version)"))).startsWith("\"1."));
                ExecutionException refused = assertThrows(ExecutionException.class, () -> await(
                        session.evalSource(Role.USER, new Evaluation("(+ 40 2)", "demo.main", file, 1, 0)).result()));
                assertTrue(refused.getCause().getMessage().contains("CLJS session"), refused.getCause().getMessage());

                // A result still due when the build is selected again is discarded.
                Request slow = evalCljs(session, new Evaluation(
                        "(let [end (+ (js/Date.now) 1500)] (while (< (js/Date.now) end)) :done)", "demo.main", file, 1, 0));
                assertEquals("app", await(session.selectCljsBuild("app")));
                ExecutionException stale = assertThrows(ExecutionException.class, () -> await(slow.result()));
                assertTrue(stale.getCause().getMessage().contains("discarded"), stale.getCause().getMessage());
                Request after = evalCljs(session, new Evaluation("(+ 1 2)", "demo.main", file, 1, 0));
                assertEquals("3", value(after));
                assertNotEquals(cljs, after.sessionId(), "the new selection has its own session");

                await(evalCljs(session, new Evaluation(":cljs/quit", "demo.main", file, 1, 0)).result());
                assertTrue(session.cljsBuild().isEmpty(), "quit must clear the selected build");
                assertThrows(ExecutionException.class, () ->
                        await(evalCljs(session, new Evaluation("(+ 1 2)", "demo.main", file, 1, 0)).result()));
            }
        } finally {
            stop(node);
            stop(server);
        }
    }

    private static int runtimes(NreplSession session) throws Exception {
        return Integer.parseInt(value(session.eval(Role.USER,
                new Evaluation("(count (shadow.cljs.devtools.api/repl-runtimes :app))"))));
    }

    private static Process start(Path project, List<String> command) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(project.toFile()).inheritIO();
        String nodePath = System.getenv("J_TEST_SHADOW_NODE_PATH");
        if (nodePath != null && !nodePath.isBlank())
            builder.environment().put("NODE_PATH", nodePath);
        return builder.start();
    }

    private static int awaitPort(Path portFile, Process server) throws Exception {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!accepting(portFile)) {
            assertTrue(System.nanoTime() < deadline, "shadow-cljs did not open its nREPL port");
            assertTrue(server == null || server.isAlive(), "shadow-cljs server exited");
            Thread.sleep(250);
        }
        return Integer.parseInt(Files.readString(portFile).strip());
    }

    private static boolean accepting(Path portFile) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", Integer.parseInt(Files.readString(portFile).strip())), 500);
            return true;
        } catch (IOException | NumberFormatException missing) {
            return false;
        }
    }

    /** npx and npm exec leave the JVM or node child behind unless it is stopped too. */
    private static void stop(Process process) throws InterruptedException {
        if (process == null)
            return;
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
    }

    private static Request evalCljs(NreplSession session, Evaluation evaluation) {
        return session.evalCljs(session.cljsSelection(), evaluation);
    }

    private static String value(Request request) throws Exception {
        Reply reply = await(request.result());
        assertFalse(reply.error(), reply.status() + " " + reply.exception() + " " + reply.data());
        assertNotNull(reply.value());
        return reply.value();
    }

    private static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(WAIT.toSeconds(), TimeUnit.SECONDS);
    }
}
