/*
 * DirectoryMode.java
 *
 * Copyright (C) 1998-2003 Peter Graves
 * Copyright (C) 2012-2026 Kevin Krouse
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

package org.armedbear.j.mode.dir;

import static org.armedbear.j.Constants.*;

import java.awt.event.KeyEvent;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;
import javax.swing.ButtonGroup;
import javax.swing.JRadioButtonMenuItem;
import org.armedbear.j.AbstractMode;
import org.armedbear.j.Buffer;
import org.armedbear.j.Debug;
import org.armedbear.j.Editor;
import org.armedbear.j.Formatter;
import org.armedbear.j.Frame;
import org.armedbear.j.KeyMap;
import org.armedbear.j.Menu;
import org.armedbear.j.MenuItem;
import org.armedbear.j.Mode;
import org.armedbear.j.NavigationComponent;
import org.armedbear.j.Property;
import org.armedbear.j.ToolBar;
import org.armedbear.j.View;
import org.armedbear.j.transients.Transient;
import org.armedbear.j.transients.Transient.Command;
import org.armedbear.j.transients.Transient.Cycle;
import org.armedbear.j.transients.Transient.Field;
import org.armedbear.j.transients.Transient.Group;
import org.armedbear.j.transients.Transient.Option;
import org.armedbear.j.transients.Transient.Switch;

public final class DirectoryMode extends AbstractMode implements Mode {
    private static final DirectoryMode mode = new DirectoryMode();

    private DirectoryMode() {
        super(DIRECTORY_MODE, DIRECTORY_MODE_NAME);
        setProperty(Property.VERTICAL_RULE, 0);
        setProperty(Property.SHOW_LINE_NUMBERS, false);
        setProperty(Property.SHOW_CHANGE_MARKS, false);
        setProperty(Property.HIGHLIGHT_MATCHING_BRACKET, false);
        setProperty(Property.HIGHLIGHT_BRACKETS, false);
        setProperty(Property.WHITESPACE_STYLE, "none");
    }

    public static final DirectoryMode getMode() {
        return mode;
    }

    @Override
    public NavigationComponent getSidebarComponent(Editor editor) {
        Debug.assertTrue(editor.getBuffer().getMode() == mode);
        if (!editor.getBuffer().getBooleanProperty(Property.ENABLE_TREE))
            return null;
        View view = editor.getCurrentView();
        if (view == null)
            return null; // Shouldn't happen.
        if (view.getSidebarComponent() == null)
            view.setSidebarComponent(DirectoryTree.getDirectoryTree(editor));
        return view.getSidebarComponent();
    }

    @Override
    public Formatter getFormatter(Buffer buffer) {
        return new DirectoryFormatter(buffer);
    }

    @Override
    protected void setKeyMapDefaults(KeyMap km) {
        km.mapKey(KeyEvent.VK_ENTER, 0, "dirOpenFile");
        km.mapKey(KeyEvent.VK_G, CTRL_MASK | SHIFT_MASK, "dirOpenFile");
        km.mapKey(VK_DOUBLE_MOUSE_1, 0, "dirOpenFile");
        km.mapKey(VK_MOUSE_2, 0, "dirOpenFile");
        km.mapKey(KeyEvent.VK_ENTER, SHIFT_MASK, "dirOpenFileInSplit");
        km.mapKey(KeyEvent.VK_ENTER, CTRL_MASK | SHIFT_MASK, "dirOpenFileInVsplit");
        km.mapKey(KeyEvent.VK_B, CTRL_MASK | SHIFT_MASK, "dirBrowseFile");
        km.mapKey(KeyEvent.VK_BACK_SPACE, 0, "dirUpDir");
        km.mapKey('u', "dirBack");
        km.mapKey('L', "dirUnlimit");
        km.mapKey(KeyEvent.VK_DELETE, 0, "dirDeleteFiles");
        km.mapKey('c', "dirCopyFile");
        km.mapKey('g', "dirGetFile");
        km.mapKey('m', "dirMoveFile");
        pickKeys(km);
        km.mapKey('x', "dirClearFilters");
        km.mapKey('a', "dirNewFile");
        km.mapKey('A', "dirNewDirectory");
        km.mapKey('!', "dirDoShellCommand");
        km.mapKey(KeyEvent.VK_HOME, 0, "dirHome");
        km.mapKey('b', "dirBack");
        km.mapKey('f', "dirForward");
        // The popup's keys, pressed bare as the chips show them.
        km.mapKey('o', "dirOpenFile");
        km.mapKey('-', "dirUpDir");
        km.mapKey('P', "dirProjectDir");
        km.mapKey('s', "dirCycleSortBy");
        km.mapKey('p', "dirLimit");
        km.mapKey('h', "dirToggleHidden");
        km.mapKey('r', "dirToggleReverse");
        km.mapKey('d', "dirToggleDirectoriesFirst");
        km.mapKey('H', "dirToggleHumanSizes");
        km.mapKey('t', "dirTimeStyle");
        km.mapKey('~', "dirHome");
        km.mapKey('D', "dirDeleteFiles");
        km.mapKey(KeyEvent.VK_R, CTRL_MASK, "dirRescan");
        km.mapKey(KeyEvent.VK_ENTER, CTRL_MASK, "dirRescan");
        km.mapKey('?', "modePopup");
    }

    // The rest are in the popup.
    private static final String[][] HINTS =
            { { "dirOpenFile", "open" }, { "dirUpDir", "up" }, { "modePopup", "more" }, };

    @Override
    public String[][] getHints(Buffer buffer) {
        return HINTS;
    }

    private static final List<String> SORTS = List.of("name", "date", "size");

    /** The pattern option's name, which p picks on the filter bar. */
    static final String LIMIT = "pattern";

    // Built once for each edit mode: the filter bar asks for it on every refresh.
    private Transient simple, vim;

    // Its keys are the buffer's own, in either edit mode.
    @Override
    public Transient getTransient(Editor editor) {
        final boolean vim = editor != null && editor.getInputHandler() != null;
        if (vim)
            return this.vim != null ? this.vim : (this.vim = build(true));
        return simple != null ? simple : (simple = build(false));
    }

    private static Transient build(boolean vim) {
        return new Transient("dir",
                "Directory",
                "directories.html#popup",
                List.of(
                    Group.of(
                        "Filters",
                        new Option("s",
                                "sort",
                                "sort by",
                                new Cycle(SORTS),
                                dir(DirectoryMode::sortBy, DirectoryMode::sortBy)),
                        new Option("p",
                                LIMIT,
                                "pattern",
                                new Field("dirLimit"),
                                dir(DirectoryBuffer::getLimitPattern, DirectoryBuffer::limit)),
                        new Switch("h",
                                "ls -a",
                                "show hidden",
                                "hidden",
                                dir(DirectoryBuffer::getShowHidden, DirectoryBuffer::setShowHidden)),
                        Command.of("x", "dirClearFilters", "clear the filters")),
                    Group.of(
                        "View",
                        new Switch("r",
                                "-r",
                                "reverse",
                                dir(DirectoryBuffer::getReverse, DirectoryBuffer::setReverse)),
                        new Switch("d",
                                "--group-directories-first",
                                "directories first",
                                dir(DirectoryBuffer::getDirectoriesFirst, DirectoryBuffer::setDirectoriesFirst)),
                        new Switch("H",
                                "-h",
                                "human sizes",
                                dir(DirectoryBuffer::getHumanSizes, DirectoryBuffer::setHumanSizes)),
                        new Option("t",
                                "--time-style",
                                "time style",
                                new Cycle(ListingStyle.TIME_STYLES),
                                dir(DirectoryBuffer::getTimeStyle, DirectoryBuffer::setTimeStyle))),
                    Group.of(
                        "Go",
                        Command.of("o", "dirOpenFile", "open"),
                        Command.of("-", "dirUpDir", "up"),
                        Command.of("P", "dirProjectDir", "project"),
                        Command.of(vim ? "u" : "b", "dirBack", "back"),
                        Command.of(vim ? "U" : "f", "dirForward", "forward"),
                        Command.of("~", "dirHome", "home")),
                    Group.of(
                        "Files",
                        Command.of("a", "dirNewFile", "new file"),
                        Command.of("A", "dirNewDirectory", "new directory"),
                        Command.of(";", "dirPickFile", "pick"),
                        Command.of(Transient.ctrl(';'), "dirUnpickAll", "unpick all"),
                        Command.of(vim ? "C" : "c", "dirCopyFile", "copy"),
                        Command.of(vim ? "R" : "m", "dirMoveFile", "move"),
                        Command.of("D", "dirDeleteFiles", "delete"),
                        Command.of("!", "dirDoShellCommand", "shell command"),
                        Command.of(Transient.ctrl('r'), "dirRescan", "rescan"))));
    }

    // The popup's filters, as chips over the listing too.
    @Override
    public List<Transient.Item> getFilters(Editor editor) {
        return editor.getBuffer() instanceof DirectoryBuffer ? getTransient(editor).groups().get(0).items() : null;
    }

    private static String sortBy(DirectoryBuffer dir) {
        return SORTS.get(switch (dir.getSortBy()) {
            case DirectoryBuffer.SORT_BY_DATE -> 1;
            case DirectoryBuffer.SORT_BY_SIZE -> 2;
            default -> 0;
        });
    }

    private static void sortBy(DirectoryBuffer dir, String by) {
        dir.resort(switch (by) {
            case "date" -> DirectoryBuffer.SORT_BY_DATE;
            case "size" -> DirectoryBuffer.SORT_BY_SIZE;
            default -> DirectoryBuffer.SORT_BY_NAME;
        });
    }

    // A value of the editor's directory buffer.
    private static <T> Transient.Binding<T> dir(Function<DirectoryBuffer, T> get, BiConsumer<DirectoryBuffer, T> set) {
        return new Transient.Binding<>() {
            @Override
            public T get(Editor editor) {
                return editor.getBuffer() instanceof DirectoryBuffer d ? get.apply(d) : null;
            }

            @Override
            public void set(Editor editor, T value) {
                if (editor.getBuffer() instanceof DirectoryBuffer d)
                    set.accept(d, value);
            }
        };
    }

    private static KeyMap modalKeyMap;

    // As netrw has them, on keys vim edits with: there is nothing to edit.
    @Override
    public synchronized KeyMap getModalKeyMap() {
        if (modalKeyMap == null) {
            final KeyMap km = new KeyMap();
            km.mapKey(KeyEvent.VK_ENTER, 0, "dirOpenFile"); // First, so the hint shows it, not o.
            km.mapKey(KeyEvent.VK_ENTER, SHIFT_MASK, "dirOpenFileInSplit");
            km.mapKey(KeyEvent.VK_ENTER, CTRL_MASK | SHIFT_MASK, "dirOpenFileInVsplit");
            km.mapKey(KeyEvent.VK_BACK_SPACE, 0, "dirUpDir");
            km.mapKey('-', "dirUpDir");
            km.mapKey('u', "dirBack");
            km.mapKey('U', "dirForward");
            km.mapKey('P', "dirProjectDir");
            km.mapKey('~', "dirHome");
            km.mapKey('D', "dirDeleteFiles");
            km.mapKey(KeyEvent.VK_DELETE, 0, "dirDeleteFiles");
            km.mapKey('R', "dirMoveFile");
            km.mapKey('C', "dirCopyFile");
            pickKeys(km);
            km.mapKey('x', "dirClearFilters");
            km.mapKey('a', "dirNewFile");
            km.mapKey('A', "dirNewDirectory");
            km.mapKey('!', "dirDoShellCommand");
            km.mapKey('O', "dirBrowseFile");
            // The popup's keys, pressed bare as the chips show them.
            km.mapKey('o', "dirOpenFile");
            km.mapKey('s', "dirCycleSortBy");
            km.mapKey('p', "dirLimit");
            km.mapKey('h', "dirToggleHidden");
            km.mapKey('r', "dirToggleReverse");
            km.mapKey('d', "dirToggleDirectoriesFirst");
            km.mapKey('H', "dirToggleHumanSizes");
            km.mapKey('t', "dirTimeStyle");
            km.mapKey(KeyEvent.VK_R, CTRL_MASK, "dirRescan");
            km.mapKey(KeyEvent.VK_ENTER, CTRL_MASK, "dirRescan");
            km.mapKey('?', "modePopup");
            modalKeyMap = km;
        }
        return modalKeyMap;
    }

    // ; and the file managers' Insert pick; Ctrl ; unpicks all, as in the
    // git status. t is the time style now, so it no longer picks.
    private static void pickKeys(KeyMap km) {
        km.mapKey(KeyEvent.VK_INSERT, 0, "dirPickFile");
        km.mapKey(';', "dirPickFile");
        km.mapKey(KeyEvent.VK_SEMICOLON, CTRL_MASK, "dirUnpickAll");
    }

    private static KeyMap visualKeyMap;

    // Vim's V or v then a key that takes files: on those selected.
    @Override
    public synchronized KeyMap getVisualKeyMap() {
        if (visualKeyMap == null) {
            final KeyMap km = new KeyMap();
            pickKeys(km);
            km.mapKey('D', "dirDeleteFiles");
            km.mapKey(KeyEvent.VK_DELETE, 0, "dirDeleteFiles");
            km.mapKey('R', "dirMoveFile");
            km.mapKey('C', "dirCopyFile");
            km.mapKey('!', "dirDoShellCommand");
            visualKeyMap = km;
        }
        return visualKeyMap;
    }

    @Override
    public void populateMenu(Editor editor, Menu menu) {
        final String text = menu.getText();
        if (text == "File") {
            menu.add(editor, "New", 'N', "newBuffer");
            menu.add(editor, "Open...", 'O', "openFile");
            menu.add(editor, "Recent Files...", 'R', "recentFiles");
            menu.addSeparator();
            menu.add(editor, "Save All", 'A', "saveAll");
            menu.add(editor, "Close", 'C', "killBuffer");
            menu.add(editor, "Close All", 'L', "closeAll");
            menu.add(editor, "Close Others", 'H', "closeOthers");
            menu.addSeparator();
            menu.add(editor, "Next Buffer", 'T', "nextBuffer");
            menu.add(editor, "Previous Buffer", 'R', "prevBuffer");
            menu.addSeparator();
            menu.add(editor, "New Frame", 'M', "newFrame");
            menu.add(editor, "Execute Command...", 'D', "executeCommand");
            menu.addSeparator();
            menu.add(editor, "Save Session", 'S', "saveSession");
            menu.add(editor, "Load Session...", 'L', "loadSession");
            menu.addSeparator();
            menu.add(editor, "Print...", 'P', "print");
            menu.addSeparator();
            menu.add(editor, "Save All/Exit", '/', "saveAllExit");
            menu.add(editor, "Exit", 'X', "quit");
        } else if (text == "Edit") {
            menu.add(editor, "Copy", 'C', "copyRegion");
            menu.add(editor, "Copy Append", 'D', "copyAppend");
        } else if (text == "Search") {
            populateSearchMenu(editor, menu);
        } else if (text == "Go") {
            menu.add(editor, "Go Back", 'B', "dirBack");
            menu.add(editor, "Go Forward", 'F', "dirForward");
            menu.add(editor, "Go To Parent Directory", 'P', "dirUpDir");
        } else
            super.populateMenu(editor, menu);
    }

    @Override
    public void populateModeMenu(Editor editor, Menu menu) {
        Buffer buffer = editor.getBuffer();
        DirectoryBuffer dir = buffer instanceof DirectoryBuffer directoryBuffer ? directoryBuffer : null;
        menu.add(editor, "Copy File...", 'C', "dirCopyFile");
        menu.add(editor, "Move File...", 'M', "dirMoveFile");
        menu.add(editor, "Delete File", 'D', "dirDeleteFiles");
        menu.addSeparator();
        menu.add(editor, "Limit...", 'L', "dirLimit");
        MenuItem unlimit = menu.add(editor, "Unlimit", 'U', "dirUnlimit");
        boolean enabled = (dir != null && dir.getLimitPattern() != null);
        unlimit.setEnabled(enabled);
        menu.addSeparator();
        JRadioButtonMenuItem sortByName = new JRadioButtonMenuItem("Sort by Name");
        sortByName.setMnemonic('N');
        sortByName.setActionCommand("dirSortByName");
        sortByName.addActionListener(editor.getDispatcher());
        JRadioButtonMenuItem sortByDate = new JRadioButtonMenuItem("Sort by Date");
        sortByDate.setMnemonic('T');
        sortByDate.setActionCommand("dirSortByDate");
        sortByDate.addActionListener(editor.getDispatcher());
        JRadioButtonMenuItem sortBySize = new JRadioButtonMenuItem("Sort by Size");
        sortBySize.setMnemonic('S');
        sortBySize.setActionCommand("dirSortBySize");
        sortBySize.addActionListener(editor.getDispatcher());
        ButtonGroup group = new ButtonGroup();
        group.add(sortByName);
        group.add(sortByDate);
        group.add(sortBySize);
        menu.add(sortByName);
        menu.add(sortByDate);
        menu.add(sortBySize);
        if (dir != null) {
            int sortBy = dir.getSortBy();
            if (sortBy == DirectoryBuffer.SORT_BY_NAME)
                sortByName.setSelected(true);
            else if (sortBy == DirectoryBuffer.SORT_BY_DATE)
                sortByDate.setSelected(true);
            else if (sortBy == DirectoryBuffer.SORT_BY_SIZE)
                sortBySize.setSelected(true);
        }
        menu.addSeparator();
        menu.add(editor, "Rescan Directory", 'R', "dirRescan");
    }

    public static void dirSortByName() {
        resort(DirectoryBuffer.SORT_BY_NAME);
    }

    public static void dirSortByDate() {
        resort(DirectoryBuffer.SORT_BY_DATE);
    }

    public static void dirSortBySize() {
        resort(DirectoryBuffer.SORT_BY_SIZE);
    }

    private static void resort(int sortBy) {
        final Editor editor = Editor.currentEditor();
        final Buffer buffer = editor.getBuffer();
        if (buffer instanceof DirectoryBuffer directoryBuffer) {
            editor.setWaitCursor();
            directoryBuffer.resort(sortBy);
            editor.setDefaultCursor();
        }
    }

    @Override
    protected ToolBar getDefaultToolBar(Frame frame) {
        return new DirectoryModeToolBar(frame);
    }
}
