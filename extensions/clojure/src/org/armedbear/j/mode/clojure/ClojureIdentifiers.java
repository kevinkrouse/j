/*
 * ClojureIdentifiers.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License as
 * published by the Free Software Foundation; either version 2 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */
package org.armedbear.j.mode.clojure;

import org.armedbear.j.Line;
import org.armedbear.j.Position;

/** Reader spans keep CL-style colon rules and literal fragments out of lookup. */
final class ClojureIdentifiers {
    private ClojureIdentifiers() {
    }

    static String identifier(Line line, int offset) {
        if (line == null)
            return null;
        String text = line.getText();
        ClojureLineScanner.Span span = spanAt(text, line.flags(), offset);
        return span == null ? null : text.substring(span.start(), span.end());
    }

    static Position start(Line line, int offset) {
        if (line == null)
            return null;
        ClojureLineScanner.Span span = spanAt(line.getText(), line.flags(), offset);
        return span == null ? null : new Position(line, span.start());
    }

    /** The start of the symbol at offset, which the runtime can resolve: not a keyword or %arg. */
    static Position symbolStart(Line line, int offset) {
        if (line == null)
            return null;
        ClojureLineScanner.Span span = spanAt(line.getText(), line.flags(), offset);
        return span == null || span.role() != ClojureTokenRole.SYMBOL && span.role() != ClojureTokenRole.QUALIFIED_SYMBOL
                ? null : new Position(line, span.start());
    }

    static String nearbyIdentifier(Line line, int offset) {
        if (line == null)
            return null;
        String text = line.getText();
        if (offset < 0 || offset > text.length())
            return null;
        ClojureLineScanner.Span selected = null;
        for (ClojureLineScanner.Span span : ClojureLineScanner.scan(text, line.flags()).spans()) {
            if (!isIdentifier(span))
                continue;
            if (span.start() <= offset) {
                selected = span;
                if (offset < span.end())
                    break;
            } else {
                if (selected == null)
                    selected = span;
                break;
            }
        }
        return selected == null ? null : text.substring(selected.start(), selected.end());
    }

    private static ClojureLineScanner.Span spanAt(String text, int flags, int offset) {
        if (offset < 0 || offset >= text.length())
            return null;
        for (ClojureLineScanner.Span span : ClojureLineScanner.scan(text, flags).spans()) {
            if (span.start() <= offset && offset < span.end())
                return isIdentifier(span) ? span : null;
        }
        return null;
    }

    private static boolean isIdentifier(ClojureLineScanner.Span span) {
        return span.state() != ClojureTokenState.INVALID && switch (span.role()) {
            case SYMBOL, QUALIFIED_SYMBOL, KEYWORD, ARG -> true;
            default -> false;
        };
    }
}
