/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Chooses a test operation and its reply format together, using the ready user session's capabilities. */
final class ClojureTestRequest {
    private ClojureTestRequest() {}

    record Run(NreplSession.Request request, boolean bare) {}

    static Run send(NreplSession session, String scope, String ns, String var, String sourcePath, String projectKey) {
        return switch (scope) {
            // CIDER's test-var-query can run test-ns-hook instead of the
            // selected var. test-vars keeps the scope exact and runs fixtures.
            case "current" -> bare(session, currentCode(requireNamespace(ns), requireName(var)), sourcePath);
            case "namespace" -> namespace(session, requireNamespace(ns), sourcePath);
            case "project" -> project(session, requireProject(projectKey), sourcePath);
            default -> throw new IllegalArgumentException("Unknown test scope: " + scope);
        };
    }

    private static String requireNamespace(String ns) {
        if (ns == null || ns.isBlank() || ns.indexOf('/') >= 0)
            throw new IllegalArgumentException("Not a Clojure namespace name: " + ns);
        return ns;
    }

    private static String requireName(String var) {
        if (var == null || var.isBlank() || var.length() > 1 && var.indexOf('/') >= 0)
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

    private static String currentCode(String ns, String var) {
        return """
                (let [n (symbol %s)]
                  (require n)
                  (let [v (find-var (symbol (str n) %s))]
                    (when-not (:test (meta v))
                      (throw (ex-info %s {})))
                    (run-ns n v)))
                """.formatted(literal(ns), literal(var), literal("Test var not found: " + ns + "/" + var));
    }

    private static Run namespace(NreplSession session, String ns, String sourcePath) {
        String query = session.userOperation("test-var-query");
        if (query != null)
            return cider(session, query, Map.of("var-query", varQuery(Map.of("exactly", List.of(ns)))), sourcePath);
        String legacy = session.userOperation("test");
        if (legacy != null)
            return cider(session, legacy, Map.of("ns", ns), sourcePath);
        return bare(session, """
                (let [n (symbol %s)]
                  (require n)
                  (run-ns n nil))
                """.formatted(literal(ns)), sourcePath);
    }

    private static Run project(NreplSession session, Path root, String sourcePath) {
        // Babashka advertises CIDER test queries but they only see loaded
        // namespaces. Use its classpath to discover the whole project.
        if (session.userIsBabashka())
            return bare(session, projectCode(root), sourcePath);
        String query = session.userOperation("test-var-query");
        if (query != null)
            return cider(session, query, Map.of("var-query", varQuery(
                    Map.of("project?", "true", "load-project-ns?", "true"))), sourcePath);
        String legacy = session.userOperation("test-all");
        if (legacy != null)
            return cider(session, legacy, Map.of("load?", "true"), sourcePath);
        return bare(session, projectCode(root), sourcePath);
    }

    private static Run cider(NreplSession session, String op, Map<String, Object> fields, String sourcePath) {
        return new Run(session.runtimeAction(op, fields, sourcePath), false);
    }

    private static Map<String, Object> varQuery(Map<String, Object> nsQuery) {
        return Map.of("ns-query", nsQuery, "private?", "true");
    }

    /** Discover require-able namespaces in project classpath directories, never jars or symlinked children. */
    private static String projectCode(Path root) {
        return """
                (let [root (.getCanonicalFile (java.io.File. %s))
                      sep java.io.File/separator
                      with-sep (fn [^java.io.File f]
                                 (let [p (.getPath f)] (if (.endsWith p sep) p (str p sep))))
                      prefix (with-sep root)
                      bb-cp (try
                              (when-let [cp (requiring-resolve 'babashka.classpath/get-classpath)] (cp))
                              (catch Exception _ nil))
                      suffix (if bb-cp #"\\.(?:bb|cljc?)$" #"\\.cljc?$")
                      inside? (fn [^java.io.File f] (or (= root f) (.startsWith (.getPath f) prefix)))
                      inside-resource? (fn [url]
                                         (and (= "file" (.getProtocol url))
                                              (inside? (.getCanonicalFile (clojure.java.io/file url)))))
                      separator (re-pattern (java.util.regex.Pattern/quote java.io.File/pathSeparator))
                      dirs (->> [bb-cp (System/getProperty "java.class.path")]
                                (remove nil?)
                                (mapcat (fn [cp] (clojure.string/split cp separator)))
                                (remove clojure.string/blank?)
                                (map (fn [^String p] (.getCanonicalFile (java.io.File. p))))
                                (filter (fn [^java.io.File f]
                                          (and (.isDirectory f) (inside? f))))
                                distinct)
                      children (fn [^java.io.File dir]
                                 (filter (fn [^java.io.File f]
                                           (and (not (.startsWith (.getName f) "."))
                                                (= f (.getCanonicalFile f))))
                                         (.listFiles dir)))
                      eof (Object.)
                      ns-form (fn [^java.io.File f]
                                (try
                                  (with-open [r (java.io.PushbackReader. (clojure.java.io/reader f :encoding "UTF-8"))]
                                    (binding [*read-eval* false *data-readers* {} *default-data-reader-fn* tagged-literal]
                                      (loop []
                                        (let [form (try (read {:read-cond :allow :eof eof} r)
                                                        (catch RuntimeException _ eof))]
                                          (cond
                                            (identical? form eof) nil
                                            (and (seq? form) (#{'ns 'clojure.core/ns} (first form))) (second form)
                                            :else (recur))))))
                                  (catch Exception e
                                    (throw (ex-info (str "Cannot read " f ": " (.getMessage e)) {:file (str f)} e)))))
                      ns-path (fn [n] (-> (name n) (.replace "-" "_") (.replace "." "/")))
                      modified (fn [url]
                                 (let [conn (.openConnection url)]
                                   (if (= "jar" (.getProtocol url))
                                     (.getTime (.getJarEntry conn))
                                     (.getLastModified conn))))
                      nss (->> dirs
                               (mapcat (fn [^java.io.File dir]
                                         (let [top (count (with-sep dir))]
                                           (for [^java.io.File f (tree-seq (fn [^java.io.File p] (.isDirectory p)) children dir)
                                                 :when (and (.isFile f) (re-find suffix (.getName f)))
                                                 :let [n (ns-form f)]
                                                 :when (and (symbol? n) (nil? (namespace n))
                                                            (= (-> (subs (.getPath f) top)
                                                                   (clojure.string/replace sep "/")
                                                                   (clojure.string/replace suffix ""))
                                                               (ns-path n)))]
                                             n))))
                               distinct sort)]
                  (when (empty? dirs)
                    (throw (ex-info (str "No classpath directory under " root) {:root (str root)})))
                  ;; require can see a different file than the directory walk.
                  (doseq [n nss
                          :let [base (ns-path n)
                                exts (if bb-cp [".bb" ".clj" ".cljc"] [".clj" ".cljc"])
                                resource (fn [ext] (clojure.java.io/resource (str base ext)))
                                source (some resource exts)
                                aot (when-not bb-cp (resource "__init.class"))
                                ;; The JVM loader prefers bytecode only when it is newer than source.
                                used-aot (when (and aot (or (nil? source) (> (modified aot) (modified source)))) aot)]
                          url (remove nil? [source used-aot])]
                    (when-not (inside-resource? url)
                      (throw (ex-info (str "Project namespace " n " is shadowed by " url) {}))))
                  (when (seq nss) (apply require nss))
                  (doseq [n nss
                          :let [tests (filter (fn [v] (let [m (meta v)]
                                                       (or (:test m) (= 'test-ns-hook (:name m)))))
                                              (vals (ns-interns n)))]
                          :when (seq tests)]
                    (doseq [v tests
                            :let [file (:file (meta v))]
                            :when (string? file)
                            :let [path (java.io.File. file)]
                            :when (if (.isAbsolute path)
                                    (not (inside? (.getCanonicalFile path)))
                                    (when-let [url (clojure.java.io/resource file)]
                                      (not (inside-resource? url))))]
                      (throw (ex-info (str "Loaded project test " v " comes from outside the project: " file) {})))
                    (run-ns n nil)))
                """.formatted(literal(root.toString()));
    }

    // Compile against core so a REPL definition cannot redirect the run.
    // Invoke with the session's usual bindings, capturing only the test reporter.
    private static Run bare(NreplSession session, String body, String sourcePath) {
        String code = """
                (do
                  (clojure.core/require 'clojure.test 'clojure.string 'clojure.java.io)
                  (clojure.core/let [run (clojure.core/binding [clojure.core/*ns* (clojure.core/the-ns 'clojure.core)]
                                            (clojure.core/eval
                                              '(fn []
                                                 (let [initial clojure.test/*initial-report-counters*
                                                       totals (volatile! initial)
                                                       fixture-error (fn [e]
                                                                       (clojure.test/do-report
                                                                         {:type :error :actual e
                                                                          :message "Uncaught exception in test fixture or hook"}))
                                                       run-ns (fn [n v]
                                                                (let [space (the-ns n)]
                                                                  (binding [clojure.test/*report-counters* (ref initial)]
                                                                    (clojure.test/do-report {:type :begin-test-ns :ns space})
                                                                    (try
                                                                      (if v
                                                                        (clojure.test/test-vars [v])
                                                                        (if-let [hook (get (ns-interns space) 'test-ns-hook)]
                                                                          (hook)
                                                                          (clojure.test/test-all-vars space)))
                                                                      (catch InterruptedException e (throw e))
                                                                      (catch Exception e (fixture-error e))
                                                                      (catch AssertionError e (fixture-error e)))
                                                                    (clojure.test/do-report {:type :end-test-ns :ns space})
                                                                    (vswap! totals (fn [counts]
                                                                                     (merge-with + counts
                                                                                       @clojure.test/*report-counters*))))))]
                                                   %s
                                                   (clojure.test/do-report (assoc @totals :type :summary))))))
                                     out clojure.core/*out*]
                    (clojure.core/with-out-str
                      (clojure.core/binding [clojure.test/*test-out* clojure.core/*out* clojure.core/*out* out]
                        (run)))))
                """.formatted(body);
        return new Run(session.evalSource(NreplSession.Role.USER,
                new NreplSession.Evaluation(code, "user", sourcePath, 1, 0)), true);
    }

    /** A Clojure string literal for text. */
    private static String literal(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
