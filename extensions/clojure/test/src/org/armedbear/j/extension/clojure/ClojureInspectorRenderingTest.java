/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Formatter;
import org.armedbear.j.Line;
import org.armedbear.j.TextLine;
import org.armedbear.j.mode.clojure.ClojureFormatter;
import org.armedbear.j.util.Utilities;
import org.junit.jupiter.api.Test;

/** The inspector's flat rendering, read as data and never evaluated. */
class ClojureInspectorRenderingTest {

    @Test
    void adjacentValuesHaveIndependentSyntaxAndRawNavigationOffsets() {
        EditorHarness h = EditorHarness.create();
        try {
            // The first printed value is truncated mid-string. Neither that quote nor
            // the semicolon in the inspector label should affect the map's syntax.
            String prefix = ";\t";
            String truncated = "\"...";
            String form = "{:k\t[42 \"x\" true nil (inc 1)]}";
            var result = new NreplSession.Inspection("c", "u", 1,
                    "[\";\\t\" [:value \"\\\"...\" 7] [:value \"{:k\\t[42 \\\"x\\\" true nil (inc 1)]}\" 8] \" :label\"]", null);
            var inspector = new ClojureInspectorBuffer(h.buffer(), null, result);
            Line line = inspector.getLine(1);
            int rawStart = prefix.length() + truncated.length();
            assertEquals(7, inspector.valueIndexAt(1, rawStart - 1));
            assertEquals(8, inspector.valueIndexAt(1, rawStart));
            assertEquals(-1, inspector.valueIndexAt(1, rawStart + form.length()));

            int tabs = inspector.getTabWidth();
            String before = Utilities.detab(prefix + truncated, tabs);
            String displayedForm = Utilities.detab(form, tabs, before.length());
            var source = new ClojureFormatter(h.buffer());
            int plain = faces(source, new TextLine("x"), "x").get(0);
            List<Integer> expected = new ArrayList<>(
                    Collections.nCopies(before.length() - truncated.length(), plain));
            expected.addAll(faces(source, new TextLine(truncated), truncated));
            expected.addAll(faces(source, new TextLine(displayedForm), displayedForm));
            expected.addAll(Collections.nCopies(" :label".length(), plain));
            assertEquals(expected, faces(inspector.getFormatter(), line, before + displayedForm + " :label"));
        } finally {
            h.close();
        }
    }

    private static List<Integer> faces(Formatter formatter, Line line, String expectedText) {
        var segments = formatter.formatLine(line);
        var faces = new ArrayList<Integer>();
        var text = new StringBuilder();
        for (int i = 0; i < segments.size(); ++i) {
            var segment = segments.getSegment(i);
            text.append(segment.getText());
            for (int j = 0; j < segment.length(); ++j)
                faces.add(segment.getFormat());
        }
        assertEquals(expectedText, text.toString());
        return faces;
    }

    private record Shown(String text, List<int[]> spans) {
        /** The text a span covers, by its idx. */
        String valueText(int idx) {
            String[] lines = text.split("\n", -1);
            for (int[] span : spans)
                if (span[3] == idx)
                    return lines[span[0]].substring(span[1], span[2]);
            return null;
        }
    }

    private static Shown show(String edn) {
        StringBuilder text = new StringBuilder();
        List<int[]> spans = new ArrayList<>();
        ClojureInspectorBuffer.Rendering.parse(edn).writeTo(text, spans, 0);
        return new Shown(text.toString(), spans);
    }

