/*
 * ClojureReader.java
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

import static org.armedbear.j.mode.clojure.ClojureLexicon.EOF_TRUNCATED;
import static org.armedbear.j.mode.clojure.ClojureLexicon.isDigit;
import static org.armedbear.j.mode.clojure.ClojureLexicon.isNumberTerminating;
import static org.armedbear.j.mode.clojure.ClojureLexicon.isTerminating;
import static org.armedbear.j.mode.clojure.ClojureLexicon.isWhitespace;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * A tolerant Clojure source reader: it indexes what is written, never
 * evaluates it. Malformed and incomplete editing input is ordinary
 * data — a bad escape, a mismatched closer, a character literal that
 * ran out of characters — recorded as a diagnostic on the token or
 * form that owns it, and indexing continues. Nothing here throws for
 * bad input.
 *
 * <p>It recognizes the full Phase 1 lexical grammar: whitespace and
 * comments, the four delimiter kinds with unmatched, mismatched and
 * missing delimiters retained diagnostically, strings and regexes,
 * symbols/keywords/numbers, character literals (named, Unicode and
 * octal; a supplementary character is one INVALID token, as the JVM
 * reader rejects it), and every reader prefix with chained
 * operands. The governing rule throughout: locating the span and
 * judging the value are separate. The span is always exact and always
 * stops at the lexical boundary; the state says what is wrong.
 *
 * <h2>Prefix chains</h2>
 * A run of prefixes in front of a value is a chain: {@code #_'foo}
 * is {@code QUOTE} inside {@code DISCARD}. The chain is structural,
 * not decorative: the decorated token or form lists it in
 * {@link ClojureToken#prefixes()} / {@link ClojureForm#prefixes()},
 * outermost first, and each prefix records its operand as a span
 * ({@link ClojureToken#operandKind()}, {@link ClojureToken#operandStart()},
 * {@link ClojureToken#operandEnd()}) — the inner prefix plus the
 * value it decorates. A prefix with no operand because the input ended
 * is PROVISIONAL with {@link ClojureToken.OperandKind#NONE}; one
 * terminated by a closer is INVALID — the boundary already exists,
 * so nothing more can arrive to satisfy the prefix.
 *
 * <h2>Metadata constructs</h2>
 * {@code ^} is a two-operand prefix: {@code ^descriptor target}.
 * The descriptor is the metadata value ({@code :private},
 * {@code String}, {@code {:tag T}}) and the target is the value the
 * metadata decorates — {@code ^:private f} decorates {@code f}, not
 * {@code :private}. The metadata token records both spans
 * ({@link ClojureToken#descriptorStart()} /
 * {@link ClojureToken#descriptorEnd()} and
 * {@link ClojureToken#targetStart()} / {@link ClojureToken#targetEnd()});
 * its single-operand span mirrors the target span so single-operand
 * consumers still see the decorated value. Chained metadata
 * ({@code ^:private ^String f}) nests. A descriptor that is a form
 * ({@code ^{:tag T} f}) is the metadata's own value: it is not
 * decorated by the {@code ^} and it does not count toward the
 * enclosing map's entry parity — the whole construct is one value.
 * A missing descriptor or target leaves the metadata token PROVISIONAL
 * with the missing span {@code -1}; recovery at a closer or end of
 * input never lets a later unrelated form steal the prefix.
 *
 * <h2>Discards</h2>
 * A {@code #_} makes its operand discarded data: the decorated form
 * (or token) and everything inside it carry
 * {@link ClojureForm#isDiscarded()} / {@link ClojureToken#isDiscarded()}.
 * Discarded data is never a value: it does not satisfy a prefix outside
 * the discard, so {@code '#_x y} quotes {@code y}, {@code ^:m #_x y}
 * decorates {@code y} and {@code #_#_a b c} discards {@code a} and
 * {@code b}. Ownership propagates forward in O(1) amortized work per token: a
 * frame inherits discarded-ness from its prefix chain or its parent
 * frame, and every token is marked as it is emitted. No region is
 * ever rescanned, so nested and repeated discards stay linear.
 * Discarded data stays in the token stream and the form tree; the
 * motion queries ({@link ClojureIndex#formBefore},
 * {@link ClojureIndex#formAfter}, {@link ClojureIndex#topLevelForms})
 * skip it. The JVM reader still reads discarded data, so it is still
 * validated: {@code #_{:a}} is an odd map and {@code #_#?(x 1)} a bad
 * feature.
 *
 * <h2>Linearity</h2>
 * One pass over the source. {@link ClojureIndex#operationCount()}
 * counts the real work of that pass — every token emitted and every
 * code unit it consumed, every form opened or closed, every prefix-chain entry resolved, and
 * every discard mark propagated — and grows linearly with the
 * source. {@link ClojureIndex#charsConsumed()} and
 * {@link ClojureIndex#visitCount()} are consistency facts, not the
 * linearity witness. The reader never rescans a suffix; queries on
 * the published index are binary searches over pre-sorted arrays.
 *
 * <h2>Reader conditionals</h2>
 * {@code #?} and {@code #?@} require a list after optional whitespace.
 * Branches are never evaluated or selected, and every branch is
 * validated statically as a keyword feature plus a form, whatever the
 * dialect. That deliberately differs from the JVM reader, which stops
 * at the first matching feature and never inspects the tail after it:
 * {@code #?(:clj 1 x)} is accepted by Clojure but INVALID here. A
 * {@code #?@} branch value must be a list or vector. A {@code #?@}
 * landing in a collection splices an unknown number of values, so that
 * collection's map or branch parity is not judged.
 *
 * <h2>Token boundaries</h2>
 * One predicate, the JVM reader's whitespace-or-terminating-macro test,
 * ends every symbol, keyword, tag, namespace, arg and character-literal
 * tail: {@code [a@b]} is {@code a} then {@code @b}, while {@code a'b} is
 * one symbol. Numbers also stop at the non-terminating macros
 * {@code '}, {@code #} and {@code %}: {@code [1'x]} is {@code 1} then
 * {@code 'x}.
 */
public final class ClojureReader {
    private ClojureReader() {
    }

    /** Index a string snapshot. */
    public static ClojureIndex parse(String text) {
        return parse(ClojureSource.of(text));
    }

    /** Index a source snapshot. Never throws for malformed input. */
    public static ClojureIndex parse(ClojureSource source) {
        return new Parse(source).run();
    }

    // Only neutral top-level boundaries can be resumed without an inherited reader chain.
    static ClojureIndex parseChunk(ClojureSource source, int start, int minimumLength) {
        return new Parse(source.slice(start, source.length()), Math.max(1, minimumLength)).run();
    }

    /**
     * One parse pass. Mutable only while running; everything it
     * publishes is immutable. Raw token records are frozen into
     * {@link ClojureToken}s and raw frame records into
     * {@link ClojureForm}s after the scan, so the scan itself never
     * allocates the published objects and never looks back.
     */
    private static final class Parse {
        private final ClojureSource src;
        private final ClojureLexicon lexical;
        private final int len;
        private final int stopAfter;
        // A dispatch may depend on trivia beyond the token it emits.
        private int lookaheadEnd;
        private int pos;
        private boolean hasErrors;
        private boolean sawUnclosed;

        /** Raw token record: start, end, role, state, delimiter. */
        private static final class RawToken {
            int start;
            int end;
            ClojureTokenRole role;
            ClojureTokenState state;
            char delim;
            /** Prefix chain decorating this token, outermost first. */
            List<Integer> prefixes = List.of();
            ClojureToken.OperandKind operandKind = ClojureToken.OperandKind.NONE;
            int operandStart = -1;
            int operandEnd = -1;
            /** METADATA only: the descriptor (metadata value) span; -1 when missing. */
            int descriptorStart = -1;
            int descriptorEnd = -1;
            /** METADATA only: the decorated target span; -1 when missing. */
            int targetStart = -1;
            int targetEnd = -1;
            boolean discarded;
        }

        /**
         * A prefix awaiting its operand. An ordinary prefix awaits one
         * value; a METADATA prefix awaits two — a descriptor (the
         * metadata value) then a target (the decorated value).
         *
         * <p>{@link #discardIndex} is the chain index of the innermost
         * DISCARD at or outside this entry, carried at push time so
         * {@link #underDiscard()} is O(1) and discard propagation
         * never rescans the token stream.
         */
        private static final class Pending {
            final int tokenIndex;
            final ClojureTokenRole role;
            final boolean metadata;
            final int discardIndex;
            int descriptorStart = -1;
            int descriptorEnd = -1;

