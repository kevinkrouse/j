/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.armedbear.j.mode.java.JavaMode;
import org.armedbear.j.mode.lisp.LispMode;
import org.armedbear.j.mode.text.PlainTextMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

public class SexpCommandsTest {
    @Test
    void lispApiWrappersAndNamedCommandsKeepTheirMotionAndSelectionBehavior() {
        EditorHarness h = EditorHarness.create("(alpha beta) tail").mode(LispMode.getMode());
        try {
            LispMode.forwardSexp();
            assertEquals(12, h.editor().getDotOffset());
            LispMode.backwardSexp();
            assertEquals(0, h.editor().getDotOffset());
            h.editor().executeCommand("downList");
            assertEquals(1, h.editor().getDotOffset());
            LispMode.backwardUpList();
            assertEquals(0, h.editor().getDotOffset());
            LispMode.markSexp();
            assertEquals(0, h.editor().getMark().getOffset());
            assertEquals(12, h.editor().getDotOffset());
            assertEquals(12, h.editor().getDisplay().getCaretCol());
            h.assertText("(alpha beta) tail\n");
        }
        finally { h.close(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"(alpha)", "(alpha\n beta)", "a", "😀"})
    void markSexpInVisualModeSelectsOnlyTheForm(String form) {
        String suffix = form.contains("\n") ? "\n(next)" : "(next)";
        EditorHarness h = EditorHarness.create(form + suffix).mode(LispMode.getMode()).vim().keys("v");
        try {
            h.editor().executeCommand("markSexp");
            assertEquals(form, Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"(alpha)", "  (alpha\n    beta) ; keep\n"})
    void expandSelectionInVisualModeDoesNotSelectIntoTheNextForm(String expected) {
        EditorHarness h = EditorHarness.create(expected + "(next)").mode(LispMode.getMode()).vim();
        try {
            h.cursor(0, expected.indexOf('(') + 1).keys("v");
            h.editor().executeCommand("expandSelection");
            assertEquals(expected, Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    /** Each further expandSelection in Java, from the caret at ^, selects the next text. */
    private static void assertJavaGrowth(String marked, String... selections) {
        int at = marked.indexOf('^');
        String source = marked.replace("^", "");
        int line = (int) source.substring(0, at).chars().filter(c -> c == '\n').count();
        EditorHarness h = EditorHarness.create(source).mode(JavaMode.getMode())
                .cursor(line, at - source.lastIndexOf('\n', at - 1) - 1);
        try {
            h.buffer().getFormatter().parseBuffer();
            for (String selection : selections) {
                h.editor().executeCommand("expandSelection");
                assertEquals(selection, Region.ofSelection(h.editor()).toString());
            }
            h.editor().executeCommand("expandSelection");
            assertEquals("No form to select", h.status());
            assertEquals(selections[selections.length - 1], Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
        "f(a + ^b); | b → a + b → (a + b)",
        "f(a +^ b); | a + b → (a + b)",
        "f(a, ^(b), c); | a, (b), c → (a, (b), c)",
        "g(f(a + ^b)); | b → a + b → (a + b) → f(a + b) → (f(a + b))",
        "foo(new int[] {1, ^2}); | 2 → 1, 2 → {1, 2} → new int[] {1, 2} → (new int[] {1, 2})",
        "f(\")\", ^x); | x → \")\", x → (\")\", x)"
    }, delimiter = '|', quoteCharacter = '%')
    void javaExpandSelectionGrowsFromTheWordThroughEachGroupsContentsToTheGroup(String marked, String selections) {
        assertJavaGrowth(marked.strip(), java.util.Arrays.stream(selections.split("→")).map(String::strip)
                .toArray(String[]::new));
    }

    @Test
    void javaExpandSelectionTakesTheWholeIdentifierAtTheCaret() {
        EditorHarness h = EditorHarness.create("    int x_1 = 1;").mode(JavaMode.getMode()).cursor(0, 8);
        try {
            h.editor().executeCommand("expandSelection");
            assertEquals("x_1", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @Test
    void javaExpandSelectionTakesWholeLinesWhenTheGroupOwnsThem() {
        assertJavaGrowth("void m() {\n    {\n        int ^x = 1;\n    }\n}",
                "x", "\n        int x = 1;\n    ", "    {\n        int x = 1;\n    }\n",
                "\n    {\n        int x = 1;\n    }\n", "{\n    {\n        int x = 1;\n    }\n}");
    }

    /** The selection after uses of expandSelection in Java, from the caret at line and offset. */
    private static String javaSelectionAfter(String text, int line, int offset, int uses) {
        EditorHarness h = EditorHarness.create(text).mode(JavaMode.getMode()).cursor(line, offset);
        try {
            h.buffer().getFormatter().parseBuffer();
            for (int i = 0; i < uses; i++)
                h.editor().executeCommand("expandSelection");
            return Region.ofSelection(h.editor()).toString();
        } finally {
            h.close();
        }
    }

    @Test
    void javaGroupOwnsItsLinesWhenOnlyACommentFollowsIt() {
        // In Java a ; is code, and // starts a comment.
        assertEquals("{\n    1, 2\n   }",
                javaSelectionAfter("int[] xs =\n   {\n    1, 2\n   }; consume(xs);\nnext();", 2, 4, 3));
        assertEquals("   {\n    1, 2\n   } // ok\n",
                javaSelectionAfter("g(\n   {\n    1, 2\n   } // ok\n);", 2, 4, 3));
    }

    @Test
    void javaExpandSelectionGrowsFromAOneCharacterVisualSelection() {
        EditorHarness h = EditorHarness.create("f(a + x);").mode(JavaMode.getMode()).vim();
        try {
            h.buffer().getFormatter().parseBuffer();
            h.cursor(0, 6).keys("v");
            h.editor().executeCommand("expandSelection");
            assertEquals("a + x", Region.ofSelection(h.editor()).toString());
            h.editor().executeCommand("expandSelection");
            assertEquals("(a + x)", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @Test
    void javaExpandSelectionIncludesTheOpenerAtTheMark() {
        EditorHarness h = EditorHarness.create("f(ab);").mode(JavaMode.getMode()).cursor(0, 4);
        try {
            h.buffer().getFormatter().parseBuffer();
            h.editor().setMark(0, 1);
            h.editor().executeCommand("expandSelection");
            assertEquals("(ab)", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @Test
    void javaExpandSelectionLooksPastAnInnerGroupThatEndsInsideTheSelection() {
        EditorHarness h = EditorHarness.create("f((x) + y);").mode(JavaMode.getMode()).cursor(0, 8);
        try {
            h.buffer().getFormatter().parseBuffer();
            h.editor().setMark(0, 3);
            h.editor().executeCommand("expandSelection");
            assertEquals("(x) + y", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }

    @Test
    void unsupportedModeDoesNotBorrowCommonLispOrDestroySelection() {
        EditorHarness h = EditorHarness.create("(alpha) tail").mode(PlainTextMode.getMode()).cursor(0, 2);
        try {
            Position mark = new Position(h.buffer().getFirstLine(), 1);
            h.editor().setMark(mark);
            h.editor().executeCommand("forwardSexp");
            assertEquals(2, h.editor().getDotOffset());
            assertSame(mark, h.editor().getMark());
            assertEquals(1, mark.getOffset());
            h.assertText("(alpha) tail\n");
        }
        finally { h.close(); }
    }
}
