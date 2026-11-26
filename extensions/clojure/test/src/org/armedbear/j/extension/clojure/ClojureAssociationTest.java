/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ClojureAssociationTest {
    @Test
    void associationRoundTripsAcrossStoreInstances(@TempDir Path root, @TempDir Path state) throws IOException {
        Path file = state.resolve("associations");
        Path scratch = Files.createDirectories(root.resolve("scratch"));
        new ClojureAssociations(file).put(scratch, new NreplConnection.Endpoint("remote", 7888));
        // A later editor session reads the same association from disk.
        ClojureAssociations reopened = new ClojureAssociations(file);
        assertEquals(Optional.of(new NreplConnection.Endpoint("remote", 7888)), reopened.get(scratch));
        reopened.put(scratch, new NreplConnection.Endpoint("remote", 9999));
        assertEquals(Optional.of(new NreplConnection.Endpoint("remote", 9999)), new ClojureAssociations(file).get(scratch),
                "a later connect replaces the directory's endpoint");
        assertTrue(reopened.get(root).isEmpty(), "an association is exact for get");
    }

    @Test
    void loopbackSpellingsShareOneStoredEndpoint(@TempDir Path root, @TempDir Path state) throws IOException {
        ClojureAssociations store = new ClojureAssociations(state.resolve("associations"));
        store.put(root, new NreplConnection.Endpoint("localhost", 7888));
        assertEquals(Optional.of(new NreplConnection.Endpoint("127.0.0.1", 7888)), store.get(root));
    }

    @Test
    void putReplacesTheFileAtomicallyWithoutLeavingTemporaries(@TempDir Path root, @TempDir Path state)
            throws IOException {
        Path file = state.resolve("nested").resolve("associations");
        ClojureAssociations store = new ClojureAssociations(file);
        Path first = Files.createDirectories(root.resolve("first"));
        Path second = Files.createDirectories(root.resolve("second"));
        store.put(first, new NreplConnection.Endpoint("127.0.0.1", 7888));
        store.put(second, new NreplConnection.Endpoint("127.0.0.1", 7889));
        try (Stream<Path> entries = Files.list(file.getParent())) {
            assertEquals(List.of(file), entries.toList(), "only the store file remains after each write");
        }
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        assertEquals("127.0.0.1:7888", properties.getProperty(first.toRealPath().toString()));
        assertEquals("127.0.0.1:7889", properties.getProperty(second.toRealPath().toString()));
    }

    @Test
    void missingOrUnreadableFileReadsAsNoAssociation(@TempDir Path root, @TempDir Path state) throws IOException {
        Path file = state.resolve("associations");
        ClojureAssociations store = new ClojureAssociations(file);
        assertTrue(store.get(root).isEmpty());
        assertTrue(store.associatedDirectory(root).isEmpty());
        // A malformed escape makes Properties.load fail; the store reads empty
        // and the next write replaces the damaged file.
        Files.writeString(file, "broken = \\uZZZZ\n");
        assertTrue(store.associatedDirectory(root).isEmpty());
        store.put(root, new NreplConnection.Endpoint("127.0.0.1", 7888));
        assertEquals(Optional.of(new NreplConnection.Endpoint("127.0.0.1", 7888)), store.get(root));
    }

    @Test
    void associatedDirectoryIsTheNearestAssociatedAncestor(@TempDir Path root, @TempDir Path state)
            throws IOException {
        ClojureAssociations store = new ClojureAssociations(state.resolve("associations"));
        Path outer = Files.createDirectories(root.resolve("a"));
        Path inner = Files.createDirectories(outer.resolve("b"));
        Path deep = Files.createDirectories(inner.resolve("c/d"));
        store.put(outer, new NreplConnection.Endpoint("127.0.0.1", 7888));
        store.put(inner, new NreplConnection.Endpoint("127.0.0.1", 7889));
        assertEquals(Optional.of(inner.toRealPath()), store.associatedDirectory(deep));
        assertEquals(Optional.of(inner.toRealPath()), store.associatedDirectory(inner));
        assertEquals(Optional.of(outer.toRealPath()), store.associatedDirectory(outer.resolve("x")));
        assertTrue(store.associatedDirectory(root).isEmpty());
    }

    @Test
    void associationKeysByCanonicalDirectory(@TempDir Path root, @TempDir Path state) throws IOException {
        ClojureAssociations store = new ClojureAssociations(state.resolve("associations"));
        Path real = Files.createDirectories(root.resolve("real"));
        Path sub = Files.createDirectories(real.resolve("sub"));
        Path link = Files.createSymbolicLink(root.resolve("link"), real);
        // Stored through the symlink, found through the real path, and vice versa.
        store.put(link, new NreplConnection.Endpoint("127.0.0.1", 7888));
        assertEquals(Optional.of(new NreplConnection.Endpoint("127.0.0.1", 7888)), store.get(real));
        assertEquals(Optional.of(real.toRealPath()), store.associatedDirectory(sub));
        assertEquals(Optional.of(real.toRealPath()), store.associatedDirectory(link.resolve("sub")));
        assertEquals(Optional.of(real.toRealPath()), store.associatedDirectory(real.resolve("sub/../sub")));
    }
}
