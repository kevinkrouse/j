/*
 * ListOccurrencesFilters.java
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

package org.armedbear.j.mode.list;

import java.util.ArrayList;
import java.util.List;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.FindInFiles;
import org.armedbear.j.ProjectRoot;
import org.armedbear.j.Replacement;
import org.armedbear.j.Search;
import org.armedbear.j.transients.Transient.Binding;
import org.armedbear.j.transients.Transient.Button;
import org.armedbear.j.transients.Transient.Field;
import org.armedbear.j.transients.Transient.Item;
import org.armedbear.j.transients.Transient.Option;
import org.armedbear.j.transients.Transient.Pick;
import org.armedbear.j.transients.Transient.Switch;

/**
 * The results buffer's search as chips over it, each bound to the buffer's
 * own {@link Search} or {@link FindInFiles}: editing a chip edits the
 * search that made the listing, and rerun re-executes it in place. The
 * chips change the search only; nothing re-runs until rerun is asked for,
 * except preview, which acts at once.
 */
final class ListOccurrencesFilters {
    private ListOccurrencesFilters() {}

    private static final String SCOPE_PROJECT = "Project directory";
    private static final String SCOPE_DIRECTORY = "Current file's directory";
    private static final String SCOPE_OPEN = "Open files";

    static final Option PATTERN = new Option("p", "pattern", "pattern", new Field("find.pattern"), pattern());
    static final Option REPLACE =
            new Option("r", "replace", "replace", new Field("replace.replacement"), replaceWith());
    static final Option FILES = new Option("f", "files", "files", new Field("findInFiles.files"), files());
    static final Option SEARCH_IN =
            new Option("s", "search in", "search in", new Pick(ListOccurrencesFilters::scopes), scope());
    static final Switch REGEX = new Switch("x", "--regexp", "regex", "regex", regularExpression());
    static final Switch IGNORE_CASE = new Switch("i", "--ignore-case", "ignore case", "ignore-case", ignoreCase());
    static final Switch WHOLE_WORDS = new Switch("w", "--word", "whole words", "whole-words", wholeWords());
    static final Switch LIST_EACH = new Switch("l", "--each", "list occurrences", "list-occurrences", listEach());
    static final Switch PREVIEW = new Switch("v", "--preview", "preview", "preview", preview());
    static final Button RERUN = new Button("<C-CR>", "rerun", "rerun", "refresh", "rerunSearch");

    /** The bar's items for the results buffer in editor, or null for none. */
    static List<Item> of(Editor editor) {
        final ListOccurrencesBuffer list = owner(editor);
        if (list == null)
            return null;
        final Search search = list.getSearch();
        final List<Item> items = new ArrayList<>();
        items.add(PATTERN);
        if (search instanceof Replacement r && r.getReplaceWith() != null)
            items.add(REPLACE);
        if (search instanceof FindInFiles) {
            items.add(FILES);
            items.add(SEARCH_IN);
        }
        items.add(REGEX);
        items.add(IGNORE_CASE);
        items.add(WHOLE_WORDS);
        if (search instanceof FindInFiles)
            items.add(LIST_EACH);
        items.add(PREVIEW);
        items.add(RERUN);
        return items;
    }

    /** The results buffer the editor is on, or null. */
    private static ListOccurrencesBuffer owner(Editor editor) {
        return editor.getBuffer() instanceof ListOccurrencesBuffer lo ? lo : null;
    }

    /** The bar's item described so ("pattern", "ignore case"), or null. */
    static Item named(String name) {
        for (Item item : List
                .of(PATTERN, REPLACE, FILES, SEARCH_IN, REGEX, IGNORE_CASE, WHOLE_WORDS, LIST_EACH, PREVIEW, RERUN))
            if (item.description().equals(name))
                return item;
        return null;
    }

    // Bindings. Each reads the search of the buffer in the editor and
    // writes it there; FilterBar lays the chips out again after a set.

    private static Binding<String> pattern() {
        return new Binding<>() {
            @Override
            public String get(Editor editor) {
                final ListOccurrencesBuffer list = owner(editor);
                return list == null ? null : list.getSearch().getPattern();
            }

            @Override
            public void set(Editor editor, String value) {
                final ListOccurrencesBuffer list = owner(editor);
                if (list == null || value == null || value.isEmpty())
                    return;
                final Search search = list.getSearch();
                search.setPattern(value);
                search.setRE(null);
                list.searchChanged();
            }
        };
    }

    private static Binding<String> replaceWith() {
        return new Binding<>() {
            @Override
            public String get(Editor editor) {
                final ListOccurrencesBuffer list = owner(editor);
                return list != null && list.getSearch() instanceof Replacement r ? r.getReplaceWith() : null;
            }

            @Override
            public void set(Editor editor, String value) {
                final ListOccurrencesBuffer list = owner(editor);
                if (list == null || !(list.getSearch() instanceof Replacement r) || value == null)
                    return;
                r.setReplaceWith(value);
                list.searchChanged();
            }
        };
    }