            Pending(int tokenIndex, ClojureTokenRole role, boolean metadata, int discardIndex) {
                this.tokenIndex = tokenIndex;
                this.role = role;
                this.metadata = metadata;
                this.discardIndex = discardIndex;
            }

            boolean hasDescriptor() {
                return descriptorStart >= 0;
            }

            /** A metadata prefix that has no descriptor yet: the next value is its descriptor. */
            boolean awaitingDescriptor() {
                return metadata && !hasDescriptor();
            }

            boolean underDiscard() {
                return discardIndex >= 0;
            }
        }

        /**
         * The pending prefix chain as an immutable cons list, innermost
         * entry first. Push, capture and restore are O(1): a frame
         * stores the chain node it was opened under and the working
         * chain is just a field rebound on resolve, so nested metadata
         * never copies an outer list.
         *
         * <p>Invariant: chains are never joined. Each chain belongs to
         * one frame interior; a closer or the end of input dangles that
         * interior chain before the frame's own chain resumes. Nodes are
         * therefore never copied, spliced or mutated, and every node's
         * {@link #size} is its exact length.
         */
        private static final class Chain {
            static final Chain EMPTY = new Chain(null, null, 0);
            final Pending entry;
            final Chain outer;
            final int size;

            private Chain(Pending entry, Chain outer, int size) {
                this.entry = entry;
                this.outer = outer;
                this.size = size;
            }

            Chain push(Pending p) {
                return new Chain(p, this, size + 1);
            }

            boolean isEmpty() {
                return entry == null;
            }
        }

        /**
         * The reader-type of a completed value, used only to validate
         * role-specific operands (a metadata descriptor's type, a
         * namespaced-map's map target, a conditional branch feature).
         * It never carries a value — the reader does not evaluate.
         */
        private enum ValueKind {
            SYMBOL, KEYWORD, STRING, REGEX, CHARACTER, NUMBER, BOOLEAN, NIL,
            MAP, VECTOR, SET, LIST, OTHER,
            /**
             * A reader conditional's value: whichever branch a dialect
             * selects, so it passes every operand check.
             */
            UNKNOWN;

            /** Kinds the Clojure reader accepts as a {@code ^} descriptor: Symbol, Keyword, String, Vector, Map. */
            boolean validMetadataDescriptor() {
                return this == SYMBOL || this == KEYWORD || this == STRING
                        || this == MAP || this == VECTOR || this == UNKNOWN;
            }

            /** Kinds that are IObj: symbols and persistent collection literals. */
            boolean metadataCapable() {
                return this == SYMBOL || this == MAP || this == VECTOR
                        || this == SET || this == LIST || this == UNKNOWN;
            }

            /** A conditional branch feature must read as a keyword. */
            boolean validFeature() {
                return this == KEYWORD || this == UNKNOWN;
            }

            /** A {@code #?@} branch value must implement java.util.List. */
            boolean spliceable() {
                return this == LIST || this == VECTOR || this == UNKNOWN;
            }
        }

        /** Raw frame record for one open form. */
        private static final class Frame {
            final int formIndex;
            final int parentIndex;
            final int start;
            final int openTokenIndex;
            final char open;
            final List<Integer> children = new ArrayList<>();
            /**
             * The full pending chain at open time. When the form is an
             * ordinary value, these entries decorate it; when it is a
             * metadata descriptor ({@link #asDescriptor}), none of
             * them do — they consume the construct instead.
             */
            final Chain chainAtOpen;
            /**
             * True when the innermost pending prefix was a METADATA
             * still awaiting its descriptor: this form IS that
             * descriptor. A descriptor is decorated by none of the
             * chain it belongs to, and is not a value of the
             * enclosing form.
             */
            final boolean asDescriptor;
            final boolean discarded;
            /**
             * Whether this form is part of a metadata descriptor: the
             * descriptor itself, the value of a prefix construct that is
             * the descriptor ({@code {:b 1}} in {@code ^^:a {:b 1} x}), or
             * anything inside one. Set at open time from the chain and the
             * parent frame, so the whole subtree carries the role without
             * a later pass.
             */
            final boolean descriptorRole;
            final boolean setLiteral;
            final boolean anonymousFunction;
            /**
             * The token indices of the prefixes that decorate this
             * form, outermost first, computed at open time. Empty for
             * a metadata descriptor: the consuming {@code ^} and
             * everything outside it decorate the construct, not the
             * descriptor form.
             */
            final int[] prefixIndices;
            /** The {@code #?}/{@code #?@} token whose branch list this is; -1 otherwise. */
            final int conditionalTokenIndex;
            /**
             * Inside an anonymous-function literal at any depth, discarded
             * or not: the JVM reader's arg environment is live there, so
             * {@code %} spellings are checked and a nested {@code #(} is
             * an error.
             */
            final boolean insideAnonymousFunction;
            /** Value items emitted directly into this form, for map and branch parity. */
            int valueCount;
            /**
             * A {@code #?@} landed here: it splices an unknown number of
             * values, so map and branch parity, and every branch position
             * after it, are unknown and go unchecked.
             */
            boolean arityUnknown;

            Frame(int formIndex, int parentIndex, int start, int openTokenIndex,
                    char open, Chain chainAtOpen, boolean asDescriptor, boolean discarded,
                    boolean descriptorRole, boolean setLiteral, boolean anonymousFunction,
                    int[] prefixIndices, int conditionalTokenIndex,
                    boolean insideAnonymousFunction) {
                this.formIndex = formIndex;
                this.parentIndex = parentIndex;
                this.start = start;
                this.openTokenIndex = openTokenIndex;
                this.open = open;
                this.chainAtOpen = chainAtOpen;
                this.asDescriptor = asDescriptor;
                this.discarded = discarded;
                this.descriptorRole = descriptorRole;
                this.setLiteral = setLiteral;
                this.anonymousFunction = anonymousFunction;
                this.prefixIndices = prefixIndices;
                this.conditionalTokenIndex = conditionalTokenIndex;
                this.insideAnonymousFunction = insideAnonymousFunction;
            }
        }

        /** A closed form, waiting to be frozen. */
        private static final class ClosedForm {
            final Frame frame;
            final int closeTokenIndex;
            final ClojureFormState state;

            ClosedForm(Frame frame, int closeTokenIndex, ClojureFormState state) {
                this.frame = frame;
                this.closeTokenIndex = closeTokenIndex;
                this.state = state;
            }
        }

        private final List<RawToken> raw = new ArrayList<>();
        /** Closed forms in close order; children close before their parent. */
        private final List<ClosedForm> closed = new ArrayList<>();
        private final List<Frame> stack = new ArrayList<>();
        /**
         * The chain of prefixes waiting for their operand, innermost
         * entry first. A cons list: push, capture and restore are
         * O(1), so nested metadata never copies an outer chain.
         */
        private Chain pending = Chain.EMPTY;
        /**
         * Real parser work: every token emitted and every code unit it
         * consumed, every frame opened or closed, every prefix-chain entry resolved, and every discard
         * mark propagated. Grows linearly with the source; the
         * linearity witness tests assert against.
         */
        private long operations;
        private int nextFormIndex;
        /** Out-result of {@link #decoratingPrefixes}: the run ended at an awaiting METADATA. */
        private boolean decorationStoppedAtDescriptor;

        Parse(ClojureSource source) {
            this(source, Integer.MAX_VALUE);
        }

        Parse(ClojureSource source, int stopAfter) {
            this.src = source;
            this.lexical = ClojureLexicon.of(source);
            this.len = source.length();
            this.stopAfter = stopAfter;
        }

