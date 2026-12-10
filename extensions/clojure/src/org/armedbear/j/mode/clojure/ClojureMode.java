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
import java.util.List;
import java.util.concurrent.CompletionStage;
import org.armedbear.j.AbstractMode;
import org.armedbear.j.Buffer;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCandidate;
import org.armedbear.j.CompletionRequest;
import org.armedbear.j.Editor;
import org.armedbear.j.Expression;
import org.armedbear.j.FollowLink;
import org.armedbear.j.Formatter;
import org.armedbear.j.GlobalTag;
import org.armedbear.j.KeyMap;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.Line;
import org.armedbear.j.Menu;
import org.armedbear.j.Mode;
import org.armedbear.j.NavigationComponent;
import org.armedbear.j.Position;
import org.armedbear.j.Property;
import org.armedbear.j.Region;
import org.armedbear.j.SidebarTagTree;
import org.armedbear.j.SyntaxIterator;
import org.armedbear.j.StructuralEditing;
import org.armedbear.j.SystemBuffer;
import org.armedbear.j.Tagger;
import org.armedbear.j.TextLink;
import org.armedbear.j.View;
import org.armedbear.j.extension.clojure.ClojureDocumentation;

public final class ClojureMode extends AbstractMode implements Mode {
    public static final String NAME = "Clojure";

    private static final ClojureIndentPreferences INDENTS = new ClojureIndentPreferences(Editor.preferences());

    private ClojureMode(int id) {
        super(id, NAME);
        setProperty(Property.INDENT_SIZE, 2);
        setProperty(Property.HIGHLIGHT_BRACKETS, true);
        setProperty(Property.RAINBOW_DELIMITERS, true);
        // Enter between empty delimiters is an ordinary split unless the user opts in.
        setProperty(Property.ELECTRIC_PAIRS_OPEN_LINE, false);
        setProperty(Property.STRICT_STRUCTURAL_EDITING, true);
    }

    public static ClojureMode create(int id) {
        return new ClojureMode(id);
    }

    public static ClojureMode getMode() {
        return Editor.getModeList().getModeFromModeName(NAME) instanceof ClojureMode mode ? mode : null;
    }

    /** Preference keys for the nREPL protocol journal, read at each connect. */
    public static final String LOG_MESSAGES = "ClojureMode.logMessages";
    public static final String LOG_MESSAGES_MAX_BYTES = "ClojureMode.logMessagesMaxBytes";
    public static final String LOG_MESSAGES_MAX_ENTRIES = "ClojureMode.logMessagesMaxEntries";
    public static final String LOG_MESSAGES_MAX_SNIPPET_BYTES = "ClojureMode.logMessagesMaxSnippetBytes";

    /** Whether full protocol tracing is recorded; off by default. */
    public static boolean logMessages() {
        return Editor.preferences().getBooleanProperty(LOG_MESSAGES, false);
    }

    /** Retained journal bytes; 2 MiB by default. */
    public static int logMessagesMaxBytes() {
        return positiveInteger(LOG_MESSAGES_MAX_BYTES, 2 * 1024 * 1024);
    }

    /** Retained journal entries; 10,000 by default. */
    public static int logMessagesMaxEntries() {
        return positiveInteger(LOG_MESSAGES_MAX_ENTRIES, 10_000);
    }

    /** Bytes kept per payload snippet; 16 KiB by default. */
    public static int logMessagesMaxSnippetBytes() {
        return positiveInteger(LOG_MESSAGES_MAX_SNIPPET_BYTES, 16 * 1024);
    }

    /** Seconds a namespace setup may run before it is reported as still running. */
    public static final String SLOW_SETUP_SECONDS = "ClojureMode.slowSetupSeconds";

    /** The slow namespace-setup notice threshold; 60 seconds by default. */
    public static int slowSetupSeconds() {
        return positiveInteger(SLOW_SETUP_SECONDS, 60);
    }

    /** Whether an evaluated form's value is shown after it in the source buffer. */
    public static final String INLINE_EVAL_RESULTS = "ClojureMode.inlineEvalResults";

    /** Inline eval results; on by default. */
    public static boolean inlineEvalResults() {
        return Editor.preferences().getBooleanProperty(INLINE_EVAL_RESULTS, true);
    }

    /** Whether a source file opens with its top-level (comment ...) forms folded. */
    public static final String FOLD_COMMENT_FORMS = "ClojureMode.foldCommentForms";

    /** Comment forms folded on open; on by default. */
    public static boolean foldCommentForms() {
        return Editor.preferences().getBooleanProperty(FOLD_COMMENT_FORMS, true);
    }

    /** The shadow-cljs build cljSelectCljsBuild offers first. */
    public static final String CLJS_BUILD = "ClojureMode.cljsBuild";

