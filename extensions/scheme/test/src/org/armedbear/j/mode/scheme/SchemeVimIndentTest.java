/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.scheme;

import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.vim.VimIndentExamples;
import org.junit.jupiter.api.BeforeAll;

/** ==, =- and Visual = over forms, and the indent preferences, in Scheme. */
public class SchemeVimIndentTest extends VimIndentExamples {
    @BeforeAll
    static void registerModes() { Editor.getModeList().register(new SchemeModes()); }

    @Override
    protected EditorHarness open(String text) {
        return EditorHarness.create().mode(SchemeMode.getMode()).vim().value(text);
    }
}
