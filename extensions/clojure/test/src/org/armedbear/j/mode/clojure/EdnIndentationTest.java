/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.armedbear.j.ClipboardCommands;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.IndentCommands;
import org.armedbear.j.MotionCommands;
import org.armedbear.j.Preferences;
import org.armedbear.j.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

public class EdnIndentationTest {
    private static EditorHarness edn(String text) {
        EditorHarness h = EditorHarness.create(text).mode(EdnMode.create(90080));
        h.buffer().setProperty(Property.USE_TABS, false);
        h.buffer().setProperty(Property.RESTRICT_CARET, true);
        return h;
    }

    private static EditorHarness clojure(String text) {
        EditorHarness h = EditorHarness.create(text).mode(ClojureMode.create(90081));
        h.buffer().setProperty(Property.USE_TABS, false);
        return h;
    }

    private static void indentAll(EditorHarness h) {
        MotionCommands.selectAll(h.editor());
        IndentCommands.indentRegion(h.editor());
    }

    static Stream<Arguments> dataLayouts() {
        return Stream.of(
                Arguments.of("(when test\nbody)\n", "(when test\n body)\n"),
                Arguments.of("(defn f [x]\nbody)\n", "(defn f [x]\n body)\n"),
                Arguments.of("(with-open [r x]\nbody)\n", "(with-open [r x]\n body)\n"),
                Arguments.of("(-> value\nstep)\n", "(-> value\n step)\n"),
                Arguments.of("(let [x 1\ny 2]\n(f x y))\n", "(let [x 1\n      y 2]\n (f x y))\n"),
                Arguments.of("{:a 1\n:b [2\n3]}\n", "{:a 1\n :b [2\n     3]}\n"),
                Arguments.of("#{:a\n:b}\n", "#{:a\n  :b}\n"),
                Arguments.of("#js {:f (fn [x]\nbody)}\n", "#js {:f (fn [x]\n         body)}\n"),
                Arguments.of("#my/tag (when x\ny)\n", "#my/tag (when x\n         y)\n"),
                Arguments.of("[#_ (when x)\ny]\n", "[#_ (when x)\n y]\n"),
                Arguments.of("(when x\n)\n", "(when x\n )\n"),
                Arguments.of("(when x\n\n  )\n", "(when x\n\n)\n"),
                // Incomplete input keeps data rules rather than throwing or switching to code.
                Arguments.of("{:a [1\n2\n", "{:a [1\n     2\n"),
                Arguments.of("#unknown/tag (when\nx\n", "#unknown/tag (when\n              x\n"));
    }

    @ParameterizedTest
    @MethodSource("dataLayouts")
    public void regionIndentationAlignsEveryCollectionAsData(String source, String expected) {
        EditorHarness h = edn(source);
        try {
            indentAll(h);
            h.assertText(expected);
            assertFalse(((ClojureFormatter) h.buffer().getFormatter()).lastIndentationCost().aborted());
        }
        finally {
            h.close();
        }
    }