    /** The configured build id without its colon, or null to offer the first build in shadow-cljs.edn. */
    public static String cljsBuild() {
        String value = Editor.preferences().getStringProperty(CLJS_BUILD);
        if (value == null || value.isBlank())
            return null;
        String build = value.strip();
        return build.startsWith(":") ? build.substring(1) : build;
    }

    /** A positive integer preference; a missing, malformed or non-positive value reads as the default. */
    private static int positiveInteger(String key, int defaultValue) {
        String value = Editor.preferences().getStringProperty(key);
        if (value == null)
            return defaultValue;
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 ? parsed : defaultValue;
        }
        catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * Build a prompt-free source view of the REPL's editable input. The
     * indentation spec is supplied here so the package-private
     * {@link ClojureIndentSpec} stays internal; the caller passes the source
     * lines, the display column where the first line's code begins, the
     * source revision, the dialect and the tab width.
     */
    public static ClojureReplSourceView buildReplSourceView(List<String> lines, int origin,
            long revision, String dialect, int tabWidth) {
        return ClojureReplSourceView.build(lines, origin, revision, INDENTS.current(), dialect, tabWidth);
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
    public StructuralEditing getStructuralEditing() {
        return ClojureStructuralEditing.INSTANCE;
    }

    @Override
    public boolean isPairDelimiter(Buffer buffer, Line line, int offset, char delimiter) {
        return ClojureStructuralEditing.delimiter(buffer, line, offset, delimiter);
    }

    /** No word guard: an opener or quote after a symbol starts a new form, as in paredit and smartparens. */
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
        return new ClojureIndentation(this, buffer, INDENTS.current(), false);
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
        try (ClojureIndentation scope = new ClojureIndentation(this, buffer, INDENTS.current(), false)) {
            return scope.getCorrectIndentation(line, buffer);
        }
        finally {
            buffer.unlockRead();
        }
    }

    @Override
    public void populateModeMenu(Editor editor, Menu menu) {
        org.armedbear.j.extension.clojure.ClojureMenus.populate(editor, menu, true);
    }

    @Override
    public boolean isTaggable() {
        return true;
    }

    @Override
    public Tagger getTagger(SystemBuffer buffer) {
        return new ClojureTagger(buffer, this);
    }

    /** Each ns heads the definitions after it; definitions before any ns stay at the root. */
    @Override
    public NavigationComponent getSidebarComponent(Editor editor) {
        final View view = editor.getCurrentView();
        if (view == null)
            return null;
        if (!(view.getSidebarComponent() instanceof SidebarTagTree))
            view.setSidebarComponent(
                new SidebarTagTree(editor, tag -> tag instanceof ClojureTag clojureTag && clojureTag.isNamespace() ? 0 : 1));
        return view.getSidebarComponent();
    }

    @Override
    public GlobalTag createGlobalTag(String name, String signature, String filename, String canonicalSignature) {
        return ClojureGlobalTag.create(name, signature, filename, canonicalSignature);
    }

    @Override
    public boolean isQualifiedName(String name) {
        // Tag matching has no separate class/member name in Clojure.
        return false;
    }

