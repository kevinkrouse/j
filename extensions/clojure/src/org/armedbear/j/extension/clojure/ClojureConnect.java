/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** Pure endpoint and project-key resolution for the connect command; no editor coupling. */
public final class ClojureConnect {
    private ClojureConnect() {}

    /**
     * Parses "host:port" or a bare "port" (host defaults to loopback). A port
     * outside 1..65535, a blank answer or a non-numeric port yields empty.
     */
    public static Optional<NreplConnection.Endpoint> parseEndpoint(String answer) {
        if (answer == null)
            return Optional.empty();
        String text = answer.trim();
        if (text.isEmpty())
            return Optional.empty();
        int colon = text.lastIndexOf(':');
        String host;
        String portText;
        if (colon < 0) {
            host = "127.0.0.1";
            portText = text;
        }
        else {
            host = text.substring(0, colon).trim();
            portText = text.substring(colon + 1);
            if (host.isEmpty())
                host = "127.0.0.1";
        }
        try {
            int port = Integer.parseInt(portText.trim());
            return port >= 1 && port <= 65535
                    ? Optional.of(new NreplConnection.Endpoint(host, port))
                    : Optional.empty();
        }
        catch (NumberFormatException failure) {
            return Optional.empty();
        }
    }

    /**
     * The project key for a buffer: the nearest marker at or above the buffer's
     * file, or the file's own directory when no marker exists. A directory
     * buffer starts the walk at the directory itself, so a marker in that
     * directory is found. Empty if the buffer has no file.
     */
    public static Optional<Path> projectDirectory(String filePath) {
        if (filePath == null)
            return Optional.empty();
        Path file = Path.of(filePath);
        // A directory buffer's file is the directory itself; a file buffer's is
        // the file, whose parent holds it.
        Path start = Files.isDirectory(file) ? file : file.getParent();
        if (start == null)
            return Optional.empty();
        // discover() returns canonicalized marker directories; match that for
        // the no-marker fallback so the path is canonical either way.
        return ProjectDiscovery.discover(start).or(() -> Optional.of(ProjectDiscovery.canonical(start)));
    }
}
