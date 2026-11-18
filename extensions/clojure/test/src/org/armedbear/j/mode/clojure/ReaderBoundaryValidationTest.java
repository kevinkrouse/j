/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

public class ReaderBoundaryValidationTest {
    @Test
    public void unicodeWhitespaceSeparatesEveryTokenFamily() {
        for (int code : new int[] {0x0b, 0x1c, 0x1d, 0x1e, 0x1f, 0x2003, 0x2028, 0x2029, 0x3000}) {
            char space = (char) code;
            for (String source : List.of("{a" + space + "b}", "[1" + space + "2]",
                    "[\\a" + space + "b]", "#?" + space + "(:clj 1)", "#:a" + space + "{:b 1}")) {
                ClojureIndex index = ClojureReader.parse(source);
                assertFalse(index.hasErrors(), source);
                assertTrue(index.isInputComplete(), source);
                ClojureToken separator = index.tokenAt(source.indexOf(space));
                assertEquals(ClojureTokenRole.WHITESPACE, separator.role(), source);
            }
        }
    }

    @Test
    public void shortOctalStringEscapesRequireAReaderBoundary() {
        for (String source : List.of("\"foo\\0bar\"", "\"\\1x\"", "\"\\12x\"", "\"\\1.\"", "\"\\08\"")) {
            ClojureIndex index = ClojureReader.parse(source + " (later)");
            assertEquals(ClojureTokenRole.STRING, index.tokenAt(0).role(), source);
            assertEquals(ClojureTokenState.INVALID, index.tokenAt(0).state(), source);
            assertTrue(index.hasErrors(), source);
            assertTrue(index.isInputComplete(), source);
            assertEquals("(later)", index.formAfter(source.length()).text(), source);
        }
        for (String source : List.of("\"\\101a\"", "\"\\0 x\"", "\"\\1;\"", "\"\\0#\"")) {
            ClojureIndex index = ClojureReader.parse(source);
            assertFalse(index.hasErrors(), source);
            assertEquals(ClojureTokenState.COMPLETE, index.tokenAt(0).state(), source);
        }
    }

    @Test
    public void reservedConditionalFeaturesAreInvalidOnlyInFeaturePosition() {
        for (String source : List.of("#?(:else 1)", "#?(:none 1)", "#?(:cljs 1 :else 2)")) {
            ClojureIndex index = ClojureReader.parse(source);
            assertTrue(index.hasErrors(), source);
            assertEquals(ClojureTokenState.INVALID, index.tokenAt(0).state(), source);
        }
        for (String source : List.of("#?(:clj :else :cljs :none)", "#?(:my/else 1)", "{:else 1 :none 2}"))
            assertFalse(ClojureReader.parse(source).hasErrors(), source);
    }

    @Test
    public void syntaxValidationPreservesCaseSensitiveRegexSyntax() {
        for (String source : List.of("#\"aBc\"", "#\"(?-i:AbC)\"", "#\"[a-z]\\\\d+\"",
                "#\"\\Qunterminated quote\"", "#\"{2}\"", "#\"(?x)# end comment\""))
            assertFalse(ClojureReader.parse(source).hasErrors(), source);
        for (String source : List.of("#\"[\"", "#\"[z-a]\"", "#\"a\\qb\"", "#\"*\"", "#\"+\"",
                "#\"?\"", "#\"(?i)*\"", "#\"(?x) # comment\n*\""))
            assertTrue(ClojureReader.parse(source).hasErrors(), source);
    }
}
