/*
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */
package org.armedbear.j.mode.clojure;

import java.util.List;
import org.armedbear.j.Buffer;
import org.armedbear.j.GlobalTag;
import org.armedbear.j.LocalTag;
import org.armedbear.j.Position;

final class ClojureGlobalTag extends GlobalTag {
    private final String lookup;
    private final String display;

    private ClojureGlobalTag(String name, String signature, String filename, String canonical, String display) {
        super(name, signature, filename, canonical);
        int space = name.indexOf(' ');
        lookup = space < 0 ? name : name.substring(0, space);
        this.display = display;
    }

    static ClojureGlobalTag create(String name, String signature, String filename, String canonical) {
        String decodedName = ClojureTagFormat.readField(name);
        String decodedSignature = ClojureTagFormat.readField(signature);
        String decodedFilename = ClojureTagFormat.readField(filename);
        String decodedCanonical = canonical == null ? null : ClojureTagFormat.readField(canonical);
        if (decodedName == null || decodedSignature == null || decodedFilename == null
                || canonical != null && decodedCanonical == null)
            return null;
        return new ClojureGlobalTag(decodedName, decodedSignature, decodedFilename, decodedCanonical, name);
    }

    @Override
    public String getMethodName() {
        return lookup;
    }

    @Override
    public String getClassName() {
        return null;
    }

    @Override
    public String getDisplayName() {
        return display;
    }

    @Override
    public String getLongName() {
        return display;
    }

    @Override
    protected Position findInBuffer(Buffer buffer) {
        List<LocalTag> tags = buffer.getTags(true);
        LocalTag candidate = null;
        boolean ambiguous = false;
        if (tags != null) {
            for (LocalTag tag : tags) {
                if (!name.equals(tag.getName()))
                    continue;
                if (signature.equals(tag.getSignature()))
                    return tag.getPosition();
                ambiguous |= candidate != null;
                candidate = tag;
            }
        }
        // A body edit can change the stored signature; never guess between same-named definitions.
        return candidate == null || ambiguous ? null : candidate.getPosition();
    }
}
