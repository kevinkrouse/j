/*
 * ClojureReplMode.java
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

import java.util.List;
import java.util.concurrent.CompletionStage;
import org.armedbear.j.AbstractMode;
import org.armedbear.j.Buffer;
import org.armedbear.j.CompletionCandidate;
import org.armedbear.j.CompletionRequest;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.Editor;
import org.armedbear.j.FollowLink;
import org.armedbear.j.Formatter;
import org.armedbear.j.KeyMap;
import org.armedbear.j.Line;
import org.armedbear.j.Menu;
import org.armedbear.j.Mode;
import org.armedbear.j.PairMatcher;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.ReadlineCommands;
import org.armedbear.j.StructuralEditing;
import org.armedbear.j.SyntaxIterator;
import org.armedbear.j.TextLink;
import org.armedbear.j.extension.clojure.ClojureCommands;
import org.armedbear.j.extension.clojure.ClojureCompletionContext;
import org.armedbear.j.extension.clojure.ClojureCompletions;
import org.armedbear.j.extension.clojure.ClojureDocumentation;
import org.armedbear.j.extension.clojure.ClojureReplBuffer;
import org.armedbear.j.extension.clojure.ClojureReplCommands;

/**
 * The interactive Clojure REPL mode. It owns the REPL's keymap and
 * transcript presentation, applying the Clojure lexer and indentation to the
 * live input without interpreting transcript flags as Clojure parser flags.
 *
 * <p>Typed pairs work in live CODE input only, through the same delimiter-role,
 * character-literal, wrapping and deletion policies as Clojure files; the
 * shared {@link ClojureStructuralEditing} adapter maps every position through
 * the source view, never reading transcript offsets as code. The formatter
 * reports transcript and prompt text as OPAQUE, and raw stdin turns assists
 * off, so neither ever pairs. Bracket matching and rainbow depths work
 * through the source-view-backed pair matcher.
 */
public final class ClojureReplMode extends AbstractMode implements Mode {
    public static final String NAME = "ClojureREPL";
    private final KeyMap insertKeyMap = new KeyMap();
    private final KeyMap rawInsertKeyMap = new KeyMap();

    private ClojureReplMode(int id) {
        super(id, NAME);
        ReadlineCommands.bind(insertKeyMap);
        insertKeyMap.mapKey(java.awt.event.KeyEvent.VK_SPACE, java.awt.event.KeyEvent.CTRL_MASK, "completeAtPoint");
        ReadlineCommands.bind(rawInsertKeyMap);
        rawInsertKeyMap.mapKey(java.awt.event.KeyEvent.VK_D, java.awt.event.KeyEvent.CTRL_MASK, "replEof");
        setProperty(Property.INDENT_SIZE, 2);
        setProperty(Property.HIGHLIGHT_BRACKETS, true);
        setProperty(Property.RAINBOW_DELIMITERS, true);
        // Enter between empty delimiters is an ordinary split unless the
        // REPL opts in on its own; the file mode's property does not apply.
        setProperty(Property.ELECTRIC_PAIRS_OPEN_LINE, false);
        setProperty(Property.STRICT_STRUCTURAL_EDITING, true);
    }

    public static ClojureReplMode create(int id) {
        return new ClojureReplMode(id);
    }

    public static ClojureReplMode getMode() {
        return Editor.getModeList().getModeFromModeName(NAME) instanceof ClojureReplMode mode ? mode : null;
    }

    @Override
    public Formatter getFormatter(Buffer buffer) {
        if (buffer instanceof ClojureReplBuffer repl)
            return new ClojureReplFormatter(repl);
        return new ClojureReplFormatter(null);
    }

    @Override
    public void showDocumentationAtPoint(Editor editor) {
        org.armedbear.j.extension.clojure.ClojureDocumentation.show(editor);
    }

    @Override
    public void findDefinitionAtDot(Editor editor) {
        org.armedbear.j.extension.clojure.ClojureDefinitions.goTo(editor);
    }

    /** A URL, else where the runtime placed the symbol in live input. */
    @Override
    public TextLink getLinkAt(Editor editor, Position pos) {
        TextLink url = FollowLink.urlAt(pos.getLine().getText(), pos.getOffset());
        return url != null ? url : ClojureMode.runtimeLinkAt(editor, pos);
    }

    @Override
    public boolean supportsCompletions() {
        return true;
    }

    // The REPL's code is Clojure source: it follows ClojureMode's settings, or the
    // shared defaults when that mode is not registered (a bare test harness).
    @Override
    public boolean completesAsYouType() {
        ClojureMode mode = ClojureMode.getMode();
        return mode == null ? supportsCompletions() && getBooleanProperty(Property.COMPLETE_AS_YOU_TYPE)
                : mode.completesAsYouType();
    }

