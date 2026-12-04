/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;

/**
 * Jack-in through the real Clojure CLI: a plain deps.edn with no nREPL alias,
 * and a selected user alias whose own main would otherwise win. Needs
 * {@code clojure} on the PATH, or J_TEST_CLOJURE naming it.
 */
public class RealJackInTest {
    private static final Duration WAIT = Duration.ofSeconds(120);

    private static String clojure() {
        String explicit = System.getenv("J_TEST_CLOJURE");
        if (explicit != null && !explicit.isBlank())
            return explicit;
        for (String dir : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator))
            if (Files.isExecutable(Path.of(dir, "clojure")))
                return Path.of(dir, "clojure").toString();
        return null;
    }

    private static boolean refused(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 500);
            return false;
        } catch (IOException expected) {
            return true;
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"cider", "bare"})
    void cliJackInStartsNreplDespiteAConflictingUserAlias(String profile, @TempDir Path directory) throws Exception {
        String clojure = clojure();
        assumeTrue(clojure != null, "no clojure executable");
        Files.writeString(directory.resolve("deps.edn"),
                "{:paths [\"src\"] :aliases {:app {:main-opts [\"-m\" \"no.such.main\"]}}}");
        Files.createDirectories(directory.resolve("src"));
        Map<String, String> preferences = new HashMap<>(Map.of(ClojureLaunchPlan.CLOJURE_PREFERENCE, clojure,
                ClojureLaunchPlan.ALIASES_PREFERENCE, "app", ClojureLaunchPlan.PROFILE_PREFERENCE, profile));
        var plan = ClojureLaunchPlan.discover(directory, preferences::get, null).plan("clj");
        StringBuilder output = new StringBuilder();
        int port;
        try (var process = OwnedClojureProcess.start(plan.argv(), plan.directory(), plan.portFile(), WAIT, chunk -> {
            synchronized (output) {
                output.append(chunk);
            }
        })) {
            port = process.ready().toCompletableFuture().get(WAIT.toSeconds(), TimeUnit.SECONDS).port();
            NreplSession session = NreplSession.connect(new NreplConnection.Endpoint("127.0.0.1", port),
                    Duration.ofSeconds(30), new NreplJournal(), event -> {});
            try {
                session.ready().toCompletableFuture().get(30, TimeUnit.SECONDS);
                var reply = session.eval(NreplSession.Role.USER, new NreplSession.Evaluation("(+ 1 2)"))
                        .result().toCompletableFuture().get(30, TimeUnit.SECONDS);
                assertEquals("3", reply.value());
                // The advertised operations, not the launch recipe, say whether injection worked.
                boolean cider = session.capabilities().contains("cider/info") || session.capabilities().contains("info");
                assertEquals(profile.equals("cider"), cider, session.capabilities().toString());
            } finally {
                session.close();
            }
        } finally {
            synchronized (output) {
                System.err.print(output);
            }
        }
        assertTrue(refused(port), "the owned server's port is released");
        assertFalse(Files.exists(plan.portFile()), "the launch's port file is removed");
        assertEquals("{:paths [\"src\"] :aliases {:app {:main-opts [\"-m\" \"no.such.main\"]}}}",
                Files.readString(directory.resolve("deps.edn")), "the project's deps file is never edited");
    }
}
