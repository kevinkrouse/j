/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.InputDialog;
import org.armedbear.j.Position;
import org.armedbear.j.Region;
import org.armedbear.j.mode.clojure.ClojureMode;
import org.armedbear.j.mode.clojure.ClojureSourceNamespace;

/**
 * The source-evaluation commands ({@code cljEvalRegion}, {@code cljEvalDefn},
 * {@code cljEvalCurrentForm}, {@code cljEvalLastExpression}, {@code cljLoadFile}), namespace setup,
 * cancellation and switching ({@code cljInitializeNamespace},
 * {@code cljCancelNamespaceSetup}, {@code cljSwitchNamespace}) and
 * the runtime classification commands ({@code cljSetRuntimeProfile},
 * {@code cljVerifySession}, {@code cljSetSessionDialect}).
 *
 * <p>Each source command captures, synchronously on invocation, the exact
 * source snapshot, local file path and name, 1-based line and 0-based editor
 * column, the file's governing {@code ns} form, the project key and that
 * project's session. An editor switch afterwards cannot redirect the request.
 * The session's {@code Evaluation} converts the editor column to nREPL's
 * 1-based column exactly once.
 *
 * <p>Submissions go through the generation's ordered source queue
 * ({@link NamespaceSetup#submit}) and reach the user session in submission
 * order, once the session's handshake is done. A file with an {@code ns} form
 * first awaits that namespace's setup gate ({@link NamespaceSetup#ensure}),
 * which bootstraps the exact form on the tooling session when there is no
 * matching evidence; the eval then carries an explicit {@code :ns}, so the
 * REPL prompt never changes. An incomplete or unnamed {@code ns} form refuses
 * the request before anything is sent; a failed setup fails only that
 * request and names {@code cljInitializeNamespace}. A file without an
 * {@code ns} form uses the user session's namespace captured at invocation
 * (or, for a session still connecting, observed by its handshake) and
 * reserves it, so a setup requested later runs that namespace's {@code ns}
 * form only once the eval finished; when no namespace is known, the request
 * is refused and nothing is sent, never an unscoped eval.
 * {@code cljLoadFile} sends its own {@code ns} forms and needs no setup; it
 * takes a place on the setup chain, and a successful load is evidence for
 * the namespaces it declares.
 *
 * <p>The dialect gate is atomic at dispatch: the requests go through
 * {@link NreplSession#evalInteractiveSource} and {@link NreplSession#loadFileInteractive},
 * which, under the session lock and before writing anything, refuse a
 * {@code .cljs} file and a session whose dialect is not CLJ; namespace
 * setup applies the same dialect refusal before sending anything. A refusal
 * never reaches the server; its message, naming {@code cljVerifySession} and
 * {@code cljSetSessionDialect}, becomes the status. Output and values route
 * to the project's REPL through the session's user-role events; the status
 * bar shows the quick result.
 *
 * <p>ClojureScript source, a {@code .cljs} file or a {@code .cljc} buffer
 * {@code cljSetBufferDialect} set to cljs, goes instead to the CLJS session
 * {@code cljSelectCljsBuild} chose within the project's connection, through
 * {@link NreplSession#evalCljs} and {@link NreplSession#loadFileCljs}, with
 * no JVM namespace setup. Without a selected build it is refused at dispatch.
 * Changing the buffer's dialect or selected build discards pending results
 * from the previous route.
 */
public final class ClojureSourceCommands {
    private ClojureSourceCommands() {}

    /** A project's live session, captured with its key at invocation. */
    private record Target(String key, NreplSession session) {}

    public static void runTests() {
        runTests(null);
    }

    /** Run a single test var, the source namespace, or the project's tests on its USER session. */
    public static void runTests(String argument) {
        Editor editor = Editor.currentEditor();
        String answer = argument == null || argument.isBlank()
                ? InputDialog.showInputDialog(editor, "Test scope (current, namespace, project):",
                        "Run Clojure Tests", "namespace") : argument;
        if (answer == null)
            return;
        String scope = answer.strip().toLowerCase(Locale.ROOT);
        if (!scope.equals("current") && !scope.equals("namespace") && !scope.equals("project")) {
            editor.status("Unknown test scope: " + answer + " (use current, namespace or project)");
            return;
        }
        ClojureSourceCapture.TestTarget source;
        try {
            source = ClojureSourceCapture.testTarget(editor, scope);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            editor.status(failure.getMessage());
            return;
        }
        String namespace = source.namespace();
        String var = source.var();
        var target = sourceTarget(editor);
        if (target.isEmpty())
            return;
        var t = target.get();
        var setup = setup(editor, t);
        if (setup.isEmpty())
            return;
        String label = "Tests: " + (namespace == null ? t.key() : var == null ? namespace : namespace + "/" + var);
        // Tests run on USER, but a later initializer runs on TOOLING. Don't
        // let it redefine a namespace mid-run or credit the tests as a load.
        var finished = new CompletableFuture<Boolean>();
        var gate = setup.get().beforeLoad(NamespaceSetup.LoadDeclarations.NONE, finished);
        enqueue(editor, t, setup.get(), label, null, finished, true, gate, ignored -> {
            var run = ClojureTestRequest.send(t.session(), scope, namespace, var, source.path(), t.key());
            var request = run.request();
            setup.get().loadDispatched(request);
            trackInput(t, request);
            if (Editor.currentEditor() == editor && editor.getBuffer() == source.buffer())
                editor.status(label + " ...");
            request.result().whenComplete((reply, failure) -> SwingUtilities.invokeLater(() -> {
                if (!current(t))
                    return;
                boolean foreground = Editor.currentEditor() == editor && editor.getBuffer() == source.buffer();
                String message;
                if (reply != null && reply.status().contains("namespace-not-found"))
                    message = label + ": namespace not loaded (use cljLoadFile first)";
                else if (failure != null || reply.interrupted() || reply.error())
                    message = outcome(label, reply, failure);
                else {
                    try {
                        var report = run.bare() ? ClojureTestReport.bare(reply.value())
                                : ClojureTestReport.cider(reply.data());
                        ClojureTestBuffer.show(editor, source.buffer(), t.key(), report);
                        message = label + ": " + report.summary();
                    } catch (IllegalArgumentException malformed) {
                        message = label + ": " + malformed.getMessage();
                    }
                }
                if (foreground)
                    editor.status(message);
                String entry = message + "\n";
                ClojureExtension.runtime().messagesConsole(t.key()).ifPresent(log -> log.append(entry));
            }));
            return request;
        });
    }

