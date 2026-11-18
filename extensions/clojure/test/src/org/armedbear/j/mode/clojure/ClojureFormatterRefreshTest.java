/*
 * ClojureFormatterRefreshTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later.
 */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Formatter;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegment;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.mode.compare.CompareBuffer;
import org.armedbear.j.mode.compare.DiffAlignment;
import org.armedbear.j.mode.compare.Side;
import org.junit.jupiter.api.Test;

public class ClojureFormatterRefreshTest {
    private static EditorHarness clojure(String text) {
        return EditorHarness.create(text).mode(ClojureMode.create(90001));
    }

    private record Rendered(String text, int[] faces) {}

    private static Rendered render(Formatter formatter, Line line) {
        LineSegmentList segments = formatter.formatLine(line);
        int length = 0;
        for (int i = 0; i < segments.size(); ++i)
            length += segments.getSegment(i).length();
        int[] faces = new int[length];
        StringBuilder text = new StringBuilder(length);
        int offset = 0;
        for (int i = 0; i < segments.size(); ++i) {
            LineSegment segment = segments.getSegment(i);
            text.append(segment.getText());
            Arrays.fill(faces, offset, offset + segment.length(), segment.getFormat());
            offset += segment.length();
        }
        return new Rendered(text.toString(), faces);
    }

    private static void assertFace(Formatter formatter, Line line, String token, int face) {
        Rendered rendered = render(formatter, line);
        assertEquals(line.getText(), rendered.text());
        int start = line.getText().indexOf(token);
        assertTrue(start >= 0, token);
        for (int offset = start; offset < start + token.length(); ++offset)
            assertEquals(face, rendered.faces()[offset], "face at " + offset + " of " + rendered.text());
    }

    private static void replace(Buffer buffer, Line line, String text) {
        assertTrue(buffer.withWriteLock(() -> {
            line.setText(text);
            buffer.setNeedsParsing(true);
        }));
    }

    private static void assertDefinerEdit(String before, String after, int beforeFace, int afterFace) {
        EditorHarness h = clojure(before + "\n  answer 42)");
        try {
            ClojureFormatter formatter = assertInstanceOf(ClojureFormatter.class, h.buffer().getFormatter());
            Line head = h.buffer().getFirstLine();
            Line name = head.next();
            formatter.parseBuffer();
            assertFace(formatter, name, "answer", beforeFace);
            assertEquals(0, head.flags());
            assertEquals(0, name.flags());

            replace(h.buffer(), head, after);
            boolean repaint = formatter.parseBuffer();

            // Semantic changes on a later line still require repaint when lexical flags do not change.
            assertAll(
                    () -> assertEquals(0, head.flags()),
                    () -> assertEquals(0, name.flags()),
                    () -> assertFace(formatter, name, "answer", afterFace),
                    () -> assertTrue(repaint, "the changed definition face must request repaint"));
        }
        finally {
            h.close();
        }
    }

    @Test
    public void removingDefinerRepaintsTheLaterDefinitionName() {
        assertDefinerEdit("(def", "(deff", ClojureFormatter.DEFINITION, ClojureFormatter.TEXT);
    }

    @Test
    public void addingDefinerRepaintsTheLaterDefinitionName() {
        assertDefinerEdit("(deff", "(def", ClojureFormatter.TEXT, ClojureFormatter.DEFINITION);
    }