    private static Binding<String> files() {
        return new Binding<>() {
            @Override
            public String get(Editor editor) {
                final ListOccurrencesBuffer list = owner(editor);
                return list != null && list.getSearch() instanceof FindInFiles f ? f.getFiles() : null;
            }

            @Override
            public void set(Editor editor, String value) {
                final ListOccurrencesBuffer list = owner(editor);
                if (list == null || !(list.getSearch() instanceof FindInFiles f) || value == null || value.isEmpty())
                    return;
                try {
                    f.setFiles(value);
                    list.searchChanged();
                }
                catch (Exception e) {
                    editor.status("Invalid files pattern \"" + value + '"');
                }
            }
        };
    }

    // The scopes as the find dialog names them.
    private static List<String> scopes(Editor editor) {
        return List.of(SCOPE_PROJECT, SCOPE_DIRECTORY, SCOPE_OPEN);
    }

    private static Binding<String> scope() {
        return new Binding<>() {
            @Override
            public String get(Editor editor) {
                final ListOccurrencesBuffer list = owner(editor);
                if (list == null || !(list.getSearch() instanceof FindInFiles f))
                    return null;
                return switch (f.getScope()) {
                    case PROJECT -> SCOPE_PROJECT;
                    case DIRECTORY -> SCOPE_DIRECTORY;
                    case OPEN_FILES -> SCOPE_OPEN;
                };
            }

            @Override
            public void set(Editor editor, String value) {
                final ListOccurrencesBuffer list = owner(editor);
                if (list == null || !(list.getSearch() instanceof FindInFiles f) || value == null)
                    return;
                switch (value) {
                    case SCOPE_PROJECT -> f.setScope(FindInFiles.Scope.PROJECT, projectRoot(editor));
                    case SCOPE_OPEN -> f.setScope(FindInFiles.Scope.OPEN_FILES, null);
                    default -> f.setScope(FindInFiles.Scope.DIRECTORY, null);
                }
                list.searchChanged();
            }
        };
    }

    // The project to search: the current buffer's, or the nearest window's
    // that has one -- the list buffer itself never does.
    private static File projectRoot(Editor editor) {
        if (editor.getBuffer() != null) {
            final File root = ProjectRoot.find(editor.getBuffer());
            if (root != null)
                return root;
        }
        for (Editor ed : Editor.getEditorList())
            if (ed.getBuffer() != null && !(ed.getBuffer() instanceof ListOccurrencesBuffer)) {
                final File root = ProjectRoot.find(ed.getBuffer());
                if (root != null)
                    return root;
            }
        return null;
    }

    private static Binding<Boolean> regularExpression() {
        return new Binding<>() {
            @Override
            public Boolean get(Editor editor) {
                final ListOccurrencesBuffer list = owner(editor);
                return list != null && list.getSearch().isRegularExpression();
            }

            @Override
            public void set(Editor editor, Boolean on) {
                final ListOccurrencesBuffer list = owner(editor);
                if (list == null)
                    return;
                final Search search = list.getSearch();
                search.setRegularExpression(Boolean.TRUE.equals(on));
                // The compiled pattern, if any, was made with the old flag.
                search.setRE(null);
                list.searchChanged();
            }
        };
    }

    private static Binding<Boolean> ignoreCase() {
        return new Binding<>() {
            @Override
            public Boolean get(Editor editor) {
                final ListOccurrencesBuffer list = owner(editor);
                return list != null && list.getSearch().ignoreCase();
            }

            @Override
            public void set(Editor editor, Boolean on) {
                final ListOccurrencesBuffer list = owner(editor);
                if (list == null)
                    return;
                final Search search = list.getSearch();
                search.setIgnoreCase(Boolean.TRUE.equals(on));
                // A compiled pattern carries the old case flag.
                search.setRE(null);
                list.searchChanged();
            }
        };
    }

    private static Binding<Boolean> wholeWords() {
        return new Binding<>() {
            @Override
            public Boolean get(Editor editor) {
                final ListOccurrencesBuffer list = owner(editor);
                return list != null && list.getSearch().wholeWordsOnly();
            }

            @Override
            public void set(Editor editor, Boolean on) {
                final ListOccurrencesBuffer list = owner(editor);
                if (list == null)
                    return;
                list.getSearch().setWholeWordsOnly(Boolean.TRUE.equals(on));
                list.searchChanged();
            }
        };
    }

    private static Binding<Boolean> listEach() {
        return new Binding<>() {
            @Override
            public Boolean get(Editor editor) {
                final ListOccurrencesBuffer list = owner(editor);
                return list != null && list.getSearch() instanceof FindInFiles f && f.getListEachOccurrence();
            }

            @Override
            public void set(Editor editor, Boolean on) {
                final ListOccurrencesBuffer list = owner(editor);
                if (list == null || !(list.getSearch() instanceof FindInFiles f))
                    return;
                f.setListEachOccurrence(Boolean.TRUE.equals(on));
                list.searchChanged();
            }
        };
    }

    private static Binding<Boolean> preview() {
        return new Binding<>() {
            @Override
            public Boolean get(Editor editor) {
                final ListOccurrencesBuffer list = owner(editor);
                return list != null && list.isPreview();
            }

            @Override
            public void set(Editor editor, Boolean on) {
                final ListOccurrencesBuffer list = owner(editor);
                if (list == null)
                    return;
                list.setPreview(editor, Boolean.TRUE.equals(on));
            }
        };
    }
}
