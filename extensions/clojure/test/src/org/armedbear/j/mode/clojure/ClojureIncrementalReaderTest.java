/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

public class ClojureIncrementalReaderTest {
    @Test
    public void initialSnapshotsAgreeWithTheIndependentFlatReader() {
        List<String> fixtures = List.of(
                "", "\n ,\t", "symbol :keyword 42 true nil",
                "(def answer 42)\n[true nil :k] #{1 2} #(inc %)",
                "^^String {} target ^{:tag [T]} (f [x])",
                "#_^{:private true} (gone [x]) (live #_[:skip] y)",
                "#?(:clj (foo) :cljs [bar]) (#?@(:clj [(a) (b)]))",
                "#\"a[()]\\d+\" \"text\\nwith \\\"quotes\\\"\" \\newline",
                "([a) {:odd} ] #unknown ^:m 1 #?bad",
                "(a [b {:c \"unfinished", "' ^:m");
        long revision = 1;
        for (String text : fixtures) {
            ClojureSource source = new ClojureSource(text, revision++);
            ClojureIncrementalReader.Update update = update(source, null);
            assertEquals(text.length(), update.charactersRead());
            assertEquals(0, update.reusedChunks());
            assertEquals(update.index().parts().size(), update.chunksRead());
            assertMatchesFlat(source, update.index(), true);
        }
    }

    @Test
    public void shiftedSharedSuffixTranslatesEveryPrefixAndMetadataSpan() {
        String suffix = "\n^^String {} target\n"
                + "^:outer ^{:tag [T]} (f [x])\n"
                + "#_^{:private true} (gone [x])\n"
                + "#?(:clj (branch) :cljs [other])\n"
                + "'value `(~x ~@xs) @reference #'var #inst \"2026-01-01\"\n";
        ClojureSource before = new ClojureSource(definitions(900) + suffix, 10);
        ClojureCompositeIndex original = update(before, null).index();
        ClojureToken originalMetadata = original.tokenAt(before.text().indexOf("^^String"));
        int edit = before.text().indexOf("value");
        String inserted = "expanded-";
        ClojureSource after = new ClojureSource(replace(before.text(), edit, edit, inserted), 11);
        ClojureIncrementalReader.Update update = update(after, original);
        assertSame(original.parts().get(original.parts().size() - 1).index(),
                update.index().parts().get(update.index().parts().size() - 1).index());
        assertTrue(update.reusedChunks() > 0);
        assertMatchesFlat(after, update.index(), false, after.text().indexOf("^^String"));
        ClojureToken shiftedMetadata = update.index().tokenAt(after.text().indexOf("^^String"));
        assertNotSame(originalMetadata, shiftedMetadata);
        assertEquals(originalMetadata.descriptorStart() + inserted.length(),
                shiftedMetadata.descriptorStart());
        assertEquals(originalMetadata.targetEnd() + inserted.length(), shiftedMetadata.targetEnd());
        assertSame(before, originalMetadata.source());
        assertSame(after, shiftedMetadata.source());
        assertMatchesFlat(before, original, false);
    }

    @Test
    public void whitespaceEditsAtAnOldCheckpointMergeAndSplitTokens() {
        String beforeText = " ".repeat(4093) + "abc def (tail)\n" + definitions(500);
        ClojureSource before = new ClojureSource(beforeText, 20);
        ClojureCompositeIndex original = update(before, null).index();
        int boundary = original.parts().get(1).start();
        assertEquals(4096, boundary);
        assertEquals("abc", original.tokenEndingAt(boundary).text());

        ClojureSource joined = new ClojureSource(replace(beforeText, boundary, boundary + 1, ""), 21);
        ClojureCompositeIndex merged = update(joined, original).index();
        assertEquals("abcdef", merged.tokenAt(boundary - 1).text());
        assertSame(merged.tokenAt(boundary - 1), merged.tokenAt(boundary));
        assertMatchesFlat(joined, merged, false, boundary - 1, boundary, boundary + 1);

        // The former checkpoint now lies inside the merged symbol.
        ClojureSource separated = new ClojureSource(replace(joined.text(), boundary, boundary, " \t"), 22);
        ClojureCompositeIndex split = update(separated, merged).index();
        assertEquals("abc", split.tokenEndingAt(boundary).text());
        assertEquals(" \t", split.tokenStartingAt(boundary).text());
        assertEquals("def", split.tokenStartingAt(boundary + 2).text());
        assertMatchesFlat(separated, split, false, boundary - 1, boundary, boundary + 2);

        ClojureSource expanded = new ClojureSource(replace(beforeText, boundary, boundary, " \t"), 23);
        ClojureCompositeIndex whitespace = update(expanded, original).index();
        assertEquals(" \t ", whitespace.tokenStartingAt(boundary).text());
        assertMatchesFlat(expanded, whitespace, false, boundary, boundary + 3);
        assertMatchesFlat(before, original, false, boundary);
    }

