/*
 * JDKHelp.java
 *
 * Copyright (C) 1998-2002 Peter Graves
 * Copyright (C) 2013-2026 Kevin Krouse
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

import java.awt.AWTEvent;
import java.awt.event.MouseEvent;
import java.util.List;
import org.armedbear.j.mode.java.JavaSource;
import org.armedbear.j.mode.web.WebBuffer;

public final class JDKHelp {
    public static void jdkHelp() {
        final String className = getClassNameInCurrentEditor();
        if (className != null && className.length() > 0)
            jdkHelp(className);
    }

    public static void jdkHelp(final String className) {
        if (className == null || className.length() == 0)
            return;
        final Editor editor = Editor.currentEditor();
        final List<File> dirs = JdkDocs.directories(JdkDocs.version(JdkDocs.defaultJdkHome()));
        if (dirs.isEmpty()) {
            MessageDialog.showMessageDialog(editor,
                "No JDK documentation: set jdkDocPath, or run generateJdkDocs to build it from the JDK's src.zip",
                "JDK Help");
            return;
        }
        final Frame frame = editor.getFrame();
        frame.setWaitCursor();
        final String[] imports = JavaSource.getImports(editor.getBuffer());
        for (final File dir : dirs) {
            final File file = JavaSource.findImport(className, imports, dir, ".html");
            if (file != null && file.isFile()) {
                frame.setDefaultCursor();
                show(editor, file, null);
                return;
            }
        }
        frame.setDefaultCursor();
        MessageDialog.showMessageDialog(
            editor,
            "No help available for ".concat(className),
            "JDK Help"
        );
    }

    /** A JDK documentation page in the other window, scrolled to ref when it is not null. */
    public static void show(Editor editor, File file, String ref) {
        WebBuffer buf = null;
        for (Buffer b : Editor.getBufferList()) {
            if (b instanceof WebBuffer web && file.equals(b.getFile())) {
                buf = web;
                break;
            }
        }
        boolean existing = buf != null;
        if (buf == null) {
            buf = WebBuffer.createWebBuffer(file, null, ref);
            buf.setTransient(true);
        }
        Editor shown = editor;
        if (editor.getBuffer() != buf) {
            editor.makeNext(buf);
            shown = editor.activateInOtherWindow(buf);
        }
        if (existing && ref != null && shown != null) {
            final Position pos = buf.findRef(ref);
            if (pos != null) {
                shown.moveDotTo(pos);
                shown.updateDisplay();
            }
        }
    }

    /**
     * Markdown for the JDK class or member named at the caret, for quickDoc:
     * the dotted name up to the end of the identifier the caret is in, so
     * Integer in Integer.parseInt is the class and parseInt its method.
     * Null when no name is there.
     */
    public static java.util.concurrent.CompletionStage<String> documentationAt(Editor editor) {
        final String name = nameThroughCaret(editor.getDot());
        if (name == null || name.isEmpty())
            return null;
        final String[] imports = JavaSource.getImports(editor.getBuffer());
        final List<File> dirs = JdkDocs.directories(JdkDocs.version(JdkDocs.defaultJdkHome()));
        return java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            String className = name;
            String member = null;
            while (true) {
                for (final File dir : dirs) {
                    final File file = JavaSource.findImport(className, imports, dir, ".html");
                    if (file != null && file.isFile()) {
                        final String markdown = member == null ? null : JdkDocs.markdown(file, member);
                        return markdown != null ? markdown : JdkDocs.markdown(file, null);
                    }
                }
                final int dot = className.lastIndexOf('.');
                if (dot < 0 || member != null)
                    break;
                member = className.substring(dot + 1);
                className = className.substring(0, dot);
            }
            throw new CompletionCommands.Unavailable(dirs.isEmpty()
                    ? "No JDK documentation: set jdkDocPath or run generateJdkDocs"
                    : "No JDK documentation for " + name);
        });
    }

    // The dotted name before the caret through the end of the identifier the
    // caret is in, as java.util.List or Integer.parseInt; null if none.
    private static String nameThroughCaret(Position pos) {
        if (pos == null)
            return null;
        final String text = pos.getLine().getText();
        int end = pos.getOffset();
        if (end >= text.length() || !Character.isJavaIdentifierPart(text.charAt(end)))
            return null;
        while (end < text.length() && Character.isJavaIdentifierPart(text.charAt(end)))
            ++end;
        int start = pos.getOffset();
        while (start > 0 && (Character.isJavaIdentifierPart(text.charAt(start - 1)) || text.charAt(start - 1) == '.'))
            --start;
        while (start < end && !Character.isJavaIdentifierStart(text.charAt(start)))
            ++start;
        return start < end ? text.substring(start, end) : null;
    }

    public static void source() {
        final String className = getClassNameInCurrentEditor();
        if (className != null && className.length() > 0)
            source(className);
    }

    public static void source(final String className) {
        if (className == null || className.length() == 0)
            return;
        final Editor editor = Editor.currentEditor();
        final Frame frame = editor.getFrame();
        frame.setWaitCursor();
        File file = JavaSource.findSource(editor.getBuffer(), className, false);
        if (file != null) {
            Buffer buf = null;
            // Look for existing buffer.
            for (Buffer b : Editor.getBufferList()) {
                if (file.equals(b.getFile())) {
                    buf = b;
                    break;
                }
            }
            if (buf == null)
                buf = Buffer.createBuffer(file);
            if (editor.getBuffer() != buf) {
                editor.makeNext(buf);
                editor.activate(buf);
            }
            frame.setDefaultCursor();
        } else {
            frame.setDefaultCursor();
            MessageDialog.showMessageDialog(
                editor,
                "No source available for ".concat(className),
                "Source"
            );
        }
    }

    private static String getClassNameInCurrentEditor() {
        final Editor editor = Editor.currentEditor();
        AWTEvent e = editor.getDispatcher().getLastEvent();
        if (e instanceof MouseEvent mouseEvent)
            editor.mouseMoveDotToPoint(mouseEvent);
        String className = editor.getSelectionOnCurrentLine();
        if (className == null || className.length() == 0)
            className = getClassNameAtPosition(editor.getDot());
        return className;
    }

    // Supports both simple names ("String") and canonical names
    // ("java.lang.String").
    private static String getClassNameAtPosition(Position pos) {
        if (pos == null)
            return null;
        final Line line = pos.getLine();
        final int limit = line.length();
        int offset = pos.getOffset();
        if (offset >= limit)
            return null;
        char c = line.charAt(offset);
        if (!Character.isJavaIdentifierPart(c) && c != '.')
            return null;
        // Go left until we encounter a character that can't be part of the name.
        while (offset > 0) {
            c = line.charAt(--offset);
            if (!Character.isJavaIdentifierPart(c) && c != '.')
                break;
        }
        // Go right to find start of name.
        while (offset < limit && !Character.isJavaIdentifierStart(line.charAt(offset)))
            ++offset;
        if (offset == limit)
            return null; // Nothing left.
        // Now we're looking at the first char of the name.
        Debug.assertTrue(Character.isJavaIdentifierStart(line.charAt(offset)));
        StringBuilder sb = new StringBuilder();
        sb.append(line.charAt(offset));
        while (++offset < limit) {
            c = line.charAt(offset);
            if (Character.isJavaIdentifierPart(c) || c == '.')
                sb.append(c);
            else
                break; // Reached end.
        }
        return sb.toString();
    }
}
