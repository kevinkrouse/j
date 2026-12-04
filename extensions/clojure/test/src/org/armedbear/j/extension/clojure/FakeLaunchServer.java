/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * A launcher for the launch tests, run as its own JVM:
 * {@code serve PORTFILE|- flood|quiet announce|silent} listens on a random
 * loopback port and answers each connection "pong"; {@code spawn MODE ...}
 * runs a mode as its child and waits; {@code orphan PORTFILE} leaves a server
 * behind; {@code report-from SOURCE PORTFILE} reports another server's port;
 * {@code fail} exits 3; {@code silent} never becomes ready.
 */
public final class FakeLaunchServer {
    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "serve" -> serve(args[1], args[2].equals("flood"), args[3].equals("announce"));
            // Reports another server's port, read from a file, as its own: lets a
            // test own a process while an in-process fake answers nREPL.
            case "report-from" -> {
                Files.writeString(Path.of(args[2]), Files.readString(Path.of(args[1])).strip());
                System.out.println("reported");
                System.out.flush();
                Thread.sleep(Long.MAX_VALUE);
            }
            // A wrapper that starts the server and exits at once, so the server is
            // reparented away from the launcher before anything could see it.
            case "orphan" -> {
                String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
                String server = "'" + java + "' -cp '" + System.getProperty("java.class.path") + "' "
                        + FakeLaunchServer.class.getName() + " serve '" + args[1] + "' quiet silent";
                new ProcessBuilder("sh", "-c", server + " >/dev/null 2>&1 &").inheritIO().start().waitFor();
                Thread.sleep(Long.MAX_VALUE);
            }
            case "spawn" -> spawn(args);
            case "fail" -> {
                System.err.println("boom: no such alias");
                System.exit(3);
            }
            case "silent" -> Thread.sleep(Long.MAX_VALUE);
            default -> throw new IllegalArgumentException(args[0]);
        }
    }

    private static void serve(String portFile, boolean flood, boolean announce) throws Exception {
        ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        int port = server.getLocalPort();
        if (flood) {
            flood(System.out, 'o');
            flood(System.err, 'e');
        }
        if (!portFile.equals("-"))
            Files.writeString(Path.of(portFile), Integer.toString(port));
        if (announce) {
            System.out.println("nREPL server started on port " + port + " on host 127.0.0.1 - nrepl://127.0.0.1:" + port);
            System.out.flush();
        }
        while (true) {
            try (Socket socket = server.accept()) {
                socket.getOutputStream().write("pong".getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    /** Writes continuously with no pause, so a reader that waits for a quiet pipe never gets one. */
    private static void flood(PrintStream stream, char c) {
        byte[] block = new byte[64 * 1024];
        for (int i = 0; i < block.length; i++)
            block[i] = (byte) (i % 100 == 99 ? '\n' : c);
        Thread thread = new Thread(() -> {
            OutputStream out = stream;
            try {
                while (true) {
                    out.write(block);
                    out.flush();
                }
            } catch (IOException ignored) {
            }
        });
        thread.setDaemon(true);
        thread.start();
    }

    private static void spawn(String[] args) throws Exception {
        // spawn MODE ARGS...: the child runs this launcher's MODE, and the parent waits for it.
        List<String> child = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), FakeLaunchServer.class.getName()));
        for (int i = 1; i < args.length; i++)
            child.add(args[i]);
        Process process = new ProcessBuilder(child).inheritIO().start();
        System.err.println("child=" + process.pid());
        process.waitFor();
    }
}
