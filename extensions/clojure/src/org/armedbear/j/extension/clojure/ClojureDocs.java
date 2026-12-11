/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.armedbear.j.Directories;
import org.armedbear.j.Editor;
import org.armedbear.j.Log;

/**
 * Community examples, see-alsos and notes from clojuredocs.org, when
 * ClojureMode.clojureDocs is true. The export is downloaded once into the
 * cache directory and refreshed in the background when a week old; a failed
 * refresh keeps the cached copy. Lookups never wait on the network.
 */
final class ClojureDocs {
    private ClojureDocs() {}

    static final String PREFERENCE = "ClojureMode.clojureDocs";
    private static final URI EXPORT = URI.create("https://clojuredocs.org/clojuredocs-export.json");
    private static final Duration MAX_AGE = Duration.ofDays(7);
    private static final Duration RETRY = Duration.ofMinutes(5);
    private static final int PREVIEW_EXAMPLE_LIMIT = 1500;

    record Entry(List<String> seeAlso, List<String> examples, List<String> notes) {}

    private static Loader loader;

    static boolean enabled() {
        return Editor.preferences().getBooleanProperty(PREFERENCE, false);
    }

    static Path cacheFile() {
        return Path.of(Directories.getCacheDirectory().canonicalPath(), "clojuredocs", "clojuredocs-export.json");
    }

    /** The index; it holds null while the first download runs. */
    static synchronized CompletionStage<Map<String, Entry>> index() {
        if (loader == null)
            loader = new Loader(cacheFile(), EXPORT);
        return loader.index();
    }

    /** The export at source, cached in file. */
    static final class Loader {
        private final Path file;
        private final URI source;
        private CompletableFuture<Map<String, Entry>> loading;
        private Instant failedAt;

        Loader(Path file, URI source) {
            this.file = file;
            this.source = source;
        }

        /**
         * Lookups wait only for the cached export to parse. Without a usable
         * cache they get null while the download runs, so they can show the
         * server's documentation without waiting for community docs. After a
         * failed download, the next retry must wait at least RETRY.
         */
        synchronized CompletionStage<Map<String, Entry>> index() {
            if (loading == null || loading.isCompletedExceptionally()
                    && (failedAt == null || !Instant.now().isBefore(failedAt.plus(RETRY)))) {
                failedAt = null;
                CompletableFuture<Map<String, Entry>> started = CompletableFuture.supplyAsync(this::load);
                loading = started;
                started.whenComplete((ignored, failure) -> {
                    if (failure != null)
                        synchronized (this) {
                            if (loading == started)
                                failedAt = Instant.now();
                        }
                });
            }
            return loading;
        }

        // Return the cached index and refresh it in the background if stale.
        // Without a usable cache, start the download and return null.
        private Map<String, Entry> load() {
            if (Files.isRegularFile(file)) {
                try {
                    boolean fresh = Files.getLastModifiedTime(file).toInstant().isAfter(Instant.now().minus(MAX_AGE));
                    Map<String, Entry> cached = parse(Files.readString(file, StandardCharsets.UTF_8));
                    if (!fresh)
                        CompletableFuture.runAsync(() -> refresh(false));
                    return cached;
                }
                catch (IOException | IllegalArgumentException e) {
                    Log.debug("ClojureDocs cached export is unreadable; downloading it again: " + e);
                }
            }
            CompletableFuture.runAsync(() -> refresh(true));
            return null;
        }

