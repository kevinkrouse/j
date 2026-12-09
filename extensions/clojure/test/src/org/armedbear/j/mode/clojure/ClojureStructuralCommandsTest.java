package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.KeyEvent;
import java.lang.reflect.Field;
import java.util.List;
import java.util.stream.Stream;
import org.armedbear.j.CommandTable;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Macro;
import org.armedbear.j.Property;
import org.armedbear.j.Region;
import org.armedbear.j.extension.ScriptFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

final class ClojureStructuralCommandsTest {
    private record Fixture(String text, int line, int column) {
        static Fixture parse(String marked) {
            int caret = marked.indexOf('|');
            int line = (int) marked.substring(0, caret).chars().filter(c -> c == '\n').count();
            return new Fixture(marked.substring(0, caret) + marked.substring(caret + 1), line,
                    caret - marked.lastIndexOf('\n', caret) - 1);
        }

        EditorHarness open(boolean edn) {
            EditorHarness h = EditorHarness.create(text).mode(edn ? EdnMode.create(90701) : ClojureMode.create(90702));
            h.cursor(line, column).editor().moveCaretToDotCol();
            return h;
        }
    }

    /** Clears the global keyboard macro for a test, restoring it afterward. */
    private record MacroState(Field field, Object saved, boolean recording) implements AutoCloseable {
        static MacroState clear() throws ReflectiveOperationException {
            Field field = Macro.class.getDeclaredField("macro");
            field.setAccessible(true);
            MacroState state = new MacroState(field, field.get(null), Editor.isRecordingMacro());
            state.reset();
            Editor.setRecordingMacro(false);
            return state;
        }

        void reset() throws IllegalAccessException {
            field.set(null, null);
        }

        @Override
        public void close() throws IllegalAccessException {
            field.set(null, saved);
            Editor.setRecordingMacro(recording);
        }
    }

    private static List<String> tokens(ClojureIndex index) {
        return index.tokens().stream().filter(t -> t.role() != ClojureTokenRole.WHITESPACE)
                .map(ClojureToken::text).toList();
    }

    static Stream<Arguments> operations() {
        return Stream.of(
                Arguments.of("slurpForward", "([_a |_b] _c _d)", "([_a _b _c] _d)"),
                Arguments.of("slurpBackward", "(_a [_b| _c] _d)", "([_a _b _c] _d)"),
                Arguments.of("barfForward", "([_a| _b _c] _d)", "([_a _b] _c _d)"),
                Arguments.of("barfBackward", "(_a [_b _c| _d])", "(_a _b [_c _d])"),
                Arguments.of("raiseSexp", "([|_a _b] _c)", "(_a _c)"),
                Arguments.of("spliceSexp", "(_a [_b |_c] _d)", "(_a _b _c _d)"),
                Arguments.of("spliceKillingForward", "(_a [_b |_c _d] _e)", "(_a _b _e)"),
                Arguments.of("spliceKillingBackward", "(_a [_b |_c _d] _e)", "(_a _c _d _e)"),
                Arguments.of("splitSexp", "(_a [_b |_c] _d)", "(_a [_b] [_c] _d)"),
                Arguments.of("joinSexp", "(_a [_b] |[_c] _d)", "(_a [_b _c] _d)"),
                Arguments.of("wrapParens", "(|_a _b)", "((_a) _b)"),
                Arguments.of("wrapBrackets", "(|_a _b)", "([_a] _b)"),
                Arguments.of("wrapBraces", "(_a _b| _c)", "({_a _b} _c)"),
                Arguments.of("wrapQuotes", "(|_a _b)", "(\"_a\" _b)"));
    }

    private static String replaceValues(String template, List<String> values) {
        for (int i = 0; i < values.size(); i++)
            template = template.replace("_" + (char) ('a' + i), values.get(i));
        return template;
    }

