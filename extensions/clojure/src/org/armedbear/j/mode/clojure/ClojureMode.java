/*
 * ClojureMode.java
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
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */

package org.armedbear.j.mode.clojure;

import static org.armedbear.j.Constants.*;

import java.awt.event.KeyEvent;
import org.armedbear.j.AbstractMode;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.Formatter;
import org.armedbear.j.KeyMap;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Mode;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.SyntaxIterator;

public final class ClojureMode extends AbstractMode implements Mode {
    public static final String NAME = "Clojure";

    private static final String SYMBOL_PUNCTUATION = "*+!-_?<>=$%&./:#'";

    private ClojureMode(int id) {
        super(id, NAME);
        setProperty(Property.INDENT_SIZE, 2);
        setProperty(Property.HIGHLIGHT_BRACKETS, true);
        setProperty(Property.RAINBOW_DELIMITERS, true);
    }

    public static ClojureMode create(int id) {
        return new ClojureMode(id);
    }

    public static ClojureMode getMode() {
        return Editor.getModeList().getModeFromModeName(NAME) instanceof ClojureMode mode ? mode : null;
    }

    @Override
    public String getCommentStart() {
        return "; ";
    }

    @Override
    public Formatter getFormatter(Buffer buffer) {
        return new ClojureFormatter(buffer);
    }

    @Override
    protected void setKeyMapDefaults(KeyMap km) {
        km.mapKey(KeyEvent.VK_ENTER, 0, "newlineAndIndent");
        km.mapKey(KeyEvent.VK_PERIOD, ALT_MASK, "findTagAtDot");
        km.mapKey(KeyEvent.VK_L, CTRL_MASK | SHIFT_MASK, "listTags");
    }

    @Override
    public boolean isIdentifierStart(char c) {
        return Character.isLetterOrDigit(c) || SYMBOL_PUNCTUATION.indexOf(c) >= 0;
    }

    @Override
    public boolean isIdentifierPart(char c) {
        return isIdentifierStart(c);
    }

    @Override
    public boolean isInQuote(Buffer buffer, Position pos) {
        return lexicalContextAt(buffer, pos) == LexicalContext.STRING;
    }

    @Override
    public boolean isInComment(Buffer buffer, Position pos) {
        return lexicalContextAt(buffer, pos) == LexicalContext.COMMENT;
    }

    @Override
    public String getPairs() {
        return "";
    }

    @Override
    public SyntaxIterator getSyntaxIterator(Position pos) {
        return new ClojureSyntaxIterator(pos);
    }
}
