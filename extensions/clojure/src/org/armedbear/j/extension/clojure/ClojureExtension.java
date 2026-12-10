/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import org.armedbear.j.Log;
import org.armedbear.j.extension.Extension;
import org.armedbear.j.extension.ExtensionContext;

/**
 * The Clojure extension. It owns one {@link ClojureRuntime} and exposes it to
 * its own commands.
 *
 * <p>It deliberately does <em>not</em> call {@code registerLanguageClient} or
 * {@code registerHooks}: core keeps a single global slot for each, and taking it
 * would redirect existing Common Lisp evaluation, SLIME and runtime-classpath
 * lookup away from ABCL. Every {@code clj*} command reaches its project's
 * session through this extension's own client instead.
 */
public final class ClojureExtension implements Extension {
    private static volatile ClojureRuntime runtime;
    /** The runtime this instance created; shutdown closes it, not the static. */
    private volatile ClojureRuntime ownRuntime;

    static ClojureRuntime runtime() {
        return runtime;
    }

    @Override
    public String getName() {
        return "clojure";
    }

    @Override
    public String getVersion() {
        return "0.1.0";
    }

    @Override
    public void initialize(ExtensionContext context) {
        ClojureRuntime instance = new ClojureRuntime();
        instance.startPump();
        runtime = instance;
        ownRuntime = instance;
        ClojureEldoc.install(instance);
        context.registerCommand("cljConnect", ClojureCommands.class, "connect");
        context.registerCommand("cljDisconnect", ClojureCommands.class, "disconnect");
        context.registerCommand("cljJackIn", ClojureJackIn.class, "jackIn");
        context.registerCommand("cljRestart", ClojureJackIn.class, "restart");
        context.registerCommand("cljShowProcess", ClojureJackIn.class, "showProcess");
        context.registerCommand("cljShowOutput", ClojureCommands.class, "showOutput");
        context.registerCommand("cljShowMessages", ClojureCommands.class, "showMessages");
        context.registerCommand("cljShowRepl", ClojureReplCommands.class, "showRepl");
        context.registerCommand("cljDoc", ClojureDocumentation.class, "show");
        context.registerCommand("cljGoToDefinition", ClojureDefinitions.class, "goTo");
        context.registerCommand("cljFollowLink", ClojureDefinitions.class, "followLink");
        context.registerCommand("cljMacroexpand1", ClojureMacroexpansion.class, "expandOnce");
        context.registerCommand("cljMacroexpand", ClojureMacroexpansion.class, "expand");
        context.registerCommand("cljInspectLastResult", ClojureSourceCommands.class, "inspectLastResult");
        context.registerCommand("cljInspectRegion", ClojureSourceCommands.class, "inspectRegion");
        context.registerCommand("cljInterrupt", ClojureReplCommands.class, "interrupt");
        context.registerCommand("cljEvalRegion", ClojureSourceCommands.class, "evalRegion");
        context.registerCommand("cljEvalDefn", ClojureSourceCommands.class, "evalDefn");
        context.registerCommand("cljEvalCurrentForm", ClojureSourceCommands.class, "evalCurrentForm");
        context.registerCommand("cljEvalLastExpression", ClojureSourceCommands.class, "evalLastExpression");
        context.registerCommand("cljLoadFile", ClojureSourceCommands.class, "loadFile");
        context.registerCommand("cljInitializeNamespace", ClojureSourceCommands.class, "initializeNamespace");
        context.registerCommand("cljCancelNamespaceSetup", ClojureSourceCommands.class, "cancelNamespaceSetup");
        context.registerCommand("cljSwitchNamespace", ClojureSourceCommands.class, "switchNamespace");
        context.registerCommand("cljReload", ClojureReload.class, "reload");
        context.registerCommand("cljReloadAll", ClojureReload.class, "reloadAll");
        context.registerCommand("cljReloadClear", ClojureReload.class, "reloadClear");
        context.registerCommand("cljRunTests", ClojureSourceCommands.class, "runTests");
        context.registerCommand("cljSetRuntimeProfile", ClojureSourceCommands.class, "setRuntimeProfile");
        context.registerCommand("cljVerifySession", ClojureSourceCommands.class, "verifySession");
        context.registerCommand("cljSetSessionDialect", ClojureSourceCommands.class, "setSessionDialect");
        context.registerCommand("cljSelectCljsBuild", ClojureSourceCommands.class, "selectCljsBuild");
        context.registerCommand("cljSetBufferDialect", ClojureSourceCommands.class, "setBufferDialect");
        // Extension.shutdown() is not invoked on the normal editor exit path, so
        // the sockets and pump are closed by a JVM hook the extension owns.
        Runtime.getRuntime().addShutdownHook(
                new Thread(instance::close, "clojure-extension-shutdown"));
    }

    @Override
    public void shutdown() {
        // Close the runtime this instance created: when several extensions
        // directories each initialize one, the static names only the last.
        ClojureRuntime instance = ownRuntime;
        if (instance != null) {
            ClojureEldoc.remove(instance);
            ClojureInlineResults.shutdown();
            instance.close();
            Log.debug("clojure extension shut down");
        }
    }
}
