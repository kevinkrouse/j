/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Stream;
import org.armedbear.j.EditCommands;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Position;
import org.armedbear.j.StructuralEditing.Operation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public class ClojureStructuralEditingTest {
    private static EditorHarness clojure(String text) {
        return EditorHarness.create(text).mode(ClojureMode.create(90031));
    }

    static Stream<Arguments> characterEdits() {
        List<Arguments> cases = new ArrayList<>();
        LinkedHashSet<String> prefixes = new LinkedHashSet<>();
        for (String spelling : List.of("\\newline", "\\return", "\\space", "\\tab", "\\formfeed", "\\backspace",
                "\\u00e9", "\\o101", "\\newlinr"))
            for (int length = 1; length <= spelling.length(); ++length)
                prefixes.add(spelling.substring(0, length));
        for (String prefix : prefixes) {
            for (int target = 0; target < prefix.length(); ++target) {
                String remaining = target == 0 || prefix.length() == 2 ? ""
                        : prefix.substring(0, target) + prefix.substring(target + 1);
                cases.add(Arguments.of(prefix, target, false, remaining));
                cases.add(Arguments.of(prefix, target, true, remaining));
            }
        }
        return cases.stream();
    }

    @ParameterizedTest
    @MethodSource("characterEdits")
    void everyCharacterTypingPrefixAndOffsetPreservesUnrelatedTextAndOneUndo(
            String prefix, int target, boolean backward, String remaining) {
        boolean eof = prefix.length() == 1;
        String original = eof ? prefix : "(str " + prefix + " )";
        int caret = (eof ? 0 : 5) + target + (backward ? 1 : 0);
        EditorHarness h = clojure(original).cursor(0, caret);
        try {
            if (backward) EditCommands.backspace(h.editor()); else EditCommands.delete(h.editor());
            h.assertText(eof ? "\n" : "(str " + remaining + " )\n");
            h.editor().executeCommand("undo");
            h.assertText(original + "\n");
            h.assertCursorAt(0, caret);
        }
        finally { h.close(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\\(", "\\)", "\\[", "\\]", "\\{", "\\}", "\\\""})
    void literalDelimiterDeletionRetainsTheEnclosingCloser(String literal) {
        EditorHarness h = clojure("(str " + literal + ")").cursor(0, 7);
        try {
            h.keys("<BS>");
            h.assertText("(str )\n");
            h.editor().executeCommand("undo");
            h.assertText("(str " + literal + ")\n");
            h.cursor(0, 6);
            EditCommands.delete(h.editor());
            h.assertText("(str )\n");
        }
        finally { h.close(); }
    }

    @Test
    void bothSelectionDirectionsAndDeleteCommandsExpandPartialCharacterTokens() {
        for (boolean backward : new boolean[] {false, true}) {
            for (boolean forwardSelection : new boolean[] {false, true}) {
                EditorHarness h = clojure("(str \\()").cursor(0, forwardSelection ? 6 : 5);
                try {
                    h.editor().setMark(0, forwardSelection ? 5 : 6);
                    if (backward) EditCommands.backspace(h.editor()); else EditCommands.delete(h.editor());
                    h.assertText("(str )\n");
                    h.editor().executeCommand("undo");
                    h.assertText("(str \\()\n");
                }
                finally { h.close(); }
            }
        }
    }

    @Test
    void zeroWidthSelectionDoesNotDeleteTheCharacterToken() {
        EditorHarness h = clojure("(str \\()").cursor(0, 6);
        try {
            h.editor().setMark(0, 6);
            EditCommands.backspace(h.editor());
            h.assertText("(str \\()\n");
            assertNull(h.editor().getMark());
        }
        finally { h.close(); }
    }

    @Test
    void unavailableReaderRefusesDeletionAndSelectionReplacementWithoutChangingText() {
        EditorHarness h = clojure("(str \\()").cursor(0, 7);
        try {
            h.buffer().getFormatter().dispose();
            EditCommands.backspace(h.editor());
            h.assertText("(str \\()\n");
            h.editor().setMark(0, 5);
            h.editor().insertString("replacement");
            h.assertText("(str \\()\n");
            assertEquals(5, h.editor().getMarkOffset());
            h.assertCursorAt(0, 7);
        }
        finally { h.close(); }
    }

    @Test
    void refusedColumnReplacementDoesNotInsertAtTheCaret() {
        EditorHarness h = clojure("[abc]").cursor(0, 2);
        try {
            h.editor().setMark(0, 1);
            h.editor().setColumnSelection(true);
            h.editor().insertString("Z");
            h.assertText("[abc]\n");
            assertEquals(1, h.editor().getMarkOffset());
            h.assertCursorAt(0, 2);
        }
        finally { h.close(); }
    }

    @Test
    void vimLiveAndDotReplayShareCharacterSafeBackspace() {
        EditorHarness h = clojure("(str \\()\n(str \\()").vim().cursor(0, 6);
        try {
            h.keys("a<BS><Esc>");
            h.assertText("(str )\n(str \\()\n");
            h.cursor(1, 6).keys(".");
            h.assertText("(str )\n(str )\n");
            h.keys("u");
            h.assertText("(str )\n(str \\()\n");
        }
        finally { h.close(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"(a)", "[a (b)]", "{:a 1}", "#{a b}", "#(inc %)", "'x", "`(~x ~@y)",
        "@value", "#'a/b", "^:private [x]", "#:ns{:a 1}", "#?(:clj [a] :cljs [b])", "#tag [x]",
        "\"a\\n\"", "#\"[a-z]+\"", "\\newline"})
    void readerFormsIncludeTheirPrefixesAndMoveAsCompleteUnits(String source) {
        ClojureForms forms = ClojureReader.parse(source).logicalForms();
        assertEquals(source.length(), forms.move(0, Operation.FORWARD_SEXP));
        assertEquals(0, forms.move(source.length(), Operation.BACKWARD_SEXP));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[a", "(a ]", "{:a}", "'", "#_", "^:private", "\\u00e", "\\newlinr", "] x", "\"bad\\q\""})
    void incompleteAndMalformedReaderFormsAreNotCompleteTargets(String source) {
        ClojureForms forms = ClojureReader.parse(source).logicalForms();
        assertEquals(-1, forms.move(0, Operation.FORWARD_SEXP));
    }

    @Test
    void motionKeysSkipCommasDiscardsAndMetadataDescriptorsAndQueryDoesNotMutateItsPosition() {
        EditorHarness h = clojure("^{:m true} [a, #_(ignored) (b)] tail");
        try {
            h.keys("<C-A-f>");
            h.assertCursorAt(0, 31);
            h.keys("<C-A-b><C-A-d>");
            h.assertCursorAt(0, 12);
            h.keys("<C-A-f><C-A-f>");
            h.assertCursorAt(0, 30);
            Position original = new Position(h.buffer().getFirstLine(), 28);
            Position containing = org.armedbear.j.SexpCommands.findContainingForm(h.buffer(), original);
            assertEquals(27, containing.getOffset());
            assertEquals(28, original.getOffset());
            h.cursor(0, 12).keys("<C-A-u>");
            h.assertCursorAt(0, 0);
            h.editor().executeCommand("markSexp");
            assertEquals(0, h.editor().getMarkOffset());
            h.assertCursorAt(0, 31);
        }
        finally { h.close(); }
    }

    @Test
    void actualDelimiterRolesProtectLiteralEnterWithoutEnablingAutomaticPairs() {
        EditorHarness h = clojure("(str \\()").cursor(0, 7);
        try {
            assertFalse(h.buffer().getMode().isPairDelimiter(h.buffer(), h.buffer().getFirstLine(), 6, '('));
            h.keys("<Enter>");
            assertEquals(2, h.text().lines().count());
            assertTrue(h.text().startsWith("(str \\(\n"));
            h.editor().executeCommand("undo");
            h.assertText("(str \\()\n");
            h.text("").keys("(");
            h.assertText("(\n");
        }
        finally { h.close(); }
    }

    @Test
    void endOfInputIsInsideAnUnclosedFormForBackwardMotion() {
        String source = "(defn f [x]\n  (foo x)";
        ClojureForms forms = ClojureReader.parse(source).logicalForms();
        assertEquals(source.indexOf("(foo"), forms.move(source.length(), Operation.BACKWARD_SEXP));
        assertEquals(-1, forms.move(source.length(), Operation.BACKWARD_UP_LIST));
    }

    @Test
    void delimiterRolesDistinguishStringsRegexesReaderOpenersAndCharacterLiterals() {
        EditorHarness h = clojure("\"\" #\"\" #{} \\\"");
        try {
            var mode = h.buffer().getMode();
            var line = h.buffer().getFirstLine();
            for (int offset : new int[] {0, 1, 4, 5})
                assertTrue(mode.isPairDelimiter(h.buffer(), line, offset, '"'));
            assertTrue(mode.isPairDelimiter(h.buffer(), line, 8, '{'));
            assertTrue(mode.isPairDelimiter(h.buffer(), line, 9, '}'));
            assertFalse(mode.isPairDelimiter(h.buffer(), line, 12, '"'));
        }
        finally { h.close(); }
    }
}