    private static String note(String edn) {
        StringBuilder text = new StringBuilder();
        var rendering = ClojureInspectorBuffer.Rendering.parse(edn);
        rendering.writeTo(text, new ArrayList<>(), 0);
        try {
            var field = rendering.getClass().getDeclaredField("note");
            field.setAccessible(true);
            return (String) field.get(rendering);
        }
        catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** What cider-nrepl 0.50.2 sends for {:a 1}: (pr-str (seq rendered)) of Orchard 0.27.2 list directives. */
    @Test
    void legacyOrchardListDirectives() {
        String edn = "(\"Class\" \": \" (:value \"clojure.lang.PersistentArrayMap\" 0) (:newline) "
                + "(:newline) \"--- Contents:\" (:newline) \"  \" (:value \":a\" 1) \" = \" (:value \"1\" 2) (:newline))";
        Shown shown = show(edn);
        assertEquals("Class: clojure.lang.PersistentArrayMap\n\n--- Contents:\n  :a = 1\n", shown.text());
        assertEquals("clojure.lang.PersistentArrayMap", shown.valueText(0));
        assertEquals(":a", shown.valueText(1));
        assertEquals("1", shown.valueText(2));
        assertEquals(3, shown.spans().size());
        int[] one = shown.spans().get(2);
        assertArrayEquals(new int[] {3, 7, 8, 2}, one, "line 3, columns 7-8, idx 2");
        assertNull(note(edn));
    }

    /** The documented modern form: vectors, as the CIDER protocol page shows. */
    @Test
    void modernVectorDirectives() {
        Shown shown = show("[\"Count: 2\" [:newline] \"  0. \" [:value \"\\\"x\\\"\" 7] [:newline] [:indent 4] [:value \"nil\" 8]]");
        assertEquals("Count: 2\n  0. \"x\"\n    nil", shown.text());
        assertEquals("\"x\"", shown.valueText(7));
        assertEquals("nil", shown.valueText(8));
    }

    /** Legacy source as written in Orchard, (list :value s n), reads the same once a symbol heads it. */
    @Test
    void listHeadedBySymbol() {
        Shown shown = show("((list :value \"v\" 3) (list :newline))");
        assertEquals("v\n", shown.text());
        assertEquals("v", shown.valueText(3));
    }

    @Test
    void escapesAreDecodedNotEvaluated() {
        Shown shown = show("(\"tab\\there\" \"\\u00e9\\\\\" (:value \"(println \\\"boom\\\")\" 0) \"a\\nb\")");
        assertEquals("tab\there\u00e9\\(println \"boom\")a\nb", shown.text());
        assertEquals("(println \"boom\")", shown.valueText(0));
    }

    @Test
    void valueWithNewlineStaysOneSpan() {
        Shown shown = show("((:value \"{:a 1\\n :b 2}\" 5))");
        assertEquals("{:a 1  :b 2}", shown.text());
        assertEquals("{:a 1  :b 2}", shown.valueText(5));
    }

    @Test
    void unknownAndOddDirectivesAreSkipped() {
        Shown shown = show("(\"a\" (:frobnicate 1 2) (:value \"x\") (:value \"y\" -1) (:value \"z\" 1.5) "
                + "(:value \"big\" 99999999999) 42 nil {:k \"v\"} #{1} \\c \\( (:page 2) \"b\")");
        // A value with no usable index is still shown, but is not actionable.
        assertEquals("axyzbigb", shown.text());
        assertTrue(shown.spans().isEmpty());
    }

    @Test
    void malformedInputRendersWhatParsedWithANote() {
        Shown unterminated = show("(\"ok\" (:newline) \"bro");
        assertEquals("ok\nbro", unterminated.text());
        assertNotNull(note("(\"ok\" (:newline) \"bro"));

        assertEquals("ok", show("(\"ok\" ] \"never\")").text());
        assertNotNull(note("(\"ok\" ] \"never\")"));

        assertEquals("a", show("(\"a\" \"\\q\" \"b\")").text());
        assertNotNull(note("(\"a\" \"\\uZZZZ\")"));
        assertNotNull(note("(\"a\" \"\\u00"));
        assertEquals("", show("").text());
        assertNotNull(note(null));
    }

    @Test
    void deepNestingAndHugeInputAreBounded() {
        String deep = "(".repeat(10_000) + "\"x\"" + ")".repeat(10_000);
        assertEquals("", show(deep).text());
        assertNotNull(note(deep));

        StringBuilder huge = new StringBuilder("(");
        for (int i = 0; i < 200_000; ++i)
            huge.append("(:value \"v\" ").append(i).append(") ");
        huge.append(')');
        Shown shown = show(huge.toString());
        assertTrue(shown.spans().size() <= 100_000, "elements capped");
        assertTrue(shown.text().length() <= 1 << 20, "text capped");
        assertNotNull(note(huge.toString()));
    }

    @Test
    void indentIsCapped() {
        assertEquals(1000, show("([:indent 999999999])").text().length());
        assertEquals("", show("([:indent -5])").text());
    }
}
