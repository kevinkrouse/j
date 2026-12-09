/*
 * LispMode.java
 *
 * Copyright (C) 1998-2007 Peter Graves
 * Copyright (C) 2011-2026 Kevin Krouse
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

package org.armedbear.j.mode.lisp;

import static org.armedbear.j.Constants.*;

import java.awt.event.KeyEvent;
import java.util.HashMap;
import java.util.Locale;
import java.util.StringTokenizer;
import org.armedbear.j.AbstractMode;
import org.armedbear.j.Buffer;
import org.armedbear.j.CaretCommands;
import org.armedbear.j.ConfirmDialog;
import org.armedbear.j.Debug;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.DelimitedSexpEditing;
import org.armedbear.j.Formatter;
import org.armedbear.j.KeyMap;
import org.armedbear.j.Keywords;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Line;
import org.armedbear.j.Menu;
import org.armedbear.j.MessageDialog;
import org.armedbear.j.Mode;
import org.armedbear.j.MotionCommands;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.Region;
import org.armedbear.j.SexpCommands;
import org.armedbear.j.SimpleEdit;
import org.armedbear.j.StructuralEditing;
import org.armedbear.j.SyntaxIterator;
import org.armedbear.j.SystemBuffer;
import org.armedbear.j.Tagger;
import org.armedbear.j.extension.Extensions;
import org.armedbear.j.mode.web.WebBuffer;
import org.armedbear.j.util.Utilities;

public class LispMode extends AbstractMode implements Mode {
    private static final LispMode mode = new LispMode();
    private static final StructuralEditing fileStructure = new DelimitedSexpEditing() {
        @Override
        protected Reader snapshot(Buffer buffer) {
            return buffer.getFormatter() instanceof LispFormatter formatter ? formatter.structuralForms() : null;
        }

        @Override
        protected Reader parse(String source) {
            return new LispStructuralReader(source);
        }

        @Override
        protected String structuralDeletionChars() {
            return "()\";'`,|";
        }
    };

    private LispMode() {
        super(LISP_MODE, LISP_MODE_NAME);
        keywords = new Keywords(this);
        setProperty(Property.INDENT_SIZE, 2);
        setProperty(Property.HIGHLIGHT_BRACKETS, true);
        setProperty(Property.STRICT_STRUCTURAL_EDITING, true);
    }

    protected LispMode(int id, String displayName) {
        super(id, displayName);
    }

    public static Mode getMode() {
        return mode;
    }

    private final StructuralEditing structuralEditing = new StructuralEditing() {
        @Override
        public boolean supports(Operation operation) {
            return switch (operation) {
                case FORWARD_SEXP, BACKWARD_SEXP, MARK_SEXP, DOWN_LIST, BACKWARD_UP_LIST, CONTAINING_FORM -> true;
                default -> false;
            };
        }

        @Override
        public Position move(Buffer buffer, Position position, Operation operation) {
            buffer.refreshParse();
            return switch (operation) {
                case FORWARD_SEXP, MARK_SEXP -> LispMode.this.forwardSexp(position);
                case BACKWARD_SEXP -> LispMode.this.backwardSexp(position);
                case DOWN_LIST -> LispMode.this.downList(position);
                case BACKWARD_UP_LIST, CONTAINING_FORM -> findContainingSexp(position);
                default -> throw new UnsupportedOperationException(operation.toString());
            };
        }
    };

    @Override
    public StructuralEditing getStructuralEditing() {
        return this == mode ? fileStructure : structuralEditing;
    }

    @Override
    public String getCommentStart() {
        return ";; ";
    }

    @Override
    public final SyntaxIterator getSyntaxIterator(Position pos) {
        return new LispSyntaxIterator(pos);
    }

    @Override
    public Formatter getFormatter(Buffer buffer) {
        return new LispFormatter(buffer);
    }

    /** No {@code '}: in Lisp it quotes, so it must never pair. */
    @Override
    public String getPairs() {
        return "()[]\"\"";
    }

    @Override
    protected void setKeyMapDefaults(KeyMap km) {
        km.mapKey(KeyEvent.VK_TAB, 0, "tab");
        km.mapKey(KeyEvent.VK_TAB, CTRL_MASK, "insertTab");
        km.mapKey(KeyEvent.VK_F12, 0, "wrapComment");
        km.mapKey(KeyEvent.VK_ENTER, 0, "newlineAndIndent");
        km.mapKey(KeyEvent.VK_PERIOD, ALT_MASK, "findTagAtDot");
        km.mapKey(KeyEvent.VK_COMMA, ALT_MASK, "listMatchingTagsAtDot");
        km.mapKey(KeyEvent.VK_PERIOD, CTRL_MASK | ALT_MASK, "findTagAtDotOtherWindow");
        km.mapKey(KeyEvent.VK_F1, ALT_MASK, "hyperspec");
        km.mapKey(KeyEvent.VK_F, CTRL_MASK | ALT_MASK, "forwardSexp");
        km.mapKey(KeyEvent.VK_B, CTRL_MASK | ALT_MASK, "backwardSexp");
        km.mapKey(KeyEvent.VK_SPACE, CTRL_MASK | ALT_MASK, "markSexp");
        km.mapKey(KeyEvent.VK_D, CTRL_MASK | ALT_MASK, "downList");
        km.mapKey(KeyEvent.VK_U, CTRL_MASK | ALT_MASK, "backwardUpList");
        km.mapKey(KeyEvent.VK_X, CTRL_MASK | ALT_MASK, "evalDefunLisp");
        km.mapKey(KeyEvent.VK_C, CTRL_MASK | ALT_MASK, "compileDefunLisp");
        km.mapKey(KeyEvent.VK_R, CTRL_MASK | ALT_MASK, "evalRegionLisp");
        km.mapKey(KeyEvent.VK_M, CTRL_MASK, "lispFindMatchingChar");
        km.mapKey(KeyEvent.VK_M, CTRL_MASK | SHIFT_MASK, "lispSelectSyntax");
        km.mapKey(KeyEvent.VK_9, CTRL_MASK | SHIFT_MASK, "insertParentheses");
        km.mapKey(KeyEvent.VK_0, CTRL_MASK | SHIFT_MASK, "movePastCloseAndReindent");
        km.mapKey(KeyEvent.VK_QUOTE, CTRL_MASK | SHIFT_MASK, "electricQuote");
        km.mapKey(KeyEvent.VK_SPACE, CTRL_MASK | SHIFT_MASK, "justOneSpace");
    }

    @Override
    public void populateModeMenu(Editor editor, Menu menu) {
        boolean enabled = LispShellBuffer.findLisp(null) != null;
        if (isSlimeLoaded()) {
            menu.add(editor, "Eval Region", 'R', "(slime:slime-eval-region)", enabled);
            menu.add(editor, "Eval Defun", 'D', "(slime:slime-eval-defun)", enabled);
            menu.add(editor, "Compile Defun", 'C', "(slime:slime-compile-defun)", enabled);
            menu.add(editor, "Load File", 'L', "(slime:slime-load-file)", enabled);
            menu.add(editor, "Compile File", 'F', "(slime:slime-compile-file)", enabled);
            menu.add(editor, "Compile and Load File", 'A', "(slime:slime-compile-and-load-file)", enabled);
        } else {
            menu.add(editor, "Eval Region", 'R', "evalRegionLisp", enabled);
            menu.add(editor, "Eval Defun", 'D', "evalDefunLisp", enabled);
            menu.add(editor, "Compile Defun", 'C', "compileDefunLisp", enabled);
            menu.add(editor, "Load File", 'L', "loadLispFile", enabled);
            menu.add(editor, "Compile File", 'F', "compileLispFile", enabled);
            menu.add(editor, "Compile and Load File", 'A', "compileAndLoadLispFile", enabled);
        }
    }

    private static final boolean isSlimeLoaded() {
        return Extensions.session().hasFeature("slime");
    }

    @Override
    public boolean isTaggable() {
        return true;
    }

    @Override
    public Tagger getTagger(SystemBuffer buffer) {
        return new LispTagger(buffer);
    }

    private static final String validChars =
            "!$%&*+-./0123456789<=>?ABCDEFGHIJKLMNOPQRSTUVWXYZ[]^_abcdefghijklmnopqrstuvwxyz{}~";

    @Override
    public final boolean isIdentifierStart(char c) {
        return validChars.indexOf(c) >= 0;
    }

    @Override
    public final boolean isIdentifierPart(char c) {
        return validChars.indexOf(c) >= 0;
    }

    // This needs to pick out a keyword (":FOO"), but should ignore embedded
    // colons ("FOO:BAR").
    @Override
    public String getIdentifier(Line line, int offset) {
        final int limit = line.length();
        if (offset < limit) {
            char c = line.charAt(offset);
            if (c == '#') {
                if (offset < limit && line.charAt(offset + 1) == ':')
                    ; // Uninterned symbol.
                else
                    return null;
            } else if (c == ':') {
                if (offset == 0)
                    ; // OK, we're looking at the first character of a keyword.
                else {
                    c = line.charAt(offset - 1);
                    if (c == '#')
                        --offset; // Uninterned symbol (e.g. "#:FOO").
                    else if (!isIdentifierPart(c))
                        ; // Keyword.
                    else
                        return null; // Embedded ':'.
                }
            } else if (isIdentifierPart(c)) {
                // Backtrack to find the start of the identifier.
                while (offset > 0) {
                    --offset;
                    c = line.charAt(offset);
                    if (!isIdentifierPart(c)) {
                        if (c == ':') {
                            if (offset == 0)
                                break; // It's a keyword.
                            c = line.charAt(offset - 1);
                            if (c == ':') {
                                // Two colons in a row. The character after the
                                // second colon is the start of the identifier.
                                ++offset;
                                break;
                            }
                            if (c == '#') {
                                // Uninterned symbol.
                                --offset;
                                break;
                            }
                            if (!isIdentifierPart(line.charAt(offset - 1)))
                                break; // It's a keyword.
                        }
                        // Reaching here, if c is a ':', it's an embedded ':'.
                        // The next character is the start of the identifier we
                        // want.
                        ++offset;
                        break;
                    }
                }
            } else
                return null;
            // Now we're looking at the first character of the identifier.
            c = line.charAt(offset);
            StringBuilder sb = new StringBuilder();
            sb.append(c);
            if (c == '#') {
                if (++offset < limit) {
                    c = line.charAt(offset);
                    Debug.assertTrue(c == ':');
                    sb.append(c);
                }
            }
            while (++offset < limit) {
                c = line.charAt(offset);
                if (isIdentifierPart(c))
                    sb.append(c);
                else
                    break;
            }
            return sb.toString();
        }
        return null;
    }

    @Override
    public boolean isDelimited(Position pos, int length) {
        final Line line = pos.getLine();
        final int offset = pos.getOffset();
        if (offset > 0) {
            // Not at start of line.
            final int before = offset - 1;
            char c = line.charAt(before);
            if (isIdentifierPart(c))
                return false;
            if (c == ':') {
                if (before == 0) {
                    // It's a keyword, so no match.
                    return false;
                }
                // before > 0
                c = line.charAt(before - 1);
                if (isIdentifierPart(c)) {
                    // The ':' is embedded, and we've matched the part of the
                    // string after the ':'.
                    ;
                } else if (c == ':') {
                    // Two colons in a row, and we've matched the part of the
                    // string after the second one.
                    ;
                } else {
                    // Not an identifier part or a colon. The colon is preceded
                    // by whitespace or maybe a '(', so it's a keyword. No match.
                    return false;
                }
            }
        }
        final int after = pos.getOffset() + length;
        if (after < pos.getLineLength() && isIdentifierPart(pos.getLine().charAt(after)))
            return false;
        return true;
    }

    private static final HashMap<String, String> definers = new HashMap<>();

    static {
        String[] strings = new String[] {
            "defclass",
            "defconstant",
            "defgeneric",
            "define-condition",
            "defmacro",
            "defmethod",
            "defparameter",
            "defstruct",
            "deftype",
            "defun",
            "defvar" };
        for (int i = strings.length; i-- > 0;)
            definers.put(strings[i], strings[i]);
        // SBCL
        definers.put("def!struct", "defstruct");
        definers.put("defmacro-mundanely", "defmacro");
        definers.put("def!macro", "defmacro");
        // Slime
        definers.put("defslimefun", "defun");
        definers.put("definterface", "defgeneric");
        definers.put("defimplementation", "defmethod");
        // RT
        definers.put("deftest", "deftest");
    }

    public static final String translateDefiner(String s) {
        if (s.length() >= 5 && s.startsWith("def"))
            return definers.get(s);
        return null;
    }

    @Override
    public boolean isInQuote(Buffer buffer, Position pos) {
        buffer.refreshParse();
        // The cursor reports the raw string membership. Lisp answers the
        // query; a submode whose formatter does not (the Lisp REPL
        // shell) overrides this with the legacy scan.
        return buffer.getFormatter()
                .lexicalContextAt(pos.getLine(), pos.getOffset())
                .orElse(LexicalContext.NEUTRAL) == LexicalContext.STRING;
    }

    @Override
    public boolean isInComment(Buffer buffer, Position pos) {
        buffer.refreshParse();
        return buffer.getFormatter()
                .lexicalContextAt(pos.getLine(), pos.getOffset())
                .orElse(LexicalContext.NEUTRAL) == LexicalContext.COMMENT;
    }

    // The pre-adapter scans, used by submodes whose formatter does not
    // answer the lexical query (the Lisp REPL shell).
    protected static boolean legacyIsInQuote(Line line, int offset) {
        boolean inQuote = (line.flags() == STATE_QUOTE);
        for (int i = 0; i < offset; i++) {
            char c = line.charAt(i);
            if (c == '\\') {
                // Escape.
                ++i;
            } else if (inQuote) {
                if (c == '"')
                    inQuote = false;
            } else if (c == '"') {
                inQuote = true;
            }
        }
        return inQuote;
    }

    protected static boolean legacyIsInComment(Line line, int offset) {
        int state = line.flags();
        for (int i = 0; i < offset; i++) {
            char c = line.charAt(i);
            if (c == '\\') {
                // Escape.
                ++i;
            } else if (state == STATE_COMMENT) {
                if (c == '|' && i < offset && line.charAt(i + 1) == '#') {
                    state = STATE_NEUTRAL; // FIXME nested #| |# comments
                    ++i; // skip '#'
                }
            } else if (state == STATE_QUOTE) {
                if (c == '"')
                    state = STATE_NEUTRAL;
            } else if (c == '"') {
                state = STATE_QUOTE;
            } else if (c == '#' && i < offset && line.charAt(i + 1) == '|') {
                state = STATE_COMMENT;
                ++i; // skip '|'
            } else if (c == ';')
                return true;
        }
        return state == STATE_COMMENT;
    }

    @Override
    public boolean canIndent() {
        return true;
    }

    private final String[] specials = new String[] {
        "block",
        "case",
        "catch",
        "do-all-symbols",
        "do-external-symbols",
        "do-symbols",
        "dolist",
        "dotimes",
        "ecase",
        "etypecase",
        "eval-when",
        "flet",
        "handler-bind",
        "labels",
        "lambda",
        "let",
        "let*",
        "locally",
        "loop",
        "macrolet",
        "multiple-value-bind",
        "multiple-value-prog1",
        "multiple-value-setq",
        "pprint-logical-block",
        "print-unreadable-object",
        "prog1",
        "prog2",
        "progn",
        "progv",
        "symbol-macrolet",
        "typecase",
        "unless",
        "when" };

    private final String[] elispSpecials = new String[] { "while" };

    private static int findLastUnescapedQuote(Line line) {
        for (int i = line.length(); i-- > 0;) {
            if (line.charAt(i) == '"') {
                if (i == 0 || line.charAt(i - 1) != '\\')
                    return i;
            }
        }
        return -1;
    }

    @Override
    public int getCorrectIndentation(Line line, Buffer buffer) {
        final Line model = findModel(line);
        if (model == null)
            return 0;
        final int modelIndent = buffer.getIndentation(model);
        final String modelTrim = model.trim();
        if (line.flags() == STATE_QUOTE) {
            if (buffer.getBooleanProperty(Property.INDENT_STRINGS) || modelTrim.endsWith("~")) {
                int index = findLastUnescapedQuote(model);
                if (index < 0)
                    return modelIndent;
                else
                    return buffer.getCol(model, index + 1);
            } else
                return 0;
        }
        if (modelTrim.length() == 0)
            return 0;
        if (modelTrim.charAt(0) == ';')
            return modelIndent;
        final int indentSize = buffer.getIndentSize();
        Position here = new Position(line, 0);
        Position pos = findContainingSexp(here);
        if (pos == null) // Top level.
            return 0;
        Debug.bugIfNot(pos.getChar() == '(');
        int offset = pos.getOffset();
        if (offset > 1) {
            if (new Position(pos.getLine(), offset - 2).lookingAt("'#("))
                return buffer.getCol(pos) + 1;
        }
        if (offset > 0) {
            if (pos.getLine().charAt(offset - 1) == '\'')
                return buffer.getCol(pos) + 1;
        }
        Position posFirst = downList(pos);
        if (posFirst != null) {
            if (posFirst.equals(here))
                return buffer.getCol(pos) + 1;
            char firstChar = posFirst.getChar();
            if (firstChar == '(' || firstChar == ',') {
                // First element of containing sexp is a list or backquote
                // expansion.
                return buffer.getCol(posFirst);
            }
            // Otherwise...
            String token = gatherToken(posFirst);
            if (token.equals("do") || token.equals("do*")) {
                // Skip DO/DO*.
                Position p1 = forwardSexp(posFirst);
                if (p1 != null) {
                    // Skip whitespace to get to opening '(' of variable list.
                    p1.skipWhitespace();
                    // Skip past variable list.
                    Position p2 = forwardSexp(p1);
                    if (p2 != null) {
                        // Skip past end test form.
                        p2 = forwardSexp(p2);
                        // Make sure line numbers are right for isBefore().
                        if (buffer.needsRenumbering())
                            buffer.renumber();
                        if (p2 != null && here.isBefore(p2)) {
                            // This is the end test form. Indent it under the
                            // opening '(' of the variable list
                            return buffer.getCol(p1);
                        }
                    }
                }
                return buffer.getCol(pos) + indentSize;
            }
            if (token.equals("multiple-value-bind") || token.equals("destructuring-bind")) {
                Position p1 = forwardSexp(posFirst);
                if (p1 != null) {
                    // Skip whitespace to get to opening '(' of variable list.
                    p1.skipWhitespace();
                    // Skip past variable list.
                    Position p2 = forwardSexp(p1);
                    if (p2 != null) {
                        // Skip past values form.
                        p2 = forwardSexp(p2);
                        // Make sure line numbers are right for isBefore().
                        if (buffer.needsRenumbering())
                            buffer.renumber();
                        if (p2 != null && here.isBefore(p2))
                            return buffer.getCol(pos) + indentSize * 2;
                    }
                }
                return buffer.getCol(pos) + indentSize;
            }
            if (token.equals("handler-case") || token.equals("restart-case") || token.equals("unwind-protect")) {
                Position p1 = forwardSexp(posFirst);
                if (p1 != null) {
                    // Skip whitespace to get to opening '(' of form to be
                    // evaluated.
                    p1.skipWhitespace();
                    // Make sure line numbers are right for isBefore().
                    if (buffer.needsRenumbering())
                        buffer.renumber();
                    if (here.isBefore(p1))
                        return buffer.getCol(pos) + indentSize * 2;
                }
                return buffer.getCol(pos) + indentSize;
            }
            if (token.startsWith("def")
                    || Utilities.isOneOf(token, specials)
                    || Utilities.isOneOf(token, elispSpecials)
                    || token.startsWith("with-"))
                return buffer.getCol(pos) + indentSize;
            // Check enclosing sexp.
            Position up = findContainingSexp(pos);
            if (up != null) {
                Position p1 = downList(up);
                if (p1 != null) {
                    String s = gatherToken(p1);
                    if (s.equals("restart-case"))
                        return buffer.getCol(up) + indentSize * 2;
                }
                //                 up = findContainingSexp(up);
                //                 if (up != null) {
                //                     up = downList(up);
                //                     if (up != null) {
                //                         String s = gatherToken(up);
                //                         if (s.equals("flet") || s.equals("labels") || s.equals("macrolet"))
                //                             return buffer.getCol(pos) + indentSize;
                //                     }
                //                 }
            }
            // Not special. Indent under the second element of the containing
            // list, if the second element is on the same line as the first.
            Position posSecond = forwardSexp(posFirst);
            if (posSecond != null) {
                posSecond.skipWhitespace();
                if (posSecond.getChar() != ';')
                    if (posSecond.getLine() == pos.getLine())
                        return buffer.getCol(posSecond);
            }
        }
        return buffer.getCol(pos) + 1;
    }

    private static Line findModel(Line line) {
        Line model = line.previous();
        if (line.flags() == STATE_COMMENT || line.flags() == STATE_QUOTE) {
            // Any non-blank line is an acceptable model.
            while (model != null && model.isBlank())
                model = model.previous();
        } else {
            while (model != null) {
                if (isAcceptableModel(model))
                    break; // Found an acceptable model.
                else
                    model = model.previous();
            }
        }
        return model;
    }

    private static boolean isAcceptableModel(Line model) {
        String trim = model.trim();
        if (trim.length() == 0)
            return false;
        if (trim.charAt(0) == ';')
            return false;
        return true;
    }

    private String gatherToken(Position start) {
        Position pos = start.copy();
        StringBuilder sb = new StringBuilder();
        while (true) {
            char c = pos.getChar();
            if (Character.isWhitespace(c))
                break;
            sb.append(c);
            if (!pos.next())
                break;
        }
        return sb.toString();
    }

    public static Position findContainingSexp(Position start) {
        LispSyntaxIterator it = new LispSyntaxIterator(start);
        int parenCount = 0;
        while (true) {
            switch (it.prevChar()) {
                case ')':
                    ++parenCount;
                    break;
                case '(':
                    if (parenCount == 0) {
                        // Found unmatched '('.
                        return it.getPosition();
                    }
                    --parenCount;
                    break;
                case SyntaxIterator.DONE:
                    return null;
                default:
                    break;
            }
        }
    }

    private Position downList(Position start) {
        if (start == null)
            return null;
        Position pos = start.copy();
        // Skip whitespace and comments.
        char c;
        while (true) {
            pos.skipWhitespace();
            c = pos.getChar();
            if (c == ';')
                skipComment(pos);
            else
                break;
        }
        // Reached non-whitespace char.
        while (true) {
            if (c == ')')
                return null; // "Containing expression ends prematurely."
            if (c == '(') {
                // List starting.
                if (!pos.next())
                    return null;
                // Skip whitespace and comments.
                while (true) {
                    pos.skipWhitespace();
                    c = pos.getChar();
                    if (c == ';')
                        skipComment(pos);
                    else
                        break;
                }
                if (pos.atEnd())
                    return null;
                return pos;
            }
            if (c == '"') {
                // Skip string.
                skipString(pos);
                if (pos.atEnd())
                    return null;
                continue;
            }
            if (c == ';') {
                skipComment(pos);
                if (pos.atEnd())
                    return null;
                continue;
            }
            if (!pos.next())
                return null;
            c = pos.getChar();
        }
    }

    public static void downList() {
        SexpCommands.downList(Editor.currentEditor());
    }

    public static void backwardUpList() {
        SexpCommands.backwardUpList(Editor.currentEditor());
    }

    private void skipString(Position pos) {
        while (true) {
            if (!pos.next())
                return;
            switch (pos.getChar()) {
                case '\\':
                    if (!pos.next())
                        return;
                    break;
                case '"':
                    pos.next();
                    return;
            }
        }
    }

    private Position forwardSexp(Position start) {
        if (start == null)
            return null;
        Position pos = start.copy();
        // Skip whitespace and comments.
        char c;
        while (true) {
            pos.skipWhitespace();
            c = pos.getChar();
            if (c == ';')
                skipComment(pos);
            else
                break;
        }
        // Reached non-whitespace char.
        if (c == ')')
            return null; // "Containing expression ends prematurely."
        if (c == '(') {
            // List starting.
            int parenCount = 1;
            while (true) {
                if (!pos.next())
                    return null;
                switch (pos.getChar()) {
                    case ';':
                        skipComment(pos);
                        break;
                    case ')':
                        --parenCount;
                        if (parenCount == 0) {
                            if (pos.next())
                                return pos;
                            else
                                return null;
                        }
                        break;
                    case '(':
                        ++parenCount;
                        break;
                    default:
                        break;
                }
            }
        }
        if (c == '"') {
            while (true) {
                if (!pos.next())
                    return null;
                switch (pos.getChar()) {
                    case '\\':
                        if (!pos.next())
                            return null;
                        break;
                    case '"':
                        if (!pos.next())
                            return null;
                        return pos;
                    default:
                        break;
                }
            }
        }
        // Otherwise...
        while (true) {
            if (!pos.next())
                return null;
            c = pos.getChar();
            if (Character.isWhitespace(c) || c == '(' || c == ')')
                return pos;
        }
    }

    private Position backwardSexp(Position start) {
        Position pos = findContainingSexp(start);
        if (pos == null) {
            // Top level.
            LispSyntaxIterator it = new LispSyntaxIterator(start);
            while (true) {
                char c = it.prevChar();
                if (c == SyntaxIterator.DONE)
                    return null;
                if (!Character.isWhitespace(c)) {
                    pos = it.getPosition();
                    break;
                }
            }
            if (pos.getChar() == ')')
                return findContainingSexp(pos);
            while (true) {
                if (!pos.prev())
                    return pos;
                if (Character.isWhitespace(pos.getChar())) {
                    pos.next();
                    return pos;
                }
            }
        }
        pos = downList(pos);
        if (pos == null)
            return null;
        while (true) {
            Position last = pos;
            pos = forwardSexp(pos);
            if (pos == null)
                return last;
            // Skip whitespace and comments.
            char c;
            while (true) {
                pos.skipWhitespace();
                c = pos.getChar();
                if (c == ';')
                    skipComment(pos);
                else
                    break;
            }
            if (c == ')')
                return last;
            if (pos.equals(start))
                return last;
            if (pos.isAfter(start))
                return last;
        }
    }

    // Advances pos to start of next line.
    private static void skipComment(Position pos) {
        Line nextLine = pos.getNextLine();
        if (nextLine != null)
            pos.moveTo(nextLine, 0);
    }

    public static void forwardSexp() {
        SexpCommands.forwardSexp(Editor.currentEditor());
    }

    public static void backwardSexp() {
        SexpCommands.backwardSexp(Editor.currentEditor());
    }

    public static void markSexp() {
        SexpCommands.markSexp(Editor.currentEditor());
    }

    public static void lispFindMatchingChar() {
        final Editor editor = Editor.currentEditor();
        Position dot = editor.getDotCopy();
        if (dot == null)
            return;
        Position pos = findDelimiterNear(dot);
        editor.setWaitCursor();
        Position match = CaretCommands.findMatchInternal(editor, pos, 0);
        editor.setDefaultCursor();
        if (match != null) {
            // Move past closing parenthesis.
            if (match.getChar() == ')')
                match.next();
            editor.beginMotion();
            editor.updateDotLine();
            editor.getDot().moveTo(match);
            editor.updateDotLine();
            editor.moveCaretToDotCol();
        } else
            editor.status("No match");
    }

    public static void lispSelectSyntax() {
        final Editor editor = Editor.currentEditor();
        Position dot = editor.getDotCopy();
        if (dot == null)
            return;
        Position pos;
        if (editor.getMark() != null) {
            pos = findContainingSexp(dot);
        } else {
            pos = findDelimiterNear(dot);
            if (pos == null)
                pos = findContainingSexp(dot);
        }
        if (pos == null)
            return;
        editor.setWaitCursor();
        Position match = CaretCommands.findMatchInternal(editor, pos, 0);
        if (match != null) {
            if (pos.getChar() == ')')
                pos.next();
            else if (match.getChar() == ')')
                match.next();
            if (pos.getLine() != match.getLine()) {
                // Extend selection to full lines if possible.
                Region r = new Region(editor.getBuffer(), pos, match);
                Position begin = r.getBegin();
                if (begin.getLine().substring(0, begin.getOffset()).trim().length() == 0) {
                    Position end = r.getEnd();
                    String trim = end.getLine().substring(end.getOffset()).trim();
                    if (trim.length() == 0 || trim.charAt(0) == ';') {
                        // Extend selection to complete lines.
                        begin.setOffset(0);
                        if (end.getNextLine() != null)
                            end.moveTo(end.getNextLine(), 0);
                        else
                            end.setOffset(end.getLineLength());
                        if (pos.isBefore(match)) {
                            pos = begin;
                            match = end;
                        } else {
                            match = begin;
                            pos = end;
                        }
                    }
                }
            }
            editor.beginMotion();
            editor.getDot().moveTo(pos);
            editor.setMarkAtDot();
            editor.updateDotLine();
            Region.restore(editor, editor.getMark(), match);
            editor.updateDotLine();
            editor.moveCaretToDotCol();
            if (editor.getDotLine() != editor.getMarkLine())
                editor.setUpdateFlag(REPAINT);
        } else
            editor.status("No match");
        editor.setDefaultCursor();
    }

    private static Position findDelimiterNear(Position pos) {
        Position saved = pos.copy();
        if (pos.getChar() == '(')
            return pos;
        if (pos.getOffset() > 0) {
            pos.prev();
            if (pos.getChar() == ')')
                return pos;
        }
        // Go back to original starting point.
        pos.moveTo(saved);
        while (pos.getOffset() > 0) {
            // Look at previous char.
            pos.prev();
            char c = pos.getChar();
            if (c == '(' || c == ')')
                return pos;
        }
        // Go back to original starting point.
        pos.moveTo(saved);
        final int limit = pos.getLineLength() - 1;
        while (pos.getOffset() < limit) {
            // Look at next char.
            pos.next();
            char c = pos.getChar();
            if (c == '(' || c == ')')
                return pos;
            if (c == ';')
                return null; // The rest of the line is a comment.
        }
        return null;
    }

    private static Editor getLispShellEditor(Editor editor) {
        Editor ed = editor.getOtherEditor();
        if (ed != null) {
            Buffer b = ed.getBuffer();
            if (b instanceof LispShellBuffer shell) {
                Debug.bugIfNot(shell.isLisp());
                return ed;
            }
        }
        LispShellBuffer lisp = LispShellBuffer.findLisp(null);
        if (lisp == null) {
            MessageDialog.showMessageDialog("No Lisp shell is running", "Error");
            return null;
        }
        ed = findEditor(lisp);
        if (ed != null)
            return ed;
        return editor.displayInOtherWindow(lisp);
    }

    private static Editor findEditor(Buffer buf) {
        for (Editor ed : Editor.getEditorList()) {
            if (ed.getBuffer() == buf)
                return ed;
        }
        return null;
    }

    public static Position findBeginningOfDefun(Position pos) {
        Line line = pos.getLine();
        while (true) {
            if (line.getText().startsWith("(def"))
                return new Position(line, 0);
            Line prev = line.previous();
            if (prev == null)
                return new Position(line, 0);
            line = prev;
        }
    }

    public static String getCurrentDefun(Editor editor) {
        Position begin = findBeginningOfDefun(editor.getDot());
        if (begin != null && begin.lookingAt("(def")) {
            Position end = mode.forwardSexp(begin);
            if (end != null) {
                Region r = new Region(editor.getBuffer(), begin, end);
                return r.toString().trim();
            }
        }
        return null;
    }

    private static String getDefunName(String s) {
        StringTokenizer st = new StringTokenizer(s);
        int count = st.countTokens();
        if (count >= 2) {
            // Skip first token.
            st.nextToken();
            // Return second token.
            return st.nextToken().toUpperCase(Locale.ROOT);
        }
        return "";
    }

    public static void evalDefunLisp() {
        final Editor editor = Editor.currentEditor();
        if (editor.getMode() != mode)
            return;
        Editor ed = getLispShellEditor(editor);
        if (ed != null) {
            LispShellBuffer lisp = (LispShellBuffer) ed.getBuffer();
            String defun = getCurrentDefun(editor);
            if (defun != null) {
                String name = getDefunName(defun);
                if (name != null) {
                    Position end = lisp.getEnd();
                    end.getLine().setFlags(STATE_INPUT);
                    lisp.insertString(end, ";;; Evaluating defun " + name + " ...\n");
                    lisp.renumber();
                    MotionCommands.eob(ed);
                    ed.getDotLine().setFlags(0);
                    lisp.send(defun);
                }
            }
        }
    }

    public static void compileDefunLisp() {
        final Editor editor = Editor.currentEditor();
        if (editor.getMode() != mode)
            return;
        Editor ed = getLispShellEditor(editor);
        if (ed != null) {
            LispShellBuffer lisp = (LispShellBuffer) ed.getBuffer();
            String defun = getCurrentDefun(editor);
            if (defun != null) {
                String name = getDefunName(defun);
                if (name != null) {
                    Position end = lisp.getEnd();
                    end.getLine().setFlags(STATE_INPUT);
                    lisp.insertString(end, ";;; Compiling defun " + name + " ...\n");
                    lisp.renumber();
                    MotionCommands.eob(ed);
                    ed.getDotLine().setFlags(0);
                    lisp.send("(CL:PROGN " + defun + " (CL:COMPILE '" + name + "))\n");
                }
            }
        }
    }

    public static void evalRegionLisp() {
        final Editor editor = Editor.currentEditor();
        if (editor.getMode() != mode || editor.getMark() == null)
            return;
        final Region region = Region.ofSelection(editor);
        if (region == null) {
            editor.notSupportedForColumnSelections();
            return;
        }
        Editor ed = getLispShellEditor(editor);
        if (ed != null) {
            LispShellBuffer lisp = (LispShellBuffer) ed.getBuffer();
            Position bufEnd = lisp.getEnd();
            bufEnd.getLine().setFlags(STATE_INPUT);
            lisp.insertString(bufEnd, ";;; Evaluating region ...\n");
            lisp.renumber();
            MotionCommands.eob(ed);
            ed.getDotLine().setFlags(0);
            lisp.send(region.toString().trim());
        }
    }

    public static void loadLispFile() {
        final Editor editor = Editor.currentEditor();
        if (editor.getMode() != mode)
            return;
        Editor ed = getLispShellEditor(editor);
        if (ed != null) {
            Buffer buffer = editor.getBuffer();
            boolean save = false;
            if (buffer.isModified()) {
                int response = ConfirmDialog.showConfirmDialogWithCancelButton(editor, CHECK_SAVE_PROMPT, "Load File");
                switch (response) {
                    case RESPONSE_YES:
                        save = true;
                        break;
                    case RESPONSE_NO:
                        break;
                    case RESPONSE_CANCEL:
                        return;
                }
                editor.repaintNow();
            }
            if (!save || buffer.save()) {
                LispShellBuffer lisp = (LispShellBuffer) ed.getBuffer();
                String path = editor.getBuffer().getFile().shellEscaped();
                if (path != null) {
                    Position end = lisp.getEnd();
                    end.getLine().setFlags(STATE_INPUT);
                    lisp.insertString(end, ";;; Loading file " + path + " ...\n");
                    lisp.renumber();
                    MotionCommands.eob(ed);
                    ed.getDotLine().setFlags(0);
                    lisp.send("(CL:LOAD \"" + path + "\")\n");
                }
            }
        }
    }

    public static void compileLispFile() {
        final Editor editor = Editor.currentEditor();
        if (editor.getMode() != mode)
            return;
        Editor ed = getLispShellEditor(editor);
        if (ed != null) {
            Buffer buffer = editor.getBuffer();
            boolean save = false;
            if (buffer.isModified()) {
                int response =
                        ConfirmDialog.showConfirmDialogWithCancelButton(editor, CHECK_SAVE_PROMPT, "Compile File");
                switch (response) {
                    case RESPONSE_YES:
                        save = true;
                        break;
                    case RESPONSE_NO:
                        break;
                    case RESPONSE_CANCEL:
                        return;
                }
                editor.repaintNow();
            }
            if (!save || buffer.save()) {
                LispShellBuffer lisp = (LispShellBuffer) ed.getBuffer();
                String path = editor.getBuffer().getFile().shellEscaped();
                if (path != null) {
                    Position end = lisp.getEnd();
                    end.getLine().setFlags(STATE_INPUT);
                    lisp.insertString(end, ";;; Compiling " + path + " ...\n");
                    lisp.renumber();
                    MotionCommands.eob(ed);
                    ed.getDotLine().setFlags(0);
                    lisp.send("(CL:COMPILE-FILE \"" + path + "\")\n");
                }
            }
        }
    }

    public static void compileAndLoadLispFile() {
        final Editor editor = Editor.currentEditor();
        if (editor.getMode() != mode)
            return;
        Editor ed = getLispShellEditor(editor);
        if (ed != null) {
            Buffer buffer = editor.getBuffer();
            boolean save = false;
            if (buffer.isModified()) {
                int response = ConfirmDialog
                        .showConfirmDialogWithCancelButton(editor, CHECK_SAVE_PROMPT, "Compile and Load File");
                switch (response) {
                    case RESPONSE_YES:
                        save = true;
                        break;
                    case RESPONSE_NO:
                        break;
                    case RESPONSE_CANCEL:
                        return;
                }
                editor.repaintNow();
            }
            if (!save || buffer.save()) {
                LispShellBuffer lisp = (LispShellBuffer) ed.getBuffer();
                String path = editor.getBuffer().getFile().shellEscaped();
                if (path != null) {
                    Position end = lisp.getEnd();
                    end.getLine().setFlags(STATE_INPUT);
                    lisp.insertString(end, ";;; Compiling and loading " + path + " ...\n");
                    lisp.renumber();
                    MotionCommands.eob(ed);
                    ed.getDotLine().setFlags(0);
                    lisp.send("(CL:LOAD (CL:COMPILE-FILE \"" + path + "\"))\n");
                }
            }
        }
    }

    private static HashMap<String, String> map;

    @Override
    public void showDocumentationAtPoint(Editor editor) {
        if (editor.getDot() == null)
            return;
        String symbol = getIdentifier(editor.getDot());
        if (symbol == null || symbol.isEmpty())
            editor.status("No Lisp symbol at point");
        else
            hyperspec(editor, symbol);
    }

    public static void hyperspec() {
        hyperspec(null);
    }

    public static void hyperspec(String s) {
        hyperspec(Editor.currentEditor(), s);
    }

    private static void hyperspec(Editor editor, String s) {
        if (s == null) {
            if (editor.getDot() == null)
                return;
            char c = editor.getDotChar();
            if (c == ')' || Character.isWhitespace(c)) {
                final Line dotLine = editor.getDotLine();
                final String text = dotLine.getText();
                for (int offset = editor.getDotOffset(); offset-- > 0;) {
                    c = text.charAt(offset);
                    if (mode.isIdentifierPart(c)) {
                        s = mode.getIdentifier(dotLine, offset);
                        break;
                    }
                }
            } else
                s = mode.getIdentifier(editor.getDot());
            if (s == null)
                return;
        }
        if (s.length() == 0)
            return;
        final Buffer buffer = editor.getBuffer();
        String clhsRoot = buffer.getStringProperty(Property.CLHS_ROOT);
        File rootDir = File.getInstance(clhsRoot);
        if (rootDir == null || rootDir.isRemote() || !rootDir.isDirectory()) {
            editor.status("Set clhsRoot to the local Common Lisp HyperSpec directory");
            return;
        }
        if (map == null) {
            File file = File.getInstance(rootDir, "Data/Map_Sym.txt");
            if (!file.isFile())
                return;
            SystemBuffer buf = new SystemBuffer(file);
            buf.load();
            if (!buf.isLoaded())
                return;
            map = new HashMap<>();
            Line line = buf.getFirstLine();
            while (true) {
                String key = line.trim().toLowerCase(Locale.ROOT);
                line = line.next();
                if (line == null)
                    break;
                if (line != null) {
                    String value = line.trim();
                    if (key.length() > 0 && value.length() > 0)
                        map.put(key, value);
                }
                line = line.next();
                if (line == null)
                    break;
            }
        }
        String filename = map.get(s.toLowerCase(Locale.ROOT));
        if (filename == null) {
            editor.status("No entry for \"" + s + '"');
            return;
        }
        String rootPath = rootDir.canonicalPath();
        File dataDir = File.getInstance(rootDir, "Data");
        File file = File.getInstance(dataDir, filename);
        WebBuffer buf = null;
        // Look for existing buffer.
        if (buffer instanceof WebBuffer webBuffer) {
            if (buffer.getFile().canonicalPath().startsWith(rootPath))
                buf = webBuffer;
        }
        if (buf == null) {
            for (Buffer b : Editor.getBufferList()) {
                if (b instanceof WebBuffer webBuffer) {
                    if (b.getFile().canonicalPath().startsWith(rootPath)) {
                        buf = webBuffer;
                        break;
                    }
                }
            }
        }
        if (buf != null)
            buf.go(file, 0, "text/html");
        else {
            buf = WebBuffer.createWebBuffer(file, null, null);
            buf.setTransient(true);
        }
        if (editor.getBuffer() != buf) {
            editor.displayInOtherWindow(buf);
        }
    }
}
