/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Javadoc pages as JDK 17+ write them. */
public class JdkDocsTest {
    private static final String PAGE = """
        <section class="class-description" id="class-description">
        <dl class="notes"><dt>All Implemented Interfaces:</dt><dd>Serializable</dd></dl>
        <div class="horizontal-scroll">
        <div class="type-signature"><span class="modifiers">public final class </span><span class="element-name">Integer</span>
        <span class="extends-implements">extends <a href="Number.html">Number</a></span></div>
        <div class="block">The <code>Integer</code> class wraps
        a value of type <code>int</code>.

        <p>Use &lt;b&gt; &amp; stay &#8212; calm:</p>
        <pre>  int x = 1;
          int y = 2;</pre>
        <ul><li>one</li><li>two</li></ul></div>
        </div>
        </section>
        <section class="detail" id="parseInt(java.lang.String,int)">
        <div class="member-signature"><span>public static</span>&nbsp;int&nbsp;parseInt<wbr>(String&nbsp;s,
         int&nbsp;radix)</div>
        <div class="block">Parses with a <div class="x">radix</div>.</div>
        </section>
        <section class="detail" id="parseInt(java.lang.String)">
        <div class="member-signature">public static int parseInt(String s)</div>
        <div class="block">Parses in decimal.</div>
        </section>
        <section class="detail" id="MAX_VALUE">
        <div class="member-signature">public static final int MAX_VALUE</div>
        <div class="block">The largest value.</div>
        </section>
        """;

    @TempDir
    Path dir;

    private File page() throws Exception {
        Path html = Files.writeString(dir.resolve("Integer.html"), PAGE);
        return File.getInstance(html.toString());
    }

    @Test
    public void classSummaryKeepsParagraphsAndPreformattedLines() throws Exception {
        String text = JdkDocs.summary(page(), "java.lang.Integer", null);
        assertEquals("""
            java.lang.Integer
            public final class Integer extends Number

            The Integer class wraps a value of type int.

            Use <b> & stay \u2014 calm:

              int x = 1;
              int y = 2;

            • one
            • two""", text);
    }

    @Test
    public void memberSummaryListsEveryOverloadThenTheFirstDescription() throws Exception {
        String text = JdkDocs.summary(page(), "java.lang.Integer", "parseInt");
        assertEquals("""
            java.lang.Integer/parseInt
            public static int parseInt(String s, int radix)
            public static int parseInt(String s)

            Parses with a radix.""", text);
        assertEquals("parseInt(java.lang.String,int)", JdkDocs.anchor(page(), "parseInt"));
        assertEquals("MAX_VALUE", JdkDocs.anchor(page(), "MAX_VALUE"));
        assertTrue(JdkDocs.summary(page(), "java.lang.Integer", "MAX_VALUE").endsWith("The largest value."));
    }

    @Test
    public void absentMembersAndPrefixesOfOtherMembersAreNotDocumented() throws Exception {
        assertNull(JdkDocs.summary(page(), "java.lang.Integer", "parse"));
        assertNull(JdkDocs.anchor(page(), "MAX"));
    }
}