    /** {@code cljEvalRegion}: send the selected source exactly; no selection is an error. */
    public static void evalRegion() {
        evalSource(ClojureSourceCapture.Kind.REGION);
    }

    /**
     * {@code cljEvalDefn}: send the complete outermost top-level form
     * containing the caret, or the {@code comment} child it selects, exactly.
     */
    public static void evalDefn() {
        evalSource(ClojureSourceCapture.Kind.DEFN);
    }

    /** {@code cljEvalCurrentForm}: send the innermost complete form containing the caret. */
    public static void evalCurrentForm() {
        evalSource(ClojureSourceCapture.Kind.CURRENT_FORM);
    }

    /** {@code cljEvalLastExpression}: send the complete reader form immediately before the caret. */
    public static void evalLastExpression() {
        evalSource(ClojureSourceCapture.Kind.LAST_EXPRESSION);
    }

    /**
     * {@code cljLoadFile}: send the entire current buffer, exactly, through the
     * advertised {@code load-file} operation with its path and name. There is
     * no eval fallback; a server without the operation is reported. The file's
     * own {@code ns} forms load with it, so it needs no separate setup; a
     * successful load is the readiness evidence of each namespace whose last
     * {@code ns} form is complete, a load that ran leaves none for a namespace
     * whose last one is not, and later namespace checks wait for it.
     */
    public static void loadFile() {
        Editor editor = Editor.currentEditor();
        Optional<ClojureSourceCapture.Captured> captured = capture(editor, ClojureSourceCapture.Kind.FILE);
        if (captured.isEmpty())
            return;
        Optional<Target> target = sourceTarget(editor);
        if (target.isEmpty())
            return;
        ClojureSourceCapture.Captured source = captured.get();
        String label = "Load " + source.filename();
        Target t = target.get();
        Optional<NamespaceSetup> setup = setup(editor, t);
        if (setup.isEmpty())
            return;
        if (cljsRoute(source.buffer(), source.path())) {
            loadCljs(editor, t, setup.get(), source, label);
            return;
        }
        CompletableFuture<Boolean> finished = new CompletableFuture<>();
        CompletionStage<NreplSession> prerequisite = setup.get()
                .beforeLoad(loadDeclarations(source), finished).thenApply(ignored -> t.session());
        enqueue(editor, t, setup.get(), label, null, finished, true, prerequisite, session -> {
            if (!onCapturedRoute(editor, label, source, false))
                return null;
            if (!session.capabilities().contains("load-file")) {
                editor.status("Server does not advertise load-file; cannot load " + source.filename());
                return null;
            }
            NreplSession.Request request = report(editor, t,
                    session.loadFileInteractive(source.source(), source.path(), source.filename()), label,
                    source, false, false);
            setup.get().loadDispatched(request);
            return request;
        });
    }

    /** shadow-cljs loads ClojureScript from the file on disk, so unsaved text would silently not load. */
    private static void loadCljs(Editor editor, Target t, NamespaceSetup setup, ClojureSourceCapture.Captured source,
            String label) {
        if (source.buffer().isModified()) {
            editor.status(label + ": save it first; shadow-cljs loads ClojureScript from the file on disk");
            return;
        }
        var selection = t.session().cljsSelection();
        enqueue(editor, t, setup, label, null, null, false, t.session().ready(), session -> {
            if (!onCapturedRoute(editor, label, source, true))
                return null;
            if (!session.capabilities().contains("load-file")) {
                editor.status("Server does not advertise load-file; cannot load " + source.filename());
                return null;
            }
            return report(editor, t, session.loadFileCljs(selection, source.source(), source.path(), source.filename()), label,
                    source, true, false);
        });
    }

    /**
     * What a whole-file load declares, from the {@code ns} forms it runs in
     * order: a namespace whose last declaration is complete gets that form to
     * credit; one whose last declaration is incomplete gets no form, only a
     * name whose earlier evidence the load invalidates, since it may have run
     * an earlier form for it. Only JVM loads use this readiness evidence.
     */
    static NamespaceSetup.LoadDeclarations loadDeclarations(ClojureSourceCapture.Captured source) {
        Map<String, String> forms = new LinkedHashMap<>();
        Set<String> incomplete = new LinkedHashSet<>();
        for (ClojureSourceNamespace.Declared declared : source.declarations()) {
            if (declared.name() == null)
                continue;
            if (declared.complete()) {
                forms.put(declared.name(), declared.form());
                incomplete.remove(declared.name());
            } else {
                forms.remove(declared.name());
                incomplete.add(declared.name());
            }
        }
        return new NamespaceSetup.LoadDeclarations(forms, incomplete);
    }

