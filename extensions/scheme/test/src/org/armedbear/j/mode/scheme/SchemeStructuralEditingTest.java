/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.scheme;

import static org.armedbear.j.StructuralEditing.Operation.*;
import static org.armedbear.j.LexicalContext.*;
import static org.junit.jupiter.api.Assertions.*;

import org.armedbear.j.CaretCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.Position;
import org.armedbear.j.mode.text.PlainTextMode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class SchemeStructuralEditingTest {
    @BeforeAll
    static void registerModes() { Editor.getModeList().register(new SchemeModes()); }

    @ParameterizedTest
    @ValueSource(strings = {"(a . b)", "[a (b)]", "#(a b)", "'(a b)", "`(a ,b ,@c)",
        "\"a \\\" b\"", "#\\(", "#\\space", "#\\x1f600", "#t", "#true", "#FALSE", "(if ok #true #false)",
        "a@b", "1@2", "#xFF", "#e#xFF", "#e1.2e-3", "#b10/11"})
    void completeReaderFormsMoveAsOneUnit(String source) {
        SchemeForms forms = new SchemeForms(source);
        assertEquals(source.length(), forms.move(0, FORWARD_SEXP));
        assertEquals(0, forms.move(source.length(), BACKWARD_SEXP));
    }

    @ParameterizedTest
    @ValueSource(strings = {"(a", "'", "#;", "(a . b c)", "#(a . b)", "(a ]", "|escaped symbol|",
        "#u8(1 2)", "#\\newlinr", "\"unfinished", "(a #;)", "abc\\", "#efoo", "#x", "#e#e1", "(a '. b)"})
    void malformedOrUnsupportedReaderFormsAreNotCompleteMotionTargets(String source) {
        SchemeForms forms = new SchemeForms(source);
        assertEquals(-1, forms.move(0, FORWARD_SEXP));
        assertEquals(-1, forms.move(source.length(), BACKWARD_SEXP));
    }

    @Test
    void discardConsumesDatumsWithoutSatisfyingAnOuterDiscardOrQuoteOperand() {
        String nested = "#;#;'(one)\n(two) alive";
        SchemeForms forms = new SchemeForms(nested);
        assertEquals(nested.length(), forms.move(0, FORWARD_SEXP));
        assertEquals(nested.indexOf("alive"), forms.move(nested.length(), BACKWARD_SEXP));
        assertEquals(2, forms.discarded.size());
        String quoted = "'#; (ignored)\n#(a #; 'x b) tail";
        forms = new SchemeForms(quoted);
        assertEquals(quoted.indexOf(" tail"), forms.move(0, FORWARD_SEXP));
        assertEquals(quoted.indexOf("a #;"), forms.move(0, DOWN_LIST));
        assertEquals(quoted.indexOf("b)") + 1, forms.move(quoted.indexOf("a #;") + 1, FORWARD_SEXP));
        assertEquals(0, forms.move(quoted.indexOf("b)"), CONTAINING_FORM));
    }

    @Test
    void deepCollectionsDoNotRequireTheJavaCallStack() {
        String source = "(".repeat(20000) + "x" + ")".repeat(20000);
        SchemeForms forms = new SchemeForms(source);
        assertEquals(source.length(), forms.move(0, FORWARD_SEXP));
        assertEquals(1, forms.move(0, DOWN_LIST));
    }

    @Test
    void editorKeysUseSchemeBoundariesAndMarkKeepsTheOriginalCaret() {
        EditorHarness h = EditorHarness.create("'[a #; (ignored) b] tail").mode(SchemeMode.getMode());
        try {
            h.keys("<C-A-f>");
            h.assertCursorAt(0, 19);
            h.keys("<C-A-b><C-A-d>");
            h.assertCursorAt(0, 2);
            h.keys("<C-A-u>");
            h.assertCursorAt(0, 0);
            h.editor().executeCommand("markSexp");
            assertEquals(0, h.editor().getMarkOffset());
            h.assertCursorAt(0, 19);
            h.assertText("'[a #; (ignored) b] tail\n");
        }
        finally { h.close(); }
    }

    @Test
    void nestedCommentDepthAgreesAcrossHighlightingPointBulkAndMatching() {
        EditorHarness h = EditorHarness.create("(#| outer\n#| inner\n|# (hidden)\n|# visible)")
            .mode(SchemeMode.getMode());
        try {
            h.buffer().refreshParse();
            for (Line line = h.buffer().getFirstLine(); line != null; line = line.next()) {
                LexicalContext[] bulk = h.buffer().getMode().lexicalContexts(h.buffer(), line, line.length()).orElseThrow();
                for (int offset = 0; offset <= line.length(); ++offset)
                    assertEquals(bulk[offset], h.buffer().getMode().lexicalContext(h.buffer(), new Position(line, offset)));
            }
            Line hidden = h.buffer().getLine(2);
            assertEquals(COMMENT, h.buffer().getMode().lexicalContext(h.buffer(), new Position(hidden, 5)));
            LineSegmentList segments = h.buffer().getFormatter().formatLine(hidden);
            for (int i = 0; i < segments.size(); ++i)
                assertEquals(SchemeFormatter.SCHEME_FORMAT_COMMENT, segments.getSegment(i).getFormat());
            CaretCommands.findMatchingPair(h.editor());
            h.assertCursorAt(3, 11);
            h.cursor(2, 5).keys("(");
            assertEquals("|# (h(idden)", hidden.getText());
            assertEquals(COMMENT, h.buffer().getMode().lexicalContext(h.buffer(), new Position(hidden, 6)));
        }
        finally { h.close(); }
    }

    @Test
    void characterDelimitersAreNotStructuralAndRevisionsDoNotReuseStaleForms() {
        EditorHarness h = EditorHarness.create("(#\\() tail").mode(SchemeMode.getMode());
        try {
            Line line = h.buffer().getFirstLine();
            assertFalse(h.buffer().getMode().isPairDelimiter(h.buffer(), line, 3, '('));
            assertTrue(h.buffer().getMode().isPairDelimiter(h.buffer(), line, 0, '('));
            h.editor().executeCommand("forwardSexp");
            h.assertCursorAt(0, 5);
            SchemeFormatter old = (SchemeFormatter) h.buffer().getFormatter();
            h.text("(longer new)");
            h.editor().executeCommand("forwardSexp");
            h.assertCursorAt(0, 12);
            h.mode(PlainTextMode.getMode());
            assertNull(old.structuralForms());
        }
        finally { h.close(); }
    }

    @Test
    void bracesKeepOrdinaryPairDeletionAndEnterWhileLiteralOpenersDoNotExpand() {
        EditorHarness h = EditorHarness.create("{}").mode(SchemeMode.getMode()).cursor(0, 1);
        try {
            h.keys("<BS>");
            h.assertText("\n");
            h.text("{}").cursor(0, 1).keys("<Enter>");
            h.assertText("{\n\n}\n");
            h.editor().executeCommand("undo");
            h.assertText("{}\n");
            h.text("(#\\()").cursor(0, 4).keys("<Enter>");
            h.assertText("(#\\(\n)\n");
            h.editor().executeCommand("undo");
            h.assertText("(#\\()\n");
            h.keys("<BS>");
            h.assertText("(#\\)\n");
            h.editor().executeCommand("undo");
            h.assertText("(#\\()\n");
        }
        finally { h.close(); }
    }

    @Test
    void aCaretBeforeAnUnsupportedDatumCanStillMoveOverPrecedingForms() {
        assertEquals(0, new SchemeForms("(a b) @").move(6, BACKWARD_SEXP));
        assertEquals(0, new SchemeForms("(define x 1)\n(define y").move(13, BACKWARD_SEXP));
    }
}
