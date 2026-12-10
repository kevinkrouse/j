/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.Optional;
import org.armedbear.j.Editor;
import org.armedbear.j.Menu;

/**
 * The Clojure and Clojure REPL mode menus: connection, source evaluation,
 * consoles and runtime classification. Items that need a live session are
 * disabled without one; source evaluation is offered only in source buffers.
 */
public final class ClojureMenus {
    private ClojureMenus() {}

    /** Populate a mode menu; {@code source} is true for a Clojure source buffer, false for the REPL. */
    public static void populate(Editor editor, Menu menu, boolean source) {
        ClojureRuntime runtime = ClojureExtension.runtime();
        Optional<String> key = ClojureCommands.projectKeyFor(editor);
        boolean project = runtime != null && key.isPresent();
        boolean connected = project && runtime.isConnected(key.get());
        boolean attached = project && runtime.outputConsole(key.get()).isPresent();
        menu.add(editor, "Connect...", 'C', "cljConnect", runtime != null);
        menu.add(editor, "Disconnect", 'D', "cljDisconnect", attached || project && runtime.processConsole(key.get()).isPresent());
        menu.add(editor, "Jack In...", 'J', "cljJackIn", project);
        menu.add(editor, "Restart Runtime", 'K', "cljRestart", project && runtime.ownedPlan(key.get()).isPresent());
        if (source) {
            menu.addSeparator();
            menu.add(editor, "Eval Region", 'R', "cljEvalRegion", connected && editor.getMark() != null);
            menu.add(editor, "Eval Top-Level Form", 'T', "cljEvalDefn", connected);
            menu.add(editor, "Eval Current Form", 'N', "cljEvalCurrentForm", connected);
            menu.add(editor, "Eval Last Expression", 'E', "cljEvalLastExpression", connected);
            menu.add(editor, "Load File", 'L', "cljLoadFile", connected);
            menu.add(editor, "Initialize Namespace", 'Z', "cljInitializeNamespace", connected);
            menu.add(editor, "Cancel Namespace Setup", 'U', "cljCancelNamespaceSetup", connected);
            menu.add(editor, "Switch REPL Namespace", 'W', "cljSwitchNamespace", connected);
            menu.add(editor, "Reload Changed Namespaces", 'Y', "cljReload", connected);
            menu.add(editor, "Reload All Namespaces", 'B', "cljReloadAll", connected);
            menu.add(editor, "Clear Reload State", '\0', "cljReloadClear", connected);
            menu.add(editor, "Run Current Test", '\0', "cljRunTests current", connected);
            menu.add(editor, "Run Namespace Tests", '\0', "cljRunTests namespace", connected);
            menu.add(editor, "Run Project Tests", '\0', "cljRunTests project", connected);
        } else {
            menu.addSeparator();
            menu.add(editor, "Newline", 'N', "replNewline",
                    editor.getBuffer() instanceof ClojureReplBuffer repl && repl.hasLiveInput());
        }
        menu.add(editor, "Go to Definition", 'G', "cljGoToDefinition", source || connected);
        menu.add(editor, "Macroexpand-1", '1', "cljMacroexpand1", connected);
        menu.add(editor, "Macroexpand", 'X', "cljMacroexpand", connected);
        menu.add(editor, "Inspect Last Result", 'A', "cljInspectLastResult", connected);
        menu.add(editor, "Inspect Region", '\0', "cljInspectRegion", connected && editor.getMark() != null);
        menu.add(editor, "Interrupt", 'I', "cljInterrupt", connected);
        menu.addSeparator();
        menu.add(editor, "Show REPL", 'P', "cljShowRepl", attached);
        menu.add(editor, "Show Output", 'O', "cljShowOutput", attached);
        menu.add(editor, "Show Messages", 'M', "cljShowMessages", attached);
        menu.add(editor, "Show Process", 'H', "cljShowProcess", project && runtime.processConsole(key.get()).isPresent());
        menu.addSeparator();
        String dialect = connected
                ? " [" + runtime.session(key.get()).map(s -> s.dialect(NreplSession.Role.USER).label()).orElse("?") + "]"
                : "";
        menu.add(editor, "Set Runtime Profile...", 'F', "cljSetRuntimeProfile", connected);
        menu.add(editor, "Verify Session" + dialect, 'V', "cljVerifySession", connected);
        menu.add(editor, "Set Session Dialect...", 'S', "cljSetSessionDialect", connected);
        menu.add(editor, "Select CLJS Build...", '\0', "cljSelectCljsBuild", connected);
        menu.add(editor, "Set Buffer Dialect...", '\0', "cljSetBufferDialect", source);
    }
}