    /**
     * {@code cljSwitchNamespace}: make the namespace at the caret the REPL's
     * persistent namespace. It waits for that namespace's setup gate, then
     * sends an unscoped {@code in-ns} on the user session, so the session
     * itself reports the switch.
     */
    public static void switchNamespace() {
        Editor editor = Editor.currentEditor();
        Optional<ClojureSourceCapture.Captured> captured = capture(editor, ClojureSourceCapture.Kind.NAMESPACE);
        if (captured.isEmpty())
            return;
        ClojureSourceCapture.Captured source = captured.get();
        ClojureSourceNamespace.Declared declared = source.namespace();
        if (declared == null) {
            editor.status(source.filename() + " has no ns form; nothing to switch to");
            return;
        }
        Optional<String> refusal = refusal(declared);
        if (refusal.isPresent()) {
            editor.status(source.filename() + ": " + refusal.get());
            return;
        }
        if (cljsRoute(source.buffer(), source.path())) {
            editor.status(source.filename() + ": cljSwitchNamespace moves the JVM user session; "
                    + "ClojureScript source evaluates in its own namespace on the selected CLJS build");
            return;
        }
        Optional<Target> target = sourceTarget(editor);
        if (target.isEmpty())
            return;
        Target t = target.get();
        Optional<NamespaceSetup> setup = setup(editor, t);
        if (setup.isEmpty())
            return;
        String namespace = declared.name();
        CompletableFuture<Boolean> finished = new CompletableFuture<>();
        CompletionStage<String> prerequisite = setup.get()
                .ensureForEval(namespace, declared.form(), finished).thenApply(ignored -> namespace);
        enqueue(editor, t, setup.get(), "Switch to " + namespace, namespace, finished, true, prerequisite, name ->
                report(editor, t, t.session().evalSource(NreplSession.Role.USER, new NreplSession.Evaluation(
                        "(clojure.core/ns-name (clojure.core/in-ns '" + name + "))")), "Switch to " + namespace));
    }

    /**
     * {@code cljInitializeNamespace}: run the current file's complete
     * {@code ns} form on the tooling session now, even over existing
     * readiness evidence, and report whether the namespace is ready. It
     * initializes a namespace for the first time or retries a failed setup.
     */
    public static void initializeNamespace() {
        Editor editor = Editor.currentEditor();
        Optional<ClojureSourceCapture.Captured> captured = capture(editor, ClojureSourceCapture.Kind.NAMESPACE);
        if (captured.isEmpty())
            return;
        ClojureSourceCapture.Captured source = captured.get();
        ClojureSourceNamespace.Declared declared = source.namespace();
        if (declared == null) {
            editor.status(source.filename() + " has no ns form; nothing to initialize");
            return;
        }
        Optional<String> refusal = refusal(declared);
        if (refusal.isPresent()) {
            editor.status(source.filename() + ": " + refusal.get());
            return;
        }
        if (cljsRoute(source.buffer(), source.path())) {
            editor.status(source.filename() + ": cljInitializeNamespace sets up JVM namespaces; "
                    + "load ClojureScript on the selected CLJS build with cljLoadFile");
            return;
        }
        Optional<Target> target = sourceTarget(editor);
        if (target.isEmpty())
            return;
        Optional<NamespaceSetup> setup = setup(editor, target.get());
        if (setup.isEmpty())
            return;
        String namespace = declared.name();
        NreplSession session = target.get().session();
        // A cancelled setup that would not stop may still hold the runtime's
        // load locks; the explicit retry is the user's call, so warn and go on.
        editor.status(setup.get().stuck(namespace)
                ? namespace + ": the earlier setup may still be running and holding locks; initializing namespace..."
                : namespace + ": initializing namespace...");
        CompletionStage<Void> initialized = setup.get().ensure(namespace, declared.form(), true);
        setup.get().trackWait(editor.getBuffer(), initialized, initialized.toCompletableFuture(), false);
        initialized.whenComplete((ready, failure) -> SwingUtilities.invokeLater(() -> {
            ClojureRuntime runtime = ClojureExtension.runtime();
            if (runtime == null || !runtime.isCurrent(target.get().key(), session))
                editor.status(namespace + ": connection was replaced; namespace not initialized");
            else if (failure instanceof NamespaceSetup.SetupCancelled
                    || failure != null && failure.getCause() instanceof NamespaceSetup.SetupCancelled)
                editor.status(namespace + ": namespace setup cancelled; not initialized");
            else if (failure != null)
                editor.status(namespace + ": namespace initialization failed: " + cause(failure));
            else
                editor.status(namespace + ": namespace ready");
        }));
    }

    /**
     * {@code cljCancelNamespaceSetup}: cancel the project's running namespace
     * setup. It is interrupted and given a bounded time to stop; one that will
     * not stop has its tooling session retired and replaced.
     */
    public static void cancelNamespaceSetup() {
        Editor editor = Editor.currentEditor();
        Optional<Target> target = sourceTarget(editor);
        if (target.isEmpty())
            return;
        Optional<NamespaceSetup> setup = setup(editor, target.get());
        if (setup.isEmpty())
            return;
        if (!reportCancellation(editor, target.get().key(), target.get().session(), setup.get().cancel()))
            editor.status("No namespace setup is running");
    }

