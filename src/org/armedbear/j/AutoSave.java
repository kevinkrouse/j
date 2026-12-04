/*
 * AutoSave.java
 *
 * Copyright (C) 2026 Kevin Krouse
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

import java.awt.Dialog;
import java.awt.Window;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import javax.swing.SwingUtilities;

/**
 * Real saves, triggered the way VS Code's are, beside the shadow copies
 * {@link Autosave} keeps: the file itself is written, as the save command
 * would write it. The autoSave property picks the trigger:
 *
 * <pre>
 *   none                never
 *   onIdle              save all modified files after 15 seconds idle
 *   onIdle:millis       the same, with the idle time given
 *   onFocusChange       save a buffer when the editor leaves it
 *   onWindowChange      save all modified files when a window deactivates
 * </pre>
 *
 * A blank value means onIdle; anything unrecognized means none. The scopes
 * are VS Code's: the idle sweep and the window sweep take every modified
 * file, while onFocusChange takes only the buffer being left.
 *
 * <p>Idle means no input anywhere in j, the same clock the shadow autosave
 * uses: a buffer is saved once the user has stopped typing for its own
 * onIdle time. The property is read per buffer, so a mode can set its own.
 */
public final class AutoSave {
    public static final String NONE = "none";
    public static final String ON_IDLE = "onIdle";
    public static final String ON_FOCUS_CHANGE = "onFocusChange";
    public static final String ON_WINDOW_CHANGE = "onWindowChange";

    // Like IntelliJ's 15 seconds.
    public static final long DEFAULT_IDLE_MILLIS = 15000;

    // Buffers auto save must leave alone, keyed to the mod count that made
    // them so: a failed save, or changes the user chose to discard. A later
    // edit bumps the mod count and lifts the ban. Weak so a killed buffer
    // is forgotten.
    private static final Map<Buffer, Integer> suppressed =
            Collections.synchronizedMap(new WeakHashMap<Buffer, Integer>());

    private AutoSave() {}

    /** The changes the user chose to discard: called when the answer to
     *  "save your changes before closing?" is no. */
    public static void discard(Buffer buffer) {
        suppressed.put(buffer, buffer.getModCount());
    }

    private static boolean suppressed(Buffer buffer) {
        Integer modCount = suppressed.get(buffer);
        return modCount != null && modCount == buffer.getModCount();
    }

    /**
     * An autoSave value as a trigger and an idle time: the trigger one of
     * the constants above, and the time as a string, -1 unless the trigger
     * is onIdle.
     */
    public static String[] spec(String value) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty() || v.equalsIgnoreCase(ON_IDLE))
            return new String[] { ON_IDLE, String.valueOf(DEFAULT_IDLE_MILLIS) };
        if (v.equalsIgnoreCase(ON_FOCUS_CHANGE))
            return new String[] { ON_FOCUS_CHANGE, "-1" };
        if (v.equalsIgnoreCase(ON_WINDOW_CHANGE))
            return new String[] { ON_WINDOW_CHANGE, "-1" };
        if (v.regionMatches(true, 0, ON_IDLE + ":", 0, ON_IDLE.length() + 1)) {
            try {
                long millis = Long.parseLong(v.substring(ON_IDLE.length() + 1).trim());
                if (millis > 0)
                    return new String[] { ON_IDLE, String.valueOf(millis) };
            }
            catch (NumberFormatException ignored) {}
        }
        return new String[] { NONE, "-1" };
    }

    /** The idle sweep, from the idle thread: every modified file buffer
     *  whose own autoSave is onIdle and whose time has come. */
    public static void onIdle() {
        final long idle = System.currentTimeMillis() - Dispatcher.getLastEventMillis();
        for (Buffer buffer : Editor.getBufferList()) {
            if (!saves(buffer))
                continue;
            final String[] spec = spec(buffer.getStringProperty(Property.AUTO_SAVE));
            if (!ON_IDLE.equals(spec[0]))
                continue;
            if (idle < Long.parseLong(spec[1]))
                continue;
            SwingUtilities.invokeLater(() -> save(buffer));
        }
    }

    /** The focus trigger, from Editor.deactivate: the buffer being left. */
    public static void onFocusChange(Buffer buffer) {
        if (!saves(buffer))
            return;
        if (!ON_FOCUS_CHANGE.equals(spec(buffer.getStringProperty(Property.AUTO_SAVE))[0]))
            return;
        save(buffer);
    }

    /** The window trigger, from Frame.windowDeactivated: every modified
     *  file, each under its own property. */
    public static void onWindowChange() {
        for (Buffer buffer : Editor.getBufferList()) {
            if (!saves(buffer))
                continue;
            if (!ON_WINDOW_CHANGE.equals(spec(buffer.getStringProperty(Property.AUTO_SAVE))[0]))
                continue;
            save(buffer);
        }
    }

    // Untitled is skipped: an automatic save-as would prompt nobody is
    // there to answer.
    private static boolean saves(Buffer buffer) {
        if (buffer == null
                || !buffer.isModified()
                || buffer.getType() != Buffer.TYPE_NORMAL
                || buffer.isUntitled()
                || buffer.isReadOnly()
                || buffer.isLocked()
                || buffer.getModeId() == Constants.CHECKIN_MODE
                || suppressed(buffer))
            return false;
        File file = buffer.getFile();
        if (file == null || !file.isLocal())
            return true;
        // An external edit is the user's to notice, not ours to overwrite.
        return file.lastModified() == buffer.getLastModified();
    }

    private static void save(Buffer buffer) {
        // Conditions may have changed since the idle thread checked.
        if (!saves(buffer) || !Editor.getBufferList().contains(buffer))
            return;
        // A modal dialog owns the moment: its answer might be "no", and a
        // failed save would stack dialogs in its event loop.
        for (Window window : Window.getWindows()) {
            if (window instanceof Dialog dialog && dialog.isModal() && dialog.isShowing())
                return;
        }
        if (buffer.getBooleanProperty(Property.REMOVE_TRAILING_WHITESPACE))
            buffer.removeTrailingWhitespace(true);
        if (buffer.saveAuto())
            Log.debug("autoSave saved " + buffer.getFile().canonicalPath());
        else
            suppressed.put(buffer, buffer.getModCount());
    }
}
