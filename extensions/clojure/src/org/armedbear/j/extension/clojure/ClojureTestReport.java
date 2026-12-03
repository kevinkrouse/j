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
    private static final Pattern HEADER = Pattern.compile("(FAIL|ERROR) in \\((.*)\\) \\((.*):(\\d+)\\)");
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
        return new ClojureTestReport(summary(count(summary, "test"), count(summary, "pass") + count(summary, "fail")
                + count(summary, "error"), count(summary, "fail"), count(summary, "error")), failures);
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
        Matcher ran = null;
        Matcher counts = null;
        for (String line : report.split("\n", -1)) {
            Matcher header = HEADER.matcher(line);
            Matcher total = RAN.matcher(line);
            Matcher tally = COUNTS.matcher(line);
            boolean ends = header.matches() || total.matches() || line.startsWith("Testing ");
            if (ends && open != null) {
                failures.add(withDetail(open, detail));
                open = null;
            }
            if (line.startsWith("Testing ")) {
                namespace = line.substring("Testing ".length()).strip();
            } else if (header.matches()) {
                String[] vars = header.group(2).strip().split("\\s+");
                open = new Failure(namespace, vars[vars.length - 1], header.group(1).equals("FAIL") ? "fail" : "error",
                        header.group(3), Integer.parseInt(header.group(4)), "");
                detail.setLength(0);
            } else if (total.matches()) {
                ran = total;
            } else if (tally.matches() && ran != null) {
                counts = tally;
            } else if (open != null && detail.length() <= DETAIL_LIMIT) {
                detail.append(line).append('\n');
            }
        }
        if (open != null)
            failures.add(withDetail(open, detail));
        if (ran == null || counts == null)
            throw new IllegalArgumentException("the bare test run printed no clojure.test summary");
        return new ClojureTestReport(summary(Integer.parseInt(ran.group(1)), Integer.parseInt(ran.group(2)),
                Integer.parseInt(counts.group(1)), Integer.parseInt(counts.group(2))), failures);
    }

    private static Failure withDetail(Failure failure, StringBuilder detail) {
        return new Failure(failure.namespace(), failure.var(), failure.type(), failure.file(), failure.line(),
                bounded(detail.toString().strip()));
    }

    private static String summary(int tests, int assertions, int failed, int errors) {
        if (failed == 0 && errors == 0)
            return tests + (tests == 1 ? " test" : " tests") + ", " + assertions + " assertions, all passed";
        return tests + (tests == 1 ? " test" : " tests") + ", " + assertions + " assertions, " + failed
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
