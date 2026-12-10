/*
 * PythonMode.java
 *
 * Copyright (C) 2002-2003 Peter Graves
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

package org.armedbear.j.mode.python;

import static org.armedbear.j.Constants.*;

import java.awt.event.KeyEvent;
import org.armedbear.j.AbstractMode;
import org.armedbear.j.Buffer;
import org.armedbear.j.FoldCommands;
import org.armedbear.j.Folds;
import org.armedbear.j.Formatter;
import org.armedbear.j.KeyMap;
import org.armedbear.j.Keywords;
import org.armedbear.j.Line;
import org.armedbear.j.Mode;
import org.armedbear.j.Position;
import org.armedbear.j.SyntaxIterator;
import org.armedbear.j.SystemBuffer;
import org.armedbear.j.Tagger;

public final class PythonMode extends AbstractMode implements Mode {
    private static final PythonMode mode = new PythonMode();

    private PythonMode() {
        super(PYTHON_MODE, PYTHON_MODE_NAME);
        keywords = new Keywords(this);
    }

    public static final PythonMode getMode() {
        return mode;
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
    public boolean canIndentPaste() {
        return false;
    }

    // Besides what is indented under a line: the comments at the top, as a
    // license, and a run of imports.
    @Override
    public boolean isFoldStart(Buffer buffer, Line line) {
        return topFold(line) != null || FoldCommands.isIndentedBelow(buffer, line);
    }

    @Override
    public Line[] getFoldBelow(Buffer buffer, Line line) {
        final Line[] top = topFold(line);
        return top != null ? top : FoldCommands.indentedBelow(buffer, line);
    }

    @Override
    public Line initialFold(Buffer buffer, Folds.Initial kind) {
        for (Line l = buffer.getFirstLine(); l != null; l = l.next()) {
            if (l.isBlank())
                continue;
            switch (kind) {
                case HEADER:
                    return comments(l) != null ? l : null;
                case IMPORTS:
                    if (imports(l) != null)
                        return l;
                    // Past the imports once a definition starts.
                    final String text = l.getText();
                    if (text.startsWith("def ") || text.startsWith("class ") || text.startsWith("async def "))
                        return null;
                    break;
                default:
                    return null;
            }
        }
        return null;
    }

    private static Line[] topFold(Line line) {
        final Line[] comments = comments(line);
        return comments != null ? comments : imports(line);
    }

    // The comments line starts at the top of its buffer, a #! line's too.
    private static Line[] comments(Line line) {
        if (!line.trim().startsWith("#") || !FoldCommands.isFirst(line))
            return null;
        return FoldCommands.runBelow(line, l -> l.trim().startsWith("#"));
    }

    // The imports line starts, with the lines a parenthesized one wraps onto.
    private static Line[] imports(Line line) {
        if (!isImport(line))
            return null;
        return FoldCommands.runBelow(line, l -> {
            final String text = l.getText();
            return isImport(l) || text.startsWith(" ") || text.startsWith("\t") || text.startsWith(")");
        });
    }

    private static boolean isImport(Line line) {
        final String text = line.getText();
        return text.startsWith("import ") || text.startsWith("from ");
    }

    @Override
    public final SyntaxIterator getSyntaxIterator(Position pos) {
        return new PythonSyntaxIterator(pos);
    }

    @Override
    public final String getCommentStart() {
        return "#";
    }

    @Override
    public final Formatter getFormatter(Buffer buffer) {
        return new PythonFormatter(buffer);
    }

    @Override
    protected void setKeyMapDefaults(KeyMap km) {
        km.mapKey(KeyEvent.VK_TAB, 0, "tab");
        km.mapKey(KeyEvent.VK_TAB, SHIFT_MASK, "slideOut");
        km.mapKey(KeyEvent.VK_TAB, CTRL_MASK, "insertTab");
        km.mapKey(KeyEvent.VK_ENTER, 0, "newlineAndIndent");
        km.mapKey(KeyEvent.VK_I, ALT_MASK, "cycleIndentSize");
    }

    @Override
    public final boolean isTaggable() {
        return true;
    }

    @Override
    public final Tagger getTagger(SystemBuffer buffer) {
        return new PythonTagger(buffer, this);
    }

    @Override
    public int getCorrectIndentation(Line line, Buffer buffer) {
        return new PythonIndenter(line, buffer).getCorrectIndentation();
    }

    @Override
    public final boolean isIdentifierStart(char c) {
        if (c > 127)
            return false;
        return values[c] == 1;
    }

    @Override
    public final boolean isIdentifierPart(char c) {
        if (c > 127)
            return false;
        return values[c] != 0;
    }

    private static final byte values[] =
        {
            0, 0, 0, 0, 0, 0, 0, 0, // 0x00-0x07
            0, 0, 0, 0, 0, 0, 0, 0, // 0x09-0xff
            0, 0, 0, 0, 0, 0, 0, 0, // 0x10-0x17
            0, 0, 0, 0, 0, 0, 0, 0, // 0x18-0x1f
            0, 0, 0, 0, 0, 0, 0, 0, // 0x20-0x27   !"#$%&'
            0, 0, 0, 0, 0, 0, 0, 0, // 0x28-0x2f  ()*+,-./
            2, 2, 2, 2, 2, 2, 2, 2, // 0x30-0x37  01234567
            2, 2, 0, 0, 0, 0, 0, 0, // 0x38-0x40  89:;<=>?
            0, 1, 1, 1, 1, 1, 1, 1, // 0x41-0x47  @ABCDEFG
            1, 1, 1, 1, 1, 1, 1, 1, // 0x48-0x4f  HIJKLMNO
            1, 1, 1, 1, 1, 1, 1, 1, // 0x50-0x57  PQRSTUVW
            1, 1, 1, 0, 0, 0, 0, 1, // 0x58-0x5f  XYZ[\]^_
            0, 1, 1, 1, 1, 1, 1, 1, // 0x60-0x67  `abcdefg
            1, 1, 1, 1, 1, 1, 1, 1, // 0x68-0x6f  hijklmno
            1, 1, 1, 1, 1, 1, 1, 1, // 0x70-0x77  pqrstuvw
            1, 1, 1, 0, 0, 0, 0, 0 // 0x78-0x7f  xyz{|}~
        };
}
