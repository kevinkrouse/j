/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

/** One replacement in the captured source, with an absolute post-edit caret. */
record ClojureStructuralEdit(int begin, int end, String replacement, int caret) {}
