/*
 * ClojureCompositeIndex.java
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

import java.util.AbstractList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.IntFunction;

/** Immutable chunk index with memoized, snapshot-relative token and form views. */
final class ClojureCompositeIndex extends ClojureIndex {
    record Part(int start, ClojureIndex index) {
    }

    private final ClojureSource source;
    private final List<Part> parts;
    private final int[] starts;
    private final int[] tokenBases;
    private final int[] formBases;
    private final int[] topBases;
    private final int[] childBases;
    private final int[] previousMotion;
    private final int[] nextMotion;
    private final AtomicReferenceArray<View> views;
    private final int tokenCount;
    private final int formCount;
    private final int topCount;
    private final List<ClojureToken> tokens;
    private final List<ClojureForm> forms;
    private final List<ClojureForm> topLevelForms;
    private final ClojureForm root;
    private final boolean inputComplete;
    private final boolean hasErrors;
    private final long operationCount;

    ClojureCompositeIndex(ClojureSource source, List<Part> parts, long parsedOperations) {
        this.source = source;
        this.parts = List.copyOf(parts);
        int count = this.parts.size();
        this.starts = new int[count];
        this.tokenBases = new int[count];
        this.formBases = new int[count];
        this.topBases = new int[count];
        this.childBases = new int[count];
        this.previousMotion = new int[count];
        this.nextMotion = new int[count];
        this.views = new AtomicReferenceArray<>(count);
        int tokensSoFar = 0;
        int formsSoFar = 0;
        int topSoFar = 0;
        int childrenSoFar = 0;
        int previous = -1;
        boolean complete = true;
        boolean errors = false;
        long work = parsedOperations + count;
        for (int i = 0; i < count; ++i) {
            Part part = this.parts.get(i);
            ClojureIndex local = part.index();
            starts[i] = part.start();
            tokenBases[i] = tokensSoFar;
            formBases[i] = formsSoFar;
            topBases[i] = topSoFar;
            childBases[i] = childrenSoFar;
            previousMotion[i] = previous;
            tokensSoFar += local.tokens().size();
            formsSoFar += local.forms().size() - 1;
            topSoFar += local.topLevelForms().size();
            childrenSoFar += local.root().children().size();
            if (!local.topLevelForms().isEmpty())
                previous = i;
            complete &= local.isInputComplete();
            errors |= local.hasErrors();
            ++work;
        }
        int next = -1;
        for (int i = count - 1; i >= 0; --i) {
            nextMotion[i] = next;
            if (!this.parts.get(i).index().topLevelForms().isEmpty())
                next = i;
            ++work;
        }
        this.tokenCount = tokensSoFar;
        this.formCount = formsSoFar + 1;
        this.topCount = topSoFar;
        this.inputComplete = complete;
        this.hasErrors = errors;
        this.operationCount = work;
        this.tokens = new AbstractList<>() {
            @Override
            public ClojureToken get(int index) {
                Objects.checkIndex(index, tokenCount);
                int part = greatestBase(tokenBases, index, null);
                return view(part).token(index - tokenBases[part]);
            }

            @Override
            public int size() {
                return tokenCount;
            }
        };
        this.forms = new AbstractList<>() {
            @Override
            public ClojureForm get(int index) {
                Objects.checkIndex(index, formCount);
                if (index == 0)
                    return root;
                int part = greatestBase(formBases, index - 1, null);
                return view(part).form(index - formBases[part]);
            }

            @Override
            public int size() {
                return formCount;
            }
        };
        this.topLevelForms = new AbstractList<>() {
            @Override
            public ClojureForm get(int index) {
                Objects.checkIndex(index, topCount);
                int part = greatestBase(topBases, index, null);
                ClojureForm local = ClojureCompositeIndex.this.parts.get(part).index()
                        .topLevelForms().get(index - topBases[part]);
                return view(part).form(local.formIndex());
            }

            @Override
            public int size() {
                return topCount;
            }
        };
        int childCount = childrenSoFar;
        List<ClojureForm> children = new AbstractList<>() {
            @Override
            public ClojureForm get(int index) {
                Objects.checkIndex(index, childCount);
                int part = greatestBase(childBases, index, null);
                ClojureForm local = ClojureCompositeIndex.this.parts.get(part).index()
                        .root().children().get(index - childBases[part]);
                return view(part).form(local.formIndex());
            }

            @Override
            public int size() {
                return childCount;
            }
        };
        this.root = ClojureForm.globalRoot(this, children);
    }

