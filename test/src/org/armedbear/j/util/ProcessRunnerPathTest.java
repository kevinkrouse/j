/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.util;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@DisabledOnOs(OS.WINDOWS)
class ProcessRunnerPathTest {
    @Test
    void relativePathSearchesOnlyTheLaunchDirectory(@TempDir Path directory) throws IOException {
        Path other = Files.createDirectory(directory.resolve("other"));
        Path bin = Files.createDirectory(directory.resolve("bin with space "));
        executable(bin.resolve("clojure"));
        assertTrue(ProcessRunner.existsOnPath("clojure", directory, "bin with space "));
        assertFalse(ProcessRunner.existsOnPath("clojure", other, "bin with space "));
    }

    @Test
    void emptyPathEntriesSearchTheLaunchDirectory(@TempDir Path directory) throws IOException {
        Path other = Files.createDirectory(directory.resolve("other"));
        executable(directory.resolve("nix"));
        assertTrue(ProcessRunner.existsOnPath("nix", directory, ""));
        String path = "missing" + File.pathSeparator;
        assertTrue(ProcessRunner.existsOnPath("nix", directory, path));
        assertFalse(ProcessRunner.existsOnPath("nix", other, path));
    }

    private static void executable(Path path) throws IOException {
        Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }
}
