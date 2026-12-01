/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import java.util.Locale;
import java.util.Map;
import org.armedbear.j.Buffer;
import org.armedbear.j.CompletionRequest;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.Line;
import org.armedbear.j.extension.clojure.ClojureCompletionContext;

/** Capture a prefix and its governing namespace from the formatter-owned reader snapshot. */
public final class ClojureCompletionCapture {
    private ClojureCompletionCapture() {
    }

    static CompletionRequest source(Editor editor) {
        Buffer buffer = editor.getBuffer();
        if (editor.getDot() == null || editor.getMark() != null || buffer.isBusy() || buffer.isReadOnly()
                || !buffer.getEditInputPolicy().allowsAssists())
            return null;
        CompletionRequest[] captured = new CompletionRequest[1];
        buffer.withReadLock(() -> {
            Line line = editor.getDotLine();
            if (line == null)
                return;
            int caret = editor.getDotOffset();
            if (caret > line.length() || editor.getDisplay().getAbsoluteCaretCol() != buffer.getCol(line, caret))
                return;
            String text = buffer.getText();
            long revision = buffer.getTextRevision();
            int absolute = buffer.getAbsoluteOffset(editor.getDot());
            ClojureIndex index = currentIndex(buffer);
            // A cold formatter must not make completion build a full reader index on the EDT.
            // The worker validates a provisional prefix against the entire immutable source.
            String prefix = index == null ? provisionalPrefix(line.getText(), caret) : prefix(index, absolute);
            if (prefix.isEmpty())
                return;
            Map<String, String> context = Map.of();
            File file = buffer.getFile();
            if (file != null && !file.isRemote() && !isClojureScript(file))
                context = ClojureCompletionContext.sourceContext(file.canonicalPath());
            captured[0] = new CompletionRequest(text, revision, absolute, prefix, context);
        });
        return captured[0];
    }

    private static String provisionalPrefix(String line, int caret) {
        int start = caret;
        while (start > 0 && !ClojureLexicon.isTerminating(line.charAt(start - 1)))
            --start;
        if (start == caret)
            return "";
        // Quotes and dispatch macros can precede a symbol without whitespace.
        // Skip only known reader prefixes; the worker checks the exact token and discard state.
        while (start < caret) {
            if (line.charAt(start) == '\'')
                ++start;
            else if (start + 1 < caret && line.charAt(start) == '#'
                    && (line.charAt(start + 1) == '\'' || line.charAt(start + 1) == '_'))
                start += 2;
            else
                break;
        }
        return line.substring(start, caret);
    }

    /** A warm, revision-checked snapshot; never builds an index on the calling thread. */
    public static ClojureIndex currentIndex(Buffer buffer) {
        if (!(buffer.getFormatter() instanceof ClojureFormatter formatter))
            return null;
        var provider = formatter.existingIndexProvider();
        ClojureIndexProvider.Snapshot snapshot = provider == null ? null : provider.currentSnapshot();
        return snapshot == null ? null : snapshot.index();
    }

    private static boolean isClojureScript(File file) {
        if (file == null || file.getName() == null)
            return false;
        return file.getName().toLowerCase(Locale.ROOT).endsWith(".cljs");
    }

    public static String prefix(ClojureIndex index, int caret) {
        ClojureToken token = caret <= 0 ? null : index.tokenAt(caret - 1);
        if (token == null || token.isDiscarded())
            return "";
        for (ClojureForm form = index.formAt(caret - 1); form != null; form = form.parent())
            if (form.isDiscarded())
                return "";
        if (token.isInvalid()) {
            // `str/` before a closer or newline is invalid *as a finished datum*.
            // At its right edge completion can still supply the missing member.
            var source = index.source();
            int start = token.start();
            if (token.role() != ClojureTokenRole.INVALID || caret != token.end() || source.charAt(caret - 1) != '/'
                    || source.charAt(start) == ':' || source.charAt(start) == '#')
                return "";
            var lex = ClojureLexicon.of(source);
            return !lex.isDigitLed(start, caret) && !lex.isQualified(start, caret) && lex.awaitsName(start, caret, false)
                    ? source.text(start, caret) : "";
        }
        return switch (token.role()) {
            case SYMBOL, QUALIFIED_SYMBOL, KEYWORD -> index.source().text(token.start(), caret);
            default -> "";
        };
    }
}