        ClojureIndex run() {
            // The root frame: form 0, the synthetic top level.
            stack.add(new Frame(nextFormIndex++, -1, 0, -1, '\0',
                    Chain.EMPTY, false, false, false, false, false, new int[0], -1, false));
            while (pos < len) {
                char c = src.charAt(pos);
                if (isWhitespace(c)) {
                    whitespace();
                }
                else if (c == ';') {
                    comment();
                }
                else if (c == '(' || c == '[' || c == '{') {
                    openForm(c);
                }
                else if (c == ')' || c == ']' || c == '}') {
                    closeForm(c);
                }
                else if (c == '"') {
                    string(false);
                }
                else if (c == '\\') {
                    character();
                }
                else if (c == '\'') {
                    prefix(ClojureTokenRole.QUOTE, 1);
                }
                else if (c == '`') {
                    prefix(ClojureTokenRole.SYNTAX_QUOTE, 1);
                }
                else if (c == '~') {
                    if (pos + 1 < len && src.charAt(pos + 1) == '@')
                        prefix(ClojureTokenRole.UNQUOTE_SPLICING, 2);
                    else
                        prefix(ClojureTokenRole.UNQUOTE, 1);
                }
                else if (c == '@') {
                    prefix(ClojureTokenRole.DEREF, 1);
                }
                else if (c == '^') {
                    prefix(ClojureTokenRole.METADATA, 1);
                }
                else if (c == ':') {
                    keyword();
                }
                else if (c == '%') {
                    percent();
                }
                else if (c == '#') {
                    hash();
                }
                else {
                    symbolOrNumber();
                }
                if (pos >= stopAfter && pos >= lookaheadEnd && stack.size() == 1 && pending.isEmpty())
                    break;
            }
            finish();
            return freeze();
        }

        // ---- lexical runs -------------------------------------------------

        private void whitespace() {
            int start = pos;
            while (pos < len && isWhitespace(src.charAt(pos)))
                ++pos;
            emit(start, pos, ClojureTokenRole.WHITESPACE, ClojureTokenState.COMPLETE, '\0');
        }

        private void comment() {
            int start = pos;
            while (pos < len && src.charAt(pos) != '\n' && src.charAt(pos) != '\r')
                ++pos;
            emit(start, pos, ClojureTokenRole.COMMENT, ClojureTokenState.COMPLETE, '\0');
        }

        /**
         * A keyword is the whole run after {@code :}, judged
         * by the JVM reader's symbol syntax. Auto-resolved
         * {@code ::name} and {@code ::alias/name} are kept as written;
         * the alias is never resolved. A bare {@code :} or {@code ::},
         * or a namespace still awaiting its name ({@code :foo/}), is
         * PROVISIONAL only at end of input (editor policy); bounded, it
         * is INVALID.
         */
        private void keyword() {
            int start = pos;
            ++pos; // ':'
            while (pos < len && !isTerminating(src.charAt(pos)))
                ++pos;
            ClojureTokenState state;
            if (isValidKeyword(start, pos))
                state = ClojureTokenState.COMPLETE;
            else if (pos == len && (pos - start == 1
                    || (pos - start == 2 && src.charAt(start + 1) == ':')
                    || awaitsName(start, pos, true)))
                state = ClojureTokenState.PROVISIONAL;
            else
                state = ClojureTokenState.INVALID;
            emit(start, pos, ClojureTokenRole.KEYWORD, state, '\0');
            valueEmitted();
        }

        /**
         * {@code %} tokens. {@code %}, {@code %&} and {@code %N} (N a
         * positive integer without a leading zero) are args. Inside an
         * anonymous-function literal any other spelling ({@code %0},
         * {@code %foo}) is an INVALID arg, discarded or not; outside one
         * it is an ordinary symbol.
         */
        private void percent() {
            int start = pos;
            ++pos; // '%'
            while (pos < len && !isTerminating(src.charAt(pos)))
                ++pos;
            if (isArgLiteral(start + 1, pos)) {
                emit(start, pos, ClojureTokenRole.ARG, ClojureTokenState.COMPLETE, '\0');
                valueEmitted();
            }
            else if (stack.get(stack.size() - 1).insideAnonymousFunction) {
                emit(start, pos, ClojureTokenRole.ARG, ClojureTokenState.INVALID, '\0');
                valueEmitted();
            }
            else {
                atom(start, pos);
            }
        }

        private boolean isArgLiteral(int i, int end) {
            return lexical.isArgLiteral(i, end);
        }

        private void symbolOrNumber() {
            int start = pos;
            // The JVM reader takes the number path on a digit, or a sign then a digit.
            char c = src.charAt(pos);
            boolean number = isDigit(c)
                    || ((c == '+' || c == '-') && pos + 1 < len && isDigit(src.charAt(pos + 1)));
            if (number) {
                while (pos < len && !isNumberTerminating(src.charAt(pos)))
                    ++pos;
            }
            else {
                while (pos < len && !isTerminating(src.charAt(pos)))
                    ++pos;
            }
            if (pos == start) {
                // Nothing token-like here (cannot happen with this
                // tokenizer); consume one character so the pass advances.
                ++pos;
            }
            atom(start, pos);
        }

        /**
         * Emit a symbol, number, nil or boolean token. An invalid token is
         * PROVISIONAL only at end of input and only when it stops exactly
         * where the grammar still needs a character (editor policy):
         * a number tail such as {@code 1e}, {@code 0x}, {@code 2r},
         * {@code 1/}, or a namespace awaiting its name ({@code foo/}).
         * A complete-but-wrong token such as {@code 08} stays INVALID.
         */
        private void atom(int start, int end) {
            ClojureTokenRole role = classifySymbol(start, end);
            ClojureTokenState state = ClojureTokenState.COMPLETE;
            if (role == ClojureTokenRole.INVALID) {
                state = ClojureTokenState.INVALID;
                if (end == len) {
                    if (isDigitLed(start, end)) {
                        if (isIncompleteNumber(start, end)) {
                            role = ClojureTokenRole.NUMBER;
                            state = ClojureTokenState.PROVISIONAL;
                        }
                    }
                    else if (awaitsName(start, end, false)) {
                        role = ClojureTokenRole.SYMBOL;
                        state = ClojureTokenState.PROVISIONAL;
                    }
                }
            }
            emit(start, end, role, state, '\0');
            valueEmitted();
        }

        private ClojureTokenRole classifySymbol(int start, int end) {
            if (src.contentEquals(start, end, "nil"))
                return ClojureTokenRole.NIL;
            if (src.contentEquals(start, end, "true") || src.contentEquals(start, end, "false"))
                return ClojureTokenRole.BOOLEAN;
            if (isNumeric(start, end))
                return ClojureTokenRole.NUMBER;
            // Clojure reads every digit-led token as a number, so one failing the grammar is an error, not a symbol.
            if (isDigitLed(start, end))
                return ClojureTokenRole.INVALID;
            if (!isValidSymbol(start, end))
                return ClojureTokenRole.INVALID;
            if (isQualified(start, end))
                return ClojureTokenRole.QUALIFIED_SYMBOL;
            return ClojureTokenRole.SYMBOL;
        }

        private boolean isValidSymbol(int start, int end) {
            return lexical.isValidSymbol(start, end);
        }

        private boolean isValidKeyword(int start, int end) {
            return lexical.isValidKeyword(start, end);
        }

        private boolean awaitsName(int start, int end, boolean keyword) {
            return lexical.awaitsName(start, end, keyword);
        }

        private boolean isDigitLed(int start, int end) {
            return lexical.isDigitLed(start, end);
        }

        private boolean isNumeric(int start, int end) {
            return lexical.isNumeric(start, end);
        }

        private boolean isQualified(int start, int end) {
            return lexical.isQualified(start, end);
        }

        private boolean isIncompleteNumber(int start, int end) {
            return lexical.isIncompleteNumber(start, end);
        }

        // ---- strings and regexes -----------------------------------------

