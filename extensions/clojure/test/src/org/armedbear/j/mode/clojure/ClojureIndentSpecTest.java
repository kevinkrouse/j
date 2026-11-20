package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureIndentSpecTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "[]", "{:version 1 :rules {}}", "{:rules {}}", "{not-a-keyword 1}",
        "{:indents []}", "{:extra-indents []}", "{:extra-indents {foo []}}",
        "{:indents nil}", "{:extra-indents nil}", "{:function-arguments-indentation nil}",
        "{:extra-indents {foo [:inner 0]}}", "{:extra-indents {foo [[:other]]}}",
        "{:extra-indents {foo [[:inner]]}}", "{:extra-indents {foo [[:inner 0 1 2]]}}",
        "{:extra-indents {foo [[:block]]}}", "{:extra-indents {foo [[:block 1 2]]}}",
        "{:extra-indents {foo [[:default 0]]}}", "{:extra-indents {foo [[:inner -1]]}}",
        "{:extra-indents {foo [[:inner 0 -1]]}}", "{:extra-indents {foo [[:block -1]]}}",
        "{:extra-indents {foo [[:block 1.5]]}}", "{:extra-indents {foo [[:block 1M]]}}",
        "{:extra-indents {foo [[:inner 2147483648]]}}",
        "{:extra-indents {foo [[:block 0x80000000]]}}",
        "{:extra-indents {\"foo\" [[:inner 0]]}}", "{:extra-indents {:foo [[:inner 0]]}}",
        "{:extra-indents {[foo] [[:inner 0]]}}", "{:extra-indents {[foo bar baz] [[:inner 0]]}}",
        "{:extra-indents {[foo 1] [[:inner 0]]}}", "{:extra-indents {(foo bar) [[:inner 0]]}}",
        "{:extra-indents {#re \"[\" [[:inner 0]]}}", "{:extra-indents {#re 1 [[:inner 0]]}}",
        "{:extra-indents {#uuid \"foo\" [[:inner 0]]}}",
        "{:extra-indents {#re [foo] [[:inner 0]]}}",
        "{:alias-map []}", "{:refer-map {foo 1}}", "{:indentation? :yes}",
        "{:indent-line-comments? 1}", "{:function-arguments-indentation :unknown}",
        "{:extra-indents {foo [[:inner #=(+ 1 2)]]}}",
        "{:indents ^42 {foo [[:inner 0]]}}", "{:indents ^[] {foo [[:inner 0]]}}",
        "{:unused ^:m 1}", "{:unused ^:m #re \"x\"}", "{:unused ^#re \"x\" {}}",
        "{:unused ^'tag {}}", "{:unused ^{:m #=(+ 1 2)} {}}",
        "{:unused ^{:a 1 :a 2} {}}"
    })
    void malformedOrExecutableConfigurationIsRejected(String input) {
        assertThrows(IllegalArgumentException.class, () -> ClojureIndentSpec.parse(input));
    }

    @Test
    void nestedCollectionKeysAreRejectedBeforeRecursiveHashing() {
        String key = "[".repeat(6000) + "]".repeat(6000);
        assertThrows(IllegalArgumentException.class,
                () -> ClojureIndentSpec.parse("{" + key + " 1}"));
    }

    @Test
    void metadataCollectionKeysAreRejectedBeforeRecursiveHashing() {
        String key = "[".repeat(6000) + "]".repeat(6000);
        assertThrows(IllegalArgumentException.class,
                () -> ClojureIndentSpec.parse("{:indents ^{" + key + " true} {call [[:inner 0]]}}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"#uuid ", "#re "})
    void taggedKeyChainsCannotOverflowThePreferenceListener(String tag) {
        String chain = tag.repeat(12000);
        assertThrows(IllegalArgumentException.class,
                () -> ClojureIndentSpec.parse("{:extra-indents {" + chain + "\"foo\" [[:inner 0]]}}"));
        assertThrows(IllegalArgumentException.class,
                () -> ClojureIndentSpec.parse("{:extra-indents {" + chain + "[foo] [[:inner 0]]}}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"+1", "1N", "0x1", "2r1", "2147483647"})
    void validIntegerSpellingsCannotTurnAnUnmatchedAncestorIntoABodyRule(String depth) {
        assertEquals(6, indentation("{:indents {call [[:inner " + depth + "]]}}", "(call x\ny)"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"+0", "-0", "0N", "0x0", "2r0"})
    void zeroSpellingsApplyAnImmediateBodyRule(String zero) {
        assertEquals(2, indentation("{:indents {call [[:inner " + zero + "]]}}", "(call x\ny)"));
    }

    @Test
    void discardedHostileDataDoesNotDisableValidConfiguration() {
        String discarded = "#_ " + "#uuid ".repeat(12000) + "{:gone 1}";
        assertEquals(2, indentation("{" + discarded
                + " :extra-indents {#_#uuid dropped call [[:inner 0]]}}", "(call x\ny)"));
    }

    private static int indentation(String configuration, String source) {
        ClojureMode mode = ClojureMode.create(90015);
        EditorHarness harness = EditorHarness.create(source).mode(mode);
        try {
            int[] result = new int[1];
            harness.buffer().withWriteLock(() -> {
                Line line = harness.buffer().getFirstLine().next();
                try (ClojureIndentation scope = new ClojureIndentation(mode, harness.buffer(),
                        ClojureIndentSpec.parse(configuration), false)) {
                    result[0] = scope.getCorrectIndentation(line, harness.buffer());
                }
            });
            return result[0];
        }
        finally {
            harness.close();
        }
    }
}
