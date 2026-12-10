/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class ClojureLaunchPlanTest {
    private final Map<String, String> preferences = new HashMap<>();

    private ClojureLaunchPlan.Choices choices(Path directory, ClojureLaunchPlan.LaunchTargetStore store, String... markers)
            throws IOException {
        for (String marker : markers)
            if (!Files.exists(directory.resolve(marker)))
                Files.writeString(directory.resolve(marker), "{}");
        return ClojureLaunchPlan.discover(directory, preferences::get, store);
    }

    @Test
    void markersDecideTheTargetsAndASoleOneNeedsNoQuestion(@TempDir Path directory) throws Exception {
        Path deps = Files.createDirectory(directory.resolve("deps"));
        assertEquals("clj", choices(deps, null, "deps.edn", "bb.edn").preferred(), "a tasks-only bb.edn never competes");
        assertEquals(List.of("clj"), choices(deps, null).names());
        Path bb = Files.createDirectory(directory.resolve("bb"));
        assertEquals("bb", choices(bb, null, "bb.edn").preferred(), "a lone bb.edn is Babashka's");
        Path mixed = Files.createDirectory(directory.resolve("mixed"));
        var both = choices(mixed, null, "deps.edn", "shadow-cljs.edn");
        assertNull(both.preferred(), "a JVM backend and a shadow frontend are asked about, never ranked");
        assertEquals(List.of("clj", "shadow"), both.names());
        Path all = Files.createDirectory(directory.resolve("all"));
        assertEquals(List.of("clj", "lein", "shadow"), choices(all, null, "deps.edn", "project.clj", "shadow-cljs.edn",
                "bb.edn").names());
        Path none = Files.createDirectory(directory.resolve("none"));
        assertThrows(IOException.class, () -> choices(none, null));
        Path frontend = Files.createDirectory(directory.resolve("frontend"));
        assertEquals("shadow", choices(frontend, null, "shadow-cljs.edn").preferred(), "a shadow-only project");
    }

    @Test
    void choicesArePerProjectAndBufferKindAndProjectCommandsWin(@TempDir Path directory) throws Exception {
        var store = new ClojureLaunchPlan.LaunchTargetStore(directory.resolve("state/targets"));
        Path project = Files.createDirectory(directory.resolve("app"));
        choices(project, store, "deps.edn", "shadow-cljs.edn");
        String key = ProjectDiscovery.key(project);
        ClojureLaunchPlan.discover(project, preferences::get, store, "cljs", null).remember("shadow");
        assertEquals("shadow", ClojureLaunchPlan.discover(project, preferences::get, store, "cljs", null).preferred());
        assertNull(choices(project, store).preferred(), "a frontend choice never picks a backend buffer's runtime");
        choices(project, store).remember("clj");
        assertEquals("clj", choices(project, store).preferred());

        preferences.put(ClojureLaunchPlan.COMMAND_PREFERENCE, "my-repl --port 0");
        assertEquals("clj", choices(project, store).preferred(), "the project's saved target beats the global command");
        Path other = Files.createDirectory(directory.resolve("other"));
        assertEquals("command", choices(other, store, "deps.edn").preferred(), "the global command beats a sole target");

        var given = ClojureLaunchPlan.discover(project, preferences::get, store, "clj", "bin/repl 'two words'");
        assertEquals("command", given.preferred());
        var plan = given.plan("command");
        assertEquals(List.of("bin/repl", "two words"), plan.argv(), "a given command beats everything");
        assertTrue(plan.display().contains("bin/repl 'two words'"), plan.display());
        assertTrue(store.command(key).isEmpty(), "nothing is saved before the launch is confirmed");
        given.remember("command");
        assertEquals(Optional.of("bin/repl 'two words'"), store.command(key));
        assertEquals("command", choices(project, store).preferred(), "the project's own command beats its saved target");

        store.putCommand(key, null);
        preferences.clear();
        assertNull(choices(project, store).preferred(), "auto forgets the command and both kinds' targets");
        assertNull(ClojureLaunchPlan.discover(project, preferences::get, store, "cljs", null).preferred());
        assertThrows(IllegalArgumentException.class, () -> store.putCommand("p", "unbalanced 'quote"));
    }

    @Test
    void anUnreadableStoreIsReportedNotReplaced(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("targets");
        Files.writeString(file, "a|target.clj=clj\nbroken=\\u12\n");
        var store = new ClojureLaunchPlan.LaunchTargetStore(file);
        assertThrows(IOException.class, () -> store.putTarget("b", "clj", "lein"));
        assertEquals("a|target.clj=clj\nbroken=\\u12\n", Files.readString(file));
    }

    @Test
    void cliPutsTheReservedAliasLastAfterTheUsersAliases(@TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("deps.edn"),
                "{:aliases {:app {:main-opts [\"-m\" \"app.main\"]} :j/nrepl {:extra-paths [\"x\"]}}}");
        preferences.put(ClojureLaunchPlan.ALIASES_PREFERENCE, "dev :app");
        var plan = choices(directory, null).plan("clj");
        List<String> argv = plan.argv();
        assertEquals("clojure", argv.get(0));
        assertEquals("-Sdeps", argv.get(1));
        assertEquals("-M:dev:app:j/nrepl-1", argv.get(3), "the project's own :j/nrepl is never overwritten");
        String deps = argv.get(2);
        assertTrue(deps.startsWith("{:aliases {:j/nrepl-1 "), deps);
        assertTrue(deps.contains("nrepl/nrepl {:mvn/version \"1.3.1\"}") && deps.contains("cider/cider-nrepl {:mvn/version \"0.50.2\"}")
                && deps.contains("\"--middleware\" \"[cider.nrepl/cider-middleware]\"") && deps.contains("\"--port\" \"0\""), deps);
        assertEquals(directory.toRealPath().resolve(".nrepl-port"), plan.portFile());
        assertTrue(plan.display().contains("profile cider") && plan.display().contains("aliases :dev:app"), plan.display());

        preferences.put(ClojureLaunchPlan.PROFILE_PREFERENCE, "bare");
        preferences.put(ClojureLaunchPlan.NREPL_VERSION_PREFERENCE, "1.8.0");
        String bare = choices(directory, null).plan("clj").argv().get(2);
        assertFalse(bare.contains("cider"), bare);
        assertTrue(bare.contains("\"1.8.0\""), bare);
        preferences.put(ClojureLaunchPlan.PROFILE_PREFERENCE, "fancy");
        assertThrows(IllegalArgumentException.class, () -> choices(directory, null).plan("clj"));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void nixFallbackPreservesCliArgumentsAndRespectsOverrides(@TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("deps.edn"), "{}");
        preferences.put(ClojureLaunchPlan.ALIASES_PREFERENCE, "dev test");
        var nixOnly = ClojureLaunchPlan.discover(directory, preferences::get, null, "clj", null,
                (program, cwd) -> program.equals("nix"));
        List<String> direct = nixOnly.plan("clj").argv();
        assertEquals("clojure", direct.getFirst(), "without a flake, Nix is not used");

        Files.writeString(directory.resolve("flake.nix"), "{}");
        var wrapped = nixOnly.plan("clj");
        assertEquals(List.of("nix", "develop", "--command"), wrapped.argv().subList(0, 3));
        assertEquals(direct, wrapped.argv().subList(3, wrapped.argv().size()), "keep the CIDER profile and aliases");
        assertTrue(wrapped.display().contains("Command: nix develop --command clojure "), wrapped.display());
        assertEquals(directory.toRealPath().resolve(".nrepl-port"), wrapped.portFile());

        Path bin = Files.createDirectory(directory.resolve("bin"));
        java.util.function.BiPredicate<String, Path> onProjectPath =
                (program, cwd) -> Files.isRegularFile(cwd.resolve("bin").resolve(program));
        Files.createFile(bin.resolve("nix"));
        var nixOnPath = ClojureLaunchPlan.discover(directory, preferences::get, null, "clj", null, onProjectPath);
        assertEquals(List.of("nix", "develop", "--command"), nixOnPath.plan("clj").argv().subList(0, 3),
                "Nix on the project's relative PATH must wrap");
        Files.createFile(bin.resolve("clojure"));
        var installed = ClojureLaunchPlan.discover(directory, preferences::get, null, "clj", null, onProjectPath);
        assertEquals(direct, installed.plan("clj").argv(), "keep a Clojure CLI on the project's relative PATH");
        var neither = ClojureLaunchPlan.discover(directory, preferences::get, null, "clj", null,
                (program, cwd) -> false);
        assertEquals(direct, neither.plan("clj").argv(), "Nix must be available");

        preferences.put(ClojureLaunchPlan.CLOJURE_PREFERENCE, "/custom/clojure");
        assertEquals("/custom/clojure", nixOnly.plan("clj").argv().getFirst(), "keep the configured executable");
        var command = ClojureLaunchPlan.discover(directory, preferences::get, null, "clj", "bin/start-repl",
                (program, cwd) -> program.equals("nix"));
        assertEquals(List.of("bin/start-repl"), command.plan(command.preferred()).argv(), "keep the project's own command");
    }

    @Test
    void leinInjectsThroughUpdateInWithoutEditingTheProject(@TempDir Path directory) throws Exception {
        preferences.put(ClojureLaunchPlan.LEIN_PROFILES_PREFERENCE, "+dev,+test");
        var plan = choices(directory, null, "project.clj").plan("lein");
        assertEquals(List.of("lein", "update-in", ":dependencies", "conj", "[nrepl/nrepl \"1.3.1\"]", "--",
                "update-in", ":plugins", "conj", "[cider/cider-nrepl \"0.50.2\"]", "--",
                "with-profile", "+dev,+test", "repl", ":headless", ":host", "127.0.0.1"), plan.argv());
        assertEquals("{}", Files.readString(directory.resolve("project.clj")));
        preferences.put(ClojureLaunchPlan.PROFILE_PREFERENCE, "bare");
        assertFalse(choices(directory, null).plan("lein").argv().contains(":plugins"));
        preferences.put(ClojureLaunchPlan.LEIN_PROFILES_PREFERENCE, "dev; rm");
        assertThrows(IllegalArgumentException.class, () -> choices(directory, null).plan("lein"));
    }

    @Test
    void shadowUsesItsOwnLauncherCacheRootAndDelegation(@TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("shadow-cljs.edn"), "{:deps {:aliases [:cljs]} :cache-root \"target/shadow\"}");
        var plan = choices(directory, null).plan("shadow");
        assertEquals(List.of("npx", "shadow-cljs", "server"), plan.argv());
        assertEquals(EndpointSource.SHADOW_LAUNCH, plan.source());
        assertTrue(plan.portFile().endsWith(Path.of("target", "shadow", "nrepl.port")), plan.portFile().toString());
        assertTrue(plan.display().contains("Clojure CLI"), plan.display());

        // Only the top level applies: a commented-out or nested :deps is not delegation.
        Files.writeString(directory.resolve("shadow-cljs.edn"),
                "{;; :deps true\n :builds {:app {:deps true}} #_:deps #_true :lein {:profile \"cljs\"}}");
        String lein = choices(directory, null).plan("shadow").display();
        assertTrue(lein.contains("Leiningen"), lein);
        assertEquals(Map.of(":a", "#shadow/env \"X\"", ":b", "[1 {:c 2}]"),
                ClojureLaunchPlan.topLevel("{:a #shadow/env \"X\", :b [1 {:c 2}]}"));
        assertEquals(Map.of(":builds", "{:app {:x \\}}}", ":deps", "true"),
                ClojureLaunchPlan.topLevel("{:builds {:app {:x \\}}} :deps true}"));
        assertEquals(Map.of(":a", "\\\"", ":b", "\\newline"), ClojureLaunchPlan.topLevel("{:a \\\" :b \\newline}"));
        assertEquals(Map.of(":a", "1"), ClojureLaunchPlan.topLevel("{:a 1 #_} :after 2"));
        // cljSelectCljsBuild offers the first build; nested and discarded keys are not builds.
        assertEquals(List.of("app", "test"), ClojureLaunchPlan.shadowBuilds(
                "{:source-paths [\"src\"] :builds {:app {:target :node-script :devtools {:repl-init-ns x}}"
                        + " #_:old #_{} :test {:target :node-test}}}"));
        assertEquals(List.of(), ClojureLaunchPlan.shadowBuilds("{:source-paths [\"src\"]}"));
        // A backend selection never launches the frontend's alias or profile.
        Path cli = Files.createDirectory(directory.resolve("cli"));
        Files.writeString(cli.resolve("shadow-cljs.edn"), "{:deps {:aliases [:cljs]}}");
        var cliChoices = choices(cli, null, "deps.edn");
        assertEquals(List.of("-M:j/nrepl"), cliChoices.plan("clj").argv().subList(3, 4));
        assertFalse(String.join(" ", cliChoices.plan("clj").argv()).contains("cljs"));
        assertTrue(cliChoices.plan("shadow").display().contains("Clojure CLI"));
        Path lein2 = Files.createDirectory(directory.resolve("lein"));
        Files.writeString(lein2.resolve("shadow-cljs.edn"), "{:lein {:profile \"cljs\"}}");
        var leinChoices = choices(lein2, null, "project.clj");
        assertFalse(leinChoices.plan("lein").argv().contains("with-profile"));
        assertFalse(String.join(" ", leinChoices.plan("lein").argv()).contains("cljs"));
        assertTrue(leinChoices.plan("shadow").display().contains("Leiningen"));
        Files.writeString(directory.resolve("shadow-cljs.edn"), "{:deps true :lein {:profile \"cljs\"}}");
        assertThrows(IllegalArgumentException.class, () -> choices(directory, null).plan("shadow"));

        Files.writeString(directory.resolve("shadow-cljs.edn"), "{:builds {}}");
        Files.createDirectories(directory.resolve(".shadow-cljs"));
        try (ServerSocket running = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Files.writeString(directory.resolve(".shadow-cljs/nrepl.port"), Integer.toString(running.getLocalPort()));
            var refused = assertThrows(IllegalArgumentException.class, () -> choices(directory, null).plan("shadow"));
            assertTrue(refused.getMessage().contains("cljConnect"), refused.getMessage());
        }
        assertEquals("shadow", choices(directory, null).plan("shadow").target(), "a stale port file does not block");
    }

    @Test
    void commandsSplitLikeShellWordsAndDisplayQuoted() {
        assertEquals(List.of("a", "b c", "d\"e", "f g"), ClojureLaunchPlan.split("a 'b c' \"d\\\"e\" f\\ g"));
        assertThrows(IllegalArgumentException.class, () -> ClojureLaunchPlan.split("   "));
        assertEquals("clojure -M:dev '{:a \"b\"}' 'it'\\''s'",
                ClojureLaunchPlan.display(List.of("clojure", "-M:dev", "{:a \"b\"}", "it's")));
        assertEquals(":dev:test", ClojureLaunchPlan.aliases(" :dev, test "));
        assertThrows(IllegalArgumentException.class, () -> ClojureLaunchPlan.aliases("dev$(x)"));
    }
}
