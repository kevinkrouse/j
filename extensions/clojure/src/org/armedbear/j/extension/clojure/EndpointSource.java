/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

/** Provenance of an endpoint; a shadow or figwheel endpoint can switch evaluators. */
public enum EndpointSource {
    GENERIC, SHADOW_PORT_FILE, SHADOW_LAUNCH, FIGWHEEL_LAUNCH;

    /** A shadow or figwheel endpoint is switch-capable by construction. */
    public boolean switchCapableByConstruction() {
        return this != GENERIC;
    }
}