    /** Reports a namespace cancellation on the EDT; false when no request was interrupted. */
    static boolean reportCancellation(Editor editor, String key, NreplSession session, NamespaceSetup.Cancellation cancellation) {
        String namespace = cancellation.namespace();
        if (namespace == null)
            return false;
        editor.status(namespace + ": cancelling namespace setup...");
        cancellation.outcome().whenComplete((outcome, failure) -> SwingUtilities.invokeLater(() -> {
            ClojureRuntime runtime = ClojureExtension.runtime();
            if (runtime == null || !runtime.isCurrent(key, session))
                editor.status("Connection changed during namespace setup cancellation");
            else
                editor.status(cancelReport(namespace, session, outcome, failure));
        }));
        return true;
    }

    private static String cancelReport(String namespace, NreplSession session, NamespaceSetup.CancelOutcome outcome,
            Throwable failure) {
        String prefix = namespace == null ? "" : namespace + ": ";
        if (failure != null)
            return prefix + "namespace setup cancellation failed: " + cause(failure);
        return switch (outcome) {
            case NONE -> "No namespace setup is running";
            case STOPPED -> prefix + "namespace setup cancelled";
            case RETIRED -> prefix + "setup did not stop; its tooling session was retired and replaced "
                    + "(the old work may still be running)";
            case RECONNECT_NEEDED -> prefix + session.toolingUnavailable().getMessage();
        };
    }

    /** {@code cljSetRuntimeProfile}: prompt for the endpoint's profile. */
    public static void setRuntimeProfile() {
        setRuntimeProfile(null);
    }

    /**
     * {@code cljSetRuntimeProfile auto|clj|switch-capable}: reclassify the
     * project's endpoint without reconnecting, so {@code *1}, {@code *e} and
     * session state survive, and store the profile for this project and
     * endpoint.
     */
    public static void setRuntimeProfile(String argument) {
        Editor editor = Editor.currentEditor();
        Optional<Target> target = target(editor);
        if (target.isEmpty())
            return;
        NreplSession session = target.get().session();
        String answer = argument != null && !argument.isBlank() ? argument.trim()
                : InputDialog.showInputDialog(editor, "Runtime profile (auto, clj, switch-capable):",
                        "Clojure Runtime Profile", RuntimeProfileStore.label(session.runtimeProfile()));
        if (answer == null)
            return;
        Optional<RuntimeProfile> profile = RuntimeProfile.parse(answer);
        if (profile.isEmpty()) {
            editor.status("Unknown runtime profile: " + answer + " (use auto, clj or switch-capable)");
            return;
        }
        ClojureRuntime runtime = ClojureExtension.runtime();
        String saved = "";
        try {
            runtime.setRuntimeProfile(target.get().key(), profile.get());
        }
        catch (IOException failure) {
            // The live session is already reclassified; only persistence failed.
            saved = " (not saved: " + cause(failure) + ")";
        }
        editor.status("Runtime profile " + RuntimeProfileStore.label(profile.get()) + saved
                + "; session dialect " + session.dialect(NreplSession.Role.USER).label());
    }

    /**
     * {@code cljVerifySession}: run the supported observation for the
     * project's user session. It never evaluates a probe there; without an
     * inspection adapter the session reports why and names the declaration.
     */
    public static void verifySession() {
        Editor editor = Editor.currentEditor();
        Optional<Target> target = target(editor);
        if (target.isEmpty())
            return;
        NreplSession session = target.get().session();
        Optional<String> reason = session.verifySession(NreplSession.Role.USER);
        // A non-UNKNOWN dialect may come from classification (CLJ-only) or
        // from the user's declaration, not from an observation; say which.
        editor.status(reason.orElseGet(() -> session.dialectDeclared(NreplSession.Role.USER)
                        ? "Session dialect declared " + session.dialect(NreplSession.Role.USER).label()
                                + "; no adapter observed it"
                        : "Session classified " + session.dialect(NreplSession.Role.USER).label() + "-only"));
    }

    /** {@code cljSetSessionDialect}: prompt for the user's declaration. */
    public static void setSessionDialect() {
        setSessionDialect(null);
    }

    /**
     * {@code cljSetSessionDialect clj|cljs}: record the user's explicit
     * dialect for the project's user session. It lasts until the next request
     * that could switch the evaluator, like any verification.
     */
    public static void setSessionDialect(String argument) {
        Editor editor = Editor.currentEditor();
        Optional<Target> target = target(editor);
        if (target.isEmpty())
            return;
        NreplSession session = target.get().session();
        String answer = argument != null && !argument.isBlank() ? argument.trim()
                : InputDialog.showInputDialog(editor, "Session dialect (clj, cljs):",
                        "Clojure Session Dialect", "clj");
        if (answer == null)
            return;
        Optional<Dialect> dialect = Dialect.parse(answer);
        if (dialect.isEmpty()) {
            editor.status("Unknown dialect: " + answer + " (use clj or cljs)");
            return;
        }
        try {
            session.declareSessionDialect(NreplSession.Role.USER, dialect.get());
        }
        catch (IllegalArgumentException | IllegalStateException failure) {
            editor.status(failure.getMessage());
            return;
        }
        editor.status("Session dialect declared " + dialect.get().label() + ": " + target.get().key());
    }

    /** {@code cljSelectCljsBuild}: prompt for the shadow-cljs build. */
    public static void selectCljsBuild() {
        selectCljsBuild(null);
    }

