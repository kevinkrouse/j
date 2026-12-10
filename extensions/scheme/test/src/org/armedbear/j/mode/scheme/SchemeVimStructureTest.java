/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.scheme;

import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.vim.VimStructureExamples;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** vim-sexp's element keys in Scheme, with its brackets and datum comments. */
public class SchemeVimStructureTest extends VimStructureExamples {
    @BeforeAll
    static void registerModes() { Editor.getModeList().register(new SchemeModes()); }

    @Override
    protected EditorHarness open(String text) {
        return EditorHarness.create().mode(SchemeMode.getMode()).vim().value(text);
    }

    @Override
    protected boolean brackets() {
        return true;
    }

    @Test
    public void bracketsAreForms() {
        vim("(let [(a 1)] b)").cursor(0, 7).keys("vif");
        selected("a 1");
        vim("(let [(a 1)] b)").cursor(0, 5).keys("vif");
        selected("(a 1)");
        vim("(let [(a 1)] b)").cursor(0, 1).keys("W");
        at(0, 5);
        h.keys("W");
        at(0, 13);
    }

    @Test
    public void vectorsAndQuasiquotesAreElements() {
        vim("(f #(1 2) `(a ,b))").cursor(0, 3).keys("vie");
        selected("#(1 2)");
        vim("(f #(1 2) `(a ,b))").cursor(0, 14).keys("vie");
        selected(",b");
    }
}
