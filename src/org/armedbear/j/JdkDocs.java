/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.swing.SwingUtilities;
import org.armedbear.j.util.Utilities;

/**
 * JDK API documentation: the directories of jdkDocPath, then the javadoc that
 * generateJdkDocs builds from a JDK's own lib/src.zip into the cache
 * directory, one directory per JDK version.
 */
public final class JdkDocs {
    private JdkDocs() {}

    private static final AtomicBoolean GENERATING = new AtomicBoolean();
    private static final int SUMMARY_LIMIT = 6000;
    private static final int SIGNATURE_LIMIT = 8;

    /** Where generated documentation lives: one directory per JDK version, modules inside. */
    public static Path root() {
        return Path.of(Directories.getCacheDirectory().canonicalPath(), "jdk-docs");
    }

    /** The JDK j uses when no project says otherwise: $JAVA_HOME, else the one running j. */
    public static Path defaultJdkHome() {
        String home = System.getenv("JAVA_HOME");
        if (home != null && !home.isBlank() && Files.isRegularFile(Path.of(home, "release")))
            return Path.of(home);
        return Path.of(System.getProperty("java.home"));
    }

    /** The JDK's JAVA_VERSION from its release file, or null. */
    public static String version(Path jdkHome) {
        try {
            for (String line : Files.readAllLines(jdkHome.resolve("release"), StandardCharsets.UTF_8))
                if (line.startsWith("JAVA_VERSION="))
                    return line.substring(13).replace("\"", "").strip();
        }
        catch (IOException | RuntimeException ignored) {
        }
        return null;
    }

    /**
     * The documentation directories to search, one per module: jdkDocPath's
     * (or their api subdirectory), then those generated for version, else for
     * its feature release, else the newest generated.
     */
    public static List<File> directories(String version) {
        List<File> dirs = new ArrayList<>();
        String path = Editor.preferences().getStringProperty(Property.JDK_DOC_PATH);
        for (String name : Utilities.getDirectoriesInPath(path)) {
            File dir = File.getInstance(name);
            if (dir != null && dir.isDirectory())
                dirs.add(dir);
            File api = dir == null ? null : File.getInstance(dir, "api");
            if (api != null && api.isDirectory())
                dirs.add(api);
        }
        Path generated = generated(version);
        if (generated != null)
            try (Stream<Path> modules = Files.list(generated)) {
                modules.filter(Files::isDirectory).sorted()
                        .forEach(module -> dirs.add(File.getInstance(module.toString())));
            }
            catch (IOException ignored) {
            }
        return dirs;
    }

    private static Path generated(String version) {
        List<Path> versions = new ArrayList<>();
        try (Stream<Path> children = Files.list(root())) {
            children.filter(dir -> Files.isRegularFile(dir.resolve("element-list"))).forEach(versions::add);
        }
        catch (IOException e) {
            return null;
        }
        if (versions.isEmpty())
            return null;
        Comparator<Path> newest = Comparator.comparing((Path dir) -> dir.getFileName().toString(), JdkDocs::compareVersions)
                .reversed();
        versions.sort(newest);
        if (version != null) {
            for (Path dir : versions)
                if (dir.getFileName().toString().equals(version))
                    return dir;
            String feature = feature(version);
            for (Path dir : versions)
                if (feature(dir.getFileName().toString()).equals(feature))
                    return dir;
        }
        return versions.getFirst();
    }

    private static String feature(String version) {
        int dot = version.indexOf('.');
        return dot < 0 ? version : version.substring(0, dot);
    }

    private static int compareVersions(String a, String b) {
        try {
            return Runtime.Version.parse(a).compareTo(Runtime.Version.parse(b));
        }
        catch (IllegalArgumentException e) {
            return a.compareTo(b);
        }
    }

    /** The page for a binary or canonical class name, as java.util.Map$Entry, or null. */
    public static File find(String className, String version) {
        int dot = className.lastIndexOf('.');
        String relative = (dot < 0 ? "" : className.substring(0, dot + 1).replace('.', '/'))
                + className.substring(dot + 1).replace('$', '.') + ".html";
        for (File dir : directories(version)) {
            File file = File.getInstance(dir, relative);
            if (file != null && file.isFile())
                return file;
        }
        return null;
    }

    // ------------------------------------------------------------------ text

    private static Pattern detail(String member) {
        return Pattern.compile("<section class=\"detail\" id=\"" + Pattern.quote(member) + "(\\(|\")");
    }

    /** The id of member's first detail on the page, for a web buffer to scroll to; null if none. */
    public static String anchor(File page, String member) {
        String html = read(page);
        if (html == null || member == null)
            return null;
        Matcher m = detail(member).matcher(html);
        if (!m.find())
            return null;
        int start = m.start() + "<section class=\"detail\" id=\"".length();
        return html.substring(start, html.indexOf('"', start));
    }