        /**
         * A string or regex literal. Physical newlines inside the
         * quotes are accepted as written. Escapes are validated, not
         * blindly skipped: a bounded bad escape (`"a\q"`) makes the
         * literal INVALID with the whole span located, while an escape
         * cut off by end of input (`"a\` or `"a\\u00`) stays
         * PROVISIONAL — the next keystroke can complete it.
         *
         * <p>Regex bodies copy their escapes through unchanged, never
         * judging them by the string escape grammar; a terminated regex
         * is then judged the way the JVM reader judges it, by
         * {@link Pattern#compile} ({@code #"a\qb"} and {@code #"["} are
         * INVALID, {@code #"\d"} is fine).
         */
        private void string(boolean regex) {
            int start = pos;
            if (regex)
                ++pos; // '#'
            ++pos; // opening quote
            ClojureTokenState state = ClojureTokenState.COMPLETE;
            boolean terminated = false;
            while (pos < len) {
                char c = src.charAt(pos);
                if (c == '\\') {
                    if (pos + 1 >= len) {
                        ++pos;
                        state = ClojureTokenState.PROVISIONAL;
                        break;
                    }
                    if (!regex) {
                        int after = checkStringEscape(pos);
                        if (after == EOF_TRUNCATED) {
                            // The escape runs to end of input, so the
                            // literal owns the rest of the source and the
                            // next keystroke can finish it.
                            pos = len;
                            state = ClojureTokenState.PROVISIONAL;
                            break;
                        }
                        if (after < 0) {
                            // Bounded bad escape: the literal is
                            // malformed but its span still runs to the
                            // closing quote (or end of input), so
                            // recovery continues from there.
                            state = ClojureTokenState.INVALID;
                            hasErrors = true;
                            ++pos;
                            continue;
                        }
                        pos = after;
                        continue;
                    }
                    pos += 2; // a regex copies the escape through
                }
                else if (c == '"') {
                    ++pos;
                    terminated = true;
                    break;
                }
                else {
                    ++pos; // any character, including newlines
                }
            }
            if (!terminated)
                state = ClojureTokenState.PROVISIONAL;
            else if (regex && !isValidRegex(start + 2, pos - 1))
                state = ClojureTokenState.INVALID;
            emit(start, pos, regex ? ClojureTokenRole.REGEX : ClojureTokenRole.STRING, state, '\0');
            valueEmitted();
        }

        /** Compiling validates the snapshot's regex syntax; nothing is evaluated. */
        private boolean isValidRegex(int bodyStart, int bodyEnd) {
            if (bodyStart < bodyEnd && "*+?".indexOf(src.charAt(bodyStart)) >= 0)
                return false;
            try {
                // An anchor disables literal-search optimization; leading quantifiers must not bind to it.
                String syntaxOnly = src.appendTo(
                        new StringBuilder(bodyEnd - bodyStart + 2).append("\\A"), bodyStart, bodyEnd).toString();
                Pattern.compile(syntaxOnly);
                return true;
            }
            catch (PatternSyntaxException e) {
                return false;
            }
        }

        private int checkStringEscape(int pos) {
            return lexical.checkStringEscape(pos, true);
        }

        // ---- character literals ------------------------------------------

        /**
         * A character literal, read the way the JVM reader reads it: the
         * backslash takes the next character whatever it is — whitespace,
         * a delimiter, {@code ;} or {@code "} included — and the token
         * then extends through the terminating-character run. The whole
         * run is judged as one literal: a single character, a name, a
         * {@code \\u}/{@code \o} escape, or INVALID ({@code \a1},
         * {@code \(a} and {@code \ x} are one bad token each). Only a
         * backslash that ends the input still awaits its character.
         */
        private void character() {
            int start = pos;
            ++pos; // '\'
            ClojureTokenState state;
            if (pos >= len) {
                state = ClojureTokenState.PROVISIONAL;
            }
            else {
                ++pos; // the first character is never a boundary
                while (pos < len && !isTerminating(src.charAt(pos)))
                    ++pos;
                state = characterState(start + 1, pos);
            }
            emit(start, pos, ClojureTokenRole.CHARACTER, state, '\0');
            valueEmitted();
        }

        private ClojureTokenState characterState(int b, int e) {
            return lexical.characterState(b, e, true);
        }

        // ---- hash dispatch -----------------------------------------------

        private void hash() {
            if (pos + 1 >= len) {
                emit(pos, pos + 1, ClojureTokenRole.INVALID, ClojureTokenState.PROVISIONAL, '\0');
                ++pos;
                danglingPrefix(true);
                return;
            }
            char next = src.charAt(pos + 1);
            switch (next) {
                case '(':
                    prefix(ClojureTokenRole.ANONYMOUS_FUNCTION, 1);
                    return;
                case '{':
                    prefix(ClojureTokenRole.SET_LITERAL, 1);
                    return;
                case '"':
                    string(true);
                    return;
                case '_':
                    prefix(ClojureTokenRole.DISCARD, 2);
                    return;
                case '\'':
                    prefix(ClojureTokenRole.VAR_QUOTE, 2);
                    return;
                case '?':
                    readerConditional(pos + 2 < len && src.charAt(pos + 2) == '@');
                    return;
                case ':':
                    namespacedMap();
                    return;
                case '#':
                    symbolicNumeric();
                    return;
                case '!':
                    // `#!` is a line comment (a shebang): trivia, so
                    // pending prefixes keep waiting the way they do across `;`.
                    comment();
                    return;
                case '^':
                    // Legacy `#^` metadata: the same two-operand prefix as `^`.
                    prefix(ClojureTokenRole.METADATA, 2);
                    return;
                default:
                    tag();
            }
        }

        /**
         * {@code #?} / {@code #?@}. The JVM reader skips whitespace and
         * then requires {@code (}: a comment, discard or any other value
         * there is a bounded INVALID dispatch that terminates the waiting
         * chain, so the next value stays independent
         * ({@code #?#_(:clj x) y} leaves {@code y} alone). Whitespace
         * through end of input still awaits the list. A bare top-level
         * {@code #?@}, with no enclosing collection or prefix to splice
         * into, is INVALID but keeps its list.
         */
        private void readerConditional(boolean splice) {
            int start = pos;
            int width = splice ? 3 : 2;
            ClojureTokenRole role = splice
                    ? ClojureTokenRole.READER_CONDITION_SPLICE
                    : ClojureTokenRole.READER_CONDITION;
            int next = start + width;
            while (next < len && isWhitespace(src.charAt(next)))
                ++next;
            lookaheadEnd = Math.max(lookaheadEnd, next);
            if (next < len && src.charAt(next) != '(') {
                pos = start + width;
                emit(start, pos, role, ClojureTokenState.INVALID, '\0');
                danglingPrefix(false);
                return;
            }
            boolean topLevel = stack.size() == 1 && pending.isEmpty();
            prefix(role, width);
            if (splice && topLevel) {
                raw.get(raw.size() - 1).state = ClojureTokenState.INVALID;
                hasErrors = true;
            }
        }

        /**
         * {@code #:ns} / {@code #::alias}. The namespace must read as an
         * unqualified symbol ({@code #:a.b{}}); {@code #:foo/bar{}},
         * {@code #:1{}} or {@code #:nil{}} make the prefix INVALID, but it
         * still owns its map so nothing later is stolen. Aliases are kept
         * as written and never resolved. Like {@code #?}, the JVM reader
         * then skips whitespace only and requires {@code {}: a comment,
         * discard, metadata or any other value there ({@code #:a #_x {}})
         * is a bounded INVALID dispatch that terminates the waiting chain,
         * so the map after it stays independent.
         */
        private void namespacedMap() {
            int start = pos;
            pos += 2; // '#:'
            ClojureTokenRole role;
            ClojureTokenState state;
            if (pos < len && src.charAt(pos) == ':') {
                ++pos; // '#::'
                int aliasStart = pos;
                while (pos < len && !isTerminating(src.charAt(pos)))
                    ++pos;
                // `#::{...}` uses the current namespace; `#::alias{...}` names an alias.
                role = ClojureTokenRole.AUTO_NAMESPACED_MAP;
                state = pos == aliasStart || isValidMapNamespace(aliasStart, pos)
                        ? ClojureTokenState.COMPLETE
                        : ClojureTokenState.INVALID;
            }
            else {
                int nameStart = pos;
                while (pos < len && !isTerminating(src.charAt(pos)))
                    ++pos;
                if (pos == nameStart && pos < len) {
                    // `#:` with no namespace, stopped by a boundary: the
                    // namespace can never arrive. Bounded-invalid, and the
                    // waiting chain is terminated so the prefix cannot
                    // decorate (steal) a later form.
                    emit(start, pos, ClojureTokenRole.NAMESPACED_MAP,
                            ClojureTokenState.INVALID, '\0');
                    danglingPrefix(false);
                    return;
                }
                role = ClojureTokenRole.NAMESPACED_MAP;
                if (pos == nameStart)
                    state = ClojureTokenState.PROVISIONAL;
                else if (isValidMapNamespace(nameStart, pos))
                    state = ClojureTokenState.COMPLETE;
                else
                    state = ClojureTokenState.INVALID;
            }
            int next = pos;
            while (next < len && isWhitespace(src.charAt(next)))
                ++next;
            lookaheadEnd = Math.max(lookaheadEnd, next);
            if (next < len && src.charAt(next) != '{') {
                emit(start, pos, role, ClojureTokenState.INVALID, '\0');
                danglingPrefix(false);
                return;
            }
            emit(start, pos, role, state, '\0');
            pushPending(raw.size() - 1, role, false);
        }

