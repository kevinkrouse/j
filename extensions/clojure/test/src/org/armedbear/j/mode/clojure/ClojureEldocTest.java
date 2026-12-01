/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ClojureEldocTest {
    private static String head(String marked) {
        int point = marked.indexOf('|');
        return ClojureCallHead.at(ClojureReader.parse(marked.substring(0, point) + marked.substring(point + 1)), point);
    }

    @Test void selectsInnermostCallIncludingIncompleteInputAndReturnsToOuterCallAfterCloser() {
        assertEquals("s/join", head("(println (s/join sep|"));
        assertEquals("map", head("(apply map [(map inc |xs)])"));
        assertEquals("apply", head("(apply map [(map inc xs)|])"));
        assertNull(head("(map inc xs)|"));
        assertEquals("map", head("(#_old-head map inc |"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"(map \"(join |x)\")", "(map #_[(join |x)] xs)", "'(print (join |x))",
            "(quote (map |a))", "(println ; map |x\nfoo)", "(print #\"(join |x)\")"})
    void ignoresLiteralCommentAndDiscardedCalls(String marked) {
        assertNull(head(marked));
    }
}