    /**
     * Plain text for a class, or for its member when member is not null:
     * the signatures, then the description. Null if the page doesn't describe it.
     */
    public static String summary(File page, String className, String member) {
        String html = read(page);
        if (html == null)
            return null;
        StringBuilder text = new StringBuilder(className.replace('$', '.'));
        if (member == null) {
            int description = html.indexOf("id=\"class-description\"");
            if (description < 0)
                return null;
            String signature = element(html, "<div class=\"type-signature\">", description);
            if (signature != null)
                text.append('\n').append(toText(signature).replaceAll("\\s+", " ").strip());
            String block = element(html, "<div class=\"block\">", description);
            if (block != null)
                text.append("\n\n").append(toText(block));
        } else {
            text.append('/').append(member);
            Matcher m = detail(member).matcher(html);
            String first = null;
            int signatures = 0;
            while (m.find() && signatures < SIGNATURE_LIMIT) {
                int end = html.indexOf("</section>", m.end());
                String section = html.substring(m.start(), end < 0 ? html.length() : end);
                String signature = element(section, "<div class=\"member-signature\">", 0);
                if (signature != null) {
                    text.append('\n').append(toText(signature).replaceAll("\\s+", " ").strip());
                    signatures++;
                }
                if (first == null)
                    first = element(section, "<div class=\"block\">", 0);
            }
            if (signatures == 0 && first == null)
                return null;
            if (first != null)
                text.append("\n\n").append(toText(first));
        }
        return text.length() > SUMMARY_LIMIT ? text.substring(0, SUMMARY_LIMIT) + "…" : text.toString();
    }

    private static String read(File page) {
        try {
            return Files.readString(Path.of(page.canonicalPath()), StandardCharsets.UTF_8);
        }
        catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // The inner HTML of the first div opened by open at or after from, nested divs included.
    private static String element(String html, String open, int from) {
        int start = html.indexOf(open, from);
        if (start < 0)
            return null;
        int depth = 1, i = start + open.length();
        while (depth > 0) {
            int nextOpen = html.indexOf("<div", i), nextClose = html.indexOf("</div>", i);
            if (nextClose < 0)
                return null;
            if (nextOpen >= 0 && nextOpen < nextClose) {
                depth++;
                i = nextOpen + 4;
            } else {
                depth--;
                i = nextClose + 6;
            }
        }
        return html.substring(start + open.length(), i - 6);
    }

    private static final Pattern PRE = Pattern.compile("(?is)<pre[^>]*>(.*?)</pre>");
    private static final Pattern PARAGRAPH = Pattern.compile("(?i)<(p|/p|ul|/ul|ol|/ol|dl|/dl|blockquote|/blockquote)\\b[^>]*>");
    private static final Pattern BREAK = Pattern.compile("(?i)<(br|/dd|/dt|/h\\d)\\b[^>]*>");
    private static final Pattern ITEM = Pattern.compile("(?i)<li\\b[^>]*>");
    private static final Pattern TAG = Pattern.compile("<[^>]*>");
    private static final Pattern ENTITY = Pattern.compile("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);");

    /** Javadoc HTML as wrapped paragraphs; preformatted blocks keep their lines. */
    public static String toText(String html) {
        StringBuilder out = new StringBuilder();
        Matcher pre = PRE.matcher(html);
        int at = 0;
        while (pre.find()) {
            out.append(flow(html.substring(at, pre.start())));
            String code = TAG.matcher(pre.group(1)).replaceAll("").replaceAll("^\\n+", "").stripTrailing();
            out.append("\n\n").append(code).append("\n\n");
            at = pre.end();
        }
        out.append(flow(html.substring(at)));
        String text = decode(out.toString());
        return text.replaceAll("[ \\t]+\\n", "\n").replaceAll("\\n{3,}", "\n\n").replaceAll("^\\n+", "").stripTrailing();
    }

    private static String flow(String html) {
        String flowed = html.replaceAll("\\s+", " ");
        flowed = PARAGRAPH.matcher(flowed).replaceAll("\n\n");
        flowed = BREAK.matcher(flowed).replaceAll("\n");
        flowed = ITEM.matcher(flowed).replaceAll("\n• ");
        flowed = TAG.matcher(flowed).replaceAll("");
        return flowed.replaceAll(" *\\n *", "\n");
    }

    private static String decode(String text) {
        Matcher m = ENTITY.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String name = m.group(1);
            String value = switch (name) {
                case "lt" -> "<";
                case "gt" -> ">";
                case "amp" -> "&";
                case "quot" -> "\"";
                case "apos" -> "'";
                case "nbsp" -> " ";
                default -> {
                    try {
                        if (name.startsWith("#x") || name.startsWith("#X"))
                            yield Character.toString(Integer.parseInt(name.substring(2), 16));
                        if (name.startsWith("#"))
                            yield Character.toString(Integer.parseInt(name.substring(1)));
                    }
                    catch (IllegalArgumentException ignored) {
                    }
                    yield m.group();
                }
            };
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        m.appendTail(out);
        return out.toString();
    }

    // ------------------------------------------------------------------ generation

    public static void generateJdkDocs() {
        Editor editor = Editor.currentEditor();
        editor.getMode().getProjectJdkHome(editor).whenComplete((home, failure) -> SwingUtilities.invokeLater(() -> {
            if (failure != null || home == null)
                editor.status("Can't tell the project's JDK; give its home: generateJdkDocs JDK_HOME");
            else
                generate(editor, home);
        }));
    }

    public static void generateJdkDocs(String jdkHome) {
        Editor editor = Editor.currentEditor();
        if (jdkHome == null || jdkHome.isBlank()) {
            generateJdkDocs();
            return;
        }
        File dir = File.getInstance(editor.getCurrentDirectory(), jdkHome.strip());
        if (dir == null || !dir.isDirectory()) {
            editor.status("No such directory: " + jdkHome);
            return;
        }
        generate(editor, Path.of(dir.canonicalPath()));
    }

    /** Builds the docs in the background; the status bar reports progress. */
    static void generate(Editor editor, Path jdkHome) {
        String version = version(jdkHome);
        Path sources = jdkHome.resolve("lib").resolve("src.zip");
        Path javadoc = jdkHome.resolve("bin").resolve(Platform.isPlatformWindows() ? "javadoc.exe" : "javadoc");
        if (version == null || !Files.isRegularFile(sources) || !Files.isExecutable(javadoc)) {
            editor.status(jdkHome + " has no release file, lib/src.zip or bin/javadoc to build docs from");
            return;
        }
        if (!GENERATING.compareAndSet(false, true)) {
            editor.status("JDK documentation is already being generated");
            return;
        }
        editor.status("Generating JDK " + version + " documentation from " + sources + "…");
        CompletableFuture.supplyAsync(() -> {
            try {
                return build(version, sources, javadoc);
            }
            catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", e);
            }
        }).whenComplete((target, failure) -> {
            GENERATING.set(false);
            SwingUtilities.invokeLater(() -> {
                Throwable cause = failure instanceof java.util.concurrent.CompletionException c && c.getCause() != null
                        ? c.getCause() : failure;
                if (cause != null)
                    editor.status("JDK documentation failed: " + cause.getMessage());
                else
                    editor.status("JDK " + version + " documentation ready in " + target);
            });
        });
    }

