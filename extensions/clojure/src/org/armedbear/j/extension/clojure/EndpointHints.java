/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.OptionalInt;

/** Reads nREPL port hints from a project directory; a hint is not proof of a live server. */
public final class EndpointHints {
    private EndpointHints() {}

    /** The first usable port from the standard hint files, in precedence order. */
    public static OptionalInt read(Path projectDirectory) {
        OptionalInt nrepl = port(projectDirectory.resolve(".nrepl-port"));
        if (nrepl.isPresent())
            return nrepl;
        return port(projectDirectory.resolve(".shadow-cljs").resolve("nrepl.port"));
    }

    private static OptionalInt port(Path file) {
        try {
            if (!Files.isRegularFile(file))
                return OptionalInt.empty();
            return parse(Files.readString(file));
        }
        catch (IOException failure) {
            return OptionalInt.empty();
        }
    }

    private static OptionalInt parse(String text) {
        String trimmed = text.trim();
        if (trimmed.isEmpty())
            return OptionalInt.empty();
        try {
            int value = Integer.parseInt(trimmed);
            return value >= 1 && value <= 65535 ? OptionalInt.of(value) : OptionalInt.empty();
        }
        catch (NumberFormatException failure) {
            return OptionalInt.empty();
        }
    }
}
