/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.armedbear.j.Buffer;
import org.armedbear.j.Position;
import org.armedbear.j.mode.clojure.ClojureCompletionCapture;
import org.armedbear.j.mode.clojure.ClojureIndex;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureReader;

/** Capture on the EDT; build a missing reader snapshot only on the worker. */
record ClojureToolingInput(ClojureIndex cached, String text, int offset, Map<String, String> context) {
    ClojureIndex index() {
        return cached != null ? cached : ClojureReader.parse(text);
    }

    static ClojureToolingInput capture(Buffer buffer, Position caret, Consumer<String> notice) {
        if (buffer instanceof ClojureReplBuffer repl) {
            var prompt = repl.promptLine();
            if (prompt != null && repl.inputMode() == ClojureReplBuffer.InputMode.CODE
                    && (caret.getLine() != prompt || caret.getOffset() >= repl.promptOrigin())) {
                int offset = caret.getOffset() - repl.promptOrigin();
                for (var line = prompt; line != null; line = line.next()) {
                    if (line == caret.getLine()) {
                        var view = repl.cachedSourceView();
                        return new ClojureToolingInput(view == null ? null : view.index(),
                                view == null ? repl.currentInputSource() : null, offset, ClojureCompletionContext.replContext(repl));
                    }
                    offset += line.length() + 1;
                }
            }
            return unavailable(notice, "Documentation is available only in live REPL code");
        }
        if (!(buffer.getMode() instanceof ClojureMode))
            return unavailable(notice, "cljDoc requires Clojure source or live REPL code");
        var file = buffer.getFile();
        if (file == null || file.isRemote() || file.getName().toLowerCase(Locale.ROOT).endsWith(".cljs"))
            return unavailable(notice, "Runtime documentation requires a local JVM Clojure source file");
        var context = ClojureCompletionContext.sourceContext(file.canonicalPath());
        if (context.isEmpty())
            return unavailable(notice, "Documentation requires a connected Clojure session");
        var cached = ClojureCompletionCapture.currentIndex(buffer);
        return new ClojureToolingInput(cached, cached == null ? buffer.getText() : null, buffer.getAbsoluteOffset(caret), context);
    }

    private static ClojureToolingInput unavailable(Consumer<String> notice, String message) {
        if (notice != null)
            notice.accept(message);
        return null;
    }
}
