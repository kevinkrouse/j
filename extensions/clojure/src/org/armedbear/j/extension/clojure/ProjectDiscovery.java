/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** Finds the nearest Clojure project marker and a stable key for a directory. */
public final class ProjectDiscovery {
    private static final String[] MARKERS = {"deps.edn", "project.clj", "shadow-cljs.edn", "bb.edn"};

    private ProjectDiscovery() {}

    /** The nearest directory at or above {@code start} that holds a project marker. */
    public static Optional<Path> discover(Path start) {
        Path directory = canonical(start);
        if (directory == null)
            return Optional.empty();
        for (Path current = directory; current != null; current = current.getParent())
            for (String marker : MARKERS)
                if (Files.isRegularFile(current.resolve(marker)))
                    return Optional.of(canonical(current));
        return Optional.empty();
    }

    /** A stable key: canonical path when resolvable, else the normalized absolute path. */
    public static String key(Path directory) {
        Path resolved = canonical(directory);
        return resolved == null ? directory.toAbsolutePath().normalize().toString() : resolved.toString();
    }

    /** The real path when resolvable, else the normalized absolute path. Package-visible for consistent fallbacks. */
    static Path canonical(Path path) {
        if (path == null)
            return null;
        try {
            return path.toRealPath();
        }
        catch (IOException failure) {
            // A missing or unreadable path still keys by its normalized form.
            return path.toAbsolutePath().normalize();
        }
    }
}
