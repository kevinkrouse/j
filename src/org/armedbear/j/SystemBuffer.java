/*
 * SystemBuffer.java
 *
 * Copyright (C) 1998-2003 Peter Graves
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

import static org.armedbear.j.Constants.*;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.swing.SwingUtilities;
import org.armedbear.j.mode.binary.BinaryLine;
import org.armedbear.j.util.ByteBuffer;
import org.armedbear.j.util.Utilities;

// System buffers are NOT linked into the normal buffer ring.
public class SystemBuffer {
    public static final int TYPE_SYSTEM = 0;
    public static final int TYPE_NORMAL = 1;
    public static final int TYPE_ARCHIVE = 2;
    public static final int TYPE_DIRECTORY = 3;
    public static final int TYPE_SHELL = 4;
    public static final int TYPE_MAN = 5;
    public static final int TYPE_OUTPUT = 6;
    public static final int TYPE_IMAGE = 7;
    public static final int TYPE_MAILBOX = 8;
    public static final int TYPE_TELNET = 9;
    public static final int TYPE_SSH = 10;
    public static final int TYPE_LIST_OCCURRENCES = 11;

    protected int type = TYPE_SYSTEM;
    protected boolean readOnly;
    protected boolean forceReadOnly;
    protected Mode mode;
    protected String lineSeparator;
    protected int lineCount;

    private boolean isLoaded;
    private volatile Line firstLine;
    private Line lastLine;
    private File file;
    private String loadEncoding;
    private volatile List<LocalTag> tags;

    public SystemBuffer() {}

    public SystemBuffer(File file) {
        this.file = file;
    }

    public final int getType() {
        return type;
    }

    public final synchronized Line getFirstLine() {
        return firstLine;
    }

    /**
     * The first line, without the buffer's lock: for painting and virtual
     * text, which must not wait on a buffer being loaded.
     */
    public final Line peekFirstLine() {
        return firstLine;
    }

    public synchronized void setFirstLine(Line line) {
        firstLine = line;
    }

    /**
     * The first line not folded away, as a comparison's top fold can have
     * its first line; read without the lock, as painting does.
     */
    public final Line firstVisibleLine() {
        final Line first = firstLine;
        return first != null && first.isHidden() ? first.nextVisible() : first;
    }

    public final Position getEnd() {
        Line line = firstLine;
        if (line == null)
            return null;
        while (line.next() != null)
            line = line.next();
        return new Position(line, line.length());
    }

    public final File getFile() {
        return file;
    }

    public final void setFile(File file) {
        this.file = file;
    }

    public final synchronized boolean isLoaded() {
        return isLoaded;
    }

    public final synchronized void setLoaded(boolean b) {
        isLoaded = b;
    }

    public final Mode getMode() {
        return mode;
    }

    public final int getModeId() {
        return mode == null ? 0 : mode.getId();
    }

    public final String getModeName() {
        return mode == null ? null : mode.toString();
    }

    public synchronized final List<LocalTag> getTags() {
        return tags;
    }

    public synchronized final void setTags(List<LocalTag> tags) {
        this.tags = tags;
    }

    /** Formatter replacement clears tags without taking the Buffer monitor under its ownership lock. */
    protected final void invalidateTags() {
        tags = null;
    }

    public final void setForceReadOnly(boolean b) {
        forceReadOnly = b;
    }

    public String getLineSeparator() {
        return lineSeparator;
    }

    public final boolean contains(Line line) {
        Line l = getFirstLine();
        while (l != null) {
            if (l == line)
                return true;
            l = l.next();
        }
        return false;
    }

    public int load() {
        if (!isLoaded) {
            try {
                if (file.isFile()) {
                    try (InputStream in = file.getInputStream()) {
                        if (in != null)
                            load(in, file.getEncoding());
                    }
                }
                if (getFirstLine() == null) {
                    // New or 0-byte file.
                    appendLine("");
                    lineSeparator = System.getProperty("line.separator");
                }
            }
            catch (IOException e) {
                Log.error(e);
            }
            isLoaded = true;
        }
        return LOAD_COMPLETED;
    }

    public void load(InputStream istream, String encoding) {
        // What a load before found is no longer so.
        undecided = false;
        guessed = false;
        utf8ByteOrderMark = false;
        if (mode != null && mode.getId() == BINARY_MODE) {
            loadBinary(istream);
            return;
        }
        byte[] buf = new byte[4096];
        int totalBytes = 0;
        try {
            int bytesRead = istream.read(buf);
            loadProgress(totalBytes = totalBytes + bytesRead);
            // An encoding remembered from a last load is a guess, not an
            // order: clear it so the bytes decide, and the save encoding
            // with them. An encoding that was asked for is kept whatever
            // the bytes say.
            if (encoding != null
                    && file != null
                    && file.getEncodingGuessed()
                    && Editor.preferences().getBooleanProperty(Property.DETECT_ENCODING)) {
                file.setEncoding(null);
                encoding = null;
            }
            // Detect Unicode.
            boolean isUnicode = false;
            boolean isLittleEndian = true;
            if (bytesRead >= 2) {
                byte byte1 = buf[0];
                byte byte2 = buf[1];
                if (byte1 == (byte) 0xfe && byte2 == (byte) 0xff) {
                    isUnicode = true;
                    isLittleEndian = false;
                    loadEncoding = "UnicodeBig";
                } else if (byte1 == (byte) 0xff && byte2 == (byte) 0xfe) {
                    isUnicode = true;
                    loadEncoding = "UnicodeLittle";
                }
            }
            boolean skipLF = false;
            if (isUnicode) {
                StringBuilder sb = new StringBuilder(256);
                int i = 2;
                while (bytesRead > 0) {
                    while (i < bytesRead - 1) {
                        char c;
                        final byte b1 = buf[i++];
                        final byte b2 = buf[i++];
                        if (isLittleEndian)
                            c = (char) ((b2 << 8) + (b1 & 0xff));
                        else
                            c = (char) ((b1 << 8) + (b2 & 0xff));
                        switch (c) {
                            case '\r':
                                appendLine(sb.toString());
                                sb.setLength(0);
                                skipLF = true;
                                break;
                            case '\n':
                                if (skipLF) {
                                    // LF after CR.
                                    if (lineSeparator == null)
                                        lineSeparator = "\r\n";
                                    skipLF = false;
                                } else {
                                    // LF without preceding CR.
                                    if (lineSeparator == null)
                                        lineSeparator = "\n";
                                    appendLine(sb.toString());
                                    sb.setLength(0);
                                }
                                break;
                            default:
                                // Normal char.
                                if (skipLF) {
                                    // Something other than LF after CR.  Must be a Mac...
                                    if (lineSeparator == null)
                                        lineSeparator = "\r";
                                    skipLF = false;
                                }
                                sb.append(c);
                                break;
                        }
                    }
                    bytesRead = istream.read(buf);
                    i = 0;
                }
                if (sb.length() > 0) {
                    // No line separator at end of file.
                    appendLine(sb.toString());
                } else {
                    // If there is a line separator at the end of the file, we
                    // need to append an empty line so the line separator will
                    // get written out when the file is saved.
                    appendLine("");
                }
            } else {
                // Not Unicode.
                int first = 0;
                if (encoding == null) {
                    encoding = Editor.preferences().getStringProperty(Property.DEFAULT_ENCODING);
                    if (Editor.preferences().getBooleanProperty(Property.DETECT_ENCODING)) {
                        final EncodingDetector.Result detected =
                                EncodingDetector.detect(buf, bytesRead, file != null ? file.getName() : null);
                        first = detected.skip;
                        utf8ByteOrderMark = detected.skip > 0;
                        if (detected.encoding != null)
                            encoding = detected.encoding;
                        else
                            undecided = true; // ASCII so far.
                        guessed = true;
                    }
                }
                loadEncoding = encoding;
                ByteBuffer bb = new ByteBuffer(256);
                while (bytesRead > 0) {
                    for (int i = first; i < bytesRead; i++) {
                        byte b = buf[i];
                        switch (b) {
                            case 13:
                                appendLine(decodeLine(bb));
                                bb.setLength(0);
                                skipLF = true;
                                break;
                            case 10:
                                if (skipLF) {
                                    // LF after CR.
                                    if (lineSeparator == null)
                                        lineSeparator = "\r\n";
                                    skipLF = false;
                                } else {
                                    // LF without preceding CR.
                                    if (lineSeparator == null)
                                        lineSeparator = "\n";
                                    appendLine(decodeLine(bb));
                                    bb.setLength(0);
                                }
                                break;
                            default:
                                // Normal char.
                                if (skipLF) {
                                    // Something other than LF after CR.  Must be a Mac...
                                    if (lineSeparator == null)
                                        lineSeparator = "\r";
                                    skipLF = false;
                                }
                                bb.append(b);
                                break;
                        }
                    }
                    first = 0;
                    bytesRead = istream.read(buf);
                    if (bytesRead > 0)
                        loadProgress(totalBytes = totalBytes + bytesRead);
                }
                if (bb.length() > 0) {
                    // No line separator at end of file.
                    appendLine(decodeLine(bb));
                } else {
                    // If there is a line separator at the end of the file, we
                    // need to append an empty line so the line separator will
                    // get written out when the file is saved.
                    appendLine("");
                }
            }
            if (guessed && !undecided && file != null && !loadEncoding.equals(file.getEncoding()))
                // The bytes overruled the remembered guess, or decided what
                // was undecided: remember what the file is, as a guess again.
                file.setEncoding(loadEncoding, true);
            isLoaded = true;
        }
        catch (IOException | RuntimeException e) {
            Log.error(e);
        }
        loadFinished(isLoaded);
    }

    // Whether the encoding is still to be decided by the first line that is
    // not ASCII, the lines before it reading the same in any.
    private boolean undecided;

    // Whether the encoding was detected rather than asked for, and so may be
    // taken back.
    private boolean guessed;

    // Whether the file began with a UTF-8 byte order mark, to keep on save.
    private boolean utf8ByteOrderMark;

    private final CharsetDecoder utf8Decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);

    private String decodeLine(ByteBuffer bb) throws UnsupportedEncodingException {
        final byte[] bytes = bb.getBytes();
        final int length = bb.length();
        if (undecided) {
            final String found = EncodingDetector.classify(bytes, 0, length, false);
            if (found != null) {
                loadEncoding = found;
                undecided = false;
            }
        }
        if (guessed && !undecided && Charset.forName(loadEncoding).equals(StandardCharsets.UTF_8)) {
            try {
                return utf8Decoder.reset().decode(java.nio.ByteBuffer.wrap(bytes, 0, length)).toString();
            }
            catch (CharacterCodingException e) {
                notUtf8(bytes, length);
            }
        }
        return new String(bytes, 0, length, loadEncoding);
    }

    // A line that is not UTF-8 in a file taken to be: rather than lose its
    // bytes to U+FFFD, the file is an 8-bit encoding after all, as the line
    // says. The lines before were well-formed UTF-8, so their bytes, and
    // what they are in the new encoding, are had again exactly.
    private void notUtf8(byte[] bytes, int length) throws UnsupportedEncodingException {
        final String encoding = EncodingDetector.classify(bytes, 0, length, false);
        int lines = 0;
        for (Line line = getFirstLine(); line != null; line = line.next()) {
            line.setText(new String(line.getText().getBytes(StandardCharsets.UTF_8), encoding));
            ++lines;
        }
        loadEncoding = encoding;
        guessed = false;
        if (file != null)
            file.setEncoding(encoding, true);
        final String message = (file != null ? file.getName() : "File") + " is not UTF-8 at line " + (lines + 1)
                + ": read as " + encoding;
        Log.warn(message);
        SwingUtilities.invokeLater(() -> {
            final Editor editor = Editor.currentEditor();
            if (editor != null)
                editor.status(message);
        });
    }

    public final Line getLastLine() {
        return lastLine;
    }

    public final void setLastLine(Line line) {
        lastLine = line;
    }

    protected void appendLine(Line line) {
        line.setPrevious(lastLine);
        if (lastLine != null)
            lastLine.setNext(line);
        lastLine = line;
        if (getFirstLine() == null)
            setFirstLine(line);
    }

    public void appendLine(String s) {
        appendLine(new TextLine(s));
    }

    public void append(String s) {
        int begin = 0;
        int end = 0;
        boolean skipLF = false;
        final int limit = s.length();
        for (int i = 0; i < limit; i++) {
            switch (s.charAt(i)) {
                case '\r':
                    appendLine(s.substring(begin, end));
                    ++end;
                    begin = end;
                    skipLF = true;
                    break;
                case '\n':
                    if (skipLF) {
                        ++begin;
                        ++end;
                        skipLF = false;
                    } else {
                        appendLine(s.substring(begin, end));
                        ++end;
                        begin = end;
                    }
                    break;
                default:
                    skipLF = false;
                    ++end;
            }
        }
        if (begin < end)
            appendLine(s.substring(begin, end));
    }

    private void appendBinaryLine(int start, byte[] bytes, int numBytes) {
        appendLine(new BinaryLine(start, bytes, numBytes));
    }

    // Overridden by Buffer.renumber().
    public void renumber() {
        for (Line line = getFirstLine(); line != null; line = line.next())
            line.setLineNumber(lineCount++);
    }

    public void writeBuffer() throws SaveException {
        writeBuffer(true);
    }

    // With backup false the old version is not copied: auto saves do not
    // churn the backup.
    public void writeBuffer(boolean backup) throws SaveException {
        if (file.isFile() && !file.canWrite()) {
            Log.error("writeFile: file is not writable: " + file);
            throw new SaveException(file, file.canonicalPath() + " is not writable");
        }
        if (Platform.isPlatformWindows()) {
            // writeTemporaryFile() throws a SaveException if an error occurs.
            File tempFile = writeTemporaryFile();
            if (!makePatchFile()) {
                if (backup && !Utilities.makeBackup(file, false)) {
                    Log.error("backup failed");
                    throw new SaveException(file, "Unable to write backup file for " + file.canonicalPath());
                }
            }
            if (!Utilities.deleteRename(tempFile, file)) {
                Log.error("unable to rename " + tempFile.canonicalPath() + " to " + file.canonicalPath());
                throw new SaveException(file, "Unable to rename temporary file");
            }
        } else {
            // Save in place on Unix to preserve permissions and ownership of
            // file. Keep original (instead of renaming it) when making backup.
            if (!makePatchFile()) {
                if (backup && !Utilities.makeBackup(file, true)) {
                    Log.error("backup failed");
                    throw new SaveException(file, "Unable to write backup file for ".concat(file.canonicalPath()));
                }
            }
            // Write directly to original file.
            if (!writeFile(file)) {
                Log.error("writeFile failed");
                throw new SaveException(file, "Unable to write ".concat(file.canonicalPath()));
            }
        }
    }

    // Returns true if patch file was created successfully.
    private final boolean makePatchFile() {
        if (file.isFile()) {
            File patchFile = getPatchFile();
            if (patchFile != null) {
                if (!patchFile.isFile())
                    return Utilities.copyFile(file, patchFile);
            }
        }
        return false;
    }

    // Returns null if "patchmode" preference is not set.
    // Public for DiffMode.diff().
    public final File getPatchFile() {
        String suffix;
        if (this instanceof Buffer buffer)
            suffix = buffer.getStringProperty(Property.PATCH_MODE);
        else if (mode != null)
            suffix = mode.getStringProperty(Property.PATCH_MODE);
        else {
            suffix = Editor.preferences().getStringProperty(Property.PATCH_MODE);
        }
        if (suffix != null) {
            suffix = suffix.trim();
            if (suffix.length() > 0) {
                if (suffix.charAt(0) != '.')
                    suffix = ".".concat(suffix);
                return File.getInstance(file.canonicalPath().concat(suffix));
            }
        }
        return null;
    }

    public boolean writeFile(File outputFile) {
        try (BufferedOutputStream out = new BufferedOutputStream(outputFile.getOutputStream())) {
            String encoding = outputFile.getEncoding();
            if (encoding == null)
                encoding = getSaveEncoding();
            write(out, encoding);
            out.flush();
            return true;
        }
        catch (IOException e) {
            Log.error(e);
            return false;
        }
    }

    /**
     * Writes the text to out in encoding as a save does: a byte order mark
     * if it has one, and the line separator between lines. The caller holds
     * the lock it needs.
     */
    public void write(OutputStream out, String encoding) throws IOException {
        if (lineSeparator == null)
            lineSeparator = System.getProperty("line.separator");
        Line line = getFirstLine();
        if (line == null)
            return;
        final byte[] byteOrderMark = getByteOrderMark(encoding);
        if (byteOrderMark != null)
            out.write(byteOrderMark);
        out.write(line.getBytes(encoding));
        line = line.next();
        final byte[] sepBytes = getSeparatorBytes(encoding);
        while (line != null) {
            out.write(sepBytes);
            out.write(line.getBytes(encoding));
            line = line.next();
        }
    }

    public String getSaveEncoding() {
        String encoding = file == null ? null : file.getEncoding();
        if (encoding == null) {
            encoding = loadEncoding;
            if (encoding == null)
                encoding = Editor.preferences().getStringProperty(Property.DEFAULT_ENCODING);
        }
        if (encoding == null)
            Debug.bug();
        return encoding;
    }

    byte[] getByteOrderMark(String encoding) throws UnsupportedEncodingException {
        if (utf8ByteOrderMark && Charset.forName(encoding).equals(StandardCharsets.UTF_8))
            return new byte[] { (byte) 0xef, (byte) 0xbb, (byte) 0xbf };
        byte[] bytes = "test".getBytes(encoding);
        if ((bytes[0] == (byte) 0xfe && bytes[1] == (byte) 0xff)
                || (bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xfe)) {
            byte[] byteOrderMark = new byte[2];
            byteOrderMark[0] = bytes[0];
            byteOrderMark[1] = bytes[1];
            return byteOrderMark;
        }
        return null;
    }

    byte[] getSeparatorBytes(String encoding) throws UnsupportedEncodingException {
        byte[] bytes = lineSeparator.getBytes(encoding);
        if (bytes.length > 2) {
            if ((bytes[0] == (byte) 0xfe && bytes[1] == (byte) 0xff)
                    || (bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xfe)) {
                byte[] sepBytes = new byte[bytes.length - 2];
                System.arraycopy(bytes, 2, sepBytes, 0, sepBytes.length);
                return sepBytes;
            }
        }
        return bytes;
    }

    /*package*/ synchronized void _empty() {
        Line line = getFirstLine();
        while (line != null) {
            Line nextLine = line.next();
            line.setPrevious(null);
            line.setNext(null);
            line = nextLine;
        }
        setFirstLine(null);
        lastLine = null;
        isLoaded = false;
    }

    protected void loadProgress(int totalBytesRead) {
        // Default behavior is to do nothing.
    }

    protected void loadFinished(boolean success) {
        // Default behavior is to do nothing.
    }

    private void loadBinary(InputStream istream) {
        byte[] array = readAllBytes(istream);
        if (array != null) {
            for (int start = 0; start < array.length; start += 16) {
                int bytesLeft = array.length - start;
                int count = bytesLeft >= 16 ? 16 : bytesLeft;
                appendBinaryLine(start, array, count);
            }
            isLoaded = true;
        }
        loadFinished(isLoaded);
    }

    private byte[] readAllBytes(InputStream in) {
        final int chunkSize = 0x8000;
        byte[] array = null;
        int totalBytes = 0;
        byte[] chunk = new byte[chunkSize];
        int bytesRead;
        try {
            while ((bytesRead = in.read(chunk, 0, chunk.length)) > 0) {
                if (array == null) {
                    array = new byte[bytesRead];
                    System.arraycopy(chunk, 0, array, 0, bytesRead);
                } else {
                    // Allocate new array big enough to hold all the bytes.
                    byte[] newArray = new byte[totalBytes + bytesRead];

                    // Copy old array into new array.
                    if (totalBytes > 0)
                        System.arraycopy(array, 0, newArray, 0, totalBytes);

                    // Append current chunk.
                    System.arraycopy(chunk, 0, newArray, totalBytes, bytesRead);

                    array = newArray;
                }
                totalBytes += bytesRead;
                Debug.assertTrue(array.length == totalBytes);
            }
        }
        catch (IOException e) {
            Log.error(e);
            array = null;
        }
        return array;
    }

    private File writeTemporaryFile() throws SaveException {
        boolean succeeded = false;
        // First try to write out a temporary file in the current directory.
        File tempFile = Utilities.getTempFile(file.getParent());
        if (tempFile != null)
            succeeded = writeFile(tempFile);
        if (!succeeded) {
            // We were not able to write out the temporary file in the current
            // directory, possibly because the current directory is not
            // writable. Try again using j's temp directory.
            tempFile = Utilities.getTempFile();
            if (tempFile != null)
                succeeded = writeFile(tempFile);
        }
        if (!succeeded) {
            throw new SaveException(file, "Unable to write temporary file for ".concat(file.canonicalPath()));
        }
        return tempFile;
    }
}
