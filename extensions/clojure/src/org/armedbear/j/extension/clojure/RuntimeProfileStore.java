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
 * The user's {@code cljSetRuntimeProfile} answers, stored per project and
 * endpoint in a small properties file under the editor's state directory, so a
 * reconnect or a later editor session classifies the endpoint the same way.
 * An absent entry means {@link RuntimeProfile#AUTO}.
 */
final class RuntimeProfileStore {
    private final Path file;

    RuntimeProfileStore(Path file) {
        this.file = Objects.requireNonNull(file);
    }

    /** The store under the editor's state directory, or empty when it has none. */
    static Optional<RuntimeProfileStore> standard() {
        org.armedbear.j.File state = org.armedbear.j.Directories.getStateDirectory();
        if (state == null || state.canonicalPath() == null)
            return Optional.empty();
        return Optional.of(new RuntimeProfileStore(Path.of(state.canonicalPath(), "clojure-runtime-profiles")));
    }

    synchronized Optional<RuntimeProfile> get(String projectKey, NreplConnection.Endpoint endpoint) {
        String value = load().getProperty(key(projectKey, endpoint));
        return value == null ? Optional.empty() : RuntimeProfile.parse(value);
    }

    /** Records {@code profile}; {@code AUTO} removes the entry, restoring the default. */
    synchronized void put(String projectKey, NreplConnection.Endpoint endpoint, RuntimeProfile profile)
            throws IOException {
        Properties properties = load();
        String key = key(projectKey, endpoint);
        if (profile == RuntimeProfile.AUTO)
            properties.remove(key);
        else
            properties.setProperty(key, label(profile));
        Path parent = file.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, "clojure-runtime-profiles", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                properties.store(writer, "Clojure runtime profiles: project|host:port = auto|clj|switch-capable");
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

    /** The user-facing spelling, the one {@link RuntimeProfile#parse} accepts. */
    static String label(RuntimeProfile profile) {
        return switch (profile) {
            case AUTO -> "auto";
            case CLJ -> "clj";
            case SWITCH_CAPABLE -> "switch-capable";
        };
    }

    /** Loopback spellings share one key, matching {@link ClojureConnect#isLoopback}. */
    static String key(String projectKey, NreplConnection.Endpoint endpoint) {
        String host = ClojureConnect.isLoopback(endpoint.host()) ? "127.0.0.1" : endpoint.host();
        return Objects.requireNonNull(projectKey) + "|" + host + ":" + endpoint.port();
    }

    /** An unreadable or missing file reads as empty: every endpoint is AUTO. */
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
