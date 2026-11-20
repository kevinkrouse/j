/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import org.armedbear.j.EditCommands;
import org.armedbear.j.EditorHarness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class EdnEditingTest {
    @Test
    void motionsAndSelectionTreatTaggedNestedDataAsOneValueAndSkipDiscards() {
        String source = "#_ignored #demo/value [a, {:key (when data)}] tail";
        int begin = source.indexOf("#demo"), end = source.indexOf(" tail");
        EditorHarness h = EditorHarness.create(source).mode(EdnMode.create(90062));
        try {
            h.editor().executeCommand("markSexp");
            assertEquals(end, h.editor().getDotOffset());
            assertEquals(0, h.editor().getMarkOffset());
            h.editor().executeCommand("escape");
            h.keys("<C-A-b>");
            assertEquals(begin, h.editor().getDotOffset());
            h.keys("<C-A-d>");
            assertEquals(source.indexOf("a,"), h.editor().getDotOffset());
            h.keys("<C-A-f><C-A-f>");
            assertEquals(source.indexOf("}]" ) + 1, h.editor().getDotOffset());
            h.keys("<C-A-u>");
            assertEquals(begin, h.editor().getDotOffset());
        }
        finally { h.close(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\\(", "\\)", "\\u00e", "\\newlinr"})
    void characterBackslashDeletionAndPartialSelectionsRetainEnclosingDataAndUndo(String literal) {
        String source = "[:key " + literal + "]";
        int start = source.indexOf('\\');
        for (boolean backward : new boolean[] {false, true}) {
            EditorHarness h = EditorHarness.create(source).mode(EdnMode.create(90063)).cursor(0, start + (backward ? 1 : 0));
            try {
                if (backward) EditCommands.backspace(h.editor()); else EditCommands.delete(h.editor());
                h.assertText("[:key ]\n");
                h.editor().executeCommand("undo");
                h.assertText(source + "\n");
                h.cursor(0, start + 1);
                h.editor().setMark(0, start);
                EditCommands.delete(h.editor());
                h.assertText("[:key ]\n");
                h.editor().executeCommand("undo");
                h.assertText(source + "\n");
            }
            finally { h.close(); }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\\(", "\\u00e"})
    void deletionInAnUnclosedCollectionRetainsTheParentAndIsUndoable(String literal) {
        String source = "[a " + literal;
        String remaining = literal.length() == 2 ? "" : literal.substring(0, literal.length() - 1);
        for (boolean backward : new boolean[] {false, true}) {
            int caret = source.length() - (backward ? 0 : 1);
            EditorHarness h = EditorHarness.create(source).mode(EdnMode.create(90067)).cursor(0, caret);
            try {
                if (backward) EditCommands.backspace(h.editor()); else EditCommands.delete(h.editor());
                h.assertText("[a " + remaining + "\n");
                h.editor().executeCommand("undo");
                h.assertText(source + "\n");
                h.assertCursorAt(0, caret);
            }
            finally { h.close(); }
        }
    }

    @Test
    void wrappingDataPreservesSelectionDirectionAndOneUndoButRefusesAnOddMap() {
        String source = "[a #demo/value (when ready)]";
        int begin = source.indexOf("#demo"), end = source.length() - 1;
        EditorHarness h = EditorHarness.create(source).mode(EdnMode.create(90064)).cursor(0, begin);
        try {
            h.editor().setMark(0, end);
            h.editor().executeCommand("insertParentheses");
            h.assertText("[a (#demo/value (when ready))]\n");
            assertEquals(begin + 1, h.editor().getDotOffset());
            assertEquals(end + 1, h.editor().getMarkOffset());
            h.editor().executeCommand("undo");
            h.assertText(source + "\n");
            assertEquals(begin, h.editor().getDotOffset());
            assertEquals(end, h.editor().getMarkOffset());
        }
        finally { h.close(); }
        h = EditorHarness.create("{:a 1 :b 2}").mode(EdnMode.create(90065)).cursor(0, 9);
        try {
            h.editor().setMark(0, 4);
            h.editor().executeCommand("insertParentheses");
            h.assertText("{:a 1 :b 2}\n");
            h.assertCursorAt(0, 9);
            assertEquals(4, h.editor().getMarkOffset());
        }
        finally { h.close(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"[a", "#demo/value", "[:key \\u00e]", "{:a}", "[a )]"})
    void malformedOrIncompleteDataDoesNotBecomeACompleteMotionTarget(String source) {
        EditorHarness h = EditorHarness.create(source).mode(EdnMode.create(90066));
        try {
            h.editor().executeCommand("forwardSexp");
            h.assertCursorAt(0, 0);
            h.assertText(source + "\n");
        }
        finally { h.close(); }
    }
}