    @ParameterizedTest
    @MethodSource("operations")
    void namedEditsPreserveReaderBoundariesAndUndoRedo(String command, String before, String after) {
        for (List<String> values : List.of(List.of("a", "b", "c", "d", "e"),
                List.of(":alpha", "'bravo", "[charlie]", "\"delta\"", "#tag echo"))) {
            Fixture fixture = Fixture.parse(replaceValues(before, values));
            var expected = tokens(ClojureReader.parse(replaceValues(after, values)));
            for (boolean edn : new boolean[] {false, true}) {
                EditorHarness h = fixture.open(edn);
                try {
                    h.buffer().setProperty(Property.ELECTRIC_PAIRS, edn);
                    if (command.equals("wrapBraces"))
                        h.editor().setMark(0, 1);
                    h.editor().executeCommand(command);
                    String changed = h.text();
                    ClojureIndex read = ClojureReader.parse(changed);
                    assertEquals(expected, tokens(read), changed + " / " + h.status());
                    assertTrue(read.logicalForms().validSpan(0, read.length()), changed);
                    h.editor().executeCommand("undo");
                    h.assertText(fixture.text + "\n");
                    h.assertCursorAt(fixture.line, fixture.column);
                    h.editor().executeCommand("redo");
                    h.assertText(changed);
                } finally {
                    h.close();
                }
            }
        }
    }

    @Test
    void wrapQuotesPreservesTheSourceIncludingPhysicalNewlinesAndEscapes() {
        String source = "(println \"a\\\\b\"\n\t:ok)";
        EditorHarness h = Fixture.parse(source + "|").open(false);
        try {
            h.editor().setMark(0, 0);
            h.editor().executeCommand("wrapQuotes");
            h.assertText("\"(println \\\"a\\\\\\\\b\\\"\n\t:ok)\"\n");
            h.editor().executeCommand("undo");
            h.assertText(source + "\n");
        } finally {
            h.close();
        }
    }

    static Stream<Arguments> refusals() {
        return Stream.of(
                Arguments.of("slurpForward", "({:a |1} 2)"),
                Arguments.of("spliceSexp", "(#tag [|a b])"),
                Arguments.of("slurpForward", "([a |b] c"),
                Arguments.of("spliceKillingForward", "([a at|om c])"),
                Arguments.of("splitSexp", "\"a\\|n\""),
                Arguments.of("joinSexp", "[a] |(b)"),
                Arguments.of("joinSexp", "[a] ; keep\n|[b]"),
                Arguments.of("joinSexp", "[{:k 1} |{:k 2}]"),
                Arguments.of("joinSexp", "[#{x} |#{x}]"),
                Arguments.of("joinSexp", "[#{[x]} |#{[x]}]"),
                Arguments.of("raiseSexp", "(a ; no|te\n b)"),
                Arguments.of("wrapBraces", "(|x)"),
                // An enclosing set gains a duplicate even though the edit is inside a member.
                Arguments.of("wrapParens", "#{[|a b] [(a) b]}"),
                Arguments.of("spliceSexp", "#{[1] [[|0x1]]}"));
    }

    @ParameterizedTest
    @MethodSource("refusals")
    void refusedTransformLeavesTextAndCaretAlone(String command, String before) {
        assertNotNull(CommandTable.getCommand(command), command + " must be registered");
        Fixture fixture = Fixture.parse(before);
        for (boolean edn : new boolean[] {false, true}) {
            EditorHarness h = fixture.open(edn);
            try {
                h.editor().executeCommand(command);
                assertFalse(h.status().isEmpty(), "refusal must be reported");
                h.assertText(fixture.text + "\n");
                h.assertCursorAt(fixture.line, fixture.column);
            } finally {
                h.close();
            }
        }
    }

    @Test
    void anOldDuplicateElsewhereInAnEnclosingMapDoesNotBlockAnUnrelatedEdit() {
        EditorHarness h = Fixture.parse("{:a 1 :a 2 :b [|x]}").open(false);
        try {
            h.editor().executeCommand("wrapParens");
            h.assertText("{:a 1 :a 2 :b [(x)]}\n");
        } finally {
            h.close();
        }
    }

    @Test
    void wrappingInsideAStringRefusesASetThatGainsADuplicate() {
        // The set already holds the list ("b"); wrapping the string "b" would add an equal entry.
        EditorHarness h = Fixture.parse("#{(\"b\") \"|b\"}").open(false);
        try {
            h.editor().executeCommand("wrapParens");
            h.assertText("#{(\"b\") \"b\"}\n");
            assertFalse(h.status().isEmpty());
        } finally {
            h.close();
        }
    }

