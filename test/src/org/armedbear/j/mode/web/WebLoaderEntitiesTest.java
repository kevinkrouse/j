/*
 * WebLoaderEntitiesTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License as
 * published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.mode.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.StringReader;
import org.armedbear.j.Line;
import org.armedbear.j.LineSequence;
import org.junit.jupiter.api.Test;

/** Named entities the decoder answers with, including the arrows the docs use. */
public class WebLoaderEntitiesTest implements WebConstants {
    @Test
    public void arrowEntitiesDecodeToArrows() {
        assertEquals("\u2190 \u2191 \u2192 \u2193", text("<p>&larr; &uarr; &rarr; &darr;</p>"));
    }

    @Test
    public void unknownEntitiesPassThrough() {
        assertEquals("&notanentity;", text("<p>&notanentity;</p>"));
    }

    private static String text(String html) {
        final LineSequence seq = new WebLoader(new StringReader(html)).load();
        final StringBuilder sb = new StringBuilder();
        for (Line l = seq.getFirstLine(); l != null; l = l.next())
            if (!l.getText().isBlank())
                sb.append(l.getText().strip());
        return sb.toString();
    }
}
