/*
 * ClojureAbclCoexistenceTest.java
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
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */

package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.HeadlessException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Command;
import org.armedbear.j.CommandTable;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.EditorList;
import org.armedbear.j.Frame;
import org.armedbear.j.Preferences;
import org.armedbear.j.Property;
import org.armedbear.j.extension.EditorHooks;
import org.armedbear.j.extension.ExtensionContext;
import org.armedbear.j.extension.Extensions;
import org.armedbear.j.extension.FenceHandler;
import org.armedbear.j.extension.KeyMapProvider;
import org.armedbear.j.extension.LanguageClient;
import org.armedbear.j.extension.Opener;
import org.armedbear.j.mode.lisp.LispMode;
import org.armedbear.j.mode.lisp.LispShellBuffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ABCL and Clojure loaded together, in both orders (CLOJURE-MODE.md, Phase 3
 * tests): the global language client stays ABCL's while the {@code clj*}
 * commands target their project's nREPL, and Common Lisp Eval Region / Eval
 * Defun with a Clojure REPL in the other editor report that no Lisp shell is
 * running instead of writing into nREPL.
 *
 * <p>Loading goes through the real {@link Extensions#load()} with
 * {@link Extensions#DIRECTORY_PROPERTY} pointed at a temporary directory that
 * links only the built extension being loaded, so each call initializes one
 * extension and the order is the test's. One wrinkle is particular to this
 * suite: the Clojure extension's own classes and its {@code META-INF/services}
 * sit on the test class path, and every extension loader delegates to that
 * class path first, so loading <em>any</em> directory also discovers the
 * Clojure extension. The {@code disabledExtensions} preference -- the
 * production switch {@code Extensions.load} already honors -- keeps it out of
 * the directory where it does not belong. The same delegation means
 * {@code clj*} command owners resolve to the very classes this test sees, so
 * they are compared by identity; the ABCL client, which lives only in its jar's
 * child loader, is identified by class name, never {@code instanceof} (a second
 * copy in a child loader is a different runtime class, as core's
 * ExtensionLoadingTest notes). Nothing here evaluates Lisp, so no ABCL
 * interpreter boots in any loader.
 */
public class ClojureAbclCoexistenceTest {
    private static final String ABCL_CLIENT = "org.armedbear.j.extension.abcl.AbclClient";

    private static Path builtExtensions;

    @BeforeAll
    static void findTheBuiltExtensions() {
        // Directories (and with them the runtime-profile store the Clojure
        // runtime opens on initialize) point at a scratch home, never the user's.
        EditorHarness.useScratchHome();
        Path dir = Path.of("build", "lib", "extensions").toAbsolutePath();
        builtExtensions = Files.isDirectory(dir.resolve("abcl")) && Files.isDirectory(dir.resolve("clojure"))
                ? dir : null;
    }

    @BeforeEach
    void requireTheBuiltTree() {
        assumeTrue(builtExtensions != null,
                "build/lib/extensions/{abcl,clojure} not built (run `bb test-extensions`)");
        Extensions.shutdown();
    }

    @AfterEach
    void unload() {
        Editor.preferences().removeProperty(Property.DISABLED_EXTENSIONS.key());
        Extensions.shutdown();
    }

    /** Extensions.load() over a directory holding only {@code name}, the rest disabled. */
    private static void loadOnly(Path scratch, String name, String disabled) throws Exception {
        Path parent = Files.createDirectories(scratch.resolve("only-" + name));
        Path link = parent.resolve(name);
        if (!Files.exists(link))
            Files.createSymbolicLink(link, builtExtensions.resolve(name));
        load(parent, disabled);
    }

    private static void load(Path directory, String disabled) {
        Preferences preferences = Editor.preferences();
        if (disabled == null)
            preferences.removeProperty(Property.DISABLED_EXTENSIONS.key());
        else
            preferences.setProperty(Property.DISABLED_EXTENSIONS, disabled);
        System.setProperty(Extensions.DIRECTORY_PROPERTY, directory.toString());
        try {
            Extensions.load();
        }
        finally {
            System.clearProperty(Extensions.DIRECTORY_PROPERTY);
            preferences.removeProperty(Property.DISABLED_EXTENSIONS.key());
        }
    }

    private static void assertGlobalClientIsAbcl() {
        LanguageClient client = Extensions.languageClient();
        String name = client.getClass().getName();
        assertEquals(ABCL_CLIENT, name, "the global default must stay ABCL");
        assertFalse(name.contains("clojure"), name);
        assertEquals("abcl", client.getName());
        assertTrue(client.isAvailable());
        // The class is the ABCL extension's, from its own child loader -- not
        // the class path this suite (and the Clojure extension) shares. Each
        // load makes a fresh loader, so compare loaders, not Class identity
        // with Extensions.findClass, which answers from the first one.
        assertNotNull(Extensions.findClass(ABCL_CLIENT));
        ClassLoader loader = client.getClass().getClassLoader();
        assertTrue(loader != ClojureExtension.class.getClassLoader() && loader != Extensions.class.getClassLoader(),
                "the ABCL client must come from its extension's loader");
        // Loading neither extension boots a runtime.
        assertFalse(Extensions.session().isReady(), "loading woke ABCL");
    }

    private static void assertCljCommandsTargetClojure() {
        String[][] expected = {
            {"cljConnect", "connect"},
            {"cljDisconnect", "disconnect"},
            {"cljEvalRegion", "evalRegion"},
            {"cljEvalDefn", "evalDefn"},
        };
        Class<?>[] owners = {ClojureCommands.class, ClojureCommands.class,
            ClojureSourceCommands.class, ClojureSourceCommands.class};
        for (int i = 0; i < expected.length; i++) {
            Command command = CommandTable.getCommand(expected[i][0]);
            assertNotNull(command, expected[i][0] + " was not registered");
            assertSame(owners[i], command.getDeclaringClass(), expected[i][0]);
        }
        // And the Common Lisp entry points stay core's, bound to LispMode.
        assertNotNull(CommandTable.getCommand("evalRegionLisp"));
        assertNotNull(CommandTable.getCommand("evalDefunLisp"));
    }

    @Test
    void abclFirstThenClojureKeepsAbclTheGlobalDefault(@TempDir Path scratch) throws Exception {
        loadOnly(scratch, "abcl", "clojure");
        assertEquals(List.of("abcl"), Extensions.loadedNames());
        assertGlobalClientIsAbcl();

        loadOnly(scratch, "clojure", null);
        assertEquals(List.of("abcl", "clojure"), Extensions.loadedNames());
        assertGlobalClientIsAbcl();
        assertCljCommandsTargetClojure();
        assertNotNull(ClojureExtension.runtime(), "clj* commands reach their nREPL through the extension's runtime");
    }

    @Test
    void clojureFirstThenAbclEndsWithAbclTheGlobalDefault(@TempDir Path scratch) throws Exception {
        loadOnly(scratch, "clojure", null);
        assertEquals(List.of("clojure"), Extensions.loadedNames());
        // Clojure alone leaves the slot empty: it never registers a client.
        assertSame(LanguageClient.NONE, Extensions.languageClient(),
                "the Clojure extension registered a global language client");
        assertSame(EditorHooks.NONE, Extensions.hooks(),
                "the Clojure extension registered global hooks");
        assertCljCommandsTargetClojure();

        loadOnly(scratch, "abcl", "clojure");
        assertEquals(List.of("clojure", "abcl"), Extensions.loadedNames());
        assertGlobalClientIsAbcl();
        assertCljCommandsTargetClojure();
    }

    @Test
    void theWholeBuiltTreeKeepsAbclTheGlobalDefault() {
        // Unfiltered, as j itself loads: every bundled extension, and (by the
        // class-path delegation above) Clojure discovered both before ABCL, in
        // abcl's own directory, and after it, in its own.
        load(builtExtensions, null);
        assertTrue(Extensions.loadedNames().containsAll(List.of("abcl", "clojure")),
                "loaded: " + Extensions.loadedNames());
        assertGlobalClientIsAbcl();
        assertCljCommandsTargetClojure();
    }

    @Test
    void theClojureExtensionRegistersOnlyCommands() {
        // The extension in isolation, against a context that records every
        // call: whichever order it loads in, it never asks for a global slot.
        List<String> calls = new ArrayList<>();
        ExtensionContext context = new ExtensionContext() {
            @Override
            public void registerCommand(String name, Class<?> owner, String methodName) {
                calls.add("command " + name);
            }

            @Override
            public void registerCommand(String name, Class<?> owner, String methodName, String alias) {
                calls.add("command " + name + " " + alias);
            }

            @Override
            public void registerLanguageClient(LanguageClient client) {
                calls.add("languageClient " + client);
            }

            @Override
            public void registerHooks(EditorHooks hooks) {
                calls.add("hooks " + hooks);
            }

            @Override
            public void registerOpener(Opener opener) {
                calls.add("opener " + opener);
            }

            @Override
            public void registerKeyMapProvider(KeyMapProvider provider) {
                calls.add("keyMaps " + provider);
            }

            @Override
            public void registerFenceHandler(FenceHandler handler) {
                calls.add("fenceHandler " + handler);
            }

            @Override
            public ClassLoader getClassLoader() {
                return ClojureExtension.class.getClassLoader();
            }

            @Override
            public Preferences getPreferences() {
                return Editor.preferences();
            }
        };
        ClojureExtension extension = new ClojureExtension();
        try {
            extension.initialize(context);
        }
        finally {
            extension.shutdown();
        }
        assertTrue(calls.contains("command cljConnect"), calls.toString());
        assertTrue(calls.contains("command cljEvalRegion"), calls.toString());
        for (String call : calls)
            assertTrue(call.startsWith("command clj"), "the Clojure extension registered more than commands: " + call);
    }

    @Test
    void commonLispEvalWithAClojureReplInTheOtherEditorReportsNoShell(@TempDir Path scratch) throws Exception {
        loadOnly(scratch, "abcl", "clojure");
        loadOnly(scratch, "clojure", null);
        assertGlobalClientIsAbcl();
        ClojureRuntime runtime = ClojureExtension.runtime();
        assertNotNull(runtime);

        try (FakeNreplServer server = new FakeNreplServer()) {
            NreplSession session = runtime.connect("coexist", server.endpoint());
            session.ready().toCompletableFuture().get(5, TimeUnit.SECONDS);
            ClojureReplBuffer repl = runtime.replConsole("coexist").orElseThrow();
            if (!Editor.getBufferList().contains(repl))
                repl.relink();

            EditorHarness other = EditorHarness.create("");
            other.showBuffer(repl);
            EditorHarness source = EditorHarness.create("(defun f () 1)\n").mode(LispMode.getMode());
            Frame frame = pair(other.editor(), source.editor());
            try {
                assertSame(source.editor(), Editor.currentEditor());
                assertSame(repl, source.editor().getOtherEditor().getBuffer(),
                        "precondition: the Clojure REPL is in the other editor");
                assertEquals(null, LispShellBuffer.findLisp(null), "precondition: no real CL shell exists");
                flushConsoles();
                String before = text(repl);

                // Eval Region, then Eval Defun. Headless, "No Lisp shell is
                // running" cannot open its dialog, so the report surfaces as the
                // dialog's HeadlessException; it is raised only on the no-shell
                // branch, before anything is sent anywhere.
                source.editor().setMark(0, 0);
                source.cursor(0, 14);
                assertReportsNoShell(assertThrows(HeadlessException.class, LispMode::evalRegionLisp));
                source.editor().setMark(null);
                source.cursor(0, 3);
                assertReportsNoShell(assertThrows(HeadlessException.class, LispMode::evalDefunLisp));

                // Never into nREPL: the transcript is unchanged, and the next
                // eval the server sees is the sentinel sent after the CL commands.
                flushConsoles();
                assertEquals(before, text(repl), "Common Lisp eval wrote into the Clojure REPL");
                session.eval(NreplSession.Role.USER, new NreplSession.Evaluation(":coexistence-sentinel"));
                assertEquals(":coexistence-sentinel", server.next("eval").get("code"),
                        "Common Lisp eval reached the nREPL server");
                server.assertHealthy();
                source.assertText("(defun f () 1)\n");
            }
            finally {
                unpair(other.editor(), source.editor());
                source.close();
                other.close();
                runtime.disconnect("coexist");
                repl.dispose();
                Editor.getBufferList().remove(repl);
            }
        }
    }

    private static void assertReportsNoShell(HeadlessException e) {
        List<String> frames = Arrays.stream(e.getStackTrace())
                .map(f -> f.getClassName() + "." + f.getMethodName()).toList();
        assertTrue(frames.contains("org.armedbear.j.MessageDialog.showMessageDialog"), frames.toString());
        assertTrue(frames.contains("org.armedbear.j.mode.lisp.LispMode.getLispShellEditor"), frames.toString());
    }

    /**
     * Headless j has no Frame, and "the other editor" is the Frame's notion.
     * A Frame shell is made without running the AWT constructors (which refuse
     * to run headless) and given exactly the two editors -- all that
     * {@code Frame.getOtherEditor} consults for a two-window split.
     */
    private static Frame pair(Editor first, Editor second) throws Exception {
        @SuppressWarnings("removal")
        Constructor<?> shell = sun.reflect.ReflectionFactory.getReflectionFactory()
                .newConstructorForSerialization(Frame.class, Object.class.getDeclaredConstructor());
        Frame frame = (Frame) shell.newInstance();
        EditorList editors = new EditorList();
        editors.add(first);
        editors.add(second);
        field(Frame.class, "editors").set(frame, editors);
        field(Editor.class, "frame").set(first, frame);
        field(Editor.class, "frame").set(second, frame);
        return frame;
    }

    private static void unpair(Editor first, Editor second) throws Exception {
        field(Editor.class, "frame").set(first, null);
        field(Editor.class, "frame").set(second, null);
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void flushConsoles() throws Exception {
        SwingUtilities.invokeAndWait(() -> {});
    }

    private static String text(Buffer buffer) {
        StringBuilder sb = new StringBuilder();
        for (var line = buffer.getFirstLine(); line != null; line = line.next()) {
            sb.append(line.getText());
            if (line.next() != null)
                sb.append('\n');
        }
        return sb.toString();
    }
}
