/*
 * VimKeyMap.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.vim;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.armedbear.j.Directories;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.Log;
import org.armedbear.j.Property;

/**
 * The bindings, one trie per mapping mode, read from a table.
 *
 * The built-in map is a resource next to this class rather than a pile of Java
 * statements, so that the whole thing is configuration: a user can read it,
 * copy it, and point the {@code vimKeyMap} preference at their own.
 *
 * <p>Table format, whitespace separated, {@code #} comments and blank lines
 * ignored:
 *
 * <pre>
 * # modes  keys          kind      command          args
 * n,v,o    w             motion    moveByWords      forward
 * n,v,o    f&lt;character&gt;  motion    moveToChar       forward,inclusive
 * n        i             action    enterInsertMode  at=here
 * n        &lt;Left&gt;        keytokey  h
 * </pre>
 *
 * Modes are the letters vim's map commands use ({@code n v o i}). Args are
 * comma separated; {@code name=value} sets a value and a bare {@code name} is
 * shorthand for {@code name=true}. A command with no args writes {@code -}.
 */
public final class VimKeyMap {
    /** The built-in table, as a resource beside this class. */
    public static final String DEFAULT_RESOURCE = "default-keymap.conf";

    private final Map<MappingMode, KeyStrokeTrie<VimCommand>> tries = new EnumMap<>(MappingMode.class);

    /** Every row added, in order, so the map can be copied. */
    private final List<VimCommand> rows = new ArrayList<>();

    /**
     * The map as it was before a vimrc changed it, which a noremap's keys
     * and the table's own key-to-key rows mean; null while unchanged.
     */
    private VimKeyMap builtIn;

    public VimKeyMap() {
        for (MappingMode mode : MappingMode.values())
            tries.put(mode, new KeyStrokeTrie<VimCommand>());
    }

    /** Keeps a copy of the map as it is now, before the first mapping. */
    void keepBuiltIn() {
        if (builtIn != null)
            return;
        builtIn = new VimKeyMap();
        for (VimCommand row : rows)
            builtIn.add(row);
    }

    /** Drops the built-in bindings of longer sequences that start with keys, in modes. */
    void shadowBuiltIns(Set<MappingMode> modes, List<String> keys) {
        final Set<VimCommand> builtIns = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        builtIns.addAll(getBuiltIn().rows);
        builtIns.removeAll(leaderBound);
        for (MappingMode mode : modes)
            tries.get(mode).removeLonger(keys, builtIns::contains);
    }

    /** The map without a vimrc's mappings. */
    public VimKeyMap getBuiltIn() {
        return builtIn != null ? builtIn : this;
    }

    private static VimKeyMap shared;
    private static VimOptions sharedOptions;

    /**
     * The key map every editor uses: the built-in table, then whatever the
     * user's vimrc changes about it.
     *
     * Built once. Nothing reloads it yet, so a change to the vimrc needs a
     * restart, the way j's own key map files did before autoReloadKeyMaps.
     */
    public static synchronized VimKeyMap getShared() {
        if (shared == null) {
            shared = getConfigured();
            sharedOptions = new VimOptions();
            loadVimrc(shared, sharedOptions);
        }
        return shared;
    }

