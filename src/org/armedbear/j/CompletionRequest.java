/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import java.util.Map;
import java.util.Objects;

/** Immutable source and context captured on the EDT; offsets are Java string offsets. */
public record CompletionRequest(String source, long revision, int caretOffset, String prefix,
        Map<String, String> context) {
    public CompletionRequest {
        Objects.requireNonNull(source);
        Objects.requireNonNull(prefix);
        context = Map.copyOf(context);
        if (caretOffset < prefix.length()
                || caretOffset > source.length()
                || !source.substring(caretOffset - prefix.length(), caretOffset).equals(prefix))
            throw new IllegalArgumentException("prefix must immediately precede caretOffset");
    }
}
