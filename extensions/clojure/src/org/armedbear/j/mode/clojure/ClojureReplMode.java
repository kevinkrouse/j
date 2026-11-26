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
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.armedbear.j.AbstractMode;
import org.armedbear.j.Buffer;
import org.armedbear.j.CompletionCandidate;
import org.armedbear.j.CompletionRequest;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.Editor;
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
import org.armedbear.j.extension.clojure.ClojureReplBuffer;
import org.armedbear.j.extension.clojure.ClojureReplCommands;

/**
 * The interactive Clojure REPL mode. It owns the REPL's keymap and
 * transcript presentation, applying the Clojure lexer and indentation to the
 * live input without interpreting transcript flags as Clojure parser flags.
 *
 * <p>Auto-pairing is disabled until the separate Phase 1p safety policies are
 * installed: the default pair table is overridden with an empty table, so a
 * typed closer is never auto-inserted. Bracket matching and rainbow depths
 * still work through the source-view-backed pair matcher.
 */
public final class ClojureReplMode extends AbstractMode implements Mode {
    public static final String NAME = "ClojureREPL";
    private final KeyMap insertKeyMap = new KeyMap();
    private final KeyMap rawInsertKeyMap = new KeyMap();

    private ClojureReplMode(int id) {
        super(id, NAME);
        ReadlineCommands.bind(insertKeyMap);
        ReadlineCommands.bind(rawInsertKeyMap);
        rawInsertKeyMap.mapKey(java.awt.event.KeyEvent.VK_D, java.awt.event.KeyEvent.CTRL_MASK, "replEof");
        setProperty(Property.INDENT_SIZE, 2);
        setProperty(Property.HIGHLIGHT_BRACKETS, true);
        setProperty(Property.RAINBOW_DELIMITERS, true);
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
    public boolean supportsCompletions() {
        return true;
    }

    @Override
    public CompletionRequest getCompletionRequest(Editor editor) {
        if (!(editor.getBuffer() instanceof ClojureReplBuffer repl) || !repl.hasLiveInput())
            return null;
        ClojureReplSourceView view = repl.sourceView();
        if (view == null)
            return null;
        Position dot = editor.getDot();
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
                view.revision(), sourceOffset, prefix, Map.of("project", repl.projectKey()));
    }

    @Override
    public CompletionStage<List<CompletionCandidate>> getCompletions(
            CompletionRequest request, CancellationToken cancellation) {
        return CompletableFuture.completedFuture(List.of());
    }

    @Override
    protected void setKeyMapDefaults(KeyMap km) {
        ReadlineCommands.bind(km);
        km.mapKey(java.awt.event.KeyEvent.VK_ENTER, 0, "replEnter");
        km.mapKey(java.awt.event.KeyEvent.VK_ENTER, java.awt.event.KeyEvent.CTRL_MASK, "replNewline");
        km.mapKey(java.awt.event.KeyEvent.VK_J, java.awt.event.KeyEvent.CTRL_MASK, "replNewline");
        km.mapKey(java.awt.event.KeyEvent.VK_TAB, 0, "replTab");
        km.mapKey(java.awt.event.KeyEvent.VK_P, java.awt.event.KeyEvent.CTRL_MASK, "replPreviousInput");
        km.mapKey(java.awt.event.KeyEvent.VK_N, java.awt.event.KeyEvent.CTRL_MASK, "replNextInput");
        km.mapKey(java.awt.event.KeyEvent.VK_D, java.awt.event.KeyEvent.CTRL_MASK, "replEof");
        km.mapKey(java.awt.event.KeyEvent.VK_C, java.awt.event.KeyEvent.CTRL_MASK | java.awt.event.KeyEvent.ALT_MASK,
                "replInterrupt");
        km.mapKey(java.awt.event.KeyEvent.VK_ESCAPE, 0, "shellEscape");
    }

    @Override
    public String getPairs() {
        return "";
    }

    @Override
    public PairMatcher getPairMatcher() {
        return ClojureReplPairMatcher.INSTANCE;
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
    public IndentationScope prepareIndentation(Buffer buffer) {
        // The REPL reindents through the source view in replTab; the
        // generic indentation scope is not used for the live input.
        return new IndentationScope() {
            @Override
            public boolean preserve(Line line) {
                return true;
            }

            @Override
            public int getCorrectIndentation(Line line, Buffer requestedBuffer) {
                return requestedBuffer.getIndentation(line);
            }

            @Override
            public void indented(Line line) {
            }

            @Override
            public void close() {
            }
        };
    }

    @Override
    public boolean acceptsLinePaste(Editor editor) {
        return false;
    }

    @Override
    public StructuralEditing getStructuralEditing() {
        // Pairing and structural editing are disabled until Phase 1p.
        return new StructuralEditing() {
            @Override
            public boolean supports(Operation operation) {
                return false;
            }
        };
    }

    @Override
    public String getCommentStart() {
        return "; ";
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
