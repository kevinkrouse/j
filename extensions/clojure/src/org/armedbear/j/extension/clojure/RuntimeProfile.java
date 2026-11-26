/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.Locale;
import java.util.Optional;

/** User-provided classification for an nREPL endpoint. */
public enum RuntimeProfile {
    AUTO, CLJ, SWITCH_CAPABLE;

    public static Optional<RuntimeProfile> parse(String text) {
        if (text == null)
            return Optional.empty();
        return switch (text.trim().toLowerCase(Locale.ROOT)) {
            case "auto" -> Optional.of(AUTO);
            case "clj" -> Optional.of(CLJ);
            case "switch-capable" -> Optional.of(SWITCH_CAPABLE);
            default -> Optional.empty();
        };
    }
}