        /** The reader reads the namespace as a form; only an unqualified symbol is accepted. */
        private boolean isValidMapNamespace(int b, int e) {
            return !isReaderMacroStart(src.charAt(b))
                    && classifySymbol(b, e) == ClojureTokenRole.SYMBOL;
        }

        /**
         * Characters that make the JVM reader read a macro form rather
         * than a symbol where a symbol is required (a tag or a
         * namespaced-map namespace).
         */
        private static boolean isReaderMacroStart(char c) {
            return c == '\'' || c == '`' || c == '~' || c == '@' || c == '^'
                    || c == '#' || c == ':';
        }

        private void symbolicNumeric() {
            int start = pos;
            pos += 2; // '##'
            while (pos < len && !isTerminating(src.charAt(pos)))
                ++pos;
            if (src.contentEquals(start, pos, "##Inf")
                    || src.contentEquals(start, pos, "##-Inf")
                    || src.contentEquals(start, pos, "##NaN")) {
                emit(start, pos, ClojureTokenRole.NUMBER, ClojureTokenState.COMPLETE, '\0');
                valueEmitted();
                return;
            }
            if (pos < len) {
                // Bounded invalid: the dispatch cannot become one of
                // the three. Terminate the waiting chain so an outer
                // discard cannot steal the next form — the bad token
                // is the chain's answer, and it is not a value.
                emit(start, pos, ClojureTokenRole.INVALID, ClojureTokenState.INVALID, '\0');
                danglingPrefix(false);
                hasErrors = true;
                return;
            }
            // End of input: only text that can still grow into one of
            // the three (`##I`, `##-In`, `##Na`) is provisional; text
            // that cannot (`##Foo`, `##-N`) is invalid even here, and
            // the chain it leaves behind is bounded, not waiting.
            if (isSymbolicNumericPrefix(src.text(start, pos))) {
                emit(start, pos, ClojureTokenRole.INVALID, ClojureTokenState.PROVISIONAL, '\0');
                danglingPrefix(true);
                return;
            }
            emit(start, pos, ClojureTokenRole.INVALID, ClojureTokenState.INVALID, '\0');
            danglingPrefix(false);
            hasErrors = true;
        }

        private static boolean isSymbolicNumericPrefix(String s) {
            return "##Inf".startsWith(s) || "##-Inf".startsWith(s)
                    || "##NaN".startsWith(s);
        }

        /**
         * A tagged literal. The JVM reader reads the tag as a form, so
         * whitespace and comments may separate it from the {@code #}
         * ({@code # x y} is {@code #x y}); the tag token then spans the
         * {@code #}, that trivia and the name. The tag must be a symbol:
         * {@code #-foo}, {@code #foo/bar} and {@code #a/1} are tags;
         * {@code #foo:}, {@code #1}, {@code #nil}, a closer or a remaining
         * dispatch character ({@code #=}, {@code #<}) are bounded INVALID
         * dispatches that terminate the waiting chain. A tag still
         * awaiting its name — {@code #} followed only by trivia, or
         * {@code #foo/} — is PROVISIONAL only at end of input.
         */
        private void tag() {
            int start = pos;
            int nameStart = skipTagTrivia(start + 1);
            lookaheadEnd = Math.max(lookaheadEnd, nameStart);
            if (nameStart == len) {
                // Only trivia through end of input: the name may still
                // arrive. The trivia stays its own tokens.
                pos = start + 1;
                emit(start, pos, ClojureTokenRole.INVALID, ClojureTokenState.PROVISIONAL, '\0');
                danglingPrefix(true);
                return;
            }
            int nameEnd = nameStart;
            while (nameEnd < len && !isTerminating(src.charAt(nameEnd)))
                ++nameEnd;
            lookaheadEnd = Math.max(lookaheadEnd, nameEnd);
            char first = src.charAt(nameStart);
            boolean symbolStart = nameEnd > nameStart && !isReaderMacroStart(first)
                    && first != '=' && first != '<';
            ClojureTokenRole role = symbolStart ? classifySymbol(nameStart, nameEnd) : ClojureTokenRole.INVALID;
            ClojureTokenState state;
            if (role == ClojureTokenRole.SYMBOL || role == ClojureTokenRole.QUALIFIED_SYMBOL)
                state = ClojureTokenState.COMPLETE;
            else if (symbolStart && nameEnd == len && role == ClojureTokenRole.INVALID
                    && !isDigitLed(nameStart, nameEnd) && awaitsName(nameStart, nameEnd, false))
                state = ClojureTokenState.PROVISIONAL;
            else {
                // A bad tag is the bounded answer to the dispatch. Only
                // an attached run joins the bad token; separating trivia
                // and whatever follows it (`#)`, `# 1`) read on their own.
                pos = nameStart == start + 1 ? nameEnd : start + 1;
                emit(start, pos, ClojureTokenRole.INVALID, ClojureTokenState.INVALID, '\0');
                danglingPrefix(false);
                return;
            }
            pos = nameEnd;
            emit(start, pos, ClojureTokenRole.TAG, state, '\0');
            pushPending(raw.size() - 1, ClojureTokenRole.TAG, false);
        }

        /** The first offset at or after {@code i} past whitespace, {@code ;} and {@code #!} comments. */
        private int skipTagTrivia(int i) {
            while (i < len) {
                char c = src.charAt(i);
                if (isWhitespace(c)) {
                    ++i;
                }
                else if (c == ';' || (c == '#' && i + 1 < len && src.charAt(i + 1) == '!')) {
                    while (i < len && src.charAt(i) != '\n' && src.charAt(i) != '\r')
                        ++i;
                }
                else {
                    break;
                }
            }
            return i;
        }

        // ---- prefixes -----------------------------------------------------

        /**
         * Push a prefix onto the pending chain. {@code discardIndex} is
         * the chain index of the innermost DISCARD at or outside this
         * entry, carried at push time: a DISCARD records its own index,
         * any other prefix inherits the previous entry's. That makes
         * {@link Pending#underDiscard()} O(1) and discard propagation
         * never rescans the token stream. The push itself is O(1): the
         * chain is a cons list, so no outer entries are copied.
         */
        private void pushPending(int tokenIndex, ClojureTokenRole role, boolean metadata) {
            boolean discard = role == ClojureTokenRole.DISCARD;
            int inherited = pending.isEmpty() ? -1 : pending.entry.discardIndex;
            pending = pending.push(new Pending(tokenIndex, role, metadata,
                    discard ? pending.size : inherited));
            ++operations;
        }

        private void prefix(ClojureTokenRole role, int width) {
            int start = pos;
            pos += width;
            emit(start, pos, role, ClojureTokenState.COMPLETE, '\0');
            pushPending(raw.size() - 1, role, role == ClojureTokenRole.METADATA);
        }

