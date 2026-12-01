/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.clojure;

/** The innermost symbolic call containing point, never a quoted list or discarded datum. */
public final class ClojureCallHead {
    private ClojureCallHead() {}

    public static String at(ClojureIndex index, int offset) {
        if (offset <= 0 || offset > index.length())
            return null;
        int pos = offset == index.length() ? offset - 1 : offset;
        var token = index.tokenAt(pos);
        if (token != null && (token.isDiscarded() || switch (token.role()) {
            case COMMENT, STRING, REGEX, CHARACTER -> offset < token.end() || token.isProvisional()
                    || token.role() == ClojureTokenRole.COMMENT;
            default -> false;
        }))
            return null;
        String name = null;
        for (var form = index.formAt(pos); form != null && form.open() != null; form = form.parent()) {
            if (offset <= form.open().start() || form.close() != null && offset >= form.end())
                continue;
            if (form.isDiscarded() || form.isMetadataDescriptor() || form.isError())
                return null;
            for (var prefix : form.prefixes())
                if (prefix.role() == ClojureTokenRole.QUOTE || prefix.role() == ClojureTokenRole.SYNTAX_QUOTE
                        || prefix.role() == ClojureTokenRole.TAG)
                    return null;
            if (form.delimiter() != '(')
                continue;
            var head = index.logicalForms().cursor(form).next();
            if (head == null || !head.hasOnlyMetadataPrefixes())
                continue;
            String symbol = head.symbol();
            if ("quote".equals(symbol) || "clojure.core/quote".equals(symbol))
                return null;
            if (name == null && symbol != null)
                name = symbol;
        }
        return name;
    }
}
