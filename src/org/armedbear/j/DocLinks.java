/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * Follows a link in documentation (DocPane's, a documentation buffer's):
 * <ul>
 * <li>javadoc:PATH#ANCHOR, a JDK page: its class or member summarized in
 *     place, or the page itself in a web buffer;
 * <li>an online javadoc URL: the local page for it when there is one, as
 *     above, else the browser;
 * <li>other http:, https: and mailto: links: the browser;
 * <li>anything else, as clj:map: the mode's (Mode.getLinkedDocumentation).
 * </ul>
 */
public final class DocLinks {
    private DocLinks() {}

    /**
     * @param summaries whether a JDK class page is shown in place as a
     *     summary, as a popup does, rather than opened whole
     * @param show takes Markdown to show in place of the current documentation
     * @param leave called before something is shown elsewhere, as a popup closes
     */
    public static void follow(Editor editor, String target, boolean summaries, Consumer<String> show,
            Runnable leave, CancellationToken token) {
        if (target.startsWith("http://") || target.startsWith("https://")) {
            String local = JdkDocs.localTarget(target);
            if (local == null) {
                leave.run();
                BrowseFile.openUrl(target);
                editor.status("Opening " + target);
                return;
            }
            target = local;
        }
        if (target.startsWith("javadoc:")) {
            javadoc(editor, target.substring(8), summaries, show, leave, token);
            return;
        }
        CompletionStage<String> stage = editor.getMode().getLinkedDocumentation(editor, target, token);
        if (stage == null) {
            if (target.matches("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")) {
                leave.run();
                BrowseFile.openUrl(target);
            } else
                editor.status("No documentation for " + target);
            return;
        }
        stage.whenComplete((markdown, failure) -> SwingUtilities.invokeLater(() -> {
            if (token.isCancelled())
                return;
            Throwable cause = failure;
            while (cause instanceof CompletionException && cause.getCause() != null)
                cause = cause.getCause();
            if (cause instanceof java.util.concurrent.CancellationException)
                return;
            if (cause != null)
                editor.status(cause.getMessage() == null ? "Documentation lookup failed" : cause.getMessage());
            else if (markdown != null)
                show.accept(markdown);
        }));
    }

    private static void javadoc(Editor editor, String location, boolean summaries, Consumer<String> show,
            Runnable leave, CancellationToken token) {
        int hash = location.indexOf('#');
        File page = File.getInstance(decodeField(hash < 0 ? location : location.substring(0, hash)));
        String anchor = hash < 0 ? null : decodeField(location.substring(hash + 1));
        if (page == null || !page.isFile()) {
            String url = page == null ? null : JdkDocs.online(page, anchor);
            if (url == null) {
                editor.status("No such page: " + (page == null ? location : page.canonicalPath()));
                return;
            }
            leave.run();
            BrowseFile.openUrl(url);
            editor.status("Opening " + url);
            return;
        }
        if (!summaries || JdkDocs.classNameOf(page) == null) {
            leave.run();
            JDKHelp.show(editor, page, anchor);
            return;
        }
        // The overload the anchor names, else any of that name, else the class.
        String member = anchor == null || anchor.isEmpty() ? null : anchor;
        String name = member != null && member.indexOf('(') > 0 ? member.substring(0, member.indexOf('(')) : null;
        CompletableFuture.supplyAsync(() -> {
            String markdown = member == null ? null : JdkDocs.markdown(page, member);
            if (markdown == null && name != null)
                markdown = JdkDocs.markdown(page, name);
            return markdown != null ? markdown : JdkDocs.markdown(page, null);
        }).whenComplete((markdown, failure) -> SwingUtilities.invokeLater(() -> {
            if (token.isCancelled())
                return;
            if (markdown != null) {
                show.accept(markdown);
            } else {
                leave.run();
                JDKHelp.show(editor, page, anchor);
            }
        }));
    }

    /**
     * A field of a documentation link target, as clj:SYMBOL#NAMESPACE or
     * javadoc:PATH#ANCHOR, with %, space, # and parens percent-encoded: the
     * target is one Markdown link destination, split at its raw #.
     */
    public static String encodeField(String field) {
        StringBuilder out = new StringBuilder(field.length());
        for (int i = 0; i < field.length(); i++) {
            char c = field.charAt(i);
            if (c == '%' || c == ' ' || c == '#' || c == '(' || c == ')')
                out.append('%').append(String.format("%02X", (int) c));
            else
                out.append(c);
        }
        return out.toString();
    }

    /** A percent-encoded field as it reads; '+' stays a plus, and a malformed escape stays as it is. */
    public static String decodeField(String field) {
        try {
            return java.net.URLDecoder.decode(field.replace("+", "%2B"), java.nio.charset.StandardCharsets.UTF_8);
        }
        catch (IllegalArgumentException e) {
            return field;
        }
    }
}
