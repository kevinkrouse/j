/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureConnectTest {
    @ParameterizedTest
    @CsvSource({
        "localhost:5000, localhost, 5000",
        "127.0.0.1:4000, 127.0.0.1, 4000",
        "myhost:1, myhost, 1",
        "myhost:65535, myhost, 65535",
        "'localhost :7888', localhost, 7888",
        "'  spaced:1234  ', spaced, 1234"
    })
    void parsesHostAndPort(String answer, String host, int port) {
        NreplConnection.Endpoint endpoint = ClojureConnect.parseEndpoint(answer).orElseThrow();
        assertEquals(host, endpoint.host());
        assertEquals(port, endpoint.port());
    }

    @ParameterizedTest
    @ValueSource(strings = {":5000", "5000"})
    void emptyOrBarePortDefaultsToLoopback(String answer) {
        NreplConnection.Endpoint endpoint = ClojureConnect.parseEndpoint(answer).orElseThrow();
        assertEquals("127.0.0.1", endpoint.host());
        assertEquals(5000, endpoint.port());
    }

    @Test
    void barePortDefaultsToLoopback() {
        NreplConnection.Endpoint endpoint = ClojureConnect.parseEndpoint("44444").orElseThrow();
        assertEquals("127.0.0.1", endpoint.host());
        assertEquals(44444, endpoint.port());
    }

    @ParameterizedTest
    @ValueSource(strings = {"host:0", "host:65536", "host:-1", "host:abc", "", "   ", "host:", ":"})
    void invalidEndpointIsRejected(String answer) {
        assertTrue(ClojureConnect.parseEndpoint(answer).isEmpty(), "accepted: " + answer);
    }

    @Test
    void nullAnswerIsRejected() {
        assertTrue(ClojureConnect.parseEndpoint(null).isEmpty());
    }

    @Test
    void projectDirectoryFindsNearestMarker(@TempDir Path root) throws IOException {
        Files.createFile(root.resolve("deps.edn"));
        Path deep = Files.createDirectories(root.resolve("src/main"));
        Path file = deep.resolve("App.clj");
        assertEquals(Optional.of(root.toRealPath()), ClojureConnect.projectDirectory(file.toString()));
    }

    @Test
    void projectDirectoryFallsBackToContainingDirectory(@TempDir Path root) throws IOException {
        Path file = root.resolve("loose.clj");
        assertEquals(Optional.of(root.toRealPath()), ClojureConnect.projectDirectory(file.toString()));
    }

    @Test
    void aDirectoryBufferKeysToItsOwnMarker(@TempDir Path root) throws IOException {
        // A directory buffer's file is the directory itself; the walk must start
        // there, not at its parent, so a marker in that directory is found.
        Files.createFile(root.resolve("deps.edn"));
        assertEquals(Optional.of(root.toRealPath()), ClojureConnect.projectDirectory(root.toString()));
    }

    @Test
    void aDirectoryBufferWithoutAMarkerFallsBackToItself(@TempDir Path root) throws IOException {
        assertEquals(Optional.of(root.toRealPath()), ClojureConnect.projectDirectory(root.toString()));
    }

    @Test
    void nullOrFilelessBufferHasNoProjectDirectory() {
        assertTrue(ClojureConnect.projectDirectory(null).isEmpty());
        assertTrue(ClojureConnect.projectDirectory("noDir").isEmpty());
    }

    @Test
    void connectOptionsAcceptEndpointAndProfileInEitherOrder() {
        ClojureConnect.Options both = ClojureConnect.parseOptions("switch-capable host:7888").orElseThrow();
        assertEquals(new NreplConnection.Endpoint("host", 7888), both.endpoint().orElseThrow());
        assertEquals(RuntimeProfile.SWITCH_CAPABLE, both.profile().orElseThrow());
        ClojureConnect.Options port = ClojureConnect.parseOptions(" 7888  clj ").orElseThrow();
        assertEquals(new NreplConnection.Endpoint("127.0.0.1", 7888), port.endpoint().orElseThrow());
        assertEquals(RuntimeProfile.CLJ, port.profile().orElseThrow());
        ClojureConnect.Options none = ClojureConnect.parseOptions(null).orElseThrow();
        assertTrue(none.endpoint().isEmpty() && none.profile().isEmpty());
        ClojureConnect.Options profileOnly = ClojureConnect.parseOptions("auto").orElseThrow();
        assertTrue(profileOnly.endpoint().isEmpty());
        assertEquals(RuntimeProfile.AUTO, profileOnly.profile().orElseThrow());
        ClojureConnect.Options spaced = ClojureConnect.parseOptions("localhost :7888").orElseThrow();
        assertEquals(new NreplConnection.Endpoint("localhost", 7888), spaced.endpoint().orElseThrow());
        assertTrue(spaced.profile().isEmpty());
        ClojureConnect.Options split = ClojureConnect.parseOptions("localhost : 7888").orElseThrow();
        assertEquals(new NreplConnection.Endpoint("localhost", 7888), split.endpoint().orElseThrow());
        ClojureConnect.Options afterColon = ClojureConnect.parseOptions("localhost: 7888").orElseThrow();
        assertEquals(new NreplConnection.Endpoint("localhost", 7888), afterColon.endpoint().orElseThrow());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "7888 9999", "clj auto", "bogus", "7888 cljs", "7888 :9999"})
    void connectOptionsRejectUnusableOrRepeatedTokens(String argument) {
        assertTrue(ClojureConnect.parseOptions(argument).isEmpty(), argument);
    }

    @Test
    void loopbackEndpointOnHintedPortInheritsHintProvenance() {
        Optional<EndpointHints.Hint> shadow = Optional.of(new EndpointHints.Hint(9630, EndpointSource.SHADOW_PORT_FILE));
        assertEquals(EndpointSource.SHADOW_PORT_FILE,
                ClojureConnect.sourceOf(new NreplConnection.Endpoint("127.0.0.1", 9630), shadow));
        assertEquals(EndpointSource.SHADOW_PORT_FILE,
                ClojureConnect.sourceOf(new NreplConnection.Endpoint("localhost", 9630), shadow));
        assertEquals(EndpointSource.GENERIC,
                ClojureConnect.sourceOf(new NreplConnection.Endpoint("127.0.0.1", 9631), shadow));
        assertEquals(EndpointSource.GENERIC,
                ClojureConnect.sourceOf(new NreplConnection.Endpoint("remote", 9630), shadow));
        assertEquals(EndpointSource.GENERIC,
                ClojureConnect.sourceOf(new NreplConnection.Endpoint("127.0.0.1", 9630), Optional.empty()));
    }
}
