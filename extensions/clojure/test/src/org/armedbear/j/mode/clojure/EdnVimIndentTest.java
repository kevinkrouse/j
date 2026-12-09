/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import org.armedbear.j.EditorHarness;
import org.armedbear.j.vim.VimIndentExamples;

/** ==, =- and Visual = over forms, and the indent preferences, in EDN. */
public class EdnVimIndentTest extends VimIndentExamples {
    @Override
    protected EditorHarness open(String text) {
        return EditorHarness.create().mode(EdnMode.create(90912)).vim().value(text);
    }
}
