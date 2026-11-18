/*
 * CompilationBuffer.java
 *
 * Copyright (C) 1998-2004 Peter Graves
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

package org.armedbear.j.mode.compilation;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Constants;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.Log;
import org.armedbear.j.MotionCommands;
import org.armedbear.j.Platform;
import org.armedbear.j.Position;
import org.armedbear.j.extension.EvalException;
import org.armedbear.j.extension.EvalRequest;
import org.armedbear.j.extension.EvalResult;
import org.armedbear.j.extension.Extensions;
import org.armedbear.j.util.ReaderThread;
import org.armedbear.j.util.Utilities;

public final class CompilationBuffer extends CompilationErrorBuffer
    implements Runnable {
    private String command;
    private String expandedCommand;
    private Position posEndOfBuffer;
    private File currentDir;
    private Process process;
    private int exitValue;
    private File exitValueFile;

    public CompilationBuffer(String command, File directory) {
        setCommand(command);
        currentDir = directory;
        mode = CompilationMode.getMode();
        if (!withWriteLock(() -> {
            appendLine("");
            renumber();
        }))
            return;
        setLoaded(true);
        posEndOfBuffer = new Position(getFirstLine(), 0);
    }

    @Override
    public synchronized final void initialize() {
        setTitle(expandedCommand = expandCommand(command));
        setInitialized(true);
    }

    public final void setCommand(String command) {
        this.command = command;
    }

    public final int exitValue() {
        return exitValue;
    }

    @Override
    public void empty() {
        if (!withWriteLock(() -> {
            super.empty();
            appendLine("");
            renumber();
            setLoaded(true);
            posEndOfBuffer = new Position(getFirstLine(), 0);
            setCurrentError(null);
        }))
            return;
        for (Editor ed : Editor.getEditorList()) {
            if (ed.getBuffer() == this) {
                ed.setDot(getFirstLine(), 0);
                ed.setTopLine(getFirstLine());
                ed.setMark(null);
            }
        }
    }

    @Override
    public void run() {
        long start = System.currentTimeMillis();
        if (expandedCommand.startsWith("(")) {
            // A form: the client redirects the runtime's standard output for us,
            // which is what the with-output-to-string wrapper used to do here.
            try {
                EvalResult result = Extensions.session()
                    .evalSync(
                        EvalRequest.of(expandedCommand)
                            .origin("compile")
                            .captureOutput(true)
                    );
                appendLater(result.display());
            }
            catch (EvalException e) {
                Log.debug(e);
            }
        } else {
            startProcess();
            if (process != null) {
                CompilationBufferReaderThread stdoutThread =
                    new CompilationBufferReaderThread(process.getInputStream());
                stdoutThread.start();
                CompilationBufferReaderThread stderrThread =
                    new CompilationBufferReaderThread(process.getErrorStream());
                stderrThread.start();
                try {
                    exitValue = process.waitFor();
                    if (exitValueFile != null && exitValueFile.isFile()) {
                        exitValue = getExitValueFromFile(exitValueFile);
                        exitValueFile.delete();
                        exitValueFile = null;
                    }
                    stdoutThread.join();
                    stderrThread.join();
                    long elapsed = System.currentTimeMillis() - start;
                    StringBuilder sb = new StringBuilder();
                    sb.append("\nCompilation ");
                    if (exitValue == 0) {
                        sb.append("finished (");
                        sb.append(String.valueOf(elapsed));
                        sb.append(" milliseconds)");
                    } else
                        sb.append("exited abnormally");
                    sb.append("\n");
                    appendLater(sb.toString());
                }
                catch (InterruptedException e) {
                    Log.error(e);
                }
            } else
                appendLater("Unable to start compilation process\n");
        }
        Editor.getTagFileManager().setEnabled(true);
    }

    private void startProcess() {
        process = null;
        exitValue = -1;
        try {
            ArrayList<String> list = new ArrayList<>();
            if (Platform.isPlatformWindows()) {
                list.add("cmd.exe");
                list.add("/c");
                list.addAll(Utilities.tokenize(expandedCommand));
            } else {
                // Not Windows. Assume Unix.
                if (Utilities.haveJpty()) {
                    exitValueFile = Utilities.getTempFile();
                    list.add(Utilities.jptyPath());
                    list.add("/bin/sh");
                    list.add("-c");
                    list.add(
                        "(" + expandedCommand + "); echo $? > "
                            + Utilities.maybeQuote(exitValueFile.canonicalPath())
                    );
                } else {
                    list.add("/bin/sh");
                    list.add("-c");
                    list.add(expandedCommand);
                }
            }
            process = new ProcessBuilder(list)
                .directory(new java.io.File(currentDir.canonicalPath()))
                .start();
        }
        catch (IOException e) {
            Log.error(e);
            appendLater(e + "\n");
        }
    }

    private String expandCommand(String s) {
        int length = s.length();
        StringBuilder sb = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < length; i++) {
            char c = s.charAt(i);
            if (inQuote) {
                sb.append(c);
                if (c == '"')
                    inQuote = false;
            } else {
                // Not in quote.
                if (c == '"') {
                    sb.append(c);
                    inQuote = true;
                } else if (c == 'h') {
                    boolean replaced = false;
                    if (s.regionMatches(i, "here", 0, 4)) {
                        // "here" must be delimited by spaces.
                        if (i == 0 || s.charAt(i - 1) == ' ') {
                            if (i + 4 == length || s.charAt(i + 4) == ' ') {
                                File file = parentBuffer.getFile();
                                if (file != null) {
                                    sb.append(Utilities.maybeQuote(file.canonicalPath()));
                                    replaced = true;
                                }
                            }
                        }
                    }
                    if (replaced)
                        i += 3;
                    else
                        sb.append(c);
                } else
                    sb.append(c);
            }
        }
        return sb.toString();
    }

    private int getExitValueFromFile(File file) {
        int ret = -1;
        if (file != null) {
            try {
                InputStream inputStream = file.getInputStream();
                BufferedReader reader =
                    new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8));
                String s = reader.readLine();
                reader.close();
                try {
                    ret = Integer.parseInt(s);
                }
                catch (NumberFormatException ignored) {}
            }
            catch (IOException e) {
                Log.debug(e);
            }
        }
        return ret;
    }

    public static void killCompilation() {
        for (Buffer buf : Editor.getBufferList()) {
            if (buf instanceof CompilationBuffer compilationBuffer) {
                compilationBuffer.killProcess();
                break;
            }
        }
    }

    private synchronized void killProcess() {
        if (process != null) {
            process.destroy();
            try {
                process.waitFor();
                process = null;
            }
            catch (InterruptedException e) {
                Log.error(e);
            }
        }
    }

    @Override
    public void dispose() {
        setFormatter(null);
        killProcess();
    }

    private void appendLater(final String s) {
        Runnable runnable = () -> {
            Position pos = posEndOfBuffer;
            insertString(pos, s);
            if (needsRenumbering())
                renumber();
            for (Editor ed : Editor.getEditorList()) {
                if (ed.getBuffer() == CompilationBuffer.this) {
                    MotionCommands.eob(ed);
                    ed.getDisplay().setReframe(-2);
                    ed.setUpdateFlag(Constants.REPAINT);
                    ed.updateDisplay();
                }
            }
            resetUndo();
        };
        SwingUtilities.invokeLater(runnable);
    }

    @Override
    public String getFileNameForDisplay() {
        return getTitle();
    }

    @Override
    public File getCurrentDirectory() {
        return currentDir;
    }

    public void setCurrentDirectory(File directory) {
        currentDir = directory;
    }

    // For the buffer list.
    @Override
    public String toString() {
        return command;
    }

    private class CompilationBufferReaderThread extends ReaderThread {
        public CompilationBufferReaderThread(InputStream inputStream) {
            super(inputStream);
        }

        @Override
        public void update(final String s) {
            appendLater(s);
        }
    }
}