    @Test
    public void quoteAndDelimiterEditsCannotReuseChunksInsideAnUnclosedConstruct() {
        String quoted = "(def first \"head\")\n" + definitions(900);
        int quote = quoted.indexOf("head") + "head".length();
        assertReparseThroughEof(quoted, replace(quoted, quote, quote + 1, ""), 30);

        String delimited = definitions(900);
        int closer = delimited.indexOf(')');
        assertReparseThroughEof(delimited, replace(delimited, closer, closer + 1, ""), 32);
    }

    @Test
    public void commentEditReparsesAcrossOldChunksUntilTheNewline() {
        String longLine = "head " + "(a) ".repeat(3200);
        ClojureSource before = new ClojureSource(longLine + "\n" + definitions(900), 40);
        ClojureCompositeIndex original = update(before, null).index();
        ClojureSource after = new ClojureSource(";" + before.text(), 41);
        ClojureIncrementalReader.Update update = update(after, original);
        assertEquals(ClojureTokenRole.COMMENT, update.index().tokenAt(0).role());
        assertEquals(longLine.length() + 1, update.index().tokenAt(0).end());
        assertTrue(update.charactersRead() >= longLine.length() + 1L);
        assertTrue(sharedChunks(original, update.index()) > 0);
        assertMatchesFlat(after, update.index(), false, 4096, 8192, longLine.length() + 1);

        ClojureSource restored = new ClojureSource(before.text(), 42);
        assertMatchesFlat(restored, update(restored, update.index()).index(), false, 4096, 8192);
    }

    @Test
    public void metadataPrefixCarriesItsPendingTargetAcrossOldTriviaChunks() {
        String trivia = "; padding between a descriptor and its target\n".repeat(300);
        ClojureSource before = new ClojureSource("name :tag\n" + trivia
                + "(target [x])\n" + definitions(900), 50);
        ClojureCompositeIndex original = update(before, null).index();
        ClojureSource after = new ClojureSource(replace(before.text(), 0, 4, "^"), 51);
        ClojureIncrementalReader.Update update = update(after, original);
        ClojureToken metadata = update.index().tokenAt(0);
        int target = after.text().indexOf("(target");
        assertEquals(ClojureTokenRole.METADATA, metadata.role());
        assertEquals(target, metadata.targetStart());
        assertEquals(target + "(target [x])".length(), metadata.targetEnd());
        assertTrue(update.charactersRead() >= metadata.targetEnd());
        assertTrue(sharedChunks(original, update.index()) > 0);
        assertMatchesFlat(after, update.index(), false, 4096, 8192, target);

        ClojureSource restored = new ClojureSource(before.text(), 52);
        assertMatchesFlat(restored, update(restored, update.index()).index(), false, target);
    }

    @Test
    public void taggedLiteralLookaheadAcrossCheckpointTracksEditedNames() {
        String prefix = "a".repeat(4094) + " ";
        String[][] fixtures = {
                {"#   1", "x"},
                {"# ;comment\n1", "tag value"}
        };
        long revision = 70;
        for (String[] fixture : fixtures) {
            ClojureSource before = new ClojureSource(prefix + fixture[0], revision++);
            ClojureCompositeIndex original = update(before, null).index();
            int edit = before.length() - 1;
            assertMatchesFlat(before, original, false, prefix.length(), 4096, edit);

            // The dispatch owns lookahead beyond the checkpoint, even across comments.
            ClojureSource after = new ClojureSource(
                    replace(before.text(), edit, before.length(), fixture[1]), revision++);
            ClojureCompositeIndex edited = update(after, original).index();
            assertMatchesFlat(before, original, false, prefix.length(), 4096, edit);
            assertMatchesFlat(after, edited, false, prefix.length(), 4096, edit);
        }
    }

