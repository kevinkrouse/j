/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The clojuredocs.org export as its JSON is shaped. */
class ClojureDocsTest {
    private static final String EXPORT = """
        {"created-at": 1, "description": "ClojureDocs Data Export", "vars": [
          {"ns": "clojure.core", "name": "map", "type": "function",
           "see-alsos": [{"to-var": {"ns": "clojure.core", "name": "mapv"}},
                         {"to-var": {"ns": "clojure.core", "name": "pmap"}}, {"broken": true}],
           "examples": [{"body": "(map inc [1 2])\\r\\n;;=> (2 3)\\n"}, {"body": "(map + [1] [2])"}, {"body": "  "}],
           "notes": [{"body": "Lazy: pass :encoding \\u2014 `:not-this` really."}]},
          {"ns": "clojure.string", "name": "join", "examples": null},
          {"name": "no-namespace"}]}
        """;

    private static final String REFRESHED = """
        {"vars": [{"ns": "clojure.core", "name": "mapv"}]}
        """;

    private HttpServer server;
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void stop() {
        release.countDown();
        if (server != null)
            server.stop(0);
    }

    // Serves body, once release is counted down when held.
    private URI serve(String body, boolean held) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.createContext("/export.json", exchange -> {
            try {
                if (held)
                    release.await(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/export.json");
    }

    private static Path stale(Path file, String export) throws IOException {
        Files.writeString(file, export);
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(Duration.ofDays(8))));
        return file;
    }

    // The loader's index once it holds key, polling as a later lookup would.
    private static Map<String, ClojureDocs.Entry> eventually(ClojureDocs.Loader loader, String key) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            var index = loader.index().toCompletableFuture().get(5, TimeUnit.SECONDS);
            if (index != null && index.containsKey(key))
                return index;
            Thread.sleep(20);
        }
        throw new AssertionError("index never held " + key);
    }

    @Test
    void aJunkRefreshKeepsTheCachedExport(@TempDir Path dir) throws Exception {
        // Fresh, so no background refresh races the direct download below.
        Path file = Files.writeString(dir.resolve("export.json"), EXPORT);
        var loader = new ClojureDocs.Loader(file, serve("<html>captive portal</html>", false));
        assertTrue(loader.index().toCompletableFuture().get(5, TimeUnit.SECONDS).containsKey("clojure.core/map"));
        IOException failure = assertThrows(IOException.class, loader::download);
        assertTrue(failure.getMessage().startsWith("not a ClojureDocs export"), failure.getMessage());
        assertEquals(EXPORT, Files.readString(file));
        assertTrue(loader.index().toCompletableFuture().get(5, TimeUnit.SECONDS).containsKey("clojure.core/map"));
    }

    @Test
    void lookupsDoNotWaitForTheFirstDownload(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("export.json");
        var loader = new ClojureDocs.Loader(file, serve(EXPORT, true));
        assertNull(loader.index().toCompletableFuture().get(5, TimeUnit.SECONDS), "a lookup waited on the download");
        release.countDown();
        eventually(loader, "clojure.core/map");
        assertEquals(EXPORT, Files.readString(file));
    }

    @Test
    void lookupsDoNotWaitToReplaceACorruptCache(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("export.json"), "{\"vars\": [");
        var loader = new ClojureDocs.Loader(file, serve(EXPORT, true));
        assertNull(loader.index().toCompletableFuture().get(5, TimeUnit.SECONDS), "a lookup waited on the download");
        release.countDown();
        eventually(loader, "clojure.core/map");
    }

    @Test
    void aStaleExportServesWhileItRefreshes(@TempDir Path dir) throws Exception {
        Path file = stale(dir.resolve("export.json"), EXPORT);
        var loader = new ClojureDocs.Loader(file, serve(REFRESHED, true));
        var cached = loader.index().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(cached.containsKey("clojure.core/map"), "the refresh held the cached export back");
        release.countDown();
        assertFalse(eventually(loader, "clojure.core/mapv").containsKey("clojure.core/map"));
    }

    @Test
    void indexesSeeAlsosExamplesAndNotesByQualifiedName() {
        Map<String, ClojureDocs.Entry> index = ClojureDocs.parse(EXPORT);
        assertEquals(2, index.size());
        ClojureDocs.Entry map = index.get("clojure.core/map");
        assertEquals(List.of("clojure.core/mapv", "clojure.core/pmap"), map.seeAlso());
        assertEquals(List.of("(map inc [1 2])\n;;=> (2 3)", "(map + [1] [2])"), map.examples());
        assertEquals(List.of("Lazy: pass :encoding \u2014 `:not-this` really."), map.notes());
        assertEquals(new ClojureDocs.Entry(List.of(), List.of(), List.of()), index.get("clojure.string/join"));
    }

    @Test
    void previewsShowTheFirstExampleAndFullDocsShowAllAsLinkedMarkdown() {
        ClojureDocs.Entry map = ClojureDocs.parse(EXPORT).get("clojure.core/map");
        assertEquals("""
            # doc

            **See also:** [clojure.core/mapv](clj:clojure.core/mapv), [clojure.core/pmap](clj:clojure.core/pmap)

            ## Examples from clojuredocs.org

            ```clojure
            (map inc [1 2])
            ;;=> (2 3)
            ```

            *1 more in cljDoc*""", ClojureDocs.append("# doc", map, false));
        String full = ClojureDocs.append("# doc", map, true);
        assertTrue(full.contains("```\n\n```clojure\n(map + [1] [2])\n```"), full);
        assertTrue(full.endsWith("## Notes from clojuredocs.org\n\n"
                + "Lazy: pass `:encoding`{.clojure} \u2014 `:not-this` really."), full);
        assertEquals("# doc", ClojureDocs.append("# doc", null, true));
    }

    @Test
    void docstringsBecomeMarkdownWithClojureCodeKeywordsAndSymbolLinks() {
        assertEquals("""
            Opens f with \\*out\\* bound; pass `:encoding`{.clojure}.
            See [clojure.java.io/reader](clj:clojure.java.io/reader) and/or `(slurp f)`{.clojure}.

            ```clojure
            (spit "x" s
              :append true)
            ```

            Returns nil.""", DocMarkdown.docstring("""
            Opens f with *out* bound; pass :encoding.
              See clojure.java.io/reader and/or `(slurp f)`.

                (spit "x" s
                  :append true)

              Returns nil."""));
        assertEquals("````clojure\n(str \"```\")\n````", DocMarkdown.fence("(str \"```\")\n"));
        assertEquals("clj:map#clojure.core", ClojureDocs.symbolLink("map", "clojure.core"));
        assertEquals("clj:a%23b%20c#my.ns%25", ClojureDocs.symbolLink("a#b c", "my.ns%"));
        assertEquals("clj:clojure.core/map", ClojureDocs.symbolLink("clojure.core/map", "user"));
        assertEquals("clj:/#clojure.core", ClojureDocs.symbolLink("/", "clojure.core"));
    }

    @Test
    void rejectsAnythingButAnExport() {
        assertThrows(IllegalArgumentException.class, () -> ClojureDocs.parse("[]"));
        assertThrows(IllegalArgumentException.class, () -> ClojureDocs.parse("{\"vars\": [1,]}"));
    }

    @Test
    void readsPrintedStringVectors() {
        assertEquals(List.of("java.lang.Integer", "25.0.4"), NreplSession.strings("[\"java.lang.Integer\" \"25.0.4\"]"));
        assertEquals(List.of("a\"b\\c\nd"), NreplSession.strings("[\"a\\\"b\\\\c\\nd\"]"));
        assertEquals(List.of(), NreplSession.strings("nil"));
        assertEquals(List.of(), NreplSession.strings("[:a]"));
        assertEquals(List.of(), NreplSession.strings("[\"open]"));
    }
}
