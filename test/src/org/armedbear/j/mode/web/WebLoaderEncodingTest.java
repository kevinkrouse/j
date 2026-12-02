/*
 * WebLoaderEncodingTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2, or (at your option)
 * any later version.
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

package org.armedbear.j.mode.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.armedbear.j.EncodingDetector;
import org.armedbear.j.File;
import org.armedbear.j.Line;
import org.armedbear.j.LineSequence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What a rendered page is read as: the same rules as everywhere else, not a
 * default of its own.
 */
public class WebLoaderEncodingTest {
    private Path dir;

    @BeforeEach
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("j-web-encoding");
    }

    @AfterEach
    public void tearDown() throws Exception {
        try (java.util.stream.Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder())
                .forEach(p -> p.toFile().delete());
        }
    }

    private File write(String name, byte[] bytes) throws Exception {
        final Path path = dir.resolve(name);
        Files.write(path, bytes);
        return File.getInstance(path.toString());
    }

    private static String text(LineSequence seq) {
        final StringBuilder sb = new StringBuilder();
        for (Line l = seq.getFirstLine(); l != null; l = l.next())
            sb.append(l.getText());
        return sb.toString();
    }

    // Enough ASCII to keep the first kilobyte undecided.
    private static String asciiHead() {
        final StringBuilder sb = new StringBuilder("<!DOCTYPE html>\n<html><head>\n");
        while (sb.length() < 2 * EncodingDetector.SNIFF_LENGTH)
            sb.append("<p>just ascii text</p>\n");
        return sb.toString();
    }

    @Test
    public void utf8BytesAreUtf8() throws Exception {
        final File file = write("p.html", ("<!DOCTYPE html>\n<html><body><p>dash — here</p></body></html>\n")
                .getBytes(StandardCharsets.UTF_8));
        final LineSequence seq = new WebLoader(file).load();
        assertEquals("UTF-8", file.getEncoding());
        assertTrue(text(seq).contains("dash — here"));
    }

    @Test
    public void wellFormedUtf8WinsOverADeclaration() throws Exception {
        final File file = write("d.html",
                ("<!DOCTYPE html>\n<html><head>\n"
                        + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=iso-8859-1\">\n"
                        + "</head><body><p>dash — here</p></body></html>\n")
                        .getBytes(StandardCharsets.UTF_8));
        final LineSequence seq = new WebLoader(file).load();
        assertEquals("UTF-8", file.getEncoding());
        assertTrue(text(seq).contains("dash — here"));
    }

    // All ASCII for the first kilobyte: the bytes after it decide, as in the
    // text buffer, not a default of the loader's own.
    @Test
    public void aLateLineDecidesAnAsciiStart() throws Exception {
        final File file = write("a.html",
                (asciiHead() + "</head><body><p>dash — here</p></body></html>\n")
                        .getBytes(StandardCharsets.UTF_8));
        final LineSequence seq = new WebLoader(file).load();
        assertEquals("UTF-8", file.getEncoding());
        assertTrue(text(seq).contains("dash — here"));
    }

    @Test
    public void aLatin1PageAfterAnAsciiStart() throws Exception {
        final File file = write("l.html",
                (asciiHead()
                        + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=iso-8859-1\">\n"
                        + "</head><body><p>café</p></body></html>\n")
                        .getBytes(StandardCharsets.ISO_8859_1));
        final LineSequence seq = new WebLoader(file).load();
        assertEquals("ISO-8859-1", file.getEncoding());
        assertTrue(text(seq).contains("café"));
    }

    // A page served without a charset header: what its bytes look like is
    // only a guess, and the page's own meta tag knows better.
    @Test
    public void aDeclarationOverrulesAGuess() throws Exception {
        final Charset koi8 = Charset.forName("KOI8-R");
        final File file = write("k.html",
                (asciiHead()
                        + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=koi8-r\">\n"
                        + "</head><body><p>привет</p></body></html>\n")
                        .getBytes(koi8));
        final LineSequence seq = new WebLoader(file).load();
        assertEquals("koi8-r", file.getEncoding());
        assertTrue(text(seq).contains("привет"));
    }

    // An encoding asked for is kept whatever the bytes say.
    @Test
    public void anAskedForEncodingWins() throws Exception {
        final File file = write("u.html", "<!DOCTYPE html>\n<html><body><p>é</p></body></html>\n"
                .getBytes(StandardCharsets.UTF_8));
        file.setEncoding("ISO-8859-1");
        final LineSequence seq = new WebLoader(file).load();
        assertEquals("ISO-8859-1", file.getEncoding());
        assertTrue(text(seq).contains("Ã©"));
    }
}
