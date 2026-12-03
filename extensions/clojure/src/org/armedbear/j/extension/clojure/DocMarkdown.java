/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.armedbear.j.DocLinks;

/**
 * The Markdown the Clojure documentation providers write, as DocPane and
 * ClojureDocBuffer show and follow it: Clojure fences, prose whose Clojure
 * keywords and code spans are Clojure code, qualified symbols as clj: links,
 * and clj: targets whose fields are percent-encoded so #, %, space and
 * parens survive the split at the raw #.
 */
final class DocMarkdown {
    private DocMarkdown() {}

    // A Clojure keyword in prose, as :encoding or ::ns/keyword: not inside a
    // word, a URL or a qualified name.
    private static final Pattern KEYWORD =
            Pattern.compile("(?<![\\w.:/])::?[\\w*+!?<>=&%.-]+(?:/[\\w*+!?<>=&%.-]+)?");
    // A namespace-qualified symbol in prose, as clojure.java.io/reader; the
    // namespace has a dot, so "and/or" stays prose.
    private static final Pattern QUALIFIED = Pattern.compile(
            "(?<![\\w.*+!?<>=:/'-])[A-Za-z][\\w*+!?<>=-]*(?:\\.[\\w*+!?<>=-]+)+/[\\w*+!?<>=.-]*[\\w*+!?<>=-]");
    private static final String SPECIAL = "\\`*_[]<>#|~";