    @Test
    public void conditionalAndNamespacedMapLookaheadAcrossCheckpointTracksEditedOperands() {
        String prefix = "a".repeat(4094) + " ";
        String[][] fixtures = {
                {"#?  x", "(:clj 1)"},
                {"#:ns  x", "{:a 1}"}
        };
        long revision = 80;
        for (String[] fixture : fixtures) {
            ClojureSource before = new ClojureSource(prefix + fixture[0], revision++);
            ClojureCompositeIndex original = update(before, null).index();
            int edit = before.length() - 1;
            assertMatchesFlat(before, original, false, prefix.length(), 4096, edit);

            // The looked-ahead operand also determines the earlier dispatch's validity.
            ClojureSource after = new ClojureSource(
                    replace(before.text(), edit, before.length(), fixture[1]), revision++);
            ClojureCompositeIndex edited = update(after, original).index();
            assertMatchesFlat(before, original, false, prefix.length(), 4096, edit);
            assertMatchesFlat(after, edited, false, prefix.length(), 4096, edit);
        }
    }

    @Test
    public void taggedLiteralLookaheadThroughEofAcrossCheckpointAcceptsAppendedNameAndValue() {
        String prefix = "a".repeat(4094) + " ";
        ClojureSource before = new ClojureSource(prefix + "#   ", 90);
        ClojureCompositeIndex original = update(before, null).index();
        int edit = before.length();
        assertMatchesFlat(before, original, false, prefix.length(), 4096, edit);

        // EOF lookahead must not leave a provisional dispatch in a reused chunk.
        ClojureSource after = new ClojureSource(
                replace(before.text(), edit, edit, "tag value"), 91);
        ClojureCompositeIndex edited = update(after, original).index();
        assertMatchesFlat(before, original, false, prefix.length(), 4096, edit);
        assertMatchesFlat(after, edited, false, prefix.length(), 4096, edit);
    }

    @Test
    public void seededInsertDeleteAndReplaceSequenceAgreesWithFreshParses() {
        StringBuilder fixture = new StringBuilder();
        int definition = 0;
        while (fixture.length() < 15_000) {
            fixture.append("(defn f").append(definition++).append(" [x] (+ x 1))\n")
                    .append("^{:tag [T]} (value #{:a :b} #(inc %))\n")
                    .append("#_(ignored [1 2]) #?(:clj [x] :cljs (y))\n")
                    .append("`(~x ~@xs) #'qualified/name @state #inst \"2026-01-01\"\n")
                    .append("(literals #\"a[()]\\d+\" \"escaped\\ntext\" \\newline {:a 1})\n");
        }
        String text = fixture.toString();
        ClojureSource source = new ClojureSource(text, 100);
        ClojureCompositeIndex previous = update(source, null).index();
        assertMatchesFlat(source, previous, false);
        Random random = new Random(0x5eedC10L);
        List<String> insertions = List.of(" ", "\n", "x", "(", ")", "\"", ";", "'",
                "#_", "^:tag ", "[x]", "\\newline", "#{:a}", "#?(:clj x)");
        for (int step = 0; step < 60; ++step) {
            int start = random.nextInt(text.length() + (step % 3 == 0 ? 1 : 0));
            int end = Math.min(text.length(), start + 1 + random.nextInt(12));
            String insertion = insertions.get(random.nextInt(insertions.size()));
            switch (step % 3) {
                case 0 -> end = start;
                case 1 -> insertion = "";
                default -> { }
            }
            text = replace(text, start, end, insertion);
            source = new ClojureSource(text, 101 + step);
            ClojureCompositeIndex next = update(source, previous).index();
            assertMatchesFlat(source, next, false, start, start + insertion.length());
            previous = next;
        }
    }

