/*
 * EditCommands.java
 *
 * Copyright (C) 1998-2003 Peter Graves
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

package org.armedbear.j;

import static org.armedbear.j.Constants.*;

import java.awt.event.KeyEvent;
import java.io.UnsupportedEncodingException;
import java.text.SimpleDateFormat;
import java.util.Date;
import javax.swing.undo.CompoundEdit;
import org.armedbear.j.vim.VimInputHandler;

/** Inserting and deleting text, undo and redo. */
public final class EditCommands {
    private EditCommands() {}

    public static void deleteLineSeparator(Editor editor) {
        final Display display = editor.getDisplay();
        final Line dotLine = editor.getDotLine();
        final Line nextLine = dotLine.next();
        if (nextLine == null)
            return;
        editor.getBuffer().withWriteLock(() -> {
            if (!editor.checkEditAllowed(dotLine, dotLine.length(), nextLine, 0))
                return;
            if (dotLine.length() == 0) {
                editor.adjustMarkers(dotLine);
                // Save original text.
                StringBuilder sb = new StringBuilder();
                if (dotLine.getOriginalText() != null)
                    sb.append(dotLine.getOriginalText());
                sb.append('\n');
                if (nextLine.getOriginalText() != null)
                    sb.append(nextLine.getOriginalText());
                else
                    sb.append(nextLine.getText());
                nextLine.setOriginalText(sb.toString());
                // Unlink the current line.
                final Line prevLine = dotLine.previous();
                if (prevLine != null)
                    prevLine.setNext(nextLine);
                nextLine.setPrevious(prevLine);
                if (dotLine == editor.getBuffer().getFirstLine()) {
                    Log.debug("deleteLineSeparator calling buffer.setFirstLine()");
                    editor.getBuffer().setFirstLine(nextLine);
                    Log.debug("first line = |" + editor.getBuffer().getFirstLine().getText() + "|");
                }
                if (dotLine == display.getTopLine())
                    display.setTopLine(nextLine);
                editor.getDot().moveTo(nextLine, 0);
            } else {
                // Append the next line's text to end of this line.
                dotLine.setText(dotLine.getText() + nextLine.getText());
                // Save original text.
                StringBuilder sb = new StringBuilder();
                if (dotLine.getOriginalText() != null)
                    sb.append(dotLine.getOriginalText());
                else
                    sb.append(dotLine.getText());
                if (!nextLine.isNew()) {
                    sb.append('\n');
                    if (nextLine.getOriginalText() != null)
                        sb.append(nextLine.getOriginalText());
                    else
                        sb.append(nextLine.getText());
                }
                dotLine.setOriginalText(sb.toString());
                // Move any markers that might be on the next line.
                editor.adjustMarkers(nextLine);
                // Unlink the next line.
                if (nextLine.next() != null)
                    nextLine.next().setPrevious(dotLine);
                dotLine.setNext(nextLine.next());
            }
            editor.getBuffer().repaint();
            editor.setUpdateFlag(REFRAME);
            editor.getBuffer().needsRenumbering = true;
            editor.getBuffer().modified();
        });
    }

    static void deleteNormalChar(Editor editor) {
        deleteTo(editor, editor.getDotOffset() + 1);
    }

    /** Deletes from the caret to end, on the caret's line, as one line edit. */
    private static void deleteTo(Editor editor, int end) {
        editor.addUndo(SimpleEdit.LINE_EDIT);
        final Line dotLine = editor.getDotLine();
        final int dotOffset = editor.getDotOffset();
        final String text = dotLine.getText();
        if (dotOffset < text.length())
            dotLine.setText(text.substring(0, dotOffset).concat(text.substring(Math.min(end, text.length()))));
        editor.getBuffer().modified();
        Editor.updateInAllEditors(dotLine);
    }

    /**
     * The other end of the character beside offset. Ordinary deletion takes
     * one UTF-16 unit, as surrogates may be typed one key event at a time;
     * force deletion is literal, so it takes the whole code point.
     */
    private static int characterEnd(Line line, int offset, boolean backward, boolean force) {
        return force ? line.getText().offsetByCodePoints(offset, backward ? -1 : 1) : offset + (backward ? -1 : 1);
    }

    // A deletion, not a kill!
    public static void delete(Editor editor) {
        delete(editor, false);
    }

    public static void forceDelete(Editor editor) {
        forceDelete(editor, false);
    }

