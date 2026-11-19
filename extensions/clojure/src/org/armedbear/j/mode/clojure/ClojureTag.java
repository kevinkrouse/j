/*
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */
package org.armedbear.j.mode.clojure;

import org.armedbear.j.LocalTag;
import org.armedbear.j.Position;

/** Raw name and lookup stay source identity; only presentation is escaped. */
final class ClojureTag extends LocalTag {
    private final String lookupName;
    private final String display;
    private final boolean namespace;

    ClojureTag(String name, String lookupName, Position position, int type, int flags, boolean namespace) {
        super(name, position, type, flags);
        this.lookupName = lookupName;
        // Cached because the sidebar asks on every repaint and hover.
        this.display = ClojureTagFormat.display(name);
        this.namespace = namespace;
    }

    boolean isNamespace() {
        return namespace;
    }

    /** These variables are top-level definitions, not class member fields. */
    @Override
    public boolean isGlobal() {
        return true;
    }

    @Override
    public String getMethodName() {
        return lookupName;
    }

    @Override
    public String getDisplayName() {
        return display;
    }

    @Override
    public String getSidebarText() {
        return display;
    }

    @Override
    public String getLongName() {
        return display;
    }
}
