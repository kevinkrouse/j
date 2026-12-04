/*
 * IdleThread.java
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

import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import org.armedbear.j.util.Utilities;

public class IdleThread extends Thread {
    private List<IdleThreadTask> tasks = new ArrayList<>();

    private static IdleThread idleThread;

    private IdleThread() {
        super("idle");
    }

    public static synchronized IdleThread getInstance() {
        if (idleThread == null)
            startIdleThread();
        return idleThread;
    }

    public static synchronized void startIdleThread() {
        if (idleThread == null) {
            idleThread = new IdleThread();
            idleThread.init();
            idleThread.setPriority(Thread.MIN_PRIORITY);
            idleThread.setDaemon(true);
            idleThread.start();
        }
    }

    public static synchronized void runFollowContextTask(IdleThreadTask task) {
        if (followContextTask == null) {
            followContextTask = task;
            followContextTask.run();
            if (idleThread != null)
                idleThread.addTask(followContextTask);
        }
    }

    public static synchronized void killFollowContextTask() {
        if (followContextTask != null) {
            if (idleThread != null)
                idleThread.removeTask(followContextTask);
            followContextTask = null;
        }
    }

    private synchronized void init() {
        addTask(parseBuffersTask);
        addTask(updateHorizontalScrollBarsTask);
        addTask(updateSidebarTask);
        addTask(gcTask);
        addTask(autosaveTask);
        addTask(autoSaveTask);
        addTask(pruneBackupsTask);
        addTask(saveStateTask);
        addTask(tagCurrentDirectoryTask);
        if (Editor.isDebugEnabled())
            addListThreadsTask();
    }

    private synchronized IdleThreadTask getTask(int index) {
        if (index < 0 || index >= tasks.size())
            return null;
        return tasks.get(index);
    }

    private synchronized void addTask(IdleThreadTask task) {
        tasks.add(task);
    }

    public synchronized void maybeAddTask(IdleThreadTask task) {
        for (int i = tasks.size(); i-- > 0;) {
            if (tasks.get(i) == task)
                return; // Already added.
        }
        tasks.add(task);
    }

    private synchronized void removeTask(IdleThreadTask task) {
        tasks.remove(task);
    }

    @Override
    public void run() {
        while (true) {
            try {
                Thread.sleep(500);
            }
            catch (InterruptedException e) {
                // Nothing stops this thread: an interrupt only cuts the nap short.
            }
            final long lastEventMillis = Dispatcher.getLastEventMillis();
            final long idle = System.currentTimeMillis() - lastEventMillis;
            if (idle > 500) {
                int i = 0;
                IdleThreadTask task;
                while ((task = getTask(i++)) != null) {
                    if (task.getIdle() == 0)
                        ;
                    else if (idle > task.getIdle())
                        task.run();
                    if (Dispatcher.getLastEventMillis() != lastEventMillis)
                        break; // User has done something.
                }
            }
        }
    }

    private Runnable updateSidebarRunnable = () -> {
        Sidebar.refreshSidebarInAllFrames();
    };

    private IdleThreadTask updateSidebarTask = new IdleThreadTask(updateSidebarRunnable, 500, true);

    private Runnable parseBuffersRunnable = () -> {
        for (Buffer buf : Editor.getBufferList()) {
            if (!buf.needsParsing())
                continue;
            boolean changed = false;
            try {
                buf.lockRead();
            }
            catch (InterruptedException e) {
                Log.error(e);
                return;
            }
            try {
                final Formatter current = buf.getFormatter();
                if (current != null)
                    changed = current.parseBuffer();
            }
            finally {
                buf.unlockRead();
            }
            if (changed)
                buf.repaint();
        }
    };

    private IdleThreadTask parseBuffersTask = new IdleThreadTask(parseBuffersRunnable, 500, false);

    private Runnable updateHorizontalScrollBarsRunnable = () -> {
        for (Editor ed : Editor.getEditorList()) {
            if (ed.getHorizontalScrollBar() != null) {
                Buffer buf = ed.getBuffer();
                if (buf != null) {
                    if (buf.validateMaximumColumns())
                        ed.updateHorizontalScrollBar();
                }
            }
        }
    };

    private IdleThreadTask updateHorizontalScrollBarsTask =
            new IdleThreadTask(updateHorizontalScrollBarsRunnable, 500, true);

    private Runnable autosaveRunnable = () -> {
        Editor editor = Editor.currentEditor();
        if (editor == null)
            return;
        Buffer buffer = editor.getBuffer();
        if (buffer != null)
            buffer.autosave();
    };

    private IdleThreadTask autosaveTask = new IdleThreadTask(autosaveRunnable, 2000, false);

    // Real saves: the task runs once the user has stopped for a second,
    // and AutoSave.onIdle() applies each buffer's own onIdle time.
    private Runnable autoSaveRunnable = () -> {
        AutoSave.onIdle();
    };

    private IdleThreadTask autoSaveTask = new IdleThreadTask(autoSaveRunnable, 1000, false);

    private Runnable pruneBackupsRunnable = new Runnable() {
        private long lastRun = 0;

        @Override
        public void run() {
            // Once an hour; the pruner itself does nothing when the
            // property is 0.
            if (System.currentTimeMillis() - lastRun < 60 * 60 * 1000L)
                return;
            lastRun = System.currentTimeMillis();
            int deleted = Utilities.pruneBackups();
            if (deleted > 0)
                Log.debug("pruneBackups deleted " + deleted + " backup file(s)");
        }
    };

    private IdleThreadTask pruneBackupsTask = new IdleThreadTask(pruneBackupsRunnable, 30000, false);

    private Runnable saveStateRunnable = new Runnable() {
        private long lastRun = 0;

        @Override
        public void run() {
            Debug.assertTrue(SwingUtilities.isEventDispatchThread());
            if (Dispatcher.getLastEventMillis() > lastRun) {
                Editor editor = Editor.currentEditor();
                if (editor != null)
                    editor.saveState();
                RecentFiles.getInstance().save();
                lastRun = System.currentTimeMillis();
            }
        }
    };

    private IdleThreadTask saveStateTask = new IdleThreadTask(saveStateRunnable, 5000, true);

    private IdleThreadTask gcTask = new GarbageCollectionTask();

    private IdleThreadTask tagCurrentDirectoryTask = new TagCurrentDirectoryTask();

    private static IdleThreadTask followContextTask;

    private void addListThreadsTask() {
        Runnable listThreadsRunnable = new Runnable() {
            private long lastRun = 0;

            @Override
            public void run() {
                int minutes = Editor.preferences().getIntegerProperty(Property.LIST_THREADS);
                if (minutes > 0) {
                    long millis = minutes * 60000L;
                    if (System.currentTimeMillis() - lastRun > millis) {
                        Debug.listThreads();
                        lastRun = System.currentTimeMillis();
                    }
                }
            }
        };
        addTask(new IdleThreadTask(listThreadsRunnable, 10000, true));
    }
}
