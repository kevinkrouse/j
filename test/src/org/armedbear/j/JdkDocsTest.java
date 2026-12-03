/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Javadoc pages as JDK 11 and later write them, as the Markdown documentation popups show. */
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
        <section class="detail" id="&lt;init&gt;(int)">
        <h3>Integer</h3>
        <div class="member-signature">public&nbsp;Integer<wbr>(int&nbsp;value)</div>
        <div class="block">Constructs an <code>Integer</code>.</div>
        </section>
        """;

    // Trimmed from JDK 11's java/lang/Integer.html: a description div, a pre
    // signature, and members as anchors followed by lists.
    private static final String JDK_11 = """
        <div class="contentContainer">
        <div class="description">
        <ul class="blockList">
        <li class="blockList">
        <dl>
        <dt>All Implemented Interfaces:</dt>
        <dd><code><a href="../io/Serializable.html" title="interface in java.io">Serializable</a></code></dd>
        </dl>
        <hr>
        <pre>public final class <span class="typeNameLabel">Integer</span>
        extends <a href="Number.html" title="class in java.lang">Number</a></pre>
        <div class="block">The <code>Integer</code> class wraps a value of the primitive type
         <code>int</code> in an object.</div>
        <dl>
        <dt><span class="simpleTagLabel">Since:</span></dt>
        <dd>1.0</dd>
        </dl>
        </li>
        </ul>
        </div>
        <div class="summary">
        <ul class="blockList">
        <li class="blockList">
        <section>
        <ul class="blockList">
        <li class="blockList"><a id="constructor.summary">
        <!--   -->
        </a>
        <h3>Constructor Summary</h3>
        <table class="memberSummary">
        <tr class="altColor">
        <th class="colConstructorName" scope="row"><code><span class="memberNameLink"><a href="#%3Cinit%3E(int)">Integer</a></span>&#8203;(int&nbsp;value)</code></th>
        <td class="colLast">
        <div class="block"><span class="deprecatedLabel">Deprecated.</span></div>
        </td>
        </tr>
        </table>
        </li>
        </ul>
        </section>
        </li>
        </ul>
        </div>
        <div class="details">
        <ul class="blockList">
        <li class="blockList">
        <section>
        <ul class="blockList">
        <li class="blockList"><a id="field.detail">
        <!--   -->
        </a>
        <h3>Field Detail</h3>
        <a id="MAX_VALUE">
        <!--   -->
        </a>
        <ul class="blockList">
        <li class="blockList">
        <h4>MAX_VALUE</h4>
        <pre><a href="annotation/Native.html" title="annotation in java.lang.annotation">@Native</a>
        public static final&nbsp;int MAX_VALUE</pre>
        <div class="block">A constant holding the maximum value an <code>int</code> can
         have, 2<sup>31</sup>-1.</div>
        </li>
        </ul>
        </li>
        </ul>
        </section>
        <section>
        <ul class="blockList">
        <li class="blockList"><a id="constructor.detail">
        <!--   -->
        </a>
        <h3>Constructor Detail</h3>
        <a id="&lt;init&gt;(int)">
        <!--   -->
        </a>
        <ul class="blockList">
        <li class="blockList">
        <h4>Integer</h4>
        <pre>public&nbsp;Integer&#8203;(int&nbsp;value)</pre>
        <div class="deprecationBlock"><span class="deprecatedLabel">Deprecated.</span>
        <div class="deprecationComment">It is rarely appropriate to use this constructor.</div>
        </div>
        <div class="block">Constructs a newly allocated <code>Integer</code> object that
         represents the specified <code>int</code> value.</div>
        </li>
        </ul>
        </li>
        </ul>
        </section>
        <section>
        <ul class="blockList">
        <li class="blockList"><a id="method.detail">
        <!--   -->
        </a>
        <h3>Method Detail</h3>
        <a id="parseInt(java.lang.String,int)">
        <!--   -->
        </a>
        <ul class="blockList">
        <li class="blockList">
        <h4>parseInt</h4>
        <pre class="methodSignature">public static&nbsp;int&nbsp;parseInt&#8203;(<a href="String.html" title="class in java.lang">String</a>&nbsp;s,
                                   int&nbsp;radix)
                            throws <a href="NumberFormatException.html" title="class in java.lang">NumberFormatException</a></pre>
        <div class="block">Parses the string argument as a signed integer in the radix
         specified by the second argument.</div>
        <dl>
        <dt><span class="paramLabel">Parameters:</span></dt>
        <dd><code>s</code> - the <code>String</code> containing the integer
         representation to be parsed</dd>
        </dl>
        </li>
        </ul>
        <a id="parseInt(java.lang.String)">
        <!--   -->
        </a>
        <ul class="blockList">
        <li class="blockList">
        <h4>parseInt</h4>
        <pre class="methodSignature">public static&nbsp;int&nbsp;parseInt&#8203;(<a href="String.html" title="class in java.lang">String</a>&nbsp;s)
                            throws <a href="NumberFormatException.html" title="class in java.lang">NumberFormatException</a></pre>
        <div class="block">Parses the string argument as a signed decimal integer.</div>
        </li>
        </ul>
        </li>
        </ul>
        </section>
        </li>
        </ul>
        </div>
        </div>
        """;

    // Trimmed from JDK 15's java/lang/Integer.html: a description section
    // with a pre signature; members' sections as JDK 17 writes them.
    private static final String JDK_15 = """
        <section class="description">
        <dl class="notes">
        <dt>All Implemented Interfaces:</dt>
        <dd><code><a href="../io/Serializable.html" title="interface in java.io">Serializable</a></code></dd>
        </dl>
        <hr>
        <pre>public final class <span class="type-name-label">Integer</span>
        extends <a href="Number.html" title="class in java.lang">Number</a></pre>
        <div class="block">The <code>Integer</code> class wraps a value of the primitive type
         <code>int</code> in an object.</div>
        <dl class="notes">
        <dt>Since:</dt>
        <dd>1.0</dd>
        </dl>
        </section>
        <section class="summary">
        <ul class="summary-list">
        <li>
        <section class="constructor-summary" id="constructor.summary">
        <h2>Constructor Summary</h2>
        <div class="block"><span class="deprecated-label">Deprecated.</span></div>
        </section>
        </li>
        </ul>
        </section>
        <section class="details">
        <ul class="details-list">
        <li>
        <section class="constructor-details" id="constructor.detail">
        <h2>Constructor Details</h2>
        <ul class="member-list">
        <li>
        <section class="detail" id="&lt;init&gt;(int)">
        <h3>Integer</h3>
        <div class="member-signature"><span class="annotations"><a href="Deprecated.html" title="annotation in java.lang">@Deprecated</a>(<a href="Deprecated.html#since()">since</a>="9")
        </span><span class="modifiers">public</span>&nbsp;<span class="member-name">Integer</span>&#8203;(<span class="parameters">int&nbsp;value)</span></div>
        <div class="deprecation-block"><span class="deprecated-label">Deprecated.</span>
        <div class="deprecation-comment">It is rarely appropriate to use this constructor.</div>
        </div>
        <div class="block">Constructs a newly allocated <code>Integer</code> object that
         represents the specified <code>int</code> value.</div>
        </section>
        </li>
        </ul>
        </section>
        </li>
        <li>
        <section class="method-details" id="method.detail">
        <h2>Method Details</h2>
        <ul class="member-list">
        <li>
        <section class="detail" id="parseInt(java.lang.String,int)">
        <h3>parseInt</h3>
        <div class="member-signature"><span class="modifiers">public static</span>&nbsp;<span class="return-type">int</span>&nbsp;<span class="member-name">parseInt</span>&#8203;(<span class="parameters"><a href="String.html" title="class in java.lang">String</a>&nbsp;s,
        int&nbsp;radix)</span>
                            throws <span class="exceptions"><a href="NumberFormatException.html" title="class in java.lang">NumberFormatException</a></span></div>
        <div class="block">Parses the string argument as a signed integer in the radix
         specified by the second argument.</div>
        </section>
        </li>
        <li>
        <section class="detail" id="parseInt(java.lang.String)">
        <h3>parseInt</h3>
        <div class="member-signature"><span class="modifiers">public static</span>&nbsp;<span class="return-type">int</span>&nbsp;<span class="member-name">parseInt</span>&#8203;(<span class="parameters"><a href="String.html" title="class in java.lang">String</a>&nbsp;s)</span>
                            throws <span class="exceptions"><a href="NumberFormatException.html" title="class in java.lang">NumberFormatException</a></span></div>
        <div class="block">Parses the string argument as a signed decimal integer.</div>
        </section>
        </li>
        </ul>
        </section>
        </li>
        </ul>
        </section>
        """;

    // Trimmed from JDK 14's java/lang/Integer.html (13 writes the same): a
    // description section with a pre signature; members in id-less detail
    // sections, their ids on anchors, signatures in memberSignature divs.
    private static final String JDK_14 = """
        <section class="description">
        <dl>
        <dt>All Implemented Interfaces:</dt>
        <dd><code><a href="../io/Serializable.html" title="interface in java.io">Serializable</a></code></dd>
        </dl>
        <hr>
        <pre>public final class <span class="typeNameLabel">Integer</span>
        extends <a href="Number.html" title="class in java.lang">Number</a></pre>
        <div class="block">The <code>Integer</code> class wraps a value of the primitive type
         <code>int</code> in an object.</div>
        <dl>
        <dt><span class="simpleTagLabel">Since:</span></dt>
        <dd>1.0</dd>
        </dl>
        </section>
        <section class="summary">
        <ul class="blockList">
        <li class="blockList">
        <section class="constructorSummary"><a id="constructor.summary">
        <!--   -->
        </a>
        <h2>Constructor Summary</h2>
        </section>
        </li>
        </ul>
        </section>
        <section class="details">
        <ul class="blockList">
        <li class="blockList">
        <section class="constructorDetails"><a id="constructor.detail">
        <!--   -->
        </a>
        <h2>Constructor Details</h2>
        <ul class="blockList">
        <li class="blockList">
        <section class="detail">
        <h3><a id="&lt;init&gt;(int)">Integer</a></h3>
        <div class="memberSignature"><span class="annotations"><a href="Deprecated.html" title="annotation in java.lang">@Deprecated</a>(<a href="Deprecated.html#since()">since</a>="9")
        </span><span class="modifiers">public</span>&nbsp;<span class="memberName">Integer</span>&#8203;(<span class="arguments">int&nbsp;value)</span></div>
        <div class="deprecationBlock"><span class="deprecatedLabel">Deprecated.</span>
        <div class="deprecationComment">It is rarely appropriate to use this constructor.</div>
        </div>
        <div class="block">Constructs a newly allocated <code>Integer</code> object that
         represents the specified <code>int</code> value.</div>
        </section>
        </li>
        </ul>
        </section>
        </li>
        <li class="blockList">
        <section class="methodDetails"><a id="method.detail">
        <!--   -->
        </a>
        <h2>Method Details</h2>
        <ul class="blockList">
        <li class="blockList">
        <section class="detail">
        <h3><a id="parseInt(java.lang.String,int)">parseInt</a></h3>
        <div class="memberSignature"><span class="modifiers">public static</span>&nbsp;<span class="returnType">int</span>&nbsp;<span class="memberName">parseInt</span>&#8203;(<span class="arguments"><a href="String.html" title="class in java.lang">String</a>&nbsp;s,
        int&nbsp;radix)</span>
                            throws <span class="exceptions"><a href="NumberFormatException.html" title="class in java.lang">NumberFormatException</a></span></div>
        <div class="block">Parses the string argument as a signed integer in the radix
         specified by the second argument.</div>
        </section>
        </li>
        <li class="blockList">
        <section class="detail">
        <h3><a id="parseInt(java.lang.String)">parseInt</a></h3>
        <div class="memberSignature"><span class="modifiers">public static</span>&nbsp;<span class="returnType">int</span>&nbsp;<span class="memberName">parseInt</span>&#8203;(<span class="arguments"><a href="String.html" title="class in java.lang">String</a>&nbsp;s)</span>
                            throws <span class="exceptions"><a href="NumberFormatException.html" title="class in java.lang">NumberFormatException</a></span></div>
        <div class="block">Parses the string argument as a signed decimal integer.</div>
        </section>
        </li>
        </ul>
        </section>
        </li>
        </ul>
        </section>
        """;

    // Trimmed from JDK 16's java/lang/Integer.html: a description section with a type-signature div.
    private static final String JDK_16 = """
        <section class="description">
        <dl class="notes">
        <dt>All Implemented Interfaces:</dt>
        <dd><code><a href="../io/Serializable.html" title="interface in java.io">Serializable</a></code></dd>
        </dl>
        <hr>
        <div class="type-signature"><span class="modifiers">public final class </span><span class="element-name type-name-label">Integer</span>
        <span class="extends-implements">extends <a href="Number.html" title="class in java.lang">Number</a></span></div>
        <div class="block">The <code>Integer</code> class wraps a value of the primitive type
         <code>int</code> in an object.</div>
        </section>
        <section class="summary">
        <div class="block">Deprecated.</div>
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

    // Integer's page as a JDK's docs/api lays it out, a directory per module.
    private File modulePage(String release, String html) throws Exception {
        Path api = dir.resolve(release).resolve("docs/api");
        Files.createDirectories(api.resolve("java.base/java/lang"));
        Files.writeString(api.resolve("element-list"), "module:java.base\njava.lang\n");
        Files.writeString(api.resolve("java.base/module-summary.html"), "");
        return File.getInstance(Files.writeString(api.resolve("java.base/java/lang/Integer.html"), html).toString());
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

    @Test
    public void anOverloadNamedWithItsParametersIsThatOverloadAlone() throws Exception {
        File page = page();
        assertEquals("""
            # java.lang.Integer/parseInt

            `public static int parseInt(String s)`{.java}

            Parses in decimal.""", JdkDocs.markdown(page, "parseInt(java.lang.String)"));
        assertEquals("parseInt(java.lang.String)", JdkDocs.anchor(page, "parseInt(java.lang.String)"));
        assertNull(JdkDocs.markdown(page, "parseInt(java.lang.Object)"));
        assertNull(JdkDocs.markdown(page, "parseInt(java.lang.String"));
    }

    // The Markdown a popup shows for a link to page at anchor.
    private static String followed(File page, String anchor) throws Exception {
        java.util.concurrent.CompletableFuture<String> shown = new java.util.concurrent.CompletableFuture<>();
        EditorHarness h = EditorHarness.create();
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> DocLinks.follow(h.editor(), JdkDocs.target(page, anchor), true,
                    shown::complete, () -> shown.completeExceptionally(new AssertionError("left the popup")),
                    new CancellationToken.Source()));
            return shown.get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
        finally {
            h.close();
        }
    }

    @Test
    public void linksToAnOverloadOrConstructorShowItsDescription() throws Exception {
        File page = page();
        assertEquals(JdkDocs.markdown(page, "parseInt(java.lang.String)"), followed(page, "parseInt(java.lang.String)"));
        assertTrue(followed(page, "parseInt(java.lang.String)").endsWith("Parses in decimal."));
        assertTrue(followed(page, "<init>(int)").endsWith("Constructs an `Integer`{.java}."));
        // An overload the page lacks: any of that name, else the class.
        assertEquals(JdkDocs.markdown(page, "parseInt"), followed(page, "parseInt(java.lang.Object)"));
        assertEquals(JdkDocs.markdown(page, null), followed(page, "class-description"));
    }

    @Test
    public void constructorsAreFoundByTheirEscapedIds() throws Exception {
        File page = page();
        String expected = """
            # java.lang.Integer/\\<init\\>

            `public Integer(int value)`{.java}

            Constructs an `Integer`{.java}.""";
        assertEquals(expected, JdkDocs.markdown(page, "<init>"));
        assertEquals(expected, JdkDocs.markdown(page, "<init>(int)"));
        assertEquals("<init>(int)", JdkDocs.anchor(page, "<init>"));
        assertEquals("<init>(int)", JdkDocs.anchor(page, "<init>(int)"));
        // The class description's link to it, as javadoc writes it, names the same anchor.
        assertTrue(JdkDocs.markdown(page, null).endsWith("See [Integer(int)](" + JdkDocs.target(page, "<init>(int)") + ")."));
    }

    @Test
    public void aWholePageOpensAtTheConstructorItsAnchorNames() throws Exception {
        // JDKHelp.show hands anchor()'s id to the page's web buffer as it is.
        File page = page();
        EditorHarness h = EditorHarness.create();
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                var web = org.armedbear.j.mode.web.WebBuffer.createWebBuffer(page, null, JdkDocs.anchor(page, "<init>"));
                try {
                    web.load();
                    Position at = web.getInitialDotPos();
                    assertEquals(web.findRef("<init>(int)"), at);
                    assertNotEquals(web.getFirstLine(), at.getLine());
                }
                finally {
                    Editor.getBufferList().remove(web);
                }
            });
        }
        finally {
            h.close();
        }
    }

    private static final String SIGNATURES = """
        `public static int parseInt(`{.java}[String](%1$s) `s, int radix) throws`{.java} [NumberFormatException](%2$s)
        `public static int parseInt(`{.java}[String](%1$s) `s) throws`{.java} [NumberFormatException](%2$s)""";

    // What JDK 11 to 16 write documents Integer as JDK 17's does.
    private void assertOlderPageReads(File page) {
        assertEquals("java.lang.Integer", JdkDocs.classNameOf(page));
        assertEquals("""
            # java.lang.Integer

            `public final class Integer extends`{.java} [Number](%s)

            The `Integer`{.java} class wraps a value of the primitive type `int`{.java} in an object."""
                .formatted(JdkDocs.target(sibling(page, "Number.html"), null)), JdkDocs.markdown(page, null));
        String[] signatures = SIGNATURES.formatted(JdkDocs.target(sibling(page, "String.html"), null),
                JdkDocs.target(sibling(page, "NumberFormatException.html"), null)).split("\n");
        assertEquals("# java.lang.Integer/parseInt\n\n" + signatures[0] + "\n" + signatures[1]
                + "\n\nParses the string argument as a signed integer in the radix specified by the second argument.",
                JdkDocs.markdown(page, "parseInt"));
        assertEquals("# java.lang.Integer/parseInt\n\n" + signatures[1]
                + "\n\nParses the string argument as a signed decimal integer.",
                JdkDocs.markdown(page, "parseInt(java.lang.String)"));
        assertEquals("parseInt(java.lang.String,int)", JdkDocs.anchor(page, "parseInt"));
        assertEquals("parseInt(java.lang.String)", JdkDocs.anchor(page, "parseInt(java.lang.String)"));
        String constructor = JdkDocs.markdown(page, "<init>");
        assertNotNull(constructor);
        assertTrue(constructor.startsWith("# java.lang.Integer/\\<init\\>\n\n"), constructor);
        assertTrue(constructor.contains("public Integer(int value)`{.java}\n\n"), constructor);
        assertTrue(constructor.endsWith("\n\nConstructs a newly allocated `Integer`{.java} object that represents"
                + " the specified `int`{.java} value."), constructor);
        assertEquals(constructor, JdkDocs.markdown(page, "<init>(int)"));
        assertEquals("<init>(int)", JdkDocs.anchor(page, "<init>"));
        assertNull(JdkDocs.markdown(page, "parse"));
        assertNull(JdkDocs.anchor(page, "MAX"));
        assertNull(JdkDocs.markdown(page, "constructor"));
    }

    @Test
    public void jdk11PagesReadAsJdk17s() throws Exception {
        File page = modulePage("jdk11", JDK_11);
        assertOlderPageReads(page);
        assertEquals("MAX_VALUE", JdkDocs.anchor(page, "MAX_VALUE"));
        assertTrue(JdkDocs.markdown(page, "MAX_VALUE").contains("public static final int MAX_VALUE`{.java}\n\n"
                + "A constant holding the maximum value an `int`{.java} can have"));
    }

    @Test
    public void proseAnchorsNamedLikeMembersAreNotTheirDetails() throws Exception {
        // As Runtime.Version's description marks "pre" and AsynchronousChannelGroup's a heading "shutdown".
        String prose = "<p>See <a id=\"parseInt\"><code>parsing</code></a>.</p>\n";
        for (File page : java.util.List.of(modulePage("jdk11", prose + JDK_11), modulePage("jdk14", prose + JDK_14),
                modulePage("jdk25", prose + PAGE))) {
            assertEquals("parseInt(java.lang.String,int)", JdkDocs.anchor(page, "parseInt"), page.canonicalPath());
            assertTrue(JdkDocs.markdown(page, "parseInt").startsWith("# java.lang.Integer/parseInt\n\n`public static"),
                    page.canonicalPath());
        }
    }

    @Test
    public void jdk14PagesReadAsJdk17s() throws Exception {
        assertOlderPageReads(modulePage("jdk14", JDK_14));
    }

    @Test
    public void jdk15PagesReadAsJdk17s() throws Exception {
        assertOlderPageReads(modulePage("jdk15", JDK_15));
    }

    @Test
    public void jdk16ClassDescriptionsReadAsJdk17s() throws Exception {
        File page = modulePage("jdk16", JDK_16);
        assertEquals("""
            # java.lang.Integer

            `public final class Integer extends`{.java} [Number](%s)

            The `Integer`{.java} class wraps a value of the primitive type `int`{.java} in an object."""
                .formatted(JdkDocs.target(sibling(page, "Number.html"), null)), JdkDocs.markdown(page, null));
    }

    @Test
    public void linksToPagesGeneratedDocsLackGoOnlineForTheirRelease() throws Exception {
        // As generateJdkDocs lays out JDK 25.0.4's java.* modules.
        Path docs = dir.resolve("jdk-docs/25.0.4");
        Files.createDirectories(docs.resolve("java.base/java/io"));
        Files.writeString(docs.resolve("element-list"), "module:java.base\njava.io\n");
        Files.writeString(docs.resolve("java.base/module-summary.html"), "");
        Files.writeString(docs.resolve("java.base/java/io/Externalizable.html"), "");
        File page = File.getInstance(Files.writeString(docs.resolve("java.base/java/io/Serializable.html"), """
            <section class="class-description" id="class-description">
            <div class="type-signature">public interface Serializable</div>
            <div class="block">See the <a href="../../../../specs/serialization/index.html">serialization specification</a>,
            <a href="../../../java.sql/java/sql/Date.html#valueOf(java.lang.String)"><code>Date.valueOf</code></a>
            and <a href="Externalizable.html">Externalizable</a>.</div>
            </section>
            """).toString());
        String markdown = JdkDocs.markdown(page, null);
        assertTrue(markdown.contains("[serialization specification]"
                + "(https://docs.oracle.com/en/java/javase/25/docs/specs/serialization/index.html)"), markdown);
        assertTrue(markdown.contains("[Date.valueOf](https://docs.oracle.com/en/java/javase/25/docs/api/"
                + "java.sql/java/sql/Date.html#valueOf%28java.lang.String%29)"), markdown);
        assertTrue(markdown.contains("[Externalizable](" + JdkDocs.target(sibling(page, "Externalizable.html"), null)
                + ")"), markdown);
        // A javadoc: target whose page is gone, as DocLinks follows it.
        File missing = File.getInstance(docs.resolve("jdk.compiler/com/sun/source/tree/Tree.html").toString());
        assertEquals("https://docs.oracle.com/en/java/javase/25/docs/api/jdk.compiler/com/sun/source/tree/Tree.html"
                + "#getKind%28%29", JdkDocs.online(missing, "getKind()"));
        assertEquals("https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/String.html"
                + "#%3Cinit%3E%28%29", JdkDocs.online(sibling(page, "../lang/String.html"), "<init>()"));
    }

    @Test
    public void linksToPagesAJdksDocsLackGoOnlineForTheReleaseItsTitlesName() throws Exception {
        File page = modulePage("jdk11", JDK_11);
        Path api = Path.of(page.canonicalPath()).getParent().getParent().getParent().getParent();
        Files.writeString(api.resolve("index.html"), "<title>Overview (Java SE 11 &amp; JDK 11 )</title>");
        assertEquals("[JNI](https://docs.oracle.com/en/java/javase/11/docs/specs/jni/index.html)",
                JdkDocs.toMarkdown("<a href=\"../../../../specs/jni/index.html\">JNI</a>", page, false));
        Path old = dir.resolve("jdk8/docs/api");
        Files.createDirectories(old.resolve("java/lang"));
        Files.writeString(old.resolve("package-list"), "java.lang\n");
        Files.writeString(old.resolve("index.html"), "<title>Java Platform SE 8 </title>");
        File page8 = File.getInstance(Files.writeString(old.resolve("java/lang/Integer.html"), "").toString());
        assertEquals("[guide](https://docs.oracle.com/javase/8/docs/technotes/guides/x.html#top)",
                JdkDocs.toMarkdown("<a href=\"../../../technotes/guides/x.html#top\">guide</a>", page8, false));
    }

    @Test
    public void linksToMissingPagesOfAnUnknownReleaseStayLocal() throws Exception {
        File page = page();
        File missing = sibling(page, "Missing.html");
        assertEquals("[m](" + JdkDocs.target(missing, null) + ")",
                JdkDocs.toMarkdown("<a href=\"Missing.html\">m</a>", page, false));
        assertNull(JdkDocs.online(missing, null));
    }

    @Test
    public void onlineUrlsOfNestedClassesFindTheirLocalPages() throws Exception {
        Path module = dir.resolve("docs/api/java.base");
        Files.createDirectories(module.resolve("java/util"));
        Files.writeString(module.resolve("module-summary.html"), "");
        File entry = File.getInstance(Files.writeString(module.resolve("java/util/Map.Entry.html"), "").toString());
        EditorHarness.useScratchHome();
        Editor.preferences().setProperty(Property.JDK_DOC_PATH, module.toString());
        try {
            assertEquals(JdkDocs.target(entry, "getKey()"), JdkDocs.localTarget(
                    "https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.Entry.html#getKey()"));
            // JDK 8's, without a module directory.
            assertEquals(JdkDocs.target(entry, null),
                    JdkDocs.localTarget("https://docs.oracle.com/javase/8/docs/api/java/util/Map.Entry.html"));
            assertNull(JdkDocs.localTarget(
                    "https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.Missing.html"));
        }
        finally {
            Editor.preferences().removeProperty(Property.JDK_DOC_PATH.key());
        }
    }
}
