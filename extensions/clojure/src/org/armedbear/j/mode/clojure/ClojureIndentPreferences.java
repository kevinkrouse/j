/*
 * ClojureIndentPreferences.java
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

package org.armedbear.j.mode.clojure;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.armedbear.j.Log;
import org.armedbear.j.Preferences;
import org.armedbear.j.PreferencesChangeListener;

/** Reload on preference events, never from a per-line indentation callback. */
final class ClojureIndentPreferences implements PreferencesChangeListener {
    static final String KEY = "clojuremode.indentspec";

    private final Preferences preferences;
    private volatile ClojureIndentSpec spec = ClojureIndentSpec.defaults();
    private volatile String diagnostic;

    ClojureIndentPreferences(Preferences preferences) {
        this.preferences = preferences;
        synchronized (preferences) {
            reload();
            preferences.addPreferencesChangeListener(this);
        }
    }

    ClojureIndentSpec current() {
        return spec;
    }

    String diagnostic() {
        return diagnostic;
    }

    private void reload() {
        String error;
        // Preference callbacks already hold this monitor; preserve their lock order.
        synchronized (preferences) {
            String path = preferences.getStringProperty(KEY);
            if (path == null || path.isBlank()) {
                spec = ClojureIndentSpec.defaults();
                diagnostic = null;
                return;
            }
            try {
                spec = ClojureIndentSpec.parse(Files.readString(Path.of(path), StandardCharsets.UTF_8));
                diagnostic = null;
                return;
            }
            catch (IOException e) {
                error = "cannot read indent spec '" + path + "': " + e.getMessage();
            }
            catch (IllegalArgumentException e) {
                error = "invalid indent spec '" + path + "': " + e.getMessage();
            }
            diagnostic = error;
        }
        Log.warn(error);
    }

    @Override
    public void preferencesChanged() {
        reload();
    }
}