    /**
     * The table to start from: the user's if the vimKeyMap preference names
     * one, otherwise the built-in.
     *
     * A named file replaces the built-in table rather than adding to it, so
     * that someone who wants a different set of bindings gets exactly theirs.
     * To change a few bindings, use a vimrc.
     */
    private static VimKeyMap getConfigured() {
        final String filename = Editor.preferences().getStringProperty(Property.VIM_KEY_MAP);
        if (filename == null)
            return readDefault();
        final File file = File.getInstance(filename);
        if (file == null || !file.isFile()) {
            Log.error("vimKeyMap: no such file: " + filename);
            return readDefault();
        }
        final VimKeyMap keyMap = new VimKeyMap();
        try (Reader reader = new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8)) {
            keyMap.load(reader);
        }
        catch (IOException e) {
            Log.error(e);
            return readDefault();
        }
        return keyMap;
    }

    public static synchronized VimOptions getSharedOptions() {
        getShared();
        return sharedOptions;
    }

    /** Forgets the shared map, so the next use rebuilds it. */
    public static synchronized void reset() {
        shared = null;
        sharedOptions = null;
    }

    /**
     * Uses this map instead of building one.
     *
     * For tests, which must not read whatever vimrc the person running them
     * happens to have.
     */
    public static synchronized void setShared(VimKeyMap keyMap, VimOptions options) {
        shared = keyMap;
        sharedOptions = options;
    }

    private static final java.util.regex.Pattern MAPLEADER =
            java.util.regex.Pattern.compile("^\\s*let\\s+(?:g:)?mapleader\\s*=\\s*(.*)$");

    /**
     * A vimrc's mapleader, vim's backslash if it sets none: the quoted string
     * after the last {@code let mapleader =}, or its first word if unquoted,
     * without any comment after it.
     */
    static String leaderOf(String vimrc) {
        String leader = "\\";
        for (String line : vimrc.split("\n")) {
            final java.util.regex.Matcher m = MAPLEADER.matcher(line.stripTrailing());
            if (!m.matches())
                continue;
            String value = VimrcParser.letValue(m.group(1));
            if (value != null)
                leader = value;
        }
        return leader;
    }

    // A leader as keys in the table's notation.
    static String notation(String leader) {
        return leader.equals("<") ? "<lt>" : leader.replace(" ", "<Space>").replace("\t", "<Tab>");
    }

    // The vimrc, read once: its leader binds the map's <leader> rows before
    // its own maps are applied, so that those still win.
    private static void loadVimrc(VimKeyMap keyMap, VimOptions options) {
        final File file = File.getInstance(Directories.getConfigDirectory(), "vimrc");
        String text = null;
        if (file != null && file.isFile()) {
            try (Reader reader = new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8)) {
                final StringBuilder sb = new StringBuilder();
                final char[] buf = new char[8192];
                for (int n; (n = reader.read(buf)) > 0;)
                    sb.append(buf, 0, n);
                text = sb.toString();
            }
            catch (IOException e) {
                Log.error(e);
            }
        }
        keyMap.bindLeader(text == null ? "\\" : leaderOf(text));
        if (text == null)
            return;
        try {
            new VimrcParser(keyMap, options).load(new java.io.StringReader(text));
        }
        catch (IOException e) {
            Log.error(e);
        }
    }

    /** The built-in map, its <leader> rows bound to vim's backslash. */
    public static VimKeyMap getDefault() {
        final VimKeyMap keyMap = readDefault();
        keyMap.bindLeader("\\");
        return keyMap;
    }

    // The built-in map, or an empty one if the resource cannot be read; its
    // <leader> rows not bound yet.
    private static VimKeyMap readDefault() {
        final VimKeyMap keyMap = new VimKeyMap();
        try (InputStream in = VimKeyMap.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) {
                Log.error("vim: missing key map resource " + DEFAULT_RESOURCE);
                return keyMap;
            }
            keyMap.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        catch (IOException e) {
            Log.error(e);
        }
        return keyMap;
    }

    /**
     * The normal mode keys, in vim notation, that run the j command named
     * name; the table's first such binding still in effect, or null.
     */
    public String keysFor(String name) {
        final KeyStrokeTrie<VimCommand> trie = tries.get(MappingMode.NORMAL);
        for (VimCommand row : rows) {
            if (row.getKind() != VimCommand.Kind.EDITOR_COMMAND
                    || !row.getModes().contains(MappingMode.NORMAL)
                    || !row.getCommand().equalsIgnoreCase(name))
                continue;
            // A later mapping of the same keys replaces this row.
            KeyStrokeTrie.Match<VimCommand> m = trie.match(KeyNotation.tokenize(row.getKeys()));
            if (m.value == row || m.fallback == row)
                return row.getKeys();
        }
        return null;
    }

    /** The rows still in effect in some mode, in table order: not replaced by a later mapping. */
    public List<VimCommand> getEffectiveRows() {
        List<VimCommand> effective = new ArrayList<>();
        for (VimCommand row : rows) {
            List<String> keys = KeyNotation.tokenize(row.getKeys());
            for (MappingMode mode : row.getModes()) {
                KeyStrokeTrie.Match<VimCommand> m = tries.get(mode).match(keys);
                if (m.value == row || m.fallback == row) {
                    effective.add(row);
                    break;
                }
            }
        }
        return effective;
    }

    public KeyStrokeTrie<VimCommand> getTrie(MappingMode mode) {
        return tries.get(mode);
    }

    /**
     * Adds every binding in a table.
     *
     * A bad row is logged and skipped rather than thrown, so that one typo in
     * a user's map costs them that binding and not the editor.
     */
    public void load(Reader reader) throws IOException {
        final BufferedReader in = new BufferedReader(reader);
        String line;
        int lineNumber = 0;
        while ((line = in.readLine()) != null) {
            ++lineNumber;
            final String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.charAt(0) == '#')
                continue;
            try {
                if (trimmed.contains("<leader>"))
                    leaderRows.add(trimmed);
                else
                    add(parse(trimmed));
            }
            catch (RuntimeException e) {
                Log.error("vim key map, line " + lineNumber + ": " + e.getMessage() + " in: " + trimmed);
            }
        }
    }

    // The rows bound under the leader: like a plugin's mappings in vim, a
    // vimrc's mapping of the start of one keeps it, and waits for it.
    private final Set<VimCommand> leaderBound = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    // Rows with <leader> in their keys, bound once the leader is known.
    private final List<String> leaderRows = new ArrayList<>();

    /** Binds the rows that use the leader, as a vimrc's mapleader says, before the vimrc's own maps. */
    void bindLeader(String leader) {
        this.leader = leader;
        synchronized (this) {
            modeMaps.clear();
        }
        final String notation = notation(leader);
        for (String row : leaderRows) {
            try {
                final VimCommand command = parse(row.replace("<leader>", notation));
                leaderBound.add(command);
                add(command);
            }
            catch (RuntimeException e) {
                Log.error("vim key map: " + e.getMessage() + " in: " + row);
            }
        }
        leaderRows.clear();
    }

    // The leader <leader> rows were bound to, and the local leader a mode's
    // table binds <localleader> to: vim's backslash unless a vimrc says.
    private String leader = "\\";
    private String localLeader = "\\";

    // Each mode's own table, read once: a mode with none maps to this map.
    private final Map<org.armedbear.j.Mode, VimKeyMap> modeMaps = new java.util.IdentityHashMap<>();

    /**
     * The bindings mode's buffers have before this map's, as a vim
     * buffer-local mapping is matched before a global one, or null when the
     * mode has none. Its {@code <localleader>} is the vimrc's
     * maplocalleader and its {@code <leader>} this map's leader.
     */
    public synchronized VimKeyMap forMode(org.armedbear.j.Mode mode) {
        if (mode == null)
            return null;
        VimKeyMap own = modeMaps.get(mode);
        if (own == null) {
            own = readModeTable(mode);
            modeMaps.put(mode, own == null ? this : own);
        }
        return own == this ? null : own;
    }

    /** Structural rows every form-editing mode gets, under its own table. */
    static final String SEXP_RESOURCE = "sexp-keymap.conf";

    /** Structural rows that replace core keys, dropped when vimSexpMappings is false. */
    static final String SEXP_CORE_RESOURCE = "sexp-core-keymap.conf";

    private VimKeyMap readModeTable(org.armedbear.j.Mode mode) {
        final String resource = mode.getVimKeyMapResource();
        // The element reader, not mere sexp movement: a backend without one
        // (the Lisp shell) would take these rows and refuse every one.
        final boolean structural =
                mode.getStructuralEditing().supports(org.armedbear.j.StructuralEditing.Operation.ELEMENTS);
        if (resource == null && !structural)
            return null;
        final StringBuilder text = new StringBuilder();
        // Later rows replace earlier ones with the same keys, so the mode's
        // own table comes last and wins.
        if (structural) {
            if (mode.getBooleanProperty(Property.VIM_SEXP_MAPPINGS)
                    && !appendResource(text, VimKeyMap.class, SEXP_CORE_RESOURCE, mode))
                return null;
            if (!appendResource(text, VimKeyMap.class, SEXP_RESOURCE, mode))
                return null;
        }
        if (resource != null && !appendResource(text, mode.getClass(), resource, mode))
            return null;
        final String local = notation(localLeader);
        final VimKeyMap own = new VimKeyMap();
        try {
            own.load(new java.io.StringReader(
                    text.toString().replace("<localleader>", local).replace("<LocalLeader>", local)));
        }
        catch (IOException e) {
            Log.error(e);
            return null;
        }
        own.bindLeader(leader);
        return own;
    }

    private static boolean appendResource(StringBuilder text, Class<?> owner, String resource, org.armedbear.j.Mode mode) {
        try (InputStream in = owner.getResourceAsStream(resource)) {
            if (in == null) {
                Log.error("vim: missing key map resource " + resource + " for " + mode);
                return false;
            }
            text.append(new String(in.readAllBytes(), StandardCharsets.UTF_8)).append('\n');
            return true;
        }
        catch (IOException e) {
            Log.error(e);
            return false;
        }
    }

    /** Sets the leader a mode's {@code <localleader>} rows are bound to, as a vimrc's maplocalleader does. */
    synchronized void setLocalLeader(String localLeader) {
        this.localLeader = localLeader;
        modeMaps.clear();
    }

    public void add(VimCommand command) {
        rows.add(command);
        final List<String> keys = KeyNotation.tokenize(command.getKeys());
        for (MappingMode mode : command.getModes())
            tries.get(mode).put(keys, command);
    }

    static VimCommand parse(String row) {
        final String[] fields = row.split("\\s+", 5);
        if (fields.length < 3)
            throw new IllegalArgumentException("expected at least modes, keys and kind");

        final Set<MappingMode> modes = parseModes(fields[0]);
        final String keys = fields[1];
        final VimCommand.Kind kind = VimCommand.Kind.parse(fields[2]);
        final String command = fields.length > 3 ? fields[3] : "";
        final Map<String, String> args = parseArgs(fields.length > 4 ? fields[4] : "-");

        if (kind != VimCommand.Kind.IDLE && command.isEmpty())
            throw new IllegalArgumentException("no command named");

        return new VimCommand(modes, keys, kind, command, args);
    }

    private static Set<MappingMode> parseModes(String field) {
        final Set<MappingMode> modes = new LinkedHashSet<>();
        for (String letter : field.split(",")) {
            if (letter.length() != 1)
                throw new IllegalArgumentException("a mode is one letter, not \"" + letter + "\"");
            modes.add(MappingMode.forLetter(letter.charAt(0)));
        }
        return modes;
    }

    private static Map<String, String> parseArgs(String field) {
        final Map<String, String> args = new LinkedHashMap<>();
        if (field.equals("-"))
            return args;
        for (String arg : field.split(",")) {
            final String trimmed = arg.trim();
            if (trimmed.isEmpty())
                continue;
            final int eq = trimmed.indexOf('=');
            if (eq < 0)
                args.put(trimmed, "true");
            else
                args.put(trimmed.substring(0, eq).trim(), trimmed.substring(eq + 1).trim());
        }
        return args;
    }
}