    /** code as a Clojure fence, longer than any backtick run inside it. */
    static String fence(String code) {
        int longest = 0, run = 0;
        for (int i = 0; i < code.length(); i++) {
            run = code.charAt(i) == '`' ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        String ticks = "`".repeat(Math.max(3, longest + 1));
        return ticks + "clojure\n" + code.strip() + "\n" + ticks;
    }

    /** text, shown as it reads, as a Markdown link to target. */
    static String link(String text, String target) {
        return "[" + escape(text) + "](" + target + ")";
    }

    /**
     * The clj: link target for symbol: a qualified name as itself, an
     * unqualified one with its namespace after #, as clj:map#clojure.core.
     */
    static String symbolLink(String symbol, String namespace) {
        if (symbol.indexOf('/') > 0 || namespace == null || namespace.isEmpty())
            return "clj:" + DocLinks.encodeField(symbol);
        return "clj:" + DocLinks.encodeField(symbol) + "#" + DocLinks.encodeField(namespace);
    }

    /** Plain text with Markdown's special characters escaped, so it shows as it reads. */
    static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (SPECIAL.indexOf(c) >= 0)
                out.append('\\');
            out.append(c);
        }
        return out.toString();
    }

    /**
     * A docstring as Markdown. Its continuation lines lose the indentation
     * the docstring's source gave them; lines indented further are Clojure
     * code. In the prose, backtick spans and keywords are Clojure code,
     * qualified symbols link to their documentation and the rest shows as it
     * reads.
     */
    static String docstring(String doc) {
        List<String> lines = List.of(doc.strip().split("\r?\n", -1));
        int indent = Integer.MAX_VALUE;
        for (int i = 1; i < lines.size(); i++)
            if (!lines.get(i).isBlank())
                indent = Math.min(indent, leading(lines.get(i)));
        StringBuilder out = new StringBuilder();
        List<String> code = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            String line = i == 0 || raw.isBlank() ? raw.strip() : raw.substring(Math.min(indent, raw.length()));
            boolean indented = i > 0 && !line.isBlank() && line.startsWith("  ");
            if (indented || !code.isEmpty() && line.isBlank() && nextIndented(lines, i, indent)) {
                code.add(line);
                continue;
            }
            if (!code.isEmpty()) {
                appendBlock(out, fence(String.join("\n", code).stripIndent()));
                code.clear();
            }
            if (out.length() > 0 && !endsWithBlankLine(out))
                out.append('\n');
            out.append(inline(line));
        }
        if (!code.isEmpty())
            appendBlock(out, fence(String.join("\n", code).stripIndent()));
        return out.toString().strip();
    }

    private static int leading(String line) {
        return line.length() - line.stripLeading().length();
    }

    private static boolean nextIndented(List<String> lines, int i, int indent) {
        for (int j = i + 1; j < lines.size(); j++)
            if (!lines.get(j).isBlank())
                return leading(lines.get(j)) >= indent + 2;
        return false;
    }

    private static void appendBlock(StringBuilder out, String block) {
        while (out.length() > 0 && out.charAt(out.length() - 1) == '\n')
            out.setLength(out.length() - 1);
        if (out.length() > 0)
            out.append("\n\n");
        out.append(block).append("\n\n");
    }

    private static boolean endsWithBlankLine(StringBuilder out) {
        int n = out.length();
        return n >= 2 && out.charAt(n - 1) == '\n' && out.charAt(n - 2) == '\n';
    }

    // One prose line of plain text.
    private static String inline(String line) {
        StringBuilder out = new StringBuilder();
        Matcher keyword = KEYWORD.matcher(line).useTransparentBounds(true);
        Matcher qualified = QUALIFIED.matcher(line).useTransparentBounds(true);
        int i = 0;
        while (i < line.length()) {
            char c = line.charAt(i);
            if (c == '`') {
                int close = line.indexOf('`', i + 1);
                if (close > i + 1) {
                    out.append(line, i, close + 1).append("{.clojure}");
                    i = close + 1;
                    continue;
                }
            }
            if (c == ':' && keyword.region(i, line.length()).lookingAt()) {
                i = keywordSpan(out, keyword);
                continue;
            }
            if (Character.isLetter(c) && qualified.region(i, line.length()).lookingAt()) {
                out.append(link(qualified.group(), symbolLink(qualified.group(), null)));
                i = qualified.end();
                continue;
            }
            if (SPECIAL.indexOf(c) >= 0)
                out.append('\\');
            out.append(c);
            i++;
        }
        return out.toString();
    }

    // A keyword as a Clojure code span, without the sentence's punctuation
    // after it; returns where the span ends.
    private static int keywordSpan(StringBuilder out, Matcher keyword) {
        String match = keyword.group();
        int stop = match.length();
        while (stop > 1 && ".,;:".indexOf(match.charAt(stop - 1)) >= 0)
            stop--;
        out.append('`').append(match, 0, stop).append("`{.clojure}");
        return keyword.start() + stop;
    }

    /**
     * Markdown written by people, as a clojuredocs.org note: its Clojure
     * keywords, outside code, become Clojure code spans.
     */
    static String prose(String markdown) {
        String[] lines = markdown.split("\r?\n", -1);
        StringBuilder out = new StringBuilder();
        String fence = null;
        for (int i = 0; i < lines.length; i++) {
            if (i > 0)
                out.append('\n');
            String line = lines[i];
            String trimmed = line.stripLeading();
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                String run = trimmed.substring(0, 3);
                if (fence == null)
                    fence = run;
                else if (run.equals(fence))
                    fence = null;
                out.append(line);
            } else
                out.append(fence != null ? line : keywords(line));
        }
        return out.toString();
    }

    // One Markdown line, its keywords outside code spans as code spans.
    private static String keywords(String line) {
        Matcher keyword = KEYWORD.matcher(line);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (keyword.find()) {
            if (keyword.start() < last || insideCode(line, keyword.start()))
                continue;
            out.append(line, last, keyword.start());
            last = keywordSpan(out, keyword);
        }
        return out.append(line.substring(last)).toString();
    }

    // Whether index in line falls inside a `code` span.
    private static boolean insideCode(String line, int index) {
        int ticks = 0;
        for (int i = line.indexOf('`'); i >= 0 && i < index; i = line.indexOf('`', i + 1))
            ticks++;
        return ticks % 2 != 0;
    }
}
