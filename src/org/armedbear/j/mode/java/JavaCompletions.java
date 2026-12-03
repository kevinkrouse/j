/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.mode.java;

import static org.armedbear.j.Constants.STATE_NEUTRAL;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.TreeMap;
import org.armedbear.j.CancellationToken;
import org.armedbear.j.CompletionCandidate;
import org.armedbear.j.CompletionRequest;
import org.armedbear.j.LexicalContext;
import org.armedbear.j.TextLine;

/** Initial Java completion: keywords and identifiers in source, without type or scope resolution. */
final class JavaCompletions {
    private JavaCompletions() {}

    private static final List<String> KEYWORDS = keywords();

    private static List<String> keywords() {
        try (InputStream input = JavaMode.class.getResourceAsStream("JavaMode.keywords")) {
            if (input == null)
                throw new IllegalStateException("Java keyword resource missing");
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                return reader.lines().map(String::trim).filter(word -> !word.isEmpty()).toList();
            }
        }
        catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static List<CompletionCandidate> complete(CompletionRequest request, CancellationToken cancellation) {
        TreeMap<String, CompletionCandidate> found = new TreeMap<>();
        String prefix = request.prefix();
        int prefixStart = request.caretOffset() - prefix.length();
        boolean member = prefixStart > 0 && request.source().charAt(prefixStart - 1) == '.';
        if (!member)
            for (String keyword : KEYWORDS)
                if (keyword.startsWith(prefix) && !keyword.equals(prefix))
                    found.put(keyword, new CompletionCandidate(keyword, CompletionCandidate.Kind.NONE, "keyword"));
        String source = request.source();
        int state = STATE_NEUTRAL;
        int base = 0;
        while (base < source.length()) {
            cancellation.throwIfCancelled();
            int end = source.indexOf('\n', base);
            if (end < 0)
                end = source.length();
            TextLine line = new TextLine(source.substring(base, end));
            line.setFlags(state);
            LexicalContext[] contexts = new LexicalContext[line.length() + 1];
            JavaFormatter.Cursor cursor = new JavaFormatter.Cursor(line, line.length(), contexts, true);
            cursor.run();
            state = cursor.nextLineState();
            String text = line.getText();
            for (int i = 0; i < text.length();) {
                cancellation.throwIfCancelled();
                int cp = text.codePointAt(i);
                if (contexts[i] == LexicalContext.NEUTRAL
                        && ((cp >= '0' && cp <= '9')
                                || (cp == '.' && i + 1 < text.length() && Character.isDigit(text.charAt(i + 1))))) {
                    i = JavaFormatter.scanNumber(text, i, text.length());
                    continue;
                }
                if (contexts[i] != LexicalContext.NEUTRAL || !Character.isJavaIdentifierStart(cp)) {
                    i += Character.charCount(cp);
                    continue;
                }
                int start = i;
                do {
                    i += Character.charCount(text.codePointAt(i));
                } while (i < text.length()
                        && Character.isJavaIdentifierPart(text.codePointAt(i))
                        && contexts[i] == LexicalContext.NEUTRAL);
                String identifier = text.substring(start, i);
                // The token currently being completed supplies no evidence for a candidate.
                if (base + start == prefixStart)
                    continue;
                if (identifier.startsWith(prefix) && !identifier.equals(prefix) && !KEYWORDS.contains(identifier))
                    found.putIfAbsent(identifier,
                            new CompletionCandidate(identifier, CompletionCandidate.Kind.NONE, "buffer"));
            }
            base = end + 1;
        }
        cancellation.throwIfCancelled();
        return List.copyOf(found.values());
    }
}
