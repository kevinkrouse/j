/*
 * ClojureTokenRole.java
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
 * What a {@link ClojureToken} is, lexically or as a reader prefix. The
 * reader never evaluates what it recognizes: a TAG or READER_CONDITION
 * token records the prefix's source span, not the tag's meaning.
 */
public enum ClojureTokenRole {
    /** Space, tabs, newlines, and commas: commas are whitespace in Clojure. */
    WHITESPACE,
    /** A {@code ;} comment through the end of the line. */
    COMMENT,

    /** One of {@code ( [ {} #{}}, with {@link ClojureToken#delimiter()}. */
    OPEN,
    /** One of {@code ) ] }}, with {@link ClojureToken#delimiter()}. */
    CLOSE,

    SYMBOL,
    QUALIFIED_SYMBOL,
    /** {@code :kw}, {@code :ns/kw}, {@code ::kw}, {@code ::ns/kw}. */
    KEYWORD,
    STRING,
    /** A {@code #"regex"} literal; the token spans the {@code #} too. */
    REGEX,
    /**
     * A character literal: complete ({@code \a}, {@code \newline},
     * {@code \u00e9}, {@code \o101}) or provisional (an incomplete
     * prefix such as {@code \ne}); see {@link ClojureToken#state()}.
     */
    CHARACTER,
    NUMBER,
    BOOLEAN,
    NIL,
    /** An anonymous-function argument: {@code %}, {@code %&}, {@code %1}. */
    ARG,

    QUOTE,
    SYNTAX_QUOTE,
    UNQUOTE,
    UNQUOTE_SPLICING,
    DEREF,
    METADATA,
    VAR_QUOTE,
    DISCARD,
    /** The {@code #} of an anonymous-function literal, {@code #( ... )}. */
    ANONYMOUS_FUNCTION,
    /** The {@code #} of a set literal, {@code #{ ... }}. */
    SET_LITERAL,
    /** A tagged literal prefix: {@code #uuid}, {@code #js}, any tag. */
    TAG,
    /** {@code #?} before its list. */
    READER_CONDITION,
    /** {@code #?@} before its list. */
    READER_CONDITION_SPLICE,
    /** {@code #:ns} before its map. */
    NAMESPACED_MAP,
    /** {@code #::} or {@code #::alias} before its map. */
    AUTO_NAMESPACED_MAP,
    /** A token that begins with {@code #} but dispatches to nothing. */
    INVALID;

    /** Whether this role is a reader prefix that takes an operand. */
    public boolean isPrefix() {
        switch (this) {
            case QUOTE:
            case SYNTAX_QUOTE:
            case UNQUOTE:
            case UNQUOTE_SPLICING:
            case DEREF:
            case METADATA:
            case VAR_QUOTE:
            case DISCARD:
            case ANONYMOUS_FUNCTION:
            case TAG:
            case READER_CONDITION:
            case READER_CONDITION_SPLICE:
            case NAMESPACED_MAP:
            case AUTO_NAMESPACED_MAP:
                return true;
            default:
                return false;
        }
    }

    /** Whether this role is trivia: whitespace or a comment. */
    public boolean isTrivia() {
        return this == WHITESPACE || this == COMMENT;
    }
}