    @Test
    public void localEditsReadBoundedCharactersAndShareTheUnchangedLongSuffix() {
        ClojureSource initialSource = new ClojureSource(definitions(6000), 200);
        ClojureIncrementalReader.Update initial = update(initialSource, null);
        ClojureCompositeIndex original = initial.index();
        assertEquals(6000, original.topLevelForms().size());
        assertTrue(original.parts().size() > 20);
        assertEquals(initialSource.length(), initial.charactersRead());
        assertEquals(original.parts().size(), initial.chunksRead());
        assertEquals(0, initial.reusedChunks());
        assertMatchesFlat(initialSource, original, false);
        ClojureToken oldLastToken = original.tokens().get(original.tokens().size() - 1);
        ClojureForm oldLastForm = original.topLevelForms().get(5999);

        int nearEnd = initialSource.text().lastIndexOf("5999");
        ClojureSource endSource = new ClojureSource(
                replace(initialSource.text(), nearEnd, nearEnd + 4, "12345678"), 201);
        ClojureIncrementalReader.Update endUpdate = update(endSource, original);
        assertBoundedSharedUpdate(original, endUpdate);
        assertSame(original.parts().get(0).index(), endUpdate.index().parts().get(0).index());
        assertMatchesFlat(endSource, endUpdate.index(), false, nearEnd);

        int nearStart = endSource.text().indexOf("value") + "value".length();
        ClojureSource startSource = new ClojureSource(
                replace(endSource.text(), nearStart, nearStart, "expanded-"), 202);
        ClojureIncrementalReader.Update startUpdate = update(startSource, endUpdate.index());
        assertBoundedSharedUpdate(endUpdate.index(), startUpdate);
        List<ClojureCompositeIndex.Part> oldParts = endUpdate.index().parts();
        List<ClojureCompositeIndex.Part> newParts = startUpdate.index().parts();
        assertSame(oldParts.get(oldParts.size() - 1).index(), newParts.get(newParts.size() - 1).index());
        assertMatchesFlat(startSource, startUpdate.index(), false, nearStart);

        assertSame(oldLastToken, original.tokens().get(original.tokens().size() - 1));
        assertSame(oldLastForm, original.topLevelForms().get(5999));
        assertEquals("(def value5999 5999)", oldLastForm.text());
        assertMatchesFlat(initialSource, original, false, nearEnd);
        assertMatchesFlat(endSource, endUpdate.index(), false, nearStart);
    }

    @Test
    public void unchangedTextAdvancesRevisionWithoutReadingOrReplacingAnyChunk() {
        ClojureSource before = new ClojureSource(definitions(900), 300);
        ClojureCompositeIndex original = update(before, null).index();
        ClojureToken oldToken = original.tokens().get(0);
        ClojureForm oldForm = original.topLevelForms().get(0);
        ClojureSource after = new ClojureSource(before.text(), 301);
        ClojureIncrementalReader.Update update = update(after, original);
        assertEquals(0, update.charactersRead());
        assertEquals(0, update.chunksRead());
        assertEquals(original.parts().size(), update.reusedChunks());
        assertEquals(original.parts().size(), update.index().parts().size());
        for (int i = 0; i < original.parts().size(); ++i) {
            assertSame(original.parts().get(i).index(), update.index().parts().get(i).index());
            assertEquals(original.parts().get(i).start(), update.index().parts().get(i).start());
        }
        assertNotSame(original, update.index());
        assertNotSame(oldToken, update.index().tokens().get(0));
        assertNotSame(oldForm, update.index().topLevelForms().get(0));
        assertSame(before, oldToken.source());
        assertSame(before, oldForm.source());
        assertEquals(300, original.revision());
        assertEquals(301, update.index().revision());
        assertMatchesFlat(after, update.index(), false);
        assertMatchesFlat(before, original, false);
    }

    @Test
    public void publishedListsRejectMutationsThatWouldCorruptOtherConsumers() {
        ClojureSource source = new ClojureSource("^:private (def frozen [1]) 'item #_(gone)", 400);
        ClojureCompositeIndex index = update(source, null).index();
        assertMatchesFlat(source, index, true);
        assertUnmodifiable(index.tokens());
        assertUnmodifiable(index.forms());
        assertUnmodifiable(index.topLevelForms());
        assertUnmodifiable(index.root().children());
        assertUnmodifiable(index.topLevelForms().get(0).children());
        assertUnmodifiable(index.topLevelForms().get(0).prefixes());
        assertUnmodifiable(index.tokenAt(source.text().indexOf("item")).prefixes());
        assertUnmodifiable(index.parts());
        assertMatchesFlat(source, index, true);
    }