    private static int greatestBase(int[] bases, int value, int[] comparisons) {
        int lo = 0;
        int hi = bases.length - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (comparisons != null)
                ++comparisons[0];
            if (bases[mid] <= value) {
                found = mid;
                lo = mid + 1;
            }
            else {
                hi = mid - 1;
            }
        }
        return found;
    }

    private View view(int part) {
        View result = views.get(part);
        if (result == null) {
            synchronized (views) {
                result = views.get(part);
                if (result == null) {
                    result = new View(part);
                    views.set(part, result);
                }
            }
        }
        return result;
    }

    private final class View {
        private final Part part;
        private final int tokenBase;
        private final int formBase;
        private final ClojureToken[] tokens;
        private final ClojureForm[] forms;
        private final IntFunction<ClojureToken> tokenAt;
        private final IntFunction<ClojureForm> formAt;

        View(int partIndex) {
            this.part = parts.get(partIndex);
            this.tokenBase = tokenBases[partIndex];
            this.formBase = formBases[partIndex];
            this.tokens = new ClojureToken[part.index().tokens().size()];
            this.forms = new ClojureForm[part.index().forms().size()];
            this.tokenAt = this::token;
            this.formAt = this::form;
        }

        synchronized ClojureToken token(int index) {
            ClojureToken result = tokens[index];
            if (result == null) {
                result = ClojureToken.translated(source, part.index().tokens().get(index),
                        part.start(), tokenBase, tokenAt);
                tokens[index] = result;
            }
            return result;
        }

        synchronized ClojureForm form(int index) {
            if (index == 0)
                return root;
            ClojureForm result = forms[index];
            if (result == null) {
                result = ClojureForm.translated(ClojureCompositeIndex.this,
                        part.index().formByIndex(index), part.start(), formBase, tokenAt, formAt);
                forms[index] = result;
            }
            return result;
        }
    }

    List<Part> parts() {
        return parts;
    }

    @Override
    public ClojureSource source() {
        return source;
    }

    @Override
    public long revision() {
        return source.revision();
    }

    @Override
    public int length() {
        return source.length();
    }

    @Override
    public List<ClojureToken> tokens() {
        return tokens;
    }

    @Override
    public ClojureForm root() {
        return root;
    }

    @Override
    public ClojureForm formByIndex(int formIndex) {
        return forms.get(formIndex);
    }

    @Override
    public List<ClojureForm> forms() {
        return forms;
    }

    @Override
    public List<ClojureForm> topLevelForms() {
        return topLevelForms;
    }

    @Override
    public ClojureForm formAt(int offset) {
        return lookup(offset, null);
    }

    @Override
    FormAtResult formAtCounted(int offset) {
        int[] comparisons = new int[1];
        ClojureForm form = lookup(offset, comparisons);
        return new FormAtResult(form, comparisons[0]);
    }

    private ClojureForm lookup(int offset, int[] comparisons) {
        if (offset < 0 || offset >= length())
            return null;
        int part = greatestBase(starts, offset, comparisons);
        Part entry = parts.get(part);
        ClojureForm local;
        if (comparisons == null) {
            local = entry.index().formAt(offset - entry.start());
        } else {
            FormAtResult result = entry.index().formAtCounted(offset - entry.start());
            comparisons[0] += result.comparisons();
            local = result.form();
        }
        return local == null ? null : view(part).form(local.formIndex());
    }

    @Override
    public ClojureForm formBefore(int offset) {
        if (offset < 0 || parts.isEmpty())
            return null;
        int part = offset >= length() ? parts.size() - 1 : greatestBase(starts, offset, null);
        Part entry = parts.get(part);
        ClojureForm local = entry.index().formBefore(offset - entry.start());
        if (local != null)
            return view(part).form(local.formIndex());
        part = previousMotion[part];
        if (part < 0)
            return null;
        ClojureIndex previous = parts.get(part).index();
        local = previous.formBefore(previous.length());
        return local == null ? null : view(part).form(local.formIndex());
    }

    @Override
    public ClojureForm formAfter(int offset) {
        if (offset > length() || parts.isEmpty())
            return null;
        int part = offset < 0 ? 0 : greatestBase(starts, offset, null);
        Part entry = parts.get(part);
        ClojureForm local = entry.index().formAfter(offset - entry.start());
        if (local != null)
            return view(part).form(local.formIndex());
        part = nextMotion[part];
        if (part < 0)
            return null;
        local = parts.get(part).index().formAfter(0);
        return local == null ? null : view(part).form(local.formIndex());
    }

    @Override
    public ClojureToken tokenAt(int offset) {
        if (offset < 0 || offset >= length())
            return null;
        int part = greatestBase(starts, offset, null);
        Part entry = parts.get(part);
        ClojureToken local = entry.index().tokenAt(offset - entry.start());
        return local == null ? null : view(part).token(local.index());
    }

    @Override
    public ClojureToken tokenEndingAt(int offset) {
        ClojureToken token = tokenAt(offset);
        int previous = (token == null ? tokenCount : token.index()) - 1;
        if (previous < 0)
            return null;
        ClojureToken candidate = tokens.get(previous);
        return candidate.end() == offset ? candidate : null;
    }

    @Override
    public ClojureToken tokenStartingAt(int offset) {
        ClojureToken token = tokenAt(offset);
        return token != null && token.start() == offset ? token : null;
    }

    @Override
    public boolean isInputComplete() {
        return inputComplete;
    }

    @Override
    public boolean hasErrors() {
        return hasErrors;
    }

    @Override
    public int visitCount() {
        return tokenCount;
    }

    @Override
    public long charsConsumed() {
        return length();
    }

    @Override
    public long operationCount() {
        return operationCount;
    }
}
