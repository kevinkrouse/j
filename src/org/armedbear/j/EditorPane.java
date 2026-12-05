/*
 * EditorPane.java
 *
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
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j;

import java.awt.Component;
import java.awt.Insets;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import org.jdesktop.swingx.JXMultiSplitPane;
import org.jdesktop.swingx.MultiSplitLayout;
import org.jdesktop.swingx.MultiSplitLayout.Divider;
import org.jdesktop.swingx.MultiSplitLayout.Leaf;
import org.jdesktop.swingx.MultiSplitLayout.Node;
import org.jdesktop.swingx.MultiSplitLayout.Split;

public class EditorPane extends JXMultiSplitPane {
    /** The transient panel's share of the height, as its buffer asks. */
    private double panelWeight = 0.35;

    /**
     * The transient panel's leaf, or null. When there is one the model is a
     * column of the windows' tree over it.
     */
    private Leaf panel;

    public EditorPane(Editor editor) {
        super();
        setContinuousLayout(true);
        setBorder(null);
        // The windows share the space by their weights alone, not by what
        // they show: a directory's hint would otherwise push a divider over,
        // and in a small frame windows that cannot all have their minimum
        // size would be laid over each other. As in vim, they shrink instead.
        getMultiSplitLayout().setLayoutMode(MultiSplitLayout.NO_MIN_SIZE_LAYOUT);

        assert editor.getLayoutLeaf() == null;
        LayoutLeaf leaf = new LayoutLeaf();
        editor.setLayoutLeaf(leaf);
        root(editor);
    }

    // Removes all editors and splits by creating a new model from the editor.
    public void root(Editor editor) {
        assert editor.getLayoutLeaf() != null;
        // Out of the split it was in, or the next split would add to that
        // one, which is no longer on screen.
        editor.getLayoutLeaf().setParent(null);
        panel = null;
        removeAll();
        add(editor, editor.getLayoutLeaf().getName());
        setModel(editor.getLayoutLeaf());
    }

    public void splitHoriz(Editor splitAtEditor, Editor newEditor) {
        split(splitAtEditor, newEditor, false);
    }

    public void splitVert(Editor splitAtEditor, Editor newEditor) {
        split(splitAtEditor, newEditor, true);
    }

    public void split(Editor splitAtEditor, Editor newEditor, boolean vertical) {
        split(splitAtEditor, newEditor, vertical, false);
    }

    /**
     * @param keepWeights the windows that were there keep their sizes: the
     *     new one takes its share from the one it is split from, and no
     *     other weight is touched, as when a side pane opens beside its
     *     buffer without disturbing the rest of the frame
     */
    public void split(Editor splitAtEditor, Editor newEditor, boolean vertical, boolean keepWeights) {
        assert checkEditorLeafCount() : "count mismatch before split";
        Leaf leaf = splitAtEditor.getLayoutLeaf();
        Split split = leaf.getParent();
        final double weight = leaf.getWeight();
        //Log.debug((vertical ? "v" + "split on " + leaf.getName()));

        Debug.bugIf(newEditor.getLayoutLeaf() != null);
        Leaf newLeaf = new LayoutLeaf();
        newEditor.setLayoutLeaf(newLeaf);
        Split wrapped = null;

        if (split == null) {
            split = new Split();
            split.setRowLayout(vertical);
            split.setChildren(leaf, new Divider(), newLeaf);
            setModel(split);
            wrapped = split;
        } else {
            List<Node> children = split.getChildren();
            int index = children.indexOf(leaf);

            // The panel's column is not a row of windows to add to.
            if (split != panelSplit() && (vertical == split.isRowLayout() || children.size() == 1)) {
                children.add(index + 1, new Divider());
                children.add(index + 2, newLeaf);
                split.setRowLayout(vertical);
                split.setChildren(children);
            } else {
                Split newSplit = new Split();
                children.set(index, newSplit);
                split.setChildren(children);
                newSplit.setRowLayout(vertical);
                newSplit.setChildren(Arrays.asList(leaf, new Divider(), newLeaf));
                wrapped = newSplit;
            }
        }

        if (keepWeights) {
            // The new window's space comes from the one it is split from:
            // half of its share, or of the new split's when the two are
            // wrapped in one. The rest of the tree is left as it is.
            if (wrapped != null) {
                if (weight > 0)
                    wrapped.setWeight(weight);
                leaf.setWeight(0.5);
                newLeaf.setWeight(0.5);
            } else if (weight > 0) {
                leaf.setWeight(weight / 2);
                newLeaf.setWeight(weight / 2);
            }
            placeModel();
        } else
            evenOut();

        // Editor is bound to the LayoutLeaf the unique leaf name.
        add(newEditor, newLeaf.getName());

        assert checkEditorLeafCount() : "count mismatch after split";
        revalidate();
    }

    public void unsplit(Editor editor) {
        unsplit(editor, null);
    }

    /**
     * @param giveTo when set, the closed window's space goes to that window
     *     alone and the rest keep their sizes, as when a side pane closes
     *     and its buffer takes back what it lent; null rebalances
     *     everything, as an ordinary close does
     */
    public void unsplit(Editor editor, Editor giveTo) {
        assert checkEditorLeafCount() : "count mismatch before unsplit";
        Leaf leaf = editor.getLayoutLeaf();
        Split split = leaf.getParent();
        //Log.debug("unsplit on " + leaf.getName());

        assert split != null : "Can't unsplit last Editor";

        final double weight = leaf.getWeight();
        // Whether the split holds just the two windows: when it goes, the
        // window left in it takes the split's place, and its share.
        final boolean collapses = giveTo != null && split.getChildren().size() == 3;
        final double splitWeight = split.getWeight();
        final Leaf keepLeaf = giveTo == null ? null : giveTo.getLayoutLeaf();
        final boolean sameSplit = keepLeaf != null && keepLeaf.getParent() == split;

        getMultiSplitLayout().removeLayoutNode(leaf.getName());
        // The panel goes with its leaf, or is all that is left.
        if (leaf == panel || getMultiSplitLayout().getModel() == panel)
            panel = null;
        if (sameSplit) {
            // The window left in the split that goes takes its share; else
            // the closed one's share joins its keeper's.
            if (collapses && splitWeight > 0)
                keepLeaf.setWeight(splitWeight);
            else {
                final double kw = keepLeaf.getWeight();
                if (kw > 0 || weight > 0)
                    keepLeaf.setWeight(Math.min(1, kw + weight));
            }
            placeModel();
        } else
            // The keeper moved elsewhere since: nothing simple to give to.
            evenOut();
        remove(editor);
        editor.setLayoutLeaf(null);

        assert checkEditorLeafCount() : "count mismatch after unsplit";
        revalidate();
    }

    /**
     * Puts a window along the bottom, across all the others, for transient
     * buffers.
     */
    public void openPanel(Editor editor, double weight) {
        Debug.bugIf(panel != null);
        panelWeight = weight;
        Debug.bugIf(editor.getLayoutLeaf() != null);
        final Leaf leaf = new LayoutLeaf();
        editor.setLayoutLeaf(leaf);
        final Split split = new Split();
        split.setRowLayout(false);
        split.setChildren(getMultiSplitLayout().getModel(), new Divider(), leaf);
        panel = leaf;
        setModel(split);
        evenOut();
        add(editor, leaf.getName());
        assert checkEditorLeafCount() : "count mismatch after opening the panel";
        revalidate();
    }

    /** Resizes the open panel to a buffer's share. */
    public void setPanelWeight(double weight) {
        if (panel == null || weight == panelWeight)
            return;
        panelWeight = weight;
        evenOut();
        revalidate();
    }

    /** The panel goes on as an ordinary window, along the bottom. */
    public void releasePanel() {
        panel = null;
        evenOut();
        revalidate();
    }

    public boolean isPanel(Editor editor) {
        return panel != null && editor.getLayoutLeaf() == panel;
    }

    private Split panelSplit() {
        return panel == null ? null : panel.getParent();
    }

    /**
     * The editor that takes an editor's place when it closes, as vim gives
     * the space to: the next window in its row or column, or the one before
     * when it is the last. A split there gives its first editor, the top
     * left one, as nvim does whatever the caret.
     */
    public Editor successor(Editor editor) {
        final Split split = editor.getLayoutLeaf().getParent();
        if (split == null)
            return null;
        final List<Node> children = split.getChildren();
        final int index = children.indexOf(editor.getLayoutLeaf());
        // Leaves and splits alternate with dividers.
        final boolean last = index + 2 >= children.size();
        Node node = children.get(last ? index - 2 : index + 2);
        while (node instanceof Split)
            node = ((Split) node).getChildren().get(0);
        return (Editor) getMultiSplitLayout().getComponentForNode(node);
    }

    /**
     * Makes every window in each row or column the same size again, as
     * after a split, however the dividers have been dragged since.
     */
    public void balance() {
        evenOut();
        revalidate();
        repaint();
    }

    /**
     * Every window in each row or column the same size, as vim's
     * equalalways keeps them after a split or a close. Until a divider is
     * dragged the layout follows the weights; the drag turns floating
     * dividers off for good (JXMultiSplitPane never turns them back on),
     * after which it keeps the dividers where they are, and a new one has
     * no place yet, so they are all put back here.
     */
    private void evenOut() {
        adjustWeights();
        placeModel();
    }

    // Lays the model out as its weights are now, changing none of them.
    private void placeModel() {
        final MultiSplitLayout layout = getMultiSplitLayout();
        if (!layout.getFloatingDividers()) {
            final Insets insets = getInsets();
            place(
                layout.getModel(),
                new Rectangle(insets.left,
                        insets.top,
                        getWidth() - insets.left - insets.right,
                        getHeight() - insets.top - insets.bottom));
        }
    }

    /**
     * After a divider is dragged the layout keeps every divider where it is,
     * which leaves them outside the windows' space when the frame shrinks:
     * the windows would overlap. On a resize they are put where the same
     * shares of the new space are.
     */
    @Override
    public void doLayout() {
        final MultiSplitLayout layout = getMultiSplitLayout();
        final Node model = layout.getModel();
        if (!layout.getFloatingDividers() && model != null) {
            final Insets insets = getInsets();
            final Rectangle now = new Rectangle(insets.left,
                    insets.top,
                    getWidth() - insets.left - insets.right,
                    getHeight() - insets.top - insets.bottom);
            // Nothing moved since the last fit: an ordinary layout.
            if (fitted != null && fitted.equals(snapshot(model, now))) {
                super.doLayout();
                return;
            }
            final Rectangle was = model.getBounds();
            if (was.width > 0 && was.height > 0 && now.width > 0 && now.height > 0 && !now.equals(was))
                scale(model, was, now);
            // A divider dragged past the windows beyond it leaves theirs
            // behind: the layout honors the drag, then each split's windows
            // are fitted to their space by their shares, and laid out again.
            super.doLayout();
            if (now.width > 0 && now.height > 0) {
                fit(model, now);
                super.doLayout();
            }
            fitted = snapshot(model, now);
            return;
        }
        super.doLayout();
    }

    /**
     * Bounds for node, its windows sharing them as they share what they have
     * now, but none smaller than a window can be used at -- two lines high,
     * ten characters wide -- where there is room: a drag past that stops there,
     * as vim's winminheight has it.
     */
    private void fit(Node node, Rectangle bounds) {
        node.setBounds(bounds);
        if (!(node instanceof Split split))
            return;
        final boolean row = split.isRowLayout();
        final int divider = getDividerSize();
        final List<Node> windows = new ArrayList<>();
        for (Node child : split.getChildren()) {
            if (!(child instanceof Divider))
                windows.add(child);
        }
        final int n = windows.size();
        final int total = Math.max(0, (row ? bounds.width : bounds.height) - divider * (n - 1));
        // Each one's floor: the smallest window, times the windows stacked
        // along the split in it; less for all where there is no room.
        int stacked = 0;
        for (Node w : windows)
            stacked += stacked(w, row);
        final int smallest = row ? Display.getCharWidth() * 10 : Display.getCharHeight() * 2;
        final int unit = Math.min(smallest, total / Math.max(1, stacked));
        final int[] floor = new int[n];
        final long[] share = new long[n];
        for (int i = 0; i < n; i++) {
            floor[i] = unit * stacked(windows.get(i), row);
            share[i] = share(windows.get(i), row);
        }
        // By their shares; one that would be under its floor gets the floor,
        // and the rest share what is left, until none is under.
        final int[] size = new int[n];
        final boolean[] floored = new boolean[n];
        for (int pass = 0; pass < n; pass++) {
            int free = total;
            long shares = 0;
            for (int i = 0; i < n; i++) {
                if (floored[i])
                    free -= floor[i];
                else
                    shares += share[i];
            }
            boolean under = false;
            long before = 0;
            for (int i = 0; i < n; i++) {
                if (floored[i]) {
                    size[i] = floor[i];
                    continue;
                }
                size[i] = (int) ((before + share[i]) * free / shares - before * free / shares);
                before += share[i];
                if (size[i] < floor[i]) {
                    floored[i] = true;
                    under = true;
                }
            }
            if (!under)
                break;
        }
        int at = row ? bounds.x : bounds.y;
        int k = 0;
        for (Node child : split.getChildren()) {
            final int length = child instanceof Divider ? divider : size[k++];
            final Rectangle r = row
                    ? new Rectangle(at, bounds.y, length, bounds.height)
                    : new Rectangle(bounds.x, at, bounds.width, length);
            if (child instanceof Divider)
                child.setBounds(r);
            else
                fit(child, r);
            at += length;
        }
    }

    // The windows one after another along a split in node: a split the same
    // way adds its children's, one across takes the most of any child's.
    private static int stacked(Node node, boolean row) {
        if (!(node instanceof Split split))
            return 1;
        int n = 0;
        for (Node child : split.getChildren()) {
            if (child instanceof Divider)
                continue;
            n = split.isRowLayout() == row ? n + stacked(child, row) : Math.max(n, stacked(child, row));
        }
        return Math.max(1, n);
    }

    // A node's size along a split, at least 1, so one squeezed to nothing still has a share.
    private static long share(Node node, boolean row) {
        final Rectangle r = node.getBounds();
        return Math.max(1, row ? r.width : r.height);
    }

    // The pane's space and every divider's place when the windows were last
    // fitted to them; null before.
    private List<Rectangle> fitted;

    private static List<Rectangle> snapshot(Node model, Rectangle space) {
        final List<Rectangle> rects = new ArrayList<>();
        rects.add(space);
        dividers(model, rects);
        return rects;
    }

    private static void dividers(Node node, List<Rectangle> out) {
        if (node instanceof Divider)
            out.add(node.getBounds());
        else if (node instanceof Split split) {
            for (Node child : split.getChildren())
                dividers(child, out);
        }
    }

    // Each node's bounds in to as they were in from, by the same shares.
    private static void scale(Node node, Rectangle from, Rectangle to) {
        final Rectangle r = node.getBounds();
        final Rectangle scaled = new Rectangle(to.x + (int) Math.round((r.x - from.x) * (double) to.width / from.width),
                to.y + (int) Math.round((r.y - from.y) * (double) to.height / from.height),
                (int) Math.round(r.width * (double) to.width / from.width),
                (int) Math.round(r.height * (double) to.height / from.height));
        if (node instanceof Split split) {
            for (Node child : split.getChildren()) {
                // A divider keeps its thickness, only moving.
                if (child instanceof Divider) {
                    final Rectangle d = child.getBounds();
                    final Rectangle moved = new Rectangle(
                            to.x + (int) Math.round((d.x - from.x) * (double) to.width / from.width),
                            to.y + (int) Math.round((d.y - from.y) * (double) to.height / from.height),
                            split.isRowLayout() ? d.width : (int) Math.round(d.width * (double) to.width / from.width),
                            split.isRowLayout()
                                    ? (int) Math.round(d.height * (double) to.height / from.height)
                                    : d.height);
                    child.setBounds(moved);
                } else
                    scale(child, from, to);
            }
        }
        node.setBounds(scaled);
    }

    /** Shares the space out by the weights, row or column, all the way down. */
    private void place(Node node, Rectangle bounds) {
        node.setBounds(bounds);
        if (!(node instanceof Split split))
            return;
        final boolean row = split.isRowLayout();
        final int divider = getDividerSize();
        final List<Node> children = split.getChildren();
        final int count = (children.size() + 1) / 2;
        final int total = (row ? bounds.width : bounds.height) - divider * (count - 1);
        final int panelSize = split == panelSplit() ? (int) (total * panelWeight) : 0;
        // By the weights, the last taking what is left.
        int at = row ? bounds.x : bounds.y;
        int i = 0;
        double before = 0;
        for (Node child : children) {
            final int size;
            if (child instanceof Divider)
                size = divider;
            else if (split == panelSplit())
                size = child == panel ? panelSize : total - panelSize;
            else if (++i == count)
                size = total - (int) Math.round(total * before);
            else {
                size = (int) Math.round(total * (before + child.getWeight())) - (int) Math.round(total * before);
                before += child.getWeight();
            }
            final Rectangle r = row
                    ? new Rectangle(at, bounds.y, size, bounds.height)
                    : new Rectangle(bounds.x, at, bounds.width, size);
            if (child instanceof Divider)
                child.setBounds(r);
            else
                place(child, r);
            at += size;
        }
    }

    /** The windows as they are now, focused the one that has the focus; the panel left out. */
    WindowLayout.Node capture(Editor focused) {
        Node model = getMultiSplitLayout().getModel();
        if (model == panelSplit())
            model = ((Split) model).getChildren().get(0);
        return capture(model, focused);
    }

    private WindowLayout.Node capture(Node node, Editor focused) {
        if (node instanceof Leaf) {
            final Editor ed = (Editor) getMultiSplitLayout().getComponentForNode(node);
            return WindowLayout.Window.of(ed, ed == focused);
        }
        final Split split = (Split) node;
        final List<Node> windows = new ArrayList<>();
        for (Node child : split.getChildren())
            if (!(child instanceof Divider))
                windows.add(child);
        // Their shares as laid out, or by their weights before they are.
        double laid = 0;
        double weights = 0;
        for (Node w : windows) {
            laid += split.isRowLayout() ? w.getBounds().width : w.getBounds().height;
            weights += w.getWeight();
        }
        final List<WindowLayout.Node> children = new ArrayList<>();
        final List<Double> shares = new ArrayList<>();
        for (Node w : windows) {
            children.add(capture(w, focused));
            final double size = split.isRowLayout() ? w.getBounds().width : w.getBounds().height;
            shares.add(laid > 0 ? size / laid : weights > 0 ? w.getWeight() / weights : 1.0 / windows.size());
        }
        return new WindowLayout.Split(split.isRowLayout(), children, shares);
    }

    /**
     * Lays the windows out as shape has them, given its windows' editors in
     * order: the first may be one shown now, which keeps its leaf; the rest
     * are new.
     */
    void restore(WindowLayout.Node shape, List<Editor> editors) {
        panel = null;
        removeAll();
        final Node model = build(shape, editors.iterator());
        setModel(model);
        final MultiSplitLayout layout = getMultiSplitLayout();
        if (!layout.getFloatingDividers()) {
            final Insets insets = getInsets();
            place(
                model,
                new Rectangle(insets.left,
                        insets.top,
                        getWidth() - insets.left - insets.right,
                        getHeight() - insets.top - insets.bottom));
        }
        assert checkEditorLeafCount() : "count mismatch after restore";
        revalidate();
    }

    private Node build(WindowLayout.Node shape, Iterator<Editor> editors) {
        if (shape instanceof WindowLayout.Window) {
            final Editor ed = editors.next();
            Leaf leaf = ed.getLayoutLeaf();
            if (leaf == null) {
                leaf = new LayoutLeaf();
                ed.setLayoutLeaf(leaf);
            }
            leaf.setParent(null);
            add(ed, leaf.getName());
            return leaf;
        }
        final WindowLayout.Split s = (WindowLayout.Split) shape;
        final List<Node> children = new ArrayList<>();
        double left = 1;
        for (int i = 0; i < s.children().size(); i++) {
            if (i > 0)
                children.add(new Divider());
            final Node child = build(s.children().get(i), editors);
            // The last what is left, less a hair: added up again they can
            // come to a hair over 1, which the layout refuses.
            final double weight = i == s.children().size() - 1 ? Math.max(0, left - 1e-9) : s.shares().get(i);
            child.setWeight(weight);
            left -= weight;
            children.add(child);
        }
        final Split split = new Split();
        split.setRowLayout(s.row());
        split.setChildren(children);
        return split;
    }

    // Get the list of Editor siblings (other Editors in the same row or column) including the argument editor.
    public List<Editor> getSiblings(Editor editor) {
        MultiSplitLayout.Split split = editor.getLayoutLeaf().getParent();
        if (split == null)
            return Collections.emptyList();

        MultiSplitLayout layout = getMultiSplitLayout();
        List<Editor> editors = new ArrayList<>();
        for (MultiSplitLayout.Node n : split.getChildren()) {
            if (n instanceof MultiSplitLayout.Leaf && n != panel) {
                Editor ed = (Editor) layout.getComponentForNode(n);
                editors.add(ed);
            }
        }

        return editors;
    }

    void adjustWeights() {
        Node model = getMultiSplitLayout().getModel();
        if (model instanceof Leaf)
            model.setWeight(1.0);
        else if (model == panelSplit()) {
            // The windows' tree over the panel, which keeps its share.
            final Node windows = ((Split) model).getChildren().get(0);
            windows.setWeight(1 - panelWeight);
            panel.setWeight(panelWeight);
            if (windows instanceof Split split)
                adjustWeights(split.getChildren());
        } else if (model instanceof Split split)
            adjustWeights(split.getChildren());
    }

    // evenly distribute weights among nodes, skipping dividers
    void adjustWeights(List<Node> children) {
        Debug.bugIfNot(
            children.size() % 2 == 1,
            "Expect odd number of leaves and splits; each leaf or split should be separated by divider.");
        int count = (1 + children.size()) / 2;

        // 1/count each, the last what is left: count of them can add up to a
        // hair over 1, which the layout refuses.
        double weight = 1 / (double) count;
        double left = 1;
        int i = 0;
        for (Node n : children) {
            if (n instanceof Leaf || n instanceof Split)
                n.setWeight(++i == count ? Math.max(0, left) : weight);
            left -= n instanceof Leaf || n instanceof Split ? weight : 0;
            if (n instanceof Split split)
                adjustWeights(split.getChildren());
        }
    }

    boolean checkEditorLeafCount() {
        List<Component> editors = new ArrayList<>();
        for (Component c : getComponents())
            if (c instanceof Editor)
                editors.add(c);

        MultiSplitLayout layout = getMultiSplitLayout();
        int leafCount = leafCount(layout.getModel());

        int editorCount = editors.size();
        if (editorCount != leafCount) {
            Log.debug("  editor count = " + editorCount + ", leaf count = " + leafCount);
            for (Component c : editors)
                Log.debug("  > " + c.toString());
        }

        return editorCount == leafCount;
    }

    int leafCount(Node n) {
        if (n instanceof Leaf)
            return 1;
        if (n instanceof Split split) {
            int count = 0;
            for (Node child : split.getChildren())
                count += leafCount(child);
            return count;
        }
        return 0;
    }

    private static class LayoutLeaf extends Leaf {
        LayoutLeaf() {
            super();
            setName("EditorPane.LayoutLeaf-" + hashCode());
        }
    }

}
