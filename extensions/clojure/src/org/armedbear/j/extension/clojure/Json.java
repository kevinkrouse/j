/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** RFC 8259 JSON as Maps, Lists, Strings, Doubles, Booleans and nulls. */
final class Json {
    private final String text;
    private int at;

    private Json(String text) {
        this.text = text;
    }

    static Object parse(String text) {
        Json json = new Json(text);
        Object value = json.value();
        json.space();
        if (json.at != text.length())
            throw json.error("trailing text");
        return value;
    }

    private IllegalArgumentException error(String what) {
        return new IllegalArgumentException("JSON: " + what + " at " + at);
    }

    private void space() {
        while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0)
            at++;
    }

    private Object value() {
        space();
        if (at >= text.length())
            throw error("unexpected end");
        char c = text.charAt(at);
        return switch (c) {
            case '{' -> object();
            case '[' -> array();
            case '"' -> string();
            case 't' -> word("true", Boolean.TRUE);
            case 'f' -> word("false", Boolean.FALSE);
            case 'n' -> word("null", null);
            default -> number();
        };
    }

    private Object word(String word, Object value) {
        if (!text.startsWith(word, at))
            throw error("bad literal");
        at += word.length();
        return value;
    }

    private Map<String, Object> object() {
        Map<String, Object> map = new HashMap<>();
        at++;
        space();
        if (at < text.length() && text.charAt(at) == '}') {
            at++;
            return map;
        }
        while (true) {
            space();
            if (at >= text.length() || text.charAt(at) != '"')
                throw error("expected a key");
            String key = string();
            space();
            if (at >= text.length() || text.charAt(at++) != ':')
                throw error("expected ':'");
            map.put(key, value());
            space();
            if (at >= text.length())
                throw error("unclosed object");
            char c = text.charAt(at++);
            if (c == '}')
                return map;
            if (c != ',')
                throw error("expected ',' or '}'");
        }
    }

    private List<Object> array() {
        List<Object> list = new ArrayList<>();
        at++;
        space();
        if (at < text.length() && text.charAt(at) == ']') {
            at++;
            return list;
        }
        while (true) {
            list.add(value());
            space();
            if (at >= text.length())
                throw error("unclosed array");
            char c = text.charAt(at++);
            if (c == ']')
                return list;
            if (c != ',')
                throw error("expected ',' or ']'");
        }
    }

    private String string() {
        StringBuilder out = new StringBuilder();
        at++;
        while (true) {
            if (at >= text.length())
                throw error("unclosed string");
            char c = text.charAt(at++);
            if (c == '"')
                return out.toString();
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (at >= text.length())
                throw error("unclosed escape");
            char e = text.charAt(at++);
            switch (e) {
                case '"', '\\', '/' -> out.append(e);
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    if (at + 4 > text.length())
                        throw error("short \\u escape");
                    out.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
                    at += 4;
                }
                default -> throw error("bad escape");
            }
        }
    }

    private Double number() {
        int start = at;
        while (at < text.length() && "+-0123456789.eE".indexOf(text.charAt(at)) >= 0)
            at++;
        if (start == at)
            throw error("unexpected character");
        try {
            return Double.valueOf(text.substring(start, at));
        }
        catch (NumberFormatException e) {
            throw error("bad number");
        }
    }
}