    /**
     * {@code cljSelectCljsBuild build}: select the shadow-cljs build the
     * project's ClojureScript source evaluates on, in a dedicated session of
     * the project's connection; the user session stays JVM Clojure. The
     * prompt offers {@code ClojureMode.cljsBuild}, else the first build in
     * the project's {@code shadow-cljs.edn}. Selecting again replaces the
     * CLJS session, and results still due from the old one are discarded.
     */
    public static void selectCljsBuild(String argument) {
        Editor editor = Editor.currentEditor();
        Optional<Target> target = target(editor);
        if (target.isEmpty())
            return;
        Target t = target.get();
        String answer = argument != null && !argument.isBlank() ? argument.trim()
                : InputDialog.showInputDialog(editor, "shadow-cljs build:", "ClojureScript Build",
                        defaultCljsBuild(t.key()));
        if (answer == null)
            return;
        CompletionStage<String> selected;
        try {
            selected = t.session().selectCljsBuild(answer);
        }
        catch (IllegalArgumentException failure) {
            editor.status(failure.getMessage());
            return;
        }
        editor.status("Selecting CLJS build " + answer + " ...");
        selected.whenComplete((build, failure) -> SwingUtilities.invokeLater(() -> {
            if (current(t))
                editor.status(failure != null ? cause(failure) : "CLJS build :" + build + " selected: " + t.key());
        }));
    }

    /** {@code ClojureMode.cljsBuild}, else the first build in the project's shadow-cljs.edn, else nothing. */
    private static String defaultCljsBuild(String key) {
        String configured = ClojureMode.cljsBuild();
        if (configured != null)
            return configured;
        try {
            List<String> builds = ClojureLaunchPlan.shadowBuilds(Files.readString(Path.of(key, "shadow-cljs.edn")));
            return builds.isEmpty() ? "" : builds.getFirst();
        }
        catch (IOException | InvalidPathException missing) {
            return "";
        }
    }

    /** {@code cljSetBufferDialect}: prompt for the current .cljc buffer's dialect. */
    public static void setBufferDialect() {
        setBufferDialect(null);
    }

    /**
     * {@code cljSetBufferDialect clj|cljs}: choose where the current
     * {@code .cljc} buffer evaluates, the JVM user session (clj, the
     * default) or the selected CLJS build (cljs). A {@code .clj} file always
     * evaluates as clj and a {@code .cljs} file as cljs. A result still due
     * from the other choice is discarded.
     */
    public static void setBufferDialect(String argument) {
        Editor editor = Editor.currentEditor();
        Buffer buffer = editor.getBuffer();
        String name = buffer.getFile() == null ? null : buffer.getFile().getName();
        if (!(buffer.getMode() instanceof ClojureMode) || !cljcSource(name)) {
            editor.status("cljSetBufferDialect applies to .cljc buffers; .clj evaluates as clj and .cljs as cljs");
            return;
        }
        String answer = argument != null && !argument.isBlank() ? argument.trim()
                : InputDialog.showInputDialog(editor, "Evaluate this buffer as (clj, cljs):",
                        "Clojure Buffer Dialect", cljsRoute(buffer, name) ? "cljs" : "clj");
        if (answer == null)
            return;
        Optional<Dialect> dialect = Dialect.parse(answer);
        if (dialect.isEmpty()) {
            editor.status("Unknown dialect: " + answer + " (use clj or cljs)");
            return;
        }
        boolean cljs = dialect.get() == Dialect.CLJS;
        if (cljs)
            CLJC_DIALECTS.put(buffer, Dialect.CLJS);
        else
            CLJC_DIALECTS.remove(buffer);
        // A result still due from the other route is discarded before the REPL shows it.
        for (Map.Entry<NreplSession.Request, Due> due : DUE.getOrDefault(buffer, Map.of()).entrySet())
            if (due.getValue().cljs != cljs && !due.getValue().discarded)
                due.getValue().discarded = due.getKey().discard();
        editor.status(name + " evaluates as " + dialect.get().label() + (dialect.get() == Dialect.CLJS
                ? " on the selected CLJS build" : " on the JVM user session"));
    }

    // .cljc buffers set to cljs; any other evaluates as clj. EDT only.
    private static final Map<Buffer, Dialect> CLJC_DIALECTS = new WeakHashMap<>();

    /** Whether source from {@code buffer}, a file at {@code path}, evaluates on the CLJS session. */
    static boolean cljsRoute(Buffer buffer, String path) {
        return cljsSource(path) || cljcSource(path) && CLJC_DIALECTS.get(buffer) == Dialect.CLJS;
    }

    private static boolean onCapturedRoute(Editor editor, String label, ClojureSourceCapture.Captured source,
            boolean cljs) {
        if (cljsRoute(source.buffer(), source.path()) == cljs)
            return true;
        editor.status(label + ": not sent; " + source.filename() + " now evaluates as " + (cljs ? "clj" : "cljs"));
        return false;
    }

    private static boolean cljcSource(String path) {
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".cljc");
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /** Inspect the selection through the same user-session queue and namespace setup as Eval Region. */
    public static void inspectRegion() {
        Editor editor = Editor.currentEditor();
        if (editor.getBuffer() instanceof ClojureReplBuffer repl) {
            Region region = repl.hasLiveInput() && repl.inputMode() == ClojureReplBuffer.InputMode.CODE
                    ? Region.ofSelection(editor) : null;
            if (region == null || region.getBegin().equals(region.getEnd())) {
                editor.status("Select a region of live REPL code to inspect");
                return;
            }
            if (region.getBegin().isBefore(new Position(repl.promptLine(), repl.promptOrigin()))) {
                editor.status("Only live REPL input can be inspected as code");
                return;
            }
            target(editor).ifPresent(t -> inspect(editor, t, repl, new NreplSession.Evaluation(region.toString())));
        } else {
            evalSource(ClojureSourceCapture.Kind.REGION, true);
        }
    }

