/*
 * CursorHighlightAgreementTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j.mode.lisp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.armedbear.j.CursorHighlightAgreement;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Formatter;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegmentList;
import org.junit.jupiter.api.Test;

/**
 * The Lisp cursor and the highlighting parser must agree on where
 * comments and strings are. They are two loops over the same text; this
 * guard fails if they ever drift.
 */
public class CursorHighlightAgreementTest {
    private static final int COMMENT = LispFormatter.LISP_FORMAT_COMMENT;
    private static final int STRING = LispFormatter.LISP_FORMAT_STRING;

    private static final String[] FIXTURES = {
        "(foo \"a\\\"b\" ; c #| d |# e)",
        "\"str\" ; cmt",
        "#| blk |# x",
        "; just a comment",
        "a#|x|#b;y",
        "(f '|a  )|) \"s\"",
        "(f '|\"|) \"(  a  )\"",
        "#| a #| b |# (c) |# d",
        "(f #| a #| b\n|# (c)\n|# d)",
        "(f '|a\nb) \"c\"| \"d\"",
    };

    @Test
    public void lispAgrees() {
        for (String t : FIXTURES)
            CursorHighlightAgreement.assertAgrees(LispMode.getMode(), t, COMMENT, STRING, "#|");
    }

    @Test
    public void aListHeadKeepsItsHighlightAcrossALineBreak() {
        EditorHarness h = EditorHarness.create("defun\n(defun f ())\n(\ndefun g ())")
                .mode(LispMode.getMode());
        try {
            Formatter formatter = h.buffer().getFormatter();
            formatter.parseBuffer();
            Line plain = h.buffer().getFirstLine();
            Line sameLine = plain.next();
            Line nextLine = sameLine.next().next();
            int highlighted = tokenFormat(formatter.formatLine(sameLine), "defun");
            assertNotEquals(tokenFormat(formatter.formatLine(plain), "defun"), highlighted);
            assertEquals(highlighted, tokenFormat(formatter.formatLine(nextLine), "defun"));
        } finally {
            h.close();
        }
    }

    private static int tokenFormat(LineSegmentList segments, String token) {
        for (int i = 0; i < segments.size(); i++) {
            var segment = segments.getSegment(i);
            if (segment.getText().trim().equals(token))
                return segment.getFormat();
        }
        throw new AssertionError("No segment for " + token);
    }
}
