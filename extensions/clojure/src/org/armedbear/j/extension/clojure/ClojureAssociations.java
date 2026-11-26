/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;

/**
 * Endpoints the user associated with directories for buffers outside a
 * project, stored in a small properties file under the editor's state
 * directory, so buffers under an associated directory keep connecting to the
 * same endpoint across sessions. An absent entry means no association.
 */
final class ClojureAssociations {
    private final Path file;

    ClojureAssociations(Path file) {
        this.file = Objects.requireNonNull(file);
    }

    /** The store under the editor's state directory, or empty when it has none. */
    static Optional<ClojureAssociations> standard() {
        org.armedbear.j.File state = org.armedbear.j.Directories.getStateDirectory();
        if (state == null || state.canonicalPath() == null)
            return Optional.empty();
        return Optional.of(new ClojureAssociations(Path.of(state.canonicalPath(), "clojure-associations")));
    }

    /** The endpoint associated with exactly {@code directory}, if any. */
    synchronized Optional<NreplConnection.Endpoint> get(Path directory) {
        String value = load().getProperty(ProjectDiscovery.key(directory));
        return value == null ? Optional.empty() : ClojureConnect.parseEndpoint(value);
    }

    /** {@code start} or its nearest ancestor that has an association, canonical. */
    synchronized Optional<Path> associatedDirectory(Path start) {
        Properties properties = load();
        if (properties.isEmpty())
            return Optional.empty();
        for (Path current = ProjectDiscovery.canonical(start); current != null; current = current.getParent())
            if (properties.getProperty(current.toString()) != null)
                return Optional.of(current);
        return Optional.empty();
    }

    /** Associates {@code directory} with {@code endpoint}, replacing any previous entry. */
    synchronized void put(Path directory, NreplConnection.Endpoint endpoint) throws IOException {
        Properties properties = load();
        String host = ClojureConnect.isLoopback(endpoint.host()) ? "127.0.0.1" : endpoint.host();
        properties.setProperty(ProjectDiscovery.key(directory), host + ":" + endpoint.port());
        Path parent = file.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, "clojure-associations", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                properties.store(writer, "Clojure connect associations: directory = host:port");
            }
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
            catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** An unreadable or missing file reads as empty: no directory is associated. */
    private Properties load() {
        Properties properties = new Properties();
        if (Files.isRegularFile(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            catch (IOException | IllegalArgumentException unreadable) {
                return new Properties();
            }
        }
        return properties;
    }
}
