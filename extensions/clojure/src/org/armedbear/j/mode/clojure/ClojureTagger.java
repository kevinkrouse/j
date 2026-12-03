/*
 * ClojureTagger.java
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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA 02111-1307, USA.
 */
package org.armedbear.j.mode.clojure;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.armedbear.j.Buffer;
import org.armedbear.j.Constants;
import org.armedbear.j.Formatter;
import org.armedbear.j.Line;
import org.armedbear.j.LocalTag;
import org.armedbear.j.Position;
import org.armedbear.j.SystemBuffer;
import org.armedbear.j.Tagger;

public final class ClojureTagger extends Tagger {
    record Definition(String name, String lookupName, int offset, int type, int flags, boolean namespace) {}

    private enum Privacy { ABSENT, PRIVATE, PUBLIC, UNKNOWN }
    private record Scan(ClojureForms.Cursor cursor, boolean conditional, boolean splice) {}

    static final class Source implements AutoCloseable {
        private SystemBuffer buffer;
        private ClojureIndex index;
        private ClojureIndexProvider.Snapshot borrowed;
        private final long revision;

        private Source(SystemBuffer buffer, ClojureIndex index, ClojureIndexProvider.Snapshot borrowed) {
            this.buffer = buffer;
            this.index = index;
            this.borrowed = borrowed;
            revision = index.revision();
        }

        @Override
        public void close() {
            buffer = null;
            index = null;
            borrowed = null;
        }
    }

    private final ClojureMode mode;
    private final Formatter formatter;
    private final long generation;

    public ClojureTagger(SystemBuffer buffer, ClojureMode mode) {
        super(buffer);
        this.mode = mode;
        formatter = buffer instanceof Buffer live ? live.getFormatter() : null;
        generation = buffer instanceof Buffer live ? live.getFormatterGeneration() : 0;
    }

    private boolean ownsBuffer() {
        if (Thread.currentThread().isInterrupted())
            return false;
        return !(buffer instanceof Buffer live) || formatter != null && live.getMode() == mode
                && live.getFormatter() == formatter && live.getFormatterGeneration() == generation;
    }

    private boolean current(Source source) {
        return source != null && source.buffer == buffer && source.index != null && ownsBuffer()
                && (!(buffer instanceof Buffer live) || live.getTextRevision() == source.revision)
                && (source.borrowed == null || source.borrowed.isCurrent());
    }

