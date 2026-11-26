/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.Locale;
import java.util.Optional;

/**
 * The evaluator dialect a session is known to run: plain JVM Clojure,
 * ClojureScript, or unknown because a switch-capable session's verification
 * was invalidated and nothing has re-verified it.
 */
public enum Dialect {
    CLJ,
    CLJS,
    UNKNOWN;

    /** The lowercase label shown in prompts, status lines and events. */
    public String label() {
        return switch (this) {
            case CLJ -> "clj";
            case CLJS -> "cljs";
            case UNKNOWN -> "unknown";
        };
    }

    /** Parses a user-supplied dialect; only clj and cljs are declarable. */
    public static Optional<Dialect> parse(String text) {
        if (text == null)
            return Optional.empty();
        return switch (text.trim().toLowerCase(Locale.ROOT)) {
            case "clj" -> Optional.of(CLJ);
            case "cljs" -> Optional.of(CLJS);
            default -> Optional.empty();
        };
    }
}
