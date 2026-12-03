/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.concurrent.CancellationException;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.Constants;
import org.armedbear.j.DocLinks;
import org.armedbear.j.Editor;
import org.armedbear.j.FollowLink;
import org.armedbear.j.JDKHelp;
import org.armedbear.j.KeyMap;
import org.armedbear.j.Line;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.TextLink;
import org.armedbear.j.mode.clojure.ClojureIndex;
import org.armedbear.j.mode.clojure.ClojureReader;
import org.armedbear.j.mode.clojure.ClojureTokenRole;
import org.armedbear.j.mode.markdown.MarkdownFormatter;
import org.armedbear.j.mode.markdown.MarkdownMode;

/** Read-only Markdown help. Lookups in examples use the documented var's namespace, not the REPL prompt. */
final class ClojureDocBuffer extends Buffer {
    private static final java.util.regex.Pattern CLOJURE_FENCE =
            java.util.regex.Pattern.compile(" {0,3}(?:`{3,}|~{3,})\\s*(?:clj|clojure)\\s*");
    private final ClojureCompletionContext.Target route;
    private final String namespace;
    private final KeyMap keys;
    private CancellationToken.Source following;
    private Line firstCodeLine;
    private ClojureIndex code;
    private int[] lineStarts;

    ClojureDocBuffer(Buffer parent, ClojureCompletionContext.Target route, ClojureDocumentation.Described doc) {
        // The namespace it was looked up in stays its own: a later in-ns at
        // the REPL doesn't make its links stale, a reconnect does.
        this.route = new ClojureCompletionContext.Target(route.project(), route.session(), route.namespace(),
                route.toolingId(), false);
        int slash = doc.name() == null ? -1 : doc.name().indexOf('/');
        namespace = slash <= 0 ? route.namespace() : doc.name().substring(0, slash);
        type = TYPE_OUTPUT;
        supportsUndo = false;
        readOnly = true;
        setTransient(true);
        setParentBuffer(parent);
        setTitle("Clojure Documentation");
        setMode(MarkdownMode.getMode());
        setProperty(Property.SHOW_LINE_NUMBERS, false);
        setProperty(Property.VERTICAL_RULE, 0);
        lineSeparator = "\n";
        setInitialized(true);
        setText(doc.text());
        keys = super.getKeyMapForMode().copy();
        // A click moves the caret, as anywhere; on a link it follows it too, as a web page's does.
        // The link is the one at the caret the click set: with the caret in it, a link's markup
        // shows, so mapping the point again would land elsewhere on the line.
        keys.mapKey(Constants.VK_MOUSE_1, 0, "clojureDocClick", () -> {
            Editor editor = Editor.currentEditor();
            editor.mouseMoveDotToPoint();
            TextLink link = editor.getDot() == null ? null : getLinkAt(editor, editor.getDot());
            if (link != null && link.getTarget() != null)
                FollowLink.follow(editor, link.getTarget());
        });
    }

    @Override
    public String getFileNameForDisplay() { return title; }

    @Override
    public KeyMap getKeyMapForMode() { return keys; }

    @Override
    public TextLink getLinkAt(Editor editor, Position pos) {
        TextLink markup = super.getLinkAt(editor, pos);
        if (markup != null)
            return markup;
        // Inside a Clojure fence, brackets and strings are code rather than Markdown links.
        Line line = pos.getLine();
        int row = firstCodeLine == null ? -1 : line.lineNumber() - firstCodeLine.lineNumber();
        if (row < 0 || row >= lineStarts.length) {
            Line[] fence = MarkdownFormatter.fenceBlock(line);
            if (fence == null || line == fence[0] || line == fence[1]
                    || !CLOJURE_FENCE.matcher(fence[0].getText()).matches())
                return null;
            Line first = fence[0].next();
            StringBuilder source = new StringBuilder();
            lineStarts = new int[fence[1].lineNumber() - first.lineNumber()];
            for (Line l = first; l != fence[1]; l = l.next()) {
                lineStarts[l.lineNumber() - first.lineNumber()] = source.length();
                source.append(l.getText()).append('\n');
            }
            code = ClojureReader.parse(source.toString());
            firstCodeLine = first;
            row = line.lineNumber() - first.lineNumber();
        }
        int start = lineStarts[row];
        var symbol = code.tokenAt(start + pos.getOffset());
        if (symbol == null || symbol.isInvalid() || symbol.isDiscarded()
                || symbol.role() != ClojureTokenRole.SYMBOL && symbol.role() != ClojureTokenRole.QUALIFIED_SYMBOL)
            return null;
        return new TextLink(ClojureDocs.symbolLink(symbol.text(), namespace), symbol.start() - start, symbol.end() - start);
    }

    @Override
    public boolean follow(Editor editor, String link) {
        if (following != null)
            following.cancel();
        var token = new CancellationToken.Source();
        following = token;
        if (link.startsWith("clj:")) {
            ClojureDocumentation.linked(route, link, true, token).whenComplete((doc, failure) -> SwingUtilities.invokeLater(() -> {
                if (token.isCancelled() || editor.getBuffer() != this || editor != Editor.currentEditor())
                    return;
                Throwable cause = ClojureDocumentation.unwrap(failure);
                if (cause != null) {
                    if (!(cause instanceof CancellationException))
                        editor.status(cause.getMessage());
                } else if (doc.javadoc() != null) {
                    JDKHelp.show(editor, doc.javadoc(), doc.anchor());
                } else {
                    editor.show(new ClojureDocBuffer(getParentBuffer(), route, doc));
                }
            }));
            return true;
        }
        if (link.startsWith("javadoc:") || link.startsWith("https://") || link.startsWith("http://")) {
            DocLinks.follow(editor, link, false, unused -> {}, () -> {}, token);
            return true;
        }
        return false;
    }
}