    @Test
    void aStableNestedValueCanChangeInsideAMapWithAReaderSplice() {
        EditorHarness h = Fixture.parse("{:x [\"a\" |\"b\"] #?@(:clj [:y 1])}").open(false);
        try {
            h.editor().executeCommand("joinSexp");
            h.assertText("{:x [\"ab\"] #?@(:clj [:y 1])}\n");
        } finally {
            h.close();
        }
    }

    @Test
    void wrappingBesideNaNEntriesIsAllowedBecauseNaNNeverEqualsItself() {
        EditorHarness h = Fixture.parse("#{##NaN ##NaN [|a]}").open(false);
        try {
            h.editor().executeCommand("wrapParens");
            h.assertText("#{##NaN ##NaN [(a)]}\n");
        } finally {
            h.close();
        }
    }

    @Test
    void wrappingInAMapRefusesDuplicateKeysButOrdinaryReplacementCanRemoveADelimiter() {
        EditorHarness h = Fixture.parse(":x 1 :x 2|").open(false);
        try {
            h.editor().setMark(0, 0);
            h.editor().executeCommand("wrapBraces");
            h.assertText(":x 1 :x 2\n");
            h.text("(a)").cursor(0, 1).editor().setMark(0, 0);
            h.editor().insertString("x");
            h.assertText("xa)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void plainTextDoesNotBorrowTheClojureBackend() {
        EditorHarness h = EditorHarness.create("[a] b").cursor(0, 1);
        try {
            h.editor().executeCommand("slurpForward");
            h.assertText("[a] b\n");
            assertTrue(h.status().contains("not supported"), h.status());
            h.editor().executeCommand("structuralBackspace");
            h.assertText("[a] b\n");
            h.keys("<BS>");
            h.assertText("a] b\n");
        } finally {
            h.close();
        }
    }

    static Stream<Arguments> incrementalDeletes() {
        return Stream.of(
                Arguments.of("(|)", ""), Arguments.of("[|]", ""), Arguments.of("{|}", ""),
                Arguments.of("\"|\"", ""), Arguments.of("(f #{|})", "(f )"),
                Arguments.of("(f #inst\"|\")", "(f )"), Arguments.of("(f '[|])", "(f )"),
                Arguments.of("{:a 1 :b [|]}", "{:a 1 :b }"),
                Arguments.of("(defn f [x] (|)", "(defn f [x] )"),
                Arguments.of("(defn f [x] (|(g x))", "(defn f [x] (g x))"),
                Arguments.of("\"|unfinished", "unfinished"), Arguments.of("]| tail", " tail"),
                Arguments.of("'{:a [|]}", "'{:a }"));
    }

    @ParameterizedTest
    @MethodSource("incrementalDeletes")
    void backspaceUsesReaderScopeEvenWhenPairDeletesAreDisabled(String before, String after) {
        Fixture fixture = Fixture.parse(before);
        for (boolean pairs : new boolean[] {false, true}) {
            EditorHarness h = fixture.open(false);
            try {
                h.buffer().setProperty(Property.ELECTRIC_PAIRS, pairs);
                h.buffer().setProperty(Property.ELECTRIC_PAIRS_DELETE_PAIRS, false);
                h.keys("<BS>");
                h.assertText(after + "\n");
                h.editor().executeCommand("undo");
                h.assertText(fixture.text + "\n");
                h.assertCursorAt(fixture.line, fixture.column);
            } finally {
                h.close();
            }
        }
    }

    @Test
    void forwardDeleteAndBothNamesUseTheSameGuardAndEmptyFormRule() {
        EditorHarness h = Fixture.parse("[a|] #{[]}").open(false);
        try {
            h.keys("<Del>");
            h.assertText("[a] #{[]}\n");
            h.editor().executeCommand("structuralDelete");
            h.assertText("[a] #{[]}\n");
            h.cursor(0, 1).editor().moveCaretToDotCol();
            h.editor().executeCommand("structuralBackspace");
            h.assertText("[a] #{[]}\n");
            h.cursor(0, 7).editor().moveCaretToDotCol();
            h.editor().executeCommand("structuralDelete");
            h.assertText("[a] #{}\n");
        } finally {
            h.close();
        }
    }

    @Test
    void strictSelectionCanRemoveAWholeFormButNotOneEndOfIt() {
        EditorHarness h = Fixture.parse("[a| b] c").open(false);
        try {
            h.editor().setMark(0, 0);
            h.keys("<BS>");
            h.assertText("[a b] c\n");
            assertEquals(0, h.editor().getMarkOffset());
            h.cursor(0, 5).editor().setMark(0, 0);
            h.keys("<Del>");
            h.assertText(" c\n");
            h.editor().executeCommand("undo");
            h.assertText("[a b] c\n");
        } finally {
            h.close();
        }
    }

    @Test
    void typingOnlyOneDelimiterCanBeReversedUntilAnotherCommandRuns() {
        EditorHarness h = Fixture.parse("(let [x 1]|").open(false);
        try {
            h.buffer().setProperty(Property.ELECTRIC_PAIRS, false);
            h.keys(")<BS>");
            h.assertText("(let [x 1]\n");
            h.keys(")<Left><Right><BS>");
            h.assertText("(let [x 1])\n");
            h.text("(let [x 1]").cursor(0, 10).editor().moveCaretToDotCol();
            h.keys(")");
            h.editor().executeCommand("eol");
            h.keys("<BS>");
            h.assertText("(let [x 1])\n");
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"(", "\""})
    void generatedPairsAndTypeOverNeverLicenseDeletingOneDelimiter(String opener) {
        EditorHarness h = Fixture.parse("|").open(false);
        try {
            h.keys(opener + "<BS>");
            h.assertText("\n");
            String closer = opener.equals("(") ? ")" : "\"";
            h.keys(opener + "a" + closer + "<BS>");
            h.assertText(opener + "a" + closer + "\n");
        } finally {
            h.close();
        }
    }

    @Test
    void electricSingleOpenerIsProvisionalEvenWhenItCompletesTheForm() {
        EditorHarness h = Fixture.parse("|(g) x)").open(false);
        try {
            h.keys("(");
            h.assertText("((g) x)\n");
            h.keys("<BS>");
            h.assertText("(g) x)\n");
        } finally {
            h.close();
        }
    }

    @Test
    void aCloserTypedPastTheEndOfTheLineIsProvisional() {
        EditorHarness h = Fixture.parse("(a|").open(false);
        try {
            h.buffer().setProperty(Property.ELECTRIC_PAIRS, false);
            h.buffer().setProperty(Property.RESTRICT_CARET, false);
            h.buffer().setProperty(Property.USE_TABS, false);
            h.editor().getDisplay().setAbsoluteCaretCol(4);
            h.keys(")");
            h.assertText("(a  )\n");
            h.keys("<BS>");
            h.assertText("(a  \n");
        } finally {
            h.close();
        }
    }

    @Test
    void vimDotCanTakeBackAJustTypedCloser() {
        EditorHarness h = Fixture.parse("(let [x 1]|\n(let [x 1]").open(false).vim();
        try {
            h.buffer().setProperty(Property.ELECTRIC_PAIRS, false);
            h.keys("A)<BS> <Esc>");
            h.assertText("(let [x 1] \n(let [x 1]\n");
            h.cursor(1, 0).keys(".");
            h.assertText("(let [x 1] \n(let [x 1] \n");
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void vimDotRepeatsTheForceActionNotItsFormerBinding(boolean backward) {
        EditorHarness h = Fixture.parse("|[a]\n[a]").open(false).vim();
        var map = h.buffer().getKeyMapForMode();
        try {
            map.mapKey(KeyEvent.VK_F6, 0, backward ? "forceBackspace" : "forceDelete");
            h.keys((backward ? "A" : "i") + "<F6><Esc>");
            String changed = backward ? "[a" : "a]";
            h.assertText(changed + "\n[a]\n");
            map.mapKey(KeyEvent.VK_F6, 0, backward ? "backspace" : "delete");
            h.cursor(1, 0).keys(".");
            h.assertText(changed + "\n" + changed + "\n");
            h.keys("u");
            h.assertText(changed + "\n[a]\n");
        } finally {
            map.unmapKey(KeyEvent.VK_F6, 0);
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {":forceDelete<CR>", ":forcedelete<CR>"})
    void vimMappedForceDeletionRunsOnceOnReplayAndOncePerInsertCount(String command) {
        EditorHarness h = Fixture.parse("|[abc]\n[abc]\n[abc]").open(false)
                .vim("inoremap <C-Del> " + command);
        try {
            h.keys("i<C-Del><Esc>");
            h.assertText("abc]\n[abc]\n[abc]\n");
            h.cursor(1, 0).keys(".");
            h.assertText("abc]\nabc]\n[abc]\n");
            h.cursor(2, 0).keys("2i<C-Del><Esc>");
            h.assertText("abc]\nabc]\nbc]\n");
        } finally {
            h.close();
        }
    }

    @Test
    void keyboardMacroReplaysForceAndOrdinaryBackspaceAsDistinctActions() throws Exception {
        EditorHarness h = Fixture.parse("[a]|\n[b]").open(false);
        var map = h.buffer().getKeyMapForMode();
        try (MacroState macro = MacroState.clear()) {
            map.mapKey(KeyEvent.VK_F6, 0, "forceBackspace");
            h.editor().executeCommand("startMacro");
            h.keys("<BS><F6>");
            h.editor().executeCommand("endMacro");
            h.assertText("[a\n[b]\n");
            map.mapKey(KeyEvent.VK_F6, 0, "backspace");
            h.cursor(1, 3).editor().moveCaretToDotCol();
            h.editor().executeCommand("playbackMacro");
            h.assertText("[a\n[b\n");

            macro.reset();
            h.text("[a]\n[b]").cursor(0, 0).editor().moveCaretToDotCol();
            h.editor().executeCommand("startMacro");
            h.editor().executeCommand("forceDelete");
            h.editor().executeCommand("endMacro");
            h.assertText("a]\n[b]\n");
            h.cursor(1, 0).editor().moveCaretToDotCol();
            h.editor().executeCommand("playbackMacro");
            h.assertText("a]\nb]\n");

            macro.reset();
            h.text("[abc]\n[abc]").cursor(0, 0).editor().moveCaretToDotCol();
            assertTrue(map.mapKey("F6", new ScriptFunction() {
                public void invoke() { h.editor().executeCommand("forceDelete"); }
                public String describe() { return "forceDelete from a script binding"; }
            }));
            h.editor().executeCommand("startMacro");
            h.keys("<F6>");
            h.editor().executeCommand("endMacro");
            h.assertText("abc]\n[abc]\n");
            h.cursor(1, 0).editor().moveCaretToDotCol();
            h.editor().executeCommand("playbackMacro");
            h.assertText("abc]\nabc]\n");
        } finally {
            map.unmapKey(KeyEvent.VK_F6, 0);
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"forceDelete()", " forceDelete"})
    void keyboardMacroRecordsAForceDeletionOnceWhateverTheBindingSpells(String binding) throws Exception {
        EditorHarness h = Fixture.parse("|[a]\n[b]").open(false);
        var map = h.buffer().getKeyMapForMode();
        try (MacroState macro = MacroState.clear()) {
            map.mapKey(KeyEvent.VK_F6, 0, binding);
            h.editor().executeCommand("startMacro");
            h.keys("<F6>");
            h.editor().executeCommand("endMacro");
            h.assertText("a]\n[b]\n");
            h.cursor(1, 0).editor().moveCaretToDotCol();
            h.editor().executeCommand("playbackMacro");
            h.assertText("a]\nb]\n");
        } finally {
            map.unmapKey(KeyEvent.VK_F6, 0);
            h.close();
        }
    }

    @Test
    void keyboardMacroExpiresATypedCloserAfterEachRecordedAction() throws Exception {
        EditorHarness h = Fixture.parse("(a|\n(a").open(false);
        var map = h.buffer().getKeyMapForMode();
        try (MacroState macro = MacroState.clear()) {
            h.buffer().setProperty(Property.ELECTRIC_PAIRS, false);
            assertTrue(map.mapKey("F6", new ScriptFunction() {
                public void invoke() {}
                public String describe() { return "a binding that edits nothing"; }
            }));
            h.editor().executeCommand("startMacro");
            h.keys(")<F6><BS>");
            h.editor().executeCommand("endMacro");
            h.assertText("(a)\n(a\n");
            h.cursor(1, 2).editor().moveCaretToDotCol();
            h.editor().executeCommand("playbackMacro");
            h.assertText("(a)\n(a)\n");
        } finally {
            map.unmapKey(KeyEvent.VK_F6, 0);
            h.close();
        }
    }

    @Test
    void forceIsLiteralWithStrictnessOnAndTokenSafetyRemainsWithItOff() {
        EditorHarness h = Fixture.parse("(f \\(|)").open(false);
        try {
            h.editor().executeCommand("forceBackspace");
            h.assertText("(f \\)\n");
            h.editor().executeCommand("undo");
            h.assertText("(f \\()\n");
            h.buffer().setProperty(Property.STRICT_STRUCTURAL_EDITING, false);
            h.keys("<BS>");
            h.assertText("(f )\n");
            h.cursor(0, 3).editor().moveCaretToDotCol();
            h.keys("<Del>");
            h.assertText("(f \n");
        } finally {
            h.close();
        }
    }

    @Test
    void vimCountMotionsAndBracketObjectsCoexistAndNormalDeleteCanBeRepaired() {
        EditorHarness h = Fixture.parse("|(a) [b] c").open(false).vim();
        try {
            h.keys("2)").assertCursorAt(0, 7);
            h.keys("(").assertCursorAt(0, 4);
            h.keys("%").assertCursorAt(0, 6);
            h.keys("di[");
            h.assertText("(a) [] c\n");
            h.keys("u");
            h.cursor(0, 0).keys("d)");
            h.assertText(" [b] c\n");
            h.keys("u");
            h.cursor(0, 0).keys("x");
            assertTrue(ClojureReader.parse(h.text()).hasErrors());
            h.cursor(0, 1).editor().executeCommand("forceDelete");
            assertFalse(ClojureReader.parse(h.text()).hasErrors());
            h.cursor(0, 3).editor().executeCommand("slurpForward");
            h.assertText("a [b c]\n");
        } finally {
            h.close();
        }
    }

    @Test
    void vimFormMotionCrossesTheEndOfALineWithoutWideningTheOperatorRange() {
        EditorHarness h = Fixture.parse("|(a)\n(b) :tail").open(false).vim();
        try {
            h.keys("))").assertCursorAt(1, 3);
            h.cursor(0, 0).keys("2)").assertCursorAt(1, 3);
            h.cursor(0, 0).keys("d)");
            h.assertText("\n(b) :tail\n");
        } finally {
            h.close();
        }
    }

    @Test
    void forceDeletionUsesVimsInclusiveSelectionAndRefusesABlock() {
        EditorHarness h = Fixture.parse("a|bc").open(false).vim();
        try {
            h.keys("v");
            h.editor().executeCommand("forceDelete");
            h.assertText("ac\n");
            assertFalse(h.editor().getInputHandler().isVisualSelection());
            h.keys("ugv");
            assertEquals("b", Region.ofSelection(h.editor()).toString());
            h.keys("<Esc>");
            h.text("abc\nxyz").cursor(0, 1).keys("<C-v>j");
            h.editor().executeCommand("forceBackspace");
            h.assertText("abc\nxyz\n");
        } finally {
            h.close();
        }
    }

    @Test
    void disablingStrictnessDoesNotNarrowVimsSelectionOfACharacterToken() {
        EditorHarness h = Fixture.parse("|\\a :tail").open(false).vim();
        try {
            h.buffer().setProperty(Property.STRICT_STRUCTURAL_EDITING, false);
            h.keys("vl");
            h.editor().executeCommand("structuralDelete");
            h.assertText(" :tail\n");
        } finally {
            h.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void vimKeepsOnlyTheInnerTextSelectedAfterWrapping(boolean forward) {
        EditorHarness h = Fixture.parse(forward ? "|ab c" : "a|b c").open(false).vim();
        try {
            h.keys(forward ? "vl" : "vh");
            h.editor().executeCommand("wrapParens");
            h.assertText("(ab) c\n");
            h.keys("d");
            h.assertText("() c\n");
        } finally {
            h.close();
        }
    }

    @Test
    void namedDeletionLeavesVisualModeAndGvReselectsAfterUndo() {
        EditorHarness h = Fixture.parse("|(a) b").open(false).vim();
        try {
            h.keys("v)");
            h.editor().executeCommand("structuralDelete");
            h.assertText(" b\n");
            assertFalse(h.editor().getInputHandler().isVisualSelection());
            h.keys("ugv");
            h.assertText("(a) b\n");
            assertEquals("(a)", Region.ofSelection(h.editor()).toString());
        } finally {
            h.close();
        }
    }
}