    @ParameterizedTest
    @MethodSource("dataLayouts")
    public void lineTabMatchesRegionIndentation(String source, String expected) {
        EditorHarness h = edn(source);
        try {
            String[] rows = source.split("\n", -1);
            // Tab on an empty row inserts its indentation, which region indentation leaves blank.
            for (int row = 0; row < rows.length - 1; ++row)
                if (!rows[row].isBlank())
                    h.cursor(row, 0).keys("<Tab>");
            h.assertText(expected);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void enterInCodeLookingDataOpensAtTheDataColumnAndUndoRestores() {
        String header = "(defn f []";
        EditorHarness h = edn(header + ")\n");
        try {
            h.cursor(0, header.length()).keys("<Enter>");
            h.assertText(header + "\n )\n");
            assertEquals(1, h.lineNumber());
            assertEquals(1, h.offset());
            assertEquals(h.buffer().getText(),
                    ((ClojureFormatter) h.buffer().getFormatter()).index().index().source().text());
            h.keys("<C-z>");
            h.assertText(header + ")\n");
        }
        finally {
            h.close();
        }
    }

    @Test
    public void enterInsideAStringDoesNotRewriteItsRemainingContent() {
        String begin = "[:value \"left";
        EditorHarness h = edn(begin + "  right\"]\n");
        try {
            h.cursor(0, begin.length()).keys("<Enter>");
            h.assertText(begin + "\n  right\"]\n");
            assertEquals(0, h.offset());
            h.keys("<C-z>");
            h.assertText(begin + "  right\"]\n");
        }
        finally {
            h.close();
        }
    }

    @Test
    public void linePasteIndentsCodeLookingDataAsDataInOneUndo() {
        EditorHarness h = edn("[\n]\n");
        try {
            h.cursor(1, 0);
            ClipboardCommands.paste(h.editor(), "(when x\n{:a 1\n:b 2})\n", false);
            h.assertText("[\n (when x\n  {:a 1\n   :b 2})\n]\n");
            h.keys("<C-z>");
            h.assertText("[\n]\n");
        }
        finally {
            h.close();
        }
    }

    @Test
    public void tabRegionAndPastePreserveEveryByteOfMultilineLiterals() {
        String source = "[\n{:text \"first\n \t  \nlast\" :c \\(}\n:after]\n";
        EditorHarness h = edn(source);
        try {
            h.buffer().setProperty(Property.INDENT_LINE_FIX_WHITESPACE, true);
            h.cursor(2, 0).keys("<Tab>");
            h.cursor(3, 0).keys("<Tab>");
            h.assertText(source);
            indentAll(h);
            String expected = "[\n {:text \"first\n \t  \nlast\" :c \\(}\n :after]\n";
            h.assertText(expected);
            h.editor().setMark(null);
            h.cursor(4, 0);
            ClipboardCommands.paste(h.editor(), "\"pasted\n   keeps\"\n", false);
            h.assertText("[\n {:text \"first\n \t  \nlast\" :c \\(}\n \"pasted\n   keeps\"\n :after]\n");
        }
        finally {
            h.close();
        }
    }

    @Test
    public void clojureIndentPreferencesDoNotAlterEdnLayout(@TempDir Path directory) throws Exception {
        Path spec = directory.resolve("indents.edn");
        Files.writeString(spec, "{:extra-indents {widget [[:inner 0]]}}");
        ClojureMode.create(90082);
        Preferences preferences = Editor.preferences();
        String previous = preferences.getStringProperty(ClojureIndentPreferences.KEY);
        try {
            preferences.setProperty(ClojureIndentPreferences.KEY, spec.toString());
            preferences.firePreferencesChanged();
            EditorHarness code = clojure("(widget a\nbody)\n");
            try {
                indentAll(code);
                code.assertText("(widget a\n  body)\n");
            }
            finally {
                code.close();
            }
            EditorHarness data = edn("(widget a\nbody)\n");
            try {
                indentAll(data);
                data.assertText("(widget a\n body)\n");
            }
            finally {
                data.close();
            }
        }
        finally {
            if (previous == null)
                preferences.removeProperty(ClojureIndentPreferences.KEY);
            else
                preferences.setProperty(ClojureIndentPreferences.KEY, previous);
            preferences.firePreferencesChanged();
        }
    }

    @Test
    public void fiveThousandChangedDataLinesUseOnePreparedLayout() {
        String original = "[\n" + "(when x {:k #tag (defn y [])})\n".repeat(5000) + "]\n";
        EditorHarness h = edn(original);
        try {
            ClojureFormatter formatter = (ClojureFormatter) h.buffer().getFormatter();
            indentAll(h);
            h.assertText("[\n" + " (when x {:k #tag (defn y [])})\n".repeat(5000) + "]\n");
            ClojureIndentation.Cost cost = formatter.lastIndentationCost();
            assertFalse(cost.aborted());
            assertEquals(5000, cost.changedLines());
            ClojureIndexProvider provider = formatter.existingIndexProvider();
            assertTrue(provider.charactersRead() <= 2L * original.length(), "repeated reader construction");
            ClojureIndex current = formatter.index().index();
            assertTrue(cost.tokenVisits() <= 4L * current.tokens().size(), "repeated token traversal");
            assertTrue(cost.characterVisits() <= 12L * original.length(), "repeated source traversal");
            assertEquals(h.buffer().getText(), current.source().text());
        }
        finally {
            h.close();
        }
    }
}
