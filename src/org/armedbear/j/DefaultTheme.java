/*
 * DefaultTheme.java
 *
 * Copyright (C) 2000-2002 Peter Graves
 * Copyright (C) 2009-2026 Kevin Krouse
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

package org.armedbear.j;

import java.awt.Color;
import java.awt.Font;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.armedbear.j.extension.ThemeProvider;

public final class DefaultTheme {

    // Built-in defaults an extension supplies for its own mode, consulted
    // ahead of the per-mode branches below. Registered by Extensions before
    // any format table is built, and cleared with the extension loaders on
    // shutdown so a reload cannot resolve against stale classes.
    private static final List<ThemeProvider> providers = new ArrayList<>();

    /** Adds a provider, unless a provider for its mode name is registered. */
    public static synchronized void register(ThemeProvider provider) {
        // A null mode name would poison every later lookup: the scans below
        // call p.modeName() on every provider, so one null-named entry turns
        // every theme query -- display refresh included -- into an NPE.
        if (provider == null || provider.modeName() == null) {
            Log.error("theme provider with no mode name not registered");
            return;
        }
        for (ThemeProvider p : providers)
            if (p.modeName().equals(provider.modeName())) {
                Log.error("theme for " + provider.modeName() + " not registered: taken");
                return;
            }
        providers.add(provider);
    }

    /** Drops every provider, for the extension reload cycle. */
    public static synchronized void clearProviders() {
        providers.clear();
    }

    // The registry as a copy, and put back whole: for a test that registers
    // or clears and must leave what it found -- an extension loaded earlier
    // in the same JVM registered providers that outlive the test.
    /*package*/ static synchronized List<ThemeProvider> getProviders() {
        return List.copyOf(providers);
    }

    /*package*/ static synchronized void setProviders(List<ThemeProvider> found) {
        providers.clear();
        providers.addAll(found);
    }

    private static synchronized Color providerColor(String mode, String thing, boolean dark) {
        if (mode == null)
            return null;
        for (ThemeProvider p : providers)
            if (p.modeName().equals(mode)) {
                Color c = p.getColor(thing, dark);
                if (c != null)
                    return c;
            }
        return null;
    }

    private static synchronized int providerStyle(String mode, String thing) {
        if (mode == null)
            return -1;
        for (ThemeProvider p : providers)
            if (p.modeName().equals(mode)) {
                int style = p.getStyle(thing);
                if (style >= 0)
                    return style;
            }
        return -1;
    }

    private static synchronized String providerLink(String mode, String thing) {
        if (mode == null)
            return null;
        for (ThemeProvider p : providers)
            if (p.modeName().equals(mode)) {
                String link = p.getLink(thing);
                if (link != null)
                    return link;
            }
        return null;
    }

    public static final Color getColor(String thing) {
        return getColor(null, thing);
    }

    // Returns null if mode/thing not found.
    public static final Color getColor(String mode, String thing) {
        return getColor(mode, thing, false);
    }

    /** from moved toward to by amount, 0 to 1, channel by channel. */
    public static Color blend(Color from, Color to, double amount) {
        return new Color((int) Math.round(from.getRed() + (to.getRed() - from.getRed()) * amount),
                (int) Math.round(from.getGreen() + (to.getGreen() - from.getGreen()) * amount),
                (int) Math.round(from.getBlue() + (to.getBlue() - from.getBlue()) * amount));
    }

    /**
     * Whether text on a background wants the colors made for a dark one: its
     * perceived brightness, as YIQ weighs it, is under half.
     */
    public static boolean isDark(Color background) {
        return (background.getRed() * 299 + background.getGreen() * 587 + background.getBlue() * 114) / 1000 < 128;
    }

    // Styles any mode can link its own to, as emacs faces inherit and nvim
    // links highlight groups: { name, light background, dark background }.
    // The colors are GitHub Primer's, each 4.5:1 or better on its background.
    private static final Object[][] SHARED_COLORS = {
        { "heading", 0x0550ae, 0x58a6ff },
        { "link", 0x0969da, 0x79c0ff },
        { "code", 0x953800, 0xffa657 },
        { "quote", 0x57606a, 0x8b949e },
        { "muted", 0x6e7781, 0x8b949e },
        { "listMarker", 0x8250df, 0xd2a8ff },
        { "todoItem", 0x9a6700, 0xe3b341 },
        { "inProgress", 0x8250df, 0xbc8cff },
        { "inProgressMarker", 0x0969da, 0x58a6ff },
        { "done", 0x1a7f37, 0x3fb950 },
        { "cancelled", 0x8c959f, 0x6e7681 },
        { "escapeError", 0xcf222e, 0xff7b72 },
        { "todoError", 0xcf222e, 0xff7b72 },
        { "todoWarn", 0x9a6700, 0xd4a72c },
        { "todoInfo", 0x0550ae, 0x79c0ff }, };

    private static final Object[][] SHARED_STYLES = {
        { "heading", TextStyle.BOLD | TextStyle.ITALIC },
        { "link", TextStyle.UNDERLINE },
        { "strong", TextStyle.BOLD },
        { "emphasis", TextStyle.ITALIC },
        { "quote", TextStyle.ITALIC },
        { "listMarker", TextStyle.BOLD },
        { "cancelled", TextStyle.STRIKETHROUGH }, };

    // The shared style a thing takes what it does not say from, unless a
    // theme or prefs link it elsewhere: { mode or null for any, thing, to }.
    private static final String[][] LINKS = {
        { null, "emphasis", "text" },
        { null, "strong", "text" },
        { null, "url", "muted" },
        { null, "escape", "number" },
        { null, "specialChar", "muted" },
        { "MarkdownMode", "heading1", "heading" },
        { "MarkdownMode", "heading2", "heading" },
        { "MarkdownMode", "heading3", "heading" },
        { "MarkdownMode", "heading4", "heading" },
        { "MarkdownMode", "heading5", "heading" },
        { "MarkdownMode", "heading6", "heading" },
        { "MarkdownMode", "headingMarker", "muted" },
        { "MarkdownMode", "codeBlock", "code" },
        { "MarkdownMode", "fence", "muted" },
        { "MarkdownMode", "linkText", "link" },
        { "MarkdownMode", "markup", "muted" },
        { "MarkdownMode", "codeMarker", "markup" },
        { "MarkdownMode", "strongEmphasis", "text" },
        { "MarkdownMode", "strikethrough", "text" },
        { "MarkdownMode", "quoteMarker", "link" },
        { "MarkdownMode", "rule", "muted" },
        { "MarkdownMode", "doneText", "muted" },
        { "MarkdownMode", "cancelledText", "cancelled" },
        { "MarkdownMode", "htmlTag", "muted" },
        { "MarkdownMode", "frontMatter", "comment" },
        { "DirectoryMode", "hidden", "muted" },
        { "DirectoryMode", "ignored", "muted" }, };

    // What every mode has, before a mode or a shared style says otherwise:
    // the editor's own colors, then the syntax most modes color.
    private static final String[] BUILT_IN_NAMES = {
        "text",
        "background",
        "caret",
        "currentLineBackground",
        "selectionBackground",
        "matchingBracketBackground",
        "searchMatchBackground",
        "wordHighlightBackground",
        "verticalRule",
        "lineNumber",
        "gutterBorder",
        "change",
        "savedChange",
        "comment",
        "keyword",
        "function",
        "string",
        "number",
        "operator",
        "brace",
        "preprocessor",
        "disabled",
        "matchingText",
        "prompt",
        "input",
        "status",
        "key",
        "value",
        "delimiter", };

    /** The names of the styles every mode has, for listStyles. */
    public static List<String> getBuiltInNames() {
        return Arrays.asList(BUILT_IN_NAMES);
    }

    /** The names of the shared styles, for listStyles. */
    public static List<String> getSharedStyleNames() {
        final Set<String> names = new LinkedHashSet<>();
        for (Object[] entry : SHARED_COLORS)
            names.add((String) entry[0]);
        for (Object[] entry : SHARED_STYLES)
            names.add((String) entry[0]);
        for (String[] link : LINKS)
            if (link[0] == null)
                names.add(link[1]);
        return new ArrayList<>(names);
    }

    /**
     * The name a thing links to by default, or null. FormatTable follows it
     * for whatever the thing's own preferences leave out.
     */
    public static String getLink(String mode, String thing) {
        String fromProvider = providerLink(mode, thing);
        if (fromProvider != null)
            return fromProvider;
        String any = null;
        for (String[] link : LINKS) {
            if (!link[1].equals(thing))
                continue;
            if (link[0] == null)
                any = link[2];
            else if (link[0].equals(mode))
                return link[2];
        }
        return any;
    }

    private static Color getSharedColor(String thing, boolean dark) {
        for (Object[] entry : SHARED_COLORS)
            if (entry[0] == thing)
                return new Color((Integer) entry[dark ? 2 : 1]);
        return null;
    }

    private static int getSharedStyle(String thing) {
        for (Object[] entry : SHARED_STYLES)
            if (entry[0] == thing)
                return (Integer) entry[1];
        return -1;
    }

    /**
     * A mode's own default for a thing first -- an extension's provider,
     * then core's own branch -- then a shared style's color for the
     * background, then the colors every mode shares. Returns null if
     * mode/thing not found.
     */
    public static final Color getColor(String mode, String thing, boolean dark) {
        if (thing == null)
            return null;
        Color provider = providerColor(mode, thing, dark);
        if (provider != null)
            return provider;
        thing = thing.intern();
        if (mode != null) {
            mode = mode.intern();
            if (mode == "BinaryMode") {
                // The byte categories:
                // null dim, printable green, whitespace teal, the other
                // ASCII controls magenta, non-ASCII gold.
                if (thing == "null")
                    return new Color(dark ? 0x6c7086 : 0x9e9e9e);
                if (thing == "printable")
                    return new Color(dark ? 0x40c057 : 0x1a7f37);
                if (thing == "whitespace")
                    return new Color(dark ? 0x2bb3c0 : 0x0e7490);
                if (thing == "asciiOther")
                    return new Color(dark ? 0xc678dd : 0xa020a0);
                if (thing == "nonAscii")
                    return new Color(dark ? 0xe5c07b : 0xb8860b);
                if (thing == "offset")
                    return new Color(dark ? 0x7f848e : 0x808080);
                // Behind the byte under the caret, in both its columns.
                if (thing == "byteBackground")
                    return new Color(dark ? 0x3a4a6b : 0xbcd0ec);
            } else if (mode == "CSSMode") {
                if (thing == "selector")
                    return new Color(0, 0, 0);
                if (thing == "property")
                    return new Color(0, 0, 204);
            } else if (mode == "DiffMode") {
                if (thing == "file")
                    return new Color(0, 0, 0);
                if (thing == "header")
                    return new Color(0, 102, 0);
                if (thing == "context")
                    return new Color(0, 0, 0);
                if (thing == "inserted")
                    return new Color(153, 0, 0);
                if (thing == "deleted")
                    return new Color(0, 0, 153);
            } else if (mode == "DirectoryMode") {
                if (thing == "directory")
                    return new Color(0, 0, 0);
                if (thing == "symlink")
                    return new Color(0, 0, 255);
                if (thing == "marked")
                    return new Color(153, 0, 0);
                // As eza colors them: read yellow, write red, execute green.
                if (thing == "permissionRead")
                    return new Color(dark ? 0xe3b341 : 0x9a6700);
                if (thing == "permissionWrite")
                    return new Color(dark ? 0xff7b72 : 0xcf222e);
                if (thing == "permissionExecute")
                    return new Color(dark ? 0x3fb950 : 0x1a7f37);
                if (thing == "permissionNone")
                    return new Color(dark ? 0x6e7681 : 0x8c959f);
                if (thing == "size")
                    return new Color(dark ? 0x56d364 : 0x116329);
                if (thing == "date")
                    return new Color(dark ? 0x79c0ff : 0x0550ae);
            } else if (mode == "MarkdownMode") {
                // Below heading1, which is heading's: Primer's purple, green,
                // yellow, pink, then gray.
                if (thing == "heading2")
                    return new Color(dark ? 0xd2a8ff : 0x8250df);
                if (thing == "heading3")
                    return new Color(dark ? 0x3fb950 : 0x1a7f37);
                if (thing == "heading4")
                    return new Color(dark ? 0xe3b341 : 0x9a6700);
                if (thing == "heading5")
                    return new Color(dark ? 0xf778ba : 0xbf3989);
                if (thing == "heading6")
                    return new Color(dark ? 0x8b949e : 0x6e7781);
            } else if (mode == "HtmlMode") {
                if (thing == "tag")
                    return new Color(0, 0, 153);
                if (thing == "anchor")
                    return new Color(51, 153, 51);
                if (thing == "image")
                    return new Color(204, 102, 0);
                if (thing == "table")
                    return new Color(204, 0, 0);
                if (thing == "tableRow")
                    return new Color(153, 0, 0);
                if (thing == "tableData")
                    return new Color(153, 51, 0);
                if (thing == "comment")
                    return new Color(128, 128, 128);
                if (thing == "script")
                    return new Color(0, 0, 255);
            } else if (mode == "ListOccurrencesMode") {
                if (thing == "headerName")
                    return new Color(0, 0, 153);
                if (thing == "headerValue")
                    return new Color(0, 0, 255);
            } else if (mode == "MailboxMode") {
                if (thing == "to")
                    return new Color(0, 0, 0);
                if (thing == "flags")
                    return new Color(0, 0, 0);
                if (thing == "date")
                    return new Color(51, 51, 51);
                if (thing == "from")
                    return new Color(0, 0, 0);
                if (thing == "size")
                    return new Color(51, 51, 51);
                if (thing == "subject")
                    return new Color(51, 102, 102);
                if (thing == "flaggedTo")
                    return new Color(204, 51, 0);
                if (thing == "flaggedFlags")
                    return new Color(0, 0, 0);
                if (thing == "flaggedDate")
                    return new Color(0, 0, 0);
                if (thing == "flaggedFrom")
                    return new Color(204, 51, 0);
                if (thing == "flaggedSize")
                    return new Color(0, 0, 0);
                if (thing == "flaggedSubject")
                    return new Color(204, 51, 0);
                if (thing == "marked")
                    return new Color(153, 0, 0);
                if (thing == "deleted")
                    return new Color(153, 153, 153);
            } else if (mode == "MessageMode") {
                if (thing == "headerName")
                    return new Color(0, 0, 153);
                if (thing == "headerValue")
                    return new Color(51, 102, 102);
                if (thing == "signature")
                    return new Color(102, 102, 102);
                if (thing == "string")
                    return new Color(0, 102, 0);
                if (thing == "comment")
                    return new Color(102, 102, 102);
            } else if (mode == "WebMode") {
                if (thing == "headerValue")
                    return new Color(51, 102, 102);
            } else if (mode == "LispMode") {
                if (thing == "substitution")
                    return new Color(153, 0, 153);
                if (thing == "punctuation")
                    return new Color(102, 102, 102);
                if (thing == "parenthesis")
                    return new Color(102, 102, 102);
                if (thing == "secondaryKeyword")
                    return new Color(0, 102, 153);
            } else if (mode == "PerlMode") {
                if (thing == "scalar")
                    return new Color(51, 51, 0);
                if (thing == "list")
                    return new Color(0, 51, 51);
            } else if (mode == "PHPMode") {
                if (thing == "var")
                    return new Color(51, 51, 0);
                if (thing == "tag")
                    return new Color(0, 0, 0);
                if (thing == "attribute")
                    return new Color(0, 0, 128);
                if (thing == "equals")
                    return new Color(0, 153, 153);
            } else if (mode == "TclMode") {
                if (thing == "brace")
                    return new Color(153, 0, 51);
                if (thing == "bracket")
                    return new Color(204, 102, 0);
            } else if (mode == "VHDLMode") {
                if (thing == "type")
                    return new Color(0, 0, 255);
            } else if (mode == "PropertiesMode") {
                if (thing == "section")
                    return new Color(0, 0, 153);
            } else if (mode == "XmlMode") {
                if (thing == "attribute")
                    return new Color(0, 0, 128);
                if (thing == "equals")
                    return new Color(0, 153, 153);
                if (thing == "namespace")
                    return new Color(0, 0, 0);
                if (thing == "tag")
                    return new Color(0, 0, 0);
            } else if (mode == "StatusMode") {
                if (thing == "added")
                    return new Color(0, 153, 0);
                else if (thing == "deleted")
                    return new Color(176, 130, 130);
                else if (thing == "changed")
                    return new Color(0, 0, 255);
                else if (thing == "conflict")
                    return new Color(153, 0, 0);
                else if (thing == "unknown")
                    return new Color(180, 180, 180);
                else if (thing == "nochange")
                    return new Color(0, 0, 0);
                else if (thing == "ignored")
                    return new Color(190, 204, 204);
            }
        }

        final Color shared = getSharedColor(thing, dark);
        if (shared != null)
            return shared;

        if (thing == "text")
            return new Color(0, 0, 0);
        if (thing == "background")
            return new Color(255, 255, 224);
        if (thing == "caret")
            return new Color(255, 0, 0);
        if (thing == "verticalRule")
            return new Color(204, 204, 204);
        if (thing == "selectionBackground")
            return new Color(153, 204, 255);
        // Fainter than a selection: it shows on every caret move.
        if (thing == "matchingBracketBackground")
            return new Color(214, 228, 242);
        if (thing == "searchMatchBackground")
            return new Color(255, 221, 102);
        // Translucent: subtle behind text on any background.
        if (thing == "wordHighlightBackground")
            return new Color(128, 128, 128, 30);
        if (thing == "preprocessor")
            return new Color(255, 0, 0);
        if (thing == "comment")
            return new Color(0, 102, 0);
        if (thing == "keyword")
            return new Color(0, 0, 153);
        if (thing == "brace")
            return new Color(0, 128, 128);
        if (thing == "number")
            return new Color(153, 102, 51);
        if (thing == "currentLineBackground")
            return new Color(235, 235, 204);
        if (thing == "function")
            return new Color(0, 0, 0);
        if (thing == "string")
            return new Color(153, 51, 0);
        if (thing == "operator")
            return new Color(0, 0, 255);
        if (thing == "disabled")
            return new Color(153, 153, 153);
        if (thing == "change")
            return new Color(255, 164, 0);
        if (thing == "savedChange")
            return new Color(180, 180, 180);
        if (thing == "lineNumber")
            return new Color(153, 153, 153);
        if (thing == "gutterBorder")
            return new Color(153, 153, 153);
        if (thing == "prompt")
            return new Color(0, 0, 0);
        if (thing == "input")
            return new Color(0, 0, 255);
        if (thing == "matchingText")
            return new Color(204, 102, 0);
        if (thing == "status")
            return new Color(0, 0, 153);
        if (thing == "key")
            return new Color(0, 0, 153);
        if (thing == "value")
            return new Color(128, 0, 0);
        if (thing == "delimiter")
            return new Color(0, 153, 153);

        // Makefile mode.
        if (thing == "target")
            return new Color(0, 0, 0);

        // List Registers mode.
        if (thing == "registerPrefix")
            return new Color(0, 0, 153);
        if (thing == "registerName")
            return new Color(204, 102, 0);

        // Not found.
        return null;
    }

    // A TextStyle: Font.PLAIN is 0, Font.BOLD is 1, Font.ITALIC is 2, and
    // the other bits combine with them. Returns -1 if mode/thing not found.
    public static final int getStyle(String mode, String thing) {
        if (thing == null)
            return -1;
        int fromProvider = providerStyle(mode, thing);
        if (fromProvider >= 0)
            return fromProvider;
        thing = thing.intern();
        if (mode != null) {
            mode = mode.intern();
            if (mode == "CSSMode") {
                if (thing == "selector")
                    return Font.BOLD;
                if (thing == "property")
                    return Font.PLAIN;
            } else if (mode == "DiffMode") {
                if (thing == "file")
                    return Font.BOLD;
                if (thing == "header")
                    return Font.ITALIC;
            } else if (mode == "MailboxMode") {
                if (thing == "to")
                    return Font.BOLD;
                if (thing == "date")
                    return Font.PLAIN;
                if (thing == "from")
                    return Font.BOLD;
                if (thing == "subject")
                    return Font.BOLD;
                if (thing == "flaggedTo")
                    return Font.BOLD;
                if (thing == "flaggedFrom")
                    return Font.BOLD;
                if (thing == "flaggedSubject")
                    return Font.BOLD;
                if (thing == "marked")
                    return Font.BOLD;
            } else if (mode == "MessageMode") {
                if (thing == "headerName")
                    return Font.BOLD;
                if (thing == "headerValue")
                    return Font.BOLD;
                if (thing == "comment")
                    return Font.PLAIN;
            } else if (mode == "WebMode") {
                if (thing == "headerValue")
                    return Font.BOLD;
            } else if (mode == "ListOccurrencesMode") {
                if (thing == "headerName")
                    return Font.BOLD;
            } else if (mode == "PropertiesMode") {
                if (thing == "section")
                    return Font.BOLD;
                else if (thing == "comment")
                    return Font.ITALIC;
                else
                    return Font.PLAIN;
            } else if (mode == "DirectoryMode") {
                if (thing == "directory")
                    return Font.BOLD;
                if (thing == "marked")
                    return Font.BOLD; // A name git ignores, shown.
                if (thing == "ignored")
                    return Font.ITALIC;
            } else if (mode == "TclMode") {
                if (thing == "brace")
                    return Font.BOLD;
                if (thing == "bracket")
                    return Font.BOLD;
            } else if (mode == "XmlMode" || mode == "PHPMode") {
                if (thing == "tag")
                    return Font.BOLD;
            } else if (mode == "MakefileMode") {
                if (thing == "target")
                    return Font.BOLD;
            } else if (mode == "MarkdownMode") {
                if (thing == "codeBlock")
                    return TextStyle.ITALIC;
                if (thing == "strongEmphasis")
                    return TextStyle.BOLD | TextStyle.ITALIC;
                if (thing == "strikethrough" || thing == "cancelledText")
                    return TextStyle.STRIKETHROUGH;
                // The box, unlike the item, is not struck through.
                if (thing == "cancelled")
                    return TextStyle.PLAIN;
                // The link's blue for a quote's bar, without its underline.
                if (thing == "quoteMarker")
                    return TextStyle.PLAIN;
            } else if (mode == "StatusMode") {
                if (thing == "unknown")
                    return Font.ITALIC;
                if (thing == "ignored")
                    return Font.ITALIC;
            }
        }

        final int shared = getSharedStyle(thing);
        if (shared >= 0)
            return shared;

        if (thing == "keyword")
            return Font.BOLD;
        if (thing == "function")
            return Font.BOLD;
        if (thing == "prompt")
            return Font.BOLD;
        if (thing == "comment")
            return Font.ITALIC;
        if (thing == "matchingText")
            return Font.BOLD;
        if (thing == "status")
            return Font.ITALIC;
        if (thing == "key")
            return Font.PLAIN;
        if (thing == "delimiter")
            return Font.BOLD;

        // List Registers mode.
        if (thing == "registerPrefix")
            return Font.BOLD;
        if (thing == "registerName")
            return Font.BOLD;

        // Not found.
        return -1;
    }
}
