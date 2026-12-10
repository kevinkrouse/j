/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.vim.VimStructureExamples;
import org.junit.jupiter.api.Test;

/** vim-sexp's element keys in EDN, which reads as Clojure does without the quotes. */
public class EdnVimStructureTest extends VimStructureExamples {
    @Override
    protected EditorHarness open(String text) {
        return EditorHarness.create().mode(EdnMode.create(90072)).vim().value(text);
    }

    @Override
    protected boolean quotes() {
        return false;
    }

    @Override
    protected boolean brackets() {
        return true;
    }

    @Test
    public void mapsAndVectorsAreForms() {
        vim("{:a [1 2] :b 3}").cursor(0, 1).keys("W");
        at(0, 4);
        h.keys("W");
        at(0, 10);
        h.cursor(0, 6).keys("vif");
        selected("1 2");
        h.keys("<Esc>").cursor(0, 1).keys("d]e");
        is("{:a  :b 3}");
        vim("[:a #_[1 2] :b]").cursor(0, 4).keys("vie");
        selected("#_[1 2]");
    }
}