    private static void delete(Editor editor, boolean force) {
        editor.getBuffer().clearProvisionalDelimiter();
        if (!editor.checkReadOnly())
            return;
        editor.getBuffer().withWriteLock(() -> {
            if (!force && SexpCommands.delete(editor, false, true))
                return;
            if (editor.getMark() != null) {
                deleteSelection(editor, force);
            } else {
                final Line dotLine = editor.getDotLine();
                final int dotOffset = editor.getDotOffset();
                final int length = dotLine.length();
                if (dotOffset < length) {
                    final int end = characterEnd(dotLine, dotOffset, false, force);
                    if (!editor.checkEditAllowed(dotLine, dotOffset, dotLine, end))
                        return;
                    deleteTo(editor, end);
                } else if (dotOffset == length) {
                    if (dotLine.next() != null) {
                        if (!editor.checkEditAllowed(dotLine, dotOffset, dotLine.next(), 0))
                            return;
                        CompoundEdit compoundEdit = editor.beginCompoundEdit();
                        editor.fillToCaret();
                        editor.addUndo(SimpleEdit.DELETE_LINE_SEP);
                        deleteLineSeparator(editor);
                        editor.endCompoundEdit(compoundEdit);
                    } else
                        editor.status("End of buffer");
                } else {
                    // Shouldn't happen.
                    Debug.bug();
                }
            }
        });
    }

    static boolean deleteForReplacement(Editor editor) {
        if (editor.getMark() == null)
            return true;
        Buffer buffer = editor.getBuffer();
        buffer.clearProvisionalDelimiter();
        return editor.checkReadOnly() && buffer.withWriteLock(() -> {
            if (!SexpCommands.delete(editor, false, false))
                editor.deleteRegion();
        }) && editor.getMark() == null;
    }

    private static void deleteSelection(Editor editor, boolean force) {
        InputHandler input = force ? editor.getInputHandler() : null;
        if (input == null || !input.isVisualSelection()) {
            // A refused force deletion leaves the selection for the user to fix.
            if (!force || editor.checkEditAllowed())
                editor.deleteRegion();
            return;
        }
        Region region = Region.ofSelection(editor);
        if (region == null) {
            editor.status("Force deletion requires a contiguous selection");
            return;
        }
        if (!editor.checkEditAllowed(region.getBegin(), region.getEnd()))
            return;
        Region.consumeVisualSelection(editor);
        editor.deleteRegion(region.getBegin(), region.getEnd());
    }

    // A deletion, not a kill!
    public static void backspace(Editor editor) {
        Buffer buffer = editor.getBuffer();
        try {
            backspace(editor, false);
        } finally {
            buffer.clearProvisionalDelimiter();
        }
    }

    public static void forceBackspace(Editor editor) {
        forceDelete(editor, true);
    }

    private static void forceDelete(Editor editor, boolean backward) {
        if (Editor.isRecordingMacro())
            Macro.recordForceDeletion(editor, backward);
        Buffer buffer = editor.getBuffer();
        // A shell keeps its prompt through its Backspace command, not an edit policy.
        if (backward && editor.getMark() == null && buffer instanceof ShellBuffer shell
                && !shell.backspaceKeepsPrompt(editor))
            return;
        long revision = buffer.getTextRevision();
        if (backward) {
            buffer.clearProvisionalDelimiter();
            backspace(editor, true);
        } else
            delete(editor, true);
        if (editor.getBuffer() == buffer && buffer.getTextRevision() != revision) {
            InputHandler input = editor.getInputHandler();
            if (input != null)
                input.recordForceDeletion(editor, backward);
        }
    }

