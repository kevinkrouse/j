/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

import static org.armedbear.j.Constants.*;

import java.awt.event.KeyEvent;
import org.armedbear.j.AbstractMode;
import org.armedbear.j.Buffer;
import org.armedbear.j.CompletionRequest;
import org.armedbear.j.Editor;
import org.armedbear.j.Expression;
import org.armedbear.j.Formatter;
import org.armedbear.j.KeyMap;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Line;
import org.armedbear.j.Mode;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.StructuralEditing;
import org.armedbear.j.SyntaxIterator;

public final class EdnMode extends AbstractMode implements Mode {
    public static final String NAME = "EDN";

    private EdnMode(int id) {
        super(id, NAME);
        setProperty(Property.INDENT_SIZE, 2);
        setProperty(Property.HIGHLIGHT_BRACKETS, true);
        setProperty(Property.RAINBOW_DELIMITERS, true);
        // Enter between empty delimiters is an ordinary split unless the user opts in.
        setProperty(Property.ELECTRIC_PAIRS_OPEN_LINE, false);
        setProperty(Property.STRICT_STRUCTURAL_EDITING, true);
    }

    public static EdnMode create(int id) {
        return new EdnMode(id);
    }

    @Override
    public String getCommentStart() {
        return "; ";
    }

    @Override
    public Formatter getFormatter(Buffer buffer) {
        return new ClojureFormatter(buffer, true);
    }

    @Override
    public StructuralEditing getStructuralEditing() {
        return ClojureStructuralEditing.INSTANCE;
    }

    @Override
    public boolean isPairDelimiter(Buffer buffer, Line line, int offset, char delimiter) {
        return ClojureStructuralEditing.delimiter(buffer, line, offset, delimiter);
    }

    /** As in Clojure mode, an opener or quote after a symbol starts a new form. */
    @Override
    public boolean canPairAfter(Buffer buffer, Position dot, char opener) {
        return true;
    }

    @Override
    public boolean electricOverride(Editor editor, char c) {
        return ClojureStructuralEditing.insertCharacterLiteral(editor, c);
    }

    @Override
    public boolean canIndent() {
        return true;
    }

    @Override
    public boolean lexicalContextsCoverLiterals() {
        return true;
    }

    @Override
    public IndentationScope prepareIndentation(Buffer buffer) {
        if (!buffer.isWriteLocked())
            throw new IllegalStateException("Indentation preparation requires the buffer write lock");
        return new ClojureIndentation(this, buffer, ClojureIndentation.DATA_SPEC, true);
    }

    @Override
    public int getCorrectIndentation(Line line, Buffer buffer) {
        try {
            buffer.lockRead();
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return buffer.getIndentation(line);
        }
        try (ClojureIndentation scope = new ClojureIndentation(this, buffer, ClojureIndentation.DATA_SPEC, true)) {
            return scope.getCorrectIndentation(line, buffer);
        }
        finally {
            buffer.unlockRead();
        }
    }

    @Override
    public Expression getExpressionAtDot(Editor editor, boolean exact) {
        return null;
    }

    @Override
    public CompletionRequest getCompletionRequest(Editor editor) {
        return null;
    }

    @Override
    public String getIdentifier(Line line, int offset) {
        return ClojureIdentifiers.identifier(line, offset);
    }

    @Override
    public Position findIdentifierStart(Line line, int offset) {
        return ClojureIdentifiers.start(line, offset);
    }

    @Override
    public boolean isIdentifierStart(char c) {
        return !ClojureLexicon.isTerminating(c);
    }

    @Override
    public boolean isIdentifierPart(char c) {
        return isIdentifierStart(c);
    }

    @Override
    public boolean isIdentifierPart(int codePoint) {
        return Character.isValidCodePoint(codePoint) && (codePoint < 0xd800 || codePoint > 0xdfff)
                && (Character.isBmpCodePoint(codePoint) ? isIdentifierPart((char) codePoint)
                        : !Character.isWhitespace(codePoint));
    }

    @Override
    protected void setKeyMapDefaults(KeyMap km) {
        km.mapKey(KeyEvent.VK_F, CTRL_MASK | ALT_MASK, "forwardSexp");
        km.mapKey(KeyEvent.VK_B, CTRL_MASK | ALT_MASK, "backwardSexp");
        km.mapKey(KeyEvent.VK_SPACE, CTRL_MASK | ALT_MASK, "markSexp");
        km.mapKey(KeyEvent.VK_M, CTRL_MASK | SHIFT_MASK, "expandSelection");
        km.mapKey(KeyEvent.VK_D, CTRL_MASK | ALT_MASK, "downList");
        km.mapKey(KeyEvent.VK_U, CTRL_MASK | ALT_MASK, "backwardUpList");
        km.mapKey(KeyEvent.VK_TAB, 0, "tab");
        km.mapKey(KeyEvent.VK_TAB, CTRL_MASK, "insertTab");
        km.mapKey(KeyEvent.VK_ENTER, 0, "newlineAndIndent");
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
    public SyntaxIterator getSyntaxIterator(Position pos) {
        return new ClojureSyntaxIterator(pos);
    }
}
