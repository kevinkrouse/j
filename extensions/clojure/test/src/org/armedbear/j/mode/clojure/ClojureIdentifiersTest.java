/*
 * ClojureIdentifiersTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later.
 */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.TextLine;
import org.junit.jupiter.api.Test;

public class ClojureIdentifiersTest {
    /** Every offset inside the token must return the whole raw span, never a fragment. */
    private static void assertWholeToken(String text, String expected) {
        TextLine line = new TextLine(text);
        for (int offset = 0; offset < text.length(); ++offset) {
            assertEquals(expected, ClojureIdentifiers.identifier(line, offset),
                    "identifier at offset " + offset + " of \"" + text + "\"");
            Position start = ClojureIdentifiers.start(line, offset);
            assertNotNull(start, "start at offset " + offset + " of \"" + text + "\"");
            assertEquals(0, start.getOffset(), "start offset of \"" + text + "\"");
            assertEquals(line, start.getLine());
        }
    }

    /** No offset of this line identifies anything. */
    private static void assertNoToken(String text) {
        TextLine line = new TextLine(text);
        for (int offset = 0; offset < text.length(); ++offset)
            assertNull(ClojureIdentifiers.identifier(line, offset),
                    "offset " + offset + " of \"" + text + "\" must not identify");
        assertNull(ClojureIdentifiers.start(line, 0));
    }

    @Test
    public void keywordsReturnTheirFullSpellingAtEveryOffset() {
        assertWholeToken(":ns/key", ":ns/key");
        assertWholeToken("::alias/key", "::alias/key");
        assertWholeToken(":plain", ":plain");
    }

    @Test
    public void qualifiedSymbolsKeepSlashesAndPunctuationVerbatim() {
        assertWholeToken("foo/bar?!|", "foo/bar?!|");
        assertWholeToken("a.b/c-d_e*+!", "a.b/c-d_e*+!");
    }

    @Test
    public void argsIdentifyAsTheirFullToken() {
        assertWholeToken("%", "%");
        assertWholeToken("%1", "%1");
        assertWholeToken("%&", "%&");
    }

    @Test
    public void unicodeSurvivesInsideTokens() {
        assertWholeToken("e\u0301x", "e\u0301x");
        assertWholeToken("a\uD834\uDD1Eb", "a\uD834\uDD1Eb");
        assertWholeToken("\u00e9t\u00e9", "\u00e9t\u00e9");
    }

    @Test
    public void provisionalTokensStillIdentify() {
        assertWholeToken(":foo/", ":foo/");
        assertWholeToken("my.lib/", "my.lib/");
    }

    @Test
    public void commentsStringsRegexesCharsAndNumbersNeverIdentify() {
        TextLine commented = new TextLine("foo ; bar");
        assertEquals("foo", ClojureIdentifiers.identifier(commented, 0));
        for (int offset = 4; offset < commented.length(); ++offset)
            assertNull(ClojureIdentifiers.identifier(commented, offset),
                    "offset " + offset + " inside the comment");
        assertNoToken("\"a string\"");
        assertNoToken("#\"a regex\"");
        assertNoToken("\\a");
        assertNoToken("\\newline");
        assertNoToken("123");
        assertNoToken("0x1f");
    }

    @Test
    public void invalidLiteralSpansNeverIdentify() {
        assertNoToken(":a::b");
        assertNoToken("#bogus");
    }

    @Test
    public void outOfRangeOffsetsReturnNull() {
        TextLine line = new TextLine(":kw");
        assertNull(ClojureIdentifiers.identifier(line, -1));
        assertNull(ClojureIdentifiers.identifier(line, line.length()));
        assertNull(ClojureIdentifiers.start(line, -1));
        assertNull(ClojureIdentifiers.start(line, line.length()));
        assertNull(ClojureIdentifiers.identifier(null, 0));
    }

    @Test
    public void carriedStringFlagRejectsAContinuationToken() {
        TextLine bare = new TextLine("continuation");
        assertEquals("continuation", ClojureIdentifiers.identifier(bare, 3));
        TextLine insideString = new TextLine("continuation");
        insideString.setFlags(ClojureLineScanner.STRING);
        assertNull(ClojureIdentifiers.identifier(insideString, 3));
        assertNull(ClojureIdentifiers.start(insideString, 3));
    }

    @Test
    public void formatterPreparedFlagsDriveLookupAcrossLines() {
        String text = "(def s \"open\nmiddle\" end)\n";
        EditorHarness h = EditorHarness.create(text).mode(ClojureMode.create(90009));
        try {
            h.buffer().getFormatter().parseBuffer();
            Line first = h.buffer().getFirstLine();
            Line second = first.next();
            int middle = second.getText().indexOf("middle");
            int end = second.getText().indexOf("end");
            assertNull(ClojureIdentifiers.identifier(second, middle));
            assertEquals("end", ClojureIdentifiers.identifier(second, end));
            Position start = ClojureIdentifiers.start(second, end + 1);
            assertNotNull(start);
            assertEquals(end, start.getOffset());
            assertEquals(second, start.getLine());
            assertEquals("def", ClojureIdentifiers.identifier(first, 2));
            int open = first.getText().indexOf("open");
            assertNull(ClojureIdentifiers.identifier(first, open));
        }
        finally {
            h.close();
        }
    }
}