    @Test
    public void editedDefinitionNameUsesThePriorLineFrameBeforeIdleParse() {
        EditorHarness h = clojure("(def\n  old 42)");
        try {
            ClojureFormatter formatter = assertInstanceOf(ClojureFormatter.class, h.buffer().getFormatter());
            Line name = h.buffer().getFirstLine().next();
            formatter.parseBuffer();
            assertFace(formatter, name, "old", ClojureFormatter.DEFINITION);

            replace(h.buffer(), name, "  fresh 42)");

            // Display can format the edited line before the idle parser refreshes its cached spans.
            assertFace(formatter, name, "fresh", ClojureFormatter.DEFINITION);
            formatter.parseBuffer();
            assertFace(formatter, name, "fresh", ClojureFormatter.DEFINITION);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void editedMetadataDefinitionNameKeepsItsFrameBeforeIdleParse() {
        EditorHarness h = clojure("(def ^\n  :private\n  old 42)");
        try {
            ClojureFormatter formatter = assertInstanceOf(ClojureFormatter.class, h.buffer().getFormatter());
            Line name = h.buffer().getFirstLine().next().next();
            formatter.parseBuffer();
            assertFace(formatter, name, "old", ClojureFormatter.DEFINITION);

            replace(h.buffer(), name, "  fresh 42)");

            assertFace(formatter, name, "fresh", ClojureFormatter.DEFINITION);
            formatter.parseBuffer();
            assertFace(formatter, name, "fresh", ClojureFormatter.DEFINITION);
        }
        finally {
            h.close();
        }
    }

    private static Side side(String text) {
        return Side.of(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    private static ClojureFormatter nativeFormatter(Buffer side) throws Exception {
        Formatter wrapper = side.getFormatter();
        Field own = wrapper.getClass().getDeclaredField("own");
        own.setAccessible(true);
        return assertInstanceOf(ClojureFormatter.class, own.get(wrapper));
    }

    private static void assertLiteralContinuation(Buffer side, int number) {
        Line line = side.getLine(number);
        assertAll(
                () -> assertFace(side.getFormatter(), line, line.getText(), ClojureFormatter.STRING),
                () -> {
                    char[] masked = side.getMode().getSyntaxIterator(null).hideSyntacticWhitespace(line);
                    assertEquals(line.length(), masked.length);
                    for (char syntax : new char[] {'(', ';', ')'})
                        assertEquals('X', masked[line.getText().indexOf(syntax)], "literal " + syntax);
                },
                () -> assertEquals(LexicalContext.STRING,
                        side.getMode().lexicalContext(side, new org.armedbear.j.Position(line, 0))),
                () -> assertEquals(LexicalContext.STRING,
                        side.getMode().lexicalContext(side, new org.armedbear.j.Position(line, line.length()))),
                () -> {
                    LexicalContext[] contexts = side.getMode().lexicalContexts(side, line, line.length()).orElseThrow();
                    assertEquals(line.length() + 1, contexts.length);
                    for (LexicalContext context : contexts)
                        assertEquals(LexicalContext.STRING, context);
                });
    }

    @Test
    public void realCompareSidesKeepNativeMultilineDocstringAndRegexContext() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            EditorHarness h = clojure("");
            CompareBuffer comparison = null;
            try {
                String source = "(defn example\n"
                        + "  \"docstring begins\n"
                        + "  (doc ; not a comment)\n"
                        + "  docstring ends\"\n"
                        + "  []\n"
                        + "  #\"regex begins\n"
                        + "  (regex ; not a comment)\n"
                        + "  regex ends\")\n";
                Side oldText = side(source);
                Side newText = side(source.replace("example", "replacement"));
                comparison = CompareBuffer.open(null, h.buffer().getMode(), null,
                        "old.clj", oldText, "new.clj", newText,
                        DiffAlignment.of(oldText.lines(), newText.lines()));

                for (Buffer side : List.<Buffer>of(comparison.getOld(), comparison)) {
                    ClojureFormatter nativeFormatter = nativeFormatter(side);
                    assertNull(nativeFormatter.existingIndexProvider());
                    assertAll(
                            () -> assertLiteralContinuation(side, 2),
                            () -> assertLiteralContinuation(side, 6));
                    Line end = side.getLine(7);
                    assertFace(side.getFormatter(), end, ")", ClojureFormatter.TEXT);
                    assertEquals(')', side.getMode().getSyntaxIterator(null)
                            .hideSyntacticWhitespace(end)[end.length() - 1]);
                    assertEquals(LexicalContext.NEUTRAL,
                            nativeFormatter.lexicalContextAt(end, end.length()).orElseThrow());
                    assertNull(nativeFormatter.index());
                    assertNull(nativeFormatter.existingIndexProvider());
                }
            }
            catch (Exception e) {
                throw new AssertionError(e);
            }
            finally {
                try {
                    if (comparison != null)
                        comparison.close(null);
                }
                finally {
                    h.close();
                }
            }
        });
    }
}
