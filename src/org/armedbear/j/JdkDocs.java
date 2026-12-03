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
     * A class page's Markdown for a class, or for its member when member is
     * not null: a heading, the signatures as Java code with their types
     * linked, then the description. Links go to javadoc:PATH#ANCHOR targets.
     * Null if the page doesn't describe it.
     */
    public static String markdown(File page, String member) {
        String html = read(page);
        if (html == null)
            return null;
        String className = classNameOf(page);
        StringBuilder text = new StringBuilder("# ").append(className == null ? page.getName() : className);
        if (member == null) {
            int description = html.indexOf("id=\"class-description\"");
            if (description < 0)
                return null;
            String signature = element(html, "<div class=\"type-signature\">", description);
            if (signature != null)
                text.append("\n\n").append(oneLine(toMarkdown(signature, page, true)));
            String block = element(html, "<div class=\"block\">", description);
            if (block != null)
                text.append("\n\n").append(toMarkdown(block, page, false));
        } else {
            text.append('/').append(member).append('\n');
            Matcher m = detail(member).matcher(html);
            String first = null;
            int signatures = 0;
            while (m.find() && signatures < SIGNATURE_LIMIT) {
                int end = html.indexOf("</section>", m.end());
                String section = html.substring(m.start(), end < 0 ? html.length() : end);
                String signature = element(section, "<div class=\"member-signature\">", 0);
                if (signature != null) {
                    text.append('\n').append(oneLine(toMarkdown(signature, page, true)));
                    signatures++;
                }
                if (first == null)
                    first = element(section, "<div class=\"block\">", 0);
            }
            if (signatures == 0 && first == null)
                return null;
            if (first != null)
                text.append("\n\n").append(toMarkdown(first, page, false));
        }
        return text.length() > SUMMARY_LIMIT ? text.substring(0, SUMMARY_LIMIT) + "…" : text.toString();
    }

    private static String oneLine(String markdown) {
        return markdown.replaceAll("\\s*\\n\\s*", " ").strip();
    }

    /**
     * The class a page documents, as java.util.Map.Entry: its path below the
     * module or API directory. Null for a page that is not a class's, as a
     * package summary or a doc-files page.
     */
    public static String classNameOf(File page) {
        Path file = Path.of(page.canonicalPath());
        String name = file.getFileName().toString();
        if (!name.endsWith(".html") || name.contains("-") || !Character.isUpperCase(name.charAt(0)))
            return null;
        for (Path dir = file.getParent(); dir != null; dir = dir.getParent()) {
            if (Files.isRegularFile(dir.resolve("module-summary.html")) || Files.isRegularFile(dir.resolve("element-list"))
                    || Files.isRegularFile(dir.resolve("package-list"))) {
                String relative = dir.relativize(file).toString().replace(java.io.File.separatorChar, '/');
                if (relative.contains("doc-files/"))
                    return null;
                return relative.substring(0, relative.length() - 5).replace('/', '.');
            }
        }
        return null;
    }

    /**
     * The local page for an online javadoc URL, as
     * https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/String.html#length(),
     * as a javadoc:PATH#ANCHOR target; null when there is none.
     */
    public static String localTarget(String url) {
        int api = url.indexOf("/api/");
        if (api < 0)
            return null;
        String rest = url.substring(api + 5);
        int hash = rest.indexOf('#');
        String anchor = hash < 0 ? null : rest.substring(hash + 1);
        String path = hash < 0 ? rest : rest.substring(0, hash);
        if (!path.endsWith(".html"))
            return null;
        String className = path.substring(0, path.length() - 5).replace('/', '.');
        int slash = path.indexOf('/');
        // JDK 9 and later put each module's pages under its own directory.
        String withoutModule = slash < 0 ? null : className.substring(slash + 1);
        File page = withoutModule != null ? find(withoutModule, null) : null;
        if (page == null)
            page = find(className, null);
        if (page == null)
            return null;
        return target(page, anchor == null ? null : DocLinks.decodeField(anchor));
    }

    /** A javadoc: link target for page, at anchor when it is not null, its fields encoded as DocLinks says. */
    public static String target(File page, String anchor) {
        return "javadoc:" + DocLinks.encodeField(page.canonicalPath())
                + (anchor == null || anchor.isEmpty() ? "" : "#" + DocLinks.encodeField(anchor));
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

    private static final Pattern TOKEN = Pattern.compile("<[^>]*>|[^<]+");
    private static final Pattern ATTRIBUTE_HREF = Pattern.compile("(?i)\\bhref\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern ENTITY = Pattern.compile("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);");
    private static final String MARKDOWN_SPECIAL = "\\`*_[]<>#";

    /**
     * Javadoc HTML as Markdown: code as Java code spans, preformatted blocks
     * as Java fences, links to javadoc:PATH#ANCHOR targets (absolute URLs as
     * they are), paragraphs and lists. code makes all of it code, as a
     * signature is.
     */
    public static String toMarkdown(String html, File page, boolean code) {
        StringBuilder out = new StringBuilder();
        StringBuilder codeRun = new StringBuilder();
        StringBuilder linkText = null;
        String linkTarget = null;
        int codeDepth = code ? 1 : 0;
        StringBuilder pre = null; // a preformatted block's text, while in one
        Matcher m = TOKEN.matcher(html);
        while (m.find()) {
            String token = m.group();
            if (!token.startsWith("<")) {
                String text = decode(token);
                if (pre != null)
                    pre.append(text);
                else if (linkText != null)
                    linkText.append(text.replaceAll("\\s+", " "));
                else if (codeDepth > 0)
                    codeRun.append(text.replaceAll("\\s+", " "));
                else
                    out.append(escape(text.replaceAll("\\s+", " ")));
                continue;
            }
            String tag = token.substring(1, token.length() - 1).strip().toLowerCase(java.util.Locale.ROOT);
            String name = tag.split("[\\s/>]", 2)[0];
            boolean closing = name.isEmpty() && tag.startsWith("/");
            if (closing)
                name = tag.substring(1).split("[\\s>]", 2)[0];
            if (pre != null && !(closing && name.equals("pre")))
                continue;
            switch (name) {
                case "code" -> {
                    if (linkText != null)
                        break;
                    if (closing) {
                        if (codeDepth > 0 && --codeDepth == 0)
                            flushCode(out, codeRun);
                    } else if (codeDepth++ == 0)
                        codeRun.setLength(0);
                }
                case "a" -> {
                    if (closing) {
                        if (linkText != null) {
                            String label = linkText.toString().strip();
                            if (linkTarget == null || label.isEmpty())
                                (codeDepth > 0 ? codeRun : out).append(codeDepth > 0 ? label : escape(label));
                            else
                                out.append('[').append(escape(label)).append("](").append(linkTarget).append(')');
                            linkText = null;
                        }
                    } else {
                        Matcher href = ATTRIBUTE_HREF.matcher(token);
                        if (codeDepth > 0)
                            flushCode(out, codeRun);
                        linkText = new StringBuilder();
                        linkTarget = href.find() ? resolve(page, decode(href.group(1))) : null;
                    }
                }
                case "pre" -> {
                    if (closing) {
                        if (pre != null)
                            out.append("\n\n```java\n").append(codeBlock(pre.toString())).append("\n```\n\n");
                        pre = null;
                    } else {
                        if (codeDepth > 0)
                            flushCode(out, codeRun);
                        pre = new StringBuilder();
                    }
                }
                case "p", "ul", "ol", "dl", "blockquote" -> out.append("\n\n");
                case "br", "dd", "dt", "h1", "h2", "h3", "h4", "h5", "h6" -> out.append('\n');
                case "li" -> out.append(closing ? "" : "\n- ");
                default -> { }
            }
        }
        if (codeDepth > 0)
            flushCode(out, codeRun);
        return normalize(out.toString());
    }

    // A preformatted block's lines without the indentation they all share,
    // their own indentation kept, and without the blank lines around them.
    private static String codeBlock(String text) {
        return text.stripTrailing().stripIndent().replaceFirst("^(?:[ \\t]*\\n)+", "");
    }

    // Prose lines trimmed and blank runs made one blank line; a fence's lines as they are.
    private static String normalize(String markdown) {
        StringBuilder out = new StringBuilder(markdown.length());
        boolean fence = false, blank = false;
        for (String line : markdown.split("\n", -1)) {
            boolean marker = line.strip().startsWith("```");
            String shown = fence && !marker ? line.stripTrailing() : line.strip();
            if (!fence && shown.isEmpty()) {
                blank = true;
                continue;
            }
            if (out.length() > 0)
                out.append(blank && !fence ? "\n\n" : "\n");
            blank = false;
            out.append(shown);
            if (marker)
                fence = !fence;
        }
        return out.toString();
    }

    // The code run as a Java code span; spaces alone stay spaces.
    private static void flushCode(StringBuilder out, StringBuilder run) {
        String code = run.toString();
        run.setLength(0);
        if (code.isBlank()) {
            out.append(code);
            return;
        }
        int lead = code.length() - code.stripLeading().length();
        int trail = code.length() - code.stripTrailing().length();
        String fence = code.contains("`") ? "``" : "`";
        String pad = fence.length() > 1 ? " " : "";
        out.append(" ".repeat(lead)).append(fence).append(pad).append(code.strip()).append(pad).append(fence)
                .append("{.java}").append(" ".repeat(trail));
    }

    private static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (MARKDOWN_SPECIAL.indexOf(c) >= 0)
                out.append('\\');
            out.append(c);
        }
        return out.toString();
    }

    // A link's target: an absolute URL as it is, else a javadoc: target below page's directory.
    private static String resolve(File page, String href) {
        if (href.matches("^[a-zA-Z][a-zA-Z0-9+.-]*:.*"))
            return href.replace(" ", "%20").replace("(", "%28").replace(")", "%29");
        int hash = href.indexOf('#');
        String path = DocLinks.decodeField(hash < 0 ? href : href.substring(0, hash));
        String anchor = hash < 0 ? null : DocLinks.decodeField(href.substring(hash + 1));
        File target = path.isEmpty() ? page : File.getInstance(page.getParentFile(), path);
        return target == null ? null : target(target, anchor);
    }

    static String decode(String text) {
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
                if (cause != null) {
                    Log.error("generateJdkDocs: " + cause.getMessage());
                    Log.error(cause);
                    editor.status("JDK documentation failed: " + cause.getMessage());
                }
                else
                    editor.status("JDK " + version + " documentation ready in " + target);
            });
        });
    }

    /** Where generateJdkDocs leaves javadoc's output for a version, kept after the build. */
    public static Path log(String version) {
        return root().resolve("javadoc-" + version + ".log");
    }

    private static Path build(String version, Path sources, Path javadoc) throws IOException, InterruptedException {
        Files.createDirectories(root());
        Path log = log(version);
        Path work = Files.createTempDirectory(root(), ".build-");
        try {
            Path src = work.resolve("src");
            // A module without its module-info.java can't be documented from source.
            TreeSet<String> modules = new TreeSet<>();
            for (String module : extractJavaModules(sources, src))
                if (Files.isRegularFile(src.resolve(module).resolve("module-info.java")))
                    modules.add(module);
            if (modules.isEmpty())
                throw new IOException(sources + " holds no java.* module sources");
            Path out = work.resolve("out");
            List<String> command = new ArrayList<>(List.of(javadoc.toString(), "-quiet", "-Xdoclint:none",
                    "-notimestamp", "--module-source-path", src.toString(), "--module", String.join(",", modules),
                    "-d", out.toString()));
            // A vendor's patched sources may not all compile; the docs are still worth having.
            if (supportsIgnoreSourceErrors(javadoc))
                command.add(1, "--ignore-source-errors");
            Files.writeString(log, String.join(" ", command) + "\n\n", StandardCharsets.UTF_8);
            Process process = new ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile())).start();
            int exit = process.waitFor();
            if (exit != 0 || !Files.isRegularFile(out.resolve("element-list"))) {
                Log.error("generateJdkDocs: javadoc exited " + exit + ":\n" + tail(log, 30));
                throw new IOException("javadoc exited " + exit + "; see " + log);
            }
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

    // A hidden option: --help doesn't list it, so ask the tool whether it takes it.
    private static boolean supportsIgnoreSourceErrors(Path javadoc) throws InterruptedException {
        try {
            Process probe = new ProcessBuilder(javadoc.toString(), "--ignore-source-errors", "--version")
                    .redirectErrorStream(true).start();
            probe.getInputStream().readAllBytes();
            return probe.waitFor() == 0;
        }
        catch (IOException e) {
            return false;
        }
    }

    private static String tail(Path file, int lines) {
        try {
            List<String> all = Files.readAllLines(file, StandardCharsets.UTF_8);
            return String.join("\n", all.subList(Math.max(0, all.size() - lines), all.size()));
        }
        catch (IOException | RuntimeException e) {
            return "";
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
