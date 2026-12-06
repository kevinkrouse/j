/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** A separate JVM so the server's Clojure classes and namespaces never enter the client. */
final class RealNreplServer implements AutoCloseable {
    private static final String READY = "j-test-nrepl-port=";
    private static final String START = """
            (require '[nrepl.server :as nrepl])
            (with-open [server (nrepl/start-server :bind "127.0.0.1" :port 0 %s)]
              (println (str "%s" (:port server))) (flush)
              (.read System/in)
              nil)
            (shutdown-agents)
            """;

    private final Process process;
    private final NreplConnection.Endpoint endpoint;

    private RealNreplServer(Process process, int port) {
        this.process = process;
        this.endpoint = new NreplConnection.Endpoint("127.0.0.1", port);
    }

    static RealNreplServer start(Path directory) throws Exception {
        return start(directory, false);
    }

    static RealNreplServer start(Path directory, boolean cider) throws Exception {
        String classpath = System.getProperty("j.test.nrepl.classpath");
        if (classpath == null || classpath.isBlank())
            throw new IllegalStateException("Missing server classpath; run bb test RealNreplTest");
        String handler = cider ? ":handler (nrepl/default-handler (requiring-resolve 'cider.nrepl/wrap-inspect)"
                + " (requiring-resolve 'cider.nrepl/wrap-macroexpand) (requiring-resolve 'cider.nrepl/wrap-test))" : "";
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", directory.toAbsolutePath() + java.io.File.pathSeparator + classpath,
                "clojure.main", "-e", START.formatted(handler, READY))
                .directory(directory.toFile()).redirectErrorStream(true).start();
        try {
            var port = new CompletableFuture<Integer>();
            Thread.ofVirtual().start(() -> {
                try (var lines = process.inputReader(StandardCharsets.UTF_8)) {
                    for (String line; (line = lines.readLine()) != null;)
                        if (line.startsWith(READY))
                            port.complete(Integer.parseInt(line.substring(READY.length())));
                        else
                            System.err.println(line);
                    port.completeExceptionally(new IOException("nREPL exited without reporting its port"));
                } catch (Exception failure) {
                    port.completeExceptionally(failure);
                }
            });
            return new RealNreplServer(process, port.get(45, TimeUnit.SECONDS));
        } catch (Exception | Error failure) {
            try {
                stop(process);
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    NreplConnection.Endpoint endpoint() { return endpoint; }

    @Override
    public void close() throws Exception {
        try {
            // EOF also releases the child if the test JVM dies.
            process.getOutputStream().close();
            process.waitFor(3, TimeUnit.SECONDS);
        } finally {
            if (process.isAlive())
                stop(process);
        }
    }

    private static void stop(Process process) throws IOException, InterruptedException {
        process.destroyForcibly();
        if (!process.waitFor(5, TimeUnit.SECONDS))
            throw new IOException("nREPL fixture JVM did not exit: " + process.pid());
    }
}
