/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import java.util.Objects;
import javax.swing.Icon;
import org.armedbear.j.util.Icons;

/**
 * One prefix replacement. The popup shows kind as the sidebar's structure
 * icon and source, such as "buffer", dimmed at the right.
 */
public record CompletionCandidate(String text, Kind kind, String source) {
    /** What a candidate names, drawn with the sidebar tag icons. */
    public enum Kind {
        NONE(null, null),
        METHOD("method", null),
        STATIC_METHOD("method", "static"),
        FIELD("field", null),
        STATIC_FIELD("field", "static"),
        CLASS("class", null),
        INTERFACE("interface", null),
        // The Clojure sidebar draws an ns as a class.
        NAMESPACE("class", null);

        private final String base;
        private final String badge;

        Kind(String base, String badge) {
            this.base = base;
            this.badge = badge;
        }

        public Icon icon() {
            return base == null ? null : Icons.getBadgedIcon(base, badge);
        }
    }

    public CompletionCandidate {
        Objects.requireNonNull(text);
        kind = kind == null ? Kind.NONE : kind;
        source = source == null ? "" : source;
        if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0)
            throw new IllegalArgumentException("completion text must occupy one line");
    }

    public CompletionCandidate(String text) {
        this(text, Kind.NONE, "");
    }
}
