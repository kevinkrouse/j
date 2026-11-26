/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Function;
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

    private static final Function<Path, Optional<Path>> NO_ASSOCIATIONS = start -> Optional.empty();

    private static Optional<Path> directory(String filePath, Function<Path, Optional<Path>> associated) {
        return ClojureConnect.projectKey(filePath, associated).map(ClojureConnect.ProjectKey::directory);
    }

    private static Optional<Path> directory(String filePath) {
        return directory(filePath, NO_ASSOCIATIONS);
    }

    @Test
    void projectDirectoryFindsNearestMarker(@TempDir Path root) throws IOException {
        Files.createFile(root.resolve("deps.edn"));
        Path deep = Files.createDirectories(root.resolve("src/main"));
        Path file = deep.resolve("App.clj");
        assertEquals(Optional.of(root.toRealPath()), directory(file.toString()));
    }

    @Test
    void projectDirectoryFallsBackToContainingDirectory(@TempDir Path root) throws IOException {
        Path file = root.resolve("loose.clj");
        assertEquals(Optional.of(new ClojureConnect.ProjectKey(root.toRealPath(), ClojureConnect.KeySource.FALLBACK)),
                ClojureConnect.projectKey(file.toString(), NO_ASSOCIATIONS));
    }

    @Test
    void aDirectoryBufferKeysToItsOwnMarker(@TempDir Path root) throws IOException {
        // A directory buffer's file is the directory itself; the walk must start
        // there, not at its parent, so a marker in that directory is found.
        Files.createFile(root.resolve("deps.edn"));
        assertEquals(Optional.of(root.toRealPath()), directory(root.toString()));
    }

    @Test
    void aDirectoryBufferWithoutAMarkerFallsBackToItself(@TempDir Path root) throws IOException {
        assertEquals(Optional.of(root.toRealPath()), directory(root.toString()));
    }

    @Test
    void nullOrFilelessBufferHasNoProjectDirectory() {
        assertTrue(directory(null).isEmpty());
        assertTrue(directory("noDir").isEmpty());
    }

    @Test
    void associationBeatsParentFallback(@TempDir Path root, @TempDir Path state) throws IOException {
        ClojureAssociations store = new ClojureAssociations(state.resolve("associations"));
        Path scratch = Files.createDirectories(root.resolve("a"));
        store.put(scratch, new NreplConnection.Endpoint("127.0.0.1", 7888));
        assertEquals(Optional.of(new ClojureConnect.ProjectKey(scratch.toRealPath(), ClojureConnect.KeySource.ASSOCIATION)),
                ClojureConnect.projectKey(scratch.resolve("x.clj").toString(), store::associatedDirectory));
    }

    @Test
    void deeperFileUnderAssociatedDirectoryKeysToIt(@TempDir Path root, @TempDir Path state) throws IOException {
        // The connected buffer /a/x.clj and a later /a/sub/y.clj share one key,
        // so the deeper buffer finds the connection instead of "Not connected".
        ClojureAssociations store = new ClojureAssociations(state.resolve("associations"));
        Path scratch = Files.createDirectories(root.resolve("a"));
        Path sub = Files.createDirectories(scratch.resolve("sub"));
        store.put(scratch, new NreplConnection.Endpoint("127.0.0.1", 7888));
        Optional<Path> connected = directory(scratch.resolve("x.clj").toString(), store::associatedDirectory);
        assertEquals(Optional.of(scratch.toRealPath()), directory(sub.resolve("y.clj").toString(), store::associatedDirectory));
        assertEquals(connected, directory(sub.toString(), store::associatedDirectory));
        assertEquals(Optional.of(root.toRealPath()), directory(root.resolve("z.clj").toString(), store::associatedDirectory),
                "a sibling outside the associated directory keeps the fallback");
    }

    @Test
    void markerBeatsAssociation(@TempDir Path root, @TempDir Path state) throws IOException {
        ClojureAssociations store = new ClojureAssociations(state.resolve("associations"));
        Path scratch = Files.createDirectories(root.resolve("a"));
        store.put(scratch, new NreplConnection.Endpoint("127.0.0.1", 7888));
        // A marker nearer than the association takes precedence.
        Path project = Files.createDirectories(scratch.resolve("proj"));
        Files.createFile(project.resolve("deps.edn"));
        Path source = Files.createDirectories(project.resolve("src"));
        assertEquals(Optional.of(new ClojureConnect.ProjectKey(project.toRealPath(), ClojureConnect.KeySource.MARKER)),
                ClojureConnect.projectKey(source.resolve("core.clj").toString(), store::associatedDirectory));
        // A marker in the associated directory itself wins too.
        Files.createFile(scratch.resolve("bb.edn"));
        assertEquals(Optional.of(new ClojureConnect.ProjectKey(scratch.toRealPath(), ClojureConnect.KeySource.MARKER)),
                ClojureConnect.projectKey(scratch.resolve("x.clj").toString(), store::associatedDirectory));
    }

    @Test
    void associationNearerThanAMarkerWins(@TempDir Path root, @TempDir Path state) throws IOException {
        // Only a nearer marker takes precedence: an association below a
        // project root keys its buffers to the associated directory.
        ClojureAssociations store = new ClojureAssociations(state.resolve("associations"));
        Files.createFile(root.resolve("deps.edn"));
        Path scratch = Files.createDirectories(root.resolve("scratch"));
        store.put(scratch, new NreplConnection.Endpoint("127.0.0.1", 7888));
        assertEquals(Optional.of(new ClojureConnect.ProjectKey(scratch.toRealPath(), ClojureConnect.KeySource.ASSOCIATION)),
                ClojureConnect.projectKey(scratch.resolve("x.clj").toString(), store::associatedDirectory));
        assertEquals(Optional.of(root.toRealPath()),
                directory(root.resolve("y.clj").toString(), store::associatedDirectory));
    }

    @Test
    void associationSurvivesSymlinkedBufferPath(@TempDir Path root, @TempDir Path state) throws IOException {
        ClojureAssociations store = new ClojureAssociations(state.resolve("associations"));
        Path real = Files.createDirectories(root.resolve("real"));
        Path sub = Files.createDirectories(real.resolve("sub"));
        Path link = Files.createSymbolicLink(root.resolve("link"), real);
        store.put(link, new NreplConnection.Endpoint("localhost", 7888));
        assertEquals(Optional.of(real.toRealPath()),
                directory(sub.resolve("y.clj").toString(), store::associatedDirectory));
        assertEquals(Optional.of(real.toRealPath()),
                directory(link.resolve("sub").resolve("y.clj").toString(), store::associatedDirectory));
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
