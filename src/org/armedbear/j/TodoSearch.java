/*
 * TodoSearch.java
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

package org.armedbear.j;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Finding the TODO-style annotations in a comment: the line matcher a
 * {@link FindInFiles} search runs, and the in-buffer jumps. A keyword
 * counts when {@link TodoKeywords} matches it and the mode says the
 * offset is inside a comment; a mode that cannot say accepts the match,
 * the highlight being the authority and the results a locator.
 */
public final class TodoSearch {

    private TodoSearch() {}

    /**
     * Whether a line read as mode's text has a todo keyword in a comment.
     * For files, where there is no buffer: the mode's formatter answers
     * from the line alone, so a keyword in a block comment continued from
     * the line before is missed, as in Markdown's fenced code.
     */
    public static boolean lineMatches(Line line, Mode mode, String keywords) {
        final List<TodoKeywords.Hit> hits = TodoKeywords.scan(line.getText(), 0, line.length(), keywords);
        if (hits == null)
            return false;
        final LexicalContext[] contexts = contexts(mode, null, line, line.length()).orElse(null);
        if (contexts == null)
            return true;
        for (TodoKeywords.Hit hit : hits)
            if (hit.begin < contexts.length && contexts[hit.begin] == LexicalContext.COMMENT)
                return true;
        return false;
    }

    /**
     * The comment answer for a line: the mode's formatter when it can
     * answer in bulk, else a line-local guess from the mode's comment
     * markers, else empty when the mode has no comment marker at all.
     *
     * @param buffer the buffer the line belongs to, or null for a file
     *     read line by line, where the formatter is asked without one
     */
    static Optional<LexicalContext[]> contexts(Mode mode, Buffer buffer, Line line, int end) {
        final int upto = Math.min(end, line.length());
        Optional<LexicalContext[]> contexts;
        try {
            contexts = buffer != null
                    ? mode.lexicalContexts(buffer, line, upto)
                    : mode.getFormatter(null).lexicalContexts(line, upto);
        }
        catch (RuntimeException e) {
            contexts = Optional.empty();
        }
        if (contexts.isPresent())
            return contexts;
        return commentRegions(mode, line, upto);
    }

    // The line's comment regions, from the mode's markers, for a
    // formatter that cannot answer: a line-local guess, so a block
    // comment continued from the line before reads as text, as it does
    // for a file.
    private static Optional<LexicalContext[]> commentRegions(Mode mode, Line line, int upto) {
        final String start = mode.getCommentStart();
        if (start == null || start.isEmpty())
            return Optional.empty();
        final String end = mode.getCommentEnd();
        final String text = line.getText();
        final LexicalContext[] out = new LexicalContext[upto + 1];
        Arrays.fill(out, LexicalContext.NEUTRAL);
        int at = 0;
        while ((at = text.indexOf(start, at)) >= 0) {
            final int stop =
                    end == null || end.isEmpty() ? text.length() : indexOfOrEnd(text, end, at + start.length());
            for (int i = at; i < stop && i <= upto; i++)
                out[i] = LexicalContext.COMMENT;
            at = stop;
        }
        return Optional.of(out);
    }

    private static int indexOfOrEnd(String text, String s, int from) {
        final int at = text.indexOf(s, from);
        return at < 0 ? text.length() : at + s.length();
    }

    /**
     * Lists the buffer's todos, or the project's, or its directory's, in
     * a List Occurrences buffer: the find-in-files machinery with the
     * keyword scan as its matcher and the keyword regex as its pattern,
     * so a result jumps to the keyword.
     */
    public static void listTodos() {
        final Editor editor = Editor.currentEditor();
        final Buffer buffer = editor.getBuffer();
        final String keywords = buffer.getStringProperty(Property.TODO_KEYWORDS);
        final String regex = TodoKeywords.regex(keywords);
        if (regex == null) {
            editor.status("No todo keywords");
            return;
        }
        final FindInFiles search = new FindInFiles(editor);
        search.setPattern(regex);
        search.setRegularExpression(true);
        try {
            search.setRE(Pattern.compile(regex));
        }
        catch (RuntimeException e) {
            editor.status("Invalid todo keywords");
            return;
        }
        search.setListEachOccurrence(true);
        search.setDefaultExcludes(true);
        search.setSearchFilesInMemory(true);
        search.setHighlightsMatches(false);
        search.setLineMatcher((line, mode) -> lineMatches(line, mode, keywords));
        final File project = ProjectRoot.find(buffer);
        try {
            if (project != null) {
                search.setScope(FindInFiles.Scope.PROJECT, project);
                search.setFiles("*");
            } else {
                File dir = buffer.getFile() != null && buffer.getFile().getParentFile() != null
                        ? buffer.getFile().getParentFile()
                        : editor.getCurrentDirectory();
                search.setScope(FindInFiles.Scope.DIRECTORY, dir);
                search.setIncludeSubdirs(true);
                search.setFiles("*");
            }
        }
        catch (Exception e) {
            editor.status("Cannot search " + e.getMessage());
            return;
        }
        FindInFiles.startSearch(editor, search);
        editor.status("Press Escape to cancel search");
    }

    public static void nextTodo(Editor editor) {
        jump(editor, true);
    }

    public static void previousTodo(Editor editor) {
        jump(editor, false);
    }

    // The next hit after the dot, or the first, wrapping like
    // ChangeMarks.goAround, but onto the keyword, not the line's start.
    private static void jump(Editor editor, boolean forward) {
        if (editor.getDot() == null)
            return;
        final Buffer buffer = editor.getBuffer();
        if (buffer.needsRenumbering())
            buffer.renumber();
        final String keywords = buffer.getStringProperty(Property.TODO_KEYWORDS);
        final Mode mode = buffer.getMode();
        final List<Position> hits = new ArrayList<>();
        for (Line line = buffer.getFirstLine(); line != null; line = line.next())
            hitsOn(buffer, mode, keywords, line, hits);
        if (hits.isEmpty()) {
            editor.status("No todos");
            return;
        }
        final int at = editor.getDot().lineNumber();
        final int atOffset = editor.getDot().getOffset();
        Position found = null;
        for (Position p : hits) {
            final int n = p.lineNumber();
            final boolean past = forward
                    ? n > at || (n == at && p.getOffset() > atOffset)
                    : n < at || (n == at && p.getOffset() < atOffset);
            if (past) {
                found = p;
                break;
            }
        }
        if (found == null) {
            found = forward ? hits.get(0) : hits.get(hits.size() - 1);
            editor.status("Wrapped to the " + (forward ? "first" : "last") + " todo");
        }
        editor.moveDotTo(found.getLine(), found.getOffset());
        editor.moveCaretToDotCol();
    }

    private static void hitsOn(Buffer buffer, Mode mode, String keywords, Line line, List<Position> hits) {
        final List<TodoKeywords.Hit> scanned = TodoKeywords.scan(line.getText(), 0, line.length(), keywords);
        if (scanned == null)
            return;
        final LexicalContext[] contexts = contexts(mode, buffer, line, line.length()).orElse(null);
        for (TodoKeywords.Hit hit : scanned)
            if (contexts == null || contexts[hit.begin] == LexicalContext.COMMENT)
                hits.add(new Position(line, hit.begin));
    }
}
