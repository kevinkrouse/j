/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.armedbear.j.util.ProcessRunner;

/**
 * One way to start a project's nREPL server: the exact argv, the directory it
 * runs in, where it reports its port, and what to show the user before it
 * runs. {@link #discover} lists a project's launch targets from the markers at
 * its root; the user's explicit command or saved choice wins, else a sole
 * target, else the user is asked.
 */
record ClojureLaunchPlan(String target, List<String> argv, Path directory, Path portFile, EndpointSource source,
        String display) {
    static final String COMMAND = "command";
    static final String DEFAULT_NREPL = "1.3.1";
    static final String DEFAULT_CIDER_NREPL = "0.50.2";

    ClojureLaunchPlan {
        argv = List.copyOf(argv);
        Objects.requireNonNull(directory);
        Objects.requireNonNull(source);
    }

    /** Preference keys, read through the function {@link #discover} is given. */
    static final String COMMAND_PREFERENCE = "ClojureMode.jackInCommand";
    static final String PROFILE_PREFERENCE = "ClojureMode.jackInProfile";
    static final String ALIASES_PREFERENCE = "ClojureMode.jackInAliases";
    static final String LEIN_PROFILES_PREFERENCE = "ClojureMode.jackInLeinProfiles";
    static final String NREPL_VERSION_PREFERENCE = "ClojureMode.jackInNreplVersion";
    static final String CIDER_VERSION_PREFERENCE = "ClojureMode.jackInCiderNreplVersion";
    static final String CLOJURE_PREFERENCE = "ClojureMode.clojureExecutable";
    static final String LEIN_PREFERENCE = "ClojureMode.leinExecutable";
    static final String BB_PREFERENCE = "ClojureMode.bbExecutable";
    static final String NPX_PREFERENCE = "ClojureMode.npxExecutable";

    /**
     * The project's launch targets and how to choose among them. A choice is
     * remembered per project and per kind of buffer it was made from:
     * {@code clj} for backend source, {@code cljs} for ClojureScript, so a
     * shadow frontend chosen from a {@code .cljs} buffer never becomes the
     * runtime a backend buffer jacks in to.
     */
    static final class Choices {
        private final Path directory;
        private final Map<String, String> candidates; // name -> description, marker order
        private final Function<String, String> preferences;
        private final LaunchTargetStore store;
        private final String key;
        private final String kind;
        private final String given; // a command given with this jack-in, saved only once confirmed
        private final BiPredicate<String, Path> executableOnPath;

        private Choices(Path directory, Map<String, String> candidates, Function<String, String> preferences,
                LaunchTargetStore store, String kind, String given, BiPredicate<String, Path> executableOnPath) {
            this.directory = directory;
            this.candidates = candidates;
            this.preferences = preferences;
            this.store = store;
            this.key = ProjectDiscovery.key(directory);
            this.kind = kind;
            this.given = given;
            this.executableOnPath = executableOnPath;
        }

        /** Every target this project can launch, the explicit command first when one is set. */
        List<String> names() {
            List<String> names = new ArrayList<>();
            if (command().isPresent())
                names.add(COMMAND);
            names.addAll(candidates.keySet());
            return names;
        }

        String describe(String name) {
            return name.equals(COMMAND) ? "explicit command" : candidates.get(name);
        }

        /**
         * The target to launch without asking, or null when the user must
         * choose: the project's own command, else its remembered target for
         * this kind of buffer, else the global command, else a sole target.
         */
        String preferred() {
            if (projectCommand().isPresent())
                return COMMAND;
            String saved = store == null ? null : store.target(key, kind).orElse(null);
            if (saved != null && candidates.containsKey(saved))
                return saved;
            if (globalCommand().isPresent())
                return COMMAND;
            return candidates.size() == 1 ? candidates.keySet().iterator().next() : null;
        }

        /** The command to run for {@link #COMMAND}: the project's own, else the preference's. */
        Optional<String> command() {
            return projectCommand().or(this::globalCommand);
        }

        private Optional<String> projectCommand() {
            if (given != null)
                return Optional.of(given);
            return store == null ? Optional.empty() : store.command(key);
        }

        private Optional<String> globalCommand() {
            return Optional.ofNullable(preferences.apply(COMMAND_PREFERENCE)).filter(s -> !s.isBlank());
        }

        ClojureLaunchPlan plan(String name) throws IOException {
            Objects.requireNonNull(name);
            if (name.equals(COMMAND)) {
                String command = command().orElseThrow(() -> new IllegalArgumentException("No jack-in command is set"));
                List<String> argv = split(command);
                return new ClojureLaunchPlan(COMMAND, argv, directory, directory.resolve(".nrepl-port"),
                        EndpointSource.GENERIC, "Target: explicit command ("
                                + (projectCommand().isPresent() ? "this project's, from cljJackIn command" : COMMAND_PREFERENCE)
                                + ")\nCommand: " + command);
            }
            if (!candidates.containsKey(name))
                throw new IllegalArgumentException("Unknown launch target " + name + "; choose one of "
                        + String.join(", ", names()));
            return switch (name) {
                case "clj" -> cli();
                case "lein" -> lein();
                case "bb" -> babashka();
                case "shadow" -> shadow();
                default -> throw new IllegalStateException(name);
            };
        }

        /**
         * Remembers a confirmed choice: a command given with this jack-in
         * becomes the project's own, a target the project's choice for this
         * kind of buffer.
         */
        void remember(String name) throws IOException {
            if (store == null)
                return;
            if (name.equals(COMMAND) && given != null)
                store.putCommand(key, given);
            else if (candidates.containsKey(name))
                store.putTarget(key, kind, name);
        }

        private String preference(String key, String fallback) {
            String value = preferences.apply(key);
            return value == null || value.isBlank() ? fallback : value.strip();
        }

        private boolean cider() {
            String profile = preference(PROFILE_PREFERENCE, "cider").toLowerCase(Locale.ROOT);
            if (!profile.equals("cider") && !profile.equals("bare"))
                throw new IllegalArgumentException(PROFILE_PREFERENCE + " must be cider or bare, not " + profile);
            return profile.equals("cider");
        }

        private ClojureLaunchPlan cli() throws IOException {
            boolean cider = cider();
            String aliases = aliases(preference(ALIASES_PREFERENCE, ""));
            String reserved = reservedAlias(directory);
            String nrepl = version(NREPL_VERSION_PREFERENCE, DEFAULT_NREPL);
            StringBuilder deps = new StringBuilder("{:aliases {").append(reserved)
                    .append(" {:extra-deps {nrepl/nrepl {:mvn/version \"").append(nrepl).append("\"}");
            if (cider)
                deps.append(" cider/cider-nrepl {:mvn/version \"")
                        .append(version(CIDER_VERSION_PREFERENCE, DEFAULT_CIDER_NREPL)).append("\"}");
            deps.append("} :main-opts [\"-m\" \"nrepl.cmdline\" \"--bind\" \"127.0.0.1\" \"--port\" \"0\"");
            if (cider)
                deps.append(" \"--middleware\" \"[cider.nrepl/cider-middleware]\"");
            deps.append("]}}}");
            // Only the last alias's main options apply: the reserved one goes last.
            String configured = preference(CLOJURE_PREFERENCE, null);
            String clojure = configured == null ? defaultExecutable(CLOJURE_PREFERENCE, "clojure") : configured;
            List<String> argv = List.of(clojure, "-Sdeps", deps.toString(), "-M" + aliases + reserved);
            if (configured == null && Files.isRegularFile(directory.resolve("flake.nix"))
                    && !executableOnPath.test(clojure, directory) && executableOnPath.test("nix", directory)) {
                List<String> wrapped = new ArrayList<>(3 + argv.size());
                wrapped.add("nix");
                wrapped.add("develop");
                wrapped.add("--command");
                wrapped.addAll(argv);
                argv = wrapped;
            }
            return new ClojureLaunchPlan("clj", argv, directory, directory.resolve(".nrepl-port"), EndpointSource.GENERIC,
                    "Target: clj (Clojure CLI, deps.edn), dialect clj, profile " + (cider ? "cider" : "bare")
                            + (aliases.isEmpty() ? "" : ", aliases " + aliases)
                            + "\nCommand: " + display(argv));
        }

        private ClojureLaunchPlan lein() {
            boolean cider = cider();
            String nrepl = version(NREPL_VERSION_PREFERENCE, DEFAULT_NREPL);
            List<String> argv = new ArrayList<>(List.of(executable(LEIN_PREFERENCE, "lein"),
                    "update-in", ":dependencies", "conj", "[nrepl/nrepl \"" + nrepl + "\"]"));
            if (cider)
                argv.addAll(List.of("--", "update-in", ":plugins", "conj",
                        "[cider/cider-nrepl \"" + version(CIDER_VERSION_PREFERENCE, DEFAULT_CIDER_NREPL) + "\"]"));
            argv.add("--");
            String profiles = preference(LEIN_PROFILES_PREFERENCE, "");
            if (!profiles.isEmpty()) {
                if (!profiles.matches("[+-]?[\\w.-]+(,[+-]?[\\w.-]+)*"))
                    throw new IllegalArgumentException(LEIN_PROFILES_PREFERENCE + " is not a profile list: " + profiles);
                argv.addAll(List.of("with-profile", profiles));
            }
            argv.addAll(List.of("repl", ":headless", ":host", "127.0.0.1"));
            return new ClojureLaunchPlan("lein", argv, directory, directory.resolve(".nrepl-port"), EndpointSource.GENERIC,
                    "Target: lein (Leiningen, project.clj), dialect clj, profile " + (cider ? "cider" : "bare")
                            + (profiles.isEmpty() ? "" : ", profiles " + profiles)
                            + "\nCommand: " + display(argv));
        }

        private ClojureLaunchPlan babashka() {
            boolean cider = cider();
            List<String> argv = List.of(executable(BB_PREFERENCE, "bb"), "nrepl-server", "127.0.0.1:0");
            return new ClojureLaunchPlan("bb", argv, directory, directory.resolve(".nrepl-port"), EndpointSource.GENERIC,
                    "Target: bb (Babashka, bb.edn), dialect clj, Babashka's built-in nREPL"
                            + (cider ? " (the cider profile adds no middleware to Babashka)" : "")
                            + "\nCommand: " + display(argv));
        }

        private ClojureLaunchPlan shadow() throws IOException {
            Map<String, String> config = topLevel(Files.readString(directory.resolve("shadow-cljs.edn")));
            List<String> delegates = new ArrayList<>();
            for (String delegate : List.of("deps", "lein")) {
                String value = config.get(":" + delegate);
                if (value != null && !value.equals("false") && !value.equals("nil"))
                    delegates.add(delegate);
            }
            if (delegates.size() > 1)
                throw new IllegalArgumentException("shadow-cljs.edn delegates to both :deps and :lein; "
                        + "set an explicit command with cljJackIn command ...");
            String root = config.get(":cache-root");
            Path cache = directory.resolve(root != null && root.length() > 1 && root.startsWith("\"")
                    ? root.substring(1, root.length() - 1) : ".shadow-cljs");
            Path portFile = cache.resolve("nrepl.port");
            if (Files.isRegularFile(portFile)) {
                Optional<Integer> port = OwnedClojureProcess.port(Files.readString(portFile));
                if (port.isPresent() && accepting(port.get()))
                    throw new IllegalArgumentException("A shadow-cljs server is already running on port " + port.get()
                            + "; connect to it with cljConnect instead");
            }
            List<String> argv = List.of(executable(NPX_PREFERENCE, "npx"), "shadow-cljs", "server");
            String classpath = delegates.isEmpty() ? "shadow-cljs's own dependencies"
                    : delegates.get(0).equals("deps") ? "the Clojure CLI, as shadow-cljs.edn's :deps says"
                            : "Leiningen, as shadow-cljs.edn's :lein says";
            return new ClojureLaunchPlan("shadow", argv, directory, portFile, EndpointSource.SHADOW_LAUNCH,
                    "Target: shadow (shadow-cljs server, classpath from " + classpath + "), shadow's own nREPL; "
                            + "ClojureScript evaluates on the build cljSelectCljsBuild selects once its watch runs"
                            + "\nCommand: " + display(argv));
        }

        /**
         * The preference's executable, else the default name on the PATH. On
         * Windows the defaults are command shims a process cannot start by bare
         * name; the Clojure CLI there is a PowerShell module, so it needs an
         * explicit executable or command.
         */
        private String executable(String key, String name) {
            String configured = preference(key, null);
            return configured != null ? configured : defaultExecutable(key, name);
        }

        private static String defaultExecutable(String key, String name) {
            if (!WINDOWS)
                return name;
            return switch (name) {
                case "npx" -> "npx.cmd";
                case "lein" -> "lein.bat";
                case "bb" -> "bb.exe";
                default -> throw new IllegalArgumentException("Set " + key
                        + " to the Clojure CLI executable, or use cljJackIn command ...");
            };
        }

        private String version(String key, String fallback) {
            String version = preference(key, fallback);
            if (!version.matches("[\\w.+-]+"))
                throw new IllegalArgumentException(key + " is not a version: " + version);
            return version;
        }
    }

    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    static Choices discover(Path directory, Function<String, String> preferences, LaunchTargetStore store)
            throws IOException {
        return discover(directory, preferences, store, "clj", null);
    }

    /**
     * {@code kind} is {@code clj} or {@code cljs}, the kind of buffer the
     * jack-in was asked from; {@code given} is a command given with this
     * jack-in, used and saved as the project's own once confirmed.
     */
    static Choices discover(Path directory, Function<String, String> preferences, LaunchTargetStore store,
            String kind, String given) throws IOException {
        return discover(directory, preferences, store, kind, given, ProcessRunner::existsOnPath);
    }

    static Choices discover(Path directory, Function<String, String> preferences, LaunchTargetStore store,
            String kind, String given, BiPredicate<String, Path> executableOnPath) throws IOException {
        if (given != null)
            split(given);
        Path root = ProjectDiscovery.canonical(directory);
        Map<String, String> candidates = new LinkedHashMap<>();
        boolean deps = Files.isRegularFile(root.resolve("deps.edn"));
        boolean lein = Files.isRegularFile(root.resolve("project.clj"));
        boolean shadow = Files.isRegularFile(root.resolve("shadow-cljs.edn"));
        boolean bb = Files.isRegularFile(root.resolve("bb.edn"));
        if (deps)
            candidates.put("clj", "Clojure CLI (deps.edn)");
        if (lein)
            candidates.put("lein", "Leiningen (project.clj)");
        if (shadow)
            candidates.put("shadow", "shadow-cljs server (shadow-cljs.edn)");
        // A bb.edn beside a JVM project is its task runner, never its runtime.
        if (bb && !deps && !lein && !shadow)
            candidates.put("bb", "Babashka (bb.edn)");
        Choices choices = new Choices(root, candidates, preferences, store, kind, given, executableOnPath);
        if (candidates.isEmpty() && choices.command().isEmpty())
            throw new IOException("No deps.edn, project.clj, shadow-cljs.edn or bb.edn at " + root
                    + "; set " + COMMAND_PREFERENCE + " or use cljJackIn command ...");
        return choices;
    }

    /** The build ids of a shadow-cljs.edn, without their colons, in file order. */
    static List<String> shadowBuilds(String edn) {
        List<String> builds = new ArrayList<>();
        for (String key : topLevel(topLevel(edn).getOrDefault(":builds", "")).keySet())
            if (key.length() > 1 && key.startsWith(":"))
                builds.add(key.substring(1));
        return builds;
    }

    /**
     * The keys of an EDN file's top-level map with each value's source text;
     * comments, discarded forms and everything nested are skipped, so only
     * the configuration that applies is seen.
     */
    static Map<String, String> topLevel(String edn) {
        Map<String, String> entries = new LinkedHashMap<>();
        int i = skipSpace(edn, 0);
        if (i >= edn.length() || edn.charAt(i) != '{')
            return entries;
        i++;
        while (true) {
            i = skipSpace(edn, i);
            if (i >= edn.length() || edn.charAt(i) == '}')
                return entries;
            int keyEnd = skipForm(edn, i);
            String key = edn.substring(i, keyEnd);
            int valueStart = skipSpace(edn, keyEnd);
            if (valueStart >= edn.length() || edn.charAt(valueStart) == '}')
                return entries;
            int valueEnd = skipForm(edn, valueStart);
            entries.putIfAbsent(key, edn.substring(valueStart, valueEnd));
            i = valueEnd;
        }
    }

    private static int skipSpace(String s, int i) {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c == ',')
                i++;
            else if (c == ';')
                while (i < s.length() && s.charAt(i) != '\n')
                    i++;
            else if (c == '#' && i + 1 < s.length() && s.charAt(i + 1) == '_') {
                int discarded = skipSpace(s, i + 2);
                // A dangling #_ discards nothing, least of all the closer after it.
                if (discarded >= s.length() || ")]}".indexOf(s.charAt(discarded)) >= 0)
                    return discarded;
                i = skipForm(s, discarded);
            }
            else
                return i;
        }
        return i;
    }

    private static int skipForm(String s, int i) {
        if (i >= s.length())
            return i;
        char c = s.charAt(i);
        if (c == '"') {
            for (i++; i < s.length(); i++) {
                if (s.charAt(i) == '\\')
                    i++;
                else if (s.charAt(i) == '"')
                    return i + 1;
            }
            return s.length();
        }
        if (c == '(' || c == '[' || c == '{') {
            char close = c == '(' ? ')' : c == '[' ? ']' : '}';
            i = skipSpace(s, i + 1);
            while (i < s.length() && s.charAt(i) != close)
                i = skipSpace(s, skipForm(s, i));
            return Math.min(i + 1, s.length());
        }
        if (c == '#') {
            // #{...}, #(...), #"regex" are one form; a tag like #shadow/env applies to the form after it.
            if (i + 1 < s.length() && "{([\"".indexOf(s.charAt(i + 1)) >= 0)
                return skipForm(s, i + 1);
            return skipForm(s, skipSpace(s, skipForm(s, i + 1)));
        }
        if (c == '^')
            return skipForm(s, skipSpace(s, skipForm(s, skipSpace(s, i + 1))));
        if (c == '\'' || c == '`' || c == '~' || c == '@')
            return skipForm(s, skipSpace(s, i + 1));
        if (c == ')' || c == ']' || c == '}')
            return i + 1;
        int start = i;
        // A character literal's first character is never a delimiter: \} \" \space.
        if (c == '\\')
            i = Math.min(i + 2, s.length());
        while (i < s.length() && !Character.isWhitespace(s.charAt(i)) && ",;\"()[]{}".indexOf(s.charAt(i)) < 0)
            i++;
        return i == start ? i + 1 : i;
    }

    /** The user's selected aliases as -M's suffix, e.g. ":dev:test", for an answer like "dev test" or ":dev:test". */
    static String aliases(String text) {
        StringBuilder result = new StringBuilder();
        for (String alias : text.split("[\\s,:]+")) {
            if (alias.isEmpty())
                continue;
            if (!alias.matches("[\\w.*+!?<>=-]+(/[\\w.*+!?<>=-]+)?"))
                throw new IllegalArgumentException("Not an alias name: " + alias);
            result.append(':').append(alias);
        }
        return result.toString();
    }

    /** A dynamically supplied alias name no project or user deps file already uses. */
    static String reservedAlias(Path directory) throws IOException {
        StringBuilder known = new StringBuilder();
        Path user = Optional.ofNullable(System.getenv("CLJ_CONFIG")).map(Path::of)
                .or(() -> Optional.ofNullable(System.getenv("XDG_CONFIG_HOME")).map(xdg -> Path.of(xdg, "clojure")))
                .orElse(Path.of(System.getProperty("user.home"), ".clojure"));
        for (Path file : List.of(directory.resolve("deps.edn"), user.resolve("deps.edn")))
            if (Files.isRegularFile(file))
                known.append(Files.readString(file)).append('\n');
        String text = known.toString();
        for (int n = 0;; n++) {
            String name = n == 0 ? ":j/nrepl" : ":j/nrepl-" + n;
            if (!Pattern.compile(Pattern.quote(name) + "(?![\\w.*+!?<>=/-])").matcher(text).find())
                return name;
        }
    }

    /**
     * Splits an explicit command as a POSIX shell would split plain words and
     * quoted strings; nothing else of the shell (variables, globs, pipes) is
     * interpreted, so the command runs exactly as shown.
     */
    static List<String> split(String command) {
        List<String> words = new ArrayList<>();
        StringBuilder word = null;
        char quote = 0;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (quote != 0) {
                if (c == quote)
                    quote = 0;
                else if (c == '\\' && quote == '"' && i + 1 < command.length())
                    word.append(command.charAt(++i));
                else
                    word.append(c);
            } else if (Character.isWhitespace(c)) {
                if (word != null)
                    words.add(word.toString());
                word = null;
            } else {
                if (word == null)
                    word = new StringBuilder();
                if (c == '"' || c == '\'')
                    quote = c;
                else if (c == '\\' && i + 1 < command.length())
                    word.append(command.charAt(++i));
                else
                    word.append(c);
            }
        }
        if (quote != 0)
            throw new IllegalArgumentException("Unbalanced quote in jack-in command: " + command);
        if (word != null)
            words.add(word.toString());
        if (words.isEmpty())
            throw new IllegalArgumentException("The jack-in command is empty");
        return words;
    }

    /** A shell spelling of argv for display; the process gets argv itself. */
    static String display(List<String> argv) {
        StringBuilder text = new StringBuilder();
        for (String word : argv) {
            if (!text.isEmpty())
                text.append(' ');
            text.append(word.matches("[\\w@%+=:,./-]+") ? word : "'" + word.replace("'", "'\\''") + "'");
        }
        return text.toString();
    }

    private static boolean accepting(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 200);
            return true;
        } catch (IOException refused) {
            return false;
        }
    }

    /**
     * Per-project launch choices under the editor's state directory: the target
     * chosen when several were possible, or the project's own command.
     */
    static final class LaunchTargetStore {
        private final Path file;

        LaunchTargetStore(Path file) {
            this.file = Objects.requireNonNull(file);
        }

        static Optional<LaunchTargetStore> standard() {
            org.armedbear.j.File state = org.armedbear.j.Directories.getStateDirectory();
            if (state == null || state.canonicalPath() == null)
                return Optional.empty();
            return Optional.of(new LaunchTargetStore(Path.of(state.canonicalPath(), "clojure-launch-targets")));
        }

        synchronized Optional<String> target(String project, String kind) {
            return Optional.ofNullable(load().getProperty(project + "|target." + kind));
        }

        synchronized Optional<String> command(String project) {
            return Optional.ofNullable(load().getProperty(project + "|command"));
        }

        synchronized void putTarget(String project, String kind, String target) throws IOException {
            update(Map.of(project + "|target." + kind, Optional.of(target)));
        }

        /** Sets the project's own command; null clears it and its saved targets, returning to automatic choice. */
        synchronized void putCommand(String project, String command) throws IOException {
            if (command != null) {
                split(command);
                update(Map.of(project + "|command", Optional.of(command)));
            } else {
                update(Map.of(project + "|command", Optional.empty(), project + "|target.clj", Optional.empty(),
                        project + "|target.cljs", Optional.empty()));
            }
        }

        private void update(Map<String, Optional<String>> changes) throws IOException {
            // An unreadable file is reported, never replaced: it holds every project's choices.
            Properties properties = load(true);
            changes.forEach((key, value) -> value.ifPresentOrElse(v -> properties.setProperty(key, v),
                    () -> properties.remove(key)));
            Path parent = file.toAbsolutePath().getParent();
            Files.createDirectories(parent);
            Path temporary = Files.createTempFile(parent, "clojure-launch-targets", ".tmp");
            try {
                try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                    properties.store(writer, "Clojure jack-in: project|target.clj or .cljs = clj|lein|bb|shadow, "
                            + "project|command = argv");
                }
                try {
                    Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        }

        private Properties load() {
            try {
                return load(false);
            } catch (IOException unreachable) {
                return new Properties();
            }
        }

        private Properties load(boolean strict) throws IOException {
            Properties properties = new Properties();
            if (Files.isRegularFile(file)) {
                try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    properties.load(reader);
                } catch (IOException | IllegalArgumentException unreadable) {
                    if (strict)
                        throw new IOException("Cannot read " + file + ": " + unreadable.getMessage(), unreadable);
                    return new Properties();
                }
            }
            return properties;
        }
    }
}