    @Override
    public int completeAsYouTypeDelay() {
        ClojureMode mode = ClojureMode.getMode();
        return mode == null ? Math.max(0, getIntegerProperty(Property.COMPLETE_AS_YOU_TYPE_DELAY))
                : mode.completeAsYouTypeDelay();
    }

    @Override
    public boolean showsCompletionDocumentation() {
        ClojureMode mode = ClojureMode.getMode();
        return mode == null ? getBooleanProperty(Property.COMPLETION_DOCUMENTATION)
                : mode.showsCompletionDocumentation();
    }

    @Override
    public CompletionRequest getCompletionRequest(Editor editor) {
        if (!(editor.getBuffer() instanceof ClojureReplBuffer repl) || !repl.hasLiveInput()
                || repl.inputMode() != ClojureReplBuffer.InputMode.CODE)
            return null;
        ClojureReplSourceView view = repl.sourceView();
        if (view == null)
            return null;
        Position dot = editor.getDot();
        if (dot == null || editor.getMark() != null || repl.isBusy() || repl.isReadOnly()
                || dot.getOffset() > dot.getLine().length()
                || editor.getDisplay().getAbsoluteCaretCol() != repl.getCol(dot.getLine(), dot.getOffset()))
            return null;
        int sourceLine = repl.sourceLineIndexOf(dot.getLine());
        if (sourceLine < 0)
            return null;
        int offsetInLine = sourceLine == 0
                ? Math.max(0, dot.getOffset() - repl.promptOrigin())
                : dot.getOffset();
        int sourceOffset = view.sourceOffset(sourceLine, offsetInLine);
        String prefix = view.identifierPrefix(sourceOffset);
        if (prefix.isEmpty())
            return null;
        return new CompletionRequest(view.index().source().text(0, view.index().length()),
                view.revision(), sourceOffset, prefix, ClojureCompletionContext.replContext(repl));
    }

    @Override
    public CompletionStage<List<CompletionCandidate>> getCompletions(
            CompletionRequest request, CancellationToken cancellation) {
        return ClojureCompletions.complete(request, cancellation);
    }

    @Override
    public CompletionStage<String> getCompletionDocumentation(
            CompletionRequest request, CompletionCandidate candidate, CancellationToken cancellation) {
        return ClojureCompletions.documentation(request, candidate, cancellation);
    }

    @Override
    public CompletionStage<String> getQuickDocumentation(Editor editor, CancellationToken token) {
        return ClojureDocumentation.quick(editor, token);
    }

    @Override
    public CompletionStage<String> getLinkedDocumentation(Editor editor, String link, CancellationToken token) {
        return ClojureDocumentation.linked(editor, link, token);
    }

    @Override
    public CompletionStage<java.nio.file.Path> getProjectJdkHome(Editor editor) {
        return ClojureCommands.projectJdkHome(editor);
    }

    @Override
    protected void setKeyMapDefaults(KeyMap km) {
        ReadlineCommands.bind(km);
        km.mapKey(java.awt.event.KeyEvent.VK_SPACE, java.awt.event.KeyEvent.CTRL_MASK, "completeAtPoint");
        km.mapKey(java.awt.event.KeyEvent.VK_ENTER, 0, "replEnter");
        km.mapKey(java.awt.event.KeyEvent.VK_ENTER, java.awt.event.KeyEvent.CTRL_MASK, "replNewline");
        km.mapKey(java.awt.event.KeyEvent.VK_J, java.awt.event.KeyEvent.CTRL_MASK, "replNewline");
        km.mapKey(java.awt.event.KeyEvent.VK_TAB, 0, "replTab");
        km.mapKey(java.awt.event.KeyEvent.VK_P, java.awt.event.KeyEvent.CTRL_MASK, "replPreviousInput");
        km.mapKey(java.awt.event.KeyEvent.VK_N, java.awt.event.KeyEvent.CTRL_MASK, "replNextInput");
        km.mapKey(java.awt.event.KeyEvent.VK_D, java.awt.event.KeyEvent.CTRL_MASK, "replEof");
        km.mapKey(java.awt.event.KeyEvent.VK_F, java.awt.event.KeyEvent.CTRL_MASK | java.awt.event.KeyEvent.ALT_MASK,
                "forwardSexp");
        km.mapKey(java.awt.event.KeyEvent.VK_B, java.awt.event.KeyEvent.CTRL_MASK | java.awt.event.KeyEvent.ALT_MASK,
                "backwardSexp");
        km.mapKey(java.awt.event.KeyEvent.VK_SPACE, java.awt.event.KeyEvent.CTRL_MASK | java.awt.event.KeyEvent.ALT_MASK,
                "markSexp");
        km.mapKey(java.awt.event.KeyEvent.VK_M, java.awt.event.KeyEvent.CTRL_MASK | java.awt.event.KeyEvent.SHIFT_MASK,
                "expandSelection");
        km.mapKey(java.awt.event.KeyEvent.VK_D, java.awt.event.KeyEvent.CTRL_MASK | java.awt.event.KeyEvent.ALT_MASK,
                "downList");
        km.mapKey(java.awt.event.KeyEvent.VK_U, java.awt.event.KeyEvent.CTRL_MASK | java.awt.event.KeyEvent.ALT_MASK,
                "backwardUpList");
        km.mapKey(java.awt.event.KeyEvent.VK_C, java.awt.event.KeyEvent.CTRL_MASK | java.awt.event.KeyEvent.ALT_MASK,
                "replInterrupt");
        km.mapKey(java.awt.event.KeyEvent.VK_ESCAPE, 0, "shellEscape");
        km.mapKey(java.awt.event.KeyEvent.VK_PERIOD, java.awt.event.KeyEvent.ALT_MASK, "findDefinitionAtDot");
        km.mapKey(org.armedbear.j.Constants.VK_MOUSE_1, java.awt.event.KeyEvent.CTRL_MASK, "cljFollowLink");
    }