    @Override
    public Expression getExpressionAtDot(Editor editor, boolean exact) {
        if (editor.getDot() == null)
            return null;
        // A tag query can precede idle's refresh of carried string/regex flags.
        editor.getBuffer().refreshParse();
        Position begin = editor.getMark() == null ? editor.getDot() : new Region(editor).getBegin();
        String identifier = ClojureIdentifiers.nearbyIdentifier(begin.getLine(), begin.getOffset());
        return identifier == null ? null : new Expression(identifier);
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
    public void showDocumentationAtPoint(Editor editor) {
        org.armedbear.j.extension.clojure.ClojureDocumentation.show(editor);
    }

    @Override
    public void findDefinitionAtDot(Editor editor) {
        org.armedbear.j.extension.clojure.ClojureDefinitions.goTo(editor);
    }

    /** A URL, else where the runtime placed the symbol, else where the tags do. */
    @Override
    public TextLink getLinkAt(Editor editor, Position pos) {
        TextLink url = FollowLink.urlAt(pos.getLine().getText(), pos.getOffset());
        if (url != null)
            return url;
        TextLink runtime = runtimeLinkAt(editor, pos);
        return runtime != null ? runtime : FollowLink.definitionAt(editor, pos);
    }

    /** The runtime's cached link for the symbol at pos; asks in the background when there is none. */
    static TextLink runtimeLinkAt(Editor editor, Position pos) {
        Position start = ClojureIdentifiers.symbolStart(pos.getLine(), pos.getOffset());
        if (start == null)
            return null;
        String name = ClojureIdentifiers.identifier(pos.getLine(), pos.getOffset());
        return org.armedbear.j.extension.clojure.ClojureDefinitions.cachedLink(editor, start, name);
    }

    /** Whether a symbol the runtime could resolve is at pos: not a keyword, %arg or literal. */
    public static boolean isSymbolAt(Position pos) {
        return pos != null && ClojureIdentifiers.symbolStart(pos.getLine(), pos.getOffset()) != null;
    }

    @Override
    public boolean supportsCompletions() {
        return true;
    }

    /**
     * Captures the reader prefix, governing namespace and the source path on
     * the EDT; the completion worker resolves the project from the path.
     * Null when the caret is not at a completable reader token.
     */
    @Override
    public CompletionRequest getCompletionRequest(Editor editor) {
        return ClojureCompletionCapture.source(editor);
    }

    @Override
    public CompletionStage<List<CompletionCandidate>> getCompletions(
            CompletionRequest request, CancellationToken cancellation) {
        return org.armedbear.j.extension.clojure.ClojureCompletions.complete(request, cancellation);
    }

    @Override
    public CompletionStage<String> getCompletionDocumentation(
            CompletionRequest request, CompletionCandidate candidate, CancellationToken cancellation) {
        return org.armedbear.j.extension.clojure.ClojureCompletions.documentation(request, candidate, cancellation);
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
        return org.armedbear.j.extension.clojure.ClojureCommands.projectJdkHome(editor);
    }

    @Override
    protected void setKeyMapDefaults(KeyMap km) {
        km.mapKey(KeyEvent.VK_SPACE, CTRL_MASK, "completeAtPoint");
        km.mapKey(KeyEvent.VK_F, CTRL_MASK | ALT_MASK, "forwardSexp");
        km.mapKey(KeyEvent.VK_B, CTRL_MASK | ALT_MASK, "backwardSexp");
        km.mapKey(KeyEvent.VK_SPACE, CTRL_MASK | ALT_MASK, "markSexp");
        km.mapKey(KeyEvent.VK_M, CTRL_MASK | SHIFT_MASK, "expandSelection");
        km.mapKey(KeyEvent.VK_D, CTRL_MASK | ALT_MASK, "downList");
        km.mapKey(KeyEvent.VK_U, CTRL_MASK | ALT_MASK, "backwardUpList");
        km.mapKey(KeyEvent.VK_TAB, 0, "tab");
        km.mapKey(KeyEvent.VK_TAB, CTRL_MASK, "insertTab");
        km.mapKey(KeyEvent.VK_ENTER, 0, "newlineAndIndent");
        km.mapKey(KeyEvent.VK_PERIOD, ALT_MASK, "findDefinitionAtDot");
        km.mapKey(VK_MOUSE_1, CTRL_MASK, "cljFollowLink");
        km.mapKey(KeyEvent.VK_L, CTRL_MASK | SHIFT_MASK, "listTags");
        // Evaluation as Lisp mode binds it: Ctrl Alt X and R are its evalDefunLisp
        // and evalRegionLisp, Ctrl Alt C the REPL's interrupt, Alt F1 its hyperspec.
        km.mapKey(KeyEvent.VK_X, CTRL_MASK | ALT_MASK, "cljEvalDefn");
        km.mapKey(KeyEvent.VK_R, CTRL_MASK | ALT_MASK, "cljEvalRegion");
        km.mapKey(KeyEvent.VK_E, CTRL_MASK | ALT_MASK, "cljEvalLastExpression");
        km.mapKey(KeyEvent.VK_K, CTRL_MASK | ALT_MASK, "cljLoadFile");
        km.mapKey(KeyEvent.VK_C, CTRL_MASK | ALT_MASK, "cljInterrupt");
        km.mapKey(KeyEvent.VK_Z, CTRL_MASK | ALT_MASK, "cljShowRepl");
        km.mapKey(KeyEvent.VK_F1, ALT_MASK, "cljDoc");
    }

    /** Conjure's mappings under the local leader, in vim's modal editing. */
    @Override
    public String getVimKeyMapResource() {
        return "clojure-vim-keymap.conf";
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

    @Override
    public boolean isFoldStart(Buffer buffer, Line line) {
        return ClojureFolds.isFoldStart(buffer, line);
    }

    @Override
    public Line[] getFoldBelow(Buffer buffer, Line line) {
        return ClojureFolds.getFoldBelow(buffer, line);
    }

    @Override
    public Line[] getFoldRange(Editor editor, Line line) {
        return ClojureFolds.getFoldRange(editor.getBuffer(), line);
    }

    @Override
    public List<Line[]> openFolds(Buffer buffer) {
        return ClojureFolds.openFolds(buffer);
    }

    @Override
    public void foldAll(Editor editor) {
        ClojureFolds.foldAll(editor);
    }
}
