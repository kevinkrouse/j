/*
 * ClojureSyntaxIteratorTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.armedbear.j.Position;
import org.armedbear.j.TextLine;
import org.junit.jupiter.api.Test;

public class ClojureSyntaxIteratorTest {
    private static String delimiters(char[] chars) {
        StringBuilder result = new StringBuilder();
        for (char c : chars) {
            if ("()[]{}".indexOf(c) >= 0)
                result.append(c);
        }
        return result.toString();
    }

    @Test
    public void nullPositionMasksStringsRegexesCharactersAndComments() {
        String source = "(\"([{}])\" #\"([{}])\" \\) [real] {:key value}) ; ([{}])";
        ClojureSyntaxIterator iterator = new ClojureSyntaxIterator(null);
        char[] chars = iterator.hideSyntacticWhitespace(source);
        assertEquals(source.length(), chars.length);
        assertEquals("([]{})", delimiters(chars));
        assertEquals('[', chars[source.indexOf("[real]")]);
        assertEquals('{', chars[source.indexOf("{:key")]);
        assertArrayEquals(chars, iterator.hideSyntacticWhitespace(new TextLine(source)));
    }

    @Test
    public void characterDelimitersNeverHideFollowingRealDelimiters() {
        String source = "\\( \\) \\[ \\] \\{ \\} \\\" \\; \\\\ (real)";
        ClojureSyntaxIterator iterator = new ClojureSyntaxIterator(null);
        char[] chars = iterator.hideSyntacticWhitespace(source);
        assertEquals(source.length(), chars.length);
        assertEquals("()", delimiters(chars));
        int real = source.indexOf("(real)");
        assertEquals("(real)", new String(chars, real, source.length() - real));
        assertArrayEquals(chars, iterator.hideSyntacticWhitespace(new TextLine(source)));
    }

    @Test
    public void lineMaskHonorsEnteringStringStateAndIgnoresOtherFlagBits() {
        String source = "([{}])\" [real]";
        TextLine line = new TextLine(source);
        line.setFlags(ClojureLineScanner.STRING);
        ClojureSyntaxIterator iterator = new ClojureSyntaxIterator(null);
        char[] chars = iterator.hideSyntacticWhitespace(line);
        assertEquals(source.length(), chars.length);
        assertEquals("[]", delimiters(chars));
        assertEquals('[', chars[source.indexOf("[real]")]);
        line.setFlags(ClojureLineScanner.STRING | 0x100);
        assertArrayEquals(chars, iterator.hideSyntacticWhitespace(line));
        assertEquals("([{}])", delimiters(iterator.hideSyntacticWhitespace(source)));
    }

    @Test
    public void escapedQuoteStateCarriesIntoTheLineMask() {
        TextLine line = new TextLine("\"([{}])\" [real]");
        line.setFlags(ClojureLineScanner.STRING | ClojureLineScanner.ESCAPED);
        char[] chars = new ClojureSyntaxIterator(null).hideSyntacticWhitespace(line);
        assertEquals(line.length(), chars.length);
        assertEquals("[]", delimiters(chars));
    }

    @Test
    public void startingInsideAStringDoesNotExposeItsDelimiters() {
        TextLine line = new TextLine("(\"([{}])\" [real])");
        char[] masked = new ClojureSyntaxIterator(null).hideSyntacticWhitespace(line);
        ClojureSyntaxIterator insideString = new ClojureSyntaxIterator(new Position(line, 3));
        assertEquals("([])", delimiters(masked));
        assertArrayEquals(masked, insideString.hideSyntacticWhitespace(line));
        assertArrayEquals(masked, insideString.hideSyntacticWhitespace(line.getText()));
    }
}
