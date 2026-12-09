/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

final class ClojureStructuralDeletionTest {
    private static String delete(String marked, boolean backward, boolean provisional) {
        int at = marked.indexOf('|');
        String source = marked.substring(0, at) + marked.substring(at + 1);
        var decision = ClojureStructuralDeletion.decide(ClojureReader.parse(source), at, -1, backward, true, provisional);
        assertNotNull(decision, marked);
        if (decision.refusal() != null)
            return source;
        return source.substring(0, decision.begin()) + source.substring(decision.end());
    }

    @ParameterizedTest
    @CsvSource(value = {
        "(f (|)) → (f )", "(f [|]) → (f )", "(f {|}) → (f )", "(f \"|\") → (f )",
        "(f #{|}) → (f )", "(f '#\"|\") → (f )", "(f #_^{:tag x} [|]) → (f )",
        "{:incomplete [] :b [|]} → {:incomplete [] :b }", "{:odd [|] extra} → {:odd  extra}",
        "(f [|] ') → (f  ')"
    }, delimiter = '→', quoteCharacter = '%')
    void bothDirectionsRemoveBalancedEmptyFormsWithoutPairingOrCompleteReaderOperands(String before, String after) {
        assertEquals(after, delete(before, true, false));
        assertEquals(after, delete(before, false, false));
    }

    @Test
    void aFalseInnerPairIsNotRemovedTogetherInAnUnbalancedTopLevelForm() {
        assertEquals("(defn f [x] )", delete("(defn f [x] (|)", true, false));
        assertEquals("(defn f [x] (", delete("(defn f [x] (|)", false, false));
        assertEquals("((a] ])", delete("((a] [|])", true, false));
        assertEquals("((a] [)", delete("((a] [|])", false, false));
    }

    @Test
    void aCompleteFormAtColumnZeroRecoversFromAnUnfinishedPredecessor() {
        assertEquals("(broken\n(ok)", delete("(broken\n|(ok)", false, false));
        assertEquals("(broken\n", delete("(broken\n(|)", true, false));
    }

    @Test
    void prefixesDoNotMakeCommentsOrUnrelatedDiscardsPartOfAnEmptyForm() {
        assertEquals("'#_old []", delete("'#_old [|]", true, false));
        assertEquals("' ; keep\n []", delete("' ; keep\n [|]", false, false));
        assertEquals("^\"T\" []", delete("^\"T|\" []", false, false));
    }

    @Test
    void justTypedOpeningAndClosingDelimitersAreSingleCharacterRepairs() {
        assertEquals("(let [x 1]", delete("(let [x 1])|", true, true));
        assertEquals("(let [x 1])", delete("(let [x 1])|", true, false));
        assertEquals(")", delete("(|)", true, true));
        assertEquals("", delete("(|)", true, false));
    }

    @Test
    void selectionMayCrossWhitespaceButNotOnePartnerOfABalancedPair() {
        ClojureIndex index = ClojureReader.parse("(a) [b] c");
        for (boolean backward : new boolean[] {false, true}) {
            var partial = ClojureStructuralDeletion.decide(index, 2, 5, backward, true, false);
            assertNotNull(partial.refusal());
            var whole = ClojureStructuralDeletion.decide(index, 0, 7, backward, true, false);
            assertEquals(0, whole.begin());
            assertEquals(7, whole.end());
            assertNull(whole.refusal());
            assertNull(ClojureStructuralDeletion.decide(index, 2, 5, backward, false, false));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"(f ^{}| x)", "'#_[]|", "#_#_[]|", "'#_[]| (g)"})
    void emptyFormRemovalRefusesToStrandAReaderPrefix(String marked) {
        int at = marked.indexOf('|');
        String source = marked.substring(0, at) + marked.substring(at + 1);
        var decision = ClojureStructuralDeletion.decide(ClojureReader.parse(source), at, -1, true, true, false);
        assertNotNull(decision.refusal(), marked);
    }

    @Test
    void ordinaryDeletionRefusesToBreakAStringEscapeButNotAValueToken() {
        // Deleting the escape backslash (index 7) would terminate the string early: the reader refuses.
        var decision = ClojureStructuralDeletion.decide(ClojureReader.parse("(str \"a\\\"b\")"), 8, -1, true, true,
                false);
        assertNotNull(decision.refusal());
        // Deleting one character of a ratio or a qualified keyword leaves valid text: ordinary.
        assertNull(ClojureStructuralDeletion.decide(ClojureReader.parse("(ratio 1/2)"), 8, -1, false, true, false));
        assertNull(ClojureStructuralDeletion.decide(ClojureReader.parse("{:a/b 1}"), 3, -1, false, true, false));
    }

    @Test
    void deletionRefusesToCorruptADiscardedDatum() {
        // An empty form inside a discard (#_([ ] b), caret between [ and ]): removing it
        // would leave the discard without an operand.
        assertNotNull(ClojureStructuralDeletion.decide(ClojureReader.parse("#_([] b)"), 4, -1, true, true, false)
                .refusal());
        // A selection that cuts a discarded datum in half.
        ClojureIndex index = ClojureReader.parse("#_[a b]");
        assertNotNull(ClojureStructuralDeletion.decide(index, 3, 5, true, true, false).refusal());
    }
}
