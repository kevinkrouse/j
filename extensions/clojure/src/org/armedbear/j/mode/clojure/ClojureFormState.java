/*
 * ClojureFormState.java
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
 * Whether a {@link ClojureForm}'s closer was found.
 *
 * <p>INCOMPLETE is ordinary editing state: an open delimiter with no
 * closer yet still owns the span through the end of the indexed text,
 * so motions and indentation see the form the user is typing. ERROR
 * means a closer was found but it does not match the opener
 * ({@code (foo]}); the form still spans what it covered, and the
 * mismatch is reported rather than thrown.
 */
public enum ClojureFormState {
    /** Open and closed delimiters match. */
    COMPLETE,
    /** Opened, no closer before the end of input; still editable. */
    INCOMPLETE,
    /** Closed by the wrong delimiter; the span is kept as read. */
    ERROR
}
