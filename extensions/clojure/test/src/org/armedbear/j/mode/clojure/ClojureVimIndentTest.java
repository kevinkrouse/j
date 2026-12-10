/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Property;
import org.armedbear.j.extension.clojure.ClojureReplBuffer;
import org.armedbear.j.vim.VimIndentExamples;
import org.junit.jupiter.api.Test;

/** ==, =- and Visual = over forms, and the indent preferences, in Clojure. */
public class ClojureVimIndentTest extends VimIndentExamples {
    @Override
    protected EditorHarness open(String text) {
        return EditorHarness.create().mode(ClojureMode.create(90910)).vim().value(text);
    }

    @Test
    public void theSpecsWhitespaceExamples() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(defn f   []\n  (   foo a)\n  [  b  c  ]\n  {  :k  1  }\n  (a c   ))").keys("=-");
        is("(defn f   []\n  (foo a)\n  [b  c]\n  {:k  1}\n  (a c))");
    }

    @Test
    public void aCloserOnItsOwnLineMovesUp() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(defn f []\n  (a c\n    ))").keys("=-");
        is("(defn f []\n  (a c))");
    }

    @Test
    public void aCharacterLiteralKeepsItsSpace() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        vim("(str \\(   \\  )").keys("=-");
        is("(str \\(   \\ )");
    }

    @Test
    public void thePreferencesLeaveARegexLiteralAlone() {
        prefer(Property.INDENT_REMOVES_EXTRA_WHITESPACE);
        prefer(Property.INDENT_ALIGNS_COMMENTS);
        vim("(f\na ; one\n#\"  ( ; )  \"\nb) ; two").keys("=-");
        // The regex text stays as it is and its ';' is no comment: the
        // literal is an ordinary code line, the widest, so it sets the
        // column the two comments align to.
        is("(f\n"
                + " a             ; one\n"
                + " #\"  ( ; )  \"\n"
                + " b)            ; two");
    }

    @Test
    public void doubledEqualsWithTheFormatterOwnRules() {
        vim("(defn f []\n  (let [x 1]\n        x))").cursor(2, 8).keys("==");
        is("(defn f []\n  (let [x 1]\n    x))");
        at(2, 4);
        vim("(defn f []\n(let [x 1]\nx))").cursor(2, 0).keys("2==");
        is("(defn f []\n  (let [x 1]\n    x))");
    }

    // Every REPL form starts on the prompt line: == checks edit permission
    // from the input origin, and the mode's indentation scope keeps the
    // prompt's own text, so only the input's continuation lines move.
    @Test
    public void doubledEqualsOnThePromptLineReindentsTheInput() {
        h = EditorHarness.create().vim();
        ClojureReplBuffer repl = new ClojureReplBuffer("vim-indent");
        repl.setMode(ClojureReplMode.create(90911));
        repl.setProperty(Property.EDIT_MODE, "vim");
        h.showBuffer(repl);
        repl.showPrompt("user");
        h.editor().setDot(repl.promptLine(), repl.promptOrigin());
        h.editor().insertString("(a\nb)");
        assertEquals("", h.status());
        h.editor().setDot(repl.promptLine(), repl.promptOrigin());
        h.keys("==");
        // The source view's columns include the prompt: b lands one past the
        // opener's column, as replTab puts it.
        assertEquals("user=> (a", repl.promptLine().getText());
        assertEquals("        b)", repl.promptLine().next().getText());
        assertEquals("", h.status());
    }

    // A shift moves the whole line, prompt and all, so it is refused from
    // column 0 before anything moves; the refusal is no change for '.'.
    @Test
    public void aShiftOnThePromptLineIsRefusedAndKeepsTheLastChange() {
        h = EditorHarness.create().vim();
        ClojureReplBuffer repl = new ClojureReplBuffer("vim-shift");
        repl.setMode(ClojureReplMode.create(90912));
        repl.setProperty(Property.EDIT_MODE, "vim");
        h.showBuffer(repl);
        repl.showPrompt("user");
        h.editor().setDot(repl.promptLine(), repl.promptOrigin());
        h.editor().insertString("abc\ndef");
        h.editor().setDot(repl.promptLine(), repl.promptOrigin());
        h.keys("x>l");
        assertEquals("user=> bc", repl.promptLine().getText());
        assertEquals(repl.promptOrigin(), h.editor().getDotOffset());
        h.keys("j0.");
        assertEquals("ef", repl.promptLine().next().getText());
    }
}
