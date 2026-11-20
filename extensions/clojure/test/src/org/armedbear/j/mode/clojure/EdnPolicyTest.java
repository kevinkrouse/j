/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Formatter;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegment;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.TextLine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class EdnPolicyTest {
    private static int[] faces(Formatter formatter, Line line) {
        LineSegmentList segments = formatter.formatLine(line);
        StringBuilder text = new StringBuilder();
        int[] faces = new int[line.length()];
        for (int i = 0; i < segments.size(); ++i) {
            LineSegment segment = segments.getSegment(i);
            Arrays.fill(faces, text.length(), text.length() + segment.length(), segment.getFormat());
            text.append(segment.getText());
        }
        assertEquals(line.getText(), text.toString());
        return faces;
    }

    private static void assertFace(Formatter formatter, Line line, String token, int face) {
        int[] faces = faces(formatter, line);
        int start = line.getText().indexOf(token);
        assertTrue(start >= 0, token);
        for (int offset = start; offset < start + token.length(); ++offset)
            assertEquals(face, faces[offset], token + " at " + offset + " of " + line.getText());
    }

    @Test
    public void codeLookingListsHaveNoOperatorDefinerOrDefinitionFaces() {
        String source = "(defn example [x] \"body\") ; note\n{:when (with-open [r x] (when r 1)) :n 2 :b true :z nil}";
        EditorHarness h = EditorHarness.create(source).mode(EdnMode.create(90070));
        try {
            ClojureFormatter formatter = assertInstanceOf(ClojureFormatter.class, h.buffer().getFormatter());
            assertTrue(formatter.isDataOnly());
            formatter.parseBuffer();
            Line first = h.buffer().getFirstLine();
            Line second = first.next();
            assertFace(formatter, first, "defn", ClojureFormatter.TEXT);
            assertFace(formatter, first, "example", ClojureFormatter.TEXT);
            assertFace(formatter, first, "\"body\"", ClojureFormatter.STRING);
            assertFace(formatter, first, "; note", ClojureFormatter.COMMENT);
            assertFace(formatter, second, ":when", ClojureFormatter.KEYWORD);
            assertFace(formatter, second, "with-open", ClojureFormatter.TEXT);
            assertFace(formatter, second, "(when", ClojureFormatter.TEXT);
            assertFace(formatter, second, "2", ClojureFormatter.NUMBER);
            assertFace(formatter, second, "true", ClojureFormatter.CONSTANT);
            assertFace(formatter, second, "nil", ClojureFormatter.CONSTANT);

            // The same bytes under the code policy keep their semantic faces.
            ClojureFormatter code = new ClojureFormatter(h.buffer());
            try {
                assertFalse(code.isDataOnly());
                assertFace(code, first, "defn", ClojureFormatter.KEYWORD);
                assertFace(code, first, "example", ClojureFormatter.DEFINITION);
                assertFace(code, second, "with-open", ClojureFormatter.FUNCTION);
            }
            finally {
                code.dispose();
            }
        }
        finally {
            h.close();
        }
    }

    @Test
    public void percentSymbolsAreOrdinaryDataRatherThanArgumentLiterals() {
        TextLine line = new TextLine("(% %1 %& %foo)");
        EditorHarness h = EditorHarness.create("").mode(EdnMode.create(90071));
        try {
            ClojureFormatter data = new ClojureFormatter(h.buffer(), true);
            ClojureFormatter code = new ClojureFormatter(h.buffer());
            try {
                for (String symbol : new String[] {"%", "%1", "%&", "%foo"})
                    assertFace(data, line, symbol, ClojureFormatter.TEXT);
                assertFace(code, line, "%1", ClojureFormatter.READER);
            }
            finally {
                data.dispose();
                code.dispose();
            }
        }
        finally {
            h.close();
        }
    }

    @Test
    public void editingACarriedStringBoundaryRepaintsAndRestoresLaterDataFaces() {
        EditorHarness h = EditorHarness.create("(when x)\n(defn value [])").mode(EdnMode.create(90074));
        try {
            ClojureFormatter formatter = (ClojureFormatter) h.buffer().getFormatter();
            Line first = h.buffer().getFirstLine(), second = first.next();
            formatter.parseBuffer();
            assertFace(formatter, second, "defn", ClojureFormatter.TEXT);
            h.buffer().withWriteLock(() -> {
                first.setText("(when \"x)");
                h.buffer().setNeedsParsing(true);
            });
            assertTrue(formatter.parseBuffer());
            assertFace(formatter, second, second.getText(), ClojureFormatter.STRING);
            h.buffer().withWriteLock(() -> {
                first.setText("(when \"x\")");
                h.buffer().setNeedsParsing(true);
            });
            assertTrue(formatter.parseBuffer());
            assertFace(formatter, second, "defn", ClojureFormatter.TEXT);
            assertFace(formatter, second, "value", ClojureFormatter.TEXT);
        }
        finally { h.close(); }
    }

    @Test
    public void taggedValuesDiscardsAndLiteralsStaySourceWithoutReaderFunctions() {
        String source = "[#inst \"2020-01-01\" #uuid \"00000000-0000-0000-0000-000000000000\" "
                + "#my/unknown (when x) #_ (defn hidden []) \\( \"a;(]\" \\newline]";
        EditorHarness h = EditorHarness.create(source).mode(EdnMode.create(90072));
        try {
            ClojureFormatter formatter = (ClojureFormatter) h.buffer().getFormatter();
            Line line = h.buffer().getFirstLine();
            assertFace(formatter, line, "#inst", ClojureFormatter.READER);
            assertFace(formatter, line, "#my/unknown", ClojureFormatter.READER);
            assertFace(formatter, line, "when", ClojureFormatter.TEXT);
            assertFace(formatter, line, "#_", ClojureFormatter.READER);
            assertFace(formatter, line, "hidden", ClojureFormatter.TEXT);
            assertFace(formatter, line, "\\(", ClojureFormatter.CHARACTER);
            assertFace(formatter, line, "\"a;(]\"", ClojureFormatter.STRING);
            assertFace(formatter, line, "\\newline", ClojureFormatter.CHARACTER);
            assertEquals(LexicalContext.STRING,
                    formatter.lexicalContextAt(line, source.indexOf("a;(]") + 2).orElseThrow());
            assertEquals(source, h.buffer().getText());
        }
        finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "(ns demo (:require [clojure.core :as c]))\n(c/when test\n  body)",
        "(when test\n  body)",
        "(with-open [r x]\n  body)",
    })
    public void dataModelIgnoresMacroRulesAndNamespaceAliases(String text) {
        ClojureIndex index = ClojureReader.parse(text);
        ClojureForm form = index.root().children().get(index.root().children().size() - 1);
        int body = text.indexOf("body");
        ClojureIndentationModel.Columns columns = token -> {
            int start = index.tokens().get(token).start();
            return start - (text.lastIndexOf('\n', start - 1) + 1);
        };
        // Even a spec full of macro rules cannot reach the data path.
        ClojureIndentationModel data = new ClojureIndentationModel(index, ClojureIndentSpec.defaults(), null, true);
        assertEquals(1, data.indentation(form, body, columns));
        ClojureIndentationModel code = new ClojureIndentationModel(index, ClojureIndentSpec.defaults(), "clj", false);
        assertEquals(2, code.indentation(form, body, columns));
    }
}