        /**
         * The pending chain never got (all of) its operand: mark each
         * prefix accordingly. A METADATA prefix records whatever
         * descriptor it managed to acquire and leaves the target
         * {@code -1}; the operand mirrors the target, so it stays
         * {@code NONE}. The chain is cleared here, so a later unrelated
         * form can never steal the prefix.
         *
         * <p>Both COMPLETE and already-PROVISIONAL prefixes convert to
         * the terminal state: a closer (or a failed dispatch) bounds
         * the prefix just as hard as it bounds a fresh one, and a
         * prefix left PROVISIONAL at a boundary would wrongly report
         * the whole input as still awaiting that prefix.
         *
         * @param atEndOfInput true when the input ran out: the prefixes
         *        are PROVISIONAL and the reader is still waiting for
         *        more input. false when a closer or a failed dispatch
         *        terminated the chain: the prefixes are INVALID — an
         *        error, but the input is complete, because the boundary
         *        already answered the prefix and nothing more can
         *        arrive to satisfy it.
         */
        private void danglingPrefix(boolean atEndOfInput) {
            ClojureTokenState terminal = atEndOfInput
                    ? ClojureTokenState.PROVISIONAL
                    : ClojureTokenState.INVALID;
            // Outermost first, so each prefix's operand can point at
            // the next inner prefix's span. The cons list is
            // innermost-first; collect and walk in reverse.
            int n = pending.size;
            Pending[] entries = new Pending[n];
            Chain c = pending;
            for (int i = 0; i < n; ++i, c = c.outer)
                entries[n - 1 - i] = c.entry;
            for (int i = 0; i < n; ++i) {
                Pending p = entries[i];
                RawToken t = raw.get(p.tokenIndex);
                ++operations;
                if (t.state == ClojureTokenState.COMPLETE || t.state == ClojureTokenState.PROVISIONAL)
                    t.state = terminal;
                if (p.metadata) {
                    if (p.descriptorStart >= 0) {
                        t.descriptorStart = p.descriptorStart;
                        t.descriptorEnd = p.descriptorEnd;
                    }
                }
                else if (i + 1 < n && entries[i + 1].role != ClojureTokenRole.DISCARD) {
                    // Chain each outer prefix's operand to the next
                    // inner prefix's span. A discard is never an
                    // operand, so a prefix outside one keeps NONE.
                    RawToken inner = raw.get(entries[i + 1].tokenIndex);
                    t.operandKind = ClojureToken.OperandKind.TOKEN;
                    t.operandStart = inner.start;
                    t.operandEnd = inner.end;
                }
            }
            pending = Chain.EMPTY;
            if (atEndOfInput)
                sawUnclosed = true;
        }

        // ---- forms ---------------------------------------------------------

        private void openForm(char c) {
            int start = pos;
            ++pos;
            int openIndex = emit(start, pos, ClojureTokenRole.OPEN, ClojureTokenState.COMPLETE, c);
            Pending inner = pending.isEmpty() ? null : pending.entry;
            Frame parent = stack.get(stack.size() - 1);
            // A form arriving while the innermost pending prefix is a
            // METADATA still without its descriptor is that descriptor:
            // the map in `^{:tag T} f`.
            boolean asDescriptor = inner != null && inner.awaitingDescriptor();
            // Discarded ownership comes from the chain or the enclosing
            // frame; it propagates at emit time, never by rescan.
            boolean discard = (inner != null && inner.underDiscard()) || parent.discarded;
            // `#{`, `#(` and `#?` (after whitespace only) push their
            // prefix right before the delimiter, so it is the head.
            ClojureTokenRole innerRole = inner == null ? null : inner.role;
            boolean set = innerRole == ClojureTokenRole.SET_LITERAL;
            boolean anon = innerRole == ClojureTokenRole.ANONYMOUS_FUNCTION;
            int conditional = innerRole == ClojureTokenRole.READER_CONDITION
                    || innerRole == ClojureTokenRole.READER_CONDITION_SPLICE
                    ? inner.tokenIndex : -1;
            if (anon && parent.insideAnonymousFunction) {
                // Nested `#()` is an error even inside discarded data:
                // the JVM reader still reads it under the outer literal.
                raw.get(inner.tokenIndex).state = ClojureTokenState.INVALID;
                hasErrors = true;
            }
            // A descriptor form is the metadata's own value: its span
            // starts at its own delimiter, not at the prefix chain
            // that consumes it. An ordinary form starts at its
            // outermost DECORATING prefix — the first entry of the
            // decorating run, which is not necessarily the first
            // pushed prefix (an outer awaiting-descriptor METADATA
            // consumes the construct and does not decorate it).
            int[] prefixIndices = decoratingPrefixes(pending);
            // A run that stopped at an awaiting METADATA makes this form,
            // with its decorating prefixes, that metadata's descriptor.
            boolean descriptorRole = decorationStoppedAtDescriptor || parent.descriptorRole;
            int formStart = prefixIndices.length > 0
                    ? raw.get(prefixIndices[0]).start
                    : start;
            Frame frame = new Frame(nextFormIndex++, parent.formIndex,
                    formStart, openIndex, c, pending, asDescriptor, discard,
                    descriptorRole, set, anon, prefixIndices, conditional,
                    parent.insideAnonymousFunction || anon);
            stack.add(frame);
            ++operations;
            if (asDescriptor) {
                // The awaiting METADATA (and everything outside it)
                // travels with the descriptor form until it closes, so
                // the construct's target still resolves against the
                // full chain — and a discard outside still owns it.
                // The cons list makes the checkout a field copy.
                inner.descriptorStart = start;
                // A list cannot be a metadata descriptor: the reader
                // accepts only Symbol, Keyword, String, Vector or Map.
                // The construct stays indexed and its target still
                // resolves; the error is on the `^` token.
                if (c == '(') {
                    raw.get(inner.tokenIndex).state = ClojureTokenState.INVALID;
                    hasErrors = true;
                }
            }
            // The form's interior parses with a fresh working chain.
            pending = Chain.EMPTY;
        }

        private void closeForm(char c) {
            int start = pos;
            ++pos;
            // A closer terminates any pending prefix chain: the prefix
            // never gets a value, and a later value must not steal it.
            if (!pending.isEmpty()) {
                danglingPrefix(false);
                hasErrors = true;
            }
            int closeIndex = emit(start, pos, ClojureTokenRole.CLOSE, ClojureTokenState.COMPLETE, c);
            Frame frame = stack.get(stack.size() - 1);
            if (frame.open == '\0') {
                // A closer with nothing open: stray. Index it, flag it, keep going.
                hasErrors = true;
                return;
            }
            boolean matches = closes(c, frame.open);
            ClojureFormState state = matches
                    ? ClojureFormState.COMPLETE
                    : ClojureFormState.ERROR;
            if (!matches)
                hasErrors = true;
            if (matches && frame.conditionalTokenIndex >= 0 && !frame.arityUnknown
                    && frame.valueCount % 2 == 1) {
                // Every branch is validated statically as a feature/form
                // pair, whatever the dialect. The JVM reader stops at the
                // first matching feature and never sees an odd tail after
                // it (`#?(:clj 1 x)`); an editor index judges all of them.
                raw.get(frame.conditionalTokenIndex).state = ClojureTokenState.INVALID;
                hasErrors = true;
            }
            stack.remove(stack.size() - 1);
            closed.add(new ClosedForm(frame, closeIndex, state));
            ++operations;
            Frame parent = stack.get(stack.size() - 1);
            parent.children.add(frame.formIndex);
            if (frame.asDescriptor) {
                // The form was a metadata descriptor: complete the
                // descriptor span and return the checked-out chain to
                // the working list so the construct's target resolves
                // against it. The form is not a value of the enclosing
                // form, so it never touches parity. Restoring a cons
                // chain is a field copy, not a re-push.
                frame.chainAtOpen.entry.descriptorEnd = raw.get(closeIndex).end;
                pending = frame.chainAtOpen;
                return;
            }
            // frame.chainAtOpen stays intact for freeze() to publish
            // as the form's prefix chain; the cascade walks it without
            // mutating it.
            pending = feedChain(frame.chainAtOpen, raw.get(frame.openTokenIndex).start,
                    raw.get(closeIndex).end, frame.openTokenIndex,
                    ClojureToken.OperandKind.FORM, formKind(frame), frame.discarded, true);
        }

        /** The reader-type of a closed form's value, from its delimiter. */
        private static ValueKind formKind(Frame frame) {
            switch (frame.open) {
                case '[':
                    return ValueKind.VECTOR;
                case '{':
                    return frame.setLiteral ? ValueKind.SET : ValueKind.MAP;
                default:
                    return ValueKind.LIST;
            }
        }

