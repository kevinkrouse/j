package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public class EdnTest {
    @SuppressWarnings("unchecked")
    private static Map<Object, Object> map(String text) {
        return (Map<Object, Object>) Edn.read(text);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(String text) {
        return (List<Object>) Edn.read(text);
    }

    @SuppressWarnings("unchecked")
    private static Set<Object> set(String text) {
        return (Set<Object>) Edn.read(text);
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> castMap(Object value) {
        return (Map<Object, Object>) value;
    }

    @ParameterizedTest
    @CsvSource({
        "1, 1",
        "1N, 1N",
        "0x1F, 0x1F",
        "2r101, 2r101",
        "3.14M, 3.14M",
        "1/2, 1/2",
        "-7, -7",
    })
    void numberSpellingIsPreserved(String text, String spelling) {
        assertEquals(new Edn.Number(spelling), Edn.read(text));
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void booleansDecodeToJavaBoolean(String text) {
        assertEquals(Boolean.valueOf(text), Edn.read(text));
    }

    @Test
    void nilDecodesToNull() {
        assertNull(Edn.read("nil"));
    }

    @ParameterizedTest
    @CsvSource({
        "foo, foo",
        "a/b, a/b",
        "+, +",
        "%, %",
        "%&, %&",
        "*x*, *x*",
    })
    void symbolsKeepTheirSpelling(String text, String name) {
        assertEquals(new Edn.Symbol(name), Edn.read(text));
    }

    @ParameterizedTest
    @CsvSource({
        ":foo, foo",
        ":a/b, a/b",
        ":a.b/c-d, a.b/c-d",
    })
    void keywordsLoseTheirLeadingColon(String text, String name) {
        assertEquals(new Edn.Keyword(name), Edn.read(text));
    }

    static Stream<Arguments> decodedStrings() {
        return Stream.of(
            Arguments.of("\"a\\nb\"", "a\nb"),
            Arguments.of("\"tab\\there\"", "tab\there"),
            Arguments.of("\"cr\\r\"", "cr\r"),
            Arguments.of("\"bs\\b\"", "bs\b"),
            Arguments.of("\"ff\\f\"", "ff\f"),
            Arguments.of("\"q\\\"q\"", "q\"q"),
            Arguments.of("\"back\\\\slash\"", "back\\slash"),
            Arguments.of("\"\\u00e9\"", "é"));
    }

    @ParameterizedTest
    @MethodSource("decodedStrings")
    void stringLiteralsAreDecoded(String text, String decoded) {
        assertEquals(decoded, Edn.read(text));
    }

    static Stream<Arguments> decodedCharacters() {
        return Stream.of(
            Arguments.of("\\a", 'a'),
            Arguments.of("\\newline", '\n'),
            Arguments.of("\\return", '\r'),
            Arguments.of("\\space", ' '),
            Arguments.of("\\tab", '\t'),
            Arguments.of("\\formfeed", '\f'),
            Arguments.of("\\backspace", '\b'),
            Arguments.of("\\u0041", 'A'),
            Arguments.of("\\o101", 'A'));
    }

    @ParameterizedTest
    @MethodSource("decodedCharacters")
    void characterLiteralsAreDecoded(String text, char decoded) {
        assertEquals(decoded, ((Character) Edn.read(text)).charValue());
    }

    @Test
    void vectorsAndListsAreOrderedSequences() {
        assertEquals(List.of(new Edn.Number("1"), new Edn.Keyword("a")), list("[1 :a]"));
        assertEquals(List.of(new Edn.Symbol("foo"), new Edn.Number("2")), list("(foo 2)"));
    }

    @Test
    void mapsPreserveInsertionOrder() {
        Map<Object, Object> read = map("{:b 1 c 2}");
        assertEquals(2, read.size());
        assertEquals(List.of(new Edn.Keyword("b"), new Edn.Symbol("c")), List.copyOf(read.keySet()));
    }

    @Test
    void setLiteralsBecomeSets() {
        assertEquals(Set.of(new Edn.Number("1"), new Edn.Keyword("a")), set("#{1 :a}"));
    }

    @Test
    void distinctNumberSpellingsAreDistinctData() {
        assertEquals(2, set("#{1 1N}").size());
        assertEquals(2, map("{1 :a 1N :b}").size());
    }

    @Test
    void discardsAreExcluded() {
        assertEquals(List.of(new Edn.Number("1"), new Edn.Number("3")), list("[1 #_ 2 3]"));
        assertEquals(List.of(new Edn.Number("1")), list("[1 #_ #_ 2 3]"));
        assertEquals(1, map("{:a 1 #_ [:b 2]}").size());
        assertEquals(Set.of(new Edn.Number("1")), set("#{1 #_ 1}"));
    }

    @Test
    void discardLeavingOddMapIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> map("{:a 1 #_ :b 2}"));
    }

    @Test
    void tagsAreInert() {
        Edn.Tagged tagged = (Edn.Tagged) Edn.read("#js/x [1 2]");
        assertEquals("js/x", tagged.tag());
        assertEquals(List.of(new Edn.Number("1"), new Edn.Number("2")), tagged.value());
    }

    @Test
    void tagNamesCrossWhitespaceAndComments() {
        assertEquals(new Edn.Tagged("a", new Edn.Number("1")), Edn.read("#a ; c\n1"));
        assertEquals(new Edn.Tagged("a", new Edn.Tagged("b", new Edn.Number("1"))), Edn.read("#a #b 1"));
    }

    @Test
    void namespacedMapQualifiesUnqualifiedKeys() {
        Map<Object, Object> read = map("#:cfg{a 1 :b 2 other/k 3}");
        assertEquals(3, read.size());
        assertEquals(new Edn.Number("1"), read.get(new Edn.Symbol("cfg/a")));
        assertEquals(new Edn.Number("2"), read.get(new Edn.Keyword("cfg/b")));
        assertEquals(new Edn.Number("3"), read.get(new Edn.Symbol("other/k")));
    }

    @Test
    void namespacedMapSlashPrefixOptsOut() {
        Map<Object, Object> read = map("#:cfg{_/y 2 cfg/kept 1}");
        assertEquals(new Edn.Number("2"), read.get(new Edn.Symbol("y")));
        assertEquals(new Edn.Number("1"), read.get(new Edn.Symbol("cfg/kept")));
    }

    @Test
    void namespacedMapQualifiesBareSlashKey() {
        Map<Object, Object> read = map("#:cfg{/ 1}");
        assertEquals(new Edn.Number("1"), read.get(new Edn.Symbol("cfg//")));
    }

    @Test
    void namespacedMapLeavesValuesUnqualified() {
        Map<Object, Object> read = map("#:cfg{a b}");
        assertEquals(new Edn.Symbol("b"), read.get(new Edn.Symbol("cfg/a")));
    }

    @Test
    void nestedNamespacedMapsQualifyTheirOwnKeys() {
        Map<Object, Object> read = map("#:outer{:inner #:inner2{k 1}}");
        assertInstanceOf(Map.class, read.get(new Edn.Keyword("outer/inner")));
        Map<Object, Object> inner = castMap(read.get(new Edn.Keyword("outer/inner")));
        assertEquals(new Edn.Number("1"), inner.get(new Edn.Symbol("inner2/k")));
    }

    @Test
    void namespacedMapCollisionIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Edn.read("#:cfg{a 1 cfg/a 2}"));
    }

    @Test
    void namespacedMapOverNonMapIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Edn.read("#:cfg[1 2]"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "'quoted",
        "`(a b)",
        "~x",
        "~@(a)",
        "@r",
        "'#'sym",
        "^{:a 1} x",
        "#?(:clj 1)",
        "#?@(:clj [1])",
        "#(%)",
        "#=(+ 1 2)",
        "::auto",
        "#::cfg{:a 1}",
    })
    void readerMacrosAndAutoResolutionAreRejected(String text) {
        assertThrows(IllegalArgumentException.class, () -> Edn.read(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "1 2",
        "[1 2",
        "{:a",
        "\"unterminated",
        "#",
        "#_",
        "#_ 1",
        "[1 #_]",
        "{:a}",
    })
    void incompleteEmptyOrExtraRootInputIsRejected(String text) {
        assertThrows(IllegalArgumentException.class, () -> Edn.read(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{:a 1 :a 2}",
        "#{1 1}",
        "[[{:a 1 :a 2}]]",
        "#{#{1} #{1}}",
    })
    void duplicateSameSpellingKeysAndEntriesAreRejected(String text) {
        assertThrows(IllegalArgumentException.class, () -> Edn.read(text));
    }

    @Test
    void returnedCollectionsAreImmutable() {
        assertThrows(UnsupportedOperationException.class, () -> list("[1 2]").add("x"));
        assertThrows(UnsupportedOperationException.class, () -> map("{:a 1}").put("k", "v"));
        assertThrows(UnsupportedOperationException.class, () -> set("#{1}").add("x"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void deepNestingDescentIsIterative() {
        int depth = 5000;
        String text = "[".repeat(depth) + "1" + "]".repeat(depth);
        Object node = Edn.read(text);
        for (int i = 0; i < depth; ++i)
            node = ((List<Object>) node).get(0);
        assertEquals(new Edn.Number("1"), node);
    }
}
