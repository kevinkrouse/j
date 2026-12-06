/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.armedbear.j.Buffer;
import org.armedbear.j.Editor;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.File;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClojureTestReportTest {
    private static String pr(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    @Test
    void ciderResultsKeepOnlyFailuresAndErrorsWithTheirLocation() {
        var report = ClojureTestReport.cider(Map.of(
                "summary", Map.of("ns", 1, "var", 2, "test", 3, "pass", 1, "fail", 1, "error", 1),
                "results", Map.of("app.core-test", Map.of(
                        "adds", List.of(Map.of("type", "pass", "line", 4)),
                        "breaks", List.of(Map.of("type", "fail", "file", "core_test.clj", "line", 9L,
                                "context", "sums", "expected", "5\n", "actual", "4\n")),
                        "throws", List.of(Map.of("type", "error", "error", "java.lang.ArithmeticException"))))));
        assertEquals("2 tests, 3 assertions, 1 failure, 1 error", report.summary());
        var failures = report.failures().stream().sorted(java.util.Comparator.comparing(ClojureTestReport.Failure::var)).toList();
        assertEquals(List.of("breaks", "throws"), failures.stream().map(ClojureTestReport.Failure::var).toList());
        assertEquals("core_test.clj", failures.get(0).file());
        assertEquals(9, failures.get(0).line());
        assertEquals("context: sums\nexpected: 5\nactual: 4\n", failures.get(0).detail());
        assertEquals(0, failures.get(1).line());
        assertThrows(IllegalArgumentException.class, () -> ClojureTestReport.cider(Map.of()));
    }

    @Test
    void barePrintedReportsFromJvmClojureAndBabashka() {
        String printed = """

                Testing app.core-test

                FAIL in (outer breaks) (core_test.clj:9)
                Testing a value
                expected: (= 5 (add 2 2))
                  actual: (not (= 5 4))

                Testing app.checks

                ERROR in (blows-up) (/p/test/app/checks.clj:12)
                expected: (= 1 (boom))
                  actual: java.lang.RuntimeException: boom
                 at app.checks$boom.invokeStatic (checks.clj:3)

                Ran 3 tests containing 4 assertions.
                1 failures, 1 errors.
                """;
        var report = ClojureTestReport.bare(pr(printed));
        assertEquals("3 tests, 4 assertions, 1 failure, 1 error", report.summary());
        var fail = report.failures().get(0);
        assertEquals(new ClojureTestReport.Failure("app.core-test", "breaks", "fail", "core_test.clj", 9,
                "Testing a value\nexpected: (= 5 (add 2 2))\n  actual: (not (= 5 4))"), fail);
        var error = report.failures().get(1);
        assertEquals("app.checks", error.namespace());
        assertEquals("/p/test/app/checks.clj", error.file());
        assertTrue(error.detail().endsWith("(checks.clj:3)"), error.detail());
        assertEquals("1 test, 1 assertion, all passed",
                ClojureTestReport.bare(pr("Testing a\n\nRan 1 tests containing 1 assertions.\n0 failures, 0 errors.\n")).summary());
        assertThrows(IllegalArgumentException.class, () -> ClojureTestReport.bare(pr("Testing a\n")));
        assertThrows(IllegalArgumentException.class, () -> ClojureTestReport.bare(null));
        assertEquals("No tests ran", ClojureTestReport.bare(pr(
                "Ran 0 tests containing 0 assertions.\n0 failures, 0 errors.\n")).summary());
        assertEquals("0 tests, 1 assertion, all passed", ClojureTestReport.bare(pr(
                "Ran 0 tests containing 1 assertions.\n0 failures, 0 errors.\n")).summary());
        assertEquals("No tests ran", ClojureTestReport.cider(Map.of("summary", Map.of("var", 0))).summary());
        var fixture = ClojureTestReport.bare(pr("""
                Testing app.checks

                ERROR in () (:)
                  actual: Fixture failed

                Ran 0 tests containing 0 assertions.
                0 failures, 1 errors.
                """)).failures().getFirst();
        assertNull(fixture.file());
        assertEquals("actual: Fixture failed", fixture.detail());
    }

    @Test
    void enterVisitsAProjectSourceAndNeverAFileOutsideIt(@TempDir Path directory) throws Exception {
        Path project = Files.createDirectories(directory.resolve("app"));
        Path test = project.resolve("spec/app/core_test.bb");
        Files.createDirectories(test.getParent());
        String content = "(ns app.core-test)\n\n(deftest breaks\n  (is false))\n";
        Files.writeString(test, content);
        Path canonical = test.toRealPath();
        Path outside = Files.writeString(directory.resolve("core_test.clj"), "outside\n");
        // Opening a taggable mode would require the real editor's tag worker.
        EditorHarness h = EditorHarness.create(content);
        ClojureTestBuffer listing = null;
        try {
            Buffer origin = h.buffer();
            origin.setFile(File.getInstance(test.toString()));
            var report = new ClojureTestReport("1 test", List.of(
                    new ClojureTestReport.Failure("app.core-test", "breaks", "fail", "core_test.bb", 4, "x"),
                    new ClojureTestReport.Failure("app.core-test", "escape", "fail", outside.toString(), 1, "")));
            SwingUtilities.invokeAndWait(() -> ClojureTestBuffer.show(h.editor(), origin, project.toString(), report));
            listing = assertInstanceOf(ClojureTestBuffer.class, h.editor().getBuffer());
            assertEquals(canonical, listing.resolve(report.failures().get(0)));
            assertNull(listing.resolve(report.failures().get(1)), "an absolute path outside the project is refused");
            if (project.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Path link = Files.createSymbolicLink(project.resolve("linked.clj"), outside);
                assertNull(listing.resolve(new ClojureTestReport.Failure("app.core-test", "x", "error",
                        link.toString(), 1, "")), "a symlink inside the project must not open an outside file");
                Path alias = Files.createSymbolicLink(directory.resolve("alias"), project);
                Path aliasedTest = alias.resolve(project.relativize(test));
                assertEquals(canonical, listing.resolve(new ClojureTestReport.Failure("app.core-test", "breaks",
                        "fail", aliasedTest.toString(), 4, "")));
            }
            assertNull(listing.resolve(new ClojureTestReport.Failure("app.core-test", "x", "error", "Numbers.java",
                    188, "")), "a frame in a library names no project source");
            Files.writeString(test.getParent().resolve("check.clj"), ";; unrelated helper");
            assertNull(listing.resolve(new ClojureTestReport.Failure("app.core-test", "x", "fail",
                    "check.clj", 1, "")), "a helper's basename must not be attributed to the test package");
            Files.writeString(project.resolve("outside.clj"), ";; local namesake");
            assertNull(listing.resolve(new ClojureTestReport.Failure("app.core-test", "x", "fail",
                    "../outside.clj", 1, "")), "an escaping relative location must not resolve under another root");
            Path duplicate = Files.writeString(project.resolve("core_test.bb"), ";; same basename, different source");
            assertNull(listing.resolve(report.failures().getFirst()), "a bare basename alone cannot resolve duplicates");
            Files.delete(duplicate);
            ClojureTestBuffer shown = listing;
            SwingUtilities.invokeAndWait(() -> {
                Editor editor = Editor.currentEditor();
                assertSame(shown, editor.getBuffer());
                editor.setDot(4, 0);
                ClojureTestBuffer.show(h.editor(), origin, project.toString(), report);
                assertSame(shown, editor.getBuffer(), "refresh the existing listing without changing focus");
                assertEquals(4, editor.getDotLineNumber(), "keep the row of a displayed background listing");
                shown.visitAtCaret();
            });
            boolean[] visited = {false};
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!visited[0] && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> visited[0] = h.editor().getBuffer() == origin);
                if (!visited[0])
                    Thread.sleep(10);
            }
            SwingUtilities.invokeAndWait(() -> {
                Editor editor = Editor.currentEditor();
                assertSame(origin, editor.getBuffer());
                assertEquals(3, editor.getDotLineNumber());
                assertEquals("  (is false))", editor.getDotLine().getText());
            });
        } finally {
            if (listing != null) {
                listing.dispose();
                Editor.getBufferList().remove(listing);
            }
            h.close();
        }
    }
}
