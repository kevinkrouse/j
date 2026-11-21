/*
 * ClojureModes.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

package org.armedbear.j.mode.clojure;

import java.util.List;
import org.armedbear.j.extension.ModeDescriptor;
import org.armedbear.j.extension.ModeProvider;

public final class ClojureModes implements ModeProvider {
    @Override
    public List<ModeDescriptor> modes() {
        return List.of(
            new ModeDescriptor(
                0,
                ClojureMode.NAME,
                ClojureMode.class,
                ClojureMode::create,
                true,
                ".+\\.clj[sc]?$",
                List.of("clj", "cljs", "cljc"),
                List.of("clojure", "clj", "cljs", "cljc")
            ),
            new ModeDescriptor(
                0,
                EdnMode.NAME,
                EdnMode.class,
                EdnMode::create,
                true,
                ".+\\.edn$",
                List.of(),
                List.of("edn")
            ),
            new ModeDescriptor(
                0,
                ClojureReplMode.NAME,
                ClojureReplMode.class,
                ClojureReplMode::create,
                false,
                null,
                List.of(),
                List.of()
            )
        );
    }
}
