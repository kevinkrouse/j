/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import java.util.Objects;

/** One prefix replacement, with optional presentation detail. */
public record CompletionCandidate(String text, String detail) {
    public CompletionCandidate {
        Objects.requireNonNull(text);
        detail = detail == null ? "" : detail;
        if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0)
            throw new IllegalArgumentException("completion text must occupy one line");
    }

    public CompletionCandidate(String text) {
        this(text, "");
    }

    @Override
    public String toString() {
        return detail.isEmpty() ? text : text + "    " + detail;
    }
}