    private static void backspace(Editor editor, boolean force) {
        final Display display = editor.getDisplay();
        if (!editor.checkReadOnly())
            return;
        editor.getBuffer().withWriteLock(() -> {
            if (editor.getMark() == null && display.getAbsoluteCaretCol() > editor.getBuffer()
                    .getCol(editor.getDotLine(), editor.getDotLine().length())) {
                // The caret is beyond the end of the actual text on the current line.
                editor.addUndo(SimpleEdit.MOVE);
                display.setCaretCol(display.getCaretCol() - 1);
                editor.updateDotLine();
            } else if (!force && SexpCommands.delete(editor, true, true)) {
                return;
            } else if (editor.getMark() != null) {
                deleteSelection(editor, force);
            } else if (!force && !editor.isPairingSuppressed()
                    && editor.getBuffer().getEditInputPolicy().allowsAssists()
                    && ElectricPairs.deleteBoth(
                        editor.getMode(),
                        editor.getBuffer(),
                        editor.getDotLine(),
                        editor.getDotOffset())) {
                // The caret sits between an empty pair: delete both as
                // one undo step — closer first, step onto the opener,
                // delete it.
                if (!editor.checkEditAllowed(editor.getDotLine(), editor.getDotOffset() - 1,
                        editor.getDotLine(), editor.getDotOffset() + 1))
                    return;
                CompoundEdit compoundEdit = editor.beginCompoundEdit();
                deleteNormalChar(editor);
                editor.getDot().moveLeft();
                deleteNormalChar(editor);
                editor.endCompoundEdit(compoundEdit);
                editor.moveCaretToDotCol();
            } else if (editor.getDot().getOffset() > 0) {
                final Line dotLine = editor.getDotLine();
                final int dotOffset = editor.getDotOffset();
                final int start = characterEnd(dotLine, dotOffset, true, force);
                if (!editor.checkEditAllowed(dotLine, start, dotLine, dotOffset))
                    return;
                editor.addUndo(SimpleEdit.LINE_EDIT);
                editor.getDot().setOffset(start);
                deleteTo(editor, dotOffset);
                editor.moveCaretToDotCol();
            } else if (editor.getDotLine().previous() != null) {
                if (!editor.checkEditAllowed(editor.getDotLine().previous(),
                        editor.getDotLine().previous().length(),
                        editor.getDotLine(), 0))
                    return;
                CompoundEdit compoundEdit = editor.beginCompoundEdit();
                editor.addUndo(SimpleEdit.MOVE);
                editor.getDot().moveTo(editor.getDotLine().previous(), editor.getDotLine().previous().length());
                editor.addUndo(SimpleEdit.DELETE_LINE_SEP);
                deleteLineSeparator(editor);
                editor.endCompoundEdit(compoundEdit);
                editor.moveCaretToDotCol();
            }
        });
    }