    private static Path build(String version, Path sources, Path javadoc) throws IOException, InterruptedException {
        Files.createDirectories(root());
        Path work = Files.createTempDirectory(root(), ".build-");
        try {
            Path src = work.resolve("src");
            TreeSet<String> modules = extractJavaModules(sources, src);
            if (modules.isEmpty())
                throw new IOException(sources + " holds no java.* modules");
            Path out = work.resolve("out");
            Path log = work.resolve("javadoc.log");
            Process process = new ProcessBuilder(javadoc.toString(), "-quiet", "-Xdoclint:none", "-notimestamp",
                    "--module-source-path", src.toString(), "--module", String.join(",", modules),
                    "-d", out.toString())
                    .redirectErrorStream(true).redirectOutput(log.toFile()).start();
            int exit = process.waitFor();
            if (exit != 0 || !Files.isRegularFile(out.resolve("element-list")))
                throw new IOException("javadoc exited " + exit + "; see " + log);
            Path target = root().resolve(version);
            if (Files.exists(target))
                deleteTree(target);
            Files.move(out, target, StandardCopyOption.ATOMIC_MOVE);
            return target;
        }
        finally {
            deleteTree(work);
        }
    }

    // The java.* modules' sources, as src/<module>/...; returns the modules found.
    private static TreeSet<String> extractJavaModules(Path zip, Path dest) throws IOException {
        TreeSet<String> modules = new TreeSet<>();
        try (InputStream in = Files.newInputStream(zip); ZipInputStream entries = new ZipInputStream(in)) {
            for (ZipEntry entry; (entry = entries.getNextEntry()) != null; ) {
                String name = entry.getName();
                int slash = name.indexOf('/');
                if (slash <= 0 || !name.startsWith("java.") || entry.isDirectory())
                    continue;
                Path file = dest.resolve(name).normalize();
                if (!file.startsWith(dest))
                    continue;
                modules.add(name.substring(0, slash));
                Files.createDirectories(file.getParent());
                Files.copy(entries, file, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return modules;
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir))
            return;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList())
                Files.deleteIfExists(p);
        }
    }
}