        /**
         * Resolve a prefix chain against a completed value, innermost
         * first, cascading outward: each resolved prefix plus its operand
         * becomes the value for the next outer prefix, so {@code #_'foo}
         * resolves the quote against {@code foo}, then the discard
         * against the quote-plus-value span. A DISCARD ends the cascade:
         * discarded data is not a value, so prefixes outside it keep
         * waiting ({@code '#_x y} quotes {@code y}). A METADATA prefix takes two
         * values — descriptor then target — and stays in the chain until
         * the target arrives. Discarded ownership propagates with the
         * value in O(1) per resolution; discarded data is never a motion
         * target, and a value directly under {@code #_} never counts
         * toward its enclosing form's parity.
         *
         * <p>The chain is an immutable cons list and this function is
         * pure over it: it never mutates or copies the chain, it only
         * returns the unresolved remainder. That is what keeps nested
         * metadata O(1) per construct — the outer chain a descriptor
         * form carried is the same nodes the cascade walks, shared by
         * every level, never re-pushed.
         *
         * <p>Role-specific operand validation happens here, where the
         * value's reader-type is known: a metadata descriptor must be
         * Symbol/Keyword/String/Vector/Map and its target must be
         * metadata-capable (IObj: a symbol or a collection literal).
         * A namespaced map's map and a reader conditional's list are
         * guaranteed at dispatch; branch values are checked as they land. A wrong-typed operand
         * marks the prefix INVALID — an error with the prefix's own
         * span located — but the construct stays indexed and the
         * cascade continues, so the bad operand never poisons later
         * forms.
         *
         * @param chain      the chain to resolve; the returned chain is
         *        what remains unresolved (a metadata awaiting its
         *        target stays at the head)
         * @param valueStart the value's own span start (for a form, its
         *        opening delimiter, not the form start that already
         *        includes the prefix chain)
         * @param valueEnd   one past the value's last code unit
         * @param valueIndex the value's leading token index
         * @param kind       TOKEN or FORM
         * @param valueKind  the value's reader-type, for operand validation
         * @param discarded  whether the value is already discarded data
         * @param firstValue true on the first cascade step; only that
         *        step decorates a token target, so prefix tokens never
         *        carry a chain
         * @return the unresolved remainder of the chain
         */
        private Chain feedChain(Chain chain, int valueStart, int valueEnd,
                int valueIndex, ClojureToken.OperandKind kind, ValueKind valueKind,
                boolean discarded, boolean firstValue) {
            // The token target being decorated, if any. Decoration is
            // published once, on the original value token, with the
            // full chain of prefixes that resolve against it — and it
            // stops at the first outer METADATA that consumes the
            // construct as its descriptor: that prefix and everything
            // outside it decorate the outer construct, not this
            // target. Publishing once on one token keeps the stored
            // prefix relationships linear: each prefix lands in exactly
            // one published list.
            final boolean decorating = firstValue && kind == ClojureToken.OperandKind.TOKEN;
            final int targetIndex = valueIndex;
            List<Integer> resolved = decorating ? new ArrayList<>() : null;
            // Whether the value is a `#?@` construct (metadata keeps it one).
            boolean spliced = false;
            while (!chain.isEmpty()) {
                Chain node = chain;
                Pending p = node.entry;
                chain = node.outer;
                ++operations;
                RawToken t = raw.get(p.tokenIndex);
                if (p.metadata && !p.hasDescriptor()) {
                    // The value is the metadata's own descriptor, not
                    // a decorated target: the prefix stays in the chain
                    // for its target and the descriptor never touches
                    // the enclosing form's parity.
                    p.descriptorStart = valueStart;
                    p.descriptorEnd = valueEnd;
                    if (!valueKind.validMetadataDescriptor()) {
                        // `^1 x`: the descriptor type is wrong. The
                        // `^` is INVALID with its descriptor span
                        // located; the construct keeps cascading so
                        // recovery continues.
                        t.state = ClojureTokenState.INVALID;
                        hasErrors = true;
                    }
                    if (p.underDiscard() || discarded) {
                        t.discarded = true;
                        ++operations;
                    }
                    // The metadata stays at the head of the chain it
                    // came from, awaiting its target; the outer chain
                    // rides along untouched. The target's decoration
                    // stops here: this prefix and everything outside it
                    // consume the construct, they do not decorate it.
                    if (decorating)
                        publishPrefixes(resolved, targetIndex);
                    return node;
                }
                boolean nowDiscarded = p.underDiscard() || discarded;
                if (p.metadata) {
                    // The value is the metadata target. The operand
                    // mirrors the target span so single-operand
                    // consumers see what is decorated.
                    t.descriptorStart = p.descriptorStart;
                    t.descriptorEnd = p.descriptorEnd;
                    t.targetStart = valueStart;
                    t.targetEnd = valueEnd;
                    if (!valueKind.metadataCapable()) {
                        // Metadata on a number/string/keyword/boolean/
                        // nil: bounded invalid. The `^` records the
                        // bad target's exact span and errors; the
                        // construct still cascades outward so an
                        // enclosing discard keeps ownership.
                        t.state = ClojureTokenState.INVALID;
                        hasErrors = true;
                    }
                }
                t.operandKind = kind;
                t.operandStart = valueStart;
                t.operandEnd = valueEnd;
                if (nowDiscarded && !t.discarded) {
                    t.discarded = true;
                    ++operations;
                }
                if (decorating)
                    resolved.add(p.tokenIndex);
                if (p.role == ClojureTokenRole.DISCARD) {
                    // `#_x` is not a value: it never satisfies a prefix
                    // outside it, and it never lands in the frame.
                    if (decorating)
                        publishPrefixes(resolved, targetIndex);
                    return chain;
                }
                // The resolved construct (this prefix plus its operand)
                // is the value for the next outer prefix.
                valueStart = t.start;
                valueIndex = p.tokenIndex;
                kind = ClojureToken.OperandKind.TOKEN;
                valueKind = constructKind(p.role, valueKind);
                if (!p.metadata)
                    spliced = p.role == ClojureTokenRole.READER_CONDITION_SPLICE;
                discarded = nowDiscarded;
            }
            if (decorating)
                publishPrefixes(resolved, targetIndex);
            // Chain exhausted: the value lands in the current frame. A
            // value directly under `#_` never gets here (the DISCARD
            // returned above), so `{:a 1 #_x :b 2}` is a valid four-entry
            // map; values inside a discarded form do land, because the
            // JVM reader still reads them: `#_{:a}` is an odd map.
            Frame top = stack.get(stack.size() - 1);
            if (top.open != '\0' && !top.arityUnknown) {
                if (spliced) {
                    top.arityUnknown = true;
                }
                else {
                    if (top.conditionalTokenIndex >= 0)
                        checkBranchValue(top, valueKind, valueIndex);
                    top.valueCount++;
                }
            }
            return Chain.EMPTY;
        }

        /**
         * A reader conditional's branches, checked statically as each
         * value lands: every feature must be a keyword ({@code #?(x 1)}),
         * and a {@code #?@} branch value must be a list or vector
         * ({@code #?@(:clj 1)}).
         */
        private void checkBranchValue(Frame conditional, ValueKind valueKind, int valueIndex) {
            RawToken t = raw.get(conditional.conditionalTokenIndex);
            boolean ok = conditional.valueCount % 2 == 0
                    ? valueKind.validFeature()
                    : t.role != ClojureTokenRole.READER_CONDITION_SPLICE || valueKind.spliceable();
            if (conditional.valueCount % 2 == 0 && valueKind == ValueKind.KEYWORD) {
                RawToken feature = raw.get(valueIndex);
                if (src.contentEquals(feature.start, feature.end, ":else")
                        || src.contentEquals(feature.start, feature.end, ":none"))
                    ok = false;
            }
            if (!ok) {
                t.state = ClojureTokenState.INVALID;
                hasErrors = true;
            }
        }

        /**
         * The reader-type of a resolved prefix construct. Metadata and
         * the delimiter-owning prefixes ({@code #{}, {@code #(},
         * {@code #:ns{}) keep their value's type, so {@code ^String {}}
         * and {@code #:a{:b 1}} are still maps; a reader conditional is
         * UNKNOWN; every other construct — quote, syntax-quote, unquote,
         * deref, var-quote, tag — reads as a list.
         */
        private static ValueKind constructKind(ClojureTokenRole role, ValueKind valueKind) {
            switch (role) {
                case METADATA:
                case SET_LITERAL:
                case ANONYMOUS_FUNCTION:
                case NAMESPACED_MAP:
                case AUTO_NAMESPACED_MAP:
                    return valueKind;
                case READER_CONDITION:
                case READER_CONDITION_SPLICE:
                    return ValueKind.UNKNOWN;
                default:
                    return ValueKind.LIST;
            }
        }

        /**
         * Publish the decorating prefix chain on a token target,
         * outermost first. {@code resolved} is innermost-first from
         * the cascade walk; fill backwards. O(chain length), once per
         * decorated token, and every prefix is published against
         * exactly one target — the total stored prefix relationships
         * across a source of N prefixes is O(N).
         */
        private void publishPrefixes(List<Integer> resolved, int targetTokenIndex) {
            RawToken target = raw.get(targetTokenIndex);
            if (!target.prefixes.isEmpty())
                return;
            int n = resolved.size();
            List<Integer> prefixes = new ArrayList<>(n);
            for (int i = n - 1; i >= 0; --i)
                prefixes.add(resolved.get(i));
            target.prefixes = prefixes;
        }

