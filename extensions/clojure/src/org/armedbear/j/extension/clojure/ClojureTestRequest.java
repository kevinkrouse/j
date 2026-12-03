/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The request behind {@code cljRunTests}: one test run over an advertised
 * CIDER test operation or, without one, a bare {@code clojure.test} evaluation.
 *
 * <p>{@link #send} routes by scope; the operation is chosen at dispatch from
 * what the user session advertises, modern {@code cider/} spelling before
 * legacy, with the fields cider-nrepl 0.50.2 reads:
 * <ul>
 * <li>{@code current} runs exactly one test var, over {@code test-var-query}
 * with {@code {:ns-query {:exactly [ns]} :exactly ["ns/var"] :search
 * "^\Qns/var\E$" :private? "true"}}. The client cannot know whether the var
 * exists on the runtime, and the middleware's coercion drops an
 * {@code :exactly} naming only missing vars, which would widen the query to
 * every test in the namespace; Orchard applies {@code :search} to the
 * namespace-qualified var name after that fallback, so the anchored search
 * keeps a missing var's run empty. The legacy {@code test} op widens the
 * same way and has no search, so without {@code test-var-query} the current
 * scope runs the exact bare form instead.</li>
 * <li>{@code namespace} runs every test in one namespace:
 * {@code test-var-query} with {@code {:ns-query {:exactly [ns]} :private?
 * "true"}}, else legacy {@code test} with {@code ns} alone (public tests only,
 * as that op defines it), else a bare {@code run-tests}.</li>
 * <li>{@code project} runs every project test: {@code test-var-query} with
 * {@code {:ns-query {:project? "true" :load-project-ns? "true"} :private?
 * "true"}}, the middleware's own classpath discovery, loading project
 * namespaces not yet loaded; else legacy {@code test-all} with
 * {@code load?}; else a bare evaluation discovering the project on the
 * server (below).</li>
 * </ul>
 * {@code private?} covers {@code deftest-} vars, which a bare
 * {@code run-tests} also runs. A namespace the runtime does not have answers
 * the middleware's {@code namespace-not-found} status: CIDER runs only loaded
 * namespaces in the current and namespace scopes, so the caller reports it
 * and suggests {@code cljLoadFile}; nothing is bootstrapped automatically.
 *
 * <p>The bare fallback evaluates on the user session through
 * {@link NreplSession#evalSource} with the explicit namespace {@code user},
 * so the prompt never moves. It requires {@code clojure.test} and the target
 * namespaces, and runs under {@code with-out-str} with
 * {@code clojure.test/*test-out*} bound to that {@code *out*}: the eval's
 * value is the ordinary printed {@code clojure.test} report as a string,
 * which nREPL prints readably, for {@code ClojureTestReport.bare}. A current
 * run fails when the var does not exist, then reports
 * {@code Testing ns} and runs the one var through
 * {@code clojure.test/test-vars}, so the namespace's once and each fixtures
 * apply, under fresh report counters whose summary it prints as
 * {@code run-tests} does ("Ran 1 tests containing N assertions.").
 *
 * <p>Bare project discovery runs on the server, bounded to the runtime's own
 * classpath — Babashka's {@code babashka.classpath/get-classpath} where it
 * exists, then {@code java.class.path}: every classpath <em>directory</em>
 * whose canonical path is the
 * captured project directory or beneath it (never a jar, so never a
 * dependency) is walked, skipping hidden path segments, for {@code .clj} and
 * {@code .cljc} files whose first form is an {@code ns} declaration naming
 * the namespace their path holds; a script without one, or a file at a path
 * {@code require} cannot load its namespace from, is not a project
 * namespace. Every discovered namespace is required — loading a
 * {@code .cljc} or any other namespace not yet loaded — and each that
 * defines a test runs in one {@code run-tests}, whatever its name. No
 * classpath directory, no namespace or no test fails the evaluation with
 * that reason rather than running a smaller or empty set silently.
 *
 * <p>Namespace and var names are validated as Clojure symbols before
 * anything is built or sent, and the project directory enters the discovery
 * code only as an escaped string literal: raw user input is never spliced
 * into evaluated code. Bad scope or names, or a project directory that is
 * missing or not absolute, throw {@link IllegalArgumentException} without
 * dispatching. Every route passes the dialect gate of an automatic Clojure
 * evaluation: a {@code .cljs} source path is refused, and the user session
 * must be verified CLJ; {@code .cljc} is Clojure.
 */
public final class ClojureTestRequest {
    private ClojureTestRequest() {}

    /**
     * One symbol name segment, never qualified: a letter or one of Clojure's
     * symbol punctuation first, then digits, {@code '} and {@code .} as well.
     * No slash, colon, whitespace, quote, backslash or reader dispatch
     * character can appear, so a name is safe as a quoted symbol and inside
     * {@link Pattern#quote}.
     */
    private static final Pattern NAME =
            Pattern.compile("[\\p{L}_*+!?<>=&%$-][\\p{L}\\p{N}_*+!?<>=&%$'.-]*");
    /** A namespace: dot-separated names, no empty or trailing segment. */
    private static final Pattern NAMESPACE =
            Pattern.compile("[\\p{L}_*+!?<>=&%$-][\\p{L}\\p{N}_*+!?<>=&%$'-]*"
                    + "(\\.[\\p{L}_*+!?<>=&%$-][\\p{L}\\p{N}_*+!?<>=&%$'-]*)*");

    /**
     * Sends one test run for {@code scope}, one of {@code "current"},
     * {@code "namespace"} or {@code "project"}, and returns the request; its
     * reply is CIDER's structured report, or the bare printed one when
     * {@link #usesBareReport} says so.
     *
     * @param ns the test namespace; required for {@code current} and
     *     {@code namespace}, ignored for {@code project}
     * @param var the unqualified test var name; required for {@code current}
     *     only
     * @param sourcePath the absolute path of the source the run was invoked
     *     from, or null; it gates {@code .cljs} refusal
     * @param projectKey the captured absolute project directory; required for
     *     {@code project}, where bare discovery is bounded to it
     */
    public static NreplSession.Request send(NreplSession session, String scope, String ns, String var,
            String sourcePath, String projectKey) {
        Objects.requireNonNull(session, "session");
        return switch (requireScope(scope)) {
            case "current" -> current(session, requireNamespace(ns), requireName(var), sourcePath);
            case "namespace" -> namespace(session, requireNamespace(ns), sourcePath);
            default -> project(session, requireProject(projectKey), sourcePath);
        };
    }

    /**
     * Whether {@link #send} for {@code scope} on this session sends the bare
     * evaluation, whose reply value is a printed {@code clojure.test} report,
     * rather than a CIDER operation, judged from the operations it advertises
     * now; null-safe for a session that is not ready, which advertises none.
     */
    public static boolean usesBareReport(NreplSession session, String scope) {
        Objects.requireNonNull(session, "session");
        boolean query = session.userOperation("test-var-query") != null;
        return switch (requireScope(scope)) {
            case "current" -> !query;
            case "namespace" -> !query && session.userOperation("test") == null;
            default -> !query && session.userOperation("test-all") == null;
        };
    }

    private static String requireScope(String scope) {
        if (!"current".equals(scope) && !"namespace".equals(scope) && !"project".equals(scope))
            throw new IllegalArgumentException("Unknown test scope: " + scope);
        return scope;
    }

    private static String requireNamespace(String ns) {
        if (ns == null || !NAMESPACE.matcher(ns).matches())
            throw new IllegalArgumentException("Not a Clojure namespace name: " + ns);
        return ns;
    }

    private static String requireName(String var) {
        if (var == null || !NAME.matcher(var).matches())
            throw new IllegalArgumentException("Not a Clojure test var name: " + var);
        return var;
    }

    private static Path requireProject(String projectKey) {
        if (projectKey == null || projectKey.isBlank())
            throw new IllegalArgumentException("The project directory is required to run the project tests");
        Path root = Path.of(projectKey);
        if (!root.isAbsolute())
            throw new IllegalArgumentException("The project directory is not absolute: " + projectKey);
        return root;
    }

    /** Exactly one var: the anchored search keeps a missing var from widening to its namespace. */
    private static NreplSession.Request current(NreplSession session, String ns, String var, String sourcePath) {
        String qualified = ns + "/" + var;
        String query = session.userOperation("test-var-query");
        if (query != null) {
            Map<String, Object> varQuery = varQuery(Map.of("exactly", List.of(ns)));
            varQuery.put("exactly", List.of(qualified));
            varQuery.put("search", "^" + Pattern.quote(qualified) + "$");
            return session.runtimeAction(query, Map.of("var-query", varQuery), sourcePath);
        }
        return bare(session, currentCode(ns, var), sourcePath);
    }

    /**
     * The exact bare run of one var: a missing var fails; the namespace's
     * fixtures apply through {@code test-vars}; fresh report counters give the
     * printed summary {@code run-tests} would.
     */
    private static String currentCode(String ns, String var) {
        String qualified = ns + "/" + var;
        return "(do (require 'clojure.test) (require '" + ns + ")"
                + " (let [v (find-var '" + qualified + ")]"
                + " (when-not v (throw (ex-info " + literal("Test var not found: " + qualified)
                + " {:var " + literal(qualified) + "})))"
                + " (with-out-str (binding [clojure.test/*test-out* *out*"
                + " clojure.test/*report-counters* (ref clojure.test/*initial-report-counters*)]"
                + " (clojure.test/do-report {:type :begin-test-ns :ns (the-ns '" + ns + ")})"
                + " (clojure.test/test-vars [v])"
                + " (clojure.test/do-report {:type :end-test-ns :ns (the-ns '" + ns + ")})"
                + " (clojure.test/do-report (assoc @clojure.test/*report-counters* :type :summary))))))";
    }

    private static NreplSession.Request namespace(NreplSession session, String ns, String sourcePath) {
        String query = session.userOperation("test-var-query");
        if (query != null)
            return session.runtimeAction(query,
                    Map.of("var-query", varQuery(Map.of("exactly", List.of(ns)))), sourcePath);
        String legacy = session.userOperation("test");
        if (legacy != null)
            return session.runtimeAction(legacy, Map.of("ns", ns), sourcePath);
        return bare(session, namespaceCode(ns), sourcePath);
    }

    private static String namespaceCode(String ns) {
        return "(do (require 'clojure.test) (require '" + ns + ")"
                + " (with-out-str (binding [clojure.test/*test-out* *out*]"
                + " (clojure.test/run-tests '" + ns + "))))";
    }

    private static NreplSession.Request project(NreplSession session, Path root, String sourcePath) {
        String query = session.userOperation("test-var-query");
        if (query != null) {
            Map<String, Object> nsQuery = new LinkedHashMap<>();
            nsQuery.put("project?", "true");
            nsQuery.put("load-project-ns?", "true");
            return session.runtimeAction(query, Map.of("var-query", varQuery(nsQuery)), sourcePath);
        }
        String legacy = session.userOperation("test-all");
        if (legacy != null)
            return session.runtimeAction(legacy, Map.of("load?", "true"), sourcePath);
        return bare(session, projectCode(root), sourcePath);
    }

    /** A var query over {@code nsQuery}'s namespaces, private test vars included. */
    private static Map<String, Object> varQuery(Map<String, Object> nsQuery) {
        Map<String, Object> varQuery = new LinkedHashMap<>();
        varQuery.put("ns-query", nsQuery);
        varQuery.put("private?", "true");
        return varQuery;
    }

    /**
     * The bare project run, discovered on the server. The classpath is
     * Babashka's {@code babashka.classpath/get-classpath} where that exists,
     * as a bb runtime may have no JVM classpath directories, then the JVM's
     * {@code java.class.path}; only directories at or beneath the project
     * root are kept. They are walked for {@code .clj} and {@code .cljc}
     * files, skipping hidden segments; a file counts when its first form,
     * read as data with read-eval off and reader conditionals allowed, is an
     * {@code ns} form naming the namespace its relative path holds. Each is
     * required; those defining a test var run together. A file the reader
     * rejects fails the run, naming it. Only portable interop is used: string
     * paths rather than {@code java.nio} paths, and {@code read-string} over
     * {@code slurp} rather than a reader object.
     */
    private static String projectCode(Path root) {
        return "(do (require 'clojure.test 'clojure.string)"
                + " (let [root (.getCanonicalPath (java.io.File. " + literal(root.toString()) + "))"
                + " sep java.io.File/separator"
                + " under? (fn [^String p] (or (= p root) (.startsWith p (str root sep))))"
                + " bb-cp (try (some-> (requiring-resolve 'babashka.classpath/get-classpath) (apply nil))"
                + " (catch Exception _ nil))"
                + " dirs (->> [bb-cp (System/getProperty \"java.class.path\")]"
                + " (remove nil?)"
                + " (mapcat #(clojure.string/split %"
                + " (re-pattern (java.util.regex.Pattern/quote java.io.File/pathSeparator))))"
                + " (remove clojure.string/blank?)"
                + " (map (fn [^String p] (.getCanonicalFile (java.io.File. p))))"
                + " (filter (fn [^java.io.File f] (and (.isDirectory f) (under? (.getPath f)))))"
                + " distinct)"
                + " ns-form (fn [^java.io.File f]"
                + " (try (binding [*read-eval* false *default-data-reader-fn* tagged-literal]"
                + " (let [form (read-string {:read-cond :allow :eof nil} (slurp f :encoding \"UTF-8\"))]"
                + " (when (and (seq? form) (= 'ns (first form)) (symbol? (second form))) (second form))))"
                + " (catch Exception e (throw (ex-info (str \"Cannot read \" f \": \" (.getMessage e))"
                + " {:file (str f)} e)))))"
                + " nss (->> dirs"
                + " (mapcat (fn [^java.io.File dir]"
                + " (let [top (count (.getPath dir))]"
                + " (for [^java.io.File f (file-seq dir)"
                + " :when (and (.isFile f) (re-find #\"\\.cljc?$\" (.getName f)))"
                + " :let [segments (clojure.string/split (subs (.getPath f) (inc top))"
                + " (re-pattern (java.util.regex.Pattern/quote sep)))]"
                + " :when (not-any? #(.startsWith ^String % \".\") segments)"
                + " :let [n (ns-form f)]"
                + " :when (and n (= (clojure.string/replace (clojure.string/join \"/\" segments) #\"\\.cljc?$\" \"\")"
                + " (-> (name n) (.replace \"-\" \"_\") (.replace \".\" \"/\"))))]"
                + " n))))"
                + " distinct sort)]"
                + " (when (empty? dirs)"
                + " (throw (ex-info (str \"No classpath directory under \" root) {:root (str root)})))"
                + " (when (empty? nss)"
                + " (throw (ex-info (str \"No Clojure namespaces in the classpath directories under \" root)"
                + " {:root (str root) :directories (mapv str dirs)})))"
                + " (apply require nss)"
                + " (let [tested (filter (fn [n] (some (comp :test meta) (vals (ns-interns n)))) nss)]"
                + " (when (empty? tested)"
                + " (throw (ex-info (str \"No tests in the \" (count nss) \" project namespaces under \" root)"
                + " {:root (str root) :namespaces (mapv str nss)})))"
                + " (with-out-str (binding [clojure.test/*test-out* *out*]"
                + " (apply clojure.test/run-tests tested))))))";
    }

    /** The bare evaluation, gated like automatic source evaluation, in {@code user} so the prompt stays. */
    private static NreplSession.Request bare(NreplSession session, String code, String sourcePath) {
        return session.evalSource(NreplSession.Role.USER,
                new NreplSession.Evaluation(code, "user", sourcePath, 1, 0));
    }

    /** A Clojure string literal for text. */
    private static String literal(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