    /**
     * Explicitly evaluate *1 itself, never the code that produced the last
     * value. It waits in the ordered source queue, so *1 is the result of
     * every submission made before it; it changes no namespace, so it
     * reserves none.
     */
    public static void inspectLastResult() {
        Editor editor = Editor.currentEditor();
        var buffer = editor.getBuffer();
        if (buffer instanceof ClojureReplBuffer repl) {
            if (repl.inputMode() != ClojureReplBuffer.InputMode.CODE) {
                editor.status("The REPL is reading input; answer or interrupt it before inspecting");
                return;
            }
        } else if (!(buffer.getMode() instanceof ClojureMode) || buffer.getFile() == null
                || cljsSource(buffer.getFile().getName())) {
            editor.status("Inspect Last Result requires JVM Clojure source or a Clojure REPL");
            return;
        }
        Optional<Target> target = target(editor);
        if (target.isEmpty())
            return;
        Target t = target.get();
        if (!t.session().supportsInspection()) {
            editor.status("Inspect Last Result requires a connected CIDER inspector");
            return;
        }
        Optional<NamespaceSetup> setup = setup(editor, t);
        if (setup.isEmpty())
            return;
        enqueue(editor, t, setup.get(), "Inspect Last Result", null, null, false,
                CompletableFuture.<Void>completedStage(null),
                ignored -> inspect(editor, t, buffer, new NreplSession.Evaluation("*1")));
    }

    private static NreplSession.Request inspect(Editor editor, Target target, Buffer origin,
            NreplSession.Evaluation eval) {
        NreplSession session = target.session();
        NreplSession.InspectionStart start;
        try {
            start = session.inspect(session.sessionId(NreplSession.Role.USER).orElse(null),
                    eval.namespace(), eval.code(), eval.file(), eval.line(), eval.column());
        } catch (IllegalArgumentException | IllegalStateException failure) {
            editor.status("Inspector: " + cause(failure));
            return null;
        }
        var request = start.request();
        trackInput(target, request);
        editor.status("Inspecting ...");
        start.result().whenComplete((result, failure) -> SwingUtilities.invokeLater(() -> {
            if (!current(target) || Editor.currentEditor() != editor || editor.getBuffer() != origin
                    || failure == null && !session.isCurrentInspection(result))
                return;
            if (failure != null)
                editor.status("Inspector: " + cause(failure));
            else
                ClojureInspectorBuffer.show(editor, session, result);
        }));
        return request;
    }

    private static void evalSource(ClojureSourceCapture.Kind kind) {
        evalSource(kind, false);
    }

    private static void evalSource(ClojureSourceCapture.Kind kind, boolean inspecting) {
        Editor editor = Editor.currentEditor();
        Optional<ClojureSourceCapture.Captured> captured = capture(editor, kind);
        if (captured.isEmpty())
            return;
        ClojureSourceCapture.Captured source = captured.get();
        String label = source.filename() + ":" + source.line();
        ClojureSourceNamespace.Declared declared = source.namespace();
        if (declared != null) {
            Optional<String> refusal = refusal(declared);
            if (refusal.isPresent()) {
                editor.status(label + ": " + refusal.get());
                return;
            }
        }
        Optional<Target> target = sourceTarget(editor);
        if (target.isEmpty())
            return;
        Target t = target.get();
        Optional<NamespaceSetup> setup = setup(editor, t);
        if (setup.isEmpty())
            return;
        NreplSession session = t.session();
        boolean cljs = cljsRoute(source.buffer(), source.path());
        var selection = cljs ? session.cljsSelection() : null;
        // Never bootstrap an ns or evaluate the selection on a server without an inspector.
        if (inspecting && (cljs || !session.supportsInspection())) {
            editor.status(cljs ? "Inspect Region requires JVM Clojure source"
                    : "Inspect Region requires a connected CIDER inspector");
            return;
        }
        // ClojureScript has no JVM namespace setup: its own ns, or the CLJS session's.
        String needed = declared == null || cljs ? null : declared.name();
        CompletableFuture<Boolean> finished = cljs ? null : new CompletableFuture<>();
        CompletionStage<String> prerequisite;
        if (needed != null) {
            prerequisite = setup.get().ensureForEval(needed, declared.form(), finished)
                    .thenApply(ignored -> needed);
        } else if (cljs) {
            prerequisite = session.ready().thenApply(ready -> declared == null ? null : declared.name());
        } else {
            // The user namespace captured now or, while connecting, observed
            // by the handshake; reserved at once, so a setup requested after
            // this cannot rerun its ns form under the eval.
            prerequisite = session.ready().thenApply(ready -> ready.namespace(NreplSession.Role.USER).orElse(null));
            setup.get().reserveForEval(prerequisite, finished);
        }
        enqueue(editor, t, setup.get(), label, needed, finished, needed != null, prerequisite, namespace -> {
            if (!onCapturedRoute(editor, label, source, cljs))
                return null;
            if (namespace == null && !cljs) {
                editor.status(label + ": the session's namespace is unknown; not sent "
                        + "(evaluate clojure.core/*ns* in the REPL, or use cljSwitchNamespace in a file with an ns form)");
                return null;
            }
            var eval = new NreplSession.Evaluation(source.source(), namespace, source.path(), source.line(), source.column());
            if (inspecting)
                return inspect(editor, t, source.buffer(), eval);
            var request = cljs ? session.evalCljs(selection, eval) : session.evalInteractiveSource(eval);
            if (request.sessionId() != null)
                flashEvaluatedRegion(editor, source);
            return report(editor, t, request, label, source, cljs, true);
        });
    }

