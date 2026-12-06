/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.armedbear.j.mode.clojure.Edn;

/**
 * A finished test run: its summary and every failing or erring assertion.
 * {@link #cider} reads cider-nrepl's structured results; {@link #bare} reads
 * the report {@code clojure.test} prints.
 */
record ClojureTestReport(String summary, List<Failure> failures) {
    /** {@code file} is as reported: a bare name, a relative or an absolute path, or null; {@code line} 0 when unknown. */
    record Failure(String namespace, String var, String type, String file, int line, String detail) {}

    private static final int DETAIL_LIMIT = 4000;
    private static final Pattern HEADER = Pattern.compile("(FAIL|ERROR) in \\(([^)]*)\\)(?: \\((.*):(-?\\d*)\\))?");
    private static final Pattern RAN = Pattern.compile("Ran (\\d+) tests containing (\\d+) assertions\\.");
    private static final Pattern COUNTS = Pattern.compile("(\\d+) failures, (\\d+) errors\\.");

    ClojureTestReport {
        failures = List.copyOf(failures);
    }

    /** cider-nrepl 0.50.2's reply: {@code results} by namespace and var, and a {@code summary} of counts. */
    static ClojureTestReport cider(Map<String, Object> data) {
        if (!(data.get("summary") instanceof Map<?, ?> summary))
            throw new IllegalArgumentException("the server's test reply has no summary");
        List<Failure> failures = new ArrayList<>();
        if (data.get("results") instanceof Map<?, ?> results)
            for (var byNamespace : results.entrySet())
                if (byNamespace.getValue() instanceof Map<?, ?> vars)
                    for (var byVar : vars.entrySet())
                        if (byVar.getValue() instanceof List<?> assertions)
                            for (Object assertion : assertions)
                                if (assertion instanceof Map<?, ?> result)
                                    failure(String.valueOf(byNamespace.getKey()), String.valueOf(byVar.getKey()), result,
                                            failures);
        return new ClojureTestReport(summary(count(summary, "var"), count(summary, "test"),
                count(summary, "fail"), count(summary, "error")), failures);
    }

    private static void failure(String namespace, String var, Map<?, ?> result, List<Failure> failures) {
        String type = text(result.get("type"));
        if (!"fail".equals(type) && !"error".equals(type))
            return;
        StringBuilder detail = new StringBuilder();
        for (String key : List.of("context", "message", "expected", "actual", "error")) {
            String value = text(result.get(key));
            if (value != null && !value.isBlank())
                detail.append(key).append(": ").append(value.strip()).append('\n');
        }
        failures.add(new Failure(namespace, var, type, text(result.get("file")), number(result.get("line")),
                bounded(detail.toString())));
    }

    /** The {@code pr-str} of clojure.test's printed report, as the bare evaluation returns it. */
    static ClojureTestReport bare(String value) {
        if (value == null || !(Edn.read(value) instanceof String report))
            throw new IllegalArgumentException("the bare test run returned no report");
        List<Failure> failures = new ArrayList<>();
        String namespace = null;
        Failure open = null;
        StringBuilder detail = new StringBuilder();
        Matcher header = HEADER.matcher(""), ran = RAN.matcher(""), counts = COUNTS.matcher("");
        int tests = -1, assertions = 0, failed = -1, errors = 0;
        boolean boundary = true;
        for (var lines = report.lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            boolean failure = boundary && header.reset(line).matches();
            boolean total = boundary && ran.reset(line).matches();
            // clojure.test starts entries with a blank line. A message such
            // as "Testing a value" inside an entry is not a namespace header.
            boolean testing = boundary && line.startsWith("Testing ");
            boundary = line.isEmpty();
            if (open != null && (failure || total || testing)) {
                failures.add(withDetail(open, detail));
                open = null;
            }
            if (testing) {
                namespace = line.substring("Testing ".length()).strip();
            } else if (failure) {
                String vars = header.group(2).strip();
                String file = header.group(3);
                String type = header.group(1).equals("FAIL") ? "fail" : "error";
                open = new Failure(namespace, vars.isEmpty() ? "<fixture>" : vars.substring(vars.lastIndexOf(' ') + 1),
                        type, file == null || file.isBlank() ? null : file, locationLine(header.group(4)), "");
                detail.setLength(0);
            } else if (total) {
                tests = Integer.parseInt(ran.group(1));
                assertions = Integer.parseInt(ran.group(2));
            } else if (tests >= 0 && counts.reset(line).matches()) {
                failed = Integer.parseInt(counts.group(1));
                errors = Integer.parseInt(counts.group(2));
            } else if (open != null && detail.length() <= DETAIL_LIMIT) {
                detail.append(line).append('\n');
            }
        }
        if (open != null)
            failures.add(withDetail(open, detail));
        if (tests < 0 || failed < 0)
            throw new IllegalArgumentException("the bare test run printed no clojure.test summary");
        return new ClojureTestReport(summary(tests, assertions, failed, errors), failures);
    }

    private static Failure withDetail(Failure failure, StringBuilder detail) {
        return new Failure(failure.namespace(), failure.var(), failure.type(), failure.file(), failure.line(),
                bounded(detail.toString().strip()));
    }

    private static int locationLine(String text) {
        if (text == null || text.isEmpty())
            return 0;
        try {
            return Math.max(0, Integer.parseInt(text));
        } catch (NumberFormatException outOfRange) {
            return 0;
        }
    }

    private static String summary(int tests, int assertions, int failed, int errors) {
        if (tests == 0 && assertions == 0 && failed == 0 && errors == 0)
            return "No tests ran";
        String totals = tests + (tests == 1 ? " test" : " tests") + ", " + assertions
                + (assertions == 1 ? " assertion" : " assertions");
        if (failed == 0 && errors == 0)
            return totals + ", all passed";
        return totals + ", " + failed
                + (failed == 1 ? " failure, " : " failures, ") + errors + (errors == 1 ? " error" : " errors");
    }

    private static String bounded(String text) {
        return text.length() <= DETAIL_LIMIT ? text : text.substring(0, DETAIL_LIMIT) + "\u2026";
    }

    private static int count(Map<?, ?> summary, String key) {
        return number(summary.get(key));
    }

    private static int number(Object value) {
        return value instanceof Number n && n.longValue() > 0 && n.longValue() <= Integer.MAX_VALUE ? n.intValue() : 0;
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }
}
