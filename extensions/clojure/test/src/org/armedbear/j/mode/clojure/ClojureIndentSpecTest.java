package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.armedbear.j.mode.clojure.ClojureIndentSpec.IndentRule;
import org.armedbear.j.mode.clojure.ClojureIndentSpec.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureIndentSpecTest {
    private static final ClojureIndentSpec CANON = ClojureIndentSpec.parse(
            "{:version 1 :rules {clojure.core/when {:kind :align}"
            + " tx/when {:kind :body} when {:kind :block :leading 3}"
            + " my.app/foo {:kind :body}}}");

    private static final ClojureIndentSpec UNQUALIFIED = ClojureIndentSpec.parse(
            "{:version 1 :rules {when {:kind :block :leading 3}}}");


    @Test
    void canonicalOverrideBeatsLiteralOverride() {
        assertEquals(Kind.ALIGN, CANON.resolve("tx/when", "clojure.core/when", true).kind());
    }

    @Test
    void literalOverrideBeatsUnqualifiedOverride() {
        assertEquals(Kind.BODY, CANON.resolve("tx/when", "other/when", true).kind());
    }

    @Test
    void canonicalOverrideMatchesAliasedUse() {
        assertEquals(Kind.BODY, CANON.resolve("tx/foo", "my.app/foo", false).kind());
    }

    @Test
    void literalOverrideStillAppliesWithoutCanonical() {
        assertEquals(Kind.BODY, CANON.resolve("tx/when", null, false).kind());
    }

    @Test
    void unqualifiedOverrideBeatsCanonicalBuiltin() {
        IndentRule rule = UNQUALIFIED.resolve("when", "clojure.core/when", true);
        assertEquals(Kind.BLOCK, rule.kind());
        assertEquals(3, rule.leading());
    }

    @Test
    void unqualifiedOverrideMatchesAliasedUse() {
        assertEquals(Kind.BLOCK, UNQUALIFIED.resolve("tx/when", "my.app/when", false).kind());
    }

    @Test
    void canonicalBuiltinResolvesWithoutAllowFlag() {
        IndentRule rule = ClojureIndentSpec.defaults().resolve("tx/when", "clojure.core/when", false);
        assertEquals(Kind.BLOCK, rule.kind());
        assertEquals(1, rule.leading());
    }

    @Test
    void allowedBareBuiltinResolves() {
        assertEquals(Kind.BLOCK, ClojureIndentSpec.defaults().resolve("when", null, true).kind());
    }

    @Test
    void disallowedBareWhenFallsToAlign() {
        assertEquals(Kind.ALIGN, ClojureIndentSpec.defaults().resolve("when", null, false).kind());
    }

    @Test
    void qualifiedLiteralWithoutCanonicalDoesNotBorrowCoreBuiltin() {
        assertEquals(Kind.ALIGN, ClojureIndentSpec.defaults().resolve("app/when", null, true).kind());
    }

    @ParameterizedTest
    @CsvSource({"my/defthing", "defx", "with-widget", "my.app/with-widget", "other/defrecord-ish"})
    void defAndWithFallbackToBody(String head) {
        assertEquals(Kind.BODY, ClojureIndentSpec.defaults().resolve(head, null, false).kind());
    }

    @Test
    void normalUnknownFallsToAlign() {
        assertEquals(Kind.ALIGN, ClojureIndentSpec.defaults().resolve("my.app/helper", null, false).kind());
    }

    @ParameterizedTest
    @ValueSource(strings = {"+1", "1N", "0x1", "2r1"})
    void integerSpellingsParseAsVersionOne(String version) {
        ClojureIndentSpec spec = ClojureIndentSpec.parse("{:version " + version + " :rules {f {:kind :body}}}");
        assertEquals(Kind.BODY, spec.resolve("f", null, false).kind());
    }

    @ParameterizedTest
    @ValueSource(strings = {"+1", "1N", "0x1", "2r1"})
    void integerSpellingsParseAsBlockLeadingOne(String leading) {
        IndentRule rule = ClojureIndentSpec
                .parse("{:version 1 :rules {f {:kind :block :leading " + leading + "}}}")
                .resolve("f", null, false);
        assertEquals(Kind.BLOCK, rule.kind());
        assertEquals(1, rule.leading());
    }

    @ParameterizedTest
    @CsvSource({"2147483647", "0x7fffffff"})
    void blockLeadingAcceptsIntegerMaxValue(String leading) {
        IndentRule rule = ClojureIndentSpec
                .parse("{:version 1 :rules {f {:kind :block :leading " + leading + "}}}")
                .resolve("f", null, false);
        assertEquals(Integer.MAX_VALUE, rule.leading());
    }

    @ParameterizedTest
    @CsvSource({"2147483648", "0x80000000"})
    void blockLeadingRejectsOverflow(String leading) {
        assertThrows(IllegalArgumentException.class,
                () -> ClojureIndentSpec.parse("{:version 1 :rules {f {:kind :block :leading " + leading + "}}}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "[1 2]",
        "{:version 2 :rules {}}",
        "{:version :one :rules {}}",
        "{:version \"1\" :rules {}}",
        "{:rules {}}",
        "{:version 1}",
        "{:version 1 :rules {} :extra 1}",
        "{:version 1 :rules []}",
        "{:version 1 :rules {:k {:kind :body}}}",
        "{:version 1 :rules {\"f\" {:kind :body}}}",
        "{:version 1 :rules {f :body}}",
        "{:version 1 :rules {f {}}}",
        "{:version 1 :rules {f {:kind :widget}}}",
        "{:version 1 :rules {f {:kind :block}}}",
        "{:version 1 :rules {f {:kind :block :leading :x}}}",
        "{:version 1 :rules {f {:kind :block :leading -1}}}",
        "{:version 1 :rules {f {:kind :block :leading 1.5}}}",
        "{:version 1 :rules {f {:kind :block :leading 1M}}}",
        "{:version 1 :rules {f {:kind :body :leading 1}}}",
        "{:version 1 :rules {f {:kind :align :extra 1}}}",
        "{:version 1 :rules {f {\"kind\" :body}}}",
    })
    void schemaViolationsAreRejected(String edn) {
        assertThrows(IllegalArgumentException.class, () -> ClojureIndentSpec.parse(edn));
    }


    @Test
    void deepVectorRootKeyIsRejectedBeforeHashing() {
        String deep = "[".repeat(6000) + "]".repeat(6000);
        assertThrows(IllegalArgumentException.class,
                () -> ClojureIndentSpec.parse("{" + deep + " 1 :version 1 :rules {}}"));
    }

    @Test
    void deepTaggedRootKeyIsRejectedBeforeHashing() {
        String tags = "#uuid ".repeat(12000);
        assertThrows(IllegalArgumentException.class,
                () -> ClojureIndentSpec.parse("{" + tags + "key 1 :version 1 :rules {}}"));
    }

    @Test
    void deepTaggedRuleKeyIsRejectedBeforeHashing() {
        String tags = "#uuid ".repeat(12000);
        assertThrows(IllegalArgumentException.class,
                () -> ClojureIndentSpec.parse("{:version 1 :rules {" + tags + "f {:kind :body}}}"));
    }

    @Test
    void discardedTaggedSubtreeStaysIgnored() {
        String discarded = "#_ " + "#uuid ".repeat(12000) + "{:gone 1}";
        ClojureIndentSpec spec = ClojureIndentSpec.parse(
                "{:version 1 " + discarded + " :rules {#_#uuid dropped my.app/f {:kind :body}}}");
        assertEquals(Kind.BODY, spec.resolve("my.app/f", null, false).kind());
    }
}
