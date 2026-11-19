/*
 * Tagger.java
 *
 * Copyright (C) 1998-2005 Peter Graves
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

import java.io.IOException;
import java.io.Writer;
import java.util.List;

public abstract class Tagger implements Runnable {
    public static final char separatorChar = 0;

    protected SystemBuffer buffer;

    protected Tagger(SystemBuffer buffer) {
        this.buffer = buffer;
    }

    protected void writeTagField(Writer writer, String value) throws IOException {
        writer.write(value);
    }

    public void writeTags(Writer writer) {
        if (buffer == null)
            return;
        List<LocalTag> tags = buffer.getTags();
        if (tags == null)
            return;
        File file = buffer.getFile();
        if (file == null)
            return;
        final String canonicalPath = file.canonicalPath();
        try {
            for (LocalTag localTag : tags) {
                if (localTag != null) {
                    if (localTag.isGlobal()) {
                        writeTagField(writer, localTag.getName());
                        writer.write(separatorChar);
                        writeTagField(writer, canonicalPath);
                        writer.write(separatorChar);
                        writeTagField(writer, localTag.getLine().getText());
                        final String canonicalSignature =
                            localTag.getCanonicalSignature();
                        if (canonicalSignature != null) {
                            writer.write(separatorChar);
                            writeTagField(writer, canonicalSignature);
                        }
                        writer.write('\n');
                    }
                }
            }
            writer.flush();
        }
        catch (IOException e) {
            Log.error(e);
        }
    }

    @Override
    public abstract void run();
}