        // Replace the index on success. Report a download failure only if
        // there's no cached index to use (needed).
        private void refresh(boolean needed) {
            try {
                Map<String, Entry> index = download();
                synchronized (this) {
                    loading = CompletableFuture.completedFuture(index);
                }
            }
            catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException)
                    Thread.currentThread().interrupt();
                if (!needed) {
                    Log.debug("ClojureDocs refresh failed; using the cached export: " + e);
                    return;
                }
                synchronized (this) {
                    loading = CompletableFuture.failedFuture(
                            new IOException("Can't download " + source + ": " + e.getMessage(), e));
                    failedAt = Instant.now();
                }
            }
        }

        /** Downloads the export, replacing the cached copy only with a valid one, and parses it. */
        Map<String, Entry> download() throws IOException, InterruptedException {
            Files.createDirectories(file.getParent());
            Path partial = Files.createTempFile(file.getParent(), "export", ".part");
            try {
                HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                        .followRedirects(HttpClient.Redirect.NORMAL).build();
                HttpResponse<Path> response = client.send(
                        HttpRequest.newBuilder(source).timeout(Duration.ofSeconds(60)).GET().build(),
                        HttpResponse.BodyHandlers.ofFile(partial));
                if (response.statusCode() != 200)
                    throw new IOException("HTTP " + response.statusCode());
                Map<String, Entry> index;
                try {
                    index = parse(Files.readString(partial, StandardCharsets.UTF_8));
                }
                catch (IllegalArgumentException e) {
                    throw new IOException("not a ClojureDocs export: " + e.getMessage(), e);
                }
                Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return index;
            }
            finally {
                Files.deleteIfExists(partial);
            }
        }
    }

    /** Entries keyed by qualified name, as clojure.core/map. */
    static Map<String, Entry> parse(String json) {
        if (!(Json.parse(json) instanceof Map<?, ?> export) || !(export.get("vars") instanceof List<?> vars))
            throw new IllegalArgumentException("not a ClojureDocs export");
        Map<String, Entry> index = new HashMap<>();
        for (Object item : vars) {
            if (!(item instanceof Map<?, ?> var) || !(var.get("ns") instanceof String ns)
                    || !(var.get("name") instanceof String name))
                continue;
            List<String> seeAlso = new ArrayList<>();
            if (var.get("see-alsos") instanceof List<?> links)
                for (Object link : links)
                    if (link instanceof Map<?, ?> l && l.get("to-var") instanceof Map<?, ?> to
                            && to.get("ns") instanceof String toNs && to.get("name") instanceof String toName)
                        seeAlso.add(toNs + "/" + toName);
            index.put(ns + "/" + name, new Entry(List.copyOf(seeAlso), bodies(var.get("examples")),
                    bodies(var.get("notes"))));
        }
        return Map.copyOf(index);
    }

    private static List<String> bodies(Object items) {
        List<String> bodies = new ArrayList<>();
        if (items instanceof List<?> list)
            for (Object item : list)
                if (item instanceof Map<?, ?> m && m.get("body") instanceof String body && !body.isBlank())
                    bodies.add(body.strip().replace("\r", ""));
        return List.copyOf(bodies);
    }

    /** The clj: link target for symbol in namespace, as Clojure documentation Markdown writes it. */
    static String symbolLink(String symbol, String namespace) {
        return DocMarkdown.symbolLink(symbol, namespace);
    }

    /**
     * markdown with the entry's see-alsos, as links to their documentation,
     * and examples, as Clojure code, after it: every example and note when
     * full, else the first example only.
     */
    static String append(String markdown, Entry entry, boolean full) {
        if (entry == null || entry.seeAlso().isEmpty() && entry.examples().isEmpty() && entry.notes().isEmpty())
            return markdown;
        StringBuilder out = new StringBuilder(markdown);
        if (!entry.seeAlso().isEmpty()) {
            out.append("\n\n**See also:** ");
            for (int i = 0; i < entry.seeAlso().size(); i++) {
                String name = entry.seeAlso().get(i);
                out.append(i == 0 ? "" : ", ").append(DocMarkdown.link(name, symbolLink(name, null)));
            }
        }
        List<String> examples = entry.examples();
        if (!examples.isEmpty()) {
            out.append("\n\n## Examples from clojuredocs.org");
            if (full) {
                for (String example : examples)
                    out.append("\n\n").append(DocMarkdown.fence(example));
            } else {
                String first = examples.getFirst();
                out.append("\n\n").append(DocMarkdown.fence(first.length() > PREVIEW_EXAMPLE_LIMIT
                        ? first.substring(0, PREVIEW_EXAMPLE_LIMIT) + "…" : first));
                if (examples.size() > 1)
                    out.append("\n\n*").append(examples.size() - 1).append(" more in cljDoc*");
            }
        }
        if (full && !entry.notes().isEmpty()) {
            out.append("\n\n## Notes from clojuredocs.org");
            for (String note : entry.notes())
                out.append("\n\n").append(DocMarkdown.prose(note));
        }
        return out.toString();
    }
}