    @Override
    public PairMatcher getPairMatcher() {
        return ClojureReplPairMatcher.INSTANCE;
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
    public SyntaxIterator getSyntaxIterator(Position position) {
        return new ClojureSyntaxIterator(position);
    }

    @Override
    public KeyMap getInsertKeyMap() {
        return insertKeyMap;
    }

    @Override
    public KeyMap getInsertKeyMap(Buffer buffer) {
        return buffer instanceof ClojureReplBuffer repl
                && repl.inputMode() == ClojureReplBuffer.InputMode.RAW_STDIN ? rawInsertKeyMap : insertKeyMap;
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
        // Only live CODE continuation lines are reindented; transcript, the
        // prompt line and raw stdin keep their text. The source view is read
        // per line: it rebuilds lazily on the buffer's text revision, so a
        // region indent sees the lines it has already reindented.
        if (!(buffer instanceof ClojureReplBuffer repl) || !repl.hasLiveInput()
                || repl.inputMode() != ClojureReplBuffer.InputMode.CODE) {
            return new IndentationScope() {
                @Override
                public boolean preserve(Line line) {
                    return true;
                }
            };
        }
        return new IndentationScope() {
            @Override
            public int getCorrectIndentation(Line line, Buffer requestedBuffer) {
                return replIndentColumn(repl, line);
            }

            @Override
            public boolean preserve(Line line) {
                return replSourceLine(repl, line) < 0;
            }
        };
    }

    @Override
    public int getCorrectIndentation(Line line, Buffer buffer) {
        return buffer instanceof ClojureReplBuffer repl ? replIndentColumn(repl, line) : buffer.getIndentation(line);
    }

    /**
     * The source line index of a reindentable continuation line, or -1. The
     * prompt line (source line 0) is never reindented, its leading text being
     * the protected prompt; nor is a line that starts inside a string or
     * comment, whose leading whitespace is literal content.
     */
    private static int replSourceLine(ClojureReplBuffer repl, Line line) {
        int sourceLine = repl.sourceLineIndexOf(line);
        if (sourceLine <= 0)
            return -1;
        ClojureReplSourceView view = repl.sourceView();
        if (view == null || sourceLine >= view.lineCount()
                || view.contextAtSource(view.sourceOffset(sourceLine, 0)) != org.armedbear.j.LexicalContext.NEUTRAL)
            return -1;
        return sourceLine;
    }

    /**
     * The display-column target for a live continuation line, as replTab
     * computes it: the source view's display columns already include the
     * prompt width on the first line. Any other line keeps its current
     * indentation.
     */
    private static int replIndentColumn(ClojureReplBuffer repl, Line line) {
        int sourceLine = replSourceLine(repl, line);
        return sourceLine < 0 ? repl.getIndentation(line) : repl.sourceView().correctIndentColumn(sourceLine);
    }

    @Override
    public boolean acceptsLinePaste(Editor editor) {
        return false;
    }

    @Override
    public StructuralEditing getStructuralEditing() {
        return ClojureStructuralEditing.INSTANCE;
    }

    @Override
    public String getCommentStart() {
        return "; ";
    }

    /**
     * Reader semantics, as in {@link ClojureMode}: everything but whitespace,
     * commas, delimiters and reader macros continues a symbol. The completion
     * controller refreshes the popup only on identifier characters, and word
     * motions in the input should agree with the reader.
     */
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
    public void populateModeMenu(Editor editor, Menu menu) {
        org.armedbear.j.extension.clojure.ClojureMenus.populate(editor, menu, false);
    }

    @Override
    public boolean isTaggable() {
        return false;
    }
}
