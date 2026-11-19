/*
 * ClojureSidebarTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later.
 */
package org.armedbear.j;

import static org.junit.jupiter.api.Assertions.assertEquals;

import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.markdown.MarkdownMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Clojure's outline from source through the real tagger into the sidebar's tree. */
public class ClojureSidebarTest {
    private static final ClojureMode MODE = ClojureMode.create(90010);

    private EditorHarness h;

    @AfterEach
    public void tearDown() {
        if (h != null)
            h.close();
    }

    private DefaultMutableTreeNode outlineRoot(String text) throws Exception {
        h = EditorHarness.create(text).mode(MODE);
        return currentOutline(MODE);
    }

    private DefaultMutableTreeNode currentOutline(Mode mode) throws Exception {
        h.editor().findOrCreateView(h.buffer());
        final SidebarTagTree tree = (SidebarTagTree) mode.getSidebarComponent(h.editor());
        tree.refreshInternal(h.buffer(), h.buffer().getTags());
        SwingUtilities.invokeAndWait(() -> {});
        return (DefaultMutableTreeNode) tree.getModel().getRoot();
    }

    // The tree as the sidebar labels it: "A(B C) D".
    private static String outline(DefaultMutableTreeNode node) {
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < node.getChildCount(); i++) {
            final DefaultMutableTreeNode child = (DefaultMutableTreeNode) node.getChildAt(i);
            if (sb.length() > 0)
                sb.append(' ');
            sb.append(tagOf(child).getSidebarText());
            if (child.getChildCount() > 0)
                sb.append('(').append(outline(child)).append(')');
        }
        return sb.toString();
    }

    private static DefaultMutableTreeNode child(DefaultMutableTreeNode node, int index) {
        return (DefaultMutableTreeNode) node.getChildAt(index);
    }

    private static LocalTag tagOf(DefaultMutableTreeNode node) {
        return (LocalTag) node.getUserObject();
    }

    @Test
    public void aNamespaceHeadsItsDefinitionsInSourceOrder() throws Exception {
        assertEquals("app.core(config helper with-x area)", outline(outlineRoot(
            "(ns app.core)\n(def config {})\n(defn- helper [x] x)\n"
                + "(defmacro with-x [& body] body)\n(defmulti area :shape)\n")));
    }

    @Test
    public void eachNamespaceGroupsTheDefinitionsUpToTheNext() throws Exception {
        assertEquals("a(f) b(g h)", outline(outlineRoot(
            "(ns a)\n(defn f [] 1)\n(ns b)\n(def g 1)\n(defn h [] 2)\n")));
    }

    @Test
    public void definitionsOutsideAnyNamespaceStayAtTheRoot() throws Exception {
        assertEquals("f g", outline(outlineRoot("(defn f [] 1)\n(def g 1)\n")));
        h.close();
        h = null;
        assertEquals("early later(f)", outline(outlineRoot("(def early 1)\n(ns later)\n(defn f [] 1)\n")));
    }

    @Test
    public void goingToANodeReachesItsDefinitionNotItsNamespace() throws Exception {
        final DefaultMutableTreeNode ns = child(outlineRoot("(ns app)\n\n  (defn run [] 1)\n(def x 2)\n"), 0);
        tagOf(child(ns, 0)).gotoTag(h.editor());
        h.assertCursorAt(2, 2);
        tagOf(child(ns, 1)).gotoTag(h.editor());
        h.assertCursorAt(3, 0);
        tagOf(ns).gotoTag(h.editor());
        h.assertCursorAt(0, 0);
    }

    @Test
    public void multimethodLabelsKeepTheirDispatchAndEscapes() throws Exception {
        final DefaultMutableTreeNode root = outlineRoot(
            "(ns shapes)\n(defmethod area {:kind :circle} [s] 1)\n(defmethod a\u0007b :k [s] 2)\n");
        assertEquals("shapes(area {:kind :circle} a\\u0007b :k)", outline(root));
        final LocalTag escaped = tagOf(child(child(root, 0), 1));
        assertEquals("a\u0007b", escaped.getMethodName());
        assertEquals("a\u0007b :k", escaped.getName());
    }

    @Test
    public void changingModeRebuildsTheOutlineWithThatModesHierarchy() throws Exception {
        String source = "(ns app)\n(defn f [] 1)\n# Heading\n## Child\n";
        assertEquals("app(f)", outline(outlineRoot(source)));
        h.buffer().changeMode(MarkdownMode.getMode());
        assertEquals("Heading(Child)", outline(currentOutline(MarkdownMode.getMode())));
        h.buffer().changeMode(MODE);
        assertEquals("app(f)", outline(currentOutline(MODE)));
    }
}
