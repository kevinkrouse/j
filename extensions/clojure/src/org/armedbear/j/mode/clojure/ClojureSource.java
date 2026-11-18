/*
 * ClojureSource.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j.mode.clojure;

/**
 * Immutable UTF-16 source snapshot, captured with its revision under the buffer's
 * read lock. Reader results never retain live Buffer or Line objects.
 */
public final class ClojureSource {
    private final String text;
    private final int begin;
    private final int end;
    private final long revision;

    /** Revision is zero for sources not captured from a buffer. */
    public ClojureSource(String text, long revision) {
        this(text, 0, text.length(), revision);
    }

    private ClojureSource(String text, int begin, int end, long revision) {
        this.text = text;
        this.begin = begin;
        this.end = end;
        this.revision = revision;
    }

    ClojureSource slice(int start, int finish) {
        java.util.Objects.checkFromToIndex(start, finish, length());
        return new ClojureSource(text, begin + start, begin + finish, revision);
    }

    public static ClojureSource of(String text) {
        return new ClojureSource(text, 0);
    }

    public int length() {
        return end - begin;
    }

    public char charAt(int index) {
        return text.charAt(begin + java.util.Objects.checkIndex(index, length()));
    }

    /** Copies the slice; use {@link #contentEquals} for allocation-free comparison. */
    public String text(int start, int end) {
        java.util.Objects.checkFromToIndex(start, end, length());
        return text.substring(begin + start, begin + end);
    }

    /** Whether {@code [start, end)} equals {@code other}, without copying. */
    public boolean contentEquals(int start, int end, String other) {
        if (end - start != other.length())
            return false;
        return regionMatches(start, other, 0, other.length());
    }

    boolean regionMatches(int start, String other, int otherStart, int count) {
        return start >= 0 && count >= 0 && start <= length() - count
                && text.regionMatches(begin + start, other, otherStart, count);
    }

    StringBuilder appendTo(StringBuilder builder, int start, int finish) {
        java.util.Objects.checkFromToIndex(start, finish, length());
        return builder.append(text, begin + start, begin + finish);
    }

    /** The revision this snapshot was taken at; 0 when not buffer-backed. */
    public long revision() {
        return revision;
    }

    public String text() {
        return text(0, length());
    }
}
