/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

/** The command's space-separated words: {@code form tail insert}. */
record ClojureEditArgs(boolean form, boolean tail, boolean insert) {
    static final ClojureEditArgs NONE = new ClojureEditArgs(false, false, false);

    static ClojureEditArgs parse(String args) {
        if (args == null || args.isBlank())
            return NONE;
        boolean form = false, tail = false, insert = false;
        for (String word : args.split("\\s+")) {
            switch (word) {
                case "form" -> form = true;
                case "tail" -> tail = true;
                case "insert" -> insert = true;
                default -> {
                }
            }
        }
        return new ClojureEditArgs(form, tail, insert);
    }
}
