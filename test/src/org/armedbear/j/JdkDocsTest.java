/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Javadoc pages as JDK 17+ write them, as the Markdown documentation popups show. */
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
        <pre>  if (x)
            y();</pre>
        <ul><li>one</li><li>two</li></ul>
        <p>See <a href="#%3Cinit%3E(int)"><code>Integer(int)</code></a>.</p></div>
        </div>
        </section>
        <section class="detail" id="parseInt(java.lang.String,int)">
        <div class="member-signature"><span>public static</span>&nbsp;int&nbsp;parseInt<wbr>(<a href="String.html">String</a>&nbsp;s,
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

    // A page below an API directory whose path has a space, as a user's might.
    private File page() throws Exception {
        Path api = dir.resolve("api docs");
        Files.createDirectories(api.resolve("java/lang"));
        Files.writeString(api.resolve("element-list"), "java.lang\n");
        return File.getInstance(Files.writeString(api.resolve("java/lang/Integer.html"), PAGE).toString());
    }

    private File sibling(File page, String name) {
        return File.getInstance(page.getParentFile(), name);
    }

    @Test
    public void classMarkdownLinksTypesAndKeepsParagraphsAndJavaCode() throws Exception {
        File page = page();
        assertEquals("java.lang.Integer", JdkDocs.classNameOf(page));
        String number = JdkDocs.target(sibling(page, "Number.html"), null);
        String constructor = JdkDocs.target(page, "<init>(int)");
        assertEquals("""
            # java.lang.Integer

            `public final class Integer extends`{.java} [Number](%s)

            The `Integer`{.java} class wraps a value of type `int`{.java}.

            Use \\<b\\> & stay \u2014 calm:

            ```java
            if (x)
              y();
            ```

            - one
            - two

            See [Integer(int)](%s).""".formatted(number, constructor), JdkDocs.markdown(page, null));
    }

    @Test
    public void memberMarkdownListsEveryOverloadThenTheFirstDescription() throws Exception {
        File page = page();
        String string = JdkDocs.target(sibling(page, "String.html"), null);
        assertEquals("""
            # java.lang.Integer/parseInt

            `public static int parseInt(`{.java}[String](%s) `s, int radix)`{.java}
            `public static int parseInt(String s)`{.java}

            Parses with a radix.""".formatted(string), JdkDocs.markdown(page, "parseInt"));
        assertEquals("parseInt(java.lang.String,int)", JdkDocs.anchor(page, "parseInt"));
        assertEquals("MAX_VALUE", JdkDocs.anchor(page, "MAX_VALUE"));
        assertTrue(JdkDocs.markdown(page, "MAX_VALUE").endsWith("The largest value."));
    }

    @Test
    public void targetsAreOneLinkDestinationThatDecodesBackToPathAndAnchor() throws Exception {
        File page = page();
        String target = JdkDocs.target(page, "<init>(int)");
        assertFalse(target.contains(" ") || target.contains("(") || target.contains(")"), target);
        int hash = target.indexOf('#');
        assertEquals(page.canonicalPath(), DocLinks.decodeField(target.substring("javadoc:".length(), hash)));
        assertEquals("<init>(int)", DocLinks.decodeField(target.substring(hash + 1)));
        assertEquals("a+b", DocLinks.decodeField("a+b"));
        assertEquals("100%", DocLinks.decodeField("100%"));
    }

    @Test
    public void absentMembersAndPrefixesOfOtherMembersAreNotDocumented() throws Exception {
        File page = page();
        assertNull(JdkDocs.markdown(page, "parse"));
        assertNull(JdkDocs.anchor(page, "MAX"));
    }
}