        /**
         * The chain entries that decorate a form opened under this
         * chain, outermost first: from the head (innermost) down to, but
         * not including, the first METADATA still awaiting its
         * descriptor, or through the first DISCARD. That awaiting
         * METADATA and everything outside it consume the construct as
         * the metadata's descriptor; prefixes outside a discard wait for
         * a later value. Neither decorates this form. Reports in
         * {@link #decorationStoppedAtDescriptor} whether the run ended at
         * such a METADATA. The walk covers only the decorating entries,
         * so nested metadata costs O(1) per construct when nothing
         * decorates.
         */
        private int[] decoratingPrefixes(Chain chain) {
            int n = 0;
            decorationStoppedAtDescriptor = false;
            for (Chain c = chain; !c.isEmpty(); c = c.outer) {
                if (c.entry.awaitingDescriptor()) {
                    decorationStoppedAtDescriptor = true;
                    break;
                }
                ++n;
                // Nothing outside a discard decorates its operand.
                if (c.entry.role == ClojureTokenRole.DISCARD)
                    break;
            }
            int[] out = new int[n];
            int i = n - 1;
            for (Chain c = chain; i >= 0; c = c.outer)
                out[i--] = c.entry.tokenIndex;
            return out;
        }

        /** A value token was emitted: feed it into the working chain. */
        private void valueEmitted() {
            valueEmitted(valueKindOf(raw.get(raw.size() - 1)));
        }

        private void valueEmitted(ValueKind valueKind) {
            int valueIndex = raw.size() - 1;
            RawToken value = raw.get(valueIndex);
            pending = feedChain(pending, value.start, value.end, valueIndex,
                    ClojureToken.OperandKind.TOKEN, valueKind, value.discarded, true);
        }

        /** The reader-type a completed token's role denotes. */
        private static ValueKind valueKindOf(RawToken t) {
            switch (t.role) {
                case SYMBOL:
                case QUALIFIED_SYMBOL:
                    return ValueKind.SYMBOL;
                case KEYWORD:
                    return ValueKind.KEYWORD;
                case STRING:
                    return ValueKind.STRING;
                case REGEX:
                    return ValueKind.REGEX;
                case CHARACTER:
                    return ValueKind.CHARACTER;
                case NUMBER:
                    return ValueKind.NUMBER;
                case BOOLEAN:
                    return ValueKind.BOOLEAN;
                case NIL:
                    return ValueKind.NIL;
                case ARG:
                    // `%`, `%1`, `%&` are symbols in the reader's eyes.
                    return ValueKind.SYMBOL;
                default:
                    return ValueKind.OTHER;
            }
        }

        // ---- end of input ---------------------------------------------------

        private void finish() {
            // Unclosed frames close as INCOMPLETE at the end of input,
            // innermost first. Like a closer, each one dangles its own
            // interior chain before the frame's chain resumes, so chains
            // from different frames are never joined and every frame
            // costs only its own entries.
            while (stack.size() > 1) {
                Frame frame = stack.remove(stack.size() - 1);
                closed.add(new ClosedForm(frame, -1, ClojureFormState.INCOMPLETE));
                Frame parent = stack.get(stack.size() - 1);
                parent.children.add(frame.formIndex);
                sawUnclosed = true;
                if (!pending.isEmpty())
                    danglingPrefix(true);
                if (frame.asDescriptor) {
                    // An unclosed metadata descriptor runs to the end of
                    // input; the metadata still awaits (and dangles for)
                    // its target in the enclosing interior.
                    frame.chainAtOpen.entry.descriptorEnd = len;
                    pending = frame.chainAtOpen;
                    continue;
                }
                pending = feedChain(frame.chainAtOpen,
                        raw.get(frame.openTokenIndex).start,
                        len, frame.openTokenIndex, ClojureToken.OperandKind.FORM,
                        formKind(frame), frame.discarded, true);
            }
            // A pending prefix chain with no operand: provisional.
            if (!pending.isEmpty()) {
                danglingPrefix(true);
            }
            // The synthetic root closes at the end of input.
            closed.add(new ClosedForm(stack.remove(stack.size() - 1), -1,
                    ClojureFormState.COMPLETE));
        }

        // ---- freeze ---------------------------------------------------------

        private ClojureIndex freeze() {
            // Detach reusable chunks so they do not retain an old whole-buffer string.
            ClojureSource snapshot = stopAfter == Integer.MAX_VALUE
                    ? src : new ClojureSource(src.text(0, pos), src.revision());
            List<ClojureToken> tokens = new ArrayList<>(raw.size());
            for (int i = 0; i < raw.size(); ++i) {
                RawToken r = raw.get(i);
                List<ClojureToken> prefixes = new ArrayList<>(r.prefixes.size());
                for (int idx : r.prefixes)
                    prefixes.add(tokens.get(idx));
                tokens.add(new ClojureToken(snapshot, i, r.start, r.end, r.role, r.state,
                        r.delim, prefixes, r.operandKind, r.operandStart, r.operandEnd,
                        r.descriptorStart, r.descriptorEnd, r.targetStart, r.targetEnd,
                        r.discarded));
            }
            // Raw form data in close order (children close before
            // their parent); the index builds every ClojureForm
            // wrapper from these so each form gets its final owning
            // index at construction.
            List<ClojureIndex.RawForm> rawForms = new ArrayList<>(closed.size());
            for (ClosedForm cf : closed) {
                Frame f = cf.frame;
                int end = cf.closeTokenIndex >= 0
                        ? raw.get(cf.closeTokenIndex).end
                        : pos;
                int[] childIndices = new int[f.children.size()];
                for (int i = 0; i < f.children.size(); ++i)
                    childIndices[i] = f.children.get(i);
                // Parity is a fact about a CLOSED map only: `{:a` at
                // end of input is INCOMPLETE, not malformed — the
                // next keystroke can supply the value and repair it.
                boolean oddMap = cf.closeTokenIndex >= 0
                        && f.open == '{' && !f.setLiteral && !f.arityUnknown
                        && f.valueCount % 2 == 1;
                if (oddMap)
                    hasErrors = true;
                rawForms.add(new ClojureIndex.RawForm(f.formIndex, f.parentIndex,
                        f.start, end, f.openTokenIndex, cf.closeTokenIndex,
                        childIndices, f.prefixIndices, cf.state, f.discarded,
                        f.descriptorRole, f.setLiteral, f.anonymousFunction, oddMap));
            }
            boolean inputComplete = !sawUnclosed && !hasProvisional(tokens);
            return new ClojureFlatIndex(snapshot, tokens, rawForms,
                    tokens.size(), pos, operations, inputComplete, hasErrors);
        }

        private boolean hasProvisional(List<ClojureToken> tokens) {
            for (ClojureToken t : tokens)
                if (t.isProvisional())
                    return true;
            return false;
        }

        private int emit(int start, int end, ClojureTokenRole role,
                ClojureTokenState state, char delim) {
            RawToken t = new RawToken();
            t.start = start;
            t.end = end;
            t.role = role;
            t.state = state;
            t.delim = delim;
            // Discarded ownership propagates forward at birth: a token
            // inside discarded data, or emitted while a discard is
            // still awaiting its operand, is discarded data. No region
            // is ever rescanned.
            t.discarded = stack.get(stack.size() - 1).discarded || discardPending();
            // Each code unit a token consumes is scanned work, so one
            // long token scales like many short ones.
            operations += 1 + (end - start);
            if (t.discarded)
                ++operations;
            raw.add(t);
            if (state == ClojureTokenState.INVALID)
                hasErrors = true;
            return raw.size() - 1;
        }

        /**
         * Whether the working chain contains a DISCARD: the innermost
         * entry's {@code discardIndex} is set by every discard pushed
         * outside it, so checking the head answers for the chain.
         */
        private boolean discardPending() {
            return !pending.isEmpty() && pending.entry.discardIndex >= 0;
        }
    }

    private static boolean closes(char closer, char opener) {
        return (closer == ')' && opener == '(')
                || (closer == ']' && opener == '[')
                || (closer == '}' && opener == '{');
    }
}