    @Test
    public void deeplyNestedSharedFormsCreateAndTraverseTranslatedViewsWithoutRecursion() {
        int depth = 4000;
        String deep = "(".repeat(depth) + "x" + ")".repeat(depth);
        ClojureSource before = new ClojureSource(" ".repeat(4096) + deep + "\n(tail)\n", 500);
        ClojureCompositeIndex original = update(before, null).index();
        assertEquals(4096, original.parts().get(1).start());
        ClojureSource after = new ClojureSource("(new)\n" + before.text(), 501);
        ClojureCompositeIndex translated = update(after, original).index();
        assertSame(original.parts().get(1).index(), translated.parts().get(1).index());
        int deepStart = 4096 + "(new)\n".length();
        ClojureForm current = translated.topLevelForms().get(1);
        ClojureForm parent = translated.root();
        for (int level = 0; level < depth; ++level) {
            assertSame(after, current.source());
            assertSame(parent, current.parent());
            assertSame(current, translated.formByIndex(current.formIndex()));
            assertEquals(deepStart + level, current.start());
            assertEquals(deepStart + deep.length() - level, current.end());
            if (level + 1 < depth) {
                assertEquals(1, current.children().size());
                parent = current;
                current = current.children().get(0);
            }
        }
        assertTrue(current.children().isEmpty());
        assertSame(current, translated.formAt(deepStart + depth));
        assertMatchesFlat(after, translated, false, deepStart, deepStart + depth,
                deepStart + deep.length());
    }

    @Test
    public void cancellationNeverProducesASnapshotEvenForEmptyOrUnchangedInput() {
        ClojureSource source = new ClojureSource(definitions(900), 600);
        ClojureCompositeIndex original = update(source, null).index();
        assertThrows(CancellationException.class,
                () -> ClojureIncrementalReader.update(source, null, () -> true));
        assertThrows(CancellationException.class,
                () -> ClojureIncrementalReader.update(new ClojureSource(source.text(), 601),
                        original, () -> true));
        assertThrows(CancellationException.class,
                () -> ClojureIncrementalReader.update(new ClojureSource("(new)\n" + source.text(), 602),
                        original, () -> true));
        assertThrows(CancellationException.class,
                () -> ClojureIncrementalReader.update(new ClojureSource("", 603), null, () -> true));
        assertThrows(CancellationException.class,
                () -> ClojureIncrementalReader.update(new ClojureSource("", 604), original, () -> true));
        assertMatchesFlat(source, original, false);
    }

    private static ClojureIncrementalReader.Update update(ClojureSource source,
            ClojureCompositeIndex previous) {
        return ClojureIncrementalReader.update(source, previous, () -> false);
    }

    private static String replace(String text, int start, int end, String insertion) {
        return text.substring(0, start) + insertion + text.substring(end);
    }

