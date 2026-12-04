/*
 * TodoKeywords.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TODO-style annotations inside comments. The keywords are the
 * {@link Property#TODO_KEYWORDS} preference: a comma list of
 * {@code KEYWORD[:SEVERITY]} rules, severity one of ERROR, WARN or INFO,
 * default INFO. A keyword matches case-sensitively at a word boundary
 * followed by a colon -- {@code TODO:}, not a bare {@code TODO} -- so
 * prose never matches. The three severities map to the todoError,
 * todoWarn and todoInfo formats a mode registers.
 */
public final class TodoKeywords {

    /** Severity index of a hit: 0 error, 1 warn, 2 info. */
    public static final int ERROR = 0;
    public static final int WARN = 1;
    public static final int INFO = 2;

    /** One keyword hit: the keyword and its colon, as a span of the line. */
    public static final class Hit {
        public final int severity;
        public final int begin;
        public final int end;

        Hit(int severity, int begin, int end) {
            this.severity = severity;
            this.begin = begin;
            this.end = end;
        }
    }

    // The compiled preference: one regex per severity, and the string
    // they were compiled from.
    private static volatile Pattern[] patterns = null;
    private static volatile String patternsSource = null;

    private TodoKeywords() {}

    /**
     * The keyword hits in {@code text[begin, end)}, in order of offset,
     * none overlapping; earlier severities win on a tie. The source is
     * the TODO_KEYWORDS preference value. Returns null if the source
     * names no keywords.
     */
    public static List<Hit> scan(CharSequence text, int begin, int end, String source) {
        final Pattern[] ps = patterns(source);
        if (ps == null)
            return null;
        List<Hit> hits = null;
        for (int severity = 0; severity < ps.length; severity++) {
            if (ps[severity] == null)
                continue;
            final Matcher m = ps[severity].matcher(text);
            m.region(begin, end);
            while (m.find()) {
                if (hits == null)
                    hits = new ArrayList<>();
                hits.add(new Hit(severity, m.start(), m.end()));
            }
        }
        if (hits == null)
            return null;
        // Earlier offset first; on a tie the earlier severity wins.
        hits.sort(
            (a, b) -> a.begin != b.begin ? Integer.compare(a.begin, b.begin) : Integer.compare(a.severity, b.severity));
        // Drop a hit a kept one overlaps.
        int at = begin;
        int kept = 0;
        for (int i = 0; i < hits.size(); i++) {
            final Hit hit = hits.get(i);
            if (hit.begin >= at) {
                hits.set(kept++, hit);
                at = hit.end;
            }
        }
        return kept == 0 ? null : hits.subList(0, kept);
    }

    /**
     * The keywords' regex, every severity together: what a find's pattern
     * is so its results jump to the keyword. Same match rule as scan.
     */
    public static String regex(String source) {
        final StringBuilder all = new StringBuilder();
        for (String part : source.split(",")) {
            final String spec = part.trim();
            if (spec.isEmpty())
                continue;
            final int colon = spec.lastIndexOf(':');
            final String keyword = colon < 0 ? spec : spec.substring(0, colon).trim();
            if (keyword.isEmpty())
                continue;
            if (all.length() > 0)
                all.append('|');
            all.append(Pattern.quote(keyword));
        }
        return all.length() == 0 ? null : "\\b(?:" + all + "):";
    }

    // The three severity regexes for source, compiled once per value.
    private static Pattern[] patterns(String source) {
        if (source.equals(patternsSource))
            return patterns;
        final StringBuilder[] parts = { new StringBuilder(), new StringBuilder(), new StringBuilder() };
        for (String part : source.split(",")) {
            final String spec = part.trim();
            if (spec.isEmpty())
                continue;
            final int colon = spec.lastIndexOf(':');
            final String keyword = colon < 0 ? spec : spec.substring(0, colon).trim();
            final String severity = colon < 0 ? "INFO" : spec.substring(colon + 1).trim();
            if (keyword.isEmpty())
                continue;
            final int index = switch (severity.toUpperCase()) {
                case "ERROR" -> ERROR;
                case "WARN" -> WARN;
                default -> INFO;
            };
            if (parts[index].length() > 0)
                parts[index].append('|');
            parts[index].append(Pattern.quote(keyword));
        }
        final Pattern[] ps = new Pattern[3];
        boolean any = false;
        for (int i = 0; i < 3; i++) {
            if (parts[i].length() > 0) {
                ps[i] = Pattern.compile("\\b(?:" + parts[i] + "):");
                any = true;
            }
        }
        patterns = any ? ps : null;
        patternsSource = source;
        return patterns;
    }
}
