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
import org.junit.jupiter.params.provider.ValueSource;

public class ProjectDiscoveryTest {
    @ParameterizedTest
    @ValueSource(strings = {"deps.edn", "project.clj", "shadow-cljs.edn", "bb.edn"})
    void nearestMarkerWinsOverHigherOnes(String marker, @TempDir Path root) throws IOException {
        Files.createFile(root.resolve("deps.edn"));
        Path inner = Files.createDirectories(root.resolve("a/b"));
        Files.createFile(inner.resolve(marker));
        Path leaf = Files.createDirectories(inner.resolve("c"));
        assertEquals(Optional.of(inner.toRealPath()), ProjectDiscovery.discover(leaf));
    }

    @Test
    void keyIsStableAcrossSymlinks(@TempDir Path root) throws IOException {
        Files.createFile(root.resolve("deps.edn"));
        Path real = root.toRealPath();
        Path link;
        try {
            link = Files.createSymbolicLink(real.resolve("link"), real);
        }
        catch (java.nio.file.FileSystemException | UnsupportedOperationException unsupported) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "symlinks unsupported here");
            return;
        }
        assertEquals(ProjectDiscovery.key(real), ProjectDiscovery.key(link),
                "a symlinked project keys the same as the real one");
        Files.createDirectories(real.resolve("src"));
        assertEquals(Optional.of(real), ProjectDiscovery.discover(link.resolve("src")));
    }

    @Test
    void startDirectoryItselfCountsAsNearest(@TempDir Path root) throws IOException {
        Files.createFile(root.resolve("bb.edn"));
        assertEquals(Optional.of(root.toRealPath()), ProjectDiscovery.discover(root));
    }

    @Test
    void noMarkerAnywhereReturnsEmpty(@TempDir Path root) throws IOException {
        Path deep = Files.createDirectories(root.resolve("x/y/z"));
        assertTrue(ProjectDiscovery.discover(deep).isEmpty());
    }

    @Test
    void nullStartReturnsEmpty() {
        assertTrue(ProjectDiscovery.discover(null).isEmpty());
    }

    @Test
    void keyIsStableAcrossEquivalentPaths(@TempDir Path root) throws IOException {
        Files.createFile(root.resolve("deps.edn"));
        Path canonical = root.toRealPath();
        Path withDot = canonical.resolve(".");
        assertEquals(ProjectDiscovery.key(canonical), ProjectDiscovery.key(withDot));
    }

    @Test
    void keyFallsBackToNormalizedPathWhenRealPathFails(@TempDir Path root) {
        Path missing = root.resolve("does/../not/./exist");
        String expected = root.resolve("not/exist").toAbsolutePath().normalize().toString();
        assertEquals(expected, ProjectDiscovery.key(missing));
    }
}