    /** A queued evaluation can outlive the source view or the text it captured. */
    private static void flashEvaluatedRegion(Editor editor, ClojureSourceCapture.Captured source) {
        Buffer buffer = source.buffer();
        if (Editor.currentEditor() != editor || editor.getBuffer() != buffer)
            return;
        buffer.withReadLock(() -> {
            if (buffer.getTextRevision() != source.textRevision())
                return;
            Position begin = buffer.getPosition(source.start());
            Position end = buffer.getPosition(source.start() + source.source().length());
            editor.getDisplay().flashRegion(begin, end);
        });
    }

    /** Why a declared ns form cannot govern an evaluation, or empty when it can. */
    private static Optional<String> refusal(ClojureSourceNamespace.Declared declared) {
        if (!declared.complete())
            return Optional.of("the file's ns form is incomplete; not sent");
        if (declared.name() == null)
            return Optional.of("the file's ns form names no namespace; not sent");
        return Optional.empty();
    }

    private static boolean cljsSource(String path) {
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".cljs");
    }

    /** The exact source and coordinates, or empty after reporting why there are none. */
    private static Optional<ClojureSourceCapture.Captured> capture(Editor editor, ClojureSourceCapture.Kind kind) {
        try {
            return Optional.of(ClojureSourceCapture.capture(editor, kind));
        }
        catch (IllegalArgumentException | IllegalStateException failure) {
            editor.status(failure.getMessage());
            return Optional.empty();
        }
    }

    /** The active buffer's project and its ready session, or empty after reporting why. */
    private static Optional<Target> target(Editor editor) {
        return target(editor, false);
    }

    /** The active buffer's project and its ready or still-connecting session. */
    private static Optional<Target> sourceTarget(Editor editor) {
        return target(editor, true);
    }

    private static Optional<Target> target(Editor editor, boolean connecting) {
        ClojureRuntime runtime = ClojureExtension.runtime();
        Optional<String> key = ClojureCommands.projectKeyFor(editor);
        if (runtime == null || key.isEmpty()) {
            editor.status("No Clojure project for this buffer");
            return Optional.empty();
        }
        Optional<NreplSession> session = runtime.session(key.get())
                .filter(s -> s.state() == NreplSession.State.READY
                        || connecting && s.state() == NreplSession.State.CONNECTING);
        if (session.isEmpty()) {
            editor.status("Not connected: " + key.get() + " (use cljConnect)");
            return Optional.empty();
        }
        return Optional.of(new Target(key.get(), session.get()));
    }

    /** The setup gate and source queue of the target's generation, or empty after reporting why. */
    private static Optional<NamespaceSetup> setup(Editor editor, Target target) {
        ClojureRuntime runtime = ClojureExtension.runtime();
        Optional<NamespaceSetup> setup = runtime == null ? Optional.empty()
                : runtime.namespaceSetup(target.key(), target.session());
        if (setup.isEmpty())
            editor.status("Not connected: " + target.key() + " (use cljConnect)");
        return setup;
    }

    /**
     * Queues {@code send} on the captured session's ordered source queue.
     * Its prerequisite, the handshake and then any namespace setup, starts at
     * once; {@code send} runs on the EDT after every earlier submission has
     * been dispatched or failed. Everything the request carries was captured
     * at invocation, so an editor switch while it waits cannot redirect it; a
     * connect that fails or is superseded, or a failed namespace setup,
     * reports that instead of sending anywhere. The dialect gate applies
     * atomically at the send itself.
     */
    private static <T> void enqueue(Editor editor, Target target, NamespaceSetup setup, String label, String needed,
            CompletableFuture<Boolean> finished, boolean setupPrerequisite, CompletionStage<T> prerequisite,
            Function<T, NreplSession.Request> send) {
        NreplSession session = target.session();
        CompletableFuture<?> pending = prerequisite.toCompletableFuture();
        if (session.state() != NreplSession.State.READY) {
            editor.status(label + ": waiting for connection to " + target.key());
            if (needed != null)
                session.ready().thenRun(() -> SwingUtilities.invokeLater(() -> {
                    if (!pending.isDone() && current(target))
                        editor.status(label + ": waiting for namespace " + needed);
                }));
        } else if (needed != null && !pending.isDone()) {
            editor.status(label + ": waiting for namespace " + needed);
        }
        CompletionStage<Void> dispatched = setup.submit(prerequisite, ready -> {
            if (!current(target)) {
                if (finished != null)
                    finished.complete(null);
                editor.status(label + ": connection was replaced; not sent");
                return;
            }
            NreplSession.Request request;
            try {
                request = send.apply(ready);
            } catch (RuntimeException failure) {
                if (finished != null)
                    finished.complete(null);
                editor.status(label + ": " + cause(failure) + "; not sent");
                return;
            }
            if (request == null) {
                if (finished != null)
                    finished.complete(null);
                return;
            }
            if (finished != null)
                request.result().whenComplete((reply, failure) -> finished.complete(
                        request.sessionId() == null ? null : failure == null && !reply.error() && !reply.interrupted()));
        }, failure -> {
            if (finished != null)
                finished.complete(null);
            if (!current(target))
                editor.status(label + ": connection was replaced; not sent");
            else if (session.ready().toCompletableFuture().isCompletedExceptionally())
                editor.status(label + ": connect failed: " + cause(failure));
            else if (needed != null && failure instanceof NamespaceSetup.SetupCancelled)
                editor.status(label + ": namespace " + needed + " setup cancelled; not sent");
            else if (failure instanceof NamespaceSetup.SetupStuck)
                editor.status(label + ": " + failure.getMessage());
            else if (needed != null && failure instanceof NamespaceSetup.SetupFailure)
                editor.status(label + ": namespace " + needed + " not initialized: " + cause(failure)
                        + "; not sent (fix and retry, or run cljInitializeNamespace)");
            else
                editor.status(label + ": " + cause(failure) + "; not sent");
        });
        setup.trackWait(editor.getBuffer(), dispatched, setupPrerequisite ? pending : null, true);
    }

    private static boolean current(Target target) {
        ClojureRuntime runtime = ClojureExtension.runtime();
        return runtime != null && runtime.isCurrent(target.key(), target.session());
    }

    private static NreplSession.Request report(Editor editor, Target target, NreplSession.Request request, String label) {
        return report(editor, target, request, label, null, false, false);
    }

    /**
     * The quick-eval status: the dialect captured at dispatch, then the
     * terminal outcome. A request refused at dispatch never reached the server
     * and its message is the status. A superseded session's outcome is not
     * reported over the newer connection's state. A result of a {@code source}
     * evaluation or load whose buffer switched dialect before it came is
     * discarded, in the REPL too. With {@code inline}, an evaluated
     * {@code source}'s value also goes inline after it.
     */
    private static NreplSession.Request report(Editor editor, Target target, NreplSession.Request request, String label,
            ClojureSourceCapture.Captured source, boolean cljs, boolean inline) {
        String prefix = "[" + request.dialect().label() + "] " + label;
        editor.status(prefix + " ...");
        trackInput(target, request);
        Due due = source == null || request.sessionId() == null ? null : due(source, cljs, request);
        if (inline && due != null) {
            LATEST_INLINE.put(source.buffer(), due);
            ClojureInlineResults.retract(source.buffer());
        }
        request.result().whenComplete((reply, failure) -> SwingUtilities.invokeLater(() -> {
            if (due != null) {
                Map<NreplSession.Request, Due> buffered = DUE.get(source.buffer());
                if (buffered != null && buffered.remove(request) != null && buffered.isEmpty())
                    DUE.remove(source.buffer());
            }
            if (!current(target))
                return;
            if (due != null && due.discarded) {
                editor.status(prefix + ": result discarded; " + source.filename() + " now evaluates as "
                        + (cljs ? "clj" : "cljs"));
                return;
            }
            String message = outcome(prefix, reply, failure);
            if (inline && cljs && source.namespace() != null && failure == null && !reply.interrupted()
                    && reply.data().containsKey(NreplSession.CLJS_NO_VALUE))
                message += "; if the namespace is not loaded, use cljLoadFile first";
            editor.status(message);
            if (inline && due != null && LATEST_INLINE.get(source.buffer()) == due
                    && failure == null && !reply.interrupted() && !reply.error() && reply.value() != null
                    && cljsRoute(source.buffer(), source.path()) == cljs)
                ClojureInlineResults.publish(source, oneLine(reply.value()));
        }));
        return request;
    }

    /** Track {@code source}'s request, sent on the {@code cljs} route, until it completes or a dialect switch discards it. */
    private static Due due(ClojureSourceCapture.Captured source, boolean cljs, NreplSession.Request request) {
        Due due = new Due(cljs);
        DUE.computeIfAbsent(source.buffer(), ignored -> new HashMap<>()).put(request, due);
        return due;
    }

    /** A source evaluation or load still due: the route it went to, and whether a dialect switch discarded it. */
    private static final class Due {
        final boolean cljs;
        boolean discarded;

        Due(boolean cljs) {
            this.cljs = cljs;
        }
    }

    // Source evaluations and loads still due, by buffer. EDT only.
    private static final Map<Buffer, Map<NreplSession.Request, Due>> DUE = new WeakHashMap<>();

    // The latest dispatched eval owns the inline result even after its request completes. EDT only.
    private static final Map<Buffer, Due> LATEST_INLINE = new WeakHashMap<>();

    /** Register before the EDT can deliver need-input; a retired request only clears its own prompt. */
    private static void trackInput(Target target, NreplSession.Request request) {
        if (request.sessionId() == null)
            return;
        ClojureExtension.runtime().replConsole(target.key()).ifPresent(repl -> {
            repl.trackSourceRequest(request.id());
            request.result().whenComplete((reply, failure) ->
                    SwingUtilities.invokeLater(() -> repl.clearSourceRequest(request.id())));
        });
    }

    static String outcome(String prefix, NreplSession.Reply reply, Throwable failure) {
        if (failure != null)
            return prefix + ": " + cause(failure);
        if (reply.interrupted())
            return prefix + ": interrupted";
        if (reply.error())
            return prefix + ": " + (reply.exception() != null ? oneLine(reply.exception()) : "error") + " (see REPL)";
        return prefix + (reply.value() != null ? " => " + oneLine(reply.value()) : ": done");
    }

    /** A value for the status bar: its first line, bounded; the REPL shows it whole. */
    private static String oneLine(String value) {
        int newline = value.indexOf('\n');
        String line = newline < 0 ? value : value.substring(0, newline) + " ...";
        return line.length() <= 200 ? line : line.substring(0, 200) + " ...";
    }

    private static String cause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null)
            cause = cause.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