    private static String definitions(int count) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; ++i)
            text.append("(def value").append(i).append(' ').append(i).append(")\n");
        return text.toString();
    }

    private static void assertReparseThroughEof(String beforeText, String afterText, long revision) {
        ClojureCompositeIndex original = update(new ClojureSource(beforeText, revision), null).index();
        assertTrue(original.parts().size() > 2);
        ClojureSource after = new ClojureSource(afterText, revision + 1);
        ClojureIncrementalReader.Update update = update(after, original);
        assertEquals(afterText.length(), update.charactersRead());
        assertEquals(0, update.reusedChunks());
        assertFalse(update.index().isInputComplete());
        assertMatchesFlat(after, update.index(), false, 4096, 8192);
    }

    private static int sharedChunks(ClojureCompositeIndex before, ClojureCompositeIndex after) {
        IdentityHashMap<ClojureIndex, Boolean> old = new IdentityHashMap<>();
        for (ClojureCompositeIndex.Part part : before.parts())
            old.put(part.index(), Boolean.TRUE);
        int count = 0;
        for (ClojureCompositeIndex.Part part : after.parts())
            if (old.containsKey(part.index()))
                ++count;
        return count;
    }

    private static void assertBoundedSharedUpdate(ClojureCompositeIndex before,
            ClojureIncrementalReader.Update update) {
        assertTrue(update.charactersRead() > 0);
        assertTrue(update.charactersRead() < 8192, () -> "characters read: " + update.charactersRead());
        assertTrue(update.chunksRead() > 0);
        assertEquals(sharedChunks(before, update.index()), update.reusedChunks());
        assertTrue(update.reusedChunks() >= before.parts().size() - 2,
                () -> "shared " + update.reusedChunks() + " of " + before.parts().size() + " chunks");
        assertEquals(update.index().parts().size(), update.chunksRead() + update.reusedChunks());
    }

    private static <T> void assertUnmodifiable(List<T> list) {
        assertFalse(list.isEmpty());
        int size = list.size();
        T first = list.get(0);
        assertThrows(UnsupportedOperationException.class, () -> list.add(first));
        assertThrows(UnsupportedOperationException.class, () -> list.set(0, first));
        assertThrows(UnsupportedOperationException.class, () -> list.remove(0));
        assertThrows(UnsupportedOperationException.class, list::clear);
        assertEquals(size, list.size());
        assertSame(first, list.get(0));
    }

    private record TokenShape(int index, int start, int end, ClojureTokenRole role,
            ClojureTokenState state, char delimiter, boolean discarded, List<Integer> prefixes,
            ClojureToken.OperandKind operandKind, int operandStart, int operandEnd,
            int descriptorStart, int descriptorEnd, int targetStart, int targetEnd, String text) {
    }

    private record FormShape(int formIndex, int start, int end, ClojureFormState state,
            int parent, int open, int close, List<Integer> children, List<Integer> prefixes,
            boolean discarded, boolean descriptor, boolean set, boolean anonymous,
            boolean oddMap, char delimiter) {
    }

    private static TokenShape tokenShape(ClojureToken token) {
        return new TokenShape(token.index(), token.start(), token.end(), token.role(), token.state(),
                token.delimiter(), token.isDiscarded(), tokenIndexes(token.prefixes()),
                token.operandKind(), token.operandStart(), token.operandEnd(),
                token.descriptorStart(), token.descriptorEnd(), token.targetStart(), token.targetEnd(),
                token.text());
    }

    private static FormShape formShape(ClojureForm form) {
        return new FormShape(form.formIndex(), form.start(), form.end(), form.state(),
                formIndex(form.parent()), tokenIndex(form.open()), tokenIndex(form.close()),
                formIndexes(form.children()), tokenIndexes(form.prefixes()), form.isDiscarded(),
                form.isMetadataDescriptor(), form.isSetLiteral(), form.isAnonymousFunction(),
                form.isOddMapEntries(), form.delimiter());
    }

    private static int tokenIndex(ClojureToken token) {
        return token == null ? -1 : token.index();
    }

    private static int formIndex(ClojureForm form) {
        return form == null ? -1 : form.formIndex();
    }

    private static List<Integer> tokenIndexes(List<ClojureToken> tokens) {
        List<Integer> indexes = new ArrayList<>(tokens.size());
        for (ClojureToken token : tokens)
            indexes.add(token.index());
        return indexes;
    }

    private static List<Integer> formIndexes(List<ClojureForm> forms) {
        List<Integer> indexes = new ArrayList<>(forms.size());
        for (ClojureForm form : forms)
            indexes.add(form.formIndex());
        return indexes;
    }

    private static void assertMatchesFlat(ClojureSource source, ClojureCompositeIndex actual,
            boolean everyOffset, int... extraOffsets) {
        // A full parse never consults chunks, convergence points, or incremental counters.
        ClojureIndex expected = ClojureReader.parse(source.text());
        String where = "revision " + source.revision();
        assertSame(source, actual.source(), where);
        assertEquals(expected.source().text(), actual.source().text(), where);
        assertEquals(source.revision(), actual.revision(), where);
        assertEquals(source.length(), actual.length(), where);
        assertEquals(expected.isInputComplete(), actual.isInputComplete(), where);
        assertEquals(expected.hasErrors(), actual.hasErrors(), where);
        assertEquals(expected.charsConsumed(), actual.charsConsumed(), where);
        assertEquals(expected.visitCount(), actual.visitCount(), where);
        assertEquals(expected.tokens().size(), actual.tokens().size(), where);
        for (int i = 0; i < expected.tokens().size(); ++i) {
            ClojureToken token = actual.tokens().get(i);
            assertEquals(tokenShape(expected.tokens().get(i)), tokenShape(token), where + " token " + i);
            assertSame(source, token.source(), where);
            assertSame(token, actual.tokenAt(token.start()), where);
            assertTokenReferences(actual, token.prefixes(), where);
        }
        assertEquals(expected.forms().size(), actual.forms().size(), where);
        assertSame(actual.root(), actual.formByIndex(0), where);
        assertSame(actual.root(), actual.forms().get(0), where);
        for (int i = 0; i < expected.forms().size(); ++i) {
            ClojureForm form = actual.forms().get(i);
            assertEquals(formShape(expected.forms().get(i)), formShape(form), where + " form " + i);
            assertSame(source, form.source(), where);
            assertSame(form, actual.formByIndex(i), where);
            if (form.parent() != null)
                assertSame(actual.formByIndex(form.parent().formIndex()), form.parent(), where);
            if (form.open() != null)
                assertSame(actual.tokens().get(form.open().index()), form.open(), where);
            if (form.close() != null)
                assertSame(actual.tokens().get(form.close().index()), form.close(), where);
            for (ClojureForm child : form.children()) {
                assertSame(actual.formByIndex(child.formIndex()), child, where);
                assertSame(form, child.parent(), where);
            }
            assertTokenReferences(actual, form.prefixes(), where);
        }
        assertEquals(formIndexes(expected.topLevelForms()), formIndexes(actual.topLevelForms()), where);
        for (ClojureForm form : actual.topLevelForms())
            assertSame(actual.formByIndex(form.formIndex()), form, where);
        if (everyOffset) {
            for (int offset = -1; offset <= source.length() + 1; ++offset)
                assertQueries(expected, actual, offset, where);
        }
        else {
            TreeSet<Integer> offsets = new TreeSet<>();
            addOffsets(offsets, 0, source.length());
            for (int offset : extraOffsets)
                addOffsets(offsets, offset);
            int tokenStep = Math.max(1, expected.tokens().size() / 96);
            for (int i = 0; i < expected.tokens().size(); i += tokenStep) {
                ClojureToken token = expected.tokens().get(i);
                addOffsets(offsets, token.start(), token.end(), token.start() + (token.end() - token.start()) / 2);
            }
            int formStep = Math.max(1, expected.forms().size() / 64);
            for (int i = 0; i < expected.forms().size(); i += formStep) {
                ClojureForm form = expected.forms().get(i);
                addOffsets(offsets, form.start(), form.end(), form.start() + (form.end() - form.start()) / 2);
            }
            for (int offset : offsets)
                assertQueries(expected, actual, offset, where);
        }
    }

    private static void assertTokenReferences(ClojureIndex index, List<ClojureToken> references,
            String where) {
        for (ClojureToken token : references)
            assertSame(index.tokens().get(token.index()), token, where);
    }

    private static void addOffsets(TreeSet<Integer> offsets, int... positions) {
        for (int position : positions) {
            offsets.add(position - 1);
            offsets.add(position);
            offsets.add(position + 1);
        }
    }

    private static void assertQueries(ClojureIndex expected, ClojureIndex actual, int offset,
            String where) {
        String at = where + " offset " + offset;
        assertFormResult(expected.formAt(offset), actual.formAt(offset), actual, at + " formAt");
        assertFormResult(expected.formBefore(offset), actual.formBefore(offset), actual, at + " formBefore");
        assertFormResult(expected.formAfter(offset), actual.formAfter(offset), actual, at + " formAfter");
        assertTokenResult(expected.tokenAt(offset), actual.tokenAt(offset), actual, at + " tokenAt");
        assertTokenResult(expected.tokenEndingAt(offset), actual.tokenEndingAt(offset), actual, at + " tokenEndingAt");
        assertTokenResult(expected.tokenStartingAt(offset), actual.tokenStartingAt(offset), actual, at + " tokenStartingAt");
    }

    private static void assertFormResult(ClojureForm expected, ClojureForm actual, ClojureIndex index,
            String where) {
        assertEquals(formIndex(expected), formIndex(actual), where);
        if (actual != null)
            assertSame(index.formByIndex(actual.formIndex()), actual, where);
    }

    private static void assertTokenResult(ClojureToken expected, ClojureToken actual, ClojureIndex index,
            String where) {
        assertEquals(tokenIndex(expected), tokenIndex(actual), where);
        if (actual != null)
            assertSame(index.tokens().get(actual.index()), actual, where);
    }
}
