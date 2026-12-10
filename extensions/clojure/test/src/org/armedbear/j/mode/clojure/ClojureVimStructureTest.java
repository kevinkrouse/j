/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.Property;
import org.armedbear.j.extension.clojure.ClojureReplBuffer;
import org.armedbear.j.vim.KeyNotation;
import org.armedbear.j.vim.KeyStrokeTrie;
import org.armedbear.j.vim.MappingMode;
import org.armedbear.j.vim.VimKeyMap;
import org.armedbear.j.vim.VimStructureExamples;
import org.junit.jupiter.api.Test;

/** vim-sexp's element keys in Clojure, with its own literals and reader prefixes. */
public class ClojureVimStructureTest extends VimStructureExamples {
    @Override
    protected EditorHarness open(String text) {
        return EditorHarness.create().mode(ClojureMode.create(90071)).vim().value(text);
    }

    @Override
    protected boolean brackets() {
        return true;
    }

    @Test
    public void regexIsAString() {
        vim("(f #\"a+b\" x)").cursor(0, 6).keys("vis");
        selected("a+b");
        vim("(f #\"a+b\" x)").cursor(0, 6).keys("vas");
        selected("#\"a+b\"");
        vim("(f #\"a+b\" x)").cursor(0, 3).keys("vas");
        selected("#\"a+b\"");
    }

    @Test
    public void readerPrefixesGoWithTheirDatum() {
        vim("(a #_b c)").cursor(0, 3).keys("vie");
        selected("#_b");
        vim("(a #_b c)").cursor(0, 5).keys("vie");
        selected("#_b");
        vim("(a @b c)").cursor(0, 3).keys("vie");
        selected("@b");
        vim("(a #'b c)").cursor(0, 3).keys("vie");
        selected("#'b");
        vim("(a '@b c)").cursor(0, 3).keys("vie");
        selected("'@b");
        // The reader reads metadata with its target as one datum.
        vim("(a ^:m b c)").cursor(0, 3).keys("vie");
        selected("^:m b");
    }

    @Test
    public void aDiscardedDatumIsAnElement() {
        vim("(a #_b c)").cursor(0, 1).keys("W");
        at(0, 3);
        h.keys("W");
        at(0, 7);
        vim("(a #_b c)").cursor(0, 3).keys("dW");
        is("(a c)");
    }

    @Test
    public void collectionsAreForms() {
        vim("(a [b c] d)").cursor(0, 4).keys("vif");
        selected("b c");
        vim("(a {:b c} d)").cursor(0, 5).keys("vif");
        selected(":b c");
        vim("(a #{b c} d)").cursor(0, 6).keys("vaf");
        selected("{b c}");
        vim("(a #{b c} d)").cursor(0, 3).keys("vie");
        selected("#{b c}");
        vim("(a [b c] d)").cursor(0, 3).keys("W");
        at(0, 9);
    }

    @Test
    public void commasAreSpace() {
        vim("[a, b, c]").cursor(0, 4).keys("dae");
        is("[a, c]");
        vim("[a, b, c]").cursor(0, 7).keys("dae");
        is("[a, b]");
    }

    @Test
    public void withoutSexpMappingsTheCoreKeysStayButTextObjectsWork() {
        ClojureMode mode = ClojureMode.create(90073);
        mode.setProperty(Property.VIM_SEXP_MAPPINGS, false);
        h = EditorHarness.create().mode(mode).vim().value("(1 (a b))\n(d (c d) 2)");
        h.cursor(1, 1).keys("WW");
        at(1, 6);
        h.cursor(1, 9).keys("[[");
        at(0, 0);
        h.cursor(1, 5).keys("vif");
        selected("c d");
        h.keys("<Esc>").cursor(1, 1).keys("]e");
        selected("(c d)");
        // The opt-out drops exactly the rows that shadow core keys: the
        // < and > pairs, <I and >I, and =-, which falls back to = plus -.
        // The local-leader rows stay.
        final VimKeyMap local = VimKeyMap.getShared().forMode(mode);
        for (String keys : new String[] {"=-", ">f", "<f", ">e", "<e", ">)", "<(", "<)", ">(", "<I", ">I"})
            assertSame(KeyStrokeTrie.Status.NONE,
                    local.getTrie(MappingMode.NORMAL).match(KeyNotation.tokenize(keys)).status, keys);
        for (String keys : new String[] {"\\@", "\\o", "\\O", "\\w", "\\i"})
            assertSame(KeyStrokeTrie.Status.FULL,
                    local.getTrie(MappingMode.NORMAL).match(KeyNotation.tokenize(keys)).status, keys);
    }

    // The blanks ae takes are counted in source offsets, so the prompt's own
    // space is never part of the element: a lone input deletes alone.
    @Test
    public void aeAtThePromptTakesTheInputElementNotThePromptSpace() {
        h = EditorHarness.create().vim();
        ClojureReplBuffer repl = new ClojureReplBuffer("vim-structure");
        repl.setMode(ClojureReplMode.create(90075));
        repl.setProperty(Property.EDIT_MODE, "vim");
        h.showBuffer(repl);
        repl.showPrompt("user");
        h.editor().setDot(repl.promptLine(), repl.promptOrigin());
        h.editor().insertString("x");
        h.editor().setDot(repl.promptLine(), repl.promptOrigin());
        h.keys("vae");
        selected("x");
        h.keys("<Esc>dae");
        assertEquals("user=> ", repl.promptLine().getText());
    }

    @Test
    public void onTranscriptLinesElementMotionsAreWordMotions() {
        h = EditorHarness.create().vim();
        ClojureReplBuffer repl = new ClojureReplBuffer("vim-structure");
        repl.setMode(ClojureReplMode.create(90074));
        repl.setProperty(Property.EDIT_MODE, "vim");
        h.showBuffer(repl);
        repl.showPrompt("user");
        repl.transcriptWrite("(old (x) y) z\n");
        h.editor().setDot(repl.promptLine(), repl.promptOrigin());
        h.editor().insertString("(a (b c) d)");
        h.editor().setDot(repl.getFirstLine(), 1);
        h.keys("W");
        assertEquals(repl.getFirstLine(), h.editor().getDotLine());
        assertEquals(5, h.editor().getDotOffset());
        h.editor().setDot(repl.promptLine(), repl.promptOrigin() + 1);
        h.keys("WW");
        assertEquals(repl.promptOrigin() + 9, h.editor().getDotOffset());
    }
}
