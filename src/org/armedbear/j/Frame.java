/*
 * Frame.java
 *
 * Copyright (C) 1998-2005 Peter Graves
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

package org.armedbear.j;

import static org.armedbear.j.Constants.*;

import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.Image;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.ComponentEvent;
import java.awt.event.ComponentListener;
import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;
import java.awt.event.KeyEvent;
import java.awt.event.WindowEvent;
import java.awt.event.WindowListener;
import java.awt.event.WindowStateListener;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.LayoutFocusTraversalPolicy;
import javax.swing.SwingUtilities;
import org.armedbear.j.util.Icons;
import org.armedbear.j.vcs.Repositories;
import org.armedbear.j.vcs.VcsRepository;
import org.armedbear.j.vcs.VersionControl;
import org.armedbear.j.vcs.status.ChangesTree;

public final class Frame extends JFrame
        implements ComponentListener, FocusListener, WindowListener, WindowStateListener {
    private EditorPane editorPane;
    private EditorList editors = new EditorList();
    private Editor currentEditor;
    private Editor priorEditor;
    private ToolBar toolbar;
    private boolean showToolbar;
    private AdjustPlacementRunnable adjustPlacementRunnable;
    private Rectangle rect;
    private int extendedState;
    private final StatusBar statusBar;
    private TitleBar titleBar;
    private WindowResizer windowResizer;

    public Frame(Editor editor) {
        Editor.addFrame(this);
        addComponentListener(this);
        addWindowListener(this);
        addFocusListener(this);
        addWindowStateListener(this);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setFocusTraversalPolicy(new WindowFocusTraversalPolicy());
        statusBar = new StatusBar(this);
        getContentPane().add(statusBar, "South");
        final SessionProperties sessionProperties = Editor.getSessionProperties();
        showToolbar = sessionProperties.getShowToolbar(this);
        editorPane = new EditorPane(editor);
        editors.add(editor);
        currentEditor = editor;
        priorEditor = null;
        sidebarTop = sessionProperties.getSidebarTop(this);
        sidebarTree = sessionProperties.getSidebarTree(this);
        if (sessionProperties.getShowSidebar(this)) {
            sidebar = new Sidebar(this);
            sidebarSplitPane = createSidebarSplitPane();
            getContentPane().add(sidebarSplitPane, "Center");
        } else
            getContentPane().add(editorPane, "Center");
        titleChanged();
        setIconImages();
        installWindowDecorations();
    }

    /**
     * Draws j's own title bar and resize border instead of the operating
     * system's, when {@link WindowDecorations} says to. Must run before the
     * frame is first shown, since {@code setUndecorated} requires a
     * non-displayable window.
     */
    private void installWindowDecorations() {
        if (!WindowDecorations.enabled())
            return;
        setUndecorated(true);
        titleBar = new TitleBar();
        setJMenuBar(titleBar);
        windowResizer = new WindowResizer(getRootPane());
    }

    /** Sets the title from the session, the current window's project and buffer: "J [session] - buffer [project/repository]". */
    public void titleChanged() {
        StringBuilder sb = new StringBuilder("J");
        String sessionName = Editor.getSessionName();
        if (sessionName != null)
            sb.append(" [").append(sessionName).append(']');
        Buffer buffer = currentEditor != null ? currentEditor.getBuffer() : null;
        if (buffer != null) {
            String project = projectName(buffer);
            if (project != null)
                sb.append(" [").append(project).append(']');
            sb.append(" \u00B7 ").append(buffer);
            //sb.append(" - ").append(buffer);
        }
        // Asked on every location bar update; the peer needn't hear an unchanged title.
        String title = sb.toString();
        if (!title.equals(getTitle()))
            setTitle(title);
    }

    // The name of buffer's project root, then "/" and its repository's when
    // that is a repository below the root, as under a .j-project directory;
    // null outside a project.
    private static String projectName(Buffer buffer) {
        File root = ProjectRoot.find(buffer);
        if (root == null)
            return null;
        VcsRepository repository = Repositories.forFile(buffer.getFile());
        if (repository != null) {
            Path project = Path.of(root.canonicalPath());
            if (!repository.root().equals(project) && repository.root().startsWith(project))
                return root.getName() + '/' + repository.name();
        }
        return root.getName();
    }

    private void setIconImages() {
        // Drawn from the vector logo at each size the window manager might ask
        // for, rather than scaled from one bitmap.
        final int[] sizes = new int[] { 16, 32, 64, 128, 256 };
        ArrayList<Image> images = new ArrayList<>(sizes.length);
        for (int i = 0; i < sizes.length; i++) {
            ImageIcon icon = Icons.getIconFromFile("j-logo", sizes[i]);
            if (icon != null)
                images.add(icon.getImage());
        }

        setIconImages(images);
    }

    public void storeExtendedState(int state) {
        extendedState = state;
    }

    public int retrieveExtendedState() {
        return extendedState;
    }

    public Rectangle getRect() {
        return rect;
    }

    @Override
    protected void processEvent(AWTEvent e) {
        if (!(e instanceof KeyEvent))
            super.processEvent(e);
    }

    public boolean hasSplit() {
        return editors.size() > 1;
    }

    public int getEditorCount() {
        return editors.size();
    }

    public final Iterable<Editor> getEditors() {
        return editors;
    }

    public final Editor getCurrentEditor() {
        return currentEditor;
    }

    // May return null.
    public final Editor getNextEditor() {
        return getNextEditor(currentEditor, 1);
    }

    public final Editor getNextEditor(int count) {
        return getNextEditor(currentEditor, count);
    }

    public final Editor getNextEditor(Editor ed, int count) {
        int size = editors.size();
        Debug.bugIf(size == 0, "editor list shouldn't be empty");
        if (size == 0)
            return null;

        Debug.bugIf(count == 0, "count must be >0 to get next editor, or <0 to get previous editor");
        if (count == 0)
            return currentEditor;

        if (ed == null || size == 1)
            return editors.get(0); // return null ?

        int index = editors.indexOf(ed);
        index += count;

        if (index < 0)
            index = size + (index % size);
        else
            index = index % size;

        return editors.get(index);
    }

    public final Editor getPriorEditor() {
        return getPriorEditor(currentEditor);
    }

    /**
     * The window used most recently other than editor: the one before the
     * current one, or the current one when editor is another. Null when
     * there is no other.
     */
    private final Editor getPriorEditor(Editor editor) {
        if (editor == null || editors.size() == 1)
            return null;
        if (priorEditor != null && priorEditor != editor && editors.contains(priorEditor))
            return priorEditor;
        if (currentEditor != null && currentEditor != editor && editors.contains(currentEditor))
            return currentEditor;
        for (Editor ed : editors) {
            if (ed != editor)
                return ed;
        }
        return null;
    }

    public final void setCurrentEditor(Editor editor) {
        Debug.assertTrue(editor != null);
        Debug.assertTrue(editors.contains(editor));
        if (currentEditor != editor) {
            // currentEditor may be closing and no longer in the editors list
            if (editors.contains(currentEditor))
                priorEditor = currentEditor;
            else
                priorEditor = getNextEditor(editor, -1);
            Debug.assertTrue(priorEditor == null || editors.contains(priorEditor));

            currentEditor = editor;
            titleChanged();
        }
    }

    // Get the paired or parent editor for the given editor
    public final Editor getPairedEditor(Editor editor) {
        if (editors.size() < 2)
            return null;

        // shortcut
        if (editors.size() == 2) {
            if (editors.get(0) == editor)
                return editors.get(1);
            else
                return editors.get(0);
        }

        // find paired or parent editor
        Buffer buf = editor.getBuffer();
        Buffer other = null;
        if (buf.isPaired()) {
            if (buf.isPrimary())
                other = buf.getSecondary();
            else
                other = buf.getPrimary();
        } else if (buf.getParentBuffer() != null) {
            other = buf.getParentBuffer();
        }

        if (other != null) {
            Editor ed = findEditor(other);
            if (ed != currentEditor)
                return ed;
        }

        return null;
    }

    // If more than one Editor is open, get the paired or parent Editor
    // or the most recent Editor.  May return null.
    public final Editor getOtherEditor(Editor editor) {
        Editor paired = getPairedEditor(editor);
        if (paired != null)
            return paired;

        return getPriorEditor(editor);
    }

    /** The window along the bottom that transient buffers are shown in, or null. */
    public final Editor getPanelEditor() {
        for (Editor ed : editors) {
            if (editorPane.isPanel(ed))
                return ed;
        }
        return null;
    }

    public final boolean isPanel(Editor editor) {
        return editorPane.isPanel(editor);
    }

    /**
     * The panel as an ordinary window from now on, given a buffer that
     * belongs in one by a command that switches the window it runs in.
     */
    final void releasePanel() {
        final Editor panel = getPanelEditor();
        if (panel == null)
            return;
        editorPane.releasePanel();
        panel.addLocationBar();
        validate();
    }

    /**
     * The window other than this one to show an ordinary buffer in: never
     * the panel. Null when there is only this one, or this one and the
     * panel.
     */
    public final Editor getOtherWindow(Editor editor) {
        final Editor other = getOtherEditor(editor);
        if (other != null && !isPanel(other))
            return other;
        for (Editor ed : editors) {
            if (ed != editor && !isPanel(ed))
                return ed;
        }
        return null;
    }

    /** The window most recently used other than the panel. */
    public final Editor getWindowBehindPanel() {
        final Editor panel = getPanelEditor();
        if (panel == null)
            return currentEditor;
        if (currentEditor != panel)
            return currentEditor;
        if (priorEditor != null && priorEditor != panel && editors.contains(priorEditor))
            return priorEditor;
        return getOtherWindow(panel);
    }

    public final List<Editor> getPrimaryEditors() {
        List<Editor> ret = new ArrayList<>(editors.size());
        for (Editor ed : editors)
            if (ed.getBuffer().isPrimary())
                ret.add(ed);
        return ret;
    }

    public final boolean contains(Editor ed) {
        return ed != null && editors.contains(ed);
    }

    // get the Editor showing Buffer
    public final Editor findEditor(final Buffer buf) {
        for (Editor ed : editors)
            if (ed.getBuffer() == buf)
                return ed;
        return null;
    }

    public void updateTitle() {
        for (Editor ed : editors)
            ed.updateLocation();
    }

    private Sidebar sidebar;
    // The sidebar's panels: its upper half's, Sidebar.BUFFERS, CHANGES or
    // NONE, and whether its lower half's tree shows; kept as the sidebar is
    // hidden or rebuilt, and in the session's properties.
    int sidebarTop = Sidebar.BUFFERS;
    boolean sidebarTree = true;
    // What the Changes tab keeps likewise.
    final ChangesTree.Kept changesKept = new ChangesTree.Kept();

    public final Sidebar getSidebar() {
        return sidebar;
    }

    private SplitPane sidebarSplitPane;

    public final SplitPane getSidebarSplitPane() {
        return sidebarSplitPane;
    }

    private SplitPane createSidebarSplitPane() {
        SplitPane splitPane = new SplitPane(SplitPane.HORIZONTAL_SPLIT, sidebar, getEditorPane());
        int dividerLocation = Editor.getSessionProperties().getSidebarWidth(this);
        splitPane.setDividerLocation(dividerLocation);
        splitPane.setBorder(null);
        // This layout is in the scale that is in force now.
        Editor.getSessionProperties().recordSidebarScale(this);
        return splitPane;
    }

    private void addSidebar() {
        if (sidebarSplitPane != null)
            getContentPane().remove(sidebarSplitPane);
        sidebar = new Sidebar(this);
        sidebarSplitPane = createSidebarSplitPane();
        getContentPane().add(sidebarSplitPane, "Center");
        validate();
        currentEditor.setFocusToDisplay();
        // Filled now, not when the idle thread next refreshes it, half a second or more on.
        sidebar.setUpdateFlag(SIDEBAR_ALL);
        sidebar.refreshSidebar();
    }

    public final EditorPane getEditorPane() {
        return editorPane;
    }

    /**
     * Shows or hides a panel of the sidebar, Sidebar.BUFFERS, CHANGES or
     * TREE: the sidebar shown with it if hidden; hidden, with the panel
     * kept for it to show again, if the last panel shown is hidden.
     * Buffers and Changes share the upper half: one shows the other hidden.
     */
    public void toggleSidebarPanel(int panel) {
        final Sidebar.Panels now = new Sidebar.Panels(sidebarTop, sidebarTree);
        if (sidebar == null) {
            final Sidebar.Panels shown = now.with(panel);
            sidebarTop = shown.top();
            sidebarTree = shown.tree();
            frameToggleSidebar();
            return;
        }
        final Sidebar.Panels next = now.toggle(panel);
        // The last hidden: the sidebar hidden, its panels kept.
        if (next.isEmpty()) {
            frameToggleSidebar();
            return;
        }
        sidebar.setPanels(next.top(), next.tree());
        // What it shows newly filled at once, not when the idle thread next
        // refreshes it: the buffer list, or the tree. Changes reads itself.
        int flags = 0;
        if (next.top() == Sidebar.BUFFERS && now.top() != Sidebar.BUFFERS)
            flags |= SIDEBAR_BUFFER_LIST_ALL;
        if (next.tree() && !now.tree())
            flags |= SIDEBAR_NAVIGATION_COMPONENT_ALL;
        if (flags != 0) {
            sidebar.setUpdateFlag(flags);
            sidebar.refreshSidebar();
        }
    }

    public void frameToggleSidebar() {
        // Shown with no panel to show: the first ones again.
        if (sidebar == null && new Sidebar.Panels(sidebarTop, sidebarTree).isEmpty()) {
            sidebarTop = Sidebar.BUFFERS;
            sidebarTree = true;
        }
        if (sidebar == null) {
            // Add sidebar.
            getContentPane().remove(getEditorPane());
            addSidebar();
        } else {
            // Save state before removing sidebar.
            Editor.getSessionProperties().saveSidebarState(this);
            // Remove sidebar.
            getContentPane().remove(sidebarSplitPane);
            sidebarSplitPane = null;
            sidebar.dispose();
            sidebar = null;
            getContentPane().add(getEditorPane(), "Center");
        }
        validate();
        for (Editor ed : editors)
            ed.updateScrollBars();
        currentEditor.setFocusToDisplay();
        repaintStatusBar();
    }

    public final StatusBar getStatusBar() {
        return statusBar;
    }

    public void repaintStatusBar() {
        if (statusBar != null)
            statusBar.repaint();
    }

    public void setStatusText(String text) {
        if (statusBar != null && text != null && !text.equals(statusBar.getMessageText())) {
            statusBar.setText(text);
            statusBar.repaintNow();
        }
    }

    public boolean getShowToolbar() {
        return showToolbar;
    }

    public void setToolbar() {
        if (showToolbar && ToolBar.isToolBarEnabled()) {
            // We want a toolbar.
            ToolBar tb = FrameView.toolBarFor(currentEditor.getBuffer(), this);
            if (tb != toolbar) {
                if (toolbar != null) {
                    getContentPane().remove(toolbar);
                    toolbar = null;
                }
                if (tb != null) {
                    getContentPane().add(toolbar = tb, "North");
                    toolbar.repaint();
                }
                getContentPane().validate();
            }
            updateToolbar();
        } else {
            // We don't want a toolbar.
            if (toolbar != null) {
                getContentPane().remove(toolbar);
                getContentPane().validate();
            }
        }
    }

    public void frameToggleToolbar() {
        showToolbar = !showToolbar;
        if (toolbar != null) {
            if (!showToolbar) {
                getContentPane().remove(toolbar);
                toolbar = null;
                getContentPane().validate();
            }
        } else {
            if (showToolbar && ToolBar.isToolBarEnabled()) {
                ToolBar tb = FrameView.toolBarFor(currentEditor.getBuffer(), this);
                if (tb != null) {
                    getContentPane().add(toolbar = tb, "North");
                    toolbar.repaint();
                    getContentPane().validate();
                }
            }
        }
        // Save new state.
        Editor.getSessionProperties().setShowToolbar(this, showToolbar);
    }

    // What is kept for it by key, as its toolbars, going with it: a
    // toolbar until its display is reset, the rest until forgotten.
    private final Map<Object, Object> kept = new HashMap<>();

    /** What it keeps for key, made by make the first time. */
    @SuppressWarnings("unchecked")
    public <T> T keep(Object key, Function<Frame, T> make) {
        // Not computeIfAbsent: make may keep something too, as a mode's
        // toolbar the frame's default one.
        Object t = kept.get(key);
        if (t == null) {
            t = make.apply(this);
            kept.put(key, t);
        }
        return (T) t;
    }

    /** What it keeps for key, or null. */
    Object kept(Object key) {
        return kept.get(key);
    }

    /** What it keeps for key forgotten. */
    void forget(Object key) {
        kept.remove(key);
    }

    // Whether its toolbar's buttons are to be updated.
    private boolean toolbarUpdating;

    /**
     * Its toolbar's buttons enabled and pressed as they say, once whatever
     * changed what they can do, as a command, is done.
     */
    public void updateToolbar() {
        if (toolbarUpdating)
            return;
        toolbarUpdating = true;
        SwingUtilities.invokeLater(() -> {
            toolbarUpdating = false;
            if (toolbar != null)
                toolbar.update();
        });
    }

    public ToolBar getDefaultToolBar() {
        return keep(DefaultToolBar.class, DefaultToolBar::new);
    }

    public void addToolbar(ToolBar tb) {
        Debug.assertTrue(toolbar == null);
        if (tb != null) {
            toolbar = tb;
            getContentPane().add(toolbar, "North");
            toolbar.update();
            toolbar.repaint();
        }
        // Make sure toolbar doesn't steal focus.
        Runnable r = () -> {
            JComponent c = getFocusedComponent();
            if (c != null)
                c.requestFocus();
        };
        SwingUtilities.invokeLater(r);
    }

    public void maybeAddToolbar() {
        if (toolbar != null)
            return;
        ToolBar tb = FrameView.toolBarFor(currentEditor.getBuffer(), this);
        if (tb != null)
            addToolbar(tb);
    }

    public void removeToolbar() {
        if (toolbar != null) {
            getContentPane().remove(toolbar);
            toolbar = null;
            getContentPane().validate();
        }
    }

    public void setMenu() {
        final Mode mode = currentEditor.getMode();
        final MenuBar oldMenuBar = currentMenuBar();
        if (oldMenuBar == null || Platform.isPlatformMacOSX() || oldMenuBar.getMenuName() != mode.getMenuName()) {
            final MenuBar menuBar = mode.createMenuBar(this);
            if (titleBar != null)
                titleBar.setMenus(menuBar);
            else
                setJMenuBar(menuBar);
            validate();
        }
    }

    /** The per-mode menu bar, whether embedded in the title bar or set directly. */
    private MenuBar currentMenuBar() {
        if (titleBar != null)
            return (MenuBar) titleBar.getMenus();
        return (MenuBar) getJMenuBar();
    }

    /** j's own title bar, or null when the operating system draws decorations. */
    public TitleBar getTitleBar() {
        return titleBar;
    }

    public void placeWindow() {
        final SessionProperties sessionProperties = Editor.getSessionProperties();
        if (editors.get(0) == Editor.getEditor(0)) {
            // Initial window placement.
            Rectangle desired = sessionProperties.getWindowPlacement(0);
            if (desired.width == 0 || desired.height == 0) {
                // Use reasonable defaults.
                Dimension dim = Toolkit.getDefaultToolkit().getScreenSize();
                desired.width = dim.width - 100;
                if (desired.width > 800)
                    desired.width = 800;
                desired.height = dim.height - 100;
                desired.x = (dim.width - desired.width) / 2;
                desired.y = (dim.height - desired.height) / 2;
            }
            int extendedState = sessionProperties.getExtendedState(0);
            adjustPlacementRunnable = new AdjustPlacementRunnable(this, extendedState);
            setBounds(desired);
        } else {
            // BUG! Should not be hardcoded to 1!
            Rectangle desired = sessionProperties.getWindowPlacement(1);
            if (desired.width == 0 || desired.height == 0) {
                // Default positioning is cascaded.
                final Frame current = Editor.getCurrentFrame();
                desired = current.getBounds();
                Insets insets = current.getInsets();
                // An undecorated frame reports no insets; cascade by the height
                // of j's own title bar so the new window does not land exactly
                // on the old one.
                final TitleBar titleBar = current.getTitleBar();
                final int top = titleBar != null ? titleBar.getPreferredSize().height : insets.top;
                desired.x += insets.left;
                desired.width -= insets.left;
                desired.y += top;
                desired.height -= top;
            }
            setBounds(desired);
            int extendedState = sessionProperties.getExtendedState(1);
            if (extendedState != 0)
                setExtendedState(extendedState);
        }
    }

    public void splitWindow() {
        splitWindow(currentEditor, false, true);
    }

    public void vsplitWindow() {
        splitWindow(currentEditor, true, true);
    }

    void splitWindow(Editor ed, boolean vertical, boolean focusNewEditor) {
        if (!contains(ed))
            return;
        // The panel stays one window; the split is of the one behind it.
        if (isPanel(ed))
            ed = getWindowBehindPanel();

        splitWindow(ed, ed.getBuffer(), ed.getBuffer(), 0.5f, vertical, focusNewEditor);
    }

    // Split the Editor into two and set the buffers for the current and new Editors.
    // UNDONE: Set divider location
    private void splitWindow(
            Editor ed,
            Buffer primary,
            Buffer secondary,
            float split,
            boolean vertical,
            boolean switchWindows) {
        Editor.getSessionProperties().saveSidebarState(this);
        //        final int height = ed.getHeight();
        ed.saveView();
        ed.activate(primary);
        Editor newEditor = new Editor(this);
        editors.addAfter(newEditor, ed);
        newEditor.activate(secondary);
        newEditor.updateLocation();

        editorPane.split(ed, newEditor, vertical);

        //            int dividerLocation =
        //                (int)(height * (1 - split) - sp.getDividerSize());
        //            sp.setDividerLocation(dividerLocation);

        validate();
        Editor.setCurrentEditor(switchWindows ? newEditor : ed);
        ed.setUpdateFlag(REFRAME | REPAINT);
        newEditor.updateDisplay();
        restoreFocus();
        updateControls();
    }

    /** Splits a window under ed for buffer, with the focus in it. */
    public Editor openBelow(Editor ed, Buffer buffer) {
        if (isPanel(ed))
            ed = getWindowBehindPanel();
        splitWindow(ed, ed.getBuffer(), buffer, 0.5f, false, true);
        return currentEditor;
    }

    /** The windows the same size again, row by row and column by column. */
    public void balanceWindows() {
        editorPane.balance();
    }

    /**
     * The window next to this one in a direction -- h, j, k or l, as vim's
     * CTRL-W takes them -- or null. Of several, the one level with the
     * caret.
     */
    public Editor getAdjacentEditor(Editor ed, char direction) {
        final List<Rectangle> others = new ArrayList<>();
        final List<Editor> candidates = new ArrayList<>();
        for (Editor other : editors) {
            if (other != ed) {
                candidates.add(other);
                others.add(other.getBounds());
            }
        }
        final Point caret = SwingUtilities.convertPoint(ed.getDisplay(), ed.getDisplay().getCaretPoint(), editorPane);
        final int index = adjacent(ed.getBounds(), caret, others, direction);
        return index < 0 ? null : candidates.get(index);
    }

    /**
     * Which of the other windows is next to this one in a direction: of
     * those beyond that side and alongside it, the nearest, and of those
     * the one the caret's row or column runs into, or the closest to it.
     *
     * @return an index into {@code others}, or -1
     */
    static int adjacent(Rectangle r, Point caret, List<Rectangle> others, char direction) {
        final boolean across = direction == 'h' || direction == 'l';
        int best = -1;
        int bestGap = 0;
        int bestMiss = 0;
        for (int i = 0; i < others.size(); i++) {
            final Rectangle o = others.get(i);
            final int gap;
            switch (direction) {
                case 'h':
                    gap = r.x - (o.x + o.width);
                    break;
                case 'l':
                    gap = o.x - (r.x + r.width);
                    break;
                case 'k':
                    gap = r.y - (o.y + o.height);
                    break;
                case 'j':
                    gap = o.y - (r.y + r.height);
                    break;
                default:
                    return -1;
            }
            final boolean alongside =
                    across ? o.y < r.y + r.height && r.y < o.y + o.height : o.x < r.x + r.width && r.x < o.x + o.width;
            if (gap < 0 || !alongside)
                continue;
            final int miss = across ? miss(caret.y, o.y, o.height) : miss(caret.x, o.x, o.width);
            if (best < 0 || gap < bestGap || (gap == bestGap && miss < bestMiss)) {
                best = i;
                bestGap = gap;
                bestMiss = miss;
            }
        }
        return best;
    }

    /** How far v is outside the span from start, of length. */
    private static int miss(int v, int start, int length) {
        if (v < start)
            return start - v;
        return v >= start + length ? v - (start + length) + 1 : 0;
    }

    public final boolean isEditorSibling(Editor ed, Editor other) {
        if (ed == other)
            return false;

        List<Editor> siblings = editorPane.getSiblings(ed);
        return siblings.contains(other);
    }

    // returns true if 'ed' is top-left of 'other'.
    public final boolean isEditorTopLeftOf(Editor ed, Editor other) {
        if (ed == other)
            return false;

        // If the 'ed' editor is found before 'other' editor, 'ed' is either to the top or to the left.
        List<Editor> siblings = editorPane.getSiblings(ed);
        for (Editor sibling : siblings) {
            if (sibling == ed)
                return true;
            if (sibling == other)
                return false;
        }

        // we should always find ed in it's own sibling list
        Debug.bug("editor wasn't found in it's own sibling list");
        return false;
    }

    // A pair's second half has a window of its own, split from under the
    // window showing its first, as mail's message under its mailbox: Gnus
    // and mu4e lay them out so. Its first half's window, to it.
    private final Map<Editor, Editor> boundWindows = new HashMap<>();

    /** The window bound under editor for its pair's second half, or null. */
    public final Editor getBoundWindow(Editor editor) {
        final Editor bound = boundWindows.get(editor);
        return bound != null && editors.contains(bound) ? bound : null;
    }

    /**
     * Forgets a binding that editor no longer shows a pair in: a bound window
     * showing anything but its window's message, or a window above one
     * showing anything but that message's mailbox, is a window like any other.
     */
    final void checkBinding(Editor editor) {
        final Editor above = getPrimaryWindow(editor);
        if (above != null && !shows(above, editor))
            boundWindows.remove(above);
        final Editor bound = getBoundWindow(editor);
        if (bound != null && !shows(editor, bound))
            boundWindows.remove(editor);
    }

    // Whether above shows the first half of a pair whose second half bound shows.
    private static boolean shows(Editor above, Editor bound) {
        final Buffer secondary = bound.getBuffer();
        return secondary.isSecondary() && secondary.getPrimary() == above.getBuffer();
    }

    /** The window a bound window is under, or null. */
    public final Editor getPrimaryWindow(Editor bound) {
        for (Map.Entry<Editor, Editor> e : boundWindows.entrySet()) {
            if (e.getValue() == bound && editors.contains(e.getKey()))
                return e.getKey();
        }
        return null;
    }

    /**
     * Shows a pair's second half in the window bound under primaryEditor,
     * split off from it if there is none yet; other windows are left alone.
     *
     * @return the bound window
     */
    public final Editor showSecondary(Editor primaryEditor, Buffer secondary, boolean focus) {
        Editor bound = getBoundWindow(primaryEditor);
        if (bound == null) {
            Editor.getSessionProperties().saveSidebarState(this);
            primaryEditor.saveView();
            bound = new Editor(this);
            editors.addAfter(bound, primaryEditor);
            bound.activate(secondary);
            bound.updateLocation();
            // A side pane, as a search preview is, goes beside; else under.
            // Opening it takes its space from the primary window alone:
            // the other windows keep their sizes.
            editorPane.split(primaryEditor, bound, secondary.secondaryVertical(), secondary.secondaryVertical());
            validate();
            boundWindows.put(primaryEditor, bound);
        } else if (bound.getBuffer() != secondary) {
            bound.activate(secondary);
            bound.updateLocation();
        }
        // A side pane has nothing of its own to name over it.
        if (secondary.hidesLocationBar())
            bound.removeLocationBar();
        Editor.setCurrentEditor(focus ? bound : primaryEditor);
        setMenu();
        setToolbar();
        primaryEditor.setUpdateFlag(REFRAME | REPAINT);
        primaryEditor.updateDisplay();
        bound.setUpdateFlag(REFRAME | REPAINT);
        bound.updateDisplay();
        restoreFocus();
        updateControls();
        return bound;
    }

    /**
     * Switches a window to a buffer that is half of a pair, or away from one:
     * the first half here with the second in the window bound under it, and
     * a window leaving the first half takes the second's window with it.
     */
    public void switchToBuffer(Editor fromEditor, final Buffer buf) {
        // A frame view, to it or away from it.
        final FrameView to = buf.getFrameView();
        final FrameView from = fromEditor.getBuffer() != null ? fromEditor.getBuffer().getFrameView() : null;
        if (to != null) {
            showView(to, buf);
            buf.setLastActivated(System.currentTimeMillis());
            return;
        }
        if (from != null) {
            leaveView(from);
            // Its window, with nothing from before left to put back, simply shows buf.
            if (currentEditor.getBuffer() != null && currentEditor.getBuffer().getFrameView() != null) {
                currentEditor.activate(buf);
                buf.setLastActivated(System.currentTimeMillis());
            } else
                currentEditor.switchToBuffer(buf);
            return;
        }
        // The window whose bound window fromEditor is, if it is one.
        final Editor above = getPrimaryWindow(fromEditor);
        if (buf.isSecondary()) {
            final Buffer primary = buf.getPrimary();
            Editor ed = above != null && above.getBuffer() == primary ? above : null;
            if (ed == null && fromEditor.getBuffer() == primary)
                ed = fromEditor;
            if (ed == null) {
                ed = above != null ? above : fromEditor;
                ed.activate(primary);
            }
            showSecondary(ed, buf, true);
        } else if (buf.getSecondary() != null) {
            final Editor ed = above != null && above.getBuffer() == buf ? above : fromEditor;
            if (ed.getBuffer() != buf)
                ed.activate(buf);
            showSecondary(ed, buf.getSecondary(), false);
        } else {
            // Away from a pair: a bound window is a window like any other
            // now; one bound under this goes.
            if (above != null)
                boundWindows.remove(above);
            final Editor bound = getBoundWindow(fromEditor);
            fromEditor.activate(buf);
            if (bound != null)
                closeEditor(bound);
            Editor.setCurrentEditor(fromEditor);
        }
        buf.setLastActivated(System.currentTimeMillis());
    }

    /** The frame view the windows are laid out as, or null. */
    public final FrameView shownView() {
        for (Editor ed : editors) {
            final FrameView v = ed.getBuffer() != null ? ed.getBuffer().getFrameView() : null;
            if (v != null && laidOut(v))
                return v;
        }
        return null;
    }

    // Whether view's buffers each have a window: not one of them alone in a
    // window among others, as the quick log is as it grows into the log.
    private boolean laidOut(FrameView view) {
        if (!(view instanceof Buffer b))
            return true;
        if (findEditor(b) == null)
            return false;
        for (Buffer child : b.getChildren())
            if (findEditor(child) == null)
                return false;
        return true;
    }

    /**
     * Shows view across the frame, focus's window focused: the windows
     * before kept to put back, or, from another view, the windows that one
     * kept. Shown already, focus's window is focused, or the view laid out
     * again if focus has none.
     */
    public final void showView(FrameView view, Buffer focus) {
        final FrameView shown = shownView();
        if (shown == view) {
            final Editor ed = findEditor(focus);
            if (ed != null) {
                Editor.setCurrentEditor(ed);
                ed.setFocusToDisplay();
                return;
            }
        } else if (shown != null) {
            view.setBefore(shown.before());
            shown.setBefore(null);
        } else if (view.before() == null)
            view.setBefore(captureLayout());
        saveViews();
        restoreLayout(view.layout(this, focus));
    }

    // Each window's place kept, for when its buffer is shown again: a view
    // left is laid out again from its buffers' last views.
    private void saveViews() {
        for (Editor ed : editors)
            ed.saveView();
    }

    /** Lays view out again, as when its shape changes, focus's window focused. */
    public final void layOutView(FrameView view, Buffer focus) {
        restoreLayout(view.layout(this, focus));
    }

    /**
     * Puts back the windows from before view, which stays to come back to;
     * with none, or none of their buffers open still, the current window is
     * the one left.
     */
    public final void leaveView(FrameView view) {
        leaveView(view, List.of());
    }

    /**
     * As leaveView, closing: the windows from before put back without
     * those of the buffers closing, which they may have, as of a log in a
     * window before it took the frame.
     */
    public final void leaveView(FrameView view, Collection<Buffer> closing) {
        saveViews();
        WindowLayout.Node before = current(view, view.before());
        if (before != null && !closing.isEmpty())
            before = WindowLayout.keeping(before, b -> !closing.contains(b));
        view.setBefore(null);
        // laidOut, not shownView: a view closing is no longer one.
        if ((before == null || !restoreLayout(before)) && laidOut(view))
            unsplitAll(currentEditor);
    }

    // before, a window of view's own buffers, as of the status's before its
    // diff opened, where the buffer is now rather than where it was then.
    // A buffer in two windows has one place now, so those keep theirs.
    private static WindowLayout.Node current(FrameView view, WindowLayout.Node before) {
        if (before == null || !(view instanceof Buffer b))
            return before;
        final List<Buffer> own = new ArrayList<>(b.getChildren());
        own.add(b);
        final Map<Buffer, Integer> count = new HashMap<>();
        for (WindowLayout.Window w : WindowLayout.windows(before))
            count.merge(w.buffer(), 1, Integer::sum);
        return WindowLayout.map(
            before,
            w -> own.contains(w.buffer()) && count.get(w.buffer()) == 1
                    ? WindowLayout.Window.of(w.buffer(), w.focused())
                    : w);
    }

    // UNDONE: enlarge window by N lines.
    public void enlargeWindow(Editor editor, int n) {
        /*
        if (editorPane instanceof SplitPane) {
            final SplitPane sp = (SplitPane) editorPane;
            final int charHeight = Display.getCharHeight();
            int dividerLocation = sp.getDividerLocation();
            if (editor == editors.get(0))
                dividerLocation += charHeight;
            else
                dividerLocation -= charHeight;
            sp.setDividerLocation(dividerLocation);
        }
        */
    }

    // UNDONE: Set window height to N lines.
    public void setWindowHeight(Editor editor, int n) {
        /*
        if (editorPane instanceof SplitPane)
        {
          SplitPane sp = (SplitPane) editorPane;
          Editor otherEditor = (editor == editors.get(0)) ? editors.get(1) : editors.get(0);
          int charHeight = Display.getCharHeight();
          HorizontalScrollBar scrollBar = editor.getHorizontalScrollBar();
          int scrollBarHeight = (scrollBar != null) ? scrollBar.getHeight() : 0;
          int minHeightForOtherWindow =
            otherEditor.getLocationBarHeight() + charHeight * 4 + scrollBarHeight;
          int availableHeight =
            sp.getHeight() - minHeightForOtherWindow - sp.getDividerSize();
          int requestedHeight =
            editor.getLocationBarHeight() + charHeight * n + scrollBarHeight;
          int height = Math.min(requestedHeight, availableHeight);
          if (editor == editors.get(0))
            sp.setDividerLocation(height);
          else if (editor == editors.get(1))
            sp.setDividerLocation(sp.getHeight() - sp.getDividerSize() - height);
        }
        */
    }

    public final Editor activateInOtherWindow(Editor editor, Buffer buffer) {
        // Switch to other window.
        return openInOtherWindow(editor, buffer, 0.5F, true);
    }

    public final Editor activateInOtherWindow(Editor editor, Buffer buffer, float split) {
        // Switch to other window.
        return openInOtherWindow(editor, buffer, split, true);
    }

    public final Editor displayInOtherWindow(Editor editor, Buffer buffer) {
        // Don't switch to other window.
        return openInOtherWindow(editor, buffer, 0.5F, false);
    }

    /**
     * Shows a transient buffer in the panel along the bottom, opening the
     * panel if it is not open. The other windows are left as they are.
     */
    public final Editor openInPanel(Editor editor, Buffer buffer, boolean switchWindows) {
        editor.saveView();
        Editor panel = getPanelEditor();
        if (panel == null) {
            panel = new Editor(this);
            editors.add(panel);
            panel.activate(buffer);
            if (!Editor.preferences().getBooleanProperty(Property.TRANSIENT_PANEL_LOCATION_BAR))
                panel.removeLocationBar();
            panel.updateLocation();
            editorPane.openPanel(panel, buffer.panelShare());
            validate();
        } else {
            if (panel.getBuffer() != buffer)
                panel.activate(buffer);
            panel.updateLocation();
            editorPane.setPanelWeight(buffer.panelShare());
        }
        if (switchWindows) {
            Editor.setCurrentEditor(panel);
            setMenu();
            setToolbar();
        }
        editor.setUpdateFlag(REFRAME | REPAINT);
        editor.updateDisplay();
        panel.setUpdateFlag(REFRAME | REPAINT);
        panel.updateDisplay();
        currentEditor.setFocusToDisplay();
        restoreFocus();
        updateControls();
        return panel;
    }

    /**
     * Closes the panel, with focus back in the window it came from, and
     * with {@code kill} the buffer it showed.
     */
    public final void closePanel(boolean kill) {
        final Editor panel = getPanelEditor();
        if (panel == null)
            return;
        final Buffer buffer = panel.getBuffer();
        final Editor keep = getWindowBehindPanel();
        panel.deactivate();
        unsplitInternal(keep, panel);
        if (kill && Editor.getBufferList().contains(buffer))
            BufferCommands.maybeKillBuffer(keep, buffer);
        Sidebar.refreshSidebarInAllFrames();
    }

    /**
     * Closes a list that was jumped from, as Ctrl Enter in one does: the
     * panel or other window showing it, and the list.
     */
    public final void closeList(Buffer list) {
        final Editor panel = getPanelEditor();
        if (panel != null && panel.getBuffer() == list) {
            closePanel(true);
            return;
        }
        for (Editor ed : new ArrayList<>(editors)) {
            if (ed.getBuffer() == list && editors.size() > 1)
                closeEditor(ed);
        }
        if (Editor.getBufferList().contains(list))
            list.kill();
    }

    // UNDONE: Set divider location
    private Editor openInOtherWindow(Editor editor, Buffer buffer, float split, boolean switchWindows) {
        // Half of a pair, as mail's message, has a window of its own.
        if (buffer.isTransient() && !buffer.isPaired())
            return openInPanel(editor, buffer, switchWindows);
        editor.saveView();
        // From the panel, the other window is the one behind it.
        Editor otherEditor = isPanel(editor) ? getWindowBehindPanel() : getOtherWindow(editor);
        if (otherEditor == null) {
            otherEditor = new Editor(this);
            editors.addAfter(otherEditor, editor);
            otherEditor.activate(buffer);
            otherEditor.updateLocation();

            editorPane.splitHoriz(editor, otherEditor);

            //            int dividerLocation =
            //                (int)(editor.getHeight() * (1 - split) - sp.getDividerSize());
            //            sp.setDividerLocation(dividerLocation);
            validate();
        } else {
            // Second window is already open.
            otherEditor.activate(buffer);
            otherEditor.updateLocation();
        }
        if (switchWindows) {
            Editor.setCurrentEditor(otherEditor);
            setMenu();
            setToolbar();
        }
        editor.setUpdateFlag(REFRAME | REPAINT);
        editor.updateDisplay();
        otherEditor.setUpdateFlag(REFRAME | REPAINT);
        otherEditor.updateDisplay();
        currentEditor.setFocusToDisplay();
        restoreFocus();
        updateControls();
        return otherEditor;
    }

    public void closeEditor(Editor editor) {
        closeEditor(editor, false);
    }

    /**
     * Closes a window. The caret goes to the one used before it, or with
     * {@code toSuccessor} to the one that takes its space, as in vim.
     */
    public void closeEditor(Editor editor, boolean toSuccessor) {
        if (!hasSplit())
            return;
        if (!contains(editor))
            return;
        // Closing the panel is done with what it shows.
        if (isPanel(editor)) {
            closePanel(true);
            return;
        }
        // A bound window gives its place, and the caret, back to the one above.
        final Editor above = getPrimaryWindow(editor);
        Editor keep = above != null ? above : toSuccessor ? editorPane.successor(editor) : getOtherEditor(editor);
        Editor kill = editor;
        // A side pane's space goes back to its primary alone; the other
        // windows keep their sizes, as they did when it opened.
        unsplitInternal(
            keep,
            kill,
            above != null && editor.getBuffer() != null && editor.getBuffer().secondaryVertical() ? keep : null);
    }

    public void unsplitWindow() {
        if (!hasSplit())
            return;
        Editor keep = currentEditor;
        Editor kill = getOtherEditor(currentEditor);
        // The panel closes as it does for Escape, with what it shows.
        if (isPanel(kill)) {
            closePanel(true);
            return;
        }
        unsplitInternal(keep, kill);
    }

    public void unsplitWindowKeepOther() {
        closeEditor(currentEditor);
    }

    public void unsplitAll(final Editor keep) {
        if (!hasSplit())
            return;
        if (!contains(keep))
            return;
        // The panel closes as it does for Escape, with what it shows; kept,
        // it is the one window left.
        if (getPanelEditor() != null && !isPanel(keep)) {
            closePanel(true);
            if (!hasSplit())
                return;
        }
        Editor.getSessionProperties().saveSidebarState(this);
        // Current first, so focus leaving the others goes to keep.
        Editor.setCurrentEditor(keep);
        editorPane.root(keep);
        validate();
        List<Editor> kill = new ArrayList<>(editors);
        kill.remove(keep);
        unsplitInternal(keep, kill);
    }

    /** The windows as they are now: the splits, each one's share, and each window's buffer and place. */
    public final WindowLayout.Node captureLayout() {
        return editorPane.capture(currentEditor);
    }

    /**
     * Puts the windows back as layout has them, but for buffers closed
     * since: the current window shows the first, and the others are new.
     *
     * @return false, with the windows left as they are, if every one of
     *     layout's buffers is closed
     */
    public final boolean restoreLayout(WindowLayout.Node layout) {
        final WindowLayout.Node kept = WindowLayout.keeping(layout, b -> Editor.getBufferList().contains(b));
        if (kept == null)
            return false;
        final Editor keep = currentEditor;
        unsplitAll(keep);
        final List<WindowLayout.Window> windows = WindowLayout.windows(kept);
        final List<Editor> eds = new ArrayList<>();
        eds.add(keep);
        Editor after = keep;
        for (int i = 1; i < windows.size(); i++) {
            final Editor ed = new Editor(this);
            editors.addAfter(ed, after);
            eds.add(ed);
            after = ed;
        }
        editorPane.restore(kept, eds);
        validate();
        Editor focus = keep;
        for (int i = 0; i < windows.size(); i++) {
            final Editor ed = eds.get(i);
            final WindowLayout.Window w = windows.get(i);
            ed.activate(w.buffer());
            ed.updateLocation();
            w.applyTo(ed);
            if (w.focused())
                focus = ed;
        }
        Editor.setCurrentEditor(focus);
        setMenu();
        setToolbar();
        for (Editor ed : eds) {
            ed.setUpdateFlag(REFRAME | REPAINT);
            ed.updateDisplay();
        }
        restoreFocus();
        updateControls();
        return true;
    }

    /**
     * Where focus goes when the window holding it is closed. Swing passes it
     * on from the window to the next component in the frame, which may be
     * another window's location bar, where it would select the text and open
     * the file list for an instant. After a window, or its display, comes the
     * current window's display instead, which the window kept is made before
     * the other goes. Tab is a key in a display, so nothing else traverses
     * from one.
     */
    private final class WindowFocusTraversalPolicy extends LayoutFocusTraversalPolicy {
        @Override
        public Component getComponentAfter(Container root, Component c) {
            if ((c instanceof Display || c instanceof Editor) && currentEditor != null) {
                final Display display = currentEditor.getDisplay();
                if (display != c && display.isShowing())
                    return display;
            }
            return super.getComponentAfter(root, c);
        }
    }

    private void unsplitInternal(final Editor keep, final Editor kill) {
        unsplitInternal(keep, kill, null);
    }

    private void unsplitInternal(final Editor keep, final Editor kill, final Editor giveTo) {
        Editor.getSessionProperties().saveSidebarState(this);
        // Current first, so focus leaving kill goes to keep.
        Editor.setCurrentEditor(keep);
        editorPane.unsplit(kill, giveTo);
        validate();
        unsplitInternal(keep, Collections.singletonList(kill));
    }

    private void unsplitInternal(final Editor keep, final Collection<Editor> kill) {
        // Each window's place kept, for its buffer shown again.
        for (Editor ed : kill)
            ed.saveView();
        Editor.removeEditors(kill);
        editors.removeAll(kill);
        Debug.bugIfNot(editors.contains(keep));
        // A bound window whose window above went shows a buffer of its own
        // now, as a message no longer under its mailbox.
        for (Map.Entry<Editor, Editor> e : new ArrayList<>(boundWindows.entrySet())) {
            if (kill.contains(e.getValue())) {
                boundWindows.remove(e.getKey());
            } else if (kill.contains(e.getKey())) {
                boundWindows.remove(e.getKey());
                if (e.getValue().getBuffer().isSecondary())
                    e.getValue().getBuffer().promote();
            }
        }
        if (keep.getLocationBar() == null)
            keep.addLocationBar();
        Editor.setCurrentEditor(keep);
        // The menu and toolbar are the mode's, as a help panel's are Web's.
        setMenu();
        setToolbar();
        keep.setUpdateFlag(REFRAME);
        keep.reframe();
        restoreFocus();
        statusBar.repaint();
        updateControls();
    }

    // Unsplit if any two Editor siblings are showing the exactly same thing.
    public void coalesceEditors(Editor editor) {
        if (editors.size() < 2)
            return;

        Position p = editor.getDot();
        Position m = editor.getMark();

        List<Editor> siblings = getEditorPane().getSiblings(editor);
        for (Editor sibling : siblings) {
            if (sibling == editor)
                continue;
            if (p != null && p.equals(sibling.getDot())) {
                if (m == null && sibling.getMark() == null)
                    unsplitInternal(editor, sibling);
                else if (m != null && m.equals(sibling.getMark()))
                    unsplitInternal(editor, sibling);
            }
        }

    }

    public void updateControls() {
        boolean enable = editors.size() > 1;
        for (Editor ed : editors) {
            LocationBar locationBar = ed.getLocationBar();
            if (locationBar != null) {
                JButton closeButton = locationBar.getCloseButton();
                if (closeButton != null)
                    closeButton.setEnabled(enable);
            }
        }
    }

    private boolean active;

    @Override
    public final boolean isActive() {
        return active;
    }

    public void reactivate() {
        if (currentEditor.getBuffer() == null)
            return;
        boolean changed = false;
        for (Buffer buf : Editor.getBufferList()) {
            if (currentEditor.reactivate(buf))
                changed = true;
        }
        if (changed) {
            for (int i = 0; i < Editor.getFrameCount(); i++) {
                Frame frame = Editor.getFrame(i);
                frame.setMenu();
            }
            Sidebar.repaintBufferListInAllFrames();
        }
    }

    @Override
    public void windowActivated(WindowEvent e) {
        active = true;
        // Files may have changed while j was in the background.
        VersionControl.invalidate();
        Editor.setCurrentEditor(currentEditor);
        setFocus(currentEditor.getDisplay());
        repaint();
        // 1.4.0-rc hangs if we call reactivate() directly here.
        Runnable r = () -> {
            reactivate();
        };
        SwingUtilities.invokeLater(r);
    }

    @Override
    public void windowDeactivated(WindowEvent e) {
        active = false;
        // Not when one of j's own modal dialogs takes focus: the answer it
        // is waiting for might be "no".
        if (!(e.getOppositeWindow() instanceof Dialog d && d.isModal()))
            AutoSave.onWindowChange();
        // Show/hide caret.
        for (Editor editor : editors)
            editor.repaint();
    }

    @Override
    public void windowOpened(WindowEvent e) {
        if (adjustPlacementRunnable != null) {
            adjustPlacementRunnable.run();
            adjustPlacementRunnable = null;
        }
    }

    @Override
    public void windowClosing(WindowEvent e) {
        WindowCommands.killFrame(editors.get(0));
    }

    @Override
    public void windowClosed(WindowEvent e) {}

    @Override
    public void windowIconified(WindowEvent e) {}

    @Override
    public void windowDeiconified(WindowEvent e) {}

    @Override
    public void windowStateChanged(WindowEvent e) {
        int newState = e.getNewState();
        if (newState == 0) {
            // Not maximized.
            if (rect != null)
                setBounds(rect);
        }
        storeExtendedState(newState);
    }

    private JComponent focusedComponent;

    public void setFocus(JComponent c) {
        boolean change = focusedComponent != c;
        if (c != null)
            c.requestFocus();
        if (change) {
            JComponent lastFocusedComponent = focusedComponent;
            focusedComponent = c;
            // Update display of current line (show/hide caret) in all
            // windows, as required.
            for (Editor editor : editors) {
                if (editor != null && editor.getDot() != null) {
                    Display display = editor.getDisplay();
                    if (display == focusedComponent || display == lastFocusedComponent) {
                        editor.updateDotLine();
                        display.repaintChangedLines();
                    }
                }
            }
        }
    }

    public JComponent getFocusedComponent() {
        return focusedComponent;
    }

    private static final Cursor waitCursor = Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR);

    public final void setWaitCursor() {
        setCursor(waitCursor);
        for (Editor ed : editors)
            ed.setWaitCursor();
    }

    public final void setDefaultCursor() {
        setCursor(Cursor.getDefaultCursor());
        for (Editor ed : editors)
            ed.setDefaultCursor();
    }

    public void resetDisplay() {
        if (toolbar != null) {
            getContentPane().remove(toolbar);
            toolbar = null;
        }
        // Made again, as for a new look and feel.
        kept.values().removeIf(v -> v instanceof ToolBar);
        for (Editor editor : editors) {
            if (editor != null) {
                editor.removeLocationBar();
                editor.removeVerticalScrollBar();
                editor.removeHorizontalScrollBar();
            }
        }
        DefaultLookAndFeel.setLookAndFeel();
        final Mode mode = currentEditor.getMode();
        final MenuBar menuBar = mode.createMenuBar(this);
        if (titleBar != null) {
            titleBar.setMenus(menuBar);
            // Re-read the TitlePane.* colors the new look and feel installed.
            titleBar.updateUI();
        } else {
            setJMenuBar(menuBar);
        }
        final SessionProperties sessionProperties = Editor.getSessionProperties();
        if (sessionProperties.getShowToolbar(this) && ToolBar.isToolBarEnabled()) {
            ToolBar tb = FrameView.toolBarFor(currentEditor.getBuffer(), this);
            if (tb != null)
                addToolbar(tb);
        }
        if (sidebarSplitPane != null) {
            // Save state before removing sidebar.
            sessionProperties.saveSidebarState(this);
            // Remove sidebar.
            getContentPane().remove(sidebarSplitPane);
            sidebarSplitPane = null;
            sidebar.dispose();
            sidebar = null;

            sidebar = new Sidebar(this);
            sidebarSplitPane = createSidebarSplitPane();
            getContentPane().add(sidebarSplitPane, "Center");
            sidebar.setUpdateFlag(SIDEBAR_ALL);
        }
        for (Editor editor : editors) {
            if (editor != null) {
                editor.addLocationBar();
                editor.updateLocation();
                editor.addVerticalScrollBar();
                editor.maybeAddHorizontalScrollBar();
                editor.getDisplay().initialize();
            }
        }
        updateControls();
        validate();
    }

    public static final void restoreFocus() {
        Editor.restoreFocus();
    }

    @Override
    public void componentResized(ComponentEvent e) {
        if (extendedState != 6) {
            // Not maximized.
            rect = getBounds();
        }
    }

    @Override
    public void componentMoved(ComponentEvent e) {
        if (extendedState != 6) {
            // Not maximized.
            rect = getBounds();
        }
    }

    @Override
    public void componentShown(ComponentEvent e) {}

    @Override
    public void componentHidden(ComponentEvent e) {}

    @Override
    public void focusGained(FocusEvent e) {
        currentEditor.setFocusToDisplay();
    }

    @Override
    public void focusLost(FocusEvent e) {}
}
