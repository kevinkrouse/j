/*
 * XmlElectricPairsTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.mode.xml;

import static org.armedbear.j.LexicalContext.COMMENT;
import static org.armedbear.j.LexicalContext.NEUTRAL;
import static org.armedbear.j.LexicalContext.STRING;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.armedbear.j.EditCommands;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.junit.jupiter.api.Test;

public class XmlElectricPairsTest {
    @Test
    public void doctypeIdentifiersAreStringsInPointAndBulkQueries() {
        String[] declarations = {
            "<!DOCTYPE e SYSTEM \"file:/schema.dtd\">",
            "<!DOCTYPE e SYSTEM 'file:/schema.dtd'>",
            "<!DOCTYPE e SYSTEM \"file:/[schema]>/\">",
            "<!DOCTYPE e PUBLIC \"-//Example//DTD Example//EN\" \"file:/schema.dtd\">",
            "<!DOCTYPE e SYSTEM\n  \"file:/schema.dtd\">",
            "<!DOCTYPE e SYSTEM \"file:/\n  schema.dtd\">" };
        for (String text : declarations) {
            EditorHarness h = EditorHarness.create(text).mode(XmlMode.getMode());
            try {
                h.buffer().refreshParse();
                int quote = 0;
                for (Line line = h.buffer().getFirstLine(); line != null; line = line.next()) {
                    LexicalContext[] bulk =
                            h.buffer().getMode().lexicalContexts(h.buffer(), line, line.length()).orElseThrow();
                    for (int i = 0; i <= line.length(); i++) {
                        LexicalContext expected = quote == 0 ? NEUTRAL : STRING;
                        assertEquals(expected, bulk[i], text + " offset " + i);
                        assertEquals(
                            expected,
                            h.buffer().getMode().lexicalContext(h.buffer(), new Position(line, i)),
                            text + " offset " + i);
                        if (i < line.length()) {
                            char c = line.charAt(i);
                            if (c == quote)
                                quote = 0;
                            else if (quote == 0 && (c == '"' || c == '\''))
                                quote = c;
                        }
                    }
                }
            }
            finally {
                h.close();
            }
        }
    }

    @Test
    public void internalSubsetResumesOrdinaryMarkupContext() {
        EditorHarness h = EditorHarness
                .create("<!DOCTYPE e [\n<!-- internal comment -->\n<!ENTITY msg 'a value'>\n]>\n<e a=\"v\"/>")
                .mode(XmlMode.getMode());
        try {
            h.buffer().refreshParse();
            assertEquals(
                COMMENT,
                h.buffer().getMode().lexicalContext(h.buffer(), new Position(h.buffer().getLine(1), 5)));
            assertEquals(
                STRING,
                h.buffer()
                        .getMode()
                        .lexicalContext(h.buffer(), new Position(h.buffer().getLine(2), "<!ENTITY msg 'a".length())));
            assertEquals(
                NEUTRAL,
                h.buffer().getMode().lexicalContext(h.buffer(), new Position(h.buffer().getLine(3), 2)));
            assertEquals(
                STRING,
                h.buffer().getMode().lexicalContext(h.buffer(), new Position(h.buffer().getLine(4), 6)));
        }
        finally {
            h.close();
        }
    }

    @Test
    public void closingDoctypeQuoteInsertsOnceAndUndoesOnce() {
        String[] prefixes = { "<!DOCTYPE e SYSTEM \"file:/", "<!DOCTYPE e SYSTEM \"file:/\n  schema/" };
        for (String prefix : prefixes) {
            EditorHarness h = EditorHarness.create(prefix).mode(XmlMode.getMode());
            try {
                Line last = h.buffer().getLastLine();
                h.cursor(last.lineNumber(), last.length());
                EditCommands.insertNormalChar(h.editor(), '"');
                assertEquals(prefix + '"', h.value());
                EditCommands.undo(h.editor());
                assertEquals(prefix, h.value());
            }
            finally {
                h.close();
            }
        }
    }

    @Test
    public void quoteInBareDoctypeAutoPairs() {
        // A quote in a DOCTYPE not already inside a quoted identifier
        // opens a string, so it auto-pairs like a neutral quote.
        EditorHarness h = EditorHarness.create("<!DOCTYPE e ").mode(XmlMode.getMode());
        try {
            h.cursor(0, "<!DOCTYPE e ".length());
            EditCommands.insertNormalChar(h.editor(), '"');
            assertEquals("<!DOCTYPE e \"\"", h.value());
            assertEquals("<!DOCTYPE e ".length() + 1, h.offset());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void emptyAttributeBackspaceDeletesBothQuotes() {
        EditorHarness h = EditorHarness.create("<e a=\"\"/>").mode(XmlMode.getMode());
        try {
            h.cursor(0, 6);
            EditCommands.backspace(h.editor());
            assertEquals("<e a=/>", h.value());
            EditCommands.undo(h.editor());
            assertEquals("<e a=\"\"/>", h.value());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void attributeQuotesCanBeReplacedWithSingleQuotes() {
        EditorHarness h = EditorHarness.create("<e a/>").mode(XmlMode.getMode());
        try {
            h.cursor(0, 4).keys("=");
            assertEquals("<e a=\"\"/>", h.value());
            h.assertCursorAt(0, 6);
            h.keys("<BS>");
            assertEquals("<e a=/>", h.value());
            h.assertCursorAt(0, 5);
            h.keys("'");
            assertEquals("<e a=''/>", h.value());
            h.assertCursorAt(0, 6);
            EditCommands.undo(h.editor());
            assertEquals("<e a=/>", h.value());
            h.assertCursorAt(0, 5);
            h.keys("'<BS>");
            assertEquals("<e a=/>", h.value());
            h.assertCursorAt(0, 5);
            EditCommands.undo(h.editor());
            assertEquals("<e a=''/>", h.value());
            h.assertCursorAt(0, 6);
            h.keys("'");
            assertEquals("<e a=''/>", h.value());
            h.assertCursorAt(0, 7);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void oppositeQuoteInsideAttributeValueIsLiteral() {
        for (char outer : new char[] { '"', '\'' }) {
            char inner = outer == '"' ? '\'' : '"';
            String prefix = "<e a=" + outer;
            EditorHarness h = EditorHarness.create(prefix + outer + "/>").mode(XmlMode.getMode());
            try {
                h.cursor(0, prefix.length()).keys(String.valueOf(inner));
                assertEquals(prefix + inner + outer + "/>", h.value());
                h.assertCursorAt(0, prefix.length() + 1);
            }
            finally {
                h.close();
            }
        }
    }

    @Test
    public void commentAndCdataQuotesAreLiteral() {
        for (String prefix : new String[] { "<!-- ", "<![CDATA[ " }) {
            for (char quote : new char[] { '"', '\'' }) {
                EditorHarness h = EditorHarness.create(prefix).mode(XmlMode.getMode());
                try {
                    h.cursor(0, prefix.length());
                    EditCommands.insertNormalChar(h.editor(), quote);
                    assertEquals(prefix + quote, h.value());
                    EditCommands.insertNormalChar(h.editor(), quote);
                    h.cursor(0, prefix.length() + 1);
                    EditCommands.backspace(h.editor());
                    assertEquals(prefix + quote, h.value());
                }
                finally {
                    h.close();
                }
            }
        }
    }

    @Test
    public void quotePairsImmediatelyAfterCommentAndCdataClosers() {
        for (String text : new String[] { "<!-- x -->", "<![CDATA[ x ]]>" }) {
            EditorHarness h = EditorHarness.create(text).mode(XmlMode.getMode());
            try {
                h.cursor(0, text.length());
                EditCommands.insertNormalChar(h.editor(), '"');
                assertEquals(text + "\"\"", h.value());
            }
            finally {
                h.close();
            }
        }
    }

    @Test
    public void slashSelfClosesUnclosedTag() {
        EditorHarness h = EditorHarness.create("<e").mode(XmlMode.getMode());
        try {
            h.cursor(0, 2).keys("/");
            assertEquals("<e/>", h.value());
            h.assertCursorAt(0, 4);
            EditCommands.undo(h.editor());
            assertEquals("<e", h.value());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void slashSelfClosesTagWithAttributes() {
        EditorHarness h = EditorHarness.create("<e a=\"x\" ").mode(XmlMode.getMode());
        try {
            h.cursor(0, 9).keys("/");
            assertEquals("<e a=\"x\" />", h.value());
            h.assertCursorAt(0, 11);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void slashSelfClosesTagMidLine() {
        EditorHarness h = EditorHarness.create("<root><e").mode(XmlMode.getMode());
        try {
            h.cursor(0, 8).keys("/");
            assertEquals("<root><e/>", h.value());
            h.assertCursorAt(0, 10);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void slashSelfClosesTagOnLaterLine() {
        EditorHarness h = EditorHarness.create("<e\n  a=\"x\"").mode(XmlMode.getMode());
        try {
            h.cursor(1, 7).keys("/");
            assertEquals("<e\n  a=\"x\"/>", h.value());
            h.assertCursorAt(1, 9);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void slashInClosedTagInsertsPlain() {
        EditorHarness h = EditorHarness.create("<e></e>").mode(XmlMode.getMode());
        try {
            h.cursor(0, 2).keys("/");
            assertEquals("<e/></e>", h.value());
            h.assertCursorAt(0, 3);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void slashInAttributeValueInsertsPlain() {
        EditorHarness h = EditorHarness.create("<e href=\"http://").mode(XmlMode.getMode());
        try {
            h.cursor(0, 16).keys("/");
            assertEquals("<e href=\"http:///", h.value());
            h.assertCursorAt(0, 17);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void slashInCommentAndCdataInsertsPlain() {
        for (String prefix : new String[] { "<!-- a", "<![CDATA[ a" }) {
            EditorHarness h = EditorHarness.create(prefix).mode(XmlMode.getMode());
            try {
                h.cursor(0, prefix.length()).keys("/");
                assertEquals(prefix + "/", h.value());
            }
            finally {
                h.close();
            }
        }
    }

    @Test
    public void slashInProcessingInstructionInsertsPlain() {
        EditorHarness h = EditorHarness.create("<?xml version=\"1.0\"").mode(XmlMode.getMode());
        try {
            h.cursor(0, 19).keys("/");
            assertEquals("<?xml version=\"1.0\"/", h.value());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void slashAfterSlashInsertsPlain() {
        EditorHarness h = EditorHarness.create("<e/").mode(XmlMode.getMode());
        try {
            h.cursor(0, 3).keys("/");
            assertEquals("<e//", h.value());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void slashAfterAngleInsertsEndTag() {
        EditorHarness h = EditorHarness.create("<a>").mode(XmlMode.getMode());
        try {
            h.value("<a>\n");
            h.cursor(1, 0).keys("<").keys("/");
            assertEquals("<a>\n</a>", h.value());
        }
        finally {
            h.close();
        }
    }

    @Test
    public void slashSelfClosesTagFollowedByMarkup() {
        EditorHarness h = EditorHarness.create("<root>\n  <e\n</root>").mode(XmlMode.getMode());
        try {
            h.cursor(1, 4).keys("/");
            assertEquals("<root>\n  <e/>\n</root>", h.value());
            h.assertCursorAt(1, 6);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void quotedAngleDoesNotCloseTag() {
        String[] texts = { "<e a=\"x>y\" ", "<e\n  a='x>y' ", "<!-- don't > --><e " };
        for (String text : texts) {
            EditorHarness h = EditorHarness.create(text).mode(XmlMode.getMode());
            try {
                Line last = h.buffer().getLastLine();
                h.cursor(last.lineNumber(), last.length()).keys("/");
                assertEquals(text + "/>", h.value(), text);
            }
            finally {
                h.close();
            }
        }
    }

    @Test
    public void slashInEndTagOrDoctypeInsertsPlain() {
        for (String text : new String[] { "<e></e", "<!DOCTYPE e " }) {
            EditorHarness h = EditorHarness.create(text).mode(XmlMode.getMode());
            try {
                h.cursor(0, text.length()).keys("/");
                assertEquals(text + "/", h.value(), text);
            }
            finally {
                h.close();
            }
        }
    }
}
