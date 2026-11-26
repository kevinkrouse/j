/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Function;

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
     * A parsed {@code cljConnect} argument: an optional endpoint and an
     * optional runtime profile, e.g. {@code "7888"}, {@code "host:7888 clj"}
     * or {@code "switch-capable"}.
     */
    public record Options(Optional<NreplConnection.Endpoint> endpoint, Optional<RuntimeProfile> profile) {}

    /**
     * Parses whitespace-separated {@code cljConnect} options: at most one
     * endpoint ({@code [host:]port}) and at most one runtime profile
     * ({@code auto}, {@code clj} or {@code switch-capable}), in either order.
     * An unusable token or a repeated kind yields empty. A host token and a
     * following {@code :port} token form one endpoint
     * ({@code "localhost :7888"}), as {@link #parseEndpoint} accepts.
     */
    public static Optional<Options> parseOptions(String argument) {
        Optional<NreplConnection.Endpoint> endpoint = Optional.empty();
        Optional<RuntimeProfile> profile = Optional.empty();
        if (argument != null) {
            String[] tokens = argument.trim().split("\\s+");
            for (int i = 0; i < tokens.length; i++) {
                String token = tokens[i];
                if (token.isEmpty())
                    continue;
                Optional<RuntimeProfile> parsedProfile = RuntimeProfile.parse(token);
                if (parsedProfile.isPresent()) {
                    if (profile.isPresent())
                        return Optional.empty();
                    profile = parsedProfile;
                    continue;
                }
                // parseEndpoint accepts spaced host/port spellings ("host :port",
                // "host : port", "host: port"); rejoin the split tokens. A bare
                // port never joins: "7888 :9999" is two endpoints, not one.
                if (endpoint.isEmpty() && i + 1 < tokens.length && !isDigits(token)) {
                    int consumed = 0;
                    Optional<NreplConnection.Endpoint> joined = Optional.empty();
                    if (token.indexOf(':') < 0 && tokens[i + 1].startsWith(":")) {
                        joined = parseEndpoint(token + " " + tokens[i + 1]);
                        if (joined.isEmpty() && tokens[i + 1].equals(":") && i + 2 < tokens.length) {
                            joined = parseEndpoint(token + " " + tokens[i + 1] + " " + tokens[i + 2]);
                            consumed = 2;
                        }
                        else
                            consumed = 1;
                    }
                    else if (token.endsWith(":") && tokens[i + 1].indexOf(':') < 0) {
                        joined = parseEndpoint(token + " " + tokens[i + 1]);
                        consumed = 1;
                    }
                    if (joined.isPresent()) {
                        endpoint = joined;
                        i += consumed;
                        continue;
                    }
                }
                Optional<NreplConnection.Endpoint> parsedEndpoint = parseEndpoint(token);
                if (parsedEndpoint.isEmpty() || endpoint.isPresent())
                    return Optional.empty();
                endpoint = parsedEndpoint;
            }
        }
        return Optional.of(new Options(endpoint, profile));
    }

    /**
     * The provenance of {@code endpoint}: a loopback endpoint on the hinted
     * port inherits the hint's source, so a typed shadow port is still
     * switch-capable by construction; anything else is generic.
     */
    public static EndpointSource sourceOf(NreplConnection.Endpoint endpoint, Optional<EndpointHints.Hint> hint) {
        if (hint.isEmpty() || endpoint.port() != hint.get().port())
            return EndpointSource.GENERIC;
        return isLoopback(endpoint.host()) ? hint.get().source() : EndpointSource.GENERIC;
    }

    /** Loopback spellings name the same endpoint: a hint found on one applies to all. */
    public static boolean isLoopback(String host) {
        return host.equals("127.0.0.1") || host.equals("localhost") || host.equals("::1");
    }

    private static boolean isDigits(String text) {
        if (text.isEmpty())
            return false;
        for (int i = 0; i < text.length(); i++)
            if (!Character.isDigit(text.charAt(i)))
                return false;
        return true;
    }

    /** Which rule supplied a buffer's project directory. */
    public enum KeySource { MARKER, ASSOCIATION, FALLBACK }

    /** A buffer's canonical project directory and the rule that supplied it. */
    public record ProjectKey(Path directory, KeySource source) {}

    /**
     * The project key for a buffer: the nearest marker at or above the
     * buffer's file, unless a directory associated by an earlier connect lies
     * strictly nearer; else that associated directory; else the file's own
     * directory. {@code associated} maps a start directory to the nearest
     * associated directory at or above it. A directory buffer starts the walk
     * at the directory itself, so a marker in that directory is found. Empty
     * if the buffer has no file.
     */
    public static Optional<ProjectKey> projectKey(String filePath, Function<Path, Optional<Path>> associated) {
        if (filePath == null)
            return Optional.empty();
        Path file = Path.of(filePath);
        // A directory buffer's file is the directory itself; a file buffer's is
        // the file, whose parent holds it.
        Path start = Files.isDirectory(file) ? file : file.getParent();
        if (start == null)
            return Optional.empty();
        // discover() returns canonicalized marker directories; match that for
        // the association and the no-marker fallback.
        Optional<Path> marker = ProjectDiscovery.discover(start);
        Optional<Path> association = associated.apply(start).map(ProjectDiscovery::canonical);
        if (association.isPresent()
                && (marker.isEmpty() || !association.get().equals(marker.get())
                        && association.get().startsWith(marker.get())))
            return Optional.of(new ProjectKey(association.get(), KeySource.ASSOCIATION));
        if (marker.isPresent())
            return Optional.of(new ProjectKey(marker.get(), KeySource.MARKER));
        return Optional.of(new ProjectKey(ProjectDiscovery.canonical(start), KeySource.FALLBACK));
    }
}
