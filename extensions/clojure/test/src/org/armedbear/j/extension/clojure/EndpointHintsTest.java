/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class EndpointHintsTest {
    @Test
    void readsNreplPort(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve(".nrepl-port"), "50001\n");
        assertEquals(50001, EndpointHints.hint(root).map(EndpointHints.Hint::port).orElseThrow());
    }

    @Test
    void nreplPortTakesPrecedenceOverShadow(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve(".nrepl-port"), "40000");
        Path shadow = Files.createDirectories(root.resolve(".shadow-cljs"));
        Files.writeString(shadow.resolve("nrepl.port"), "40001");
        assertEquals(40000, EndpointHints.hint(root).map(EndpointHints.Hint::port).orElseThrow());
    }

    @Test
    void fallsBackToShadowPort(@TempDir Path root) throws IOException {
        Path shadow = Files.createDirectories(root.resolve(".shadow-cljs"));
        Files.writeString(shadow.resolve("nrepl.port"), "44444");
        assertEquals(44444, EndpointHints.hint(root).map(EndpointHints.Hint::port).orElseThrow());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "65536", "abc", "", "   ", "1.5", "99999999999999"})
    void invalidPortIsRejected(String value, @TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve(".nrepl-port"), value);
        assertTrue(EndpointHints.hint(dir).isEmpty(), "accepted invalid port: " + value);
    }

    @Test
    void invalidNreplPortFallsThroughToValidShadow(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve(".nrepl-port"), "0");
        Path shadow = Files.createDirectories(root.resolve(".shadow-cljs"));
        Files.writeString(shadow.resolve("nrepl.port"), "45000");
        assertEquals(45000, EndpointHints.hint(root).map(EndpointHints.Hint::port).orElseThrow());
    }

    @Test
    void missingFilesReturnEmpty(@TempDir Path root) {
        assertTrue(EndpointHints.hint(root).isEmpty());
    }

    @Test
    void hintCarriesProvenance(@TempDir Path root) throws IOException {
        Path shadow = Files.createDirectories(root.resolve(".shadow-cljs"));
        Files.writeString(shadow.resolve("nrepl.port"), "44444");
        assertEquals(new EndpointHints.Hint(44444, EndpointSource.SHADOW_PORT_FILE), EndpointHints.hint(root).orElseThrow());
        Files.writeString(root.resolve(".nrepl-port"), "40000");
        assertEquals(new EndpointHints.Hint(40000, EndpointSource.GENERIC), EndpointHints.hint(root).orElseThrow());
    }

    @Test
    void nreplPortNamingTheShadowPortIsAShadowEndpoint(@TempDir Path root) throws IOException {
        // shadow-cljs writes both files with the same port.
        Path shadow = Files.createDirectories(root.resolve(".shadow-cljs"));
        Files.writeString(shadow.resolve("nrepl.port"), "9000");
        Files.writeString(root.resolve(".nrepl-port"), "9000");
        assertEquals(new EndpointHints.Hint(9000, EndpointSource.SHADOW_PORT_FILE), EndpointHints.hint(root).orElseThrow());
        assertEquals(9000, EndpointHints.hint(root).map(EndpointHints.Hint::port).orElseThrow());
    }
}
