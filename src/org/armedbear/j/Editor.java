/*
 * Editor.java
 *
 * Copyright (C) 1998-2007 Peter Graves <peter@armedbear.org>
 * Copyright (C) 2009-2026 Kevin Krouse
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

package org.armedbear.j;

import static org.armedbear.j.Constants.*;

import java.awt.AWTEvent;
import java.awt.BorderLayout;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.dnd.DropTarget;
import java.awt.event.ComponentEvent;
import java.awt.event.ComponentListener;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;
import java.awt.event.WindowEvent;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.undo.CompoundEdit;
import org.armedbear.j.extension.EvalException;
import org.armedbear.j.extension.EvalRequest;
import org.armedbear.j.extension.EvalResult;
import org.armedbear.j.extension.Extensions;
import org.armedbear.j.extension.Opener;
import org.armedbear.j.extension.ScriptFunction;
import org.armedbear.j.mode.dir.DirectoryBuffer;
import org.armedbear.j.mode.dir.DirectoryTree;
import org.armedbear.j.mode.image.ImageBuffer;
import org.armedbear.j.mode.markdown.MarkdownFences;
import org.armedbear.j.mode.markdown.MarkdownInlineImages;
import org.armedbear.j.transients.FilterBar;
import org.armedbear.j.transients.Transient;
import org.armedbear.j.util.Keys;
import org.armedbear.j.util.Utilities;
import org.armedbear.j.vcs.VcsBackend;
import org.armedbear.j.vcs.VcsBackends;
import org.armedbear.j.vcs.VersionControlHooks;
import org.armedbear.j.vim.KeyNotation;
import org.armedbear.j.vim.VimInputHandler;
import org.armedbear.j.vim.VimMode;
import org.jdesktop.swingx.MultiSplitLayout;

public final class Editor extends JPanel implements ComponentListener, MouseWheelListener {
    private static boolean debug = false;
    private static boolean saveSession = true;

    private static EditorList editorList = new EditorList();

    private static PendingOperations pendingOperations = new PendingOperations();

    private static volatile Editor currentEditor;

    private static KillRing killRing = new KillRing();

    public static final KillRing getKillRing() {
        return killRing;
    }

    private static SessionProperties sessionProperties;

    public static SessionProperties getSessionProperties() {
        return sessionProperties;
    }

    private static final Preferences prefs = new Preferences();

    public static final Preferences preferences() {
        return prefs;
    }

    private static boolean isRecordingMacro;

    public static synchronized boolean isRecordingMacro() {
        return isRecordingMacro;
    }

    public static synchronized void setRecordingMacro(boolean b) {
        isRecordingMacro = b;
    }

    static String lookAndFeel;

    private Buffer buffer;

    private final Display display;
    private final Dispatcher dispatcher;
    private final Frame frame;

    /**
     * What findNext and findPrev repeat, and vim edit mode's n: one pattern
     * for every window, or with the shareSearch preference false, each
     * window's own. So is whether clearSearchHighlight has hidden its
     * matches.
     */
    private Search lastSearch;
    private static Search sharedLastSearch;
    private boolean searchHighlightHidden;
    private static boolean sharedSearchHighlightHidden;

    // The caret's word's occurrences: see WordHighlighter.
    private WordHighlighter wordHighlighter;
    // A closed window stays closed: commandRan still runs once after the
    // command that closed it, and must not build a highlighter again.
    private boolean wordHighlighterDisposed;

    /** The caret's word's matches on a line, as offset pairs, or null. */
    public final int[] getWordHighlightMatches(Line line) {
        return wordHighlighter == null ? null : wordHighlighter.matches(line);
    }

    /** getWordHighlightMatches for every line, for the scroll bar, or null. */
    public final SearchMatcher getWordHighlightMatcher() {
        return wordHighlighter == null ? null : wordHighlighter.matcher();
    }

    private WordHighlighter wordHighlighter() {
        if (wordHighlighterDisposed)
            return null;
        if (wordHighlighter == null)
            wordHighlighter = new WordHighlighter(this);
        return wordHighlighter;
    }

    /** The window is closing: stop the timer and leave the buffer's followers. */
    void disposeWordHighlighter() {
        wordHighlighterDisposed = true;
        if (wordHighlighter != null)
            wordHighlighter.dispose();
    }

    /** Now, without the delay: for tests. */
    void wordHighlightNow() {
        final WordHighlighter wh = wordHighlighter();
        if (wh != null)
            wh.highlightNow();
    }

    /** Notes the caret moved, without computing: for tests. */
    void wordHighlightObserve() {
        final WordHighlighter wh = wordHighlighter();
        if (wh != null)
            wh.onCommand();
    }

    /** Whether the debounce is armed: for tests. */
    boolean wordHighlightPending() {
        final WordHighlighter wh = wordHighlighter();
        return wh != null && wh.isPending();
    }

    /** Stops a pending computation: for tests. */
    void wordHighlightCancel() {
        final WordHighlighter wh = wordHighlighter();
        if (wh != null)
            wh.cancelPending();
    }

    /** The shareSearch preference, which vim edit mode's n reads too. */
    public static boolean isSearchShared() {
        return preferences().getBooleanProperty(Property.SHARE_SEARCH);
    }

    public final Search getLastSearch() {
        return isSearchShared() ? sharedLastSearch : lastSearch;
    }

    /** A new search, whose matches show again after clearSearchHighlight. */
    public final void setLastSearch(Search search) {
        if (isSearchShared())
            sharedLastSearch = search;
        else
            lastSearch = search;
        setSearchHighlightHidden(false);
        repaintSearchWindows();
    }

    public final boolean isSearchHighlightHidden() {
        return isSearchShared() ? sharedSearchHighlightHidden : searchHighlightHidden;
    }

    /** Hides the matches highlighted until the next search, or shows them. */
    public final void setSearchHighlightHidden(boolean hidden) {
        if (hidden == isSearchHighlightHidden())
            return;
        if (isSearchShared())
            sharedSearchHighlightHidden = hidden;
        else
            searchHighlightHidden = hidden;
        repaintSearchWindows();
    }

    /**
     * {@code clearSearchHighlight} -- stops highlighting the matches of the
     * last search until the next one, as vim's {@code :nohlsearch}.
     */
    public void clearSearchHighlight() {
        setSearchHighlightHidden(true);
    }

    /**
     * The matches of the last search to highlight on a line, as offset
     * pairs, or null: with the highlightSearchMatches preference, or as an
     * input handler says, which may show a search being typed instead.
     */
    public final int[] getSearchMatches(Line line) {
        final InputHandler handler = getInputHandler();
        if (handler != null)
            return handler.getSearchMatches(this, line);
        return buffer.getBooleanProperty(Property.HIGHLIGHT_SEARCH_MATCHES) ? lastSearchMatches(line) : null;
    }

    /** The last search's matches on a line, unless they are hidden. */
    public final int[] lastSearchMatches(Line line) {
        final Search search = getLastSearch();
        if (search == null || isSearchHighlightHidden())
            return null;
        return search.matchesOnLine(buffer.getMode(), line);
    }

    /** getSearchMatches for every line, or null when it paints none. */
    public final SearchMatcher getSearchMatcher() {
        final InputHandler handler = getInputHandler();
        if (handler != null)
            return handler.getSearchMatcher(this);
        return buffer.getBooleanProperty(Property.HIGHLIGHT_SEARCH_MATCHES) ? lastSearchMatcher() : null;
    }

    /** lastSearchMatches for every line, or null when it gives none. */
    public final SearchMatcher lastSearchMatcher() {
        final Search search = getLastSearch();
        if (search == null || isSearchHighlightHidden())
            return null;
        // Whole words are delimited as the mode says.
        final Mode mode = buffer.getMode();
        return new SearchMatcher(Arrays.asList(mode, search.matchKey()), line -> search.matchesOnLine(mode, line));
    }

    /** The match a search being typed is on, as an input handler says. */
    public final int[] getCurrentSearchMatch(Line line) {
        final InputHandler handler = getInputHandler();
        return handler == null ? null : handler.getCurrentSearchMatch(this, line);
    }

    /** Every window a shared search shows in, or just this one. */
    private void repaintSearchWindows() {
        if (!isSearchShared()) {
            repaintDisplay();
            return;
        }
        for (Editor ed : Editor.getEditorList())
            ed.repaintDisplay();
    }

    // The current position in the buffer (that is, in the actual text).
    private Position dot;

    // The position of the other end of the selection, if any,
    private Position mark;

    private Selection selection;
    private boolean isColumnSelection;

    /** How many literal-insertion suppressions are open; pairing is off above zero. */
    private int literalInsertionDepth;

    /**
     * Opens a literal-insertion suppression: while it is open, electric
     * pairing is off. {@link #close} is idempotent, so a session that can
     * end more than once ends the suppression exactly once.
     */
    public static final class PairSuppression implements AutoCloseable {
        private Editor editor;

        PairSuppression(Editor editor) {
            this.editor = editor;
        }

        @Override
        public void close() {
            final Editor held = editor;
            editor = null;
            if (held != null)
                held.literalInsertionDepth--;
        }
    }

    /** A suppression handle; closing it ends the suppression once. */
    public PairSuppression suppressPairing() {
        literalInsertionDepth++;
        return new PairSuppression(this);
    }

    /** True while any literal-insertion suppression is open. */
    public boolean isPairingSuppressed() {
        return literalInsertionDepth > 0;
    }

    Map<SystemBuffer, View> views = new HashMap<>();

    // BUG! This stuff should be factored somehow...
    private int currentCommand = COMMAND_NOTHING;
    private int lastCommand = COMMAND_NOTHING;

    public final int getCurrentCommand() {
        return currentCommand;
    }

    public final void setCurrentCommand(int command) {
        currentCommand = command;
    }

    public final int getLastCommand() {
        return lastCommand;
    }

    public final void setLastCommand(int command) {
        lastCommand = command;
    }

    /**
     * Bookmarks by name: 0 to 9 at 0 to 9, the temporary marker at 10, and
     * A to Z after it, which are vim's file marks.
     */
    private static Marker[] bookmarks = new Marker[11 + 26];

    private static TagFileManager tagFileManager;

    static boolean isMenuSelected = false;

    // UNDONE: cache localDirectoryTree somewhere else
    public DirectoryTree localDirectoryTree;

    private static ModeList modeList;

    public static final ModeList getModeList() {
        if (modeList == null)
            modeList = ModeList.getInstance();
        return modeList;
    }

    private static final BufferList bufferList = new BufferList();

    public static final BufferList getBufferList() {
        return bufferList;
    }

    public static long getStartTimeMillis() {
        return Startup.startTimeMillis();
    }

    /**
     * Commands that live in an extension rather than in core.
     *
     * <p>Without this, someone who upgrades gets a bare "Unknown command" for
     * something that worked the day before, with nothing to say where it
     * went.
     */
    private static final Map<String, String> commandProviders = Map.of("jlisp", "abcl");

    static String unknownCommandMessage(String command) {
        String extension = command == null ? null : commandProviders.get(command.toLowerCase(Locale.ROOT));
        if (extension == null)
            return "Unknown command \"".concat(String.valueOf(command)).concat("\"");
        return "\"".concat(command)
                .concat("\" is provided by the ")
                .concat(extension)
                .concat(" extension, which is not installed.");
    }

    public Editor(Frame f) {
        display = new Display(this);
        dispatcher = new Dispatcher(this);
        init();
        try {
            frame = f != null ? f : new Frame(this);
        }
        catch (RuntimeException | Error e) {
            // Leave no frameless editor in the list.
            editorList.remove(this);
            throw e;
        }
    }

    /**
     * Creates an editor with no frame, for use without a display.
     *
     * The buffer, the caret and every editing primitive work normally; only
     * the window does not exist. Methods that would reach through to the
     * frame (status(), getStatusBar(), setFocusToDisplay()) are null-guarded
     * and do nothing. Package private: this is for tests and for exercising
     * the editing engine headlessly, not for ordinary use.
     */
    Editor() {
        display = new Display(this);
        dispatcher = new Dispatcher(this);
        init();
        frame = null;
    }

    private void init() {
        // Add this editor to the global editor list.
        editorList.add(this);

        setLayout(new BorderLayout());
        display.setDoubleBuffered(true);
        add(display, BorderLayout.CENTER);

        if (!GraphicsEnvironment.isHeadless())
            new DropTarget(display, dispatcher);

        north = new JPanel(new BorderLayout());
        add(north, BorderLayout.NORTH);
        addLocationBar();
        addVerticalScrollBar();
        maybeAddHorizontalScrollBar();

        display.addKeyListener(dispatcher);
        display.addMouseListener(dispatcher);
        display.addMouseMotionListener(dispatcher);

        addMouseWheelListener(this);
        addComponentListener(this);
    }

    public static final boolean isDebugEnabled() {
        return debug;
    }

    // Set once by Startup.main.
    static void setDebugEnabled(boolean b) {
        debug = b;
    }

    static void setSaveSession(boolean b) {
        saveSession = b;
    }

    static void setSessionProperties(SessionProperties properties) {
        sessionProperties = properties;
    }

    static void setTagFileManager(TagFileManager manager) {
        tagFileManager = manager;
    }

    private LocationBar locationBar;

    public final LocationBar getLocationBar() {
        return locationBar;
    }

    public final int getLocationBarHeight() {
        if (locationBar != null)
            return locationBar.getHeight();
        else
            return 0;
    }

    public final HistoryTextField getLocationBarTextField() {
        return locationBar == null ? null : locationBar.getTextField();
    }

    // The location bar, and a prompt's.
    private JPanel north;
    // The buffer's component at the display's left, or null.
    private JComponent beside;

    // The owner of the hint's virtual text.
    private static final String HINT = "hint";

    private FilterBar filterBar;

    /** Shows the mode's filters in a bar over the window, or takes the bar away when it has none. */
    public void updateFilterBar() {
        final List<? extends Transient.Item> filters = buffer == null ? null : getMode().getFilters(this);
        if (filters == null || filters.isEmpty()) {
            if (filterBar != null) {
                north.remove(filterBar);
                filterBar = null;
                north.revalidate();
            }
            return;
        }
        if (filterBar == null) {
            filterBar = new FilterBar(this);
            north.add(filterBar, BorderLayout.SOUTH);
            north.revalidate();
        }
        filterBar.refresh();
    }

    /** The bar of the mode's filters over the window, or null. */
    public FilterBar getFilterBar() {
        return filterBar;
    }

    /**
     * Shows the mode's hint over the buffer's first line, as Neogit does,
     * with the keys of the edit mode in use. It scrolls away with the text.
     */
    public void updateHint() {
        if (buffer == null)
            return;
        final List<String[]> items = hintItems();
        final VirtualTextLayer layer = items == null ? buffer.virtualTextIfAny() : buffer.getVirtualText();
        if (layer == null)
            return;
        if (items == null) {
            layer.clear(HINT);
            return;
        }
        final List<VirtualText.Run> runs = new ArrayList<>();
        runs.add(VirtualText.Run.of("Hint:  "));
        for (String[] item : items) {
            if (runs.size() > 1)
                runs.add(VirtualText.Run.of(" · "));
            runs.add(VirtualText.Run.bold(item[0]));
            runs.add(VirtualText.Run.of(" " + item[1]));
        }
        final List<VirtualText> hint = List.of(VirtualText.top(List.of(runs)));
        if (!hint.equals(layer.get(HINT)))
            layer.set(HINT, hint);
    }

    /** The hint as plain text, "key what · key what", or null for none. */
    String hintText() {
        final List<String[]> items = hintItems();
        return items == null ? null : joinHint(items, (key, what) -> key + " " + what, " · ");
    }

    private static String joinHint(List<String[]> items, BinaryOperator<String> item, String separator) {
        final StringJoiner joiner = new StringJoiner(separator);
        for (String[] i : items)
            joiner.add(item.apply(i[0], i[1]));
        return joiner.toString();
    }

    // { key, what } for each of the mode's hints. In vim edit mode the key
    // is vim's mode key if there is one, written as vim writes keys; else
    // the mode's own, as j writes them. A command with neither is left out.
    private List<String[]> hintItems() {
        final String[][] hints = getMode().getHints(buffer);
        if (hints == null || hints.length == 0)
            return null;
        final boolean vim = getInputHandler() != null;
        final KeyMap modal = vim ? buffer.getModalKeyMapForMode() : null;
        final List<String[]> items = new ArrayList<>();
        for (String[] h : hints) {
            KeyMapping mapping = modal == null ? null : modal.getKeyMapping(h[0]);
            if (mapping == null)
                mapping = buffer.getKeyMapForMode().getKeyMapping(h[0]);
            if (mapping == null)
                continue;
            final String key = vim
                    ? KeyNotation.name(mapping.getKeyCode(), mapping.getKeyChar(), mapping.getModifiers())
                    : shortKey(mapping.getKeyText());
            items.add(new String[] { key, h[1] });
        }
        return items.isEmpty() ? null : items;
    }

    // 'x' as x, and Shift D as D.
    private static String shortKey(String key) {
        if (key.length() == 3 && key.charAt(0) == '\'' && key.charAt(2) == '\'')
            return key.substring(1, 2);
        if (key.length() == 7 && key.startsWith("Shift ") && Character.isUpperCase(key.charAt(6)))
            return key.substring(6);
        return key;
    }

    // Shown only for a prompt, in a panel that is to have none.
    private boolean promptOnlyLocationBar;

    /**
     * The location bar for a prompt to use. The panel, when it is to have
     * none, gets one until focus is back in the text.
     */
    public final LocationBar getPromptLocationBar() {
        if (locationBar == null && hidesLocationBar()) {
            locationBar = new LocationBar(this);
            north.add(locationBar, BorderLayout.NORTH);
            promptOnlyLocationBar = true;
            locationBar.update();
            // Gone when the prompt is, wherever focus goes: a file opened from
            // the panel takes it to the window behind.
            locationBar.getTextField().addFocusListener(new FocusAdapter() {
                @Override
                public void focusLost(FocusEvent e) {
                    if (!e.isTemporary())
                        SwingUtilities.invokeLater(Editor.this::dropPromptLocationBar);
                }
            });
            revalidate();
        }
        return locationBar;
    }

    private void dropPromptLocationBar() {
        if (promptOnlyLocationBar && locationBar != null && !locationBar.getTextField().isFocusOwner()) {
            removeLocationBar();
            revalidate();
            repaint();
        }
    }

    public final HistoryTextField getPromptTextField() {
        final LocationBar bar = getPromptLocationBar();
        return bar == null ? null : bar.getTextField();
    }

    // The panel, when the preference says it has no location bar, and a
    // buffer whose window is a side pane of another's, as a search preview.
    private boolean hidesLocationBar() {
        if (buffer != null && buffer.hidesLocationBar())
            return true;
        return frame != null
                && frame.isPanel(this)
                && !preferences().getBooleanProperty(Property.TRANSIENT_PANEL_LOCATION_BAR);
    }

    public final void repaintLocationBar() {
        if (locationBar != null)
            locationBar.repaint();
    }

    public void addLocationBar() {
        if (locationBar == null && !hidesLocationBar()) {
            locationBar = new LocationBar(this);
            north.add(locationBar, BorderLayout.NORTH);
        }
    }

    public void removeLocationBar() {
        if (locationBar != null) {
            north.remove(locationBar);
            locationBar = null;
            promptOnlyLocationBar = false;
        }
    }

    public void updateLocation() {
        if (locationBar != null) {
            HistoryTextField textField = locationBar.getTextField();
            // A window with no frame, as in tests, has no focus to keep.
            if (textField == null || frame == null || textField != frame.getFocusedComponent())
                locationBar.update();
        }
        // The location's buffer, renamed or replaced, is the title's when this window is current.
        if (frame != null && frame.getCurrentEditor() == this)
            frame.titleChanged();
    }

    private MultiSplitLayout.Leaf layoutLeaf;

    /** The LayoutLeaf is used by the EditorPane to locate each Editor in the MultiSplitLayout. */
    MultiSplitLayout.Leaf getLayoutLeaf() {
        return layoutLeaf;
    }

    void setLayoutLeaf(MultiSplitLayout.Leaf layoutLeaf) {
        this.layoutLeaf = layoutLeaf;
    }

    // XXX: check usages. semantics changed from 'get the editor across the split' to 'get the paired editor or parent editor or null'
    public final Editor getOtherEditor() {
        return frame.getOtherEditor(this);
    }

    public final Editor getPairedEditor() {
        return frame.getPairedEditor(this);
    }

    public static int indexOf(Editor editor) {
        for (int i = getEditorCount() - 1; i >= 0; i--) {
            if (editor == getEditor(i))
                return i;
        }

        return -1;
    }

    /** The window showing buffer, the current one if it does; else null. */
    public static Editor windowShowing(Buffer buffer) {
        if (buffer == null)
            return null;
        if (currentEditor != null && currentEditor.getBuffer() == buffer)
            return currentEditor;
        for (Editor ed : editorList)
            if (ed.getBuffer() == buffer)
                return ed;
        return null;
    }

    public static final EditorList getEditorList() {
        return editorList;
    }

    public static final int getEditorCount() {
        return editorList.size();
    }

    public static final Editor getEditor(int i) {
        return editorList.get(i);
    }

    public static final void removeEditor(Editor editor) {
        CompletionCommands.cancelAutomatic(editor);
        editor.closeCaretPopup();
        editor.disposeWordHighlighter();
        editorList.remove(editor);
    }

    public static final void removeEditors(Collection<Editor> editors) {
        for (Editor editor : editors) {
            CompletionCommands.cancelAutomatic(editor);
            editor.closeCaretPopup();
            editor.disposeWordHighlighter();
        }
        editorList.removeAll(editors);
    }

    public final Frame getFrame() {
        return frame;
    }

    // Returns height in lines.
    public int getWindowHeight() {
        return getDisplay().getHeight() / Display.getCharHeight();
    }

    public void setWindowHeight(int n) {
        frame.setWindowHeight(this, n);
    }

    private static final List<Frame> frames = new ArrayList<>();

    static void addFrame(Frame frame) {
        frames.add(frame);
    }

    static void removeFrame(Frame frame) {
        frames.remove(frame);
        if (frame.getSidebar() != null)
            frame.getSidebar().dispose();
    }

    public static int indexOf(Frame frame) {
        for (int i = getFrameCount() - 1; i >= 0; i--) {
            if (frame == getFrame(i))
                return i;
        }

        return -1;
    }

    public static final int getFrameCount() {
        return frames.size();
    }

    public static final Frame getFrame(int i) {
        if (i >= 0 && i < frames.size())
            return frames.get(i);
        return null;
    }

    public final Buffer getBuffer() {
        return buffer;
    }

    // Non-null only while this editor is showing a buffer whose editMode
    // asks for one. See getInputHandler().
    private InputHandler inputHandler;
    private String inputHandlerEditMode;

    /**
     * The thing that gets first refusal on every keystroke, or null in j's
     * ordinary non-modal editing.
     *
     * Resolved from the buffer's editMode each time it is asked for, so that
     * switching buffers, or reloading preferences, takes effect immediately.
     * Text and the read-only lists -- directories, results, output, man
     * pages -- get one, their own commands on keys their modes give them
     * (Mode.getModalKeyMap); shells, images and mailboxes, whose keys are
     * all their own, do not.
     */
    public final InputHandler getInputHandler() {
        if (buffer == null || !takesModalInput(buffer))
            return null;
        final String editMode = buffer.getStringProperty(Property.EDIT_MODE);
        if (editMode == null || editMode.equals("simple"))
            return null;
        if (!editMode.equals(inputHandlerEditMode)) {
            inputHandler = "vim".equals(editMode) ? new VimInputHandler() : null;
            inputHandlerEditMode = editMode;
            if (inputHandler == null)
                Log.error("unknown editMode \"" + editMode + "\"");
        }
        return inputHandler;
    }

    /**
     * Points this editor at a buffer without any of the activation
     * bookkeeping that activate() does -- no loading, no cursor changes, no
     * dialogs, no sidebar update. Only for an editor with no frame, where
     * there is nothing to keep in sync. Use activate() everywhere else.
     */
    void setBufferDirectly(Buffer buf) {
        Debug.assertTrue(frame == null);
        buffer = buf;
    }

    public final Mode getMode() {
        return buffer.getMode();
    }

    public final int getModeId() {
        return buffer.getModeId();
    }

    public final Formatter getFormatter() {
        return buffer.getFormatter();
    }

    public final Display getDisplay() {
        return display;
    }

    public final Dispatcher getDispatcher() {
        return dispatcher;
    }

    public static final TagFileManager getTagFileManager() {
        return tagFileManager;
    }

    public final Sidebar getSidebar() {
        return frame != null ? frame.getSidebar() : null;
    }

    public final StatusBar getStatusBar() {
        return frame != null ? frame.getStatusBar() : null;
    }

    public static final PendingOperations getPendingOperations() {
        return pendingOperations;
    }

    private VerticalScrollBar verticalScrollBar;

    private VerticalScrollBarListener verticalScrollBarListener;

    // The buffer's own there, or none.
    private void updateBeside() {
        final JComponent c = buffer.besideDisplay(this);
        final boolean changed = c != beside;
        if (changed) {
            if (beside != null)
                remove(beside);
            beside = c;
            if (c != null)
                add(c, BorderLayout.WEST);
        }
        final boolean left = scrollBarsLeft();
        if (!changed && left == scrollBarsLeft)
            return;
        scrollBarsLeft = left;
        if (verticalScrollBar != null)
            add(verticalScrollBar, left ? BorderLayout.WEST : BorderLayout.EAST);
        placeHorizontalScrollBar();
        revalidate();
        repaint();
    }

    // Whether the vertical scroll bar is at the left, away from the gutter
    // at the right, the corner below it with it.
    private boolean scrollBarsLeft;

    private boolean scrollBarsLeft() {
        return buffer != null && buffer.isGutterOnRight() && beside == null;
    }

    boolean isScrollBarLeft() {
        return scrollBarsLeft;
    }

    VerticalScrollBar getVerticalScrollBar() {
        return verticalScrollBar;
    }

    // The horizontal scroll bar beside the corner, at the vertical's side.
    private void placeHorizontalScrollBar() {
        if (horizontalScrollBar != null && horizontalScrollBar.getParent() instanceof JPanel panel) {
            panel.remove(horizontalScrollBar);
            panel.add(horizontalScrollBar, scrollBarsLeft ? 1 : 0);
        }
    }

    public void addVerticalScrollBar() {
        if (verticalScrollBar == null) {
            verticalScrollBar = new VerticalScrollBar(this);
            verticalScrollBar.setMinimum(0);
            add(verticalScrollBar, scrollBarsLeft ? BorderLayout.WEST : BorderLayout.EAST);
            verticalScrollBarListener = new VerticalScrollBarListener(this);
            verticalScrollBar.addAdjustmentListener(verticalScrollBarListener);
        }
    }

    public void removeVerticalScrollBar() {
        if (verticalScrollBar != null) {
            if (verticalScrollBarListener != null) {
                verticalScrollBar.removeAdjustmentListener(verticalScrollBarListener);
                verticalScrollBarListener = null;
            }
            remove(verticalScrollBar);
            verticalScrollBar = null;
        }
    }

    private HorizontalScrollBar horizontalScrollBar;

    public HorizontalScrollBar getHorizontalScrollBar() {
        return horizontalScrollBar;
    }

    private HorizontalScrollBarListener horizontalScrollBarListener;

    public void maybeAddHorizontalScrollBar() {
        if (horizontalScrollBar == null) {
            if (prefs.getBooleanProperty(Property.ENABLE_HORIZONTAL_SCROLL_BAR)) {
                horizontalScrollBar = new HorizontalScrollBar(this);
                horizontalScrollBar.setMinimum(0);
                JPanel panel = new JPanel();
                panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
                panel.add(horizontalScrollBar);
                final int height = horizontalScrollBar.getPreferredSize().height;
                panel.add(Box.createRigidArea(new Dimension(height, height)));
                add(panel, BorderLayout.SOUTH);
                placeHorizontalScrollBar();
                horizontalScrollBarListener = new HorizontalScrollBarListener(this);
                horizontalScrollBar.addAdjustmentListener(horizontalScrollBarListener);
            }
        }
    }

    public void removeHorizontalScrollBar() {
        if (horizontalScrollBar != null) {
            if (horizontalScrollBarListener == null) {
                horizontalScrollBar.removeAdjustmentListener(horizontalScrollBarListener);
                horizontalScrollBarListener = null;
            }
            // Remove JPanel containing scroll bar.
            remove(horizontalScrollBar.getParent());
            horizontalScrollBar = null;
        }
    }

    public static Editor currentEditor() {
        return currentEditor;
    }

    // Lisp calls this off the event thread; the hooks run outside the lock.
    public static void setCurrentEditor(Editor editor) {
        final Editor oldCurrentEditor;
        synchronized (Editor.class) {
            oldCurrentEditor = currentEditor;
            currentEditor = editor;
        }
        if (editor.getFrame() != null)
            editor.getFrame().setCurrentEditor(editor);
        if (editor != oldCurrentEditor) {
            editor.repaintLocationBar();
            if (oldCurrentEditor != null) {
                if (oldCurrentEditor.getBuffer() != null)
                    oldCurrentEditor.getBuffer().clearProvisionalDelimiter();
                oldCurrentEditor.repaintLocationBar();
            }
            Extensions.hooks().bufferActivated(editor.getBuffer());
            viewChanged(editor);
        }
    }

    public static Buffer currentBuffer() {
        return currentEditor.buffer;
    }

    public static Frame getCurrentFrame() {
        return currentEditor.getFrame();
    }

    public static Editor createNewFrame() {
        Editor ed = new Editor(null);
        ed.getFrame().updateControls();
        ed.getFrame().placeWindow();
        return ed;
    }

    public void newFrame() {
        saveView();
        Editor ed = createNewFrame();
        ed.activate(buffer);
        ed.getFrame().setVisible(true);
        setCurrentEditor(ed);
        ed.updateDisplay();
        display.repaint();
        Runnable r = () -> {
            currentEditor.setFocusToDisplay();
        };
        SwingUtilities.invokeLater(r);
    }

    public View getCurrentView() {
        return views.get(buffer);
    }

    // Might return null.
    public final View getView(SystemBuffer buf) {
        return views.get(buf);
    }

    public final void setView(SystemBuffer buf, View view) {
        views.put(buf, view);
    }

    public void removeView(SystemBuffer buf) {
        views.remove(buf);
    }

    // Find or create a view of buf.
    View findOrCreateView(Buffer buf) {
        View view = views.get(buf);
        if (view == null) {
            view = buf.getLastView();
            if (view == null)
                view = buf.getInitialView();
            views.put(buf, view);
        }
        return view;
    }

    public final void saveView() {
        buffer.saveView(this);
    }

    private final void restoreView() {
        buffer.restoreView(this);
    }

    public final Position getDot() {
        return dot;
    }

    public final Position getDotCopy() {
        return dot != null ? new Position(dot) : null;
    }

    public final void setDot(Position pos) {
        dot = pos;
        if (buffer != null)
            buffer.clearProvisionalDelimiterIfMoved(dot);
    }

    public final void setDot(Line line, int offset) {
        setDot(new Position(line, offset));
    }

    public void setDot(int lineNumber, int offset) {
        Line line = buffer.getLine(lineNumber);
        if (line != null)
            setDot(line, offset);
    }

    public final Line getDotLine() {
        return dot.getLine();
    }

    public final int getDotLineNumber() {
        return dot.lineNumber();
    }

    public final int getDotOffset() {
        return dot.getOffset();
    }

    public final Selection getSelection() {
        return selection;
    }

    public final void setSelection(Selection selection) {
        this.selection = selection;
    }

    public final Position getMark() {
        return mark;
    }

    public void setMarkAtDot() {
        setMark(new Position(dot));
        selection = new Selection();
    }

    public void setMark(Position pos) {
        mark = pos;
        if (mark == null) {
            selection = null;
            setColumnSelection(false);
        }
    }

    public void setMark(int lineNumber, int offset) {
        Line line = buffer.getLine(lineNumber);
        if (line != null)
            setMark(new Position(line, offset));
    }

    public final void setColumnSelection(boolean b) {
        isColumnSelection = b;
    }

    public final boolean isColumnSelection() {
        return isColumnSelection;
    }

    public final void notSupportedForColumnSelections() {
        MessageDialog.showMessageDialog(this, "Operation not supported for column selections", "Error");
    }

    public final Line getMarkLine() {
        return mark.getLine();
    }

    public final int getMarkLineNumber() {
        return mark.lineNumber();
    }

    public final int getMarkOffset() {
        return mark.getOffset();
    }

    public File getCurrentDirectory() {
        return buffer.getCurrentDirectory();
    }

    public File getCompletionDirectory() {
        return buffer.getCompletionDirectory();
    }

    public void adjustMarkers(Line line) {
        if (line == null)
            return;
        Position pos = null; // Where all displaced markers go.
        if (line.next() != null)
            pos = new Position(line.next(), 0);
        else if (line.previous() != null)
            pos = new Position(line.previous(), line.previous().length());
        if (pos == null)
            return;
        for (int i = 0; i < Editor.getEditorCount(); i++) {
            Editor ed = Editor.getEditor(i);
            if (ed.getBuffer() == buffer) {
                if (ed.getDotLine() == line) {
                    ed.getDot().moveTo(pos);
                    ed.moveCaretToDotCol();
                }
                if (ed.getMark() != null && ed.getMarkLine() == line)
                    ed.setMark(null); // Take no chances.
                if (ed.getTopLine() == line) {
                    ed.setTopLine(pos.getLine());
                    ed.setUpdateFlag(REPAINT);
                }
            } else {
                // Not presently displayed, but possibly in a stored view.
                View view = ed.views.get(buffer);
                if (view != null) {
                    if (view.dot != null && view.dot.getLine() == line)
                        view.dot.moveTo(pos);
                    if (view.mark != null && view.mark.getLine() == line)
                        view.mark = null;
                    if (view.topLine == line)
                        view.topLine = pos.getLine();
                }
            }
        }
        for (int i = 0; i < bookmarks.length; i++) {
            Marker m = bookmarks[i];
            if (m != null && m.getLine() == line)
                m.setPosition(pos);
        }
    }

    public static Marker[] getBookmarks() {
        return bookmarks;
    }

    /** Where a bookmark's name is kept, or -1 for a name that is not one. */
    static int bookmarkIndex(char name) {
        if (name >= '0' && name <= '9')
            return name - '0';
        if (name >= 'A' && name <= 'Z')
            return 11 + name - 'A';
        return -1;
    }

    /** A bookmark by name, 0 to 9 or A to Z, or null. */
    public static Marker getBookmark(char name) {
        final int index = bookmarkIndex(name);
        return index < 0 ? null : bookmarks[index];
    }

    /** Sets a bookmark by name, or with null forgets it. */
    public static void setBookmark(char name, Marker marker) {
        final int index = bookmarkIndex(name);
        if (index >= 0)
            setBookmark(index, marker);
    }

    /** The temporary marker, which has no name. */
    public static void setTemporaryMarker(Marker marker) {
        setBookmark(10, marker);
    }

    private static void setBookmark(int index, Marker marker) {
        bookmarks[index] = marker;
        // Its old and new buffers' scroll bars mark it.
        for (Editor ed : getEditorList())
            ed.repaintScrollBar();
    }

    private void repaintScrollBar() {
        if (verticalScrollBar != null)
            verticalScrollBar.repaint();
    }

    public char getDotChar() {
        Debug.assertTrue(dot != null);
        return dot.getChar();
    }

    // closeParen's highlight of the matching paren, while it shows.
    Timer parenFlash;
    /*package*/ static int parenFlashMillis = 300;

    public final void moveDotTo(Position pos) {
        if (pos != null)
            moveDotTo(pos.getLine(), pos.getOffset());
    }

    public void moveDotTo(Line line, int offset) {
        if (dot == null)
            return;
        addUndo(SimpleEdit.MOVE);
        if (mark != null) {
            setMark(null);
            dot.moveTo(line, offset);
            setUpdateFlag(REPAINT);
        } else {
            updateDotLine();
            dot.moveTo(line, offset);
            updateDotLine();
        }
        moveCaretToDotCol();
    }

    public boolean okToClose(Buffer buf) {
        if (buf.getType() != Buffer.TYPE_NORMAL)
            return true;
        if (buf.isUntitled() || buf.isModified()) {
            makeNext(buf);
            activate(buf);
            repaintNow();
            if (!CloseBufferConfirmationDialog.confirmClose(this, buf))
                return false;
        }
        return true;
    }

    public boolean execute(String command) throws NoSuchMethodException {
        String[] array = parseCommand(command);
        if (array == null)
            return false;
        String methodName = array[0];
        String parameters = array[1];
        return execute(methodName, parameters);
    }

    /** Runs the named command. Throws NoSuchMethodException if there is none, or it takes no such argument. */
    public boolean execute(String commandName, String parameters) throws NoSuchMethodException {
        if (commandName == null)
            return false;
        Command command = CommandTable.getCommand(commandName);
        if (command == null)
            throw new NoSuchMethodException(commandName);
        return execute(command, parameters);
    }

    /** Runs the command. A failure inside it is logged, and still counts as handled. */
    public boolean execute(Command command, String parameters) throws NoSuchMethodException {
        // An armed quotedInsert takes keys before any binding, so a command now came
        // from a menu, the mouse or a prompt: the quote is over.
        cancelQuotedInsert();
        try {
            if (!command.run(this, parameters))
                throw new NoSuchMethodException(command.getName());
        }
        catch (VirtualMachineError e) {
            throw e;
        }
        catch (RuntimeException | Error e) {
            Log.error(e);
        }
        return true;
    }

    // FIXME Removed hard-coded Control G!
    public static boolean checkKeyboardQuit(Object object) {
        if (object instanceof JEvent e) {
            if (e.getID() == JEvent.KEY_PRESSED) {
                if (e.getKeyCode() == 0x47 && e.getModifiers() == CTRL_MASK)
                    return true;
            }
            return false;
        }
        if (object instanceof KeyEvent e) {
            if (e.getID() == KeyEvent.KEY_PRESSED) {
                if (e.getKeyCode() == 0x47 && Keys.keyModifiers(e) == CTRL_MASK)
                    return true;
            }
            return false;
        }
        return false;
    }

    private KeyMap requestedKeyMap;
    private EventSequence currentEventSequence;
    private boolean local;

    // The popup by the caret, and whether the command running replaces it.
    private CaretPopup caretPopup;
    private boolean caretPopupReplaced;

    // A prefix edit is armed by an input event and checked at commandRan,
    // after the dispatcher's ordinary typed-character fallback has run.
    private JEvent automaticBackspaceEvent;
    private AWTEvent automaticEditEvent;
    private Buffer automaticEditBuffer;
    private Line automaticEditLine;
    private String automaticEditText;
    private long automaticEditRevision;
    private int automaticEditOffset;
    private char automaticEditChar; // zero for Backspace

    /** Shows popup in place of any caret popup there was. */
    public void showCaretPopup(CaretPopup popup) {
        CompletionCommands.cancelAutomatic(this);
        clearAutomaticEdit();
        if (caretPopup != null && caretPopup != popup)
            caretPopup.removed();
        caretPopup = popup;
    }

    public CaretPopup getCaretPopup() {
        return caretPopup;
    }

    public void closeCaretPopup() {
        final CaretPopup popup = caretPopup;
        caretPopup = null;
        caretPopupReplaced = false;
        if (popup != null)
            popup.removed();
    }

    /**
     * The command running shows another caret popup in place of this one,
     * later: it is kept past the command's end until then, so it doesn't
     * flash.
     */
    public void replacingCaretPopup() {
        caretPopupReplaced = caretPopup != null;
    }

    /**
     * A command ran: the caret popup closes, unless a key sequence is only
     * begun, the buffer hears of it, and the toolbar shows what is enabled
     * now.
     */
    void commandRan() {
        if (buffer != null)
            buffer.afterCommand(this);
        if (caretPopup != null)
            caretPopup.afterCommand(this);
        MarkdownInlineImages.onEdit(this);
        MarkdownFences.onEdit(this);
        final WordHighlighter wh = wordHighlighter();
        if (wh != null)
            wh.onCommand();
        viewChanged(this);
        final Editor current = currentEditor();
        if (current != null && current.getFrame() != null)
            current.getFrame().updateToolbar();
        if (!isKeySequencePending()) {
            if (caretPopupReplaced)
                caretPopupReplaced = false;
            else
                closeCaretPopup();
        }
        finishAutomaticEdit();
    }

    private static final List<Consumer<Editor>> viewWatchers = new CopyOnWriteArrayList<>();

    /** Tells the view watchers editor's caret or buffer may have changed. */
    static void viewChanged(Editor editor) {
        for (Consumer<Editor> watcher : viewWatchers)
            watcher.accept(editor);
    }

    /** watcher is told after every command, a switch of window, and a scroll that moves the caret. */
    public static void registerViewWatcher(Consumer<Editor> watcher) {
        viewWatchers.add(watcher);
    }

    /** Removes the same watcher instance supplied to registerViewWatcher. */
    public static void unregisterViewWatcher(Consumer<Editor> watcher) {
        viewWatchers.remove(watcher);
    }

    // Whether a plain key types its character: no modal edit mode, or one
    // inserting or replacing, its caret not a block.
    private boolean typesText() {
        final InputHandler handler = getInputHandler();
        return handler == null || handler.getCaretShape() != InputHandler.CaretShape.BLOCK;
    }

    /** Whether a key sequence is begun and waits for its next key. */
    public boolean isKeySequencePending() {
        if (requestedKeyMap != null)
            return true;
        final InputHandler handler = getInputHandler();
        return handler != null && handler.getPendingCommand() != null;
    }

    public boolean handleJEvent(JEvent event) {
        clearAutomaticEdit();
        // Dispatcher normally consumes the typed event paired with a bound
        // Backspace press. A stray typed Backspace is not a new action.
        if (event.getID() != JEvent.KEY_TYPED || event.getKeyChar() != '\b')
            CompletionCommands.cancelAutomatic(this);

        final boolean typed = event.getID() == JEvent.KEY_TYPED
                && event.getModifiers() == 0
                && !Character.isISOControl(event.getKeyChar())
                && event.getKeyChar() != KeyEvent.CHAR_UNDEFINED;
        final boolean backspace = event.getID() == JEvent.KEY_PRESSED
                && event.getKeyCode() == KeyEvent.VK_BACK_SPACE
                && (event.getModifiers() & ~SHIFT_MASK) == 0;
        if (!(typed || backspace) || !canTrackAutomaticEdit())
            return dispatchJEvent(event);

        automaticBackspaceEvent = backspace ? event : null;
        try {
            final boolean handled = dispatchJEvent(event);
            // A handled typed event ran a binding, not the dispatcher's
            // ordinary character insertion.
            if (typed && !handled && caretPopup == null)
                trackAutomaticEdit(event.getKeyChar());
            return handled;
        }
        finally {
            automaticBackspaceEvent = null;
        }
    }

    private boolean canTrackAutomaticEdit() {
        if (caretPopup != null || insertingKeyText || quotedInsertArmed() || isPairingSuppressed() || requestedKeyMap != null
                || buffer == null || dot == null || mark != null || !getMode().completesAsYouType()
                || buffer.isReadOnly() || buffer.isBusy() || buffer.isWriteLocked()
                || !buffer.getEditInputPolicy().allowsAssists())
            return false;
        final InputHandler handler = getInputHandler();
        return handler == null || (handler instanceof VimInputHandler vim
                && vim.getState().getMode() == VimMode.INSERT && vim.getPendingCommand() == null);
    }

    private void trackAutomaticBackspace(JEvent event, Object command) {
        if (event == automaticBackspaceEvent
                && (command instanceof String name && name.equalsIgnoreCase("backspace")
                    || command instanceof Command c && c == CommandTable.getCommand("backspace")))
            trackAutomaticEdit('\0');
    }

    private void trackAutomaticEdit(char typed) {
        final Line line = getDotLine();
        final String text = line.getText();
        final int offset = getDotOffset();
        if (offset > text.length())
            return;
        final int codePoint;
        if (typed == '\0') {
            if (offset == 0)
                return;
            codePoint = text.codePointBefore(offset);
        } else if (Character.isSurrogate(typed)) {
            // A supplementary symbol arrives as two typed events. Only
            // the completed pair can make a request.
            if (!Character.isLowSurrogate(typed) || offset == 0 || !Character.isHighSurrogate(text.charAt(offset - 1)))
                return;
            codePoint = Character.toCodePoint(text.charAt(offset - 1), typed);
        } else {
            codePoint = typed;
        }
        if (!getMode().isIdentifierPart(codePoint))
            return;
        automaticEditEvent = dispatcher.getLastEvent();
        automaticEditBuffer = buffer;
        automaticEditLine = line;
        automaticEditText = text;
        automaticEditRevision = buffer.getTextRevision();
        automaticEditOffset = offset;
        automaticEditChar = typed;
    }

    private void clearAutomaticEdit() {
        automaticEditEvent = null;
        automaticEditBuffer = null;
        automaticEditLine = null;
        automaticEditText = null;
    }

    private void finishAutomaticEdit() {
        final boolean edited = automaticEditLine != null && isCompletedAutomaticEdit();
        clearAutomaticEdit();
        if (edited)
            CompletionCommands.afterPrefixEdit(this);
        else
            CompletionCommands.cancelAutomatic(this);
    }

    private boolean isCompletedAutomaticEdit() {
        if (automaticEditEvent == null || dispatcher.getLastEvent() != automaticEditEvent
                || buffer != automaticEditBuffer || dot == null || getDotLine() != automaticEditLine
                || !canTrackAutomaticEdit()
                || buffer.getTextRevision() != automaticEditRevision + 1)
            return false;
        final boolean backspace = automaticEditChar == '\0';
        final int delta = backspace ? -1 : 1;
        final int offset = getDotOffset();
        final String text = automaticEditLine.getText();
        return offset == automaticEditOffset + delta
                && text.length() == automaticEditText.length() + delta
                && (backspace || text.charAt(offset - 1) == automaticEditChar)
                && text.regionMatches(0, automaticEditText, 0, Math.min(offset, automaticEditOffset))
                && text.regionMatches(offset, automaticEditText, automaticEditOffset, text.length() - offset);
    }

    private boolean dispatchJEvent(JEvent event) {
        char keyChar = event.getKeyChar();
        int keyCode = event.getKeyCode();
        int modifiers = event.getModifiers();
        // quotedInsert takes the next key before any binding, modal ones included.
        // A click, or a key for another editor or buffer, ends it instead.
        if (quotedInsertEditor != null) {
            if (quotedInsertArmed() && event.getID() != JEvent.MOUSE_PRESSED)
                return EditCommands.quotedInsertKey(this, event);
            cancelQuotedInsert();
        }
        if (insertingKeyText) {
            EditCommands.insertKeyTextInternal(this, keyChar, keyCode, modifiers);
            return true;
        }
        if (caretPopup != null)
            caretPopup.beforeKeyEvent(this, event);
        // Popups explicitly opt in to taking their declared keys during
        // text entry. A pending key sequence always keeps precedence.
        if (caretPopup != null
                && caretPopup.getKeyMap() != null
                && !isKeySequencePending()
                && (!typesText() || caretPopup.handlesTextEntryKeys())
                && runKeyMap(caretPopup.getKeyMap(), event))
            return true;
        // Modal editing gets first refusal, but stays out of a key sequence
        // that is already in progress so that Emacs-style prefix keys and
        // keyboardQuit keep working.
        if (requestedKeyMap == null) {
            final InputHandler handler = getInputHandler();
            if (handler != null) {
                switch (handler.handle(this, event)) {
                    case CONSUMED:
                        return true;
                    case DEFER:
                        // Skip the key maps and wait for the key typed event,
                        // which is the one that says which character it is.
                        return false;
                    case PASS_THROUGH:
                        break;
                }
            }
        }
        return handleKeyMapEvent(event);
    }

    /**
     * Runs whatever j's own key maps bind an event to, with no input handler
     * in front of them. For an input handler that wants j's binding for a
     * key and to do something after it, as vim edit mode does with Enter.
     *
     * @return false when nothing is bound
     */
    public boolean handleKeyMapEvent(JEvent event) {
        final char keyChar = event.getKeyChar();
        final int keyCode = event.getKeyCode();
        final int modifiers = event.getModifiers();
        KeyMapping mapping = null;
        if (requestedKeyMap != null) {
            if (checkKeyboardQuit(event)) {
                requestedKeyMap = null;
                currentEventSequence = null;
                local = false;
                status("");
                return false;
            }
            mapping = requestedKeyMap.lookup(keyChar, keyCode, modifiers);
            // "When both the global and local definitions of a key are other
            // keymaps, the next character is looked up in both keymaps, with
            // the local definition overriding the global one. The character
            // after the `C-x' is looked up in both the major mode's own keymap
            // for redefined `C-x' commands and in `ctl-x-map'. If the major
            // mode's own keymap for `C-x' commands contains `nil', the
            // definition from the global keymap for `C-x' commands is used."
            // (from the documentation for xemacs 21.4.17)
            if (mapping == null && local) {
                // Not found in local keymap.
                EventSequence copy = currentEventSequence.copy();
                copy.addEvent(event);
                mapping = KeyMap.getGlobalKeyMap().lookupEventSequence(copy);
            }
        } else {
            // Look in mode-specific key map.
            mapping = buffer.getKeyMapForMode().lookup(keyChar, keyCode, modifiers);
            if (mapping != null)
                local = true;
            else if (event.getID() == JEvent.KEY_TYPED && keyChar == 'q' && modifiers == 0
                    && buffer.closesOnTransientShortcuts()) {
                // q closes help, results and output, in whatever mode, as
                // the status bar says.
                closeTransient();
                return true;
            } else
                // Look in global key map.
                mapping = KeyMap.getGlobalKeyMap().lookup(keyChar, keyCode, modifiers);
        }
        if (mapping == null) {
            if (event.getID() == JEvent.KEY_TYPED) {
                // Reset.
                requestedKeyMap = null;
                currentEventSequence = null;
                local = false;
            }
            return false;
        }
        if (mapping != null) {
            Object command = mapping.getCommand();
            if (command instanceof KeyMap keyMap) {
                // Emacs-style key sequence.
                beginSequence(event, keyMap);
                return true;
            }
            trackAutomaticBackspace(event, command);
            if (isRecordingMacro())
                Macro.record(this, command);
            if (command instanceof String commandString) {
                requestedKeyMap = null;
                currentEventSequence = null;
                local = false;
                if (commandString.length() > 0 && commandString.charAt(0) == '(') {
                    runScriptBinding(commandString);
                    return true;
                }
                String[] array = parseCommand(commandString);
                if (array != null) {
                    String methodName = array[0];
                    String parameters = array[1];
                    try {
                        return execute(methodName, parameters);
                    }
                    catch (NoSuchMethodException ignored) {}
                }
            } else if (command instanceof Command c) {
                requestedKeyMap = null;
                currentEventSequence = null;
                local = false;
                try {
                    execute(c, null);
                }
                catch (NoSuchMethodException e) {
                    Log.error(e);
                }
                return true;
            } else if (command instanceof ScriptFunction scriptFunction) {
                requestedKeyMap = null;
                currentEventSequence = null;
                local = false;
                try {
                    runScriptBinding(scriptFunction);
                }
                catch (Throwable e) {
                    Log.error(e);
                }
                return true;
            }
        }
        return false;
    }

    private boolean recordingScriptBinding;

    final boolean isRecordingScriptBinding() {
        return recordingScriptBinding;
    }

    private void runScriptBinding(Object script) {
        boolean enclosing = recordingScriptBinding;
        recordingScriptBinding |= isRecordingMacro();
        try {
            if (script instanceof ScriptFunction function)
                function.invoke();
            else
                executeCommand((String) script);
        } finally {
            recordingScriptBinding = enclosing;
        }
    }

    /** Whether a key sequence goes on, its next key yet to come, as after a prefix key. */
    public boolean isInKeySequence() {
        return requestedKeyMap != null;
    }

    // A key sequence goes on: the next key is looked up in keyMap.
    private void beginSequence(JEvent event, KeyMap keyMap) {
        if (currentEventSequence == null)
            currentEventSequence = new EventSequence();
        currentEventSequence.addEvent(event);
        requestedKeyMap = keyMap;
        status(currentEventSequence.getStatusText() + "-");
    }

    /** Runs the command km binds an event to, if it binds one. */
    public boolean runKeyMap(KeyMap km, JEvent event) {
        final KeyMapping mapping = km.lookup(event.getKeyChar(), event.getKeyCode(), event.getModifiers());
        if (mapping == null)
            return false;
        // A prefix, as a mode's "-" before "-a": the next key is looked up in its map.
        if (mapping.getCommand() instanceof KeyMap prefix) {
            currentEventSequence = null;
            local = true;
            beginSequence(event, prefix);
            return true;
        }
        trackAutomaticBackspace(event, mapping.getCommand());
        try {
            if (mapping.getCommand() instanceof Command c) {
                execute(c, null);
                return true;
            }
            if (mapping.getCommand() instanceof String s)
                return execute(s);
        }
        catch (NoSuchMethodException e) {
            Log.error(e);
        }
        return false;
    }

    public KeyMapping getKeyMapping(char keyChar, int keyCode, int modifiers) {
        if (requestedKeyMap != null)
            return requestedKeyMap.lookup(keyChar, keyCode, modifiers);
        // Look in mode-specific key map.
        KeyMapping mapping = buffer.getKeyMapForMode().lookup(keyChar, keyCode, modifiers);
        if (mapping != null)
            return mapping;
        // Look in global key map.
        return KeyMap.getGlobalKeyMap().lookup(keyChar, keyCode, modifiers);
    }

    // Returns multiple values: mapping, mode.
    // mode == null means it's a global mapping.
    public Object[] getKeyMapping(String command) {
        final KeyMapping mapping = getKeyMapping(buffer, command);
        Object[] values = new Object[2];
        values[0] = mapping;
        // Null for a global mapping.
        values[1] = mapping != null && buffer.getKeyMapForMode().getKeyMapping(command) == mapping ? getMode() : null;
        return values;
    }

    /** The mapping that runs command in buffer: its mode's, else a global one its mode doesn't hide; null for none. */
    public static KeyMapping getKeyMapping(Buffer buffer, String command) {
        // Look in buffer-local keymap first.
        KeyMapping mapping = buffer.getKeyMapForMode().getKeyMapping(command);
        if (mapping != null)
            return mapping;
        // If not found there, try global keymap.
        mapping = KeyMap.getGlobalKeyMap().getKeyMapping(command);
        // Don't let a global mapping hide a different mapping of the same
        // keystroke in the buffer-local keymap!
        if (mapping != null) {
            KeyStroke keyStroke = KeyStroke.getKeyStroke(mapping.getKeyCode(), mapping.getModifiers());
            if (buffer.getKeyMapForMode().lookup(keyStroke) != null)
                mapping = null;
        }
        return mapping;
    }

    public final int getAbsoluteCaretCol() {
        return display.getAbsoluteCaretCol();
    }

    public final void setAbsoluteCaretCol(int col) {
        display.setAbsoluteCaretCol(col);
    }

    private int goalColumn;

    public final void setGoalColumn(int col) {
        goalColumn = col;
    }

    public void moveDotToGoalCol() {
        if (buffer.getBooleanProperty(Property.RESTRICT_CARET)) {
            final int limit = buffer.getCol(getDotLine(), getDotLine().length());
            moveDotToCol(goalColumn > limit ? limit : goalColumn);
            moveCaretToDotCol();
        } else {
            setAbsoluteCaretCol(goalColumn);
            moveDotToCaretCol();
        }
    }

    void maybeResetGoalColumn() {
        switch (lastCommand) {
            case COMMAND_UP:
            case COMMAND_DOWN:
            case COMMAND_PAGE_UP:
            case COMMAND_PAGE_DOWN:
            case COMMAND_WINDOW_UP:
            case COMMAND_WINDOW_DOWN:
                return;
            default:
                goalColumn = getAbsoluteCaretCol();
                return;
        }
    }

    public void maybeScrollCaret() {
        if (dot == null)
            return;
        // Don't scroll the caret if a region is selected!
        if (mark != null)
            return;
        if (buffer.getBooleanProperty(Property.SCROLL_CARET)) {
            final int dotLineNumber = dot.lineNumber();
            // Inside the margin, which the reframe would otherwise scroll back to.
            final int margin = display.scrollMargin();
            Line topLine = display.getFirstWholeLine();
            if (topLine.previousVisible() != null)
                topLine = Display.linesBelow(topLine, margin);
            if (dotLineNumber < topLine.lineNumber()) {
                // Caret is above window.
                addUndo(SimpleEdit.SCROLL_CARET);
                dot.moveTo(topLine, 0);
                updateDotLine();
                moveCaretToDotCol();
                goalColumn = 0;
                viewChanged(this);
                return;
            }
            Line bottomLine = display.getBottomLine();
            if (bottomLine.nextVisible() != null)
                bottomLine = Display.linesAbove(bottomLine, margin);
            if (dotLineNumber > bottomLine.lineNumber()) {
                // Caret is below window.
                addUndo(SimpleEdit.SCROLL_CARET);
                updateDotLine();
                dot.moveTo(bottomLine, 0);
                updateDotLine();
                moveCaretToDotCol();
                goalColumn = 0;
                viewChanged(this);
            }
        }
    }

    final Position getEob() {
        return buffer.getEnd();
    }

    public void mouseMoveDotToPoint() {
        AWTEvent e = dispatcher.getLastEvent();
        if (e instanceof MouseEvent mouseEvent)
            mouseMoveDotToPoint(mouseEvent);
    }

    public void mouseMoveDotToPoint(MouseEvent e) {
        addUndo(SimpleEdit.MOVE);
        if (mark != null)
            unmark();
        display.moveCaretToPoint(e.getPoint());
        if (buffer.getBooleanProperty(Property.RESTRICT_CARET))
            moveCaretToDotCol();

        // Dec 13 2002 6:30 PM
        // Without this, focus ends up in the location bar textfield if you
        // click in the edit window after using the openFile completion list
        // to open a file. Weird.
        Editor.restoreFocus();
    }

    public void mouseSelect() {
        if (dot != null) {
            AWTEvent e = dispatcher.getLastEvent();
            if (e instanceof MouseEvent mouseEvent) {
                Position pos = display.positionFromPoint(mouseEvent.getPoint());
                addUndo(SimpleEdit.MOVE);
                Position min, max;
                if (mark == null) {
                    // New selection.
                    setMarkAtDot();
                    dot = pos;
                    moveCaretToDotCol();
                    Region r = new Region(this);
                    min = r.getBegin();
                    max = r.getEnd();
                } else {
                    // Adjust existing selection.
                    Region r = new Region(this);
                    min = r.getBegin();
                    max = r.getEnd();
                    if (pos.isBefore(r.getBegin())) {
                        min = pos;
                        mark = r.getEnd();
                    } else if (pos.isAfter(r.getEnd())) {
                        max = pos;
                        mark = r.getBegin();
                    } else {
                        // Click was inside selected region.
                        if (Position.getDistance(r.getBegin(), pos) < Position.getDistance(r.getEnd(), pos)) {
                            // Click was closer to beginning of region.
                            mark = r.getEnd();
                        } else
                            mark = r.getBegin();
                    }
                    dot = pos;
                    moveCaretToDotCol();
                }
                // Minimize repaint.
                if (max.lineNumber() - min.lineNumber() < display.getRows()) {
                    Line line = min.getLine();
                    Line endLine = max.getLine();
                    while (line != null && line != endLine) {
                        update(line);
                        line = line.next();
                    }
                    update(endLine);
                } else
                    setUpdateFlag(REPAINT);
            }
        }
    }

    public void mouseSelectColumn() {
        if (dot != null) {
            AWTEvent e = dispatcher.getLastEvent();
            if (e instanceof MouseEvent mouseEvent) {
                if (getMark() == null)
                    setMarkAtDot();
                display.moveCaretToPoint(mouseEvent.getPoint());
                setColumnSelection(true);
                display.setUpdateFlag(REPAINT);
            }
        }
    }

    private JPopupMenu popup;

    public void mouseShowContextMenu() {
        AWTEvent e = dispatcher.getLastEvent();
        if (e instanceof MouseEvent mouseEvent)
            showContextMenu(buffer.getMode().getContextMenu(this), mouseEvent);
    }

    /** Shows menu at the mouse, kept within the display; nothing for null. */
    public void showContextMenu(JPopupMenu menu, MouseEvent mouseEvent) {
        popup = menu;
        if (popup == null)
            return;
        int x = display.toScreenX(mouseEvent.getX());
        int y = mouseEvent.getY();
        Dimension dimPopup = popup.getPreferredSize();
        Dimension dimDisplay = display.getSize();
        int xMax = dimDisplay.width - dimPopup.width - 5;
        int yMax = dimDisplay.height - dimPopup.height - 5;
        if (x > xMax)
            x = xMax;
        else
            ++x;
        if (y > yMax)
            y = yMax;
        else
            ++y;
        popup.show(mouseEvent.getComponent(), x, y);
    }

    public final JPopupMenu getPopup() {
        return popup;
    }

    public final void setPopup(JPopupMenu popup) {
        this.popup = popup;
    }

    public void killPopup() {
        if (popup != null) {
            popup.setVisible(false);
            popup = null;
            restoreFocus();
        }
    }

    // Moves dot to the requested absolute column, based on the tab size of
    // the buffer. If the requested column is past the end of the line, dot is
    // moved to the end of the line.
    public void moveDotToCol(int goal) {
        if (dot == null)
            return;

        dot.moveToCol(goal, buffer.getTabWidth());
        updateDotLine();

        // Support tab chars in buffer. If we're not beyond the end of the
        // line, make sure we're on an actual character.
        if (dot.getOffset() < dot.getLineLength())
            moveCaretToDotCol();
    }

    public final void moveDotToCaretCol() {
        moveDotToCol(display.getAbsoluteCaretCol());
    }

    public final void moveCaretToDotCol() {
        if (buffer != null)
            buffer.clearProvisionalDelimiterIfMoved(dot);
        display.moveCaretToDotCol();
    }

    public final void repaintDisplay() {
        display.setUpdateFlag(REPAINT);
        display.repaint();
        // What repaints the whole text, as new signs or search, may move marks.
        repaintScrollBar();
    }

    public final void repaintNow() {
        display.repaintNow();
    }

    // Adds whitespace to fill the area between the end of the actual text on
    // a line and the location of the caret, if it's beyond the end of the
    // text. Dot is moved to the end of the appended whitespace. Does nothing
    // if caret is not past end of text.
    public void fillToCaret() {
        final int where = display.getAbsoluteCaretCol();
        final Line dotLine = getDotLine();
        String s = getFillString(dotLine, where);
        if (s != null) {
            buffer.withWriteLock(() -> {
                Position end = new Position(dotLine, dotLine.length());
                if (!checkEditAllowed(end, end))
                    return;
                addUndo(SimpleEdit.LINE_EDIT);
                dotLine.setText(dotLine.getText().concat(s));
                buffer.modified();
                dot.setOffset(dotLine.length());
            });
        }
    }

    private String getFillString(Line line, int where) {
        int end = buffer.getCol(line, line.length());
        if (where <= end)
            return null;
        final int width = where - end;

        // For sanity, only use actual tab chars at beginning of line!
        if (buffer.getUseTabs() && line.length() == 0) {
            StringBuilder sb = new StringBuilder(width);
            int col = 0;
            final int tabWidth = buffer.getTabWidth();
            while (col + tabWidth <= width) {
                sb.append('\t');
                col += tabWidth;
            }
            while (col < width) {
                sb.append(' ');
                ++col;
            }
            return sb.toString();
        } else
            return Utilities.spaces(width);
    }

    public final int getDotCol() {
        return buffer.getCol(dot);
    }

    // Insert string at dot, put dot at end of inserted string.
    // No undo.
    public void insertStringInternal(String s) {
        if (!checkEditAllowed(dot, dot))
            return;
        updateInAllEditors(getDotLine());
        buffer.insertString(dot, s);
    }

    // Fills the space (if any) between dot and caret and inserts
    // the char in question.
    public void insertChar(char c) {
        final Line dotLine = getDotLine();
        if (getDotOffset() > dotLine.length()) {
            // Shouldn't happen.
            Debug.bug();
            Log.error("insertChar dot offset = " + getDotOffset() + " dotLine length = " + dotLine.length());
            // Enforce sanity and carry on.
            dot.setOffset(dotLine.length());
        }
        if (!buffer.withWriteLock(() -> {
            if (!checkEditAllowed(dot, dot))
                return;
            addUndo(SimpleEdit.LINE_EDIT);
            fillToCaret();
            StringBuilder sb = new StringBuilder(dotLine.substring(0, getDotOffset()));
            sb.append(c);
            sb.append(dotLine.substring(getDotOffset()));
            dotLine.setText(sb.toString());
            dot.moveRight();
            moveCaretToDotCol();
            buffer.modified();
        }))
            return;
        updateInAllEditors(dotLine);
    }

    public void insertChar() {
        if (!checkReadOnly())
            return;
        String input = InputDialog.showInputDialog(this, "Character:", "Insert Character");
        if (input == null || input.length() == 0)
            return;
        repaintNow();
        int c = parseNumericInput(input);
        if (c >= 0 && c < 0xfffe)
            insertChar((char) c);
        else
            MessageDialog.showMessageDialog(this, "Invalid character", "Insert Character");
    }

    // Used only by insertChar and insertByte. Doesn't understand a leading
    // minus sign.
    static int parseNumericInput(String input) {
        int n = -1;
        input = input.trim();
        try {
            if (input.startsWith("0x") || input.startsWith("0X"))
                n = Integer.parseInt(input.substring(2), 16);
            else if (input.startsWith("0"))
                n = Integer.parseInt(input, 8);
            else
                n = Integer.parseInt(input, 10);
        }
        catch (NumberFormatException e) {
            Log.error(e);
        }
        return n;
    }

    public void gotoline(int lineNumber) {
        Line line = buffer.getLine(lineNumber);
        if (line != null)
            setDot(line, 0);
    }

    public void saveState() {
        if (saveSession) {
            // Make sure information about current buffer is up-to-date.
            saveView();

            Session.saveDefaultSession();
            if (sessionName != null)
                if (prefs.getBooleanProperty(Property.AUTOSAVE_NAMED_SESSIONS))
                    Session.saveCurrentSession();
            sessionProperties.saveWindowPlacement();
            sessionProperties.save();
        }
    }

    // Returns true if the buffer is active and there has been some change
    // that requires us to redraw the menus, title bar or display, false
    // otherwise.
    public boolean reactivate(Buffer buf) {
        if (buf instanceof ImageBuffer imageBuffer)
            return imageBuffer.reactivate();

        if (buf.getType() != Buffer.TYPE_NORMAL)
            return false;
        if (buf.isUntitled())
            return false;

        // BUG! Why don't we reload binary mode buffers?
        if (buf.getModeId() == BINARY_MODE)
            return false;

        final File file = buf.getFile();
        if (file == null || file.isRemote() || !file.isFile())
            return false;

        boolean changed = false;

        // Check read-only status even if buffer is not loaded so buffer list
        // will be correct.
        if (buf.readOnly == file.canWrite()) {
            // Read-only status has changed.
            buf.readOnly = !buf.readOnly;
            changed = true;
            // Let the user know if the file associated with a modified buffer
            // is no longer writable.
            if (buf.readOnly && buf.isLoaded() && buf.isModified())
                MessageDialog.showMessageDialog(file.canonicalPath().concat(" is no longer writable"), "Warning");
        }

        if (buf.isLoaded()) {
            if (file.lastModified() != buf.getLastModified()) {
                if (buf.isModified()) {
                    String prompt = file.canonicalPath() + " has changed on disk. Reload and lose current changes?";
                    if (confirm("Reload File From Disk", prompt)) {
                        FileCommands.reload(this, buf);
                        changed = true;
                    } else
                        buf.setLastModified(file.lastModified());
                } else {
                    // No need for confirmation.
                    FileCommands.reload(this, buf);
                    changed = true;
                }
            }
        }

        return changed;
    }

    public void setFocus(JComponent c) {
        frame.setFocus(c);
    }

    public JComponent getFocusedComponent() {
        return frame != null ? frame.getFocusedComponent() : null;
    }

    public void setFocusToDisplay() {
        if (promptOnlyLocationBar) {
            removeLocationBar();
            revalidate();
        }
        if (frame != null)
            frame.setFocus(display);
    }

    public static final void restoreFocus() {
        Runnable r = () -> {
            if (currentEditor != null)
                currentEditor.setFocusToDisplay();
        };
        SwingUtilities.invokeLater(r);
    }

    @Override
    public void componentHidden(ComponentEvent e) {}

    @Override
    public void componentMoved(ComponentEvent e) {}

    @Override
    public void componentResized(ComponentEvent e) {
        updateScrollBars();
        if (buffer != null)
            buffer.windowResized(this);
        MarkdownInlineImages.onResize(this);
    }

    @Override
    public void componentShown(ComponentEvent e) {}

    @Override
    public void mouseWheelMoved(MouseWheelEvent e) {
        CompletionCommands.cancelAutomatic(this);
        closeCaretPopup();
        // Without this, focus ends up in the location bar textfield if you use
        // the mouse wheel in the edit window after using the openFile
        // completion list to open a file.
        // See also mouseMoveDotToPoint(MouseEvent).
        setFocusToDisplay();

        if (e.isShiftDown()) {
            int rotation = e.getWheelRotation();
            if (rotation < 0)
                display.windowLeft(-rotation);
            else if (rotation > 0)
                display.windowRight(rotation);
            return;
        }
        // A touchpad or free-spinning wheel turns by fractions of a click.
        // The system's setting may be a page a click instead of some lines.
        int lines = buffer.getIntegerProperty(Property.WHEEL_SCROLL_LINES);
        if (lines <= 0) {
            if (e.getScrollType() == MouseWheelEvent.WHEEL_BLOCK_SCROLL)
                lines = Math.max(1, display.getRows() - 1);
            else
                lines = Math.max(1, e.getScrollAmount());
        }
        final double rotation = e.getPreciseWheelRotation();
        double pixels = wheelPixels + rotation * lines * Display.getCharHeight();
        int dy = (int) pixels;
        wheelPixels = pixels - dy;
        // Whole clicks are eased; a touchpad's small steps are smooth already.
        final boolean whole = rotation == Math.rint(rotation);
        final long start = System.nanoTime();
        if (dy != 0)
            display.wheelScroll(dy, whole);
        if (!whole && preferences().getBooleanProperty(Property.DEBUG_SCROLL_TIMING))
            Log.info(
                String.format(
                    "scroll wheel %.3f clicks, %+dpx at once in %.2fms",
                    rotation,
                    dy,
                    (System.nanoTime() - start) / 1e6));
    }

    // What the wheel has turned that is not yet a whole pixel.
    private double wheelPixels;

    public void ensureActive() {
        if (frame == null)
            return;
        if (!frame.isActive()) {
            for (int i = 0; i < getFrameCount(); i++) {
                Frame f = getFrame(i);
                if (f.isActive()) {
                    f.dispatchEvent(new WindowEvent(f, WindowEvent.WINDOW_DEACTIVATED));
                    break;
                }
            }
            frame.dispatchEvent(new WindowEvent(frame, WindowEvent.WINDOW_ACTIVATED));
        }
    }

    void maybeExit() {
        int numModifiedBuffers = 0;

        for (Buffer buf : Editor.getBufferList()) {
            if (buf.isModified())
                ++numModifiedBuffers;
        }

        if (numModifiedBuffers > 0) {
            StringBuilder sb = new StringBuilder("Really exit with ");
            sb.append(numModifiedBuffers);
            sb.append(" modifed buffer");
            if (numModifiedBuffers > 1)
                sb.append('s');
            sb.append('?');
            if (!confirm("Really exit?", sb.toString()))
                return;
        }

        setWaitCursor();

        saveState();
        RecentFiles.getInstance().save();

        // Delete all autosave files.
        for (Buffer buf : Editor.getBufferList())
            buf.deleteAutosaveFile();

        Autosave.deleteCatalogFile();

        // Call dispose on all buffers.
        for (Buffer buf : Editor.getBufferList())
            buf.dispose();

        // Clean up temporary directory.
        Directories.cleanTempDirectory();

        // Clean up cache  directory.
        Cache.cleanup();

        Server.stopServer();
        pendingOperations.run();
        setDefaultCursor();
        System.exit(0);
    }

    // See if we have the requested file in a buffer. If not, and if the file
    // actually exists, make a new buffer for it.
    public static Buffer getBuffer(File file) {
        if (file == null)
            return null;
        Buffer buf = bufferList.findBuffer(file);
        if (buf != null)
            return buf;
        if (file.isRemote())
            return Buffer.createBuffer(file);
        if (file.isDirectory())
            return new DirectoryBuffer(file);
        if (file.isFile()) {
            if (!file.canRead()) {
                MessageDialog.showMessageDialog("File is not readable", "Error");
                return null;
            }
            return Buffer.createBuffer(file);
        }
        if (file.exists()) {
            // The file exists, but it's neither a directory nor a "normal"
            // file. This can occur on Linux if an SMB mount goes south.

            // Not a very informative error message, but this is what bash says
            // in the SMB mount case.
            currentEditor.status("I/O error");
        }
        return null;
    }

    public void switchToBuffer(Buffer buf) {
        if (buf != null) {
            if (!buf.isPaired()
                    && (buffer == null || !buffer.isPaired())
                    && buf.getFrameView() == null
                    && (buffer == null || buffer.getFrameView() == null)) {
                // This is the easy case. Both the buffer we're switching in
                // and the buffer we're switching out are unpaired.
                activate(buf);
            } else {
                // We're either switching in a paired buffer or switching out
                // a paired buffer (or both). Delegate to our frame, since we
                // may end up closing this editor.
                frame.switchToBuffer(this, buf);
            }
            Sidebar sidebar = getSidebar();
            if (sidebar != null)
                sidebar.setBuffer();
        } else
            Debug.bug();
    }

    /**
     * Shows a buffer picked from this window, made next in the buffer list,
     * where it belongs: a transient buffer in the panel, opened for it; from
     * the panel, any other in the window behind it; else here.
     *
     * @return the window it is in, now the current one
     */
    public Editor show(Buffer buf) {
        return show(buf, true);
    }

    /** As show(buf), made next in the buffer list only with makeNext, as cycling through it must not. */
    public Editor show(Buffer buf, boolean makeNext) {
        Editor ed = placeFor(buf);
        if (buf != null && buf != ed.getBuffer()) {
            if (makeNext)
                ed.makeNext(buf);
            ed.switchToBuffer(buf);
        }
        // Half of a pair goes in its own window, as a message under its
        // mailbox's, and leaving a frame view puts its windows back, ed's
        // gone or showing another: the window it is in is the one returned.
        if (buf != null && frame != null) {
            if (frame.getCurrentEditor().getBuffer() == buf)
                ed = frame.getCurrentEditor();
            else if (ed.getBuffer() != buf && frame.findEditor(buf) != null)
                ed = frame.findEditor(buf);
        }
        return ed;
    }

    // The window for show(), made current; the panel opened for a transient buffer.
    private Editor placeFor(Buffer buf) {
        if (frame == null || buf == null)
            return this;
        final boolean inPanel = frame.isPanel(this);
        if (!inPanel && buf.isTransient() && !buf.isPaired())
            return frame.openInPanel(this, buf, true);
        // A pair goes in the windows, never the panel.
        if (inPanel && (!buf.isTransient() || buf.isPaired())) {
            final Editor ed = frame.getWindowBehindPanel();
            if (ed != null && ed != this) {
                setCurrentEditor(ed);
                frame.setMenu();
                frame.setToolbar();
                ed.setFocusToDisplay();
                return ed;
            }
        }
        return this;
    }

    private static boolean takesModalInput(Buffer buf) {
        return switch (buf.getType()) {
            case SystemBuffer.TYPE_NORMAL, SystemBuffer.TYPE_DIRECTORY, SystemBuffer.TYPE_OUTPUT, SystemBuffer.TYPE_MAN,
                    SystemBuffer.TYPE_LIST_OCCURRENCES -> true;
            default -> false;
        };
    }

    public void makeNext(final Buffer buf) {
        bufferList.makeNext(buf, buffer);
    }

    public Buffer openFile(File file) {
        Buffer buf = getBuffer(file);
        if (buf != null) {
            Debug.assertTrue(bufferList.contains(buf));
            return buf;
        }
        if (file.isRemote())
            return null;
        // File is local.
        if (!file.exists()) {
            if (confirm("Create file?", file.canonicalPath() + " does not exist. Create?"))
                return Buffer.createBuffer(file);
        }
        return null;
    }

    public Buffer openFiles(List<String> list) {
        if (list == null)
            return null;
        final int listSize = list.size();
        if (listSize < 2)
            return null;
        Buffer toBeActivated = null;
        // First string is directory.
        String dirname = list.get(0);
        File directory = File.getInstance(dirname);
        History openFileHistory = new History("openFile.file");
        int lineNumber = -1;
        for (int i = 1; i < listSize; i++) {
            String s = list.get(i);
            if (s == null || s.length() == 0)
                continue;
            if (s.charAt(0) == '+') {
                try {
                    lineNumber = Integer.parseInt(s.substring(1)) - 1;
                }
                catch (NumberFormatException ignored) {}
                continue;
            }
            // Aliases.
            String value = getAlias(s);
            if (value != null)
                s = value;
            Opener opener = Extensions.opener(s);
            if (opener != null) {
                Buffer buf = opener.getBuffer(this, s);
                if (buf != null) {
                    makeNext(buf);
                    toBeActivated = buf;
                }
                continue;
            }
            File file = File.getInstance(directory, s);
            if (file == null) {
                MessageDialog.showMessageDialog(this, "Invalid path ".concat(s), "Invalid Path");
                continue;
            }
            if (Utilities.isFilenameAbsolute(s) || s.startsWith("./") || s.startsWith(".\\"))
                ; // No tricks.
            else if (!file.exists()) {
                // Look in source and include paths as appropriate.
                File f = Utilities.findFile(this, s);
                if (f != null)
                    file = f;
                else {
                    // Not found in source or include path.
                    if (s.startsWith("www."))
                        file = File.getInstance("http://".concat(s));
                    else if (s.startsWith("ftp."))
                        file = File.getInstance("ftp://".concat(s));
                }
            }
            if (file.isLocal() && !file.exists()) {
                if (!Utilities.checkParentDirectory(file, "Open File"))
                    continue;
            }
            Buffer buf = openFile(file);
            if (buf != null) {
                Debug.assertTrue(bufferList.contains(buf));
                openFileHistory.append(file.netPath());
                if (lineNumber >= 0) {
                    // Line number was specified on command line.
                    if (buf.isLoaded()) {
                        if (buf == buffer) {
                            // Current buffer.
                            Line line = buffer.getLine(lineNumber);
                            if (line == null) {
                                if (mark != null)
                                    unmark();
                                updateDotLine();
                                dot.moveTo(getEob());
                                updateDotLine();
                                moveCaretToDotCol();
                            } else {
                                addUndo(SimpleEdit.MOVE);
                                if (mark != null)
                                    unmark();
                                updateDotLine();
                                dot.moveTo(line, 0);
                                updateDotLine();
                                moveCaretToDotCol();
                            }
                        } else {
                            // Not current buffer.
                            Buffer oldBuffer = buffer;
                            if (buffer != null)
                                saveView();
                            buffer = buf;
                            findOrCreateView(buffer);
                            restoreView();
                            addUndo(SimpleEdit.MOVE);
                            if (mark != null)
                                unmark();
                            Line line = buffer.getLine(lineNumber);
                            if (line == null) {
                                line = buffer.getFirstLine();
                                while (line.next() != null)
                                    line = line.next();
                                dot.moveTo(line, line.length());
                            } else
                                dot.moveTo(line, 0);
                            saveView();
                            View view = views.get(buffer);
                            if (view != null) {
                                view.shift = 0;
                                view.caretCol = getDotCol();
                            }
                            buffer = oldBuffer;
                            if (buffer != null)
                                restoreView();
                        }
                    } else {
                        // Not yet loaded.
                        View view = findOrCreateView(buf);
                        view.lineNumber = lineNumber;
                        view.offs = 0;
                    }
                }
                Debug.assertTrue(bufferList.contains(buf));
                makeNext(buf);
                Debug.assertTrue(bufferList.contains(buf));
                toBeActivated = buf;
            }
        }
        openFileHistory.save();
        return toBeActivated;
    }

    public void unmark() {
        if (mark != null) {
            setMark(null);
            display.setUpdateFlag(REPAINT); // BUG! Not always necessary!
        }
    }

    /** Starts a caret motion: records the caret for undo and drops the selection. */
    public void beginMotion() {
        addUndo(SimpleEdit.MOVE);
        unmark();
    }

    /** Starts a selecting motion: records the caret for undo and anchors a selection there if there is none. */
    public void beginSelectMotion() {
        addUndo(SimpleEdit.MOVE);
        if (mark == null)
            setMarkAtDot();
    }

    public void cancelBackgroundProcess() {
        BackgroundProcess backgroundProcess = buffer.getBackgroundProcess();
        if (backgroundProcess != null)
            backgroundProcess.cancel();
    }

    // Calls buffer.setMark(null), then returns after doing exactly one thing.
    public void escape() {
        buffer.setMark(null); // keyboard-quit

        // Cancel background process (if any).
        BackgroundProcess backgroundProcess = buffer.getBackgroundProcess();
        if (backgroundProcess != null) {
            backgroundProcess.cancel();
            return;
        }

        if (popup != null) {
            if (popup.isVisible()) {
                killPopup();
                return;
            }
            popup = null;
            // We haven't really done anything yet. Fall through...
        }

        if (lastCommand == COMMAND_EXPAND) {
            Expansion expansion = Expansion.getLastExpansion();
            if (expansion != null) {
                expansion.undo(this);
                return;
            }
        }

        if (buffer instanceof RemoteBuffer && buffer.isEmpty()) {
            BufferCommands.killBuffer(this);
            return;
        }

        if (escapeInternal())
            return;

        if (selection != null && selection.getSavedDot() != null)
            moveDotTo(selection.getSavedDot());
        else if (mark != null)
            moveDotTo(mark);
    }

    public boolean escapeInternal() {
        if (buffer.isTransient()) {
            closeTransient();
            return true;
        }
        if (buffer.getModeId() == CHECKIN_MODE) {
            WindowCommands.otherWindow(this);
            WindowCommands.unsplitWindow(this);
            if (!buffer.isModified())
                BufferCommands.maybeKillBuffer(this, buffer);
            restoreFocus();
            return true;
        }
        // From another window, Escape closes the panel.
        if (frame != null && frame.getPanelEditor() != null) {
            frame.closePanel(true);
            return true;
        }
        // Mail's message in the window under its mailbox's.
        final Editor bound = frame == null ? null : frame.getBoundWindow(this);
        if (bound != null && bound.getBuffer().isTransient()) {
            bound.closeTransient();
            return true;
        }
        Editor ed = getOtherEditor();
        if (ed != null) {
            Buffer buf = ed.getBuffer();
            if (buf.getModeId() == CHECKIN_MODE) {
                WindowCommands.unsplitWindow(this);
                if (!buf.isModified())
                    BufferCommands.maybeKillBuffer(this, buf);
                return true;
            }
        }
        return false;
    }

    /**
     * Kills this window's transient buffer, closing the panel when it is
     * there, with focus back where it came from.
     */
    public void closeTransient() {
        if (frame != null && frame.isPanel(this)) {
            frame.closePanel(true);
            return;
        }
        final Buffer closing = buffer;
        Editor ed = this;
        // A window bound under another, as mail's message under its mailbox,
        // goes with it.
        if (frame != null && frame.getPrimaryWindow(this) != null) {
            // Saves what it keeps of the window, as a message its split.
            closing.windowClosing();
            frame.closeEditor(this);
            ed = frame.getCurrentEditor();
        }
        BufferCommands.maybeKillBuffer(ed, closing);
        restoreFocus();
        Sidebar.refreshSidebarInAllFrames();
    }

    public String getCurrentText() {
        String s = getSelectionOnCurrentLine();
        if (s == null)
            s = getTokenAtDot();
        return (s != null && s.length() > 0) ? s : null;
    }

    public String getSelectionOnCurrentLine() {
        if (dot != null && mark != null && getMarkLine() == getDotLine())
            return new Region(this).toString();
        else
            return null;
    }

    public String getFilenameAtDot() {
        if (dot == null)
            return null;
        Position pos;
        if (mark != null) {
            Region r = new Region(this);

            // Trust the user if there's a highlighted selection on a single
            // line.
            if (r.getBeginLine() == r.getEndLine())
                return r.toString();

            // Otherwise, we want the beginning of the marked region.
            pos = r.getBegin();
        } else
            pos = new Position(dot);
        final Line line = pos.getLine();
        final int limit = line.length();
        int offset = pos.getOffset();
        if (offset == limit)
            --offset;
        StringBuilder sb = new StringBuilder();
        if (offset >= 0 && offset < limit) {
            char c = line.charAt(offset);
            if (Utilities.isFilenameChar(c)) {
                while (offset > 0) {
                    c = line.charAt(--offset);
                    if (!Utilities.isFilenameChar(c)) {
                        ++offset;
                        break;
                    }
                }

                // Now we're looking at the first char of the filename.
                sb.append(line.charAt(offset));
                while (++offset < limit) {
                    c = line.charAt(offset);
                    if (Utilities.isFilenameChar(c)) {
                        sb.append(c);
                    } else if (sb.toString().startsWith("http://")) {
                        // Be more permissive since there may be an appended
                        // query.
                        if (!Character.isWhitespace(c))
                            sb.append(c);
                        else
                            break;
                    } else
                        break;
                }

                // Now we're looking at the first char past the end of the
                // filename. If the filename starts with "http://", make sure
                // it doesn't end with normal punctuation (as is often the
                // case with links embedded in text).
                int length = sb.length();
                while (length > 0) {
                    c = sb.charAt(length - 1);
                    if (".,:;)]>".indexOf(c) >= 0)
                        --length;
                    else
                        break;
                }
                sb.setLength(length);

                Pattern re = Pattern.compile(" line [0-9]+");
                Matcher matcher = re.matcher(line.getText().substring(offset));
                if (matcher.find() && matcher.start() == 0)
                    sb.append(matcher.group());
            }
        }
        return sb.toString();
    }

    String getTokenAtDot() {
        // If a selection is marked, return the token at the beginning of the
        // marked region.
        if (mark != null) {
            Region r = new Region(this);
            return tokenAt(r.getBegin());
        }
        return tokenAt(dot);
    }

    String tokenAt(Position pos) {
        return getMode().getIdentifier(pos);
    }

    /**
     * Deletes the text from start to end, leaving the caret at start --
     * which is also where undo puts it back. The display's caret moves too,
     * even when there is nothing to delete: an insert there is padded out
     * to the display's column.
     */
    public void deleteRegion(Position start, Position end) {
        buffer.withWriteLock(() -> {
            if (!start.equals(end)) {
                if (buffer.needsRenumbering())
                    buffer.renumber();
                if (isColumnSelection()) {
                    Line first = start.lineNumber() <= end.lineNumber() ? start.getLine() : end.getLine();
                    Line last = first == start.getLine() ? end.getLine() : start.getLine();
                    if (!checkEditAllowed(first, 0, last, last.length()))
                        return;
                } else if (!checkEditAllowed(start, end)) {
                    return;
                }
            }
            setMark(end);
            setDot(start);
            moveCaretToDotCol();
            deleteRegion();
        });
    }

    // Handles undo, updates display and marks buffer modified.
    public void deleteRegion() {
        if (mark == null)
            return;
        if (getMarkLine() != getDotLine() || getMarkOffset() != getDotOffset()) {
            if (!buffer.withWriteLock(() -> {
                if (!checkEditAllowed())
                    return;
                Region r = new Region(this);
                if (isColumnSelection()) {
                    deleteColumn(r);
                } else {
                    // A hard update is only necessary if the region spans a
                    // line boundary.
                    boolean hard = getDotLine() != getMarkLine();

                    // Save undo information before calling r.delete() so
                    // the modified flag will be correct if we revert.
                    CompoundEdit compoundEdit = beginCompoundEdit();
                    addUndo(SimpleEdit.MOVE);
                    dot.moveTo(r.getBegin());
                    addUndoDeleteRegion(r);

                    // Sets buffer modified flag.
                    r.delete();

                    endCompoundEdit(compoundEdit);

                    if (hard)
                        buffer.repaint();
                    else
                        updateInAllEditors(getDotLine());
                }
            }))
                return;
            moveCaretToDotCol();
        }
        setMark(null);
    }

    // Leaves dot at beginning of deleted region.
    // Block splits a tab the region's edge cuts through, and leaves the
    // caret at its top left.
    void deleteColumn(Region r) {
        Debug.assertTrue(r.isColumnRegion());
        r.toBlock().delete(this);
    }

    public void insertString(String toBeInserted) {
        if (toBeInserted == null || toBeInserted.length() == 0)
            return;
        final boolean[] allowed = {true};
        if (!buffer.withWriteLock(() -> allowed[0] = checkEditAllowed()) || !allowed[0])
            return;
        CompoundEdit compoundEdit = beginCompoundEdit();
        try {
            if (!EditCommands.deleteForReplacement(this))
                return;
            fillToCaret();
            addUndo(SimpleEdit.INSERT_STRING);
            insertStringInternal(toBeInserted);
            updateInAllEditors(dot.getLine());
            moveCaretToDotCol();
        }
        finally {
            endCompoundEdit(compoundEdit);
        }
        if (getFormatter().parseBuffer())
            buffer.repaint();
    }

    public void centerDialog(JDialog d) {
        d.setLocationRelativeTo(frame);
    }

    public boolean confirm(String title, String text) {
        int response = ConfirmDialog.showConfirmDialog(this, text, title);
        repaintNow();
        return response == RESPONSE_YES;
    }

    public int confirmAll(String title, String text) {
        int response = ConfirmDialog.showConfirmAllDialog(this, text, title);
        repaintNow();
        return response;
    }

    public void clearStatusText() {
        StatusBar statusBar = getStatusBar();
        if (statusBar != null) {
            statusBar.setText(null);
            statusBar.repaint();
        }
    }

    // Save information about buffer being deactivated.
    public void deactivate() {
        Debug.bugIfNot(buffer != null && bufferList.contains(buffer));
        buffer.clearProvisionalDelimiter();
        if (quotedInsertEditor == this)
            cancelQuotedInsert();
        // Through getInputHandler(), not the raw field: the field is a cache
        // that getInputHandler() only refreshes for a buffer that takes modal
        // input, so reading it directly here would clean up a vim session
        // against a shell or image buffer that was never in vim mode.
        final InputHandler handler = getInputHandler();
        if (handler != null)
            handler.editorDeactivated(this);
        buffer.autosave();
        AutoSave.onFocusChange(buffer);
        saveView();
        RecentFiles.getInstance().bufferDeactivated(buffer, dot);
        buffer.windowClosing();
    }

    public void activate(Buffer buf) {
        if (buf == null)
            return;
        final Buffer leaving = buffer;
        final boolean releasing = frame != null && frame.isPanel(this) && (!buf.isTransient() || buf.isPaired());
        activateBuffer(buf);
        if (frame == null || buffer != buf)
            return;
        // The panel only shows transient buffers: given another, it is an
        // ordinary window now, which callers go on using, and what it showed
        // goes, as when the panel closes.
        if (releasing) {
            frame.releasePanel();
            if (leaving != null
                    && leaving != buf
                    && leaving.isTransient()
                    && bufferList.contains(leaving)
                    && !isShown(leaving))
                BufferCommands.maybeKillBuffer(this, leaving);
        }
        frame.checkBinding(this);
    }

    private static boolean isShown(Buffer buf) {
        for (Editor ed : editorList) {
            if (ed.getBuffer() == buf)
                return true;
        }
        return false;
    }

    private void activateBuffer(Buffer buf) {
        Debug.assertTrue(bufferList.contains(buf));
        if (buf == buffer)
            return;
        if (!buf.initialized())
            buf.initialize();
        clearStatusText();
        if (buffer != null && bufferList.contains(buffer)) {
            deactivate();
        }

        // Read-only status may have changed. (We could be switching back from
        // a shell buffer.)
        reactivate(buf);

        buf.setLastActivated(System.currentTimeMillis());
        if (buf.isLoaded()) {
            buffer = buf;
            bufferActivated(false);
        } else {
            setWaitCursor();
            int result = LOAD_FAILED;
            try {
                result = buf.load();
            }
            catch (OutOfMemoryError e) {
                buf.kill();
                Sidebar.setUpdateFlagInAllFrames(SIDEBAR_ALL);
                MessageDialog.showMessageDialog(this, "Insufficient memory to load buffer", "Error");
                return;
            }
            switch (result) {
                case LOAD_COMPLETED:
                    buffer = buf;
                    bufferActivated(true);
                    break;
                case LOAD_PENDING:
                    buffer = buf;
                    buffer.setBusy(true);
                    bufferPending();
                    break;
                case LOAD_FAILED:
                    setDefaultCursor();
                    buffer = buf;
                    bufferActivated(true);
                    MessageDialog.showMessageDialog(this, "Unable to load buffer", "Error");
                    break;
                default:
                    Debug.assertTrue(false);
            }
        }
    }

    public Editor activateInOtherWindow(Buffer buf) {
        return frame.activateInOtherWindow(this, buf);
    }

    public Editor activateInOtherWindow(Buffer buf, float split) {
        return frame.activateInOtherWindow(this, buf, split);
    }

    public Editor displayInOtherWindow(Buffer buf) {
        return frame.displayInOtherWindow(this, buf);
    }

    public void bufferActivated(boolean firstTime) {
        if (buffer.getModeId() == IMAGE_MODE) {
            setDot(null);
            setMark(null);
            display.setTopLine(null);
            display.setShift(0);
            display.setCaretCol(0);
        } else {
            findOrCreateView(buffer);
            restoreView();

            // If the buffer has already been loaded, the caret position will
            // be restored correctly.
            if (firstTime) {
                moveCaretToDotCol();
                FoldCommands.foldOnOpen(this);
            }
        }

        if (dot != null && dot.getOffset() > dot.getLineLength()) {
            dot.setOffset(dot.getLineLength());
            moveCaretToDotCol();
        }

        updateHint();
        updateFilterBar();
        updateBeside();

        // A frameless editor, as a test's, has none of these.
        if (frame != null) {
            frame.updateTitle();
            frame.setMenu();
            frame.setToolbar();
        }

        if (buffer.isBusy())
            setWaitCursor();
        else
            setDefaultCursor();

        setUpdateFlag(REFRAME);
        reframe();
        setUpdateFlag(REPAINT);

        RecentFiles.getInstance().bufferActivated(buffer);

        if (buffer.isTaggable()) {
            tagFileManager.addToQueue(buffer.getCurrentDirectory(), buffer.getMode());
        }

        Sidebar.setUpdateFlagInAllFrames(SIDEBAR_ALL);

        if (firstTime)
            Extensions.hooks().openFile(buffer);
        Extensions.hooks().bufferActivated(buffer);

        MarkdownInlineImages.onActivate(this);
        MarkdownFences.onActivate(this);
    }

    private void bufferPending() {
        // Find or create a view of this buffer.
        findOrCreateView(buffer);
        restoreView();
        updateBeside();

        frame.updateTitle();
        frame.setMenu();
        frame.setToolbar();

        display.repaint();

        Sidebar.setUpdateFlagInAllFrames(SIDEBAR_ALL);
        Sidebar sidebar = getSidebar();
        if (sidebar != null)
            sidebar.setBuffer();
    }

    // Find or create another frame in which to activate the specified buffer.
    public Editor activateInOtherFrame(Buffer buf) {
        Editor ed = null;
        if (getEditorCount() == 1) {
            ed = createNewFrame();
            ed.activate(buf);
            ed.getFrame().setVisible(true);
            ed.updateDisplay();
        } else {
            for (int i = 0; i < getEditorCount(); i++) {
                ed = getEditor(i);
                if (ed != this) {
                    ed.activate(buf);
                    ed.getFrame().toFront();
                    break;
                }
            }
        }
        return ed;
    }

    void requestFocusLater() {
        Runnable r = () -> {
            Editor.this.requestFocus();
        };
        SwingUtilities.invokeLater(r);
    }

    public final boolean addUndo(int type) {
        return SimpleEdit.addUndo(this, type);
    }

    public final boolean addUndoDeleteRegion(Region r) {
        buffer.addEdit(new UndoDeleteRegion(this, r));
        return true;
    }

    public final CompoundEdit beginCompoundEdit() {
        return buffer.beginCompoundEdit();
    }

    public final void endCompoundEdit(CompoundEdit compoundEdit) {
        buffer.endCompoundEdit(compoundEdit);
    }

    void checkDotInOtherFrames() {
        if (getEditorCount() > 1) {
            for (int i = 0; i < getEditorCount(); i++) {
                Editor ed = getEditor(i);
                if (ed != this && ed.getBuffer() == buffer) {
                    if (ed.getDotOffset() > ed.getDotLine().length()) {
                        ed.getDot().setOffset(ed.getDotLine().length());
                        ed.moveCaretToDotCol();
                        ed.updateDotLine();
                    }
                }
            }
        }
    }

    public final void jumpToLine(int lineNumber) {
        jumpToLine(lineNumber, 0);
    }

    public void jumpToLine(int lineNumber, int offset) {
        final Line line = buffer.getLine(lineNumber);
        if (line != null)
            jumpToLine(line, offset);
        else
            MotionCommands.eob(this);
    }

    /** To line of this buffer, offset clamped to it, recorded as a jump. */
    public void jumpToLine(Line line, int offset) {
        line = buffer.jumpTarget(line);
        recordJump();
        moveDotTo(line, Math.max(0, Math.min(offset, line.length())));
        setUpdateFlag(REFRAME);
    }

    public void offset() {
        status(String.valueOf(buffer.getAbsoluteOffset(dot)));
    }

    public void executeCommand() {
        // Use location bar.
        final LocationBar locationBar = getPromptLocationBar();
        if (locationBar != null) {
            locationBar.setLabelText(LocationBar.PROMPT_COMMAND);
            HistoryTextField textField = locationBar.getTextField();
            textField.setHandler(new ExecuteCommandTextFieldHandler(this, textField));
            textField.setHistory(new History("executeCommand.input", 30));
            textField.recallLast();
            textField.selectAll();
            AWTEvent e = dispatcher.getLastEvent();
            if (e != null && e.getSource() instanceof MenuItem) {
                Runnable r = () -> {
                    setFocusToTextField();
                };
                SwingUtilities.invokeLater(r);
            } else
                setFocusToTextField();
        }
    }

    public void executeCommand(String input) {
        executeCommand(input, false);
    }

    private void showEvalError(String message) {
        if (message == null || message.length() == 0)
            message = "Error";
        else {
            StringBuilder sb = new StringBuilder(message);
            sb.setCharAt(0, Character.toUpperCase(sb.charAt(0)));
            message = sb.toString();
        }
        MessageDialog.showMessageDialog(this, message, "Error");
    }

    public void executeCommand(String input, final boolean interactive) {
        input = Utilities.trimLeading(input);
        if (input.length() == 0)
            return;
        if (input.charAt(0) == '(') {
            // A form, for whatever language client is installed. Unwrapping the
            // runtime's own condition types is the client's job; what arrives
            // here is already a message fit to show.
            try {
                EvalResult result = Extensions.session().evalSync(EvalRequest.of(input).origin("command-line"));
                if (result.isError())
                    showEvalError(result.getError());
                else if (interactive)
                    status(result.display());
            }
            catch (EvalException e) {
                showEvalError(e.getMessage());
            }
            return;
        }
        int index = input.indexOf('=');
        if (index >= 0) {
            String key = input.substring(0, index).trim();
            if (key.indexOf(' ') < 0 && key.indexOf('\t') < 0) {
                String value = input.substring(index + 1).trim();
                setProperty(key, value);
                return;
            }
        }
        String[] array = parseCommand(input);
        if (array != null) {
            final String command = array[0];
            final String parameters = array[1];
            Runnable r = () -> {
                try {
                    StatusBar statusBar = getStatusBar();
                    if (statusBar != null)
                        statusBar.setText("");
                    execute(command, parameters);
                    if (interactive && parameters == null) {
                        // Suggest key binding if one is available.
                        Object[] values = getKeyMapping(command);
                        Debug.assertTrue(values != null);
                        Debug.assertTrue(values.length == 2);
                        KeyMapping mapping = (KeyMapping) values[0];
                        Mode mode = (Mode) values[1];
                        if (mapping != null && statusBar != null) {
                            String statusText = statusBar.getMessageText();
                            boolean append = statusText != null && statusText.length() > 0;
                            StringBuilder sb = new StringBuilder();
                            if (append) {
                                sb.append(statusText);
                                sb.append("          ");
                            }
                            sb.append(command);
                            sb.append(" is mapped to ");
                            sb.append(mapping.getKeyText());
                            if (mode != null) {
                                sb.append(" (");
                                sb.append(mode);
                                sb.append(" mode)");
                            } else
                                sb.append(" (global mapping)");
                            status(sb.toString());
                        }
                    }
                }
                catch (NoSuchMethodException e) {
                    MessageDialog.showMessageDialog(Editor.this, unknownCommandMessage(command), "Error");
                }
            };
            if (SwingUtilities.isEventDispatchThread()) {
                r.run();
            } else {
                try {
                    SwingUtilities.invokeAndWait(r);
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                catch (InvocationTargetException e) {
                    Log.debug(e);
                }
            }
        }
    }

    /**
     * Parses input line into command and arguments:
     *   command
     *   command()
     *   command args
     *   command("args")
     */
    static String[] parseCommand(String command) {
        command = Utilities.trimLeading(command);
        // Command name is terminated by whitespace or '('.
        char delimiter = '\0';
        int index = -1;
        int commandLength = command.length();
        for (int i = 0; i < commandLength; i++) {
            char c = command.charAt(i);
            if (c == '(' || Character.isWhitespace(c)) {
                delimiter = c;
                index = i;
                break;
            }
        }
        String methodName, parameters;
        if (index < 0) {
            methodName = command;
            parameters = null;
        } else {
            methodName = command.substring(0, index);
            parameters = Utilities.trimLeading(command.substring(index));
            if (delimiter != '(') {
                if (parameters.startsWith("("))
                    delimiter = '(';
            }
            if (delimiter == '(') {
                // Strip parens.
                int length = parameters.length();
                if (length < 2)
                    return null; // Error.
                if (parameters.charAt(length - 1) != ')')
                    return null; // Error.
                parameters = parameters.substring(1, length - 1).trim();
                length = parameters.length();
                if (length == 0)
                    parameters = null;
                else {
                    // Strip required quotes.
                    if (length < 2)
                        return null; // Error.
                    if (parameters.charAt(0) != '"' || parameters.charAt(length - 1) != '"')
                        return null; // Error.
                    parameters = parameters.substring(1, length - 1); // Done.
                }
            }
        }
        String[] array = new String[2];
        array[0] = methodName;
        array[1] = parameters;
        return array;
    }

    // Set a buffer-specific property.
    private void setProperty(String key, String value) {
        Property property = Property.findProperty(key);
        if (property == null) {
            MessageDialog.showMessageDialog("Property \"" + key + "\" not found", "Error");
            return;
        }
        final boolean succeeded;
        if (value.length() == 0) {
            succeeded = buffer.removeProperty(property);
        } else {
            succeeded = buffer.setPropertyFromString(property, value);
            if (!succeeded)
                invalidPropertyValue(property, value);
        }
        if (succeeded)
            buffer.saveProperties();
    }

    // No error checking.
    public static void setGlobalProperty(String key, String value) {
        if (value == null || value.length() == 0)
            prefs.removeProperty(key);
        else
            prefs.setProperty(key, value);
    }

    private void invalidPropertyValue(Property property, String value) {
        if (property.isIntegerProperty())
            status("Invalid integer value \"" + value + "\"");
        else if (property.isBooleanProperty())
            status("Invalid boolean value \"" + value + "\"");
    }

    public void setFocusToTextField() {
        if (locationBar != null)
            frame.setFocus(locationBar.getTextField());
    }

    public final void updateDotLine() {
        display.lineChanged(dot.getLine());
    }

    // Adds line to changed line list of current frame only.
    public final void update(Line line) {
        display.lineChanged(line);
    }

    /**
     * Adds line to changed line list of all editors in which the current
     * buffer is displayed.
     *
     * @param line      the line
     */
    public static void updateInAllEditors(Line line) {
        if (line != null) {
            for (Editor ed : Editor.getEditorList()) {
                if (ed.getBuffer() == currentEditor.getBuffer())
                    ed.getDisplay().lineChanged(line);
            }
        }
    }

    /**
     * Adds line to changed line list of all editors in which the specified
     * buffer is displayed.
     *
     * @param buffer    the buffer
     * @param line      the line
     */
    public static void updateInAllEditors(Buffer buffer, Line line) {
        if (line != null) {
            for (Editor ed : Editor.getEditorList()) {
                if (ed.getBuffer() == buffer)
                    ed.getDisplay().lineChanged(line);
            }
        }
    }

    // Where the window was when its buffer was last told it scrolled.
    private Line scrolledTop;
    private int scrolledPixels;

    public void updateScrollBars() {
        if (buffer == null)
            return; // Avoid NPE.
        // After a scroll: a buffer may scroll others with it, as a comparison's sides.
        final Line top = display.getTopLine();
        if (top != null && (top != scrolledTop || display.getPixelsAboveTopLine() != scrolledPixels)) {
            scrolledTop = top;
            scrolledPixels = display.getPixelsAboveTopLine();
            buffer.scrolled(this);
        }
        if (!displayReady)
            return;
        updateVerticalScrollBar();
        updateHorizontalScrollBar();
    }

    boolean inScrollBarUpdate = false;

    public void updateVerticalScrollBar() {
        if (verticalScrollBar != null) {
            inScrollBarUpdate = true;
            int y;
            if (getTopLine() != null)
                y = display.getAbsoluteY(getTopLine()) + display.getPixelsAboveTopLine();
            else
                y = display.getPixelsAboveTopLine();
            verticalScrollBar.setValues(y, display.getHeight(), 0, display.getTotalHeight());
            inScrollBarUpdate = false;
            verticalScrollBar.repaintIfMarksStale();
        }
    }

    public void updateHorizontalScrollBar() {
        if (horizontalScrollBar != null)
            horizontalScrollBar.setValues(
                display.getShift() * Display.getCharWidth(),
                display.getWidth(),
                0,
                buffer.getDisplayWidth());
    }

    public void updateDisplay() {
        if (dot != null) {
            if (dot.isHidden()) {
                buffer.appendUndoFold(this);
                FoldCommands.show(this, getDotLine());
            }
            reframe();
        }
        display.endCommand();
        display.repaintChangedLines();
        updateScrollBars();
        // A click inside the selection, or a jump to a scroll bar mark,
        // moves the caret without a command: no commandRan to hear it.
        // A deferred updateDisplay (a finished search preview, say) can
        // reach a closed window: the disposed flag says stay closed.
        if (wordHighlighter != null && !wordHighlighterDisposed)
            wordHighlighter.onCommand();
        Sidebar sidebar = getSidebar();
        if (sidebar != null)
            sidebar.setUpdateFlag(SIDEBAR_POSITION);
        if (frame != null)
            frame.repaintStatusBar();
        if (buffer.isBusy())
            setWaitCursor();
        else
            setDefaultCursor();
    }

    public void updateDisplayLater() {
        Runnable r = () -> {
            updateDisplay();
        };
        SwingUtilities.invokeLater(r);
    }

    // Update display of buf in all windows showing it.
    public static void updateDisplayLater(final Buffer buf) {
        Runnable r = () -> {
            for (int i = 0; i < getEditorCount(); i++) {
                Editor ed = getEditor(i);
                if (ed.getBuffer() == buf)
                    ed.updateDisplay();
            }
        };
        SwingUtilities.invokeLater(r);
    }

    public final Line getTopLine() {
        return display.getTopLine();
    }

    public final void setTopLine(Line line) {
        display.setTopLine(line);
    }

    public final void setUpdateFlag(int mask) {
        display.setUpdateFlag(mask);
    }

    public final void reframe() {
        display.reframe();
    }

    public boolean checkReadOnly() {
        boolean readOnly = buffer.isReadOnly();
        if (readOnly) {
            for (VcsBackend backend : VcsBackends.all()) {
                if (backend instanceof VersionControlHooks hooks && hooks.autoEdit(this)) {
                    readOnly = buffer.isReadOnly();
                    break;
                }
            }
        }
        if (readOnly) {
            status("Buffer is read only");
            return false;
        }
        if (buffer.isLocked())
            return false;
        if (dot == null)
            return false;
        return true;
    }

    /**
     * Whether a user edit whose effective footprint spans {@code [start, end)}
     * is permitted by the buffer's edit-boundary policy. Ordinary buffers
     * always allow it. A protected buffer (an interactive REPL) confines edits
     * to its live input area; a span touching protected transcript is refused
     * before any mutation or undo record. Callers must invoke this under the
     * buffer write lock, before opening a compound edit.
     */
    public boolean checkEditAllowed(Position start, Position end) {
        // The policy compares line numbers; a line created earlier in this
        // event may still carry a stale -1. Renumber when we already hold
        // the write lock so the comparison is against current numbers.
        if (buffer.isWriteLocked() && buffer.needsRenumbering())
            buffer.renumber();
        if (buffer.getEditInputPolicy().allowsEdit(start, end))
            return true;
        status("Cannot edit protected transcript");
        return false;
    }

    /**
     * Whether a user edit spanning the given line/offset endpoints is permitted.
     * Convenience for callers that hold lines rather than positions.
     */
    public boolean checkEditAllowed(Line startLine, int startOffset, Line endLine, int endOffset) {
        return checkEditAllowed(new Position(startLine, startOffset), new Position(endLine, endOffset));
    }

    /**
     * Whether the current edit footprint is permitted. With a selection, the
     * footprint is the whole selection span (a typed character or paste
     * replaces it); without one, the caret. A pure insertion passes the caret.
     */
    public boolean checkEditAllowed() {
        if (buffer.isWriteLocked() && buffer.needsRenumbering())
            buffer.renumber();
        if (mark == null)
            return checkEditAllowed(dot, dot);
        if (isColumnSelection()) {
            // A column selection deletes the column span on every line it
            // covers, so the footprint is those lines in full, not just the
            // two corner positions.
            Line top = mark.getLine().lineNumber() <= dot.getLine().lineNumber()
                    ? mark.getLine() : dot.getLine();
            Line bottom = top == mark.getLine() ? dot.getLine() : mark.getLine();
            return checkEditAllowed(top, 0, bottom, bottom.length());
        }
        if (mark.isBefore(dot))
            return checkEditAllowed(mark, dot);
        return checkEditAllowed(dot, mark);
    }

    public static boolean checkExperimental() {
        return prefs.getBooleanProperty(Property.ENABLE_EXPERIMENTAL_FEATURES);
    }

    public void status(String s) {
        lastStatus = s;
        if (frame != null)
            frame.setStatusText(s);
    }

    /**
     * The last message given to {@link #status}, frame or no frame.
     *
     * A frameless editor drops status messages, which made every fix of the
     * kind "report this error rather than do nothing" untestable: the text
     * is the same either way and the message is the whole change. Public so
     * the modal layer can tell a command that refused from one that ran; the
     * same trade as Display.isRepaintPending.
     */
    public String getLastStatus() {
        return lastStatus;
    }

    private String lastStatus;

    private static boolean displayReady;

    public static final boolean displayReady() {
        return displayReady;
    }

    public static final void setDisplayReady(boolean b) {
        displayReady = b;
    }

    private static final Cursor waitCursor = Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR);

    public final void setWaitCursor() {
        display.setCursor(waitCursor);
    }

    public final void setDefaultCursor() {
        final Cursor cursor;
        if (displayReady && buffer != null)
            cursor = buffer.getDefaultCursor();
        else
            cursor = waitCursor;
        display.setCursor(cursor);
    }

    @Override
    public final void setCursor(Cursor cursor) {
        display.setCursor(cursor);
    }

    public static void loadPreferences() {
        prefs.reload();
        debug = prefs.getBooleanProperty(Property.DEBUG, Editor.debug);
    }

    private boolean insertingKeyText = false;

    void setInsertingKeyText(boolean b) {
        insertingKeyText = b;
    }

    // The editor and buffer an armed quotedInsert is for: one across all frames,
    // so a key, click or command anywhere else ends it.
    private static Editor quotedInsertEditor;
    private static Buffer quotedInsertBuffer;

    void setQuotedInsert(boolean b) {
        quotedInsertEditor = b ? this : null;
        quotedInsertBuffer = b ? buffer : null;
    }

    /** Drops an armed quotedInsert: something other than its next key arrived. */
    static void cancelQuotedInsert() {
        quotedInsertEditor = null;
        quotedInsertBuffer = null;
        // Vim's CTRL-V, CTRL-Q and Alt Q wait in its own handler.
        for (Editor ed : getEditorList())
            if (ed.inputHandler instanceof VimInputHandler vim)
                vim.cancelQuote();
    }

    private boolean quotedInsertArmed() {
        return quotedInsertEditor == this && quotedInsertBuffer == buffer;
    }

    static void runStartupScript() {
        File file = File.getInstance(Directories.getConfigDirectory(), "init.lisp");
        if (file != null && file.isFile()) {
            if (!Extensions.languageClient().isAvailable()) {
                // Starting anyway would drop every customization in the file
                // on the floor, silently, and leave the user wondering why
                // their key bindings stopped working.
                StringBuilder sb = new StringBuilder();
                sb.append(file.canonicalPath());
                sb.append(" cannot run: no language client is installed.\n");
                sb.append("Install the abcl extension, remove the file, or ");
                sb.append("start j with -q to skip it.");
                Startup.fatal(sb.toString());
            }
            try {
                long start = System.currentTimeMillis();
                Extensions.session().loadFile(file);
                long elapsed = System.currentTimeMillis() - start;
                StringBuilder sb = new StringBuilder("loaded ");
                sb.append(file.canonicalPath());
                sb.append(" (");
                sb.append(elapsed);
                sb.append(" ms)");
                Log.info(sb.toString());
            }
            catch (Throwable e) {
                Log.error(e);
                Log.error("error loading " + file.canonicalPath());
            }
        }
    }

    public void mode() {
        String modeName = InputDialog.showInputDialog(this, "New mode:", "Change Mode");
        if (modeName != null) {
            modeName = modeName.trim();
            if (modeName.length() > 0) {
                repaintNow();
                mode(modeName);
            }
        }
    }

    public void mode(String modeName) {
        int modeId = getModeList().getModeIdFromModeName(modeName);
        if (modeId < 0) {
            MessageDialog.showMessageDialog("Unknown mode \"" + modeName + '"', "Error");
        } else if (modeId != buffer.getMode().getId()) {
            if (buffer.isModified() && modeId == BINARY_MODE) {
                String prompt = "Buffer will be reloaded in binary mode; discard changes?";
                if (!confirm("Change Mode", prompt))
                    return;
            }
            Mode mode = getModeList().getMode(modeId);
            if (mode != null) {
                setWaitCursor();
                buffer.changeMode(mode);
                buffer.saveProperties();
                setDefaultCursor();
            }
        }
    }

    public void defaultMode() {
        Mode mode = buffer.getDefaultMode();
        if (mode != null && mode != buffer.getMode()) {
            if (buffer.isModified()) {
                StringBuilder sb = new StringBuilder("Buffer will be reloaded in ");
                sb.append(mode.toString());
                sb.append(" mode; discard changes?");
                if (!confirm("Change Mode", sb.toString()))
                    return;
            }
            setWaitCursor();
            buffer.changeMode(mode);
            setDefaultCursor();
        }
    }

    public void textMode() {
        if (buffer.getModeId() == BINARY_MODE) {
            if (buffer.isModified()) {
                String prompt = "Buffer will be reloaded in text mode; discard changes?";
                if (!confirm("Change Mode", prompt))
                    return;
            }
            setWaitCursor();
            buffer.changeMode(modeList.getMode(PLAIN_TEXT_MODE));
            setDefaultCursor();
        }
    }

    private static Aliases aliases;

    private static final Aliases getAliases() {
        if (aliases == null)
            aliases = new Aliases();
        return aliases;
    }

    public static final File getAliasesFile() {
        return aliases != null ? aliases.getFile() : null;
    }

    public static final void reloadAliases() {
        if (aliases != null)
            aliases.reload();
    }

    public final String getAlias(String alias) {
        return getAliases().get(alias);
    }

    public final void setAlias(String alias, String value) {
        getAliases().setAlias(alias, value);
    }

    public final void setAliasForBuffer(String alias, Buffer buf) {
        getAliases().setAliasForBuffer(alias, buf);
    }

    public final void removeAlias(String alias) {
        getAliases().remove(alias);
    }

    private static String sessionName;

    public static String getSessionName() {
        return sessionName;
    }

    public static void setSessionName(String name) {
        sessionName = name;
        // The session name is displayed in the frame's title bar.
        for (int i = 0; i < getFrameCount(); i++) {
            Frame frame = getFrame(i);
            if (frame != null)
                frame.titleChanged();
        }
    }

    /** A jump is leaving the caret's position: onto the {@link JumpList}. */
    public void recordJump() {
        if (dot != null)
            JumpList.record(buffer, dot);
    }

    /** {@code pushPosition} -- puts the caret's position on the jump list. */
    public void pushPosition() {
        recordJump();
        status("Position saved");
    }

    /** {@code popPosition} -- back along the jump list, as jumpBack. */
    public void popPosition() {
        JumpList.jumpBack();
    }

    public static void resetDisplay() {
        if (!displayReady())
            return;
        // Force formatters to be re-initialized.
        for (Buffer buf : Editor.getBufferList()) {
            if (buf.getFormatter() != null)
                buf.getFormatter().reset();
        }
        Display.initializeStaticValues();
        for (Editor ed : Editor.getEditorList()) {
            Display display = ed.getDisplay();
            display.initialize();
            display.repaint();
        }
        Editor.restoreFocus();
    }
}
