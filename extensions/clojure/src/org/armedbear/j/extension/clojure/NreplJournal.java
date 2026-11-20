/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class NreplJournal {
    public enum Kind { TRACE, OUT, ERR, DIAGNOSTIC }

    public record Limits(int maxBytes, int maxEntries, int maxSnippetBytes) {
        public Limits {
            if (maxBytes < 1 || maxEntries < 1 || maxSnippetBytes < 1)
                throw new IllegalArgumentException("Journal limits must be positive");
        }
    }

    public record Entry(long sequence, Kind kind, String text, boolean truncated) {}

    /** latestSequence is the resume cursor, including any loss reported by dropped. */
    public record Batch(List<Entry> entries, long dropped, long latestSequence, boolean hasMore) {}

    private record Retained(Entry entry, int bytes) {}

    private static final Limits DEFAULT_LIMITS = new Limits(2 * 1024 * 1024, 10_000, 16 * 1024);
    private final ArrayDeque<Retained> entries = new ArrayDeque<>();
    private Limits limits;
    private volatile boolean tracing;
    private long sequence;
    private long bytes;

    public NreplJournal() {
        this(DEFAULT_LIMITS);
    }

    public NreplJournal(Limits limits) {
        this.limits = Objects.requireNonNull(limits);
    }

    public void setTracing(boolean enabled) {
        tracing = enabled;
    }

    public boolean tracing() {
        return tracing;
    }

    public synchronized void setLimits(Limits limits) {
        this.limits = Objects.requireNonNull(limits);
        int snippet = Math.min(limits.maxBytes(), limits.maxSnippetBytes());
        for (Iterator<Retained> iterator = entries.iterator(); iterator.hasNext();) {
            Retained retained = iterator.next();
            if (retained.bytes() > snippet) {
                bytes -= retained.bytes();
                iterator.remove();
            }
        }
        trim();
    }

    public void trace(String connectionId, boolean outgoing, Map<String, ?> message) {
        if (!tracing)
            return;
        synchronized (this) {
            if (!tracing)
                return;
            Snippet snippet = snippet();
            snippet.append(connectionId);
            snippet.append(outgoing ? " -> " : " <- ");
            snippet.value(message, 0);
            retain(Kind.TRACE, snippet);
        }
    }

    public synchronized void output(String connectionId, String sessionId, String requestId,
            String text, boolean stderr) {
        Snippet snippet = snippet();
        snippet.append(connectionId);
        snippet.append(" session=");
        snippet.append(sessionId == null ? "?" : sessionId);
        snippet.append(" id=");
        snippet.append(requestId == null ? "?" : requestId);
        snippet.append(" ");
        snippet.append(text);
        retain(stderr ? Kind.ERR : Kind.OUT, snippet);
    }

    public synchronized void diagnostic(String connectionId, String text) {
        Snippet snippet = snippet();
        snippet.append(connectionId);
        snippet.append(" ");
        snippet.append(text);
        retain(Kind.DIAGNOSTIC, snippet);
    }

    private Snippet snippet() {
        return new Snippet(Math.min(limits.maxBytes(), limits.maxSnippetBytes()));
    }

    private void retain(Kind kind, Snippet snippet) {
        Entry entry = new Entry(++sequence, kind, snippet.text.toString(), snippet.truncated);
        entries.addLast(new Retained(entry, snippet.bytes));
        bytes += snippet.bytes;
        trim();
    }

    private void trim() {
        while (entries.size() > limits.maxEntries() || bytes > limits.maxBytes())
            bytes -= entries.removeFirst().bytes();
    }

    public synchronized Batch readAfter(long after, int maxEntries) {
        if (after < 0 || maxEntries < 1)
            throw new IllegalArgumentException("Invalid journal cursor or batch size");
        ArrayList<Entry> result = new ArrayList<>();
        boolean more = false;
        for (Retained retained : entries) {
            if (retained.entry().sequence() <= after)
                continue;
            if (result.size() == maxEntries) {
                more = true;
                break;
            }
            result.add(retained.entry());
        }
        long cursor = more ? result.getLast().sequence() : Math.max(after, sequence);
        long dropped = cursor - after - result.size();
        return new Batch(result.isEmpty() ? List.of() : Collections.unmodifiableList(result),
                dropped, cursor, more);
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized int retainedBytes() {
        return (int) bytes;
    }

    private static final class Snippet {
        final StringBuilder text;
        final int limit;
        int bytes;
        boolean truncated;

        Snippet(int limit) {
            this.limit = limit;
            text = new StringBuilder(Math.min(limit, 256));
        }

        void append(String value) {
            if (truncated)
                return;
            if (value == null)
                value = "?";
            for (int i = 0; i < value.length(); ++i) {
                char first = value.charAt(i);
                int codePoint = first;
                if (Character.isHighSurrogate(first) && i + 1 < value.length()
                        && Character.isLowSurrogate(value.charAt(i + 1))) {
                    codePoint = Character.toCodePoint(first, value.charAt(++i));
                } else if (Character.isSurrogate(first)) {
                    codePoint = '?';
                }
                if (!codePoint(codePoint))
                    return;
            }
        }

        private boolean codePoint(int value) {
            if (truncated)
                return false;
            int count = value < 0x80 ? 1 : value < 0x800 ? 2 : value < 0x10000 ? 3 : 4;
            if (count > limit - bytes) {
                truncated = true;
                return false;
            }
            text.appendCodePoint(value);
            bytes += count;
            return true;
        }

        private boolean full() {
            return truncated;
        }

        void value(Object value, int depth) {
            if (full())
                return;
            if (depth == 16) {
                append("...");
                truncated = true;
            } else if (value instanceof String string) {
                quoted(string);
            } else if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
                append(value.toString());
            } else if (value instanceof Map<?, ?> map) {
                append("{");
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (full())
                        break;
                    if (!first)
                        append(", ");
                    value(entry.getKey(), depth + 1);
                    append(": ");
                    value(entry.getValue(), depth + 1);
                    first = false;
                }
                append("}");
            } else if (value instanceof List<?> list) {
                append("[");
                boolean first = true;
                for (Object item : list) {
                    if (full())
                        break;
                    if (!first)
                        append(", ");
                    value(item, depth + 1);
                    first = false;
                }
                append("]");
            } else {
                append("<unsupported>");
            }
        }

        private void quoted(String value) {
            append("\"");
            for (int i = 0; i < value.length() && !full(); ++i) {
                char c = value.charAt(i);
                if (c == '"' || c == '\\') {
                    codePoint('\\');
                    codePoint(c);
                } else if (c == '\n') {
                    append("\\n");
                } else if (c == '\r') {
                    append("\\r");
                } else if (c == '\t') {
                    append("\\t");
                } else if (Character.isHighSurrogate(c) && i + 1 < value.length()
                        && Character.isLowSurrogate(value.charAt(i + 1))) {
                    codePoint(Character.toCodePoint(c, value.charAt(++i)));
                } else {
                    codePoint(Character.isSurrogate(c) ? '?' : c);
                }
            }
            append("\"");
        }
    }
}
