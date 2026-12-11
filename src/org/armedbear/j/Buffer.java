/*
 * Buffer.java
 *
 * Copyright (C) 1998-2007 Peter Graves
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

import java.awt.Cursor;
import java.awt.datatransfer.Transferable;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.ref.SoftReference;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.undo.CannotRedoException;
import javax.swing.undo.CannotUndoException;
import javax.swing.undo.CompoundEdit;
import javax.swing.undo.UndoableEdit;
import org.armedbear.j.extension.Extensions;
import org.armedbear.j.mode.dir.DirectoryBuffer;
import org.armedbear.j.mode.dir.DirectoryTree;
import org.armedbear.j.mode.image.ImageBuffer;
import org.armedbear.j.mode.image.ImageLine;
import org.armedbear.j.mode.text.PlainTextMode;
import org.armedbear.j.mode.web.WebBuffer;
import org.armedbear.j.util.Background;
import org.armedbear.j.util.FastStringReader;
import org.armedbear.j.util.Icons;
import org.armedbear.j.util.Utilities;
import org.armedbear.j.vcs.VersionControl;
import org.armedbear.j.vcs.VersionControlEntry;
import org.armedbear.j.vcs.blame.Blame;
import org.armedbear.j.vcs.conflicts.Conflicts;
import org.armedbear.j.vcs.signs.ChangelistMenu;
import org.armedbear.j.vcs.signs.SignsUpdater;

public class Buffer extends SystemBuffer {
    /** What a drag from pos carries, or null for the buffer's text. */
    public Transferable dragAt(Editor editor, Position pos) {
        return null;
    }

    /** Ends a drag from this buffer. */
    public void dragFinished(Editor editor) {}

    /** Whether t may be dropped at pos. */
    public boolean canDropAt(Editor editor, Position pos, Transferable t) {
        return false;
    }

    /** Drops t at pos. */
    public boolean dropAt(Editor editor, Position pos, Transferable t) {
        return false;
    }

    /** What a drop of t at pos would do, said as it is dragged there; null for nothing to say. */
    public String dropHint(Editor editor, Position pos, Transferable t) {
        return null;
    }

    private static int untitledCount;

    protected boolean isUntitled;

    private volatile Formatter formatter;
    private final Object formatterLifecycle = new Object();
    private volatile long formatterGeneration;
    private Supplier<? extends Formatter> formatterFactory;

    protected String title;

    private volatile boolean needsParsing;

    boolean needsRenumbering;

    public final boolean needsRenumbering() {
        return needsRenumbering;
    }

    public final void needsRenumbering(boolean b) {
        needsRenumbering = b;
    }

    private int visibleLineCount;

    protected boolean supportsUndo = true;

    public final boolean supportsUndo() {
        return supportsUndo;
    }

    private volatile int modCount;
    private final java.util.concurrent.atomic.AtomicLong textRevision = new java.util.concurrent.atomic.AtomicLong();
    private int saveModCount; // Value of modCount when last saved.

    // Autosave.
    protected boolean autosaveEnabled;
    private File autosaveFile;
    private volatile int autosaveModCount; // Value of modCount when last autosaved.

    private File cache;
    private String listing;

    public final String getListing() {
        return listing;
    }

    public final void setListing(String s) {
        this.listing = s;
    }

    private View lastView;

    private boolean backedUp = false; // Ignored for local buffers.

    private int fileType = FILETYPE_UNKNOWN;

    private Compression compression;

    public final Compression getCompression() {
        return compression;
    }

    public final void setCompression(Compression compression) {
        this.compression = compression;
    }

    protected PropertyList properties = new PropertyList();

    private BackgroundProcess backgroundProcess;

    private final Semaphore mutex = new Semaphore(1);
    private final ReentrantReadWriteLock rwlock = new ReentrantReadWriteLock();

    private boolean isNewFile;

    protected Buffer parentBuffer;

    public final Buffer getParentBuffer() {
        return parentBuffer;
    }

    public final void setParentBuffer(Buffer b) {
        this.parentBuffer = b;
    }

    private Position mark;

    public final Position getMark() {
        return mark;
    }

    public final void setMark(Position pos) {
        mark = pos;
    }

    public boolean isPrimary() {
        return true;
    }

    public boolean isSecondary() {
        return false;
    }

    /** The share of the frame's height the panel takes while showing this buffer. */
    public double panelShare() {
        return 0.35;
    }

    public boolean isPaired() {
        return isSecondary() || getSecondary() != null;
    }

    public boolean isPairedTo(Buffer other) {
        return other.equals(getPrimary()) || other.equals(getSecondary());
    }

    public Buffer getPrimary() {
        return null;
    }

    public Buffer getSecondary() {
        return null;
    }

    /**
     * Whether this buffer, shown as a pair's second half, goes beside its
     * primary rather than under it, as a search preview is a side pane.
     */
    public boolean secondaryVertical() {
        return false;
    }

    /**
     * Whether the search's matches are marked on this buffer's scroll bar.
     * A listing of the matches marks every line there: the marks say
     * nothing, so a listing turns them off.
     */
    public boolean showsSearchScrollMarks() {
        return true;
    }

    /**
     * Whether this buffer's window has no location bar, as a side pane of
     * another buffer's has nothing of its own to name.
     */
    public boolean hidesLocationBar() {
        return false;
    }

    /**
     * The buffers shown as part of this one, listed under it in the buffer
     * list: a pair's second half, or a frame view's own buffers. Each is
     * not primary, and its getPrimary is this.
     */
    public List<Buffer> getChildren() {
        final Buffer secondary = getSecondary();
        return secondary == null ? List.of() : List.of(secondary);
    }

    /** The frame view this buffer is shown in, itself or the one it is part of; null for none. */
    public FrameView getFrameView() {
        return null;
    }

    public float getSplit() {
        return 0.5F;
    }

    public void promote() {}

    public final boolean isNewFile() {
        return isNewFile;
    }

    private final void setNewFile(boolean b) {
        isNewFile = b;
    }

    protected Buffer() {
        // Add new buffer to global buffer list.
        Editor.getBufferList().add(this);
    }

    // Called only by BufferCommands.newBuffer().
    public Buffer(int i /*ignored*/) {
        this();
        Debug.assertTrue(Editor.getBufferList().contains(this));
        initializeUndo();
        type = TYPE_NORMAL;
        isUntitled = true;
        ++untitledCount;
        String name = "Untitled-" + untitledCount;
        File directory = Editor.currentEditor().getCurrentDirectory();
        if (directory == null || directory.isRemote())
            directory = Directories.getUserHomeDirectory();
        setFile(File.getInstance(directory, name));
        autosaveEnabled = true;
        lineSeparator = System.getProperty("line.separator");
        mode = PlainTextMode.getMode();
        setFormatter(mode.getFormatter(this));
        setNewFile(true);
        try {
            lockWrite();
        }
        catch (InterruptedException e) {
            Log.debug(e);
            return; // Shouldn't happen.
        }
        try {
            appendLine("");
            renumber();
            setLoaded(true);
        }
        finally {
            unlockWrite();
        }
    }

    public Buffer(File file) {
        this();
        Debug.assertTrue(Editor.getBufferList().contains(this));
        initializeUndo();
        setFile(file);
        type = TYPE_NORMAL;
        autosaveEnabled = true;
    }

    public static Buffer createBuffer(File file) {
        if (file instanceof FtpFile ftpFile) {
            FtpSession session = FtpSession.getSession(ftpFile);
            if (session == null)
                return null;
            return new RemoteBuffer(ftpFile, session);
        }
        if (file instanceof HttpFile) {
            if (Editor.getModeList().modeAccepts(IMAGE_MODE, file.getName()))
                return new RemoteBuffer(file);
            if (Editor.preferences().getBooleanProperty(Property.ENABLE_WEB)) {
                int modeId = Editor.getModeList().getModeIdForFileName(file.getName());
                if (modeId < 0 || modeId == HTML_MODE)
                    return WebBuffer.createWebBuffer(file, null, null);
            }
            return new RemoteBuffer(file);
        }
        if (file instanceof SshFile sshFile) {
            RemoteSession session = SshSession.getSession(sshFile);
            if (session == null)
                return null;
            if (!session.isLocked()) {
                Debug.bug();
                return null;
            }
            session.checkLogin();
            if (sshFile.getUserName() == null) {
                Debug.bug();
                sshFile.setUserName(session.getUserName());
            }
            if (!sshFile.getUserName().equals(session.getUserName())) {
                Debug.bug();
                session.unlock();
                return null;
            }
            session.unlock();
            return new RemoteBuffer(file);
        }
        if (file != null) {
            Buffer managed = Extensions.createBuffer(file);
            if (managed != null)
                return managed;
        }
        // Local file.
        return createBuffer(file, null, null);
    }

    protected static Buffer createBuffer(File file, File cache, String listing) {
        Compression compression = null;
        int fileType = Utilities.getFileType(cache != null ? cache : file);
        if (fileType == FILETYPE_GZIP) {
            // If we're looking at a remote file, gunzip the cached copy
            // of it; otherwise, gunzip the file itself into the cache.
            File uncompressed = cacheGZIP(cache != null ? cache : file);
            if (uncompressed != null) {
                cache = uncompressed;
                fileType = Utilities.getFileType(cache);
                compression = new Compression(COMPRESSION_GZIP);
            } else
                fileType = FILETYPE_BINARY; // Something went wrong.
        }
        if (fileType == FILETYPE_JPEG || file != null && Editor.getModeList().modeAccepts(IMAGE_MODE, file.getName())) {
            Buffer buffer = ImageBuffer.createImageBuffer(file, cache, listing);
            if (buffer != null) {
                buffer.setFileType(fileType);
                return buffer;
            }
        }
        // Normal case.
        Buffer buffer = new Buffer(file);
        Debug.assertTrue(Editor.getBufferList().contains(buffer));
        buffer.setFileType(fileType);
        buffer.setCache(cache);
        buffer.setListing(listing);
        buffer.setCompression(compression);
        if (file != null && file.isLocal() && !file.isFile())
            buffer.setNewFile(true);
        return buffer;
    }

    // For Session.createBuffers().
    public static Buffer precreateBuffer(File file) {
        if (file == null) {
            Debug.bug();
            return null;
        }
        if (file.isRemote()) {
            Debug.bug();
            return null;
        }
        Buffer managed = Extensions.createBuffer(file);
        if (managed != null)
            return managed;
        // Normal case.
        return new Buffer(file);
    }

    private boolean initialized;

    public synchronized boolean initialized() {
        return initialized;
    }

    public synchronized void setInitialized(boolean b) {
        initialized = b;
    }

    public synchronized void initialize() {
        Debug.assertTrue(!initialized);
        final File file = getFile();
        if (fileType == FILETYPE_UNKNOWN) {
            fileType = Utilities.getFileType(cache != null ? cache : file);
            if (fileType == FILETYPE_GZIP) {
                // If we're looking at a remote file, gunzip the cached copy
                // of it; otherwise, gunzip the file itself into the cache.
                File uncompressed = cacheGZIP(cache != null ? cache : file);
                if (uncompressed != null) {
                    cache = uncompressed;
                    fileType = Utilities.getFileType(cache);
                    compression = new Compression(COMPRESSION_GZIP);
                } else
                    fileType = FILETYPE_BINARY; // Something went wrong.
            }
        }
        mode = getDefaultMode(); // should use cache file?
        setFormatter(mode.getFormatter(this));
        if (fileType == FILETYPE_ZIP) {
            supportsUndo = false;
            type = TYPE_ARCHIVE;
            readOnly = true;
        } else if (fileType == FILETYPE_BINARY) {
            readOnly = true;
        } else if (file != null) {
            FileHistoryEntry entry = FileHistory.getFileHistory().findEntry(file.netPath());
            if (entry != null) {
                // Set encoding.
                final String encoding = entry.getEncoding();
                if (encoding != null && Utilities.isSupportedEncoding(encoding))
                    file.setEncoding(encoding, entry.getEncodingGuessed());
                // Set mode.
                mode = Editor.getModeList().getModeFromModeName(entry.getMode());
                if (mode == null)
                    mode = Editor.getModeList().getMode(PLAIN_TEXT_MODE);
                else if (mode.getId() == BINARY_MODE)
                    readOnly = true;
                setFormatter(mode.getFormatter(this));
                // Properties from FileHistoryEntry override defaults set by
                // mode.
                properties.putAll(entry.getProperties());
            }
        }
        if (file != null) {
            if (file.getProtocol() == File.PROTOCOL_HTTP || file.getProtocol() == File.PROTOCOL_HTTPS)
                readOnly = true;
        }
        initialized = true;
    }

    public Mode getDefaultMode() {
        final File file = cache != null ? cache : getFile();
        final ModeList modeList = Editor.getModeList();
        switch (fileType) {
            case FILETYPE_XML:
                return modeList.getMode(XML_MODE);
            case FILETYPE_SHELLSCRIPT: {
                Mode m = grovelModeFromFile(file);
                if (m != null)
                    return m;
                return modeList.getMode(SHELL_SCRIPT_MODE);
            }
            case FILETYPE_PERL:
                return modeList.getMode(PERL_MODE);
            case FILETYPE_PHP:
                return modeList.getMode(PHP_MODE);
            case FILETYPE_ZIP:
                return modeList.getMode(ARCHIVE_MODE);
            case FILETYPE_GZIP:
            case FILETYPE_BINARY:
                return modeList.getMode(BINARY_MODE);
            case FILETYPE_JPEG:
                return modeList.getMode(IMAGE_MODE);
            case FILETYPE_TEXT:
            default: {
                Mode m = grovelModeFromFile(file);
                if (m == null) {
                    if (compression != null && compression.getType() == COMPRESSION_ZIP) {
                        String entryName = compression.getEntryName();
                        if (entryName != null)
                            m = getModeForFileName(entryName);
                    } else if (file != null) {
                        m = getModeForFileName(file.getName());
                        if (m == null && Editor.preferences().isThemeFile(file))
                            m = modeList.getMode(PROPERTIES_MODE);
                    }
                    if (m != null && m.getId() == IMAGE_MODE) {
                        if (fileType == FILETYPE_TEXT)
                            m = modeList.getMode(PLAIN_TEXT_MODE);
                        else
                            m = modeList.getMode(BINARY_MODE);
                    } else if (m == null) {
                        if (file != null) {
                            if (file.getProtocol() == File.PROTOCOL_HTTP || file.getProtocol() == File.PROTOCOL_HTTPS)
                                m = modeList.getMode(HTML_MODE);
                        }
                        if (m == null)
                            m = modeList.getMode(PLAIN_TEXT_MODE);
                    }
                }
                return m;
            }
        }
    }

    private static final Mode grovelModeFromFile(File file) {
        if (file == null)
            return null;
        if (!file.isLocal())
            return null;
        if (!file.isFile())
            return null;
        Mode mode = null;
        try {
            BufferedReader reader =
                    new BufferedReader(new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8));
            String s = reader.readLine();
            if (s != null) {
                mode = grovelModeFromString(s);
                if (mode == null && s.startsWith("#!")) {
                    // Consider second line too.
                    s = reader.readLine();
                    if (s != null)
                        mode = grovelModeFromString(s);
                }
            }
            reader.close();
        }
        catch (IOException e) {
            Log.error(e);
        }
        return mode;
    }

    private static final Mode grovelModeFromString(String s) {
        if (s != null) {
            int begin = s.indexOf("-*-");
            if (begin >= 0) {
                s = s.substring(begin + 3);
                int end = s.indexOf("-*-");
                if (end >= 0) {
                    s = s.substring(0, end).trim().toLowerCase(Locale.ROOT);
                    int index = s.indexOf("mode:");
                    String modeName;
                    if (index < 0) {
                        // "-*- Lisp -*-"
                        modeName = s;
                    } else {
                        // "-*- Mode: LISP; Syntax: ANSI-Common-Lisp; Base: 10 -*-"
                        s = s.substring(5).trim();
                        for (end = 0; end < s.length(); end++) {
                            char c = s.charAt(end);
                            if (c == ' ' || c == '\t' || c == ';')
                                break;
                        }
                        modeName = s.substring(0, end);
                    }
                    return Editor.getModeList().getModeFromModeName(modeName);
                }
            }
        }
        return null;
    }

    // Locking.
    public final boolean isInUse() {
        return mutex.availablePermits() == 0;
    }

    public void acquire() throws InterruptedException {
        mutex.acquire();
    }

    /** Any thread may release: background loads unlock what the UI locked. */
    public void release() {
        synchronized (mutex) {
            if (isInUse())
                mutex.release();
            else
                Debug.bug("Buffer.release() not locked");
        }
    }

    public boolean attempt() throws InterruptedException {
        return attempt(0);
    }

    public boolean attempt(long msecs) throws InterruptedException {
        return mutex.tryAcquire(msecs, TimeUnit.MILLISECONDS);
    }

    public final boolean isLocked() {
        return isInUse();
    }

    public boolean lock() {
        return mutex.tryAcquire();
    }

    public void unlock() {
        release();
    }

    /** Throws only if interrupted while waiting, so a pending interrupt doesn't block edits. */
    public final void lockRead() throws InterruptedException {
        if (!rwlock.readLock().tryLock())
            rwlock.readLock().lockInterruptibly();
    }

    public final void unlockRead() {
        rwlock.readLock().unlock();
    }

    /** Like {@link #lockRead}. */
    public final void lockWrite() throws InterruptedException {
        if (!rwlock.writeLock().tryLock())
            rwlock.writeLock().lockInterruptibly();
    }

    public final void unlockWrite() {
        rwlock.writeLock().unlock();
    }

    /** True if the current thread holds the write lock. */
    public final boolean isWriteLocked() {
        return rwlock.isWriteLockedByCurrentThread();
    }

    /**
     * Runs an edit under the write lock, which changing a line's text,
     * modified() and undo all expect. The lock is reentrant, so an edit
     * that calls another is fine. False, and nothing run, if interrupted.
     */
    public final boolean withWriteLock(Runnable edit) {
        try {
            lockWrite();
        }
        catch (InterruptedException e) {
            Log.error(e);
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            edit.run();
        }
        finally {
            unlockWrite();
        }
        return true;
    }

    /** Like {@link #withWriteLock}, for reading. Allowed while holding the write lock. */
    public final boolean withReadLock(Runnable read) {
        try {
            lockRead();
        }
        catch (InterruptedException e) {
            Log.error(e);
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            read.run();
        }
        finally {
            unlockRead();
        }
        return true;
    }

    public boolean isVisible() {
        for (Editor ed : Editor.getEditorList())
            if (ed.getBuffer() == this)
                return true;

        return false;
    }

    public void setWaitCursor() {
        for (Editor ed : Editor.getEditorList()) {
            if (ed.getBuffer() == this)
                ed.setWaitCursor();
        }
    }

    public void setDefaultCursor() {
        for (Editor ed : Editor.getEditorList()) {
            if (ed.getBuffer() == this)
                ed.setDefaultCursor();
        }
    }

    public final PropertyList getProperties() {
        return properties;
    }

    public final void setCache(File file) {
        cache = file;
    }

    public final File getCache() {
        return cache;
    }

    /**
     * The link at pos (Mode.getLinkAt). A buffer with links of its own, as
     * a documentation buffer's symbols, adds them.
     */
    public TextLink getLinkAt(Editor editor, Position pos) {
        return getMode().getLinkAt(editor, pos);
    }

    /** Follows a target of this buffer's own kind; false leaves it to FollowLink. */
    public boolean follow(Editor editor, String target) {
        return false;
    }

    public final Formatter getFormatter() {
        return formatter;
    }

    public final void setFormatter(Formatter formatter) {
        installFormatter(formatter, null);
    }

    /** Preserve constructor context for custom formatting when a closed buffer is relinked. */
    public final void setFormatterFactory(Supplier<? extends Formatter> factory) {
        installFormatter(factory.get(), factory);
    }

    private void installFormatter(Formatter formatter, Supplier<? extends Formatter> factory) {
        final Formatter previous;
        synchronized (formatterLifecycle) {
            if (this.formatter == formatter)
                return;
            previous = this.formatter;
            if (formatter != null)
                formatterFactory = factory;
            ++formatterGeneration;
            this.formatter = formatter;
            invalidateTags();
            delimiterDepths = null;
            needsParsing = formatter != null;
        }
        // Resource callbacks run outside the installation lock.
        if (previous != null)
            previous.dispose();
    }

    public final long getFormatterGeneration() {
        return formatterGeneration;
    }

    /**
     * Commits only for the current owner. Hold the text lock and any monitor
     * the callback needs before entering; the callback must not acquire new locks.
     */
    public final <T> T publishForFormatter(Formatter expected, long generation, Supplier<T> publication) {
        synchronized (formatterLifecycle) {
            if (expected == null || formatter != expected || formatterGeneration != generation)
                return null;
            return publication.get();
        }
    }

    private volatile DelimiterDepths delimiterDepths;

    /** How deeply its delimiters nest, for rainbowDelimiters. */
    public final synchronized DelimiterDepths getDelimiterDepths() {
        if (delimiterDepths == null)
            delimiterDepths = new DelimiterDepths(this);
        return delimiterDepths;
    }

    public boolean isReadOnly() {
        return readOnly || forceReadOnly;
    }

    /**
     * Whether the transient close shortcuts ({@code q}, Escape) close this
     * buffer. Transient buffers — help, output, results — close on those
     * keys. A protected interactive buffer the user types into overrides
     * this to stay open, so a {@code q} in the input or an Escape does not
     * kill the session.
     */
    public boolean closesOnTransientShortcuts() {
        return isTransient();
    }

    /**
     * The buffer-owned edit-boundary policy consulted by the core mutation
     * coordinators before any partial edit or undo record. Ordinary buffers
     * return {@link EditInputPolicy#ORDINARY}; a protected buffer such as an
     * interactive REPL confines edits to its live input area and switches it
     * between code and raw-stdin behavior. The returned policy must be a
     * stable, thread-safe snapshot of the current input state.
     */
    public EditInputPolicy getEditInputPolicy() {
        return EditInputPolicy.ORDINARY;
    }

    /**
     * The caret shape this buffer wants, or null for the input handler's.
     * A buffer that drives its own cursor (a game board, say) can ask for
     * a block caret without installing an InputHandler.
     */
    public InputHandler.CaretShape getCaretShape() {
        return null;
    }

    private boolean busy;

    public synchronized final boolean isBusy() {
        return busy;
    }

    public synchronized final void setBusy(boolean b) {
        busy = b;
    }

    public final BackgroundProcess getBackgroundProcess() {
        return backgroundProcess;
    }

    public final void setBackgroundProcess(BackgroundProcess backgroundProcess) {
        this.backgroundProcess = backgroundProcess;
    }

    public File getCurrentDirectory() {
        return getFile() != null ? getFile().getParentFile() : Directories.getUserHomeDirectory();
    }

    // Subclasses should override this method if appropriate!
    public File getCompletionDirectory() {
        final File file = getFile();
        if (file != null) {
            if (file.isLocal() || file instanceof SshFile)
                return file.isDirectory() ? file : file.getParentFile();
        }
        return Directories.getUserHomeDirectory();
    }

    public View getInitialView() {
        View view = new View();
        view.setDot(getInitialDotPos());
        return view;
    }

    private int initialLineNumber;
    private int initialOffset;

    public Position getInitialDotPos() {
        Line line = getLine(initialLineNumber);
        if (line == null) {
            line = getFirstLine();
            return line != null ? new Position(line, 0) : null;
        }
        return new Position(line, Math.min(initialOffset, line.length()));
    }

    public void setInitialDotPos(int lineNumber, int offset) {
        initialLineNumber = lineNumber;
        initialOffset = offset;
    }

    private long lastActivated;

    public final long getLastActivated() {
        return lastActivated;
    }

    public final void setLastActivated(long l) {
        lastActivated = l;
    }

    public final int getLineCount() {
        return lineCount;
    }

    public final int getModCount() {
        return modCount;
    }

    /** Identifies text snapshots; unlike modCount it is never restored by undo or save. */
    public final long getTextRevision() {
        return textRevision.get();
    }

    private record ProvisionalDelimiter(Line line, int offset, long revision) {}
    private volatile ProvisionalDelimiter provisionalDelimiter;

    final boolean hasProvisionalDelimiter() {
        return provisionalDelimiter != null;
    }

    public final long provisionalDelimiterRevision() {
        ProvisionalDelimiter typed = provisionalDelimiter;
        return typed == null ? -1 : typed.revision();
    }

    final void rememberProvisionalDelimiter(Position after) {
        provisionalDelimiter = new ProvisionalDelimiter(after.getLine(), after.getOffset(), getTextRevision());
    }

    public final boolean isAfterProvisionalDelimiter(Position position) {
        ProvisionalDelimiter typed = provisionalDelimiter;
        return typed != null && position != null && position.getLine() == typed.line()
                && position.getOffset() == typed.offset() && getTextRevision() == typed.revision();
    }

    final void clearProvisionalDelimiter() {
        provisionalDelimiter = null;
    }

    /** End an input action, without clearing a delimiter inserted by that action. */
    public final void clearProvisionalDelimiterAtRevision(long revision) {
        ProvisionalDelimiter typed = provisionalDelimiter;
        if (typed != null && typed.revision() == revision)
            clearProvisionalDelimiter();
    }

    final void clearProvisionalDelimiterIfMoved(Position position) {
        if (provisionalDelimiter != null && !isAfterProvisionalDelimiter(position))
            clearProvisionalDelimiter();
    }

    public final synchronized void setModCount(int count) {
        if (count != modCount) {
            modCount = count;
            srText = null;
        }
    }

    public final synchronized void incrementModCount() {
        ++modCount;
        srText = null;
    }

    // Bumped when the mode's folds change with no edit, as a log's runs do as its pages are read.
    private volatile int foldVersion;

    /**
     * The mode's folds changed, or lines were hidden or shown, though the
     * text didn't: the gutter's markers are asked for again.
     */
    public final void foldsChanged() {
        ++foldVersion;
    }

    public final int getFoldVersion() {
        return foldVersion;
    }

    public final void setModCountWhenLastSaved(int count) {
        autosaveModCount = count;
    }

    public KeyMap getKeyMapForMode() {
        // Should never return null.
        return mode.getKeyMap(this);
    }

    /** Its mode's modal key map, vim's normal mode's. */
    public KeyMap getModalKeyMapForMode() {
        return mode.getModalKeyMap(this);
    }

    /** The keys it takes in vim's visual mode, its mode's; null for none. */
    public KeyMap getVisualKeyMapForMode() {
        return mode.getVisualKeyMap();
    }

    /**
     * The lines changes start at, where next and previous change go, as a
     * diff's: its mode's; null for the change marks'.
     */
    public List<Line> getChangeStarts() {
        return mode.getChangeStarts(this);
    }

    /**
     * A change as the scroll bar marks it: count lines from start, 0-based,
     * or with count 0 the boundary before start.
     */
    public record ChangeSpan(Signs.Kind kind, int start, int count) {}

    /**
     * Its changes in order, when it knows them itself, as a comparison's
     * side does; null for the change marks'. The same list until they change.
     */
    public List<ChangeSpan> getChangeSpans() {
        return null;
    }

    /** The window ed on it has scrolled, by any means: a key, the wheel, the scroll bar. */
    public void scrolled(Editor ed) {}

    public final int getFileType() {
        return fileType;
    }

    private final void setFileType(int fileType) {
        this.fileType = fileType;
    }

    private static File cacheGZIP(File f) {
        try {
            File tempFile = Utilities.getTempFile();
            if (tempFile != null) {
                try (InputStream in = new GZIPInputStream(f.getInputStream());
                     OutputStream out = tempFile.getOutputStream()) {
                    byte[] buf = new byte[4096];
                    int bytesRead;
                    while ((bytesRead = in.read(buf)) > 0)
                        out.write(buf, 0, bytesRead);
                }
                return tempFile;
            }
        }
        catch (IOException e) {
            Log.error(e);
        }
        return null;
    }

    // Handles all the paperwork when we rename a buffer.
    public void changeFile(File f) {
        if (f == null)
            return;
        String newName = f.canonicalPath();
        if (newName == null)
            return;
        File oldFile = getFile();
        String oldName = oldFile != null ? oldFile.canonicalPath() : null;
        setFile(f);
        // A new file has no auto backup yet: a Save As counts as the user
        // saving it themselves.
        autoBackedUp = false;
        setCompression(null);
        type = TYPE_NORMAL;
        title = null;
        Mode oldMode = mode;
        if (oldMode == PlainTextMode.getMode()) {
            setModeFromFilename(newName);
            if (mode != oldMode) {
                // Mode has changed.
                needsParsing = true;

                // Make sure we parse the buffer before we display it.
                if (formatter != null)
                    formatter.parseBuffer();
            }
        }
        readOnly = false;
        isUntitled = false;
        if (oldName != null)
            Autosave.rename(oldName, newName);
        Editor.getBufferList().modified();
        Sidebar.setUpdateFlagInAllFrames(SIDEBAR_BUFFER_LIST_CHANGED);
        for (Editor editor : Editor.getEditorList()) {
            if (editor.getBuffer() == this) {
                editor.updateLocation();
                editor.getDisplay().repaint();
            }
        }
    }

    protected void setModeFromFilename(String filename) {
        mode = Editor.getModeList().getModeForFileName(filename);
        if (mode == null)
            mode = Editor.getModeList().getMode(PLAIN_TEXT_MODE);
        setFormatter(mode.getFormatter(this));
    }

    private static Mode getModeForFileName(String filename) {
        if (filename.endsWith(".gz"))
            filename = filename.substring(0, filename.length() - 3);

        // Strip path prefix (if any).
        // Look for '/' on both Windows and Unix (filename might be a ZipEntry name).
        int index = filename.lastIndexOf('/');
        if (index >= 0)
            filename = filename.substring(index + 1);

        // Look for '\' on Windows only.
        if (Platform.isPlatformWindows()) {
            index = filename.lastIndexOf('\\');
            if (index >= 0)
                filename = filename.substring(index + 1);
        }

        return Editor.getModeList().getModeForFileName(filename);
    }

    public final void setMode(Mode mode) {
        this.mode = mode;
        setFormatter(mode.getFormatter(this));
    }

    public void changeMode(Mode newMode) {
        final int oldModeId = mode.getId();
        if (oldModeId == DIRECTORY_MODE)
            return;
        final int newModeId = newMode.getId();
        if (newModeId != oldModeId) {
            // Must reload buffer if changing into or out of binary mode.
            boolean reloading = newModeId == BINARY_MODE || oldModeId == BINARY_MODE;
            mode = newMode;
            setFormatter(mode.getFormatter(this));
            if (reloading) {
                reload();
                if (newModeId == IMAGE_MODE)
                    return;
            }

            if (newModeId == BINARY_MODE) {
                readOnly = true;
            } else {
                final File file = getFile();
                if (file != null && !file.isRemote() && file.isFile())
                    readOnly = !file.canWrite();
            }

            formatter.parseBuffer();

            for (Editor ed : Editor.getEditorList()) {
                View view = ed.getView(this);
                // Sidebar trees retain the previous mode's hierarchy callback.
                if (view != null && !(view.getSidebarComponent() instanceof DirectoryTree))
                    view.setSidebarComponent(null);
                if (ed.getBuffer() == this) {
                    if (reloading) {
                        ed.setDot(getFirstLine(), 0);
                        ed.setMark(null);
                        ed.setTopLine(getFirstLine());
                        ed.moveCaretToDotCol();
                        ed.updateLocation();
                    }
                    ed.setUpdateFlag(REPAINT);
                    ed.updateDisplay();
                }
            }
        }
    }

    public final String getCommentStart() {
        return mode.getCommentStart();
    }

    public final String getCommentEnd() {
        return mode.getCommentEnd();
    }

    private long lastModified;

    public final long getLastModified() {
        return lastModified;
    }

    public final void setLastModified(long lastModified) {
        this.lastModified = lastModified;
    }

    protected void loadFile(File toBeLoaded) {
        try {
            int modeId = getModeId();
            if (modeId == ARCHIVE_MODE || modeId == XML_MODE)
                mode.loadFile(this, toBeLoaded);
            else {
                final String encoding = toBeLoaded.getEncoding();
                load(toBeLoaded.getInputStream(), encoding);
                if (encoding != null)
                    saveProperties(); // Remember encoding for next time.
            }
        }
        catch (IOException e) {
            Log.error(e);
        }
        // Handle zero length files.
        if (getFirstLine() == null) {
            appendLine("");
            lineSeparator = System.getProperty("line.separator");
        }
        final File file = getFile();
        if (file != null && file.getProtocol() != File.PROTOCOL_HTTP)
            lastModified = toBeLoaded.lastModified();
        renumberOriginal();
    }

    @Override
    public int load() {
        if (!isLoaded()) {
            try {
                lockWrite();
            }
            catch (InterruptedException e) {
                Log.error(e);
                return LOAD_FAILED;
            }
            try {
                final File file = getFile();
                final File toBeLoaded = cache != null ? cache : file;
                if (toBeLoaded.isFile()) {
                    Editor editor = Editor.currentEditor();
                    StringBuilder sb = new StringBuilder("Loading");
                    if (compression != null) {
                        if (compression.getType() == COMPRESSION_ZIP) {
                            String entryName = compression.getEntryName();
                            if (entryName != null) {
                                sb.append(' ');
                                sb.append(entryName);
                            }
                        }
                    } else if (file != null) {
                        sb.append(' ');
                        sb.append(file.getName());
                    }
                    sb.append("...");
                    editor.status(sb.toString());
                    Debug.assertTrue(mode != null);
                    Debug.assertTrue(toBeLoaded != null);
                    loadFile(toBeLoaded);
                    // At this point, if we loaded from a cache, lastModified will
                    // be set based on the cache file, which is not what we want
                    // in the case of a local file.
                    if (toBeLoaded == cache && file != null && !file.isRemote())
                        lastModified = file.lastModified();
                    formatter.parseBuffer();
                    checkVCS();
                    sb.append("done");
                    editor.status(sb.toString());
                } else {
                    // File doesn't exist.
                    if (getFirstLine() == null) {
                        appendLine("");
                        lineSeparator = System.getProperty("line.separator");
                    }
                    renumberOriginal();
                    setModeFromFilename(file.canonicalPath());
                    setLoaded(true);
                }
            }
            catch (OutOfMemoryError e) {
                _empty();
                throw e;
            }
            finally {
                unlockWrite();
            }
        }
        return LOAD_COMPLETED;
    }

    private void reloadSucceeded() {
        Debug.assertTrue(!rwlock.isWriteLocked());
        Debug.assertTrue(SwingUtilities.isEventDispatchThread());
        for (Editor ed : Editor.getEditorList()) {
            if (ed.getBuffer() != this)
                continue;
            View view = ed.getView(this);
            if (view != null) {
                Line dotLine = getLine(view.getDotLineNumber());
                if (dotLine == null)
                    dotLine = getFirstLine();
                if (dotLine != null) {
                    ed.setDot(dotLine, 0);
                    ed.moveCaretToDotCol();
                }
                Line topLine = getLine(view.getTopLineNumber());
                if (topLine == null)
                    topLine = dotLine;
                ed.setTopLine(topLine);
            } else {
                ed.setDot(getFirstLine(), 0);
                ed.moveCaretToDotCol();
                ed.setTopLine(getFirstLine());
            }
            ed.setUpdateFlag(REPAINT);
            ed.updateDisplay();
        }
        // The buffer is unmodified now, so we need to update its icon in the
        // buffer list(s).
        Sidebar.setUpdateFlagInAllFrames(SIDEBAR_REPAINT_BUFFER_LIST);
    }

    private void reloadFailed() {
        MessageDialog.showMessageDialog("Reload failed", "Error");
    }

    public void reload() {
        final File file = getFile();
        if (file == null)
            return;
        fileChangedAt = System.currentTimeMillis();
        switch (file.getProtocol()) {
            case File.PROTOCOL_FTP:
                reloadFtp((FtpFile) file);
                return;
            case File.PROTOCOL_HTTP:
            case File.PROTOCOL_HTTPS:
                reloadHttp((HttpFile) file);
                return;
            case File.PROTOCOL_FILE:
                if (file.isFile()) {
                    // Local file.
                    if (getModeId() == ARCHIVE_MODE) {
                        empty();
                        resetUndo();
                        mode.loadFile(this, file);
                    } else
                        reloadLocal(file);
                }
                reloadSucceeded();
                return;
            default:
                Debug.assertTrue(false);
                break;
        }
    }

    // Asynchronous.
    private void reloadFtp(FtpFile file) {
        Log.debug("reloadFtp");
        Debug.assertTrue(SwingUtilities.isEventDispatchThread());
        FtpSession session = FtpSession.getSession(file);
        final FtpLoadProcess ftpLoadProcess = new FtpLoadProcess(this, file, session);
        Runnable successRunnable = () -> {
            File newCache = ftpLoadProcess.getCache();
            if (newCache != null) {
                Log.debug("newCache != null");
                if (cache != null && cache.isFile())
                    cache.delete();
                cache = newCache;
                reloadLocal(cache);
            } else {
                // User cancelled.
                setLoaded(true);
            }
            setBusy(false);
            setDefaultCursor();
            reloadSucceeded();
        };
        ErrorRunnable errorRunnable = new ErrorRunnable("Reload failed") {
            @Override
            public void run() {
                setBusy(false);
                setDefaultCursor();
                reloadFailed();
            }
        };
        ftpLoadProcess.setProgressNotifier(new StatusBarProgressNotifier(this));
        ftpLoadProcess.setSuccessRunnable(successRunnable);
        ftpLoadProcess.setErrorRunnable(errorRunnable);
        ftpLoadProcess.start();
    }

    private void reloadHttp(HttpFile file) {
        Log.debug("reloadHttp");
        Debug.assertTrue(SwingUtilities.isEventDispatchThread());
        final HttpLoadProcess httpLoadProcess = new HttpLoadProcess(this, file);
        Runnable successRunnable = () -> {
            File newCache = httpLoadProcess.getCache();
            if (newCache != null) {
                Log.debug("newCache != null");
                if (cache != null && cache.isFile())
                    cache.delete();
                cache = newCache;
                reloadLocal(cache);
            } else {
                // User cancelled.
                setLoaded(true);
            }
            setBusy(false);
            setDefaultCursor();
            reloadSucceeded();
        };
        ErrorRunnable errorRunnable = new ErrorRunnable("Reload failed") {
            @Override
            public void run() {
                setBusy(false);
                setDefaultCursor();
                reloadFailed();
            }
        };
        httpLoadProcess.setProgressNotifier(new StatusBarProgressNotifier(this));
        httpLoadProcess.setSuccessRunnable(successRunnable);
        httpLoadProcess.setErrorRunnable(errorRunnable);
        setBusy(true);
        httpLoadProcess.start();
    }

    private void reloadLocal(File file) {
        if (!withWriteLock(() -> {
            empty();
            loadFile(file);
            // Retire cached source before parsing or reentrant follower queries.
            advanceTextRevision();
            formatter.parseBuffer();
            // Every line is new: what knows lines by object is told first.
            for (Follower f : followers)
                f.reloaded();
            notifyTextChanged();
        }))
            return;
        unmodified();
        deleteAutosaveFile();
        resetUndo();
    }

    public synchronized void kill() {
        ChangeList.forget(this);
        BufferList bufferList = Editor.getBufferList();
        if (!bufferList.contains(this)) {
            Debug.bug("buffer.kill() buffer not in list");
            return;
        }

        Marker.invalidateMarkers(this);

        // A window showing this goes back to the buffer before it that is
        // not transient, nor a frame view, which would take the frame; the
        // panel closes.
        Buffer buf = bufferList.getPreviousListedBuffer(this);
        for (int i = bufferList.size(); buf != null && buf.getFrameView() != null && i-- > 0;) {
            buf = bufferList.getPreviousListedBuffer(buf);
            if (buf == this)
                buf = null;
        }
        if (buf != null && buf.getFrameView() != null)
            buf = null;
        if (buf != null && buf.isPaired()) {
            Buffer secondary = buf.getSecondary();
            if (secondary != null) {
                if (secondary.getLastActivated() > buf.getLastActivated())
                    buf = secondary;
            }
        }
        if (buf == null)
            buf = new DirectoryBuffer(getCurrentDirectory());
        for (Editor ed : new ArrayList<>(Editor.getEditorList())) {
            // switchToBuffer() may have closed it.
            if (Editor.getEditorList().contains(ed)) {
                if (ed.getBuffer() == this && ed.getFrame() != null && ed.getFrame().isPanel(ed)) {
                    ed.getFrame().closePanel(false);
                    continue;
                }
                // A message's window under its mailbox's goes with it.
                if (ed.getBuffer() == this && ed.getFrame() != null && ed.getFrame().getPrimaryWindow(ed) != null) {
                    ed.getFrame().closeEditor(ed);
                    continue;
                }
                if (ed.getBuffer() == this)
                    ed.switchToBuffer(buf);
                ed.removeView(this);
            }
        }
        deleteAutosaveFile();
        bufferList.remove(this);
        for (GutterColumn c : gutterColumns)
            removeGutterColumn(c);
        try {
            dispose();
        }
        finally {
            setFormatter(null);
        }
        Sidebar.setUpdateFlagInAllFrames(SIDEBAR_BUFFER_LIST_CHANGED | SIDEBAR_MODIFIED_BUFFER_COUNT);
    }

    public synchronized void relink() {
        BufferList bufferList = Editor.getBufferList();
        if (bufferList.contains(this)) {
            Debug.bug();
            return;
        }
        if (getFormatter() == null) {
            final Supplier<? extends Formatter> factory;
            synchronized (formatterLifecycle) {
                factory = formatterFactory;
            }
            if (factory != null)
                setFormatterFactory(factory);
            else if (mode != null)
                setFormatter(mode.getFormatter(this));
        }
        bufferList.add(this);
    }

    private Thread startTaggerThread(int priority) {
        if (mode != null) {
            Tagger tagger = mode.getTagger(this);
            if (tagger != null) {
                Thread thread = Background.newThread("tagger " + getFile().getName(), tagger);
                thread.setPriority(priority);
                thread.start();
                return thread;
            }
        }
        return null;
    }

    public boolean isTaggable() {
        final File file = getFile();
        if (file == null)
            return false;
        if (file.isRemote())
            return false;
        return mode.isTaggable();
    }

    // Runs tagger if tags == null.
    public List<LocalTag> getTags(boolean update) {
        List<LocalTag> tags = getTags();
        if (tags != null)
            return tags;
        if (mode != null) {
            Tagger tagger = mode.getTagger(this);
            if (tagger != null)
                tagger.run();
        }
        return getTags();
    }

    // Held while readTags runs the tagger, so two threads wanting the tags
    // run it once.
    private final Object tagging = new Object();

    /**
     * The tags, the tagger run under the read lock if there are none: for a
     * thread off the event thread. Null if the mode has no tagger or the
     * wait for the lock was interrupted.
     */
    public List<LocalTag> readTags() {
        try {
            lockRead();
        }
        catch (InterruptedException e) {
            Log.error(e);
            Thread.currentThread().interrupt();
            return null;
        }
        try {
            synchronized (tagging) {
                return getTags(true);
            }
        }
        finally {
            unlockRead();
        }
    }

    public boolean saveToCache() {
        if (lineSeparator == null)
            lineSeparator = System.getProperty("line.separator");
        final File tempFile = Utilities.getTempFile();
        if (tempFile != null) {
            File file = getFile();
            if (file != null)
                tempFile.setEncoding(file.getEncoding(), file.getEncodingGuessed());
            if (writeFile(tempFile)) {
                final File oldCache = cache;
                cache = tempFile;
                if (oldCache != null && oldCache.isFile())
                    oldCache.delete();
                return true;
            }
        }
        return false;
    }

    private boolean maybeWriteBackupFromCache() {
        if (cache == null) {
            Log.error("maybeWriteBackupFromCache cache is null");
            return false;
        }
        if (!cache.isFile()) {
            Log.error("maybeWriteBackupFromCache cache is not a file");
            return false;
        }
        if (!cache.canRead()) {
            Log.error("maybeWriteBackupFromCache cache is not readable");
            return false;
        }
        if (backedUp)
            return true; // We only want to do the backup once!
        File file = getFile();
        if (file == null) {
            Debug.bug();
            return false;
        }
        String name = file.getName();
        if (compression != null && compression.getType() == COMPRESSION_GZIP) {
            if (name.endsWith(".gz"))
                name = name.substring(0, name.length() - 3);
        }
        return backedUp = Utilities.makeBackup(cache, name, false);
    }

    public boolean save() {
        // A deliberate save re-arms the auto backup.
        autoBackedUp = false;
        return save(true);
    }

    // A real save that backs up only the first time since the last
    // deliberate save: a save every 15 seconds should not churn the backup
    // directory.
    public boolean saveAuto() {
        boolean succeeded = save(!autoBackedUp);
        if (succeeded)
            autoBackedUp = true;
        return succeeded;
    }

    private boolean autoBackedUp;

    public boolean save(boolean backup) {
        Debug.assertTrue(SwingUtilities.isEventDispatchThread());
        if (!isModified())
            return true;
        addUndoBoundary();
        boolean succeeded = false;
        final File file = getFile();
        if (file != null) {
            if (file.isLocal())
                succeeded = saveLocal(file, backup);
            if (file instanceof FtpFile)
                succeeded = saveFtp(backup);
            if (file instanceof SshFile sshFile)
                succeeded = saveSsh(sshFile, backup);
        }
        if (succeeded)
            Extensions.hooks().afterSave(this);
        return succeeded;
    }

    private boolean saveLocal(final File file, boolean backup) {
        Debug.assertTrue(file.isLocal());

        if (compression != null && compression.getType() == COMPRESSION_GZIP)
            return saveLocalCompressed(file, backup);

        try {
            writeBuffer(backup);
            renumberOriginal();
            saved();
            lastModified = file.lastModified();
        }
        catch (SaveException e) {
            final String where = "Save";
            String message = e.getMessage();
            // Tell user exactly what error occurred.
            if (message != null)
                MessageDialog.showMessageDialog(message, where);
            // Display summary message.
            message = "Unable to save " + file.canonicalPath();
            MessageDialog.showMessageDialog(message, where);
            return false;
        }

        if (isTaggable())
            Editor.getTagFileManager().addToQueue(file.getParentFile(), mode);
        startTaggerThread(Thread.MIN_PRIORITY);
        boolean repaint = false;
        final ModeList modeList = Editor.getModeList();
        if (file.equals(Preferences.getPreferencesFile())) {
            // Reload preferences.
            Editor.loadPreferences();
            if (Editor.preferences().getBooleanProperty(Property.AUTO_RELOAD_KEY_MAPS)) {
                // Reload keymaps.
                KeyMap.reloadKeyMaps();
            }
            repaint = true;
        } else {
            if (Editor.preferences().getBooleanProperty(Property.AUTO_RELOAD_KEY_MAPS)) {
                // Reload mode-specific keymap(s) if modified.
                synchronized (modeList) {
                    for (ModeListEntry entry : modeList) {
                        Mode mode = entry.getMode(false);
                        if (mode != null) {
                            if (file.equals(mode.getKeyMapFile()))
                                mode.deleteKeyMap();
                        }
                    }
                }
                // Global keymap.
                if (file.equals(KeyMap.getGlobalKeyMapFile()))
                    KeyMap.deleteGlobalKeyMap();
            }
        }
        // Reload theme if modified.
        String theme = Editor.preferences().getStringProperty(Property.THEME);
        if (theme != null) {
            if (Utilities.isFilenameAbsolute(theme)) {
                if (file.canonicalPath().equals(File.getInstance(theme).canonicalPath())) {
                    Editor.loadPreferences();
                    repaint = true;
                }
            } else if (file.getName().equals(theme)) {
                Editor.loadPreferences();
                repaint = true;
            }
        }

        // Reload aliases if modified.
        if (file.equals(Editor.getAliasesFile()))
            Editor.reloadAliases();

        // Update listRegisters buffer (if any).
        File parent = file.getParentFile();
        if (parent != null && parent.equals(Directories.getRegistersDirectory())) {
            Buffer buf = Registers.findListRegistersBuffer();
            if (buf != null)
                buf.reload();
        }

        // clear the vcs snapshot and recheck
        VersionControl.saved();
        checkVCS();

        if (repaint) {
            // Force formatters to be re-initialized.
            for (Buffer buf : Editor.getBufferList()) {
                if (buf.getFormatter() != null)
                    buf.getFormatter().reset();
            }
            Display.initializeStaticValues();
            for (int i = 0; i < Editor.getFrameCount(); i++) {
                Frame f = Editor.getFrame(i);
                if (f != null) {
                    f.resetDisplay();
                    f.repaint();
                }
            }
            Editor.restoreFocus();
        }
        return true;
    }

    private boolean saveLocalCompressed(File file, boolean backup) {
        final String dialogTitle = "Save";
        final Editor editor = Editor.currentEditor();
        // Do this before saving changes to cache!
        if (backup && !maybeWriteBackupFromCache()) {
            StringBuilder sb = new StringBuilder("Unable to write backup file for ");
            sb.append(file.getName());
            sb.append(". Save anyway?");
            if (!editor.confirm(dialogTitle, sb.toString()))
                return false;
        }
        if (!saveToCache()) {
            StringBuilder sb = new StringBuilder("Unable to write temporary file for ");
            sb.append(file.getName());
            MessageDialog.showMessageDialog(sb.toString(), dialogTitle);
            return false;
        }
        if (!compress(cache, file))
            return false;
        saved();
        lastModified = file.lastModified();
        return true;
    }

    private boolean compress(File source, File destination) {
        if (source == null) {
            Debug.bug();
            return false;
        }
        if (destination == null) {
            Debug.bug();
            return false;
        }
        if (!source.isFile()) {
            Debug.bug();
            return false;
        }
        final File tempFile = Utilities.getTempFile(destination.getParentFile());
        if (tempFile == null)
            return false;
        try (InputStream in = new BufferedInputStream(source.getInputStream());
             GZIPOutputStream out = new GZIPOutputStream(new BufferedOutputStream(tempFile.getOutputStream()), 4096)) {
            in.transferTo(out);
        }
        catch (IOException e) {
            Log.error(e);
            tempFile.delete();
            return false;
        }
        return Utilities.deleteRename(tempFile, destination);
    }

    private boolean saveFtp(boolean backup) {
        Debug.assertTrue(SwingUtilities.isEventDispatchThread());
        Debug.assertTrue(getFile() instanceof FtpFile);
        final FtpFile file = (FtpFile) getFile();
        final FtpSession session = FtpSession.getSession(file);
        if (session == null)
            return false;
        Debug.assertTrue(session.isLocked());
        if (!lock()) {
            session.unlock();
            MessageDialog.showMessageDialog("Buffer is busy", file.netPath());
            return false;
        }
        Debug.assertTrue(isLocked());
        final Editor editor = Editor.currentEditor();
        editor.setWaitCursor();
        // Do this before saving changes to cache!
        if (backup && !maybeWriteBackupFromCache()) {
            editor.setDefaultCursor();
            String message = "Unable to write backup file for " + file.getName() + ". Save anyway?";
            if (!editor.confirm("Save", message)) {
                unlock();
                session.unlock();
                return false;
            }
            editor.setWaitCursor();
        }
        if (!saveToCache()) {
            unlock();
            session.unlock();
            editor.setDefaultCursor();
            String message = "Unable to write temporary file for " + file.getName();
            MessageDialog.showMessageDialog(message, "Save");
            return false;
        }
        final FtpSaveProcess saveProcess;
        if (compression != null && compression.getType() == COMPRESSION_GZIP) {
            final File tempFile = Utilities.getTempFile();
            if (!compress(cache, tempFile)) {
                String message = "Unable to compress temporary file for " + file.getName();
                MessageDialog.showMessageDialog(message, "Save");
                return false;
            }
            saveProcess = new FtpSaveProcess(this, tempFile, file, session);
        } else
            saveProcess = new FtpSaveProcess(this, cache, file, session);
        saveProcess.setConfirmIfDestinationChanged(true);
        saveProcess.setTitle("Save");
        final Runnable successRunnable = () -> {
            saved();
            setListing(saveProcess.getListing());
            for (Editor ed : Editor.getEditorList()) {
                if (ed.getBuffer() == Buffer.this)
                    ed.setDefaultCursor();
            }
            Sidebar.repaintBufferListInAllFrames();
        };
        saveProcess.setSuccessRunnable(successRunnable);
        Debug.assertTrue(isLocked());
        saveProcess.start();
        return true;
    }

    private boolean saveSsh(final SshFile file, boolean backup) {
        final String title = "Save";
        final Editor editor = Editor.currentEditor();
        boolean succeeded = false;
        String message = null;

        // Do this before saving changes to cache!
        if (backup && !maybeWriteBackupFromCache()) {
            message = "Unable to write backup file for " + file.getName() + ". Save anyway?";
            if (!editor.confirm(title, message))
                return false;
        }

        if (!saveToCache()) {
            message = "Unable to write temporary file for " + file.getName();
            MessageDialog.showMessageDialog(message, title);
            return false;
        }

        Ssh ssh = new Ssh();

        if (compression != null && compression.getType() == COMPRESSION_GZIP) {
            final File tempFile = Utilities.getTempFile();
            if (!compress(cache, tempFile)) {
                message = "Unable to compress temporary file for " + file.getName();
                MessageDialog.showMessageDialog(message, "Save");
                return false;
            }
            succeeded = ssh.copy(tempFile, file);
        } else
            succeeded = ssh.copy(cache, file);

        if (!succeeded)
            message = ssh.getErrorText();

        if (succeeded) {
            saved();
        } else {
            // Tell user exactly what error occurred.
            if (message != null)
                MessageDialog.showMessageDialog(message, title);

            // Display summary message.
            message = "Unable to save " + file.canonicalPath();
            MessageDialog.showMessageDialog(message, title);
        }

        return succeeded;
    }

    public void saveAs(File destination) {
        File file = getFile();
        if (file != null)
            destination.setEncoding(file.getEncoding(), file.getEncodingGuessed());
        if (destination.isLocal())
            saveAsLocal(destination);
        else if (destination instanceof FtpFile ftpFile)
            saveAsFtp(ftpFile);
        else
            MessageDialog.showMessageDialog("Invalid destination", "Save As");
    }

    private boolean saveAsLocal(File destination) {
        Debug.assertTrue(SwingUtilities.isEventDispatchThread());
        if (destination == null)
            return false;
        if (destination.isDirectory()) {
            final String prompt = destination.canonicalPath().concat(" is a directory");
            MessageDialog.showMessageDialog(prompt, "Save As");
            return false;
        }
        setBusy(true);
        Editor.currentEditor().setWaitCursor();
        boolean succeeded = false;
        String message = null;
        if (lineSeparator == null)
            lineSeparator = System.getProperty("line.separator");
        final File tempFile = Utilities.getTempFile(destination.getParent());
        if (tempFile == null) {
            message = "Unable to create temporary file for " + destination.canonicalPath();
        } else {
            tempFile.setEncoding(destination.getEncoding(), destination.getEncodingGuessed());
            if (writeFile(tempFile)) {
                Log.debug("buffer written to " + tempFile.canonicalPath());
                if (Utilities.makeBackup(destination, false)) {
                    destination.delete();
                    if (tempFile.renameTo(destination)) {
                        succeeded = true;
                    } else {
                        Log.error(
                            "unable to rename " + tempFile.canonicalPath() + " to " + destination.canonicalPath());
                        message = "Unable to rename temporary file";
                    }
                } else {
                    Log.error("backup failed");
                    message = "Unable to write backup file for " + destination.canonicalPath();
                }
            } else {
                Log.error("writeFile failed");
                message = "Unable to create temporary file in " + tempFile.getParent();
            }
        }
        setBusy(false);
        if (succeeded) {
            saved();
            changeFile(destination);
            ProjectFiles.fileSaved(destination);
            setLastModified(getFile().lastModified());
            VersionControl.saved();
            checkVCS();
            final String encoding = destination.getEncoding();
            if (encoding != null)
                saveProperties(); // Remember encoding for next time.
            if (isTaggable())
                Editor.getTagFileManager().addToQueue(destination.getParentFile(), mode);
            Sidebar.setUpdateFlagInAllFrames(SIDEBAR_REPAINT_BUFFER_LIST);
        } else {
            // Tell user exactly what error occurred.
            if (message != null)
                MessageDialog.showMessageDialog(message, "Save As");
            MessageDialog.showMessageDialog("Save failed", "Save As");
        }
        return succeeded;
    }

    private void saveAsFtp(final FtpFile destination) {
        Debug.assertTrue(SwingUtilities.isEventDispatchThread());
        FtpSession session = FtpSession.getSession(destination);
        if (session == null)
            return;
        Debug.assertTrue(session.isLocked());
        if (!lock()) {
            session.unlock();
            MessageDialog.showMessageDialog("Buffer is busy", getFile().netPath());
            return;
        }
        final Editor editor = Editor.currentEditor();
        editor.setWaitCursor();
        if (!saveToCache()) {
            unlock();
            session.unlock();
            editor.setDefaultCursor();
            String message = "Unable to write temporary file for " + destination.netPath();
            MessageDialog.showMessageDialog(message, "Save As");
            return;
        }
        final FtpSaveProcess saveProcess = new FtpSaveProcess(this, cache, destination, session);
        saveProcess.setConfirmOverwrite(true);
        saveProcess.setTitle("Save As");
        final Runnable successRunnable = () -> {
            saved();
            changeFile(destination);
            setListing(saveProcess.getListing());
            Sidebar.setUpdateFlagInAllFrames(SIDEBAR_REPAINT_BUFFER_LIST);
            for (Editor ed : Editor.getEditorList()) {
                if (ed.getBuffer() == Buffer.this)
                    ed.setDefaultCursor();
            }
            Sidebar.repaintBufferListInAllFrames();
        };
        saveProcess.setSuccessRunnable(successRunnable);
        Debug.assertTrue(isLocked());
        saveProcess.start();
    }

    public void saveCopy(File destination) {
        if (destination.isLocal())
            saveCopyLocal(destination);
        else if (destination instanceof FtpFile ftpFile)
            saveCopyFtp(ftpFile);
        else
            MessageDialog.showMessageDialog("Invalid destination", "Save Copy");
    }

    private void saveCopyLocal(File destination) {
        boolean succeeded = false;
        String message = null;
        if (lineSeparator == null)
            lineSeparator = System.getProperty("line.separator");
        File tempFile = Utilities.getTempFile(destination.getParent());
        if (tempFile == null) {
            message = "Unable to create temporary file for " + destination.canonicalPath();
        } else {
            tempFile.setEncoding(destination.getEncoding(), destination.getEncodingGuessed());
            if (writeFile(tempFile)) {
                Log.debug("buffer written to " + tempFile.canonicalPath());
                if (Utilities.makeBackup(destination, false)) {
                    destination.delete();
                    if (tempFile.renameTo(destination)) {
                        succeeded = true;
                    } else {
                        Log.error(
                            "unable to rename " + tempFile.canonicalPath() + " to " + destination.canonicalPath());
                        message = "Unable to rename temporary file";
                    }
                } else {
                    Log.error("backup failed");
                    message = "Unable to write backup file for " + destination.canonicalPath();
                }
            } else {
                Log.error("writeFile failed");
                message = "Unable to create temporary file in " + tempFile.getParent();
            }
        }
        if (succeeded) {
            if (isTaggable())
                Editor.getTagFileManager().addToQueue(destination.getParentFile(), mode);
        } else {
            // Tell user exactly what error occurred.
            if (message != null)
                MessageDialog.showMessageDialog(message, "Save Copy");
            MessageDialog.showMessageDialog("Save failed", "Save Copy");
        }
    }

    private void saveCopyFtp(FtpFile destination) {
        Debug.assertTrue(SwingUtilities.isEventDispatchThread());
        FtpSession session = FtpSession.getSession(destination);
        if (session == null)
            return;
        Debug.assertTrue(session.isLocked());
        if (!lock()) {
            session.unlock();
            MessageDialog.showMessageDialog("Buffer is busy", getFile().netPath());
            return;
        }
        final Editor editor = Editor.currentEditor();
        editor.setWaitCursor();
        if (!saveToCache()) {
            unlock();
            session.unlock();
            editor.setDefaultCursor();
            String message = "Unable to write temporary file for " + destination.netPath();
            MessageDialog.showMessageDialog(message, "Save Copy");
            return;
        }
        final Runnable successRunnable = () -> {
            for (Editor ed : Editor.getEditorList()) {
                if (ed.getBuffer() == Buffer.this)
                    ed.setDefaultCursor();
            }
            Sidebar.repaintBufferListInAllFrames();
        };
        final FtpSaveProcess saveProcess = new FtpSaveProcess(this, cache, destination, session);
        saveProcess.setConfirmOverwrite(true);
        saveProcess.setTitle("Save Copy");
        saveProcess.setSuccessRunnable(successRunnable);
        Debug.assertTrue(isLocked());
        saveProcess.start();
    }

    // Removes tabs and spaces only.
    public void removeTrailingWhitespace() {
        removeTrailingWhitespace(false);
    }

    // With keepCaretLines, lines carrying an editor's caret are left alone:
    // an automatic save must not trim whitespace the user just typed, or
    // yank the caret out from under them mid-word.
    public void removeTrailingWhitespace(boolean keepCaretLines) {
        boolean bufferChanged = false;
        CompoundEdit compoundEdit = null;
        try {
            lockWrite();
        }
        catch (InterruptedException e) {
            Log.error(e);
            return;
        }
        try {
            for (Line line = getFirstLine(); line != null; line = line.next()) {
                if (keepCaretLines && isCaretLine(line))
                    continue;
                final String text = line.getText();
                final int originalLength = text.length();
                int length = originalLength;
                for (int i = originalLength - 1; i >= 0; i--) {
                    char c = text.charAt(i);
                    if (c == ' ' || c == '\t')
                        --length;
                    else
                        break;
                }
                if (length != originalLength) {
                    if (!bufferChanged) {
                        // First change.
                        compoundEdit = new RebaseableCompoundEdit();
                        bufferChanged = true;
                    }
                    compoundEdit.addEdit(new UndoLineEdit(this, line));
                    line.setText(text.substring(0, length));
                }
            }
            if (bufferChanged)
                modified();
        }
        finally {
            unlockWrite();
        }
        if (compoundEdit != null && undoManager != null) {
            compoundEdit.end();
            undoManager.addEdit(compoundEdit);
        }
        if (bufferChanged) {
            for (Editor ed : Editor.getEditorList()) {
                if (ed.getBuffer() == this) {
                    if (ed.getDotOffset() > ed.getDotLine().length()) {
                        ed.getDot().setOffset(ed.getDotLine().length());
                        if (getBooleanProperty(Property.RESTRICT_CARET)) {
                            ed.moveCaretToDotCol();
                            ed.updateDotLine();
                        }
                    }
                    if (ed.getMark() != null) {
                        if (ed.getMarkOffset() > ed.getMarkLine().length())
                            ed.getMark().setOffset(ed.getMarkLine().length());
                    }
                    ed.repaintDisplay();
                }
            }
        }
    }

    private boolean isCaretLine(Line line) {
        for (Editor ed : Editor.getEditorList()) {
            if (ed.getBuffer() == this && ed.getDotLine() == line)
                return true;
        }
        return false;
    }

    // At most one autosave thread per buffer: a slow write never piles up
    // more behind it, and one buffer's lock never holds up another's.
    private final AtomicBoolean autosaveQueued = new AtomicBoolean();

    public synchronized void autosave() {
        if (autosaveEnabled && Autosave.isAutosaveEnabled())
            if (modCount != autosaveModCount && autosaveQueued.compareAndSet(false, true)) {
                Background.start("autosave", autosaveRunnable);
            }
    }

    private final Runnable autosaveRunnable = () -> {
        try {
            lockRead();
        }
        catch (InterruptedException e) {
            Log.error(e);
            autosaveQueued.set(false);
            return;
        }
        try {
            autosaveInternal();
        }
        finally {
            unlockRead();
            autosaveQueued.set(false);
        }
    };

    private void autosaveInternal() {
        if (autosaveFile == null) {
            final File autosaveDirectory = Autosave.getAutosaveDirectory();
            if (autosaveDirectory == null)
                return;
            autosaveFile = Utilities.getTempFile(autosaveDirectory);
            if (autosaveFile == null)
                return;
            // Update autosave catalog file.
            Autosave.put(getFile().netPath(), autosaveFile.getName());
            Autosave.flush();
        }
        autosaveFile.setEncoding(getFile().getEncoding(), getFile().getEncodingGuessed());
        if (writeFile(autosaveFile))
            autosaveModCount = modCount;
        else
            Log.error("autosave writeFile failed");
    }

    public void deleteAutosaveFile() {
        if (autosaveFile != null)
            autosaveFile.delete();
    }

    @Override
    public synchronized void setFirstLine(Line line) {
        if (!isWriteLocked()) {
            Log.error("----- setFirstLine() called without write lock -----");
            Debug.dumpStack();
        }
        super.setFirstLine(line);
    }

    public void modified() {
        if (!isWriteLocked()) {
            Log.error("----- modified() called without write lock -----");
            Debug.dumpStack();
        }
        if (modCount > saveModCount) {
            // Already modified.
            incrementModCount();
        } else {
            // First change.
            setModCount(saveModCount + 1);
            Sidebar.setUpdateFlagInAllFrames(SIDEBAR_MODIFIED_BUFFER_COUNT);
            Sidebar.repaintBufferListInAllFrames();
        }
        invalidate();
        ChangeList.changed(this);
        textChanged();
    }

    /** A command ran in editor, which shows this buffer: the caret may have moved. */
    public void afterCommand(Editor editor) {}

    /** A window showing this buffer was resized, as text laid out to its width wants to know. */
    public void windowResized(Editor editor) {}

    private final List<GutterColumn> gutterColumns = new CopyOnWriteArrayList<>();

    /** Whether its gutter is drawn at the right of its text, as a comparison's old side's, beside the new. */
    public boolean isGutterOnRight() {
        return false;
    }

    /** The columns it paints in the gutter before its text, left to right, as the log's graph. */
    public final List<GutterColumn> getGutterColumns() {
        return Collections.unmodifiableList(gutterColumns);
    }

    /** Adds column after the others, repainting the windows showing this buffer. */
    public final void addGutterColumn(GutterColumn column) {
        if (!gutterColumns.contains(column)) {
            gutterColumns.add(column);
            repaint();
        }
    }

    /** Removes column, telling it, and repaints. */
    public final void removeGutterColumn(GutterColumn column) {
        if (gutterColumns.remove(column)) {
            column.removed();
            repaint();
        }
    }

    private void textChanged() {
        advanceTextRevision();
        notifyTextChanged();
    }

    private void advanceTextRevision() {
        textRevision.incrementAndGet();
        clearProvisionalDelimiter();
        srText = null;
    }

    private void notifyTextChanged() {
        for (Follower f : followers)
            f.textChanged();
    }

    /** The charset it is saved in, as its file has it or as it was read; UTF-8 if that is unknown. */
    public Charset getCharset() {
        try {
            return Charset.forName(getSaveEncoding());
        }
        catch (RuntimeException e) {
            return StandardCharsets.UTF_8;
        }
    }

    /** What follows a buffer, as its change marks and a comparison of it do. */
    public interface Follower {
        /** Its text changed, by an edit, an undo or a reload. */
        void textChanged();

        /** Its version control state was looked up again: what is staged or committed may have changed. */
        void vcsChecked();

        /** It was read again from its file, every line a new one, before textChanged. */
        default void reloaded() {}
    }

    // Its followers, told on whatever thread the change is made on.
    private final List<Follower> followers = new CopyOnWriteArrayList<>();

    /** f is told of changes to it until it is removed. */
    public final void addFollower(Follower f) {
        followers.add(f);
    }

    public final void removeFollower(Follower f) {
        followers.remove(f);
    }

    public void unmodified() {
        setModCount(0);
        saveModCount = 0;
        autosaveModCount = 0;
        Sidebar.setUpdateFlagInAllFrames(SIDEBAR_MODIFIED_BUFFER_COUNT);
        Sidebar.repaintBufferListInAllFrames();
    }

    // When, by j's clock, its file last changed under it.
    private long fileChangedAt;

    /**
     * When, by j's clock, not the file system's, its file last changed
     * under it: saved, or reloaded; 0 for never since loaded.
     */
    public final long getFileChangedAt() {
        return fileChangedAt;
    }

    public void saved() {
        fileChangedAt = System.currentTimeMillis();
        saveModCount = modCount;
        autosaveModCount = modCount;
        ProjectFiles.fileSaved(getFile());
        if (isNewFile()) {
            for (Line line = getFirstLine(); line != null; line = line.next()) {
                line.setOriginalText(null);
                line.setNew(false);
            }
            setNewFile(false);
        } else {
            for (Line line = getFirstLine(); line != null; line = line.next()) {
                if (line.isModified())
                    line.setSaved(true);
            }
            if (getBooleanProperty(Property.SHOW_CHANGE_MARKS))
                repaint();
        }
        backedUp = false; // Ignored for local buffers.
        Sidebar.setUpdateFlagInAllFrames(SIDEBAR_MODIFIED_BUFFER_COUNT);
        Sidebar.repaintBufferListInAllFrames();
        deleteAutosaveFile();
    }

    public void empty() {
        if (!withWriteLock(() -> {
            _empty();
        }))
            return;
        setTags(null);
        // Invalidate any stored views that are referencing the old contents
        // of this buffer.
        if (lastView != null)
            lastView.invalidate();
        for (Editor ed : Editor.getEditorList()) {
            View view = ed.getView(this);
            if (view != null)
                view.invalidate();
            if (ed.getBuffer() == this) {
                ed.setDot(null);
                ed.setMark(null);
                ed.setTopLine(null);
            }
        }
    }

    public void invalidate() {
        needsParsing = true;
        maxColsValid = false;
        setTags(null);
        setMark(null);
    }

    public final View getLastView() {
        if (lastView != null)
            return (View) lastView.clone();
        else
            return null;
    }

    public final void setLastView(View view) {
        lastView = (View) view.clone();
    }

    public void saveView(Editor editor) {
        final View view = saveViewInternal(editor);
        editor.setView(this, view);
        setLastView(view);
    }

    protected View saveViewInternal(Editor editor) {
        final Display display = editor.getDisplay();
        View view = editor.getView(this);
        if (view == null)
            view = new View();
        final Position dot = editor.getDot();
        view.dot = dot == null ? null : new Position(dot);
        final Position mark = editor.getMark();
        view.mark = mark == null ? null : new Position(mark);
        view.markLineNumber = mark == null ? -1 : mark.lineNumber();
        view.markOffs = mark == null ? 0 : mark.getOffset();
        view.selection = editor.getSelection();
        view.setColumnSelection(editor.isColumnSelection());
        view.topLine = editor.getTopLine();
        if (view.topLine != null)
            view.topLineNumber = view.topLine.lineNumber();
        view.pixelsAboveTopLine = display.getPixelsAboveTopLine();
        view.shift = display.shift;
        view.caretCol = display.getCaretCol();
        view.timestamp = System.currentTimeMillis();
        if (view.dot == null) {
            view.lineNumber = 0;
            view.offs = 0;
        } else {
            view.lineNumber = view.dot.lineNumber();
            view.offs = view.dot.getOffset();
        }
        return view;
    }

    public boolean needsParsing() {
        return needsParsing;
    }

    /**
     * Parses the buffer if a preceding edit left it dirty, and repaints
     * if the parse changed line flags. Callers reading lexical state
     * must do this first. The repaint matters: without it the idle
     * parser finds the flags already correct and never schedules one,
     * leaving stale highlighting on lines the edit changed.
     */
    public final void refreshParse() {
        final Formatter current = getFormatter();
        if (needsParsing() && current != null && current.parseBuffer())
            repaint();
    }

    public final void setNeedsParsing(boolean b) {
        needsParsing = b;
    }

    public boolean isModified() {
        return modCount != saveModCount;
    }

    public Line getLine(int lineNumber) {
        if (lineNumber < 0)
            return null;
        int n = 0;
        Line line = getFirstLine();
        while (line != null && n != lineNumber) {
            line = line.next();
            ++n;
        }
        return line;
    }

    /**
     * Returns position in buffer based on original line number. Never returns
     * null.
     *
     * @param lineNumber        the original line number to look for
     * @param offset            the offset within the line
     * @return                  the position.
     */
    public Position findOriginal(int lineNumber, int offset) {
        if (offset < 0)
            offset = 0;
        Line line = getFirstLine();
        while (line != null && line.originalLineNumber() != lineNumber)
            line = line.next();
        if (line != null)
            return new Position(line, Math.min(offset, line.length()));
        if (line == null) {
            // We didn't find the exact line we were looking for. Find the
            // line with the next highest original line number.
            line = getFirstLine();
            while (line != null && line.originalLineNumber() < lineNumber)
                line = line.next();
        }
        if (line != null)
            return new Position(line, 0);
        return getEnd();
    }

    // Convert position into absolute character offset from start of buffer.
    public int getAbsoluteOffset(Position pos) {
        Line targetLine = pos.getLine();
        int offset = 0;
        Line line = getFirstLine();
        while (line != null && line != targetLine) {
            offset += line.length() + 1;
            line = line.next();
        }
        if (line == null)
            return -1; // Line not in buffer.
        else
            return offset + pos.getOffset();
    }

    // Convert absolute character offset from start of buffer into position.
    public Position getPosition(int goal) {
        int offset = 0;
        Line line = getFirstLine();
        while (line != null) {
            // Line separator always counts as 1.
            offset += line.length() + 1;
            if (offset >= goal) {
                if (offset == goal)
                    line = line.next();
                break;
            }
            line = line.next();
        }
        if (line == null)
            return null; // We hit the end of the buffer without reaching our goal.
        if (offset == goal)
            return new Position(line, 0);
        offset -= line.length() + 1;
        return new Position(line, goal - offset);
    }

    private UndoManager undoManager;

    protected void initializeUndo() {
        undoManager = new UndoManager();
    }

    public void resetUndo() {
        if (supportsUndo)
            undoManager.discardAllEdits();
    }

    public void resetRedo() {}

    public final UndoManager getUndoManager() {
        return undoManager;
    }

    /**
     * Shift every pending undo record's saved line geometry for an insertion
     * of {@code delta} lines before line {@code fromLine}, recursing into
     * compound edits. A protected buffer uses this to keep pending input edits
     * valid when asynchronous transcript output is inserted above the live
     * input without an undo record.
     *
     * @return the number of records that could not be rebased
     */
    public final int rebaseUndo(int fromLine, int delta) {
        if (undoManager == null)
            return 0;
        if (needsRenumbering)
            renumber();
        return undoManager.rebasePending(fromLine, delta);
    }

    public final void addEdit(UndoableEdit edit) {
        if (undoManager != null)
            undoManager.addEdit(edit);
    }

    public final void addUndoBoundary() {
        if (undoManager != null)
            undoManager.addEdit(UndoBoundary.getInstance());
    }

    public final void appendUndoFold(Editor editor) {
        if (undoManager != null)
            undoManager.appendUndoFold(editor);
    }

    public boolean canUndo() {
        return (undoManager != null && undoManager.canUndo());
    }

    public void undo() {
        if (undoManager != null) {
            if (needsRenumbering)
                renumber();
            try {
                undoManager.undo();
            }
            catch (CannotUndoException e) {
                Editor.currentEditor().status("Nothing to undo");
            }
            textChanged(); // Undo sets the text back without modified().
        }
    }

    public boolean canRedo() {
        return (undoManager != null && undoManager.canRedo());
    }

    public void redo() {
        if (undoManager != null) {
            if (needsRenumbering)
                renumber();
            try {
                undoManager.redo();
            }
            catch (CannotRedoException e) {
                Editor.currentEditor().status("Nothing to redo");
            }
            textChanged();
        }
    }

    public CompoundEdit beginCompoundEdit() {
        if (supportsUndo) {
            CompoundEdit compoundEdit = new RebaseableCompoundEdit();
            undoManager.addEdit(compoundEdit);
            return compoundEdit;
        } else
            return null;
    }

    public void endCompoundEdit(CompoundEdit compoundEdit) {
        if (compoundEdit != null)
            compoundEdit.end();
    }

    public void setText(String text) {
        withWriteLock(() -> {
            empty();
            if (text != null) {
                FastStringReader reader = new FastStringReader(text);
                String s;
                while ((s = reader.readLine()) != null)
                    appendLine(s);
            }
            if (getFirstLine() == null)
                appendLine("");
            renumber();
            invalidate();
            setLoaded(true);
            textChanged();
        });
    }

    // Inserts s at pos, moves pos past s.
    public void insertString(Position pos, String s) {
        withWriteLock(() -> {
            StringBuilder sb = new StringBuilder();
            final int limit = s.length();
            boolean skipLF = false;
            for (int i = 0; i < limit; i++) {
                char c = s.charAt(i);
                if (c == '\r') {
                    if (sb.length() > 0) {
                        insertChars(pos, sb.toString());
                        sb.setLength(0);
                    }
                    insertLineSeparator(pos);
                    skipLF = true;
                } else if (c == '\n') {
                    if (skipLF) {
                        skipLF = false;
                    } else {
                        if (sb.length() > 0) {
                            insertChars(pos, sb.toString());
                            sb.setLength(0);
                        }
                        insertLineSeparator(pos);
                    }
                } else {
                    skipLF = false;
                    sb.append(c);
                }
            }
            if (sb.length() > 0)
                insertChars(pos, sb.toString());
        });
    }

    // Inserts s at pos, moves pos past s.
    // String must not contain a line separator!
    public void insertChars(Position pos, String s) {
        final int length = s.length();
        if (length > 0) {
            String text = pos.getLine().getText();
            StringBuilder sb = new StringBuilder(text.length() + length);
            sb.append(text.substring(0, pos.getOffset()));
            sb.append(s);
            sb.append(text.substring(pos.getOffset()));
            pos.getLine().setText(sb.toString());
            pos.skip(length);
            modified();
        }
    }

    public void insertLineSeparator(Position pos) {
        final Line line = pos.getLine();
        final int offset = pos.getOffset();
        if (offset == 0) {
            final Line newLine = new TextLine("");
            newLine.setNew(true);
            // Assume that the line flags should carry over to the new line.
            newLine.setFlags(line.flags());
            final Line prevLine = line.previous();
            newLine.setPrevious(prevLine);
            if (prevLine != null) {
                prevLine.setNext(newLine);
            } else {
                Debug.assertTrue(line == getFirstLine());
                setFirstLine(newLine);
            }
            newLine.setNext(line);
            line.setPrevious(newLine);
        } else if (offset == line.length()) {
            final Line newLine = new TextLine("");
            newLine.setNew(true);
            // Assume that the line flags should carry over to the new line.
            newLine.setFlags(line.flags());
            final Line prevLine = line;
            final Line nextLine = line.next();
            newLine.setPrevious(prevLine);
            if (prevLine != null) {
                prevLine.setNext(newLine);
            } else {
                Debug.assertTrue(line == getFirstLine());
                setFirstLine(newLine);
            }
            newLine.setNext(nextLine);
            if (nextLine != null)
                nextLine.setPrevious(newLine);
            pos.moveTo(newLine, 0);
        } else {
            final String head = line.substring(0, offset);
            final String tail = line.substring(offset);
            line.setText(head);
            final Line nextLine = line.next();
            final Line newLine = new TextLine(tail);
            newLine.setNew(true);
            // Assume that the line flags should carry over to the new line.
            newLine.setFlags(line.flags());
            line.setNext(newLine);
            newLine.setPrevious(line);
            newLine.setNext(nextLine);
            if (nextLine != null)
                nextLine.setPrevious(newLine);
            pos.moveTo(newLine, 0);
        }
        needsRenumbering = true;
        modified();
        repaint();
    }

    // Repaint all windows displaying this buffer.
    public final void repaint() {
        for (Editor ed : Editor.getEditorList()) {
            if (ed.getBuffer() == this)
                ed.repaintDisplay();
        }
    }

    public String getTitle() {
        if (title != null)
            return title;
        final File file = getFile();
        if (file != null)
            return file.netPath();
        else
            return "";
    }

    public final void setTitle(String s) {
        title = s;
    }

    public String getFileNameForDisplay() {
        final File file = getFile();
        if (file != null)
            return file.isRemote() ? file.netPath() : file.getAbsolutePath();
        return "";
    }

    // For the buffer list.
    @Override
    public String toString() {
        if (title != null)
            return title;
        final File file = getFile();
        if (file == null) {
            // Derived classes without a file override this.
            return "";
        }
        if (file instanceof HttpFile)
            return file.netPath();
        if (file.isRemote()) {
            // SSH, FTP.
            StringBuilder sb = new StringBuilder(file.getName());
            sb.append(" [");
            sb.append(file.netPath());
            sb.append(']');
            return sb.toString();
        }
        // Local file.
        if (file.isDirectory())
            return file.canonicalPath();
        return Editor.getBufferList().getUniqueName(this);
    }

    // For the buffer list: the icon for its kind of file, as the finders show.
    public Icon getIcon() {
        String badge = null;
        if (isModified())
            badge = "modified";
        else if (isReadOnly())
            badge = "locked";
        if (getModeId() == DIRECTORY_MODE)
            return Icons.getBadgedIcon("dir_close", badge);
        File file = getFile();
        if (file != null && !file.getName().isEmpty())
            return FileIcons.getIcon(file.getName(), badge);
        return Icons.getBadgedIcon("buffer", badge);
    }

    public final int getCol(Position pos) {
        return getCol(pos.getLine(), pos.getOffset());
    }

    // Returns the absolute column for a given line and offset, based on the
    // tab width of the buffer.
    public final int getCol(Line line, int offset) {
        return getCol(line, offset, getTabWidth());
    }

    public final static int getCol(Line line, int offset, int tabWidth) {
        final int limit = Math.min(offset, line.length());
        int col = 0;
        for (int i = 0; i < limit; i++) {
            if (line.charAt(i) == '\t')
                col += tabWidth - col % tabWidth;
            else
                ++col;
        }
        return col;
    }

    // Return existing indentation of line (number of columns).
    public int getIndentation(Line line) {
        int indent = 0;
        final int tabWidth = getTabWidth();
        final int limit = line.length();
        for (int i = 0; i < limit; i++) {
            char c = line.charAt(i);
            if (c == '\t')
                indent += tabWidth - indent % tabWidth;
            else if (c == ' ')
                ++indent;
            else
                break;
        }
        return indent;
    }

    // No write locking, does not call modified().
    public void setIndentation(Line line, int indent) {
        // Skip over existing indentation.
        final int length = line.length();
        int i = 0;
        while (i < length && Character.isWhitespace(line.charAt(i)))
            ++i;
        if (i < length) {
            String remainder = line.substring(i);
            if (indent > 0) {
                // Put required indentation into stringbuffer.
                StringBuilder sb = getCorrectIndentationString(indent);
                sb.append(remainder);
                line.setText(sb.toString());
            } else
                line.setText(remainder);
        } else
            line.setText("");
    }

    public StringBuilder getCorrectIndentationString(int indent) {
        StringBuilder sb = new StringBuilder(256);
        if (getUseTabs()) {
            final int tabWidth = getTabWidth();
            int col = 0;
            while (col + tabWidth <= indent) {
                sb.append('\t');
                col += tabWidth;
            }
            while (col < indent) {
                sb.append(' ');
                ++col;
            }
        } else
            sb.append(Utilities.spaces(indent));
        return sb;
    }

    private boolean folded;

    @Override
    public final void renumber() {
        // Called after lines are hidden or shown, as by a fold or its undo.
        foldsChanged();
        folded = false;
        lineCount = 0;
        visibleLineCount = 0;
        final List<Fold> closed = new ArrayList<>();
        Line shown = null;
        int hidden = 0;
        for (Line line = getFirstLine(); line != null; line = line.next()) {
            line.setLineNumber(lineCount++);
            if (line.isHidden()) {
                folded = true;
                hidden++;
                continue;
            }
            if (hidden > 0 && shown != null)
                closed.add(new Fold(shown, hidden));
            hidden = 0;
            shown = line;
            ++visibleLineCount;
        }
        if (hidden > 0 && shown != null)
            closed.add(new Fold(shown, hidden));
        needsRenumbering = false;
        if (labelsFolds())
            labelFolds(closed);
    }

    // A closed fold: the line shown over it and how many lines it hides.
    private record Fold(Line over, int count) {}

    // The closed folds labeled last.
    private List<Fold> foldsLabeled = List.of();

    /** Whether its closed folds get a count, as the editor's do; not a view's, which labels its own. */
    protected boolean labelsFolds() {
        return getFolds() == mode;
    }

    // Each closed fold's count after the line over it, "… 12 lines", nearest
    // the text; a click opens it.
    private void labelFolds(List<Fold> closed) {
        if (closed.equals(foldsLabeled))
            return;
        foldsLabeled = closed;
        final List<VirtualText> labels = new ArrayList<>();
        for (Fold f : closed) {
            final Line next = f.over().next();
            final VirtualText.Run run =
                    VirtualText.Run.of(Folds.label(f.count() + (f.count() == 1 ? " line" : " lines")))
                            .withAction(() -> {
                                final Editor editor = Editor.currentEditor();
                                if (editor != null && editor.getBuffer() == this)
                                    FoldCommands.unfold(editor, next);
                            }, "Show them");
            labels.add(VirtualText.eol(f.over(), List.of(run)).withPriority(-1));
        }
        getVirtualText().set(FOLD_LABELS, labels);
    }

    /** The virtual text owner of the closed folds' counts. */
    public static final String FOLD_LABELS = "fold.count";

    /** What its folds are: its mode's, unless it has its own. */
    public Folds getFolds() {
        return mode;
    }

    /**
     * Where a jump to line, as gg, G and the ends of the buffer, lands: line,
     * which a fold opens to show; or, in a buffer that keeps its folds
     * closed, as a comparison, the line its fold's count is on.
     */
    public Line jumpTarget(Line line) {
        return line;
    }

    /** A component for ed's window, at the left of its display, as a comparison's track; or null. */
    public JComponent besideDisplay(Editor ed) {
        return null;
    }

    protected void renumberOriginal() {
        folded = false;
        lineCount = 0;
        visibleLineCount = 0;
        for (Line line = getFirstLine(); line != null; line = line.next()) {
            line.setOriginalLineNumber(lineCount);
            line.setLineNumber(lineCount++);
            if (line.isHidden())
                folded = true;
            else
                ++visibleLineCount;
        }
        needsRenumbering = false;
    }

    protected void enforceOutputLimit(Property property) {
        Debug.assertTrue(property != null);
        final int outputLimit = Editor.preferences().getIntegerProperty(property);
        if (outputLimit == 0 || lineCount <= outputLimit)
            return;
        try {
            lockWrite();
        }
        catch (InterruptedException e) {
            Log.error(e);
            return;
        }
        try {
            Position begin = new Position(getFirstLine(), 0);
            Line line = getFirstLine();
            for (int i = lineCount - outputLimit; i > 0; i--) {
                if (line.next() == null)
                    break;
                line = line.next();
            }
            Position end = new Position(line, 0);
            Region r = new Region(this, begin, end);
            r.deleteLines();
            if (needsRenumbering)
                renumber();
            resetUndo();
        }
        finally {
            unlockWrite();
        }
    }

    public void saveProperties() {
        if (type != TYPE_NORMAL)
            return;
        if (isUntitled)
            return;
        final File file = getFile();
        if (file == null)
            return;
        final String netPath = file.netPath();
        // Name must not contain any characters that can't appear in an XML
        // attribute value. In particular, an HTTP query might contain '&'.
        if (netPath.indexOf('<') >= 0 || netPath.indexOf('&') >= 0)
            return;
        FileHistoryEntry entry = new FileHistoryEntry();
        entry.setName(netPath);
        entry.setEncoding(file.getEncoding());
        entry.setEncodingGuessed(file.getEncodingGuessed());
        entry.setMode(mode.toString());
        entry.setWhen(System.currentTimeMillis());
        entry.setProperties(properties);
        FileHistory fileHistory = FileHistory.getFileHistory();
        fileHistory.store(entry);
        fileHistory.save();
    }

    public void windowClosing() {}

    public void dispose() {
        setFormatter(null);
        if (cache != null && cache.isFile()) {
            // Only delete the cache file if no other buffer is using it.
            for (Buffer buf : Editor.getBufferList()) {
                if (buf != this && buf.getCache() == cache)
                    return;
            }
            // Not in use. OK to delete.
            cache.delete();
        }
    }

    public final boolean canBeRestored() {
        final File file = getFile();
        if (file != null && file.isRemote())
            return false;
        if (this instanceof RemoteBuffer)
            return false;
        // Gone when its panel closes; not brought back either.
        if (isTransient())
            return false;
        switch (type) {
            case TYPE_NORMAL:
            case TYPE_ARCHIVE:
            case TYPE_DIRECTORY:
                return true;
            default:
                return false;
        }
    }

    /** What "alias foo here" names: the file, or a buffer's own location. */
    public String getAliasValue() {
        return getFile() != null ? getFile().netPath() : null;
    }

    /** A message header, or the line separating them from the body. Wrapping skips these. */
    public boolean isMessageHeader(Line line) {
        return false;
    }

    /** A mail or news message, whose diffs may be indented. */
    public boolean isMessage() {
        return false;
    }

    /** A file j keeps for itself, like a mail draft: not a recent file, and not saved with the others. */
    public boolean isManagedFile() {
        return false;
    }

    public final boolean isUntitled() {
        return isUntitled;
    }

    private boolean isTransient;

    /** Shown in the panel along the bottom, and gone when it closes. */
    public boolean isTransient() {
        return isTransient;
    }

    public final void setTransient(boolean b) {
        if (isTransient == b)
            return;
        isTransient = b;
        // Its background is shaded, or not now.
        if (formatter != null)
            formatter.reset();
    }

    /** What a transient buffer is, as the location bar and buffer lists show it: [Help]. */
    public String getTransientLabel() {
        return "[" + getMode().getTransientTag() + "]";
    }

    // Cache for getText().
    private record CachedText(long revision, SoftReference<String> text) {}

    private volatile CachedText srText;

    // Never returns null.
    public synchronized String getText() {
        final long revision = getTextRevision();
        final CachedText cached = srText;
        if (cached != null && cached.revision() == revision) {
            final String text = cached.text().get();
            if (text != null)
                return text;
        }
        StringBuilder sb = new StringBuilder(16384);
        Line line = getFirstLine();
        if (line != null) {
            String text = line.getText();
            if (text != null)
                sb.append(text);
            line = line.next();
            while (line != null) {
                text = line.getText();
                if (text != null) {
                    sb.append('\n');
                    sb.append(text);
                }
                line = line.next();
            }
        }
        final String text = sb.toString();
        // A writer can invalidate while this method holds the Buffer monitor.
        // The tag also rejects a stale store if an edit occurs after this check.
        if (getTextRevision() == revision)
            srText = new CachedText(revision, new SoftReference<>(text));
        return text;
    }

    public boolean isEmpty() {
        Line first = getFirstLine();
        if (first == null)
            return true;
        if (first.next() != null)
            return false;
        return first.length() == 0;
    }

    // Not under the buffer's lock: the layer takes that lock inside its own.
    private volatile VirtualTextLayer virtualText;
    private final Object virtualTextLock = new Object();

    /** Its virtual text, made when first asked for. */
    public final VirtualTextLayer getVirtualText() {
        VirtualTextLayer layer = virtualText;
        if (layer == null) {
            synchronized (virtualTextLock) {
                if (virtualText == null)
                    virtualText = new VirtualTextLayer(this);
                layer = virtualText;
            }
        }
        return layer;
    }

    /** Its virtual text, or null if it has none. */
    final VirtualTextLayer virtualTextIfAny() {
        final VirtualTextLayer layer = virtualText;
        return layer == null || layer.isEmpty() ? null : layer;
    }

    public int getDisplayHeight() {
        final VirtualTextLayer layer = virtualTextIfAny();
        final int rows = layer == null ? 0 : layer.totalRows();
        return (visibleLineCount + rows) * Display.getCharHeight();
    }

    // Returns cumulative height to top of target line, with the rows of
    // virtual text before it.
    public int getY(Line line) {
        Debug.assertTrue(!line.isHidden());
        final int charHeight = Display.getCharHeight();
        final VirtualTextLayer layer = virtualTextIfAny();
        final int rows = layer == null ? 0 : layer.rowsBefore(line);
        if (folded) {
            int y = 0;
            for (Line l = firstVisibleLine(); l != null; l = l.nextVisible()) {
                if (l == line)
                    break;
                else
                    y += charHeight;
            }
            return y + rows * charHeight;
        } else
            return (line.lineNumber() + rows) * charHeight;
    }

    public int getDisplayWidth() {
        return Display.getGutterWidth(this) + (getMaximumColumns() + 1) * Display.getCharWidth();
    }

    private int maxCols = 0;
    private boolean maxColsValid = false;

    public int getMaximumColumns() {
        if (maxCols == 0) {
            maxCols = calculateMaximumColumns();
            maxColsValid = true;
        }
        return maxCols;
    }

    private int calculateMaximumColumns() {
        if (getModeId() == BINARY_MODE)
            return getFirstLine().length();
        final int tabWidth = getTabWidth();
        int max = 0;
        for (Line line = getFirstLine(); line != null; line = line.next()) {
            int cols;
            if ((cols = getCol(line, line.length(), tabWidth)) > max)
                max = cols;
        }
        return max;
    }

    // Returns true if there was a change.
    public boolean validateMaximumColumns() {
        if (maxColsValid)
            return false;
        final int oldMaxCols = maxCols;
        maxCols = calculateMaximumColumns();
        maxColsValid = true;
        return maxCols != oldMaxCols;
    }

    public void setProperty(Property property, String value) {
        properties.setProperty(property, value);
    }

    public void setProperty(Property property, boolean value) {
        properties.setProperty(property, value);
    }

    public void setProperty(Property property, int value) {
        properties.setProperty(property, value);
    }

    boolean setPropertyFromString(Property property, String value) {
        return properties.setPropertyFromString(property, value);
    }

    boolean removeProperty(Property property) {
        return properties.removeProperty(property);
    }

    public String getStringProperty(Property property) {
        Object value = properties.getProperty(property);
        if (value instanceof String string)
            return string;
        if (mode != null)
            return mode.getStringProperty(property);
        return (String) property.getDefaultValue();
    }

    public int getIntegerProperty(Property property) {
        if (!property.isIntegerProperty())
            Debug.bug();
        Object value = properties.getProperty(property);
        if (value instanceof Integer i)
            return i.intValue();
        if (mode != null)
            return mode.getIntegerProperty(property);
        return ((Integer) property.getDefaultValue()).intValue();
    }

    public boolean getBooleanProperty(Property property) {
        if (!property.isBooleanProperty())
            Debug.bug();
        Object value = properties.getProperty(property);
        if (value == Boolean.TRUE)
            return true;
        if (value == Boolean.FALSE)
            return false;
        if (mode != null)
            return mode.getBooleanProperty(property);
        return ((Boolean) property.getDefaultValue()).booleanValue();
    }

    public final int getTabWidth() {
        return getIntegerProperty(Property.TAB_WIDTH);
    }

    public void setTabWidth(int tabWidth) {
        properties.setProperty(Property.TAB_WIDTH, tabWidth);
    }

    public final boolean getUseTabs() {
        return getBooleanProperty(Property.USE_TABS);
    }

    public final int getIndentSize() {
        return getIntegerProperty(Property.INDENT_SIZE);
    }

    public final void setIndentSize(int indentSize) {
        properties.setProperty(Property.INDENT_SIZE, indentSize);
    }

    private static final Cursor textCursor = Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR);

    public Cursor getDefaultCursor() {
        return textCursor;
    }

    public Cursor getDefaultCursor(Position pos) {
        if (pos == null || pos.getLine() instanceof ImageLine)
            return Cursor.getDefaultCursor();
        else
            return textCursor;
    }

    /**
     * The part of getStatusText a click on opens something with, as the
     * changelist of the change at the caret; null for none.
     */
    public String getStatusLink(Editor editor) {
        final Position dot = editor.getDotCopy();
        final SignsUpdater u = signsUpdater;
        return dot == null || u == null ? null : u.changelistAt(dot.getLine());
    }

    /** A click on getStatusLink's text, at x and y in c: the lists the change at the caret can move to, above it. */
    public void statusLinkClicked(Editor editor, java.awt.Component c, int x, int y) {
        ChangelistMenu.showAbove(editor, c, x, y);
    }

    public String getStatusText(Editor editor) {
        Debug.assertTrue(editor.getBuffer() == this);
        Position dot = editor.getDotCopy();
        if (dot == null)
            return null;
        final StringBuilder sb = new StringBuilder();
        if (vcsEntry != null) {
            sb.append(vcsEntry.getStatusText());
            // The changelist of the change at the caret.
            final String list = getStatusLink(editor);
            if (list != null)
                sb.append(" · ").append(list);
            sb.append("   ");
        }
        if (Editor.preferences().getBooleanProperty(Property.STATUS_BAR_DISPLAY_LINE_SEPARATOR)) {
            if (lineSeparator != null) {
                if (lineSeparator.equals("\n"))
                    sb.append("LF   ");
                else if (lineSeparator.equals("\r\n"))
                    sb.append("CR+LF   ");
                else if (lineSeparator.equals("\r"))
                    sb.append("CR   ");
            }
        }
        sb.append("Line ");
        sb.append(String.valueOf(dot.lineNumber() + 1));
        if (Editor.preferences().getBooleanProperty(Property.STATUS_BAR_DISPLAY_LINE_COUNT)) {
            sb.append(" of ");
            sb.append(String.valueOf(getLineCount()));
        }
        sb.append("  Col ");
        final Display display = editor.getDisplay();
        sb.append(String.valueOf(display.getAbsoluteCaretCol() + 1));
        if (getBooleanProperty(Property.WRAP))
            sb.append("   Wrap");
        if (Editor.isRecordingMacro())
            sb.append("   [Recording macro...]");
        return sb.toString();
    }

    public Expansion getExpansion(Position dot) {
        return new Expansion(dot, mode);
    }

    public void restoreView(Editor editor) {
        final Display display = editor.getDisplay();
        final View view = editor.getView(this);
        Debug.assertTrue(view != null);
        if (view != null) {
            view.resolve(this);
            editor.setDot(view.getDot() == null ? null : new Position(view.getDot()));
            editor.setMark(view.getMark() == null ? null : new Position(view.getMark()));
            editor.setSelection(view.getSelection());
            editor.setColumnSelection(view.isColumnSelection());
            display.setTopLine(view.getTopLine());
            display.setPixelsAboveTopLine(view.pixelsAboveTopLine);
            display.setShift(view.getShift());
            display.setCaretCol(view.getCaretCol());
        }
    }

    private VersionControlEntry vcsEntry;
    private boolean vcsChecked;

    public final VersionControlEntry getVCSEntry() {
        return vcsEntry;
    }

    /** The version control status of this buffer, as a VCS_ constant. */
    public final int getVCStatusKind() {
        return vcsEntry != null ? vcsEntry.getStatusKind() : VCS_UNKNOWN;
    }

    /** True once this buffer's version control status has been looked up. */
    public final boolean isVCSChecked() {
        return vcsChecked;
    }

    public final void checkVCS() {
        vcsEntry = VersionControl.getEntry(this);
        vcsChecked = true;
        repositoryChanged();
    }

    /**
     * What its file's repository says of it changed: its change marks, or
     * none, and its conflicts; then each follower told, the marks among
     * them. Its entry, which checkVCS reads, as it was.
     */
    public final void repositoryChanged() {
        VersionControl.attachSigns(this);
        Conflicts.attach(this);
        for (Follower f : followers)
            f.vcsChecked();
    }

    // Change marks from version control, and what works them out.
    private volatile Signs signs;
    private volatile SignsUpdater signsUpdater;

    /** The version control's change marks, drawn in place of j's own; null for j's, or with vcsSigns off. */
    public final Signs getSigns() {
        final Signs s = signs;
        return s != null && getBooleanProperty(Property.VCS_SIGNS) ? s : null;
    }

    public final void setSigns(Signs signs) {
        this.signs = signs;
    }

    // Its blame, once something wanted it.
    private Blame blame;

    public final Blame getBlame() {
        return blame;
    }

    public final void setBlame(Blame blame) {
        this.blame = blame;
    }

    // Its conflicts, while its file is unmerged.
    private Conflicts conflicts;

    public final Conflicts getConflicts() {
        return conflicts;
    }

    public final void setConflicts(Conflicts conflicts) {
        this.conflicts = conflicts;
    }

    public final SignsUpdater getSignsUpdater() {
        return signsUpdater;
    }

    /** What works the signs out, following it; null for j's own marks. */
    public final void setSignsUpdater(SignsUpdater updater) {
        if (signsUpdater != null)
            removeFollower(signsUpdater);
        signsUpdater = updater;
        if (updater == null)
            signs = null;
        else
            addFollower(updater);
    }

    /**
     * Looks up version control for every buffer that hasn't been checked.
     *
     * Not very efficient since we shell out once for every buffer, but
     * it is fine for a small buffer list.
     */
    public static void checkVCSForAllBuffers(final Runnable whenDone) {
        final List<Buffer> pending = new ArrayList<>();
        for (Buffer buf : Editor.getBufferList()) {
            if (buf != null && !buf.isVCSChecked() && buf.getFile() != null && !buf.getFile().isRemote())
                pending.add(buf);
        }
        if (pending.isEmpty())
            return;
        VersionControl.invalidate();
        Thread thread = Background.newThread("check version control", () -> {
            for (Buffer buf : pending) {
                try {
                    buf.checkVCS();
                }
                catch (Throwable e) {
                    Log.error(e);
                    // Don't let one bad file stop the rest.
                    buf.vcsChecked = true;
                }
            }
            if (whenDone != null)
                SwingUtilities.invokeLater(whenDone);
        });
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    public final boolean isKeyword(String s) {
        return mode.isKeyword(s);
    }
}
