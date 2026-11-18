/*
 * ClojureIncrementalReader.java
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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA 02111-1307, USA.
 */
package org.armedbear.j.mode.clojure;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

final class ClojureIncrementalReader {
    private static final int CHECKPOINT_DISTANCE = 4096;

    record Update(ClojureCompositeIndex index, long charactersRead, int chunksRead, int reusedChunks) {}

    private ClojureIncrementalReader() {}

    static Update update(ClojureSource source, ClojureCompositeIndex previous, BooleanSupplier cancelled) {
        check(cancelled);
        List<ClojureCompositeIndex.Part> old = previous == null ? List.of() : previous.parts();
        int prefix = 0;
        int oldSuffix = 0;
        int newSuffix = source.length();
        int delta = 0;
        if (previous != null) {
            ClojureSource before = previous.source();
            int limit = Math.min(before.length(), source.length());
            while (prefix < limit && before.charAt(prefix) == source.charAt(prefix))
                ++prefix;
            if (prefix == before.length() && prefix == source.length()) {
                check(cancelled);
                return new Update(new ClojureCompositeIndex(source, old, 0), 0, 0, old.size());
            }
            oldSuffix = before.length();
            while (oldSuffix > prefix && newSuffix > prefix
                    && before.charAt(oldSuffix - 1) == source.charAt(newSuffix - 1)) {
                --oldSuffix;
                --newSuffix;
            }
            delta = source.length() - before.length();
        }

        List<ClojureCompositeIndex.Part> parts = new ArrayList<>();
        int start = 0;
        int reused = 0;
        // Restart the left chunk at an edit boundary: deleting trivia may join its last token.
        for (ClojureCompositeIndex.Part part : old) {
            int end = part.start() + part.index().length();
            if (end >= prefix)
                break;
            parts.add(part);
            start = end;
            ++reused;
        }
        int candidate = 0;
        while (candidate < old.size() && old.get(candidate).start() < oldSuffix)
            ++candidate;
        long characters = 0;
        long operations = 0;
        int chunks = 0;
        while (start < source.length()) {
            check(cancelled);
            while (candidate < old.size() && old.get(candidate).start() + delta < start)
                ++candidate;
            if (candidate < old.size() && start >= newSuffix
                    && old.get(candidate).start() + delta == start) {
                for (int i = candidate; i < old.size(); ++i) {
                    ClojureCompositeIndex.Part part = old.get(i);
                    parts.add(new ClojureCompositeIndex.Part(part.start() + delta, part.index()));
                    ++reused;
                }
                break;
            }
            int target = start + Math.min(CHECKPOINT_DISTANCE, source.length() - start);
            if (candidate < old.size())
                target = Math.min(target, old.get(candidate).start() + delta);
            ClojureIndex chunk = ClojureReader.parseChunk(source, start, Math.max(1, target - start));
            check(cancelled);
            parts.add(new ClojureCompositeIndex.Part(start, chunk));
            start += chunk.length();
            characters += chunk.charsConsumed();
            operations += chunk.operationCount();
            ++chunks;
        }
        return new Update(new ClojureCompositeIndex(source, parts, operations), characters, chunks, reused);
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new CancellationException("Clojure source snapshot superseded");
    }
}
