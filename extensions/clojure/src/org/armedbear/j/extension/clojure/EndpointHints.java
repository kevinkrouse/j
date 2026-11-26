/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalInt;

/** Reads nREPL port hints from a project directory; a hint is not proof of a live server. */
public final class EndpointHints {
    private EndpointHints() {}

    /** A hinted port and where it came from; a shadow port file is switch-capable by construction. */
    public record Hint(int port, EndpointSource source) {}

    /**
     * The first usable hint with its provenance. {@code .nrepl-port} takes
     * precedence for the port; shadow-cljs commonly writes it as well as
     * {@code .shadow-cljs/nrepl.port}, so the endpoint counts as a shadow
     * port-file endpoint whenever the shadow file names the chosen port.
     */
    public static Optional<Hint> hint(Path projectDirectory) {
        OptionalInt nrepl = port(projectDirectory.resolve(".nrepl-port"));
        OptionalInt shadow = port(projectDirectory.resolve(".shadow-cljs").resolve("nrepl.port"));
        if (nrepl.isPresent()) {
            boolean fromShadow = shadow.isPresent() && shadow.getAsInt() == nrepl.getAsInt();
            return Optional.of(new Hint(nrepl.getAsInt(),
                    fromShadow ? EndpointSource.SHADOW_PORT_FILE : EndpointSource.GENERIC));
        }
        return shadow.isPresent()
                ? Optional.of(new Hint(shadow.getAsInt(), EndpointSource.SHADOW_PORT_FILE))
                : Optional.empty();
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
