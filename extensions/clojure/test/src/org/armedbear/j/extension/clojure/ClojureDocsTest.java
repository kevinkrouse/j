/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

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