    Source capture() {
        if (!ownsBuffer())
            return null;
        if (formatter instanceof ClojureFormatter primary) {
            ClojureIndexProvider.Snapshot snapshot = primary.index();
            return snapshot != null && snapshot.buffer() == buffer && snapshot.generation() == generation
                    && snapshot.isCurrent() && ownsBuffer()
                    ? new Source(buffer, snapshot.index(), snapshot) : null;
        }
        ClojureSource source;
        if (buffer instanceof Buffer live) {
            try {
                live.lockRead();
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            try {
                if (!ownsBuffer())
                    return null;
                source = new ClojureSource(live.getText(), live.getTextRevision());
            }
            finally {
                live.unlockRead();
            }
        } else {
            StringBuilder text = new StringBuilder();
            boolean first = true;
            for (Line line = buffer.getFirstLine(); line != null; line = line.next()) {
                if (!first)
                    text.append('\n');
                text.append(line.getText());
                first = false;
            }
            source = ClojureSource.of(text.toString());
        }
        ClojureIndex index = ClojureIncrementalReader.update(source, null, () -> !ownsBuffer()).index();
        return ownsBuffer() ? new Source(buffer, index, null) : null;
    }

    List<Definition> compute(Source source) {
        if (!current(source))
            return null;
        ClojureForms forms = source.index.logicalForms();
        ArrayDeque<Scan> scans = new ArrayDeque<>();
        scans.push(new Scan(forms.cursor(source.index.root()), false, false));
        ArrayList<Definition> definitions = null;
        while (!scans.isEmpty()) {
            if (!current(source))
                return null;
            Scan scan = scans.peek();
            ClojureForms.Value value = scan.cursor().next();
            if (value == null) {
                scans.pop();
                continue;
            }
            if (scan.conditional()) {
                ClojureForms.Value branch = scan.cursor().next();
                if (branch == null)
                    continue;
                if (value.token() == null || value.token().role() != ClojureTokenRole.KEYWORD)
                    continue;
                if (scan.splice()) {
                    if (branch.hasOnlyMetadataPrefixes() && (branch.collection('(') || branch.collection('[')))
                        scans.push(new Scan(forms.cursor(branch.form()), false, false));
                    continue;
                }
                value = branch;
            }
            ClojureForm form = value.form();
            if (form == null || form.delimiter() != '(')
                continue;
            ClojureTokenRole conditional = value.readerConditionalRole();
            if (conditional != null) {
                scans.push(new Scan(forms.cursor(form), true,
                        conditional == ClojureTokenRole.READER_CONDITION_SPLICE));
                continue;
            }
            if (!value.hasOnlyMetadataPrefixes() || form.isAnonymousFunction())
                continue;
            ClojureForms.Cursor header = forms.cursor(form);
            String head = symbol(header.next());
            if (head == null)
                continue;
            String unqualified = ClojureForms.unqualified(head);
            boolean namespace = unqualified.equals("ns");
            if (!namespace && !unqualified.startsWith("def"))
                continue;
            ClojureForms.Value named = header.next();
            String name = symbol(named);
            if (!namespace && name == null && reference(named)
                    && named.token().role() == ClojureTokenRole.KEYWORD)
                name = named.atomText();
            if (name == null)
                continue;
            String lookup = name;
            if (unqualified.equals("defmethod")) {
                ClojureForms.Value dispatch = header.next();
                if (dispatch == null || !dispatch.complete()
                        || dispatch.token().state() == ClojureTokenState.INVALID)
                    continue;
                name = name + " " + dispatch.text();
            }
            if (definitions == null)
                definitions = new ArrayList<>();
            int flags = switch (unqualified) {
                // These forms do not declare a Var whose visibility metadata can set.
                case "ns", "defmethod", "deftype", "defrecord", "definterface" -> 0;
                default -> privacy(forms, named, header, unqualified) == Privacy.PRIVATE ? Constants.TAG_PRIVATE : 0;
            };
            definitions.add(new Definition(name, lookup, form.open().start(), kind(unqualified), flags, namespace));
        }
        return current(source) ? definitions == null ? List.of() : Collections.unmodifiableList(definitions) : null;
    }

    private static boolean reference(ClojureForms.Value value) {
        return value != null && value.hasOnlyMetadataPrefixes() && value.token() != null
                && value.token().state() == ClojureTokenState.COMPLETE;
    }

    private static String symbol(ClojureForms.Value value) {
        return reference(value) ? value.symbol() : null;
    }

    private static int kind(String head) {
        return switch (head) {
            case "ns" -> Constants.TAG_NAMESPACE;
            case "defrecord" -> Constants.TAG_CLASS;
            case "defn", "defn-", "definline" -> Constants.TAG_DEFUN;
            case "defmacro" -> Constants.TAG_MACRO;
            case "defmulti" -> Constants.TAG_GENERIC_FUNCTION;
            case "deftest", "deftest-" -> Constants.TAG_TEST;
            case "defmethod" -> Constants.TAG_METHOD;
            case "defprotocol", "definterface" -> Constants.TAG_INTERFACE;
            case "deftype" -> Constants.TAG_TYPE;
            default -> Constants.TAG_VAR;
        };
    }

    private static Privacy privacy(ClojureForms forms, ClojureForms.Value named,
            ClojureForms.Cursor header, String head) {
        Privacy result = Privacy.ABSENT;
        for (ClojureToken prefix = forms.index().tokenAt(named.start());
                prefix != null && prefix.role() == ClojureTokenRole.METADATA;) {
            Privacy value = descriptorPrivacy(forms, forms.metadataDescriptor(prefix));
            // Clojure merges repeated name metadata from right to left.
            if (value != Privacy.ABSENT) {
                result = value;
                break;
            }
            prefix = prefix.hasTarget() ? forms.index().tokenAt(prefix.targetStart()) : null;
        }
        if (head.equals("defn-") || head.equals("deftest-"))
            result = Privacy.PRIVATE;
        boolean function = head.equals("defn") || head.equals("defn-")
                || head.equals("defmacro") || head.equals("definline");
        if (!function && !head.equals("defmulti"))
            return result;
        ClojureForms.Value next = header.next();
        if (reference(next) && next.token().role() == ClojureTokenRole.STRING)
            next = header.next();
        if (next != null && next.mapLiteral()) {
            Privacy value = mapPrivacy(forms, next);
            if (value != Privacy.ABSENT)
                result = value;
            next = header.next();
        }
        if (!function || next == null || !next.hasOnlyMetadataPrefixes() || !next.collection('('))
            return result;
        ClojureForms.Cursor arity = forms.cursor(next.form());
        while (next != null && next.hasOnlyMetadataPrefixes() && next.collection('(')) {
            ClojureForms.Value parameters = arity.reset(next.form()).next();
            if (parameters == null || !parameters.hasOnlyMetadataPrefixes() || !parameters.collection('['))
                return result;
            next = header.next();
        }
        if (next != null && next.mapLiteral() && header.next() == null) {
            Privacy value = mapPrivacy(forms, next);
            if (value != Privacy.ABSENT)
                result = value;
        }
        return result;
    }

    private static Privacy descriptorPrivacy(ClojureForms forms, ClojureForms.Value value) {
        if (value == null || !value.complete())
            return Privacy.UNKNOWN;
        if (!value.hasOnlyMetadataPrefixes() && !value.mapLiteral())
            return Privacy.UNKNOWN;
        if (value.hasOnlyMetadataPrefixes() && value.keyword(":private"))
            return Privacy.PRIVATE;
        return value.mapLiteral() ? mapPrivacy(forms, value) : Privacy.ABSENT;
    }

    private static Privacy mapPrivacy(ClojureForms forms, ClojureForms.Value map) {
        if (!map.complete())
            return Privacy.UNKNOWN;
        boolean qualified = map.hasPrefix(ClojureTokenRole.NAMESPACED_MAP)
                || map.hasPrefix(ClojureTokenRole.AUTO_NAMESPACED_MAP);
        Privacy result = Privacy.ABSENT;
        ClojureForms.Cursor entries = forms.cursor(map.form());
        for (ClojureForms.Value key; (key = entries.next()) != null;) {
            ClojureForms.Value value = entries.next();
            if (value == null)
                return Privacy.UNKNOWN;
            // Reader conditionals can change key/value pairing.
            if (key.readerConditionalRole() != null || value.readerConditionalRole() != null)
                return Privacy.UNKNOWN;
            if (key.hasOnlyMetadataPrefixes() && key.keyword(qualified ? ":_/private" : ":private"))
                result = literalPrivacy(value);
        }
        return result;
    }

    private static Privacy literalPrivacy(ClojureForms.Value value) {
        if (!value.complete())
            return Privacy.UNKNOWN;
        if (value.hasOnlyMetadataPrefixes()) {
            if (value.form() != null)
                return value.collection('(') ? Privacy.UNKNOWN : Privacy.PRIVATE;
            return switch (value.token().role()) {
                case NIL -> Privacy.PUBLIC;
                case BOOLEAN -> value.atomText().equals("false") ? Privacy.PUBLIC : Privacy.PRIVATE;
                case NUMBER, KEYWORD, STRING, REGEX, CHARACTER -> Privacy.PRIVATE;
                default -> Privacy.UNKNOWN;
            };
        }
        if (value.mapLiteral())
            return Privacy.PRIVATE;
        if (value.form() != null && value.form().isSetLiteral()) {
            for (ClojureToken prefix : value.form().prefixes())
                if (prefix.role() != ClojureTokenRole.METADATA && prefix.role() != ClojureTokenRole.SET_LITERAL)
                    return Privacy.UNKNOWN;
            return Privacy.PRIVATE;
        }
        return Privacy.UNKNOWN;
    }

    private List<LocalTag> tags(List<Definition> definitions) {
        if (definitions.isEmpty())
            return List.of();
        ArrayList<LocalTag> tags = new ArrayList<>(definitions.size());
        Line line = buffer.getFirstLine();
        int start = 0;
        for (Definition definition : definitions) {
            while (line != null && definition.offset() >= start + line.length() + 1) {
                start += line.length() + 1;
                line = line.next();
            }
            int offset = definition.offset() - start;
            if (line == null || offset < 0 || offset >= line.length())
                throw new IllegalStateException("Definition offset no longer identifies a source line");
            Position position = new Position(line, offset);
            tags.add(new ClojureTag(definition.name(), definition.lookupName(), position,
                    definition.type(), definition.flags(), definition.namespace()));
        }
        return Collections.unmodifiableList(tags);
    }

    boolean publish(Source source, List<Definition> definitions) {
        if (!current(source) || definitions == null)
            return false;
        if (buffer instanceof Buffer live) {
            try {
                live.lockRead();
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            try {
                if (!current(source))
                    return false;
                List<LocalTag> tags = tags(definitions);
                // setTags is synchronized: take that monitor before formatter ownership, never inside it.
                synchronized (live) {
                    if (!current(source))
                        return false;
                    return live.publishForFormatter(formatter, generation, () -> {
                        live.setTags(tags);
                        return Boolean.TRUE;
                    }) != null;
                }
            }
            finally {
                live.unlockRead();
            }
        }
        List<LocalTag> tags = tags(definitions);
        if (!current(source))
            return false;
        buffer.setTags(tags);
        return true;
    }

    @Override
    protected void writeTagField(Writer writer, String value) throws IOException {
        ClojureTagFormat.writeField(writer, value);
    }

    @Override
    public void run() {
        try (Source source = capture()) {
            if (source != null) {
                List<Definition> definitions = compute(source);
                if (definitions != null)
                    publish(source, definitions);
            }
        }
        catch (CancellationException e) {
            // Closing or replacing a buffer is expected to retire its queued work.
        }
    }
}
