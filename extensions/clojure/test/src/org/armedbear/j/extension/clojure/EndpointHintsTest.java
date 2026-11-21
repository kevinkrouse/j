/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class EndpointHintsTest {
    @Test
    void readsNreplPort(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve(".nrepl-port"), "50001\n");
        assertEquals(OptionalInt.of(50001), EndpointHints.read(root));
    }

    @Test
    void nreplPortTakesPrecedenceOverShadow(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve(".nrepl-port"), "40000");
        Path shadow = Files.createDirectories(root.resolve(".shadow-cljs"));
        Files.writeString(shadow.resolve("nrepl.port"), "40001");
        assertEquals(OptionalInt.of(40000), EndpointHints.read(root));
    }

    @Test
    void fallsBackToShadowPort(@TempDir Path root) throws IOException {
        Path shadow = Files.createDirectories(root.resolve(".shadow-cljs"));
        Files.writeString(shadow.resolve("nrepl.port"), "44444");
        assertEquals(OptionalInt.of(44444), EndpointHints.read(root));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "65536", "abc", "", "   ", "1.5", "99999999999999"})
    void invalidPortIsRejected(String value, @TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve(".nrepl-port"), value);
        assertTrue(EndpointHints.read(dir).isEmpty(), "accepted invalid port: " + value);
    }

    @Test
    void invalidNreplPortFallsThroughToValidShadow(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve(".nrepl-port"), "0");
        Path shadow = Files.createDirectories(root.resolve(".shadow-cljs"));
        Files.writeString(shadow.resolve("nrepl.port"), "45000");
        assertEquals(OptionalInt.of(45000), EndpointHints.read(root));
    }

    @Test
    void missingFilesReturnEmpty(@TempDir Path root) {
        assertTrue(EndpointHints.read(root).isEmpty());
    }
}