    // No undo.
    public static void insertLineSeparator(Editor editor) {
        Debug.assertTrue(editor.getMark() == null);
        Buffer buffer = editor.getBuffer();
        try {
            buffer.lockWrite();
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        try {
            if (!editor.checkEditAllowed(editor.getDot(), editor.getDot()))
                return;
            buffer.insertLineSeparator(editor.getDot());
        }
        finally {
            buffer.unlockWrite();
        }
        final Line dotLine = editor.getDotLine();
        for (int i = 0; i < Editor.getEditorCount(); i++) {
            Editor ed = Editor.getEditor(i);
            if (ed.getTopLine() == dotLine)
                ed.setTopLine(dotLine.previous());
        }
    }

    public static void newline(Editor editor) {
        if (!editor.checkReadOnly())
            return;
        editor.getBuffer().withWriteLock(() -> {
            if (!editor.checkEditAllowed())
                return;
            CompoundEdit compoundEdit = editor.beginCompoundEdit();
            try {
                if (editor.getMark() != null)
                    editor.deleteRegion();
                editor.addUndo(SimpleEdit.INSERT_LINE_SEP);
                insertLineSeparator(editor);
                editor.moveCaretToDotCol();
            }
            finally {
                editor.endCompoundEdit(compoundEdit);
            }
        });
    }

    public static void newlineAndIndent(Editor editor) {
        final Display display = editor.getDisplay();
        if (editor.isColumnSelection()) {
            editor.notSupportedForColumnSelections();
            return;
        }
        if (!editor.checkReadOnly())
            return;
        if (!editor.getBuffer().withWriteLock(() -> {
            if (!editor.checkEditAllowed())
                return;
            CompoundEdit compoundEdit = editor.beginCompoundEdit();
            // The decision must see the selection the user had, not the
            // caret left after deleting it: Enter with a selection
            // replaces it with one newline, never expands a pair.
            final boolean hadSelection = editor.getMark() != null;
            if (hadSelection)
                editor.deleteRegion();
            final Mode mode = editor.getMode();
            if (ElectricPairs
                    .decide(
                        mode,
                        editor.getBuffer(),
                        editor.getDot(),
                        ElectricPairs.Operation.ENTER,
                        '\n',
                        hadSelection,
                        editor.isPairingSuppressed())
                    .action() == ElectricPairs.Action.OPEN_LINE) {
                openLineBetweenPair(editor);
                editor.endCompoundEdit(compoundEdit);
                return;
            }
            editor.addUndo(SimpleEdit.INSERT_LINE_SEP);
            insertLineSeparator(editor);
            final Line dotLine = editor.getDotLine();
            if (mode.canIndent()) {
                if (editor.getBuffer().needsRenumbering())
                    editor.getBuffer().renumber();
                editor.getFormatter().parseBuffer();
            }
            try (Mode.IndentationScope scope = mode.prepareIndentation(editor.getBuffer())) {
                if (scope.preserve(dotLine))
                    editor.moveCaretToDotCol();
                else {
                    try {
                        int indent = mode.canIndent()
                                ? scope.getCorrectIndentation(dotLine, editor.getBuffer())
                                : editor.getBuffer().getIndentation(dotLine.previous());
                        if (indent != editor.getBuffer().getIndentation(dotLine)) {
                            editor.addUndo(SimpleEdit.LINE_EDIT);
                            boolean hadText = dotLine.length() > 0;
                            editor.getBuffer().setIndentation(dotLine, indent);
                            if (hadText)
                                editor.getBuffer().modified();
                        }
                        if (dotLine.length() > 0) {
                            IndentCommands.moveDotToIndentation(editor);
                            editor.moveCaretToDotCol();
                        } else {
                            display.setCaretCol(indent - display.getShift());
                            if (editor.getBuffer().getBooleanProperty(Property.RESTRICT_CARET))
                                editor.fillToCaret();
                        }
                    }
                    finally {
                        scope.indented(dotLine);
                    }
                }
            }
            editor.endCompoundEdit(compoundEdit);
        }))
            return;
        editor.setUpdateFlag(REFRAME);
    }

    /**
     * Enter between an empty pair: {@code {|}} becomes three lines, the
     * caret on the indented interior, the closer on the third at the
     * outer indent.
     *
     * <p>Both lines are created before any indentation is computed:
     * indenting after only the first split would let
     * {@code getCorrectIndentation} see the closer still on the interior
     * and return the outer indent, landing the middle line at the wrong
     * column.
     */
    private static void openLineBetweenPair(Editor editor) {
        final Display display = editor.getDisplay();
        final Mode mode = editor.getMode();
        final Buffer buffer = editor.getBuffer();
        // First split moves the closer to its own line; the second opens
        // the empty interior above it.
        editor.addUndo(SimpleEdit.INSERT_LINE_SEP);
        insertLineSeparator(editor);
        editor.addUndo(SimpleEdit.INSERT_LINE_SEP);
        insertLineSeparator(editor);
        final Line closer = editor.getDotLine();
        final Line interior = closer.previous();
        if (mode.canIndent()) {
            if (buffer.needsRenumbering())
                buffer.renumber();
            buffer.getFormatter().parseBuffer();
            try (Mode.IndentationScope scope = mode.prepareIndentation(buffer)) {
                if (!scope.preserve(closer)) {
                    try {
                        int closerIndent = scope.getCorrectIndentation(closer, buffer);
                        if (closerIndent != buffer.getIndentation(closer)) {
                            editor.addUndo(SimpleEdit.LINE_EDIT);
                            boolean hadText = closer.length() > 0;
                            buffer.setIndentation(closer, closerIndent);
                            if (hadText)
                                buffer.modified();
                        }
                    }
                    finally {
                        scope.indented(closer);
                    }
                }
                boolean preserve = scope.preserve(interior);
                int interiorIndent = preserve ? buffer.getIndentation(interior)
                        : scope.getCorrectIndentation(interior, buffer);
                editor.addUndo(SimpleEdit.MOVE);
                editor.getDot().moveTo(interior, 0);
                display.setCaretCol(interiorIndent - display.getShift());
                if (!preserve && buffer.getBooleanProperty(Property.RESTRICT_CARET)) {
                    try {
                        editor.fillToCaret();
                    }
                    finally {
                        scope.indented(interior);
                    }
                }
                return;
            }
        }
        // No context indent: both lines match the opener's indentation.
        int indent = buffer.getIndentation(interior.previous());
        if (indent != buffer.getIndentation(closer)) {
            editor.addUndo(SimpleEdit.LINE_EDIT);
            buffer.setIndentation(closer, indent);
        }
        editor.addUndo(SimpleEdit.MOVE);
        editor.getDot().moveTo(interior, 0);
        display.setCaretCol(indent - display.getShift());
        if (buffer.getBooleanProperty(Property.RESTRICT_CARET))
            editor.fillToCaret();
    }

    public static void insertNormalChar(Editor editor, char c) {
        if (editor.isColumnSelection()) {
            editor.notSupportedForColumnSelections();
            return;
        }
        if (!editor.checkReadOnly())
            return;
        try {
            editor.getBuffer().lockWrite();
        }
        catch (InterruptedException e) {
            Log.error(e);
            return;
        }
        try {
            editor.getBuffer().clearProvisionalDelimiter();
            final EditInputPolicy policy = editor.getBuffer().getEditInputPolicy();
            if (!editor.checkEditAllowed())
                return;
            // Raw stdin accepts the literal character only: no pairing,
            // electric override, brace reindent or auto-newline.
            if (!policy.allowsAssists()) {
                plainInsert(editor, c);
                return;
            }
            c = editor.getMode().fixCase(editor, c);
            final Mode mode = editor.getMode();
            // The mode's own electric rule runs before the generic
            // decision: a fence or delimiter run the flat pair table can't
            // express. The mode owns its insertion and compound edit.
            // Selections wrap generically and literal insertion is
            // suppressed, so neither reaches the override.
            if (editor.isPairingSuppressed()
                    || editor.getMark() != null
                    || !editor.getBuffer().getBooleanProperty(Property.ELECTRIC_PAIRS)
                    || !mode.electricOverride(editor, c)) {
                // The electric-brace coordinator: a brace typed in a mode
                // that formats braces electrically gets its blank-line
                // preparation before the pair decision and its
                // reindentation after, so the live keystroke and the vim/j
                // replay of the same key run the same sequence. Only code
                // receives these transformations: clearing a blank line
                // inside a string would discard literal whitespace before
                // the pair decision could leave the character unchanged.
                final boolean electricBrace = mode.electricBraces()
                        && !editor.isPairingSuppressed()
                        && (c == '{' || c == '}')
                        && mode.lexicalContext(editor.getBuffer(), editor.getDot()) == LexicalContext.NEUTRAL;
                final boolean wasBlank = electricBrace && editor.getMark() == null && editor.getDotLine().isBlank();
                final CompoundEdit compoundEdit = electricBrace ? editor.beginCompoundEdit() : null;
                try {
                    if (wasBlank) {
                        editor.addUndo(SimpleEdit.LINE_EDIT);
                        editor.getDotLine().setText("");
                        editor.getDot().setOffset(0);
                    }
                    ElectricPairs.Decision decision = ElectricPairs.decide(
                        mode,
                        editor.getBuffer(),
                        editor.getDot(),
                        ElectricPairs.Operation.INSERT,
                        c,
                        editor.getMark() != null,
                        editor.isPairingSuppressed());
                    switch (decision.action()) {
                        case INSERT_PAIR:
                            insertPair(editor, decision.pair().opener(), decision.pair().closer());
                            break;
                        case INSERT_OPENER:
                            insertTypedChar(editor, c, false);
                            break;
                        case TYPE_OVER:
                            typeOverCloser(editor);
                            break;
                        case WRAP:
                            wrapSelection(editor, decision.pair().opener(), decision.pair().closer());
                            break;
                        case SUPPRESS:
                            editor.status(closerHint(editor, c));
                            break;
                        default:
                            insertTypedChar(editor, c, true);
                            break;
                    }
                    // Flash the match for the `)` just inserted or typed
                    // over; never on a suppressed or wrapped paren, the
                    // caret is not beside it.
                    if (c == ')'
                            && !editor.isPairingSuppressed()
                            && decision.action() != ElectricPairs.Action.SUPPRESS
                            && decision.action() != ElectricPairs.Action.WRAP)
                        ElectricCommands.flashMatchingParen(editor);
                    if (electricBrace && decision.action() != ElectricPairs.Action.SUPPRESS)
                        IndentCommands.indentLine(editor);
                    // Auto-newline on an originally blank line: the Enter
                    // decision splits the generated pair from the inside, so the
                    // caret never moves past the closer first.
                    if (wasBlank && editor.getBuffer().getBooleanProperty(Property.AUTO_NEWLINE))
                        newlineAndIndent(editor);
                }
                finally {
                    if (compoundEdit != null)
                        editor.endCompoundEdit(compoundEdit);
                }
            }
        }
        finally {
            editor.getBuffer().unlockWrite();
        }
        editor.moveCaretToDotCol();
    }

    private static void insertTypedChar(Editor editor, char c, boolean plain) {
        Buffer buffer = editor.getBuffer();
        boolean track = "()[]{}\"".indexOf(c) >= 0 && editor.getMark() == null
                && !editor.isPairingSuppressed() && buffer.getBooleanProperty(Property.STRICT_STRUCTURAL_EDITING);
        Line line = track ? editor.getDotLine() : null;
        int length = track ? line.length() : 0;
        int offset = track ? editor.getDotOffset() : 0;
        if (plain)
            plainInsert(editor, c);
        else
            editor.insertChar(c);
        // A caret past the end of the line pads it before the character goes in.
        int inserted = editor.getDotOffset() - 1;
        if (track && editor.getDotLine() == line && inserted >= offset
                && line.length() - length == inserted - offset + 1 && line.charAt(inserted) == c
                && line.getText().substring(offset, inserted).isBlank())
            buffer.rememberProvisionalDelimiter(editor.getDot());
    }

    /** The ordinary insertion: a selection is replaced, wrap may reflow. */
    private static void plainInsert(Editor editor, char c) {
        if (editor.getMark() != null) {
            CompoundEdit compoundEdit = editor.beginCompoundEdit();
            editor.deleteRegion();
            editor.insertChar(c);
            editor.endCompoundEdit(compoundEdit);
        } else if (editor.getBuffer().getBooleanProperty(Property.WRAP)
                && editor.getDotCol() >= editor.getBuffer().getIntegerProperty(Property.WRAP_COL)) {
            CompoundEdit compoundEdit = editor.beginCompoundEdit();
            editor.insertChar(c);
            new WrapText(editor).wrapLine();
            editor.endCompoundEdit(compoundEdit);
        } else
            editor.insertChar(c);
    }

    /**
     * Insert a pair with the caret between: one undo step for both
     * characters. {@link Editor#insertChar} adds its own LINE_EDIT, so
     * the compound edit is what makes the two inserts one step. The
     * caret is synced here because the caller's epilogue is bypassed.
     */
    private static void insertPair(Editor editor, char opener, char closer) {
        CompoundEdit compoundEdit = editor.beginCompoundEdit();
        editor.insertChar(opener);
        editor.insertChar(closer);
        editor.addUndo(SimpleEdit.MOVE);
        editor.getDot().skip(-1);
        editor.endCompoundEdit(compoundEdit);
        editor.moveCaretToDotCol();
    }

    /** Step over the closer under the caret; the text does not change. */
    private static void typeOverCloser(Editor editor) {
        editor.addUndo(SimpleEdit.MOVE);
        editor.getDot().skip(1);
        editor.moveCaretToDotCol();
    }

    /**
     * Wrap the selection in a pair, leaving the caret after the opener:
     * insert the closer at the end of the region, then the opener at
     * its start, in one edit. {@code insertParentheses} shares it.
     */
    static void wrapSelection(Editor editor, char opener, char closer) {
        if (SexpCommands.wrapSelection(editor, opener, closer))
            return;
        boolean parensRequireSpaces =
                opener == '(' && editor.getBuffer().getBooleanProperty(Property.PARENS_REQUIRE_SPACES);
        CompoundEdit compoundEdit = editor.beginCompoundEdit();
        Position begin, end;
        if (editor.getMark().isBefore(editor.getDot())) {
            begin = new Position(editor.getMark());
            end = new Position(editor.getDot());
        } else {
            begin = new Position(editor.getDot());
            end = new Position(editor.getMark());
        }
        editor.addUndo(SimpleEdit.MOVE);
        editor.setMark(null);
        editor.getDot().moveTo(end);
        if (parensRequireSpaces)
            editor.insertChar(' ');
        editor.insertChar(closer);
        editor.addUndo(SimpleEdit.MOVE);
        editor.getDot().moveTo(begin);
        editor.insertChar(opener);
        if (parensRequireSpaces)
            editor.insertChar(' ');
        editor.endCompoundEdit(compoundEdit);
        editor.moveCaretToDotCol();
    }

    public static void insertByte(Editor editor) {
        if (!editor.checkReadOnly())
            return;
        String input = InputDialog.showInputDialog(editor, "Byte:", "Insert Byte");
        if (input == null || input.length() == 0)
            return;
        editor.repaintNow();
        int c = Editor.parseNumericInput(input);
        if (c >= 0 && c <= 255) {
            byte[] bytes = new byte[1];
            bytes[0] = (byte) c;
            String encoding = Editor.preferences().getStringProperty(Property.DEFAULT_ENCODING);
            try {
                String s = new String(bytes, encoding);
                editor.insertChar(s.charAt(0));
            }
            catch (UnsupportedEncodingException e) {
                Log.error(e);
                MessageDialog.showMessageDialog(editor, "Unsupported encoding \"" + encoding + "\"", "Insert Byte");
            }
        } else
            MessageDialog.showMessageDialog(editor, "Invalid byte \"" + input + "\"", "Insert Byte");
    }

    public static void stamp(Editor editor) {
        if (!editor.checkReadOnly())
            return;
        Date now = new Date(System.currentTimeMillis());
        String dateString = null;
        String stampFormat = editor.getBuffer().getStringProperty(Property.STAMP_FORMAT);
        if (stampFormat != null) {
            try {
                SimpleDateFormat df = new SimpleDateFormat(stampFormat);
                dateString = df.format(now);
            }
            catch (IllegalArgumentException e) {
                // Fall through...
            }
        }
        if (dateString == null) {
            SimpleDateFormat df = new SimpleDateFormat("MMM d yyyy h:mm a");
            dateString = df.format(now);
        }
        try {
            editor.getBuffer().lockWrite();
        }
        catch (InterruptedException e) {
            Log.error(e);
            return;
        }
        try {
            if (!editor.checkEditAllowed())
                return;
            CompoundEdit compoundEdit = editor.beginCompoundEdit();
            try {
                if (!deleteForReplacement(editor))
                    return;
                editor.fillToCaret();
                editor.addUndo(SimpleEdit.INSERT_STRING);
                editor.insertStringInternal(dateString);
                editor.getBuffer().modified();
            } finally {
                editor.endCompoundEdit(compoundEdit);
            }
            editor.moveCaretToDotCol();
            Editor.updateInAllEditors(editor.getDotLine());
        }
        finally {
            editor.getBuffer().unlockWrite();
        }
    }

    public static void undo(Editor editor) {
        try {
            editor.getBuffer().lockWrite();
        }
        catch (InterruptedException e) {
            Log.error(e);
            return;
        }
        editor.setWaitCursor();
        try {
            editor.getBuffer().undo();
            editor.checkDotInOtherFrames();
            editor.setCurrentCommand(COMMAND_UNDO);
        }
        catch (RuntimeException e) {
            Log.error(e);
        }
        finally {
            editor.getBuffer().unlockWrite();
            editor.setDefaultCursor();
        }
    }

    public static void redo(Editor editor) {
        try {
            editor.getBuffer().lockWrite();
        }
        catch (InterruptedException e) {
            Log.error(e);
            return;
        }
        editor.setWaitCursor();
        try {
            editor.getBuffer().redo();
            editor.checkDotInOtherFrames();
        }
        catch (RuntimeException e) {
            Log.error(e);
        }
        finally {
            editor.getBuffer().unlockWrite();
            editor.setDefaultCursor();
        }
    }

    public static void insertKeyText(Editor editor) {
        if (!editor.checkReadOnly())
            return;
        editor.setInsertingKeyText(true); // The real work is done in handleKeyEvent.
    }

    static void insertKeyTextInternal(Editor editor, char keyChar, int keyCode, int modifiers) {
        Log.debug("keycode = 0x" + Integer.toString(keyCode, 16));
        Log.debug("modifiers = 0x" + Integer.toString(modifiers, 16));
        Log.debug("character = " + String.valueOf(keyChar));
        Log.debug("character = 0x" + Integer.toString((int) keyChar, 16));

        editor.setInsertingKeyText(false);

        editor.getBuffer().withWriteLock(() -> {
            if (!editor.checkEditAllowed())
                return;
            KeyMapping km;
            if (keyCode != 0)
                km = new KeyMapping(keyCode, modifiers, null);
            else
                km = new KeyMapping(keyChar, null);

            CompoundEdit compoundEdit = editor.beginCompoundEdit();
            try {
                if (!deleteForReplacement(editor))
                    return;
                editor.fillToCaret();
                editor.addUndo(SimpleEdit.INSERT_STRING);
                editor.insertStringInternal(km.toString());
                editor.getBuffer().modified();
                editor.moveCaretToDotCol();
            } finally {
                editor.endCompoundEdit(compoundEdit);
            }
        });
    }

    /**
     * Arms the next key to be inserted as itself; {@link #quotedInsertKey} takes it.
     * Vim's insert mode takes it on its own literal path, as CTRL-V, so '.' repeats it.
     */
    public static void quotedInsert(Editor editor) {
        if (!editor.checkReadOnly())
            return;
        if (editor.getInputHandler() instanceof VimInputHandler vim) {
            if (!vim.quoteNextKey()) {
                editor.status("Quoted insert is for insert mode: there Ctrl-V or Alt Q inserts the next character as itself");
                return;
            }
        } else {
            editor.setQuotedInsert(true);
        }
        editor.status("Quoted insert: type the character to insert");
    }

    /**
     * The key after quotedInsert: its character goes in as itself, with no pairing,
     * type-over, closer suppression or electric behavior. Tab inserts a tab; Escape
     * and any other key without a character cancel. True when the key is used up.
     */
    static boolean quotedInsertKey(Editor editor, JEvent event) {
        final char c = event.getKeyChar();
        final int modifiers = event.getModifiers();
        if (event.getID() == JEvent.KEY_PRESSED) {
            if (event.getKeyCode() == KeyEvent.VK_TAB && modifiers == 0) {
                editor.setQuotedInsert(false);
                insertQuoted(editor, '\t');
                return true;
            }
            if (waitsForCharacter(event.getKeyCode(), c, modifiers))
                return false;
            editor.setQuotedInsert(false);
            editor.status("Quoted insert cancelled");
            return true;
        }
        if (event.getID() != JEvent.KEY_TYPED)
            return false;
        editor.setQuotedInsert(false);
        if (c != KeyEvent.CHAR_UNDEFINED && !Character.isISOControl(c))
            insertQuoted(editor, c);
        return true;
    }

    /**
     * Whether a press can lead to a typed character. Some platforms supply
     * CHAR_UNDEFINED for a printable key, leaving its character to KEY_TYPED.
     */
    public static boolean waitsForCharacter(int keyCode, char c, int modifiers) {
        if (keyCode == KeyEvent.VK_ALT_GRAPH || keyCode == KeyEvent.VK_CAPS_LOCK || keyCode == KeyEvent.VK_COMPOSE
                || keyCode >= KeyEvent.VK_DEAD_GRAVE && keyCode <= KeyEvent.VK_DEAD_SEMIVOICED_SOUND)
            return true;
        if ((modifiers & ~SHIFT_MASK) == 0) {
            if (keyCode == KeyEvent.VK_ESCAPE || keyCode == KeyEvent.VK_TAB)
                return false;
            if (c != KeyEvent.CHAR_UNDEFINED)
                return !Character.isISOControl(c);
            return keyCode >= KeyEvent.VK_0 && keyCode <= KeyEvent.VK_9
                    || keyCode >= KeyEvent.VK_A && keyCode <= KeyEvent.VK_Z
                    || keyCode >= KeyEvent.VK_NUMPAD0 && keyCode <= KeyEvent.VK_DIVIDE
                    || keyCode >= KeyEvent.VK_AMPERSAND && keyCode <= KeyEvent.VK_QUOTEDBL
                    || keyCode >= KeyEvent.VK_AT && keyCode <= KeyEvent.VK_UNDERSCORE
                    || keyCode >= 0x01000000 // extended character key codes
                    || switch (keyCode) {
                        case KeyEvent.VK_SPACE, KeyEvent.VK_COMMA, KeyEvent.VK_MINUS, KeyEvent.VK_PERIOD,
                                KeyEvent.VK_SLASH, KeyEvent.VK_SEMICOLON, KeyEvent.VK_EQUALS,
                                KeyEvent.VK_OPEN_BRACKET, KeyEvent.VK_BACK_SLASH, KeyEvent.VK_CLOSE_BRACKET,
                                KeyEvent.VK_BACK_QUOTE, KeyEvent.VK_QUOTE, KeyEvent.VK_LESS, KeyEvent.VK_GREATER,
                                KeyEvent.VK_BRACELEFT, KeyEvent.VK_BRACERIGHT -> true;
                        default -> false;
                    };
        }
        return (modifiers & CTRL_MASK) != 0 && (modifiers & ALT_MASK) != 0
                && c != KeyEvent.CHAR_UNDEFINED && !Character.isISOControl(c);
    }

    private static void insertQuoted(Editor editor, char c) {
        if (Editor.isRecordingMacro())
            Macro.recordLiteral(editor, c);
        insertLiteral(editor, c);
    }

    /** Inserts c as itself: read-only buffers, column selections and protected input still refuse it. */
    public static void insertLiteral(Editor editor, char c) {
        if (editor.isColumnSelection()) {
            editor.notSupportedForColumnSelections();
            return;
        }
        if (!editor.checkReadOnly())
            return;
        editor.getBuffer().withWriteLock(() -> {
            editor.getBuffer().clearProvisionalDelimiter();
            if (editor.checkEditAllowed())
                plainInsert(editor, c);
        });
        editor.moveCaretToDotCol();
    }

    /** Why a typed closer went in as nothing, and how to insert it anyway. */
    private static String closerHint(Editor editor, char closer) {
        final boolean vim = editor.getInputHandler() != null;
        return "A closer already waits here; " + (vim ? "Ctrl-V " : "Alt Q ") + closer
                + " inserts one anyway (see " + (vim ? ":" : "Alt X ") + "help structural-editing#quoted-insert)";
    }

    public static void whatChar(Editor editor) {
        if (editor.getDot().getOffset() < editor.getDot().getLineLength()) {
            char c = editor.getDotChar();
            StringBuilder sb = new StringBuilder(Integer.toString(c));
            sb.append("  0x");
            sb.append(Integer.toHexString(c));
            if (c >= ' ' && c < 0x7f) {
                sb.append("  '");
                if (c == '\'')
                    sb.append('\\');
                sb.append(c);
                sb.append('\'');
            }
            editor.status(sb.toString());
        }
    }
}
