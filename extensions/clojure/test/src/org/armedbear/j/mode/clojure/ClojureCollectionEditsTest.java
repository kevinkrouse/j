/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.armedbear.j.StructuralEditing.Operation.*;
import static org.junit.jupiter.api.Assertions.*;
import org.armedbear.j.StructuralEditing.Args;
import org.armedbear.j.StructuralEditing.Operation;
import org.junit.jupiter.api.Test;

class ClojureCollectionEditsTest {
    /** Both input and expected output identify the insertion point, not a character under it. */
    private static String change(Operation operation, String marked) {
        int caret = marked.indexOf('|');
        String source = marked.replace("|", "");
        ClojureIndex index = ClojureReader.parse(source);
        ClojureStructuralEdit edit = ClojureCollectionEdits.plan(index, caret, operation, Args.NONE);
        if (edit == null)
            return null;
        String result = source.substring(0, edit.begin()) + edit.replacement() + source.substring(edit.end());
        assertTrue(ClojureStructuralValidation.accepts(index, edit), result);
        return result.substring(0, edit.caret()) + '|' + result.substring(edit.caret());
    }

    @Test
    void slurpMovesOneRawValueIncludingPrefixesAndInterveningComments() {
        assertEquals("[a| ; note\n ^:m #_skip 'b] c", change(SLURP_FORWARD, "[a|] ; note\n ^:m #_skip 'b c"));
        assertEquals("[a| #_ignored] next", change(SLURP_FORWARD, "[a|] #_ignored next"));
        assertEquals("x '(a ; note\n b|) c", change(SLURP_BACKWARD, "x a ; note\n '(b|) c"));
    }

    @Test
    void barfMovesExactlyOneRawValueAndKeepsComments() {
        assertEquals("[a|] ; note\n ^:m 'b c", change(BARF_FORWARD, "[a| ; note\n ^:m 'b] c"));
        assertEquals("a ; note\n '#{b| c}", change(BARF_BACKWARD, "'#{a ; note\n b| c}"));
        assertEquals("#_x [y|]", change(BARF_BACKWARD, "[#_x y|]"));
    }

    @Test
    void seamsRespectActualReaderTokensRatherThanDelimiterLookingCharacters() {
        assertEquals("(a| 'b)", change(SLURP_FORWARD, "(a|)'b"));
        assertEquals("(1|'b)", change(SLURP_FORWARD, "(1|)'b"));
        assertEquals("(##Inf| 'b)", change(SLURP_FORWARD, "(##Inf|)'b"));
        assertEquals("(a b|)", change(SLURP_BACKWARD, "a(b|)"));
        assertEquals("(a|) b c", change(BARF_FORWARD, "(a| b)c"));
        assertEquals("x a (b|)", change(BARF_BACKWARD, "x(a b|)"));
        assertEquals("\\) b| c", change(SPLICE_SEXP, "\\)[b|]c"));
        assertEquals("foo| bar", change(SPLICE_SEXP, "foo[|]bar"));
    }

    @Test
    void raiseRetainsTheSelectedReaderOperand() {
        assertEquals("x^:m 'ta|rget y", change(RAISE_SEXP, "x(foo ^:m 'ta|rget)y"));
        assertEquals("[1 |(a b) 2]", change(RAISE_SEXP, "[1 [x |(a b) y] 2]"));
    }

    @Test
    void spliceKillingKeepsOnlyTheChosenSideOfTheCaret() {
        assertEquals("(x a b| y)", change(SPLICE_SEXP, "(x #{a b|} y)"));
        assertEquals("(x a b| c d y)", change(SPLICE_SEXP, "(x [a b| c d] y)"));
        assertEquals("(x a b| y)", change(SPLICE_KILLING_FORWARD, "(x [a b| c d] y)"));
        assertEquals("(x |c d y)", change(SPLICE_KILLING_BACKWARD, "(x [a b |c d] y)"));
        assertEquals("a ; hi|\nz", change(SPLICE_KILLING_FORWARD, "[a ; hi|\n b]z"));
        assertEquals("|\n b", change(SPLICE_KILLING_BACKWARD, "[a ; hi|\n b]"));
    }

    @Test
    void killsRefuseTokenInteriorsAndGapsOwnedByReaderPrefixes() {
        for (Operation op : new Operation[] { SPLICE_KILLING_FORWARD, SPLICE_KILLING_BACKWARD }) {
            assertNull(change(op, "(ab|cd ef)"));
            assertNull(change(op, "(a ; comm|ent\n b)"));
            assertNull(change(op, "(a \"te|xt\" b)"));
            assertNull(change(op, "(a ^:metadata |target b)"));
            assertNull(change(op, "(a #tag |[b] c)"));
        }
    }

    @Test
    void missingScopesIncompleteValuesAndDecoratedSplicesAreRefused() {
        assertNull(change(SLURP_FORWARD, "a | b"));
        assertNull(change(SLURP_FORWARD, "[a|] (b"));
        assertNull(change(BARF_BACKWARD, "[|]"));
        assertNull(change(RAISE_SEXP, "a|"));
        assertNull(change(SPLICE_SEXP, "#tag [a| b]"));
        assertNull(change(SPLICE_KILLING_FORWARD, "'(a| b)"));
    }
}
