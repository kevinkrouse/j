# Clojure mode: plan

The [Clojure guide](../doc/mode-clojure.html) covers commands and configuration.
`extensions/clojure/` owns the Clojure and EDN modes and its nREPL client.
Core owns shared editing and completion. Structural commands enforce their
own invariants independently of the typed pairs in [ELECTRIC-PAIRS.md](ELECTRIC-PAIRS.md).

## Phase progress

Before accepting a phase, run its acceptance checks and two independent
reviews. Fix P1/P2 findings and record any P3s that remain. Keep comments
that explain a constraint or decision the code does not show.

| Phase | Accepted scope |
|---|---|
| 0 | Shared electric pairs in core; see [ELECTRIC-PAIRS.md](ELECTRIC-PAIRS.md). |
| 1 | Separate Clojure and EDN modes, tolerant reader, formatting, indentation, tags and shared motion and deletion hooks. |
| 1p | Typed pairs for Clojure, EDN and live REPL code. Transcript and raw stdin remain plain input. |
| 2 | Reader-backed structural transformations in Clojure, EDN, Lisp, Scheme and live Clojure REPL code. |
| 3 | Project nREPL connections, protected interactive REPL input, source evaluation and session dialect verification. |
| 4a | Namespace readiness and initialization, ordered source submissions and setup cancellation. |
| 4b | Owned runtime launch and restart, reload and test runs with failure navigation. |
| 5a | Shared asynchronous completion and the initial Java provider. |
| 5b | Clojure completion, documentation previews, eldoc, definition links, macroexpansion and CIDER inspection. |
| 6 | Vim structural editing, Scheme indentation, quoted insert, inline evaluation results, comment folds and shadow-cljs evaluation. |

### Review record

The earlier slice-by-slice reviews are in `abcb575` (`Record the third
Phase 6 review`). Their acceptance checks covered reader recovery, incremental
formatting and indentation, core and ABCL isolation, protected REPL editing
and project ownership. Runtime checks used bare nREPL, CIDER and Babashka.
Editor drives exercised the commands and navigation. Phase 5a reviews fixed
Java completion snapshots across unterminated quotes and text revisions.

Phase 6 started with `509e067` (plan), `31cb3ee` (Vim and indentation),
results and folds) and `1ee9b45` (shadow-cljs). The first three reviews fixed
selection and token boundaries, Vim repeat and undo, literal-safe whitespace
cleanup, quoted insert and stale runtime results. Fix ranges: `5ccc144`
through `5ffa410`, `dd1c873` through `ae36aa7`, and `569dd72` through `638f650`.

The fourth independent review and its follow-up fixed:

- Lisp and Scheme wraps keep nested block comments intact. Scheme commands
  refuse a caret on `#;`, but a selection can wrap a whole discard with live
  forms. A Clojure wrap inside a metadata descriptor targets its value.
- Vim `ae` keeps a surviving line comment's newline, including after
  trailing spaces, and leaves a separator when deleting the comment would
  join atoms. Vim Alt-Q records the literal in a j macro. Both input handlers
  wait for a shifted printable key's typed event and cancel on action keys.
- Lisp whitespace cleanup uses reader delimiters and preserves quoted
  newlines. Java cleanup stops at the first Unicode escape. Scheme skips
  trivia between a reader prefix and its operand. Split-line Clojure comment
  heads refold. The gutter uses the published fold map.
- Queued CLJS evals and loads keep the selected build from invocation.
  Only the newest dispatched eval can publish inline. A dialect switch
  discards unread values, including values waiting in the console queue.
  Shadow-cljs reader and compiler errors report failure even after an earlier
  value or a synthetic `nil`. Worker exit clears the build and reports an
  error; a form that returns `:cljs/quit` leaves the build selected.

The follow-up run passed 72 core, 333 Clojure/EDN, 58 Scheme and one live
shadow-cljs test, with four mode-specific assumption skips and no failures.
After the rebase, the extension build, 88 focused core tests and the resize
smoke test passed; one core test skipped on a mode assumption.

j's Vim mappings differ from vim-sexp in a few places: comments are not
elements, `vie` on `^` takes metadata with its datum, repeated Visual `ae`
extends the selection, and `dif` on `()` or `dis` on `""` changes nothing.

### Keymap and completion contracts

The [Clojure guide](../doc/mode-clojure.html) lists the simple and Vim
bindings. A complete mode Vim binding wins over a global binding; an
incomplete one waits with the global binding as a fallback. `<localleader>`
uses `maplocalleader`. Visual commands receive the character under the caret
in `v` and complete lines in `V`; block selections are refused.
`endVisual` leaves Visual mode after the command.

Completion ranks exact, prefix, then ordered subsequence matches within the
typed qualifier. `str/jn` can offer `str/join`, and `str/` or `Integer/` can
list members before any member text is typed. Accepting a candidate keeps the
qualifier. Preview documentation follows the highlighted candidate and cancels
on a selection change or dismissal. Completion as you type debounces ordinary
symbol edits; Escape suppresses the dismissed prefix. Normal-mode motion,
transcript text, raw stdin, comments and strings do not trigger it.

## Design references

Emacs `clojure-mode` and CIDER separate editing from the runtime connection.
j follows that split and discovers available operations with `describe`.
It uses CIDER operations where available and bare nREPL for operations the
server already provides.

Conjure supplies the Vim evaluation bindings and project REPL workflow.
vim-sexp and Paredit supply structural command examples. j uses its own
tolerant source-span reader for those commands. Calva is the reference for
jack-in, rich-comment evaluation and inline results. Cursive is a reference
for namespace tracking.
The [Conjure nREPL module](https://github.com/Olical/conjure/blob/main/fnl/conjure/remote/nrepl.fnl)
is also the reference for separating protocol transport from language policy.

## Shared editor services

`LispMode` and the ABCL shell retain their Common Lisp behavior.
`ModeProvider` and `Extension` register Clojure separately. `bb extensions`
builds the extension, and `bb check-core` checks the package boundary.

Simple input and Vim insert mode share `EditCommands.insertNormalChar`.
Clojure supplies its reader-aware pairing policy at that boundary. Structural
edits use the reader independently of typed pairs, and REPL input uses a
prompt-free source view rather than matching the transcript.

`VirtualTextLayer` shows inline results; `Buffer.Follower` invalidates them
on edit, undo or reload. `Editor.registerViewWatcher` tracks view changes and
has a matching removal API. Runtime ownership stays with the extension, which
does not take ABCL's global `EditorHooks` slot.

## Extension layout

`extensions/clojure/src/org/armedbear/j/mode/clojure/` contains the reader,
modes, formatter, indentation, structural edits and tags.
`extensions/clojure/src/org/armedbear/j/extension/clojure/` contains the
nREPL transport, sessions, REPL buffers and source commands.

### Mode claims

Clojure claims `.clj`, `.cljs` and `.cljc` files, with `clj`, `cljs` and
and `cljc` mode aliases and `clojure`, `clj`, `cljs` and `cljc` fence names.
EDN is a separate mode for `.edn` and `edn` fences. Later registrations
win for both files and fences. Without the extension, the built-in Lisp
fence names still work.

Both modes extend `AbstractMode`. `ClojureReader` owns source spans,
prefixes and incomplete-input diagnostics. `ClojureForms` uses those
spans for motions and edits; `ClojureSyntaxIterator` provides line-local
lexical queries. Common Lisp's singleton walkers do not handle these modes.

## Phases

### Phase 5a: shared completion infrastructure — first

Build the language-independent part of Phase 5 before the Clojure mode.
The initial shared implementation and Java provider are now in place;
Clojure integration remains in Phase 5b.

The first usable provider is Java: keywords and identifiers from an immutable
snapshot of the current buffer, excluding comments and literals. Bind Java's
Ctrl-Space to the shared command and include real dispatcher acceptance tests.
Type-aware member completion, classpath indexing and import edits are later
work; this provider establishes the shared API/UI without a runtime server.

1. Bring forward Phase 1's monotonic buffer text revision (core change
   15), including edit, undo/redo and reload coverage. Completion requests
   need an immutable source snapshot and revision; restorable `modCount`
   cannot safely identify stale responses.
2. Add the async `Mode.getCompletions` contract, cancellation, immutable
   request/candidate types, and the shared `completeAtPoint` command.
   Modes without a provider return no candidates. Keep namespace,
   project, dialect and mapped REPL source capture in each provider;
   core must not depend on Clojure classes. Modes advertise their menu
   action with `supportsCompletions()` and may return null from
   `getCompletionRequest` to disable completion in a particular context.
3. Add the caret popup, opt-in text-entry key dispatch and synchronous
   prefix-edit retention described in Phase 5b. Preserve pending key
   sequences, paired pressed/typed-event consumption, ordinary bindings
   outside the popup, and existing popups' behavior.
4. Add `Editor.unregisterViewWatcher` and verify subscription cleanup.
   Use the existing buffer followers for edit invalidation.

**Acceptance.** A deterministic test mode with delayed completion stages
must exercise explicit command invocation, prefix refresh, cancellation,
stale-result rejection, accept/navigation/dismissal and lifecycle cleanup
through the real Dispatcher in simple and Vim insert modes. Verify that
the EDT remains responsive and acceptance is undoable. These tests require
neither a Clojure reader nor a running nREPL server. Clojure candidates,
namespace behavior and CODE/RAW_STDIN integration remain Phase 5b
acceptance cases, after Phase 3 supplies its input policy/source view.

Then deliver Phase 1, Phase 3 and Phase 4's namespace support before Phase
5b. Jack-in/reload/test commands can follow the first tooling slice;
Phase 5b must work against an explicitly connected existing runtime.
The complete completion/popup contract is retained in Phase 5b below.

### Phase 1: the mode — syntax and indentation

The mode with no runtime. A `.clj` file opens with correct colors,
comments, tags, indentation, and sexp motions. This is the scheme
extension's level, raised to Lisp's.

Phase 1 also delivers a separate EDN file mode in slice 5, after the shared
editing work. It uses the same reader infrastructure without code semantics
or a runtime connection.

**Highlighting.** `LispFormatter` is `final` and every internal is
private, so there is no extending it. The scheme extension is the
precedent: `SchemeFormatter` is a standalone 314-line state machine over
`Formatter`. `ClojureFormatter` is the same shape — its own char-state
machine sharing reader-token recognition with `ClojureReader`, its own
`parseBuffer` and complete carried reader context, and its own
`FormatTable("ClojureMode")`. The mode/formatter expose Clojure lexical
queries and the syntax-iterator adapter rather than relying on CL flag
interpretations. Implement the electric-pairs `LexicalContext` point and
bulk queries so delimiter-heavy lines do not require repeated prefix scans.
Keep Common Lisp's formatter internals (`condRE`, `doRE`, the CL definer
tables) local to that mode. Clojure supplies its own reader-backed lexer.

**Syntax iterator contract.** Core calls
`getSyntaxIterator(null).hideSyntacticWhitespace(line)` for bracket
matching/rainbow display and folding. Constructing the iterator with no
position must work. Its line overload scans raw buffer characters using
the entering lexical state encoded by `ClojureFormatter.parseBuffer` in
that line's flags, including multiline string/regex and escape context.
It masks comment, string/regex and character-literal contents while
preserving structural delimiters and offsets. It needs neither an editor
nor a buffer-level reader instance. Keep form-prefix/discard interpretation
in `ClojureReader`/`ClojureForms`; the iterator's lexical mask is not a
replacement for their complete-form semantics. The string overload starts
in neutral context. Position-based next/previous traversal can use the
same line mask; callers prepare dirty parse metadata before consuming it.
Pin null-position calls and continuation lines explicitly.

**Line flags are formatter-owned.** Core currently treats any raw
`line.flags() == STATE_DISABLED` (14) as opaque in `Mode`'s point/bulk
pairing queries. That is unsafe for another formatter's packed state.
Replace the global numeric test with a formatter-owned predicate such as
`Formatter.isPairingOpaqueLine(Line)`, default false; `CFormatter`
supplies its disabled-block rule.
Keep raw comment/string scanning available for C's existing syntax APIs.
Clojure defines its own flag encoding without borrowing C's meaning of
14. Test a non-C line with flags 14 that remains neutral, and a disabled
C line that still pairs as OPAQUE, through both query paths.

The token decisions where Clojure's reader differs from CL's:

- `:keyword` is a first-class literal, its own face (CL's `:kw` too, but
  Clojure leans on it far harder — map keys, keywords-as-functions).
- `true`/`false`/`nil` constant face; CL's `t`/`nil` differ.
- `#(...)`, `#'var`, `@deref`, `^metadata`, `#_"discarded"`, `#js`,
  regex literals `#"..."`, char literals `\a` `\newline`, `#uuid`,
  `#inst`.
- Reader conditionals `#?(...)` and `#?@(...)`; namespaced maps
  `#:ns{...}`, `#::{...}` and `#::alias{...}`; symbolic numeric values
  `##Inf`, `##-Inf`, `##NaN`.
- Anonymous-function arguments `%`, `%&` and numbered `%1` forms.
  Highlight reader tokens without imposing an arbitrary `%255` limit.
  Preserve conditional branches and namespace prefixes as source spans;
  reader acceptance preserves them without evaluation or mandatory alias
  resolution; the indentation environment resolves static aliases separately.
- Definer set. Two rules, as clojure-mode does, because the two uses
  want different breadth:
  - **Tagging/imenu** (the outline, `findTag`): inspect the complete
    head symbol from the reader and test whether its unqualified name
    starts with `def`. Preserve punctuation: `defn-` and `deftest-`
    must work, as must qualified and user-defined macros. Unwrap reader
    metadata such as `^:private`, `^Type` and `^{...}` around the name;
    `#{...}` is a set, not metadata. Accept either a symbol or a keyword
    as the name, since spec definitions use keywords. An alias such as
    `s` does not identify a library; do not hard-code `s/def` as always
    naming a keyword. Handle `defmethod` separately below.
  - **Font-lock** (the definition face on the name): a curated list —
    `def`, `defonce`, `defn`, `defn-`, `defmacro`, `definline`,
    `defmulti`, `defprotocol`, `definterface`,
    `defrecord`, `deftype`, `defstruct`, `deftest`, `deftest-`,
    `defproject`. Names defined with `def` and `defn` get the definition
    face; names following an unknown `deffoo` do not.
  - `defmethod` has the shape `(defmethod multifn dispatch-value ... )`:
    the second element references the multimethod, and the third is
    the dispatch value. Give the multimethod reference its ordinary
    function face, not the new-definition face. Create a method tag
    combining the multimethod name and source text of the dispatch
    value, pointing to the method form; distinct dispatch values must
    produce distinct outline entries without evaluating either form.
- Operator-position face: `isPositionFunctional` is private on the CL
  formatter, so the rule (a symbol in head position of a list is a call)
  is restated in `ClojureFormatter` — a few lines, not a shared helper.
- Rainbow delimiters: on by default for this mode
  (`setProperty(Property.RAINBOW_DELIMITERS, true)`); `()`, `[]`, `{}`
  all nest and depth matters more in Clojure than in CL.

**Indentation.** `ClojureIndentSpec` compiles cljfmt-compatible configuration
into immutable selectors and ordered rules. `ClojureIndentationModel` applies
those rules over the tolerant reader's forms; the editor does not invoke a
Clojure runtime or an external formatter. Columns are buffer columns after
tab expansion. This replaces the former semantic-kind table and custom schema.

| Rule | Behavior |
|---|---|
| `[:inner 0]` | following forms use opening parenthesis +2 |
| `[:inner depth]` | apply that body indentation inside a matching ancestor at the given depth |
| `[:inner depth argument]` | restrict the ancestor rule to its zero-based argument |
| `[:block n]` | use ordinary alignment for leading arguments; switch to body indentation only when the first body argument begins a line |
| `[:default]` | ordinary cljfmt argument alignment, overriding another rule for the same selector |
| multiple rules | try rules in the selector's declared order, then continue to other matching selectors |
| vectors, maps, sets and reader conditionals | collection alignment rather than function-head dispatch |

Defaults follow cljfmt's Clojure/Compojure rules and fuzzy `def`/`with-`
matching. The `def` regex excludes `default`, `deflate` and `defer` spellings.
For example, definitions use `[:inner 0]`, `do` uses `[:block 0]`, `let`
uses `[:block 1]`, and `letfn` combines `[:block 1]` with `[:inner 2 0]`.
Nested type/protocol bodies are expressed with ancestor rules, not a second
hard-coded lexical dispatcher. Rule matching is based on names and static
namespace facts, as in cljfmt; a local binding with the same spelling does not
suppress an unqualified rule.

Enter before a collection closer uses the enclosing form's continuation
indentation, not a blanket matching-opener column: `(defn f []|)` becomes
`(defn f []` followed by a line containing two spaces and `|)`, so typing
the body starts at its body column. A closing-only line immediately after
the opener's line uses that continuation rule. A dedicated closing-only
line with at least one intervening interior line aligns with its opener
instead. A blank or whitespace-only interior line counts as an interior
line: the indenter must not skip it when deciding whether the closer
directly follows the opener's line. An untouched expansion (`(`, an empty
interior line, `)`) therefore keeps its closer at the opener's column. This source-based rule applies to ordinary Tab and region
indentation as well as Enter, without recording how the lines were made.
Pin both shapes for lists/vectors/maps and nested forms, plus
`(foo bar` / blank line / `)` and an untouched expansion under Tab and
region reindent.
In 1p, default `ClojureMode.electricPairs.openLine` to false so Enter uses
ordinary split/indent instead of adding an extra interior line between
empty delimiters; it remains opt-in. The defn example always takes
ordinary Enter (its left character is `]`, not an opener), separately
from the true empty-pair case `(|)`.
When that opt-in is enabled, `(|)` expands to three lines: `(`, an
interior caret at its normal continuation column (+1 for an otherwise
empty call), and `)` at the opener's column.
Vectors and maps use an interior offset of one and an outer-aligned
closer; sets use the brace's column. Its dedicated closer follows the same
rule on later Tab/reindent, matching the electric-pairs
expansion contract. Both line targets come from ordinary
`getCorrectIndentation` after both splits, as the shared expansion already
does. No expansion-only override or persistent mode flag is needed; the
source-based rule keeps both interior and closer indentation consistent
when Tab or region indentation runs later.
Test nested/indented pairs, the setting off/on, caret placement and undo,
then Tab and region reindent both before and after adding an interior form.
Set literals use the brace's column, not the preceding `#`. Pin at least:

```clojure
(let [x 1
      y 2]
  (f x y))

(letfn [(f [x]
          (inc x))
        (g [x]
          (f x))]
  (g 1))

{:a 1
 :b [2
     3]}

(cond
  (ready?) :yes
  :else :no)

(when (pos? x)
  (f x))

(-> x
    f
    g)

(->> xs
     (map f)
     (filter p))

(doto object
  (start))

(try
  (work)
  (catch Exception e
    (recover e)))
```

The native evaluator preserves existing line boundaries and non-indenting
whitespace. This is an indentation contract, not support for every operation
of the cljfmt whole-file formatter. The examples above exercise common default
forms; block rules deliberately differ from the retired always-+4/+2 behavior.

Set `ClojureMode.indentSpec` to the path of a UTF-8 cljfmt EDN configuration:

```edn
{:extra-indents
 {my.app/with-transaction [[:block 1]]
  with-widget [[:inner 0]]
  pipeline [[:default]]
  local-functions [[:block 1] [:inner 2 0]]
  #re "^with-" [[:inner 0]]
  [my.app #re "^def"] [[:inner 0]]}}
```

`:extra-indents` merges with the defaults; `:indents` replaces them, including
the fuzzy defaults. Selectors may be unqualified or qualified symbols, `#re`
patterns matching the unqualified name, or `[namespace name]` vectors whose
parts are symbols or patterns. Compile patterns on configuration reload.
Entries with deeper `:inner` rules are tried first, followed by cljfmt's
selector specificity and textual-key ordering. Preserve each entry's rule order.
Identical regex text identifies one selector, so extra rules override default
patterns deterministically rather than inheriting upstream's identity-hash tie.

Honor cljfmt's `:legacy/merge-indents? true` conversion: merge `:indents` into
defaults as extra indents, rather than replacing defaults. This does not accept
the editor's retired `:version`/`:rules` schema.
Accept inert metadata, including legacy `^:replace`, without changing these
merge rules. Validate metadata descriptors, targets and contained data before
ignoring it; ordinary EDN decoding remains strict. Accept both `r` and `R`
radix spellings for integer rule arguments.

Derive namespace facts from `ns` without loading project code. Support the
file namespace, aliases and explicit refers; `:refer :all` supplies
no canonical names. Explicit `:alias-map` and `:refer-map` configure resolution
using cljfmt precedence. The mode's `:as-alias`, explicit macro refers and
reader-conditional facts extend cljfmt's namespace scan. Refresh prepared facts
when source or dialect changes. This is static formatting resolution, not
runtime Var or lexical-scope analysis.
Like cljfmt, source `:rename` clauses do not remap formatting rules; configure
the renamed source spelling directly, or use `:refer-map` and a corresponding
qualified rule. No original Var name is inferred.


Preserve comment-only lines by default. `:indent-line-comments? true` enables
indentation of `;;` comments, excluding `;;;` headings and single-`;` comments,
as in cljfmt. Multiline strings/regexes remain byte-preserved regardless.

Consume `:indentation?` and `:function-arguments-indentation` (`:community`,
`:cursive`, `:zprint`) as indentation options. Other cljfmt formatter and
file-selection keys do not trigger formatting operations here. File discovery,
legacy `.clj` configuration and arbitrary reader functions are not supported.
The configured path remains explicit; no filesystem access occurs in per-line
callbacks.

Reject the retired `:version`/`:rules` schema, malformed rules, invalid selectors,
unsupported tags and executable reader constructs with useful diagnostics,
retaining the last valid configuration. Allow only the `#re` data reader needed
for patterns. Bound hostile nesting and prefix chains before EDN collection-key
hashing. Load once on mode setup or explicit preference reload; publish one
immutable configuration per successful reload.

**Reader lifetime and indentation cost.** Keep a per-buffer form index
keyed by text version, with line-relative token anchors and lexical/form
checkpoints. Share it between indentation, tagging and structural
queries. Start an invalidated read at the nearest preceding valid
checkpoint and stop at convergence; a full initial parse is allowed,
but never restart at buffer beginning for every target line.

The version must be a new core monotonic text revision, not `modCount`:
undo restores that save/dirty-state counter, so distinct texts can share
it. Increment the revision under the write lock on every committed text
mutation, including undo/redo, reload and bulk replacement, and never
restore/reset it from undo records or saves. Audit actual mutation paths,
not just `incrementModCount`; changing dirty bookkeeping alone must not
stand in for an edit notification. Capture text and revision under the
same lock. Use this revision for indexes, REPL source views, completion
and result invalidation; retain `modCount` for its existing purpose.
Test edit A, undo, different edit B with the same `modCount`: A's late
index/completion must be rejected. Include reload and replacement paths.

The cache is owned by that buffer's formatter/provider, never by the
singleton mode or a global map retaining buffers. Published indexes are
immutable snapshots carrying buffer identity, text revision and formatter
generation. Capture source under the buffer read lock; background taggers
parse that snapshot and publish/use results only if revision/generation
still match. Never mutate a published tree, upgrade a read lock to a
write lock, or read live line text from a background snapshot traversal.
Use snapshot-owned offsets/line IDs rather than retaining a mutable
chain of live `Line` objects in shared worker results.

The indentation scope owns a private layout view under the existing
write lock; its managed whitespace updates are not visible as mutations
of the background tagger's snapshot. Mode change, reload and buffer
disposal cancel work and clear cached state. Add a default-no-op formatter
disposal hook and centralize **every** formatter replacement through an
owning installation method, including `setFormatter`, initialization,
file opening, reload and assignments that do not change the mode. An
identity-preserving installation does nothing; replacing a formatter
advances its generation and disposes the previous instance exactly once.
Buffer disposal releases the installed instance. Close listeners, cancel
work and release snapshots there; stale workers cannot republish into a
replacement even when the text/mode did not change. Temporary tagging buffers
use a one-shot index released in `finally`, without registration in a
global live-buffer registry. Test concurrent tagging/indentation, stale
publication rejection, every replacement path and closed/temporary buffer
cleanup, including opening a file that creates two formatters in sequence.

**Embedded formatters.** A `ClojureFormatter` constructor and line
formatting/query calls must not eagerly build a whole-buffer index or
register listeners. Create that cache lazily only for an installed primary
Clojure or EDN source formatter, with explicit ownership checks. Markdown
creates fence formatters on its own buffer: those instances use line-local lexical
state only, never parse surrounding prose or subscribe to the host buffer.
Temporary taggers use the one-shot path above; the REPL uses its separate
editable-input source view, not a file index over the transcript. Formatter
owners such as Markdown forward disposal to cached embedded instances,
including cache eviction/replacement. Test fence rendering and owner
replacement/disposal with zero whole-buffer indexes/listeners.

Core's region-indent loop mutates each line; the new text revision must
advance for those edits too, so a revision cache alone is insufficient.
Add a scoped indentation-preparation hook around the existing line/region commands,
such as `Mode.prepareIndentation(Buffer)`, defaulting to a no-op
`AutoCloseable` scope. Clojure prepares one form model for the operation and
updates line indentation/column anchors as leading whitespace changes;
it does not reparse the whole file for each line. Preserve indentation
inside multiline literals and abort/invalidate if a non-indentation edit
occurs. Close the preparation scope in `finally` and invalidate the
normal cache once afterward. Use token-visit counts on a 5,000-line
region to guard one initial traversal plus changed-line work, including
the case where every line's indentation changes. Test edits, undo and
reload invalidate the appropriate reader state.

**Tags.** `ClojureTagger` applies the reader-token rule above to top-level
forms for `findTag`/`listTags` and the outline. `ns` forms get a tag so
jumps to a namespace's file work locally; Phase 5b adds runtime resolution.
Test `defn-`, metadata-wrapped names, keyword names and two methods of
one multimethod with different dispatch values.

Project tag records are constructed by their owning mode. Clojure keeps the
whole source name instead of Java class/member splitting, and encodes field
controls/backslashes without adding physical records. Native and stored labels
share the escaped presentation; lookup retains the raw symbol. Match exact
dispatch labels before falling back to the multifn lookup name. Resolve stored
methods by that full label so identical first header lines do not select the
wrong implementation. Capture immutable source, then publish live destinations
only while buffer identity, text revision and formatter ownership still match.
Reload advances the revision and clears cached source under its write lock,
before parser or follower callbacks can observe the replacement.


Examples of library forms covered by the broad rule are below. Use
qualified names in this table; aliases such as `s` are chosen by the
source file and may refer to different libraries. This is not an extra
font-lock list or a promise to implement each library's semantics.

| Form | Library | Notes |
|---|---|---|
| `clojure.spec.alpha/def` | clojure.spec | spec name may be a namespaced keyword |
| `schema.core/defn`, `schema.core/defschema` | Plumatic Schema | function/schema definitions with symbol names |
| `mount.core/defstate` | mount | lifecycle-managed state with a symbol name |

Non-`def` forms such as `reify`, `extend-type` and `extend-protocol`
need separate tagging rules if added later; they are not new top-level
var definitions merely because they contain methods.

**Pairing uses reader context.** Character literals, including a lone
backslash awaiting its character, yield OPAQUE at the literal's interior
in both lexical queries. Thus the delimiter character in `\(` or `\)`
never counts as structural code in the balance scan. Once a complete
character token has been consumed, the following boundary is neutral.
In the mode's existing `electricOverride`, recognize a typed character
that completes a literal and insert it through the literal path before
generic closer type-over can run. Typing `\(` inserts exactly those two
characters; typing a literal closer before the same existing closer
must insert it rather than move the caret over it. Preserve the usual
undo and live/replay contract.

Keep `?`, `:`, etc. in symbol/keyword identifier rules. Add an
opener-left-boundary hook to the core pairing decision,
`Mode.canPairAfter(Buffer, Position, char)`, whose default keeps core's
guard against pairing a quote after a word or another quote (prose:
`don't`, `5"`). Clojure, EDN and the REPL override it to always allow:
an opener or quote after a symbol, number, string or reader prefix starts
a new form, so `ready?(`, `#"`, `#?(` and `#inst"` all pair. This matches
smartparens, electric-pair-mode and Cursive; paredit also pairs there,
adding a space after a symbol. Literal quote/backslash and comment
contexts still take precedence, and all other right-boundary, balance,
suppression and settings checks still apply. Typed-pair integration
requires the core hook, while reader/motion work remains independently
buildable.

An empty structural pair must also have a real opening delimiter:
NEUTRAL at the caret alone is insufficient. For Backspace delete-both
and Enter expansion, verify that the adjacent opener is a delimiter
token, not the character of `\(`, `\[` or `\{`. For example, after the
character token in `(str \(|)`, Enter performs an ordinary split, and
normal Backspace removes the entire completed `\(` character token in
one undo step, retaining the outer closer as a delimiter. Delete at the
token's start follows the same atomic-token policy. Put the core deletion
coordinator and this token-only policy in Phase 1, independently of the
pair table, so both 1p and Phase 2 use it without depending on each other.
Removing only `(` would leave `\)` and swallow
the enclosing closer, so that is not the normal behavior in either phase.
Decide character-token deletion by its **result**, not by blanket
atomicity. When Backspace or Delete targets a character of a character
token, complete or provisional, remove the whole token if the deletion
would otherwise remove its backslash, or leave the backslash directly
before a character that was not part of the token. Those are the two
results that turn a delimiter character into code or let a backslash
consume the next closer. Otherwise remove one character. So the caret
after `\(` in `(str \(|)` or between `\` and `(` in `(str \|()` removes
the whole `\(` in one undo step and keeps the outer closer; `\newlinr`
plus Backspace removes only the `r`; `\u00e` loses only the `e`; `\sp`
becomes `\s`; and `\a` plus Backspace removes the whole token, since a
bare `\` would remain before the next character. This applies to named,
Unicode and octal literals alike.
A standalone incomplete backslash can itself be deleted. In Phase 1,
recognize provisional/invalid character tokens through their lexical
boundary even before they denote a valid character: `\ne`, `\u00e` and
every prefix of a named/Unicode/octal literal remain editable under the
same rule; no Phase 2 force command is required.
Do not extend a token's span through following whitespace or an unrelated
delimiter. Diagnose invalid values separately from locating their spans.

**Selections.** A Backspace/Delete selection deletion whose endpoint falls
strictly inside a character token, complete or provisional, extends that
endpoint to the token boundary. Selecting only the `\` of `(str \()` and
pressing Backspace deletes the whole `\(`, never exposing `(` as code.
Apply this in Phase 1's deletion coordinator regardless of pairing and
strictness; Phase 2's strict validation receives the extended range.
Pin every typing prefix and both directions at every token offset,
including the adjacent enclosing delimiter, partial-token selections in
both directions, undo and replay.
Expose a mode predicate for delimiter role to the core pair decisions,
defaulting to current behavior, and use it for both Backspace and Enter.
Check quote pairs and longer reader delimiters against the same token
roles, rather than widening the caret's lexical context beyond the
completed character literal.

Quote selection wrapping needs an additional supported call site:
`electricOverride` currently excludes selections. In the existing WRAP
branch, consult an optional mode wrapping policy after normalized pair
resolution. In neutral code, Clojure's double-quote wrapper uses the same
string encoder as `wrapQuotes`, including escaping quotes/backslashes. Put
that source-text encoder in the Phase 1 reader utility layer, not Phase 2.
Use one context-aware wrapping policy for typed delimiters and Phase 2's
explicit wrap commands. In neutral code, require complete reader-form
boundaries, balanced selected forms and an edit valid in the surrounding
form. For example, selecting only `(foo` must be refused with no edit: quoting it
would strand its closer outside the new string. Verify the candidate
against the affected parent, including map parity and reader operands;
do not require unrelated pre-existing errors elsewhere to be repaired.
Other delimiters use generic construction only after this validation.
Inside a single comment body, allow literal text wrapping without treating
the text as reader forms, provided the edit neither crosses the comment
marker nor changes its lexical extent. Inside a single string/docstring,
permit selections at complete escape boundaries: bracket wrappers are
literal content, and quote wrappers insert escaped quote characters
around the selected source, preserving its existing escapes. Do not
encode that already-escaped content again. Reject mixed-context selections,
partial escapes and edits that terminate the enclosing string/comment.
Validate the candidate in its enclosing lexical context. These text
contexts do not acquire the code-form balance requirement. This policy
and its encoder/validation helpers belong to Phase 1; 1p and Phase 2
consume them without depending on each other.
Preserve selection direction, caret placement and single-step undo.
Do not change selection replacement for
ordinary characters or recursively re-enter typed insertion.

**Keymap.** Bind the familiar sexp key combinations to the shared,
unprefixed editing commands below. They dispatch to Clojure's backend
in a Clojure buffer. Do not inherit CL eval/compile or Hyperspec
bindings. `newlineAndIndent` works through `canIndent`. In Phase 1,
explicitly override `getPairs()` to return the empty string; the inherited
default would otherwise activate generic pairing. Enable `()`, `[]`,
`{}` and `""` only in 1p, with the prefix, delimiter-role and selection-wrap
policies installed and Phase 1's token-safe literal deletion already present.
Phase 1 otherwise uses ordinary editing and promises no automatic pairing.

**Shared command names and mode dispatch.** Editing operations that
apply across Lisp, Scheme and Clojure use unprefixed names:
`forwardSexp`, `backwardSexp`, `markSexp`, `downList`, `backwardUpList`,
and the Phase 2 structural commands. Register each shared name once in
core's `CommandTable`, pointing to a generic dispatcher such as
`SexpCommands`. The dispatcher asks the active mode for its
`StructuralEditing` capability (a new `Mode.getStructuralEditing`
hook, defaulting to no supported operations). Each operation has an
explicit support check; unsupported commands report that fact and leave
the buffer unchanged. Never fall back to the Common Lisp singleton.

Move the existing Common Lisp command bodies behind its mode capability,
preserving current behavior. `ClojureForms` supplies the Clojure backend;
language algorithms remain in their owning mode/extension. Preserve the
public static `LispMode.forwardSexp()` / `backwardSexp()` signatures used
by ABCL's `LispAPI.java`, delegating them to the same active-mode
dispatcher as the key bindings. Keep the CL backend implementation
separate from those wrappers to prevent recursion; audit the remaining
static motion entry points similarly. Test the Lisp API calls as well
as key bindings, and build/test the ABCL extension after the migration.
ABCL's `j:backward-up-list` takes a mark and calls
`LispMode.findContainingSexp` directly. Add a position-based containing-form
query to the capability, resolve the mark's owning buffer/mode rather than
the active editor, and route that primitive through it. Preserve its
mark-mutating return contract and test marks in inactive Clojure/Scheme
buffers; an active-editor wrapper would still be wrong here.

**Scheme source spans.** `SchemeTokenScanner` supplies typed spans for
lists, vectors, strings, character literals, reader prefixes and comments.
Its form grouper tracks prefix operands and consumes `#;` datum comments.
The formatter and scanner share recognition helpers for string escapes,
characters and block comments; the lexical-context cursor returns contexts,
not tokens. `SchemeFormatter` carries nested comment depth across lines.
Test that highlighting, pairing, matching and motions agree on nested comments,
including ones that span lines. A discarded datum remains an indexed source span but
does not become an ordinary form/motion target. Test nested/prefixed and
multiline discarded data, escaped character markers and incomplete
operands. Keep datum consumption in the form layer rather than duplicating
it as a second ad hoc lexer. It is source traversal, not an evaluator. Diagnose incomplete
or unsupported reader forms without moving through them as if valid.
Expose forward/backward/mark/down/up operations only as implemented.
Exercise actual caret/selection changes on nontrivial Scheme fixtures;
an interface/no-op test is insufficient. Further Scheme structural edits
are separate work. Shared dispatch requires neither a universal reader
nor capability claims for operations a mode has not implemented.

The extension registers only Clojure-specific names such as `cljConnect`
and `cljEvalDefn`; it must not globally re-register a shared editing name.
Core registers shared REPL commands such as `replEnter` and dispatches to
the active interpreter buffer. Core deliberately changes existing command-table
entries to the dispatcher, rather than an extension overriding them at
load time. Test the same shared command in Lisp, Scheme and Clojure,
with the extension absent/present and in both extension load orders.
Core commands continue to use the active mode's implementation.

**EDN mode — Phase 1, slice 5 (accepted).** Implement `EdnMode` as a separate
`AbstractMode` adapter in this extension. Reuse the tolerant incremental
reader/index, lexical scanning, syntax iteration and shared motion/editing
helpers with a mode-owned data policy; do not fork the parser or inherit
Clojure's code commands. The strict `Edn` decoder remains for schemas and
explicit data decoding, not live parsing of an incompletely typed file.

Treat every collection, including lists and tagged payloads, as data. Reuse
the existing data-collection indentation and multiline-literal preservation
rules for line/region indentation, Enter and paste. Symbols such as `when`,
`defn` and `with-open` are ordinary data: no operator/definition faces,
function or binding profiles, macro-body heuristics, namespace inference,
definition tags or `ClojureMode.indentSpec` rules. Ordinary text editing,
search and word expansion remain available.

Preserve tagged values, including unknown tags, as source without invoking
reader functions, loading project readers or evaluating payloads. Tolerate
incomplete and malformed input without throwing or switching to code rules;
this slice does not add strict whole-file EDN validation.

EDN files require neither Clojure runtime libraries nor nREPL. Do not
advertise code completion or route EDN buffers to source evaluation.
Source-analysis/evaluation commands must reject EDN input even when invoked
directly. Project discovery from `deps.edn`, `bb.edn` or `shadow-cljs.edn`
and explicit project connection/REPL commands remain available: those files
are project markers, not executable source buffers.

Use the existing revision/generation and formatter-ownership guards.
Switching between Clojure and EDN must discard code/data layout policy and
tags belonging to the previous mode. EDN fences follow the same line-local
embedded-formatter contract, never indexing the surrounding Markdown.
Keep EDN's pair table empty in Phase 1; typed pairs require their own
integrated safety acceptance, as in Phase 1p.

**EDN acceptance (slice 5).**

1. Open `deps.edn`, `bb.edn`, `shadow-cljs.edn` and an ordinary `.edn` file
   as EDN. Verify mode-name and fence lookup separately, with the extension
   present/absent; preserve Clojure and built-in mode/fence routing.
2. Add EDN goldens for scalar values, qualified symbols/keywords, nested
   lists/vectors/maps/sets, commas/comments/discards, escaped characters,
   multiline strings and known/unknown tagged values. Include incomplete
   input and delimiters inside literals; reader functions never run.
3. Exercise data-only indentation through the real line/region/Enter/paste
   paths, including code-looking lists and tagged payloads. Clojure macro
   preferences must not alter EDN layout; multiline literal bytes stay intact.
4. Exercise shared motions, selection and token-safe deletion on nested EDN
   data and character literals, including incomplete input and undo. Do not
   claim structural operations before the shared slice implements them.
5. Cover incremental edits, undo/reload, Clojure-to-EDN-to-Clojure switches,
   stale publication rejection and primary/embedded formatter disposal.
   Guard a 5,000-line region where every data line changes: one prepared
   layout plus changed-line work, not a full parse per line.
6. Prove no definition tags, code-semantic faces, namespace inference, code
   completion or source-evaluation path leaks into EDN. Opening/editing EDN
   must not initialize a runtime or load custom data readers.
7. Smoke the actual editor: open an EDN project file, confirm mode and
   highlighting, indent data, insert a newline and undo; render an `edn`
   Markdown fence without allocating a whole-buffer reader index.

**Tests.** Golden formatter tests for `.clj`/`.cljs`/`.cljc` samples
covering every token class above; indent tests per table row, including
nested cases (`let` inside `defn` inside `(comment ...)`) and the
preference-loaded custom macro. Test whole-form forward/backward and
containing-form queries over vectors/maps/sets, commas and reader
prefixes, including an incomplete vector that must not be sent to a
REPL. Pin identifier extraction independently of delimiter recognition.
Call `getSyntaxIterator(null)` on ordinary and multiline string/regex
continuation lines through bracket matching and repaint paths. Test
explicit fence-name precedence and the extension-absent Lisp fallback.
Extend `build.clj`'s isolation package list with `mode/clojure` and
`extension/clojure` in both slash and dotted forms, and add negative
fixtures for bytecode references and reflective class-name strings.
Reader fixtures must include bare `%`/`%&`, both conditional forms,
explicit and auto-resolved namespaced maps, and all three symbolic
numeric values, with incomplete variants and delimiters in strings.
Phase 1 pins the empty pair table, reader token/role queries, encoder and
atomic complete/provisional character-token Backspace/Delete through the
shared coordinator, including every prefix of `\newline` and `\u00e9`.
Exercise Scheme motions and ABCL Lisp API wrappers. In 1p,
test literal delimiter insertion/type-over, ignored character literals
in balance scans, reader-prefix pairing and ordinary word inhibition.
Include atomic character-literal Backspace/Delete, Enter, typed quote
wrapping of complete selections, refusal of partial/unbalanced selections,
and both selection directions, with live/replay parity and one undo.
Pin the chosen newline style and `openLine` opt-in separately. Confirm
Phase 1's tests pass without 1p hooks; 1p enables the pair table only when
all of its integrated tests pass. No observable intermediate revision
may enable the table before installing those policies.
Include every new method/conditional indentation fixture and invalid
indent-spec schemas, precedence and reload behavior. Instrument region
indentation through the real core loop, not only isolated reader calls.
Use controlled concurrent tagger/indent tasks to reject stale publication;
verify disposal clears owned index/task references and one-shot tagging
does not leave a cache registered. Do not rely solely on nondeterministic
GC timing to demonstrate cleanup.
Include the undo/edit revision collision, unchanged-mode formatter
replacement and embedded fence lifecycle tests specified above. In 1p
and Phase 2, test both typed and explicit wrapping of arbitrary comment
text and docstring content, existing escapes, invalid mixed selections
and balanced source selections; partial `(foo` is refused by both paths.

### Phase 2: structural editing

j's Vim `(` and `)` are overridden to be sexp motions similar to `vim-sexp`.
`%` and bracket text objects remain distinct from
Phase 1's shared Clojure-aware sexp commands through `ClojureForms`.
What Clojure users expect on top, from paredit/Cursive/vim-sexp:

- `slurpForward` / `slurpBackward` — pull the next/previous form into the
  current list.
- `barfForward` / `barfBackward` — push the last/first form out.
- `raiseSexp` — replace the containing form with the current one.
- `spliceSexp` — remove the enclosing collection's delimiters, retaining
  its contents if that is valid in the parent.
- `spliceKillingForward` / `spliceKillingBackward` — splice while
  deleting following/preceding complete forms on the chosen side of
  the caret. Require a form boundary; do not cut through a token.
- `splitSexp` — split a collection or string at an eligible boundary.
- `joinSexp` — merge adjacent compatible collections, strings or atoms
  across the caret. Reject mismatched kinds and intervening comments;
  this is a structural edit, not an invocation of undo.
- `wrapParens` / `wrapBrackets` / `wrapBraces` / `wrapQuotes` — wrap
  the current form or selection, keeping balance.
- `structuralBackspace` / `structuralDelete` — use the incremental
  delimiter/token-safe deletion policy below, including incomplete input.

These commands use the Phase 1 shared dispatcher and per-operation
capability checks. Clojure, EDN and live Clojure REPL code use the Clojure
reader. Lisp and Scheme expose the same operations against their own datum
boundaries, including Vim form motions and strict deletion in file buffers.
Delimiter-specific commands are available only where the delimiters are
part of the reader syntax. Registrations live in core; each editing backend
owns validation and single-step undo. See the
[Structural Editing guide](../doc/structural-editing.html) for worked examples.

`wrapQuotes` encodes the original source text as a Clojure string literal,
escaping embedded quotes and backslashes while preserving physical
newlines and tabs. Clojure string literals may span lines; do not turn a
multiline selection into one line of escape sequences. Surround the
encoded source with quotes; reading the resulting literal must recover
the original selected text. The Clojure typed-quote selection policy uses
this same encoder for neutral code. Both explicit and typed wrapping use
Phase 1's context-aware selection/candidate validator: neutral endpoints
alone do not prove a valid edit, so a partial `(foo` selection is refused.
Complete string forms inside that selection are allowed, including
`(println "hi")`.
For a selection within one string/docstring, insert escaped surrounding
quotes while keeping selected source escapes intact; within one comment
body, wrap literal text. Reject mixed contexts and partial escapes with
a useful status and no edit. A complete string form selected from neutral
code is valid input and is encoded as source text, not decoded first.

**One path for structural deletion.** Core Backspace/Delete commands and
their named structural counterparts share the active-mode backend.
Consult the mode's structural-deletion capability from the core editing
entry point after read-only/input-range/virtual-caret guards, before
performing selection deletion or generic pair deletion. Supply the selected
range to strict validation rather than deleting it before the policy runs.
Direct commands use that same coordinator, not recursive
key dispatch. Land that coordinator in Phase 1 for token-safe character-literal
deletion; Phase 2 adds strict structural validation through it. Default
modes retain ordinary deletion. This ensures live
keys, Vim insert replay (which calls `EditCommands.backspace` directly)
and macros see the same policy; a mode key binding alone is insufficient.
Resolve safe whole-token/empty-form deletion **before** strict single-
delimiter refusal, but decide every delimiter role from the text **before
the deletion**, scoped to the enclosing top-level form, never from a
caret-local match. Find that form through the reader index's top-level
recovery boundaries: a top-level opener at column zero, or the end of
the previous complete top-level form, up to the next such boundary. If
the reader cannot isolate the form, treat it as unbalanced.

- **Balanced enclosing form.** Protect a delimiter whose partner lies in
  the same nonempty form. Backspace or Delete between the delimiters of
  an empty collection removes that empty form in one undo step. An empty
  string, and an owned set/reader prefix, go with it, so a prefix is
  never stranded. This holds whether the delimiters were typed or pasted,
  and with the pair table absent, off or on.
- **Unbalanced enclosing form** (input in progress, a stray paste, an
  existing error). Delete exactly the targeted delimiter as one character,
  and never apply empty-form unit deletion: reader matching there can pair
  the user's new opener with an enclosing closer. Typing `(` in
  `(defn f [x] |)` gives `(defn f [x] (|)`, which is unbalanced, so
  Backspace removes only the new `(` and keeps defn's closer. Typing `(`
  in `(defn f [x] |(g x))` likewise deletes only the new `(`. The
  coordinator performs this single-character deletion itself, so generic
  `DELETE_BOTH` never sees the false pair.
- **The just-typed delimiter.** A delimiter inserted **alone** by the
  immediately preceding typed-character command (a plain insertion or
  1p's `INSERT_OPENER`), with the caret still directly after it and the
  text revision unchanged since, is provisional: Backspace removes it as
  one character even when the form now reads as balanced.
  Typing `(let [x 1]` and then `)` too early, then Backspace, removes that
  `)`. Record it per buffer as (position, text revision) in the shared
  insertion coordinator, so live keys, Vim `.` replay and macros set and
  consume it identically. Any other command, caret move or edit clears it.
  It never licenses deleting a delimiter anywhere else.
- **Generated pairs take precedence.** A command that generates a pair
  (1p's `INSERT_PAIR`, `(` giving `(|)` or `"` giving `"|"`) sets no
  provisional record, and type-over inserts nothing so sets none either.
  Backspace in a just-generated empty pair therefore deletes both
  characters by the empty-form rule, never only the opener.

The empty-form rule is reader-based structural deletion, independent of
the electric-pair table and its `deletePairs` setting; the balance gate is
what keeps it from consuming an outer closer. With strictness off, generic
deletion, including 1p's `DELETE_BOTH`, applies unchanged. A nonempty
matched form still needs the specified structural edit or a refusal.
Test `(|)`, `[|]`, `{|}`, empty strings and prefixed collections inside
balanced and unbalanced enclosing forms, with Phase 2 alone and with 1p
on/off; strict handling must not block a valid whole-form deletion. Pin
the three typing flows above, the provisional record surviving `.` replay
and being cleared by a caret move, matched-delimiter refusal and atomic
literals. With strictness and 1p pairing both on, pin `(` → `(|)` and `"` →
`"|"` followed by Backspace deleting both, beside a closer typed alone
(pairing off, or a closer with no pair generated) being taken back alone.

Ordinary Backspace/Delete (and their named counterparts) enforce delimiter
and token integrity, not complete reader validity after each character.
An unmatched delimiter can be deleted normally, including a provisional
opener while typing with 1p absent; do not trap users in incomplete input.
Protection and empty-form removal follow the balance rules above. Full map
parity and required reader operands are checks for the explicit
slurp/barf/raise/splice/wrap operations, not gates on ordinary deletion.
Thus `{:a 1 :b [|]}` becomes `{:a 1 :b |}`; an odd map is a normal
intermediate editing state. Likewise an incomplete `(defn f [x` permits
deleting its unmatched `[`. Do not delete a matched partner elsewhere to
repair an unrelated existing error. Test pairing absent/off/on, pasted
unmatched closers, incomplete strings, odd maps and pending reader
prefixes; no force command is needed merely to reverse an incomplete
edit. Refuse destructive edits of known matched delimiters in a balanced
form, with the explicit repair commands still available.

**Scope of strictness.** The invariant applies to the named structural
commands and ordinary Backspace/Delete through this coordinator, including
their selection deletions. It is not a whole-editor balanced-edit mode.
Vim normal/visual `x/d/c/s/r`, Ctrl-W/Ctrl-U, kill-line/kill-word, cut,
paste, ordinary selection replacement and programmatic edits retain their
current text-edit semantics and may leave malformed source. State that
scope in command help and invalidate/recover the reader after such edits;
do not advertise a balanced-tree invariant for arbitrary user keystrokes.
Routing every destructive editor command through structural validation is
separate work. Test representative bypass edits followed by diagnosis,
force repair and renewed structural editing.

**Repair escape hatch.** Phase 2 defaults
`ClojureMode.strictStructuralEditing=true`, with a buffer/mode-scoped
setting to disable strict delimiter refusal. Normal character-literal
deletion follows Phase 1's token rule when strictness is off. Add shared
unprefixed `forceBackspace` / `forceDelete` commands for literal
single-character deletion without structural/pair/token transformations,
retaining read-only, selection and editable-input-boundary guards. They
can remove stray pasted delimiters or repair malformed text. Record the
force action explicitly for macro/Vim replay so it cannot become ordinary
Backspace on replay. Test repair of a pasted unmatched closer, the setting
off, undo, and literal versus atomic deletion of a character token.

**Structural validation is owned here.** For the explicit tree-transforming
operations (excluding the incremental Backspace/Delete policy above), compute the
reader-span edit and verify delimiter kinds, token/prefix boundaries,
map entry parity and validity in the parent. Reparse the affected region
in its context before committing; reject an invalid candidate without
an edit. Slurp, barf, raise, splice, split and join each preserve their
own invariants, including required reader-prefix operands and intact
string escapes. Electric pairs controls typed characters and does not
validate these edits. Phase 2 depends on Phase 1's reader and dispatcher,
not on Phase 0; later integration tests cover their composition.

Phase 2 never enables the pair table itself. It remains empty until 1p,
which declares `()`, `[]`, `{}`, `""` (never `'`) with the complete
character/prefix policies. Do not inherit Common Lisp's stopgap insertion
commands.

**Tests.** Each command against the same corpus, before/after, plus
undo/redo round-trips and the balanced-tree invariant asserted after every
structural command starting from valid source (a property test over those
commands, not arbitrary destructive editor edits).
Run common command-dispatch cases across all three modes and pin the
no-edit outcome for unsupported operations. Include escaped quote/backslash
wrapping, distinct splice directions, compatible/mismatched joins,
map parity, malformed input and prefix-boundary rejection. Run Phase 2
alone with the empty pair table, plus a composition matrix with 1p when
available and pairing both disabled/enabled. The pairing rules themselves
are tested in `ELECTRIC-PAIRS.md`'s own suite;
here, only that the Clojure pair set is what the mode declares and that
`'` never pairs.

### Phase 3: the nREPL client

The runtime features depend on the nREPL client, which took more research
than any other part of the plan. nREPL sends bencoded maps over TCP. The
client uses `clone` to get a session ID and `describe` to get the server's
capabilities. It sends `eval` with `:session` and receives a stream of
responses (`out`, `value`, `err`, `status
done`). The client follows these protocol rules:

- **Two sessions per project**: a *user session* for interactive eval
  (`*1`/`*e` accumulate) and a *tooling session* for completion/info so
  background queries never disturb user state.
- **Match responses by unique message id.** User and tooling sessions
  share a socket and pending-handler map, so independent counters that
  both emit `"1"` are invalid. Use a connection UUID prefix plus an
  atomic counter (or a UUID per request), with a new prefix on reconnect.
  Keep a request registered until its `done` status; interleaved user
  and tooling replies must never complete each other's handlers.
  Completing a request does not end the session's output stream: route
  later stdout/stderr by live connection/session even if the request ID
  is completed or absent. Unattributable output goes to the connection's
  bounded output console even when tracing is disabled; never assign it
  to the active editor by guess.
  Late output must not invoke a completed result handler again.
- **Never assume middleware or operation spelling.** Resolve each
  feature from `describe`: prefer advertised modern `cider/info`,
  `cider/eldoc`, `cider/refresh`, `cider/complete`, etc.; accept their
  advertised legacy unprefixed equivalents for older cider-nrepl.
  Bare `lookup` and `completions` remain useful fallbacks. Keep an
  explicit per-operation mapping and parameter contract, not a blanket
  prefix transformation. Missing features report their own requirement.
  Phase 3 records advertised ops and gates the ops it sends itself
  (eval, load-file, stdin, interrupt, ls-middleware); the per-operation
  cider/legacy/bare mapping and its bare-`completions`/`lookup`,
  older-capability-set and modern-versus-legacy-name tests land with
  their first consumers in Phase 5b, which must implement and test the
  full mapping.
- **A message log** (`*nrepl-messages*` equivalent): `cljShowMessages`
  opens the bounded `Clojure Messages` buffer described below, with
  project/connection identity and explicit truncation/drop markers.

**Bounded tracing and output delivery.** Full protocol tracing is off
by default (`ClojureMode.logMessages=false`); enabling it records
request/response summaries and bounded payload snippets, not unlimited
copies of every output chunk. Defaults: 2 MiB or 10,000 retained entries,
whichever is reached first, and 16 KiB per payload snippet. Make those
limits configurable; changing the switch does not disable the bounded
error/connection diagnostics or ordinary REPL output.

Capture/coalesce trace records off the EDT into a bounded queue/ring;
discard old trace entries or collapse bursts with a dropped-count marker
instead of blocking the protocol reader. Schedule at most one pending
EDT drain, append batches with a bounded work slice, and do not enqueue
one Swing task per message. The output console likewise uses bounded
scrollback and batched UI updates while continuing to drain the source.
Test a million short output messages with tracing on/off, a hidden log
buffer and oversized payloads: memory/queue sizes stay bounded, terminal
callbacks still fire, and a burst cannot monopolize the EDT.

**Termination and orphan handling.** On EOF, protocol failure, local
close or reconnect, complete every still-pending request and namespace
waiter exactly once with a connection error before removing its state.
Release busy/input-wait UI state and invalidate queued work for that
connection generation. A completed request stays completed if a late
message arrives. Session routing lasts for the live connection, with no
unbounded retention of request callbacks; superseded sockets cannot
deliver output or results into a replacement connection's REPL.

**Bencode.** Written by hand in `Bencode.java` (~340 lines: ints, byte
strings, lists, dicts — the whole grammar). No dependency: the extension
stays deps-free like scheme, and bencode is small enough that a library
would cost more to shade and classload than to write. Decode ordinary
`describe`, completion and info fields directly from bencode's maps,
lists and strings; they are not whole EDN responses. Reuse Phase 1's
`Edn.java` only for fields whose operation contract explicitly returns
printed EDN. Arbitrary eval values remain opaque display strings.

String length prefixes count **UTF-8 bytes**, not Java characters or
code points. Read framing directly from the binary stream, consume the
announced number of bytes fully, then decode textual fields as UTF-8.
Encode text to bytes before writing its length. Handle partial socket
reads and consecutive messages without assuming line boundaries; EOF
mid-frame is a connection failure. Test accented text, CJK, supplementary
characters and multibyte characters split across read chunks.

**Extension-local protocol API.** `NreplConnection` owns the socket, reader,
request IDs, pending requests and ordered raw messages. It contains no
Clojure namespace, dialect, source-form or editor-buffer policy.
`NreplSession` uses it to own the server-side user/tooling sessions, namespace
observations and async eval/load, interrupt and stdin operations.
`NreplClient` manages these language sessions by project key. Core has
no caller for a Clojure `LanguageClient`/`Session` implementation and does
not register one.

`NreplConnection.connect` returns immediately; `connected()` means TCP is
ready, not that a language handshake has completed. `request(fields,
onResponse)` accepts arbitrary nREPL operations, snapshots request data and
assigns IDs. The global observer receives live raw frames; the request
observer receives matched frames until `done`, and `result()` retains only
the terminal frame rather than an unbounded stream. `closed()` settles after
socket cleanup and the termination observer. Message and termination
observers run serially on connection workers and must return promptly;
Swing consumers enqueue work on the EDT.

`NreplSession.ready()` also requires separate user/tooling clones
and their capabilities. Namespace state comes only from server metadata;
internal clone/describe replies do not become user completion events.
`Bencode` owns framing and `NreplJournal` owns bounded diagnostics/output;
neither depends on the language adapter.
Evaluation positions retain editor conventions: one-based source lines and
zero-based columns, converted to one-based nREPL columns at submission.
Rejected input preserves a blocked input wait for retry; callers handling a
failed stdin request reconcile `inputWaiting(role)`. Load submission clears
the known namespace without emitting an unknown-namespace event: consumers
re-read `namespace(role)` on submission and completion, and retain unknown
state if no authoritative follow-up metadata arrives.

Key connections by canonical project directory. Phase 3 finds the nearest
`deps.edn`, `project.clj`, `shadow-cljs.edn` or `bb.edn` marker; launcher
selection follows Phase 4's deterministic rule, and parsing launch aliases
remains there.
For a buffer outside a project, connect asks for a directory to associate
with the endpoint. Retain that association for buffers under the chosen
directory; a nearer project marker takes precedence. Capture the key
when a command is invoked, before any asynchronous work.

The extension-local `connect(projectKey, host, port)` associates an
explicit endpoint with exactly one project; its socket owns that
project's user/tooling sessions. `getSession(key)` returns that project's
session or a disconnected placeholder. Phase 3 never starts a runtime
on eval, guesses an endpoint, or borrows the last-connected project's
session; unconnected evaluation requests connection. Expose only the
project-aware connect entry point; `clj*` commands call it explicitly.
Reconnect replaces only that project's connection, fails its pending
callbacks explicitly, and invalidates its capability cache.

**Client ownership and ABCL coexistence.** `ClojureExtension` owns the
`NreplClient` instance and exposes it to its own commands and buffers.
It must not call `ExtensionContext.registerLanguageClient`: that SPI
stores one global client, and replacing it would redirect existing CL
evaluation, SLIME and runtime-classpath lookup away from ABCL. Keep
`Extensions.languageClient()` and `Extensions.session()` unchanged.
Every `clj*` command obtains an explicit project session from the
extension-local client; extension shutdown closes that client's sockets
and any processes it owns.

The protocol layer supplies extension-local ordered events for stdout,
stderr, values, errors, `need-input`, namespace observations and `done`.
Record whether each eval supplied `:ns`: its reported evaluation namespace
can differ from the session's persistent namespace. The REPL consumes
ordered control events and batched output on the EDT, keeping busy until
completion in its own session model, not `Buffer.isBusy`; the aggregate
callback fires once. Include source line/column in
the local request type; the existing `EvalRequest` has file/context but
no such fields. Do not invent getters on it or block the EDT with eval.

**Connecting and discovering an existing REPL.** Phase 3 ships connect
only, through `cljConnect`. An explicit host/port takes precedence;
otherwise offer the active project's `.nrepl-port` on localhost, then
its standard `.shadow-cljs/nrepl.port` hint for a shadow project, then
prompt if none is usable. Validate ports in 1–65535; never connect to
port zero. An existing port file is a discovery hint, not proof of a
live server: report failed connection and allow a corrected endpoint.
Jack-in — launching a validated nREPL command in the project directory and
discovering the port — is Phase 4, because it needs project-file parsing
and port scraping that shouldn't block the protocol work.

**The REPL buffer.** `ClojureReplBuffer` extends
`CommandInterpreterBuffer` directly, using its protected constructor
and reusable input-boundary/history support. Set its own mode,
formatter and initialization state. It must not inherit `LispShellBuffer`:
Common Lisp commands find shells by `instanceof LispShellBuffer` and
call `send` directly. A Clojure buffer must never enter that search.

Own the Enter/send, interrupt, output and disposal paths. Send input to
the explicit project session, never to an unset `stdin` writer; nREPL
events append stdout/stderr/results on the EDT and only `done` clears
the extension's evaluation-in-progress state. Do not use `Buffer.setBusy`
for an nREPL evaluation: Dispatcher drops ordinary typed characters while
that flag is set, including during `need-input`. Keep eval activity and
input-wait state in the REPL/session model, and use the buffer-owned
editable-range policy to permit raw input while an eval remains active.
The core event path must enforce that range/state even though generic
buffer busy is false. While evaluating without an input request, keep
the input area noneditable and interrupt available; `need-input` enables
only the raw-input range. Phase 3 already tracks persistent user-session
namespaces: evals
sent without `:ns` may update it, explicit-namespace evals never do.
Initialize from reliable server/session metadata, not a hard-coded `user`
prompt or a synthetic eval on the user session. Keep an unknown
prompt context explicit until resolved. Phase 4 adds file namespace
resolution/readiness, not this basic tracking. Do not infer completion
from printed prompt-like text or call inherited process-output handlers
that change busy state. Use the explicit Enter rules below rather than
treating reader completeness alone as an instruction to submit.
`ClojureReplMode` owns its keymap and transcript presentation, applying
the Clojure lexer/indentation to input without interpreting transcript
flags as Clojure parser flags. No tagger is needed.

**Code-input Enter.** In Clojure, `replEnter` submits only with no selection, the
caret at the end of editable input, and complete reader forms. Otherwise
it invokes the Clojure behavior of `replNewline`, which edits locally without submitting:
perform a plain split/indent or opted-in empty-pair expansion through the
shared coordinator. Auto-inserted trailing closers are real text after
the caret, so `(defn f [x]|)` starts a body line instead of submitting.
`(|)` reaches expansion when opted in. Bind Ctrl-J to `replNewline`
in CODE input and expose it in the REPL menu, so a complete input can
always be continued even at its end. Enter in RAW_STDIN takes precedence
over these rules and sends raw input; Ctrl-J inserts a literal newline
there without indentation or code evaluation. Test manual/generated
closers, complete code at end, selections, multiline input and both modes
through actual key events, with no accidental duplicate send.

**REPL pairing is an explicit integration.** `ClojureReplMode` overrides
the default pair table with an empty table until both 1p's safety policies
and Phase 3's editable-code source view are installed. Landing Phase 3
without 1p must leave pairing disabled. When both exist, reuse the reader
prefix, literal-role, wrapping and deletion policies on mapped input
positions; never pass transcript offsets to a file-buffer reader. Set
`ClojureReplMode.electricPairs.openLine=false` explicitly, with its own
opt-in using the same expansion layout as file buffers; the file mode's
property key does not configure a different REPL mode automatically.
RAW_STDIN and output/prompt positions always bypass language pairing and
structural editing. Test Phase 3 alone and the combined configuration,
including literal insertion/deletion, quote wrapping and Enter, through
both windows and replay paths.

**Separate transcript and source state.** Keep physical REPL
`Line.flags()` exclusively for the command-interpreter INPUT/OUTPUT/PROMPT
contract. `ClojureReplFormatter.parseBuffer` must never overwrite them
with Clojure lexical flags. Maintain a separate, versioned source view
of the current editable code input, excluding prompt/output text, with
its own carried lexical checkpoints and source-to-transcript offsets.
The REPL formatter and lexical queries use that view; transcript and
RAW_STDIN positions are opaque to language pairing/matching.

**Prompt and indentation columns.** Insert no presentation padding. Only
the first input line has a prompt before it; its code starts at the
captured prompt origin (seven columns for `user=> `). Continuation lines
are ordinary user text from physical column zero, and their leading
whitespace is real, submitted input. The source view maps the first
line's logical column c to display column origin + c, and continuation
lines one to one. The indenter computes targets in display columns: for
`user=> (let [x 1`, the next binding goes at column 13, under the
displayed `x`. It writes them as ordinary leading whitespace through core
`setIndentation`, so `newlineAndIndent`'s empty virtual-caret lines,
`fillToCaret`, `useTabs` conversion, Vim's removal of an untouched
auto-indent line and region indentation all behave as in a file buffer.
Never reindent the first input line: its leading text is the protected
prompt. `ClojureReplMode` binds Tab itself instead of inheriting
`IndentCommands.tab`, which treats the prompt as text: in CODE input it
reindents a continuation line and leaves the first line alone; in
RAW_STDIN it inserts a literal tab character regardless of `useTabs`.
Submitted code is the first line's text after the prompt followed by the
continuation lines verbatim. A multiline string therefore contains
exactly what the user sees. Keep the captured origin stable for an
in-progress input even if a later prompt's namespace changes width.
Test short/long namespaces, tabs and `useTabs`, nested forms,
Enter/Tab/region indent, Vim `o` and untouched auto-indent lines, pair
expansion and interleaved output; verify displayed columns and the exact
submitted source independently.

**Output while the user types.** Asynchronous output (late `out` after
`done`, orphan output routed to the REPL, a `future`'s `println`) goes
immediately before the active prompt line through the privileged
transcript-write operation, never after the user's partial input, which
would turn it into transcript. The active prompt, typed code, caret and
selection move down unchanged and stay editable. Transcript writes create
no undo record. Undo records for the active input must survive them, and
line numbers are not the only saved geometry: `UndoInsertString` finds
the insert's last line as `dotLineNumber + currentLineCount - savedLineCount`,
so shifting its positions alone would make the range overshoot, removing
unrelated text or reaching a line that does not exist. A transcript write
above the input therefore rebases, by the inserted line count, every saved
line number **and** every saved buffer line count in each pending record,
in both its undo (pre) and redo (post) state, including records nested in
compound edits (a core change, below). Audit each record kind
(`UndoLineEdit`, `UndoInsertString`, deletion and line-separator records,
`MOVE`) for such fields; a kind that cannot be rebased must not be left
pending across a transcript write. Do not call `resetUndo()` per output chunk the way
the inherited `stdOutUpdate` does. Output arriving during RAW_STDIN goes
before the raw-input line the same way. Batch bursts on the EDT under the
output console's bounds. Test typing during a stream of late output, then
undo/redo of that input, two windows, and caret and selection
preservation. Pin a multiline paste into the input, then asynchronous
output above it, then Undo and Redo: exactly the pasted lines are removed
and restored, and the transcript is untouched.

**History.** Store each entry as the prompt-free source exactly as
submitted, continuation whitespace included, nothing trimmed. Recall
replaces the active input through the REPL's audited input-replacement
path, not the inherited `getInputFromHistory` (`deleteRegion` +
`insertStringInternal(s.trim())` + `resetUndo()`): it is one undoable
edit, updates the source view and text revision, and reproduces the
entry's lines verbatim. Since continuation lines carry no padding, recalled
input keeps its alignment when the prompt width is unchanged; when it has
changed, leave the whitespace alone, because rewriting it could change a
multiline string. `replEnter` captures the whole input, not only the
inherited dot line. Test multiline entries containing strings, recall
after a namespace switch changes the prompt width, undo of a recall and
exact resubmission.

**Matching in the REPL.** Core matching, `%`, matching-bracket
highlighting and rainbow depths already go through `Mode.getPairMatcher()`,
whose `scan(Buffer, Line, ...)` and `pairAt(Editor, ...)` receive the
buffer or editor. `ClojureReplMode` returns a `ClojureReplPairMatcher`
backed by its buffer's source view: transcript, prompt and RAW_STDIN
positions never match, and multiline input strings are masked correctly.
`ClojureMode` may likewise return a matcher backed by the reader index,
which is correct for `\(` and `#{`. Add no core `getSyntaxIterator`
overload. The remaining null-position iterator callers
(`AbstractMode.trimSyntacticWhitespace`, Java's `BraceFolds`) are
line-local and do not drive REPL matching; the REPL's iterator stays the
line-local `ClojureSyntaxIterator` over the text it is given. Never
recover a REPL owner through a global map or the active editor. Test
prompt recovery, multiline strings, bracket matching and two-window
display together after edits and undo; temporary lexer lines, if used,
must never replace physical transcript flags or positions.

**Runtime input.** `need-input` puts the originating session into an
input-wait state, not a completed or idle state. While waiting,
switch the REPL input area to raw input: bypass reader completeness,
indentation, auto-pairing, type-over and structural deletion. For a
newline, `replEnter` always submits the entered text, even an unmatched
quote or delimiter, with a newline; a blank line is input, not EOF.
Apply this mode at the shared input coordinators so Vim replay sees it
too. Revert to code-input policy only when that wait/eval ends.
This is a Phase 3 prerequisite, independent of Phase 2's strict editing:
add a buffer-owned editing/input policy queried by the core insertion,
Backspace/Delete, Enter and completion coordinators. It declares the
editable input range and CODE versus RAW_STDIN state, defaulting to
ordinary behavior for other buffers. All windows displaying the REPL
consult that same buffer state. Do not hold an editor's suppression
counter across an asynchronous wait or use a mode-singleton flag.
This is an edit-boundary policy for **all user mutation paths**, not
just electric-pair entry points. Audit paste/register insertion, Tab/
region indentation, cut/kill, selection replacement, Vim normal/visual
operators, undo/redo and replay. Reject a requested edit crossing protected
prompt/output spans before any partial mutation or undo
record; force-delete bypasses structure, never transcript protection.
In RAW_STDIN, Tab inserts a literal tab, paste inserts exact text and
kill/cut operate only within the raw-input range; none invokes indentation,
reader completion or pairing. Internal protocol output uses a distinct,
narrowly scoped transcript-write operation, not a user-edit bypass exposed
to commands. Preserve source mappings and revisions for both kinds of
write. This protection is independent of Phase 2's intentionally limited
structural strictness.
Raw mode also disables language completion; transcript edits remain
forbidden, including force-delete and replay paths. Test two windows of
one waiting REPL and Phase 3 without Phase 2 installed.
`replEnter` sends the user's line plus newline through a `stdin`
request to that same project/session instead of evaluating it as code.
Give the `stdin` request its own ID; its acknowledgement does not complete
the original eval. Keep processing output and further input requests
until the eval's `done`. `replEof` sends the runtime's EOF indication
(empty `stdin` for Clojure nREPL); `cljInterrupt` remains available.
An input request from tooling opens a labeled prompt for that session
or explicitly cancels it; never leave a hidden tooling eval hung or
silently send user-session input there.

**Commands:** core registers `replEnter`, `replNewline`, `replTab`,
`replEof`, `replPreviousInput`, `replNextInput`, and `replInterrupt`,
dispatching to the active interpreter's implementation. `ClojureExtension`
registers Clojure-specific commands: `cljConnect`, `cljEvalRegion`,
`cljEvalDefn`, `cljEvalLastExpression`, `cljInterrupt`, `cljLoadFile`,
`cljDisconnect`, `cljShowRepl`, `cljShowOutput`, `cljShowMessages`,
`cljSetRuntimeProfile`, `cljVerifySession` and `cljSetSessionDialect`. Phase 4 adds
`cljJackIn`, `cljInitializeNamespace`, `cljSwitchNamespace`, `cljReload`,
`cljReloadAll`, `cljReloadClear`, `cljRunTests`, `cljRestart` and
`cljShowProcess`. Phase 5a supplies the shared, unprefixed core command
`completeAtPoint` as the explicit completion entry point; Clojure only
supplies the `Mode.getCompletions` hook. Results appear
in the project's REPL buffer and, for quick evals, the status bar.
`cljDisconnect` closes the active project connection, fails pending work
and releases its REPL state; an attached server remains alive. Owned
process shutdown follows Phase 4's lifecycle contract. `cljRestart`
restarts only an editor-owned runtime using its saved launch target,
performs full cleanup and reconnects with a new generation; an attached
runtime reports that restart is unavailable. `cljShowOutput` opens the
bounded connection-output console (including orphan output), whereas
`cljShowProcess` opens the launcher's separately labeled stdout/stderr
console or reports no owned launch. `cljShowRepl` selects that project's
interactive buffer. Expose these actions in the relevant mode menus.
Define the source-selection semantics before wiring commands:

- `cljEvalRegion` sends the selected source exactly; no selection is
  an error, not permission to evaluate a larger form.
- `cljEvalDefn` sends the complete outermost top-level form containing
  the caret, even when that form is not a `defn`. Its start boundary is
  included: a caret immediately before the opening delimiter or reader
  prefix belongs to that form. Core `comment` forms
  introduce a virtual top level for this command: choose the complete
  direct child containing the caret, not the enclosing comment macro.
  Repeat that rule for nested comment forms; incomplete children are
  errors, and a caret on the comment head/empty body has no child to
  evaluate. Recognize the core form through the static environment,
  not arbitrary unrelated functions named `comment`. Include each child's
  start boundary too. A caret immediately after a closing delimiter
  belongs to the preceding form unless a new form starts at that same
  offset, in which case prefer the starting form; unrelated whitespace
  has no containing form. It does not choose an inner call.
- `cljEvalLastExpression` sends the complete reader form immediately
  before the caret, skipping intervening whitespace/comments, including
  its reader prefixes. It is source evaluation, not printing `*1` or
  resending a printed result. An incomplete candidate is an error.
- `cljLoadFile` sends the entire current source buffer through the
  advertised load operation, retaining source file context and comments.

**Discarded forms.** Retain `#_` wrapper/operand spans in the reader index
even though the Clojure reader omits their values. A discard refuses a
command only when the form the command selects is itself discarded.
`cljEvalDefn` first selects its top-level form or `comment` child as
above; it refuses when that selected form is a discard wrapper or lies
inside one, with a clear status and no request. A `#_` nested inside a
live selected form does not block it: in `(defn f [] #_(deb|ug) (work))`
the command sends the whole `defn`, and the server's reader drops the
discarded part. `cljEvalLastExpression` refuses when its immediate
preceding candidate is discarded. Do not silently strip `#_`, evaluate an
earlier unrelated form, or submit a wrapper that does nothing. Apply
through nested/prefixed discards and comment-form children.
Explicit region eval still sends exactly the selected source, and whole
file load preserves all discard syntax; those commands do not reinterpret
it as permission to evaluate discarded bodies. Test boundaries, nested
discards inside a live top-level form, a top-level discard, a preceding
live form and incomplete discarded operands.

Capture source, project key, namespace and source position at invocation;
an editor switch while awaiting connection must not redirect the request.
Before Phase 4 adds file-namespace awareness, source evaluation uses the
connected user session's current namespace; it does not invent a missing
namespace or claim bootstrap is already available.

**Runtime dialect gate from Phase 3.** A connection/server launch is not
a selected language session. Track the runtime kind and, for CLJS, its
explicit build/session selection. Before Phase 6 supplies that selection,
refuse runtime eval/load, namespace setup, tests, macroexpansion and
tooling for `.cljs` buffers with a useful message; never send them to the
project's default JVM session. Local editing, tags and docs remain usable.
`.cljc` defaults to the project's explicitly chosen CLJ runtime unless
the user selects a CLJS target; capture that dialect in request/cache
keys. Phase 6 enables runtime operations only after verifying the chosen
CLJS session, rather than inferring it from filename or server type.

Track dialect per **session ID**, not just per connection. `describe`
lists operations, not middleware: piggieback's descriptor handles no ops,
so figwheel-main and CIDER-CLJS servers can look bare, and shadow
endpoints may too. Classify an endpoint from these inputs, in order:

1. The runtime profile, if the user set one with `cljSetRuntimeProfile`
   (`auto`, the default; `clj`; or `switch-capable`). It is stored per
   project and endpoint, and `cljConnect` accepts it as an option.
2. The discovery source: a `.shadow-cljs/nrepl.port` endpoint, or a
   Phase 4 shadow or figwheel launch, is switch-capable by construction.
3. `ls-middleware`, where the server advertises it, naming known CLJS
   middleware (piggieback, shadow's nREPL middleware).
4. Known CLJS operations in `describe`.

Only an `auto` endpoint with none of these signals is classified CLJ-only;
ordinary REPL/file submissions retain CLJ there and never require
reconnect just because no CLJS adapter exists. This is the supported
server contract, not a proof about hidden or custom middleware. If the
classification is wrong and nothing signals a switch, `.clj` and `.cljc`
requests can run in a CLJS evaluator. The plan accepts that residual risk
and makes it visible and fixable: the REPL prompt and the status line
for each runtime request show the session's classified dialect, a
supported adapter's CLJS signature in an eval response or error downgrades
the session to UNKNOWN, and `cljSetRuntimeProfile switch-capable` corrects
the endpoint without reconnecting. Refresh classification on reconnect
and capability changes. Test a piggieback-style server with no ops in
`describe`, with and without `ls-middleware`, a shadow port-file endpoint,
and the profile override.

For a switch-capable endpoint, any user-code request may change the
evaluator: REPL input, file/region/form eval, load, explicit namespace
initialization or a runtime action, including a `comment` child selected
by `cljEvalDefn`. Invalidate the affected session's verification at request
dispatch and revalidate before the next dependent runtime request. Apply
this in the shared request layer, not only the Enter handler or a scan
for literal switch-command names. Use supported, integration-tested
server metadata/adapters; namespace spelling alone is not proof. If
switch-capable state cannot be established, mark only that session UNKNOWN
and block automatic file routing until it is verified or declared; keep
direct REPL interaction and interrupt available. Two commands clear
UNKNOWN without reconnecting, so `*1`, `*e` and session state survive:
`cljVerifySession` runs the supported observation for that session when
an adapter exists, and `cljSetSessionDialect clj|cljs` records the user's
explicit declaration for it when none does, which is always the case
before Phase 6. A declaration lasts until the next request that could
switch the evaluator, like any verification. The status for a blocked
request names both commands. Never infer its dialect
from the untouched tooling session. Phase 3 supplies this gate; Phase 6
adds full CLJS selection/adapters, including switch-back and invalidation.

**Observations preserve user history.** Dialect/persistent-namespace checks
must use response metadata, a non-evaluating protocol operation, or a
read-only tooling-session adapter that explicitly inspects the target
session ID. Never send synthetic evals on the user session: even harmless
queries shift `*1/*2/*3` and may change `*e`. A tooling session's own
namespace/evaluator is not an observation of the user's session. If the
server exposes no reliable target-state observation, retain the known
CLJ-only classification or mark the switch-capable session/prompt unknown
as appropriate; do not invent a generic nREPL inspection operation.
Test history preservation around initialization, lookups and dialect
checks. The inspector's history behavior is a Phase 5b test.

**Tests.** Bencode round-trip (fuzz: random nested structures, encode→
decode identity). A fake nREPL server in the test source (plain
`ServerSocket` speaking bencode) driving: connect/clone/describe, eval
streaming, interrupt, error paths, session isolation, and the
no-middleware degradation (describe without cider ops). Cover a bare
server with `completions`/`lookup`, an older capability set without them,
and modern/legacy cider operation names. Interleave
user/tooling requests and replies, reconnect, and assert distinct IDs
and correct callback ownership. Load ABCL and Clojure together in both
orders: the global default stays ABCL while `clj*` commands target their
project's nREPL. Put a Clojure REPL in the other editor and exercise
Common Lisp Eval Region/Eval Defun: they must find a real CL shell or
report none, never write into nREPL. Verify output chunks do not mark
evaluation complete. Connect projects A and B to different fake servers;
test unconnected B, reconnect A and an editor switch during connect.
Test explicit ports, `.nrepl-port` discovery, invalid/stale files and
port-zero rejection. Assert exact code payloads for nested/top-level,
preceding-form and region commands, distinct from returned values.
Cover delayed output after `done`, messages without IDs, unknown IDs,
socket EOF mid-eval and reconnect: output stays visible, each pending
callback receives exactly one terminal outcome, and no caller hangs.
Simulate `(read-line)` requesting input twice, stdin acknowledgements,
EOF and interrupt; verify input never crosses projects or sessions.
Type an unmatched quote and delimiter in raw-input state and press Enter:
the exact input plus newline must be sent without pairing or a completeness
check. Test blank-line input separately from EOF and restore code-input
behavior after completion.
Drive those characters and Enter through Dispatcher/AWT key events in
simple mode and Vim insert mode while the original eval is still active;
direct insertion API tests alone cannot catch the busy gate. Verify the
evaluation indicator stays active, editable raw input works and transcript
edits remain forbidden. Also test the non-waiting evaluation input policy.
Repeat raw-input tests with the same REPL in two windows and without
Phase 2 strict editing. Test that physical transcript flags survive a
multiline string, prompt recovery and matching at a null iterator position.
Attempt paste, Tab, cut/kill, Vim normal/visual operations and undo/replay
at output/prompt boundaries and across a mixed selection; assert no partial
edit or undo record. In raw input, Tab/paste preserve literal whitespace
and no operation reindents prior input. Check Ctrl-J versus Enter and
auto-generated trailing closers in CODE separately from RAW_STDIN.
From a `.cljs` buffer before a CLJS session is selected, assert every
runtime command/tooling path sends no JVM request. Test that `.cljc`
defaults to the project's CLJ runtime; choosing a CLJS target for it is a
Phase 6 test. Inside a rich
comment, evaluate a nested call's containing direct child, not the whole
comment; keep whole-file loading behavior unchanged.
Include caret column zero before a top-level opener, before a comment
child's opener/reader prefix, adjacent forms and immediately after a closer.
Switch a user session to CLJS through direct REPL input (including a
wrapper) and assert the next `.clj` runtime request is blocked before its
code is sent; cover UNKNOWN, `cljVerifySession`, `cljSetSessionDialect`,
reconnect and dialect-cache invalidation.
Repeat through `cljEvalDefn` on a `comment` child, region/file eval and
load. On a bare CLJ-only server, alternate ordinary REPL and file evals
without an adapter or reconnect; all remain usable. Have state observations
target the correct session without modifying its `*1/*2/*3` or `*e`.
Test the discarded-form command policy, complete-file preservation and
exact payloads, plus the disconnect/REPL/output-console commands.
Exercise Unicode framing under one-byte read chunks and concatenated
messages. Fake-server tests complement the real-server cases below.

### Phase 4: jack-in, ns awareness, reload

Deliver namespace awareness and explicit initialization first as **4a**,
then the jack-in, reload and test-runner work as **4b**, after Phase 5b.
Both slices retain the contracts and applicable tests below.

- **Jack-in** (`cljJackIn`): collect all markers at the nearest project
  root, including `shadow-cljs.edn`. A per-project explicit launcher or
  command override wins. `auto` builds target-aware candidates: Clojure
  CLI/Lein for CLJ, shadow for its configured builds, and Babashka for a
  lone `bb.edn`. A tasks-only `bb.edn` never overrides a JVM project.
  Use a sole unambiguous candidate automatically; when JVM and shadow
  launch targets coexist, ask which endpoint/classpath is intended and
  persist the choice per project/target. Do not use marker precedence to
  send backend `.clj` evals to shadow's JVM. Present the requested dialect,
  aliases/profiles and command before launch; changing the project's
  active endpoint explicitly replaces its connection under Phase 3's
  callback contract. Phase 3's one active endpoint per project remains
  the scope here; concurrent backend/frontend targets are separate work.
  Before Phase 6, `.cljs` runtime operations remain unavailable, even if a
  shadow server can be launched/connected; a mixed repository can choose
  its backend JVM independently. With shadow, use the project's configured
  foreground server launcher and its `.shadow-cljs/nrepl.port` discovery
  path (honoring its cache root); standard `.nrepl-port` is optional.
  Starting a shadow server does not itself select a CLJS build/session.
  Honor shadow's actual classpath delegation: `:deps true` or
  `:deps {:aliases [...]}` uses the configured CLI dependencies/aliases;
  `:lein true` or `:lein {:profile "..."}` uses Lein and its profile.
  Marker presence alone does not enable delegation. Let the shadow
  launcher implement that contract instead of reconstructing a different
  classpath; reject unsupported/conflicting configuration with a useful
  choice of explicit command, not a silent fallback to another launcher.

  For Clojure CLI projects, supply nREPL's dependency and
  `nrepl.cmdline` main options through a reserved, dynamically supplied
  alias using `-Sdeps`. Activate the user's selected project aliases
  first and the reserved alias **last**, e.g. `-M:dev:test:j/nrepl`.
  Only the last supplied `:main-opts` is used, so the reserved alias must
  win over a user alias's application main. Avoid reserved-name collisions
  when constructing the supplied alias. Do not assume a `:run+nrepl` or `:nrepl`
  alias exists, and do not edit the project's deps file. Use
  `lein repl :headless` for Leiningen; Babashka uses its own configured
  launcher rather than the Clojure CLI recipe. A user override
  (`ClojureMode.jackInCommand`) is validated and shown in launch errors.
  Start in the project directory on loopback with a random port, then
  read the freshly written `.nrepl-port` file or recognize the launcher's
  actual stdout announcement. Reject stale port files and bound startup
  waiting by timeout/process exit, with captured output in the error.
  Connect only once the new server is ready.
  Process stdout and stderr each have a dedicated reader from launch
  until EOF, including after the socket connects. Continue draining
  background server/library logs into a bounded, labeled process console;
  never stop reading because the REPL presentation changes. Apply the
  bounded/coalesced UI policy from Phase 3, discarding retained log text
  with a marker when needed while still draining the pipes.
  Use extension-local fixed-size process drain loops (for example one
  4 KiB read delivered per iteration), preserving decoder state across
  reads and immediately passing each bounded chunk to the bounded queue.
  Never accumulate until `reader.ready()` becomes false or sleep per
  chunk. Existing `ReaderThread.read()` does both, so overriding its
  `update()` or setting its timeout cannot supply a bounded-memory drain;
  do not reuse it unchanged. No general core reader refactor is required.
  Keep stdout/stderr encoding, cancellation, stream closure and join
  ownership explicit. Bencode uses its separate binary protocol reader.

  The editor owns the launched process tree, not just the launcher JVM.
  Prefer an owned foreground process group/job where the platform offers
  one; otherwise track child handles before the parent exits/reparents
  them. On close, launch failure, timeout or editor shutdown, attempt
  graceful shutdown, then terminate owned descendants and parent with
  bounded waits and a forceful fallback. Keep readers alive through
  termination/EOF, then join them and close streams. Verify the owned
  port is released; clean up only port files still attributable to that
  launch. Never terminate a server attached through manual connect or
  a pre-existing shadow server that the launcher reused. Reject a
  background/detaching launcher unless its lifecycle is trackable.

  **Middleware profile.** Support `cider` and `bare` jack-in profiles.
  Default to `cider` for JVM CLI/Lein launches, with pinned compatible
  nREPL/cider-nrepl versions and user version overrides. CLI injection
  adds `cider/cider-nrepl` and the documented `--middleware` vector to
  the generated alias; Lein injection uses a transient launcher
  profile/plugin configuration without editing `project.clj`. `bare`
  intentionally adds only nREPL. Babashka and shadow use their supported
  profiles/configuration rather than assuming JVM middleware portability;
  show unsupported profile choices before launch. Manual connect never
  injects dependencies. Always verify the actual advertised operations
  after connection instead of assuming injection succeeded.
- **Namespace awareness**: distinguish the buffer namespace, the
  namespace of one evaluation, and the user session's persistent
  namespace. An explicit eval `:ns` creates a temporary binding: its
  response describes that evaluation, and the session's old namespace
  is restored afterward. Only user-session evals sent **without** `:ns`
  may update the persistent namespace shown in the REPL prompt. Tooling,
  late/completed-request observations and explicit-namespace evals never
  overwrite it. Track this from the original request, not the response
  alone; where a request gives no reliable namespace observation, retain
  or mark the prompt context unknown rather than inventing a switch.
  Extract the namespace name and the complete `ns` form using
  `ClojureReader`. nREPL's eval `:ns` parameter requires an already
  existing namespace; it does not create one, and existence alone does
  not prove initialization. Record readiness only after a successful
  complete `ns` form (or tracked file load) for the current connection
  generation, namespace and `ns`-source fingerprint. A namespace created
  by `in-ns`, or left behind by a failed require, is not ready merely
  because `find-ns` succeeds. On the first explicit file eval without
  matching success evidence, run its complete `ns` form on the tooling
  session even if the namespace exists. Do not guess readiness from
  whether `defn` is referred, since `:refer-clojure` may exclude it
  intentionally.

  Maintain one setup gate per project connection generation and namespace:
  concurrent evals for the same source fingerprint share it and await
  successful completion; changed fingerprints serialize a new setup.
  Serialize tooling-session setup requests, and retain user submission
  order while their prerequisites complete. A failed setup fails its
  waiters, does not mark a partially created namespace ready, and offers
  an explicit retry; disconnect fails the waiters and invalidates the gate.
  Do not evaluate the entire file to establish a namespace.
  `cljInitializeNamespace` explicitly initializes or retries setup for
  the current file. A failed record remains failed until an explicit
  retry/new user request reruns the initializer; partial namespace
  existence cannot clear it. Invalidate evidence on namespace-form
  edits, relevant reload/remove events and connection replacement.

  **Cancellation.** Track the bootstrap's actual tooling-session ID and
  eval request ID. `cljInterrupt` targets that setup when the foreground
  eval is waiting on it, not the idle user session. Interrupt, stdin and
  cancellation control messages bypass queued eval prerequisites. A
  cancelled waiter completes with an error; cancelling shared setup fails
  all its waiters exactly once and invalidates readiness. After a
  configurable slow-setup threshold (60 seconds by default), report that
  setup is still running and offer Continue Waiting or Cancel; the
  threshold neither interrupts nor disconnects automatically. Cold
  requires may legitimately exceed it. Explicit cancellation sends an
  interrupt and waits a bounded time for target termination; an interrupt
  acknowledgement alone is not completion. If it cannot stop, keep the
  healthy connection and user session, retire that tooling session and
  fail cancelled dependent waiters once. Immediately `clone` a replacement
  tooling session from the same connection and route completion, info,
  eldoc and other namespaces' setup to it, without waiting on the stuck
  request: an uninterruptible setup may never send `done`. The retired
  request keeps draining independently until `done` or disconnect, and
  its late messages go only to its own bookkeeping. nREPL clones are cheap; never enqueue
  more work on the retired session. The stuck namespace stays pending, not
  ready, and is not retried automatically, since its load may still hold
  runtime locks; an explicit `cljInitializeNamespace` may retry it on the
  replacement session after a warning. If a replacement also becomes
  stuck, stop cloning and report that a reconnect or owned-runtime restart
  is needed. Late success cannot revive cancelled evals.
  Allow independent direct user REPL interaction and explicit reconnect
  or owned-runtime restart, reporting that old server work may continue.
  Never destroy session state or kill an attached server on a timer.
  Interrupt support varies by runtime/JDK; it is not a termination
  guarantee. Test both cooperative and uninterruptible loads, and a second
  stuck setup. Have the fake server never send `done` for the retired
  setup, and verify completion and another namespace's setup succeed on
  the replacement session while the original request stays open.

  **Interactive namespace policy:** bootstrap and file-scoped expression
  evaluation preserve the REPL namespace. Once ready, the actual file
  eval runs on the user session with an explicit `:ns`; its response
  does not change the prompt. `cljSwitchNamespace` waits for the same
  setup gate, then sends an unscoped eval of `in-ns` to switch the user
  session persistently. Direct REPL input likewise omits `:ns`, allowing
  an entered `ns`/`in-ns` form to change its namespace naturally.
  Files without an `ns` form use the user
  session namespace captured at invocation. `cljLoadFile` sends its own
  `ns` form as part of the complete source and needs no separate
  bootstrap; namespace checks for later queued expressions wait for
  earlier file loads to complete. Do not infer a persistent namespace
  change solely from a load response; preserve or confirm the actual
  user-session context according to the load operation's contract.
  Recheck existence before using matching evidence and after
  reconnect/reload; missing namespaces invalidate evidence as well.
  Tooling requests specify their namespace rather than inheriting one
  left by a previous query or bootstrap.
- **Reload**: `cljReload`, `cljReloadAll`, `cljReloadClear` select the
  advertised modern `cider/refresh`, `cider/refresh-all`,
  `cider/refresh-clear` or their legacy equivalents. Only `cljReload` may
  offer a clearly labeled current-buffer `load-file` fallback.
  `cljReloadAll` and `cljReloadClear` report unavailable capability when
  their operations are absent; loading one buffer implements neither
  action. They must not silently perform that fallback. Report reload
  errors in the messages buffer with the failing namespace.
- **Test running**: `cljRunTests` in the current ns / project
  (advertised `cider/test-var-query`, `cider/test-all` or their legacy
  equivalents), results in a listing buffer with failure jump-to-line.
  Without middleware: eval
  `(clojure.test/run-tests 'foo)` and parse the printed report.

**Tests.** Jack-in with a plain deps file having no nREPL alias, a
selected user alias with conflicting `:main-opts`, a launcher override,
process failure/timeout and
stale `.nrepl-port`. For namespace setup, start with only `user`, open
a file declaring a new namespace, evaluate a form and assert bootstrap
precedes it; cover failed namespace requirements and reconnect.
Submit two evals before setup completes and assert a single bootstrap,
ordered user evals, no user-namespace change from tooling responses,
no prompt switch from explicit-namespace file eval, and no late completion
from a superseded connection. Explicit retry must rerun a failed setup.
Create a namespace with only `in-ns`, and another with a throwing require:
neither existence check may skip the initializer on the next explicit
eval. Verify successful evidence is keyed to the `ns` source fingerprint
and that intentional `:refer-clojure` exclusions do not force repeated
setup. Repeated caret movement must never invoke initialization.

Test mixed `deps.edn`/`bb.edn`, all-marker and shadow-only projects, saved
target choices/launcher overrides and custom shadow cache-root discovery.
Include separate backend/frontend classpaths and both `:deps` and `:lein`
delegation; a CLJ backend selection must not launch the frontend profile.
Check `cider`
and `bare` command construction/capabilities separately. After connecting,
have a fake launcher flood both stdout and stderr continuously well beyond
pipe capacity, without pauses that make `ready()` false, and confirm the
server still answers. Assert maximum read-batch/queue sizes rather than
only retained console size, and verify no per-chunk throttling. Have another launcher
spawn a child server; close/fail/cancel it and assert descendants exit,
readers finish and the port is released. An attached existing server must
survive editor disconnect. Include a real Lein subprocess cleanup case
in the pinned integration fixture where available.
When setup blocks, interrupt it from the foreground editor and assert
the request targets the tooling eval ID, not the user session. Include
shared waiters, the slow-setup notice, ignored interrupts and pending REPL
input: waiting past 60 seconds preserves the connection and eventual
success still releases its queue; explicit cancellation settles cancelled
callbacks once, preserves unrelated user state and cannot restart setup
automatically from the old queue. Missing refresh-all/refresh-clear
capabilities must send no current-buffer load request.
Exercise `cljShowProcess`, owned-runtime `cljRestart` and attached-runtime
restart refusal, including generation changes and complete cleanup.

Include a real Clojure nREPL integration fixture, not just a simulated
server, run through the `bb test` entry point with a pinned runtime/server
dependency. Start the user session in `user`, create `app.core` through
the tooling session, evaluate with `:ns app.core`, then send an unscoped
namespace query and assert it still reports `user`. Follow
an unscoped `in-ns` request with another query and assert persistence.
Also verify real `read-line` input/EOF and late future output. Keep the
fixture's dependency/setup explicit and report when it was not run;
fake-server success is not evidence of these server semantics.

### Phase 5b: Clojure completion, eldoc, navigation

Completion, eldoc and navigation use the REPL from a source buffer.
They need Phase 5a's shared completion support, Phase 3's connection
and capability discovery, and Phase 4's buffer-namespace lookup and
explicit initialization. Jack-in, reload and the test runner can wait.
Completion/info/eldoc requests run on the tooling session in the
captured buffer namespace, regardless of its last bootstrap namespace
or the visible REPL prompt.

**Read-only tooling never initializes project code.** Caret movement,
completion, eldoc, hover, doc and definition lookup may query an existing
namespace but must not run an `ns` form, require, load or initializer.
If the target namespace does not exist, use local symbols/tags/docs where
available, otherwise return no runtime result and offer the explicit
`cljInitializeNamespace` action. Do not substitute an unrelated session
namespace. Suppress repeated namespace-not-found noise until context
changes. Initialization is reserved for explicit code-execution/setup
actions; debounce must not turn a caret move into one. Test missing,
partially initialized and initialized namespaces without side effects.

- **In-buffer completion (shared core in Phase 5a).** The shared surface
  uses an explicitly async hook,
  `Mode.getCompletions(CompletionRequest, CancellationToken)`, returning
  `CompletionStage<List<CompletionCandidate>>` immediately, plus a
  caret-anchored popup. `completeAtPoint`, a shared unprefixed core command and mode-menu
  action in source/REPL CODE input, captures the active context and invokes
  that hook to open the popup; missing support reports no completion and
  RAW_STDIN does not open it. The delivered popup refreshes after explicit
  invocation; the planned popup UX slice also opens it on typing when enabled.
  Reuse `CaretPopup`, `Editor.showCaretPopup` and
  its popup-scoped `KeyMap`: Tab/Enter accept, Up/Down or Ctrl-P/N select
  candidates, and Page Up/Down scroll the preview (the list if no preview
  is visible). Escape dismisses only while this popup owns those keys. Keep ordinary
  indent/new-buffer/find-file and REPL-history bindings unchanged outside
  the popup. Do not globally rebind those keys. This requires a core
  event-dispatch change: `Editor.handleJEvent` currently gates popup maps
  behind `!typesText()`, excluding both simple and Vim insert modes. Add
  an explicit popup capability to handle its declared keys during text
  entry, defaulting off for existing popups. Consult that opted-in map
  before normal/modal bindings while retaining pending-key-sequence
  precedence. Do not remove the text-entry guard for every popup.
  Handle pressed/typed event consumption together so accepted Enter/Tab
  cannot also insert a newline/tab, and an unbound printable character
  is inserted exactly once through the normal editor path.
  Before a command that
  retains/refreshes the popup completes, call `replacingCaretPopup()`;
  otherwise the editor's command lifecycle dismisses it. Navigation and
  asynchronous replacement must use that lifecycle without leaving a
  stale popup attached after caret/buffer changes or scrolling.
  For ordinary prefix typing/deletion, the completion controller observes
  the completed edit synchronously enough to retain the popup through
  `commandRan`, filters/invalidates its candidates and schedules a new
  async request. Add an explicit popup edit-lifecycle hook if needed;
  replacing a popup later from an async callback alone cannot prevent
  dismissal on every character. Unrelated edits/motions dismiss it.
  Capture immutable buffer/text revision, caret/prefix and language context on
  the EDT. Compute and perform I/O off it; apply results on it only if
  the request context still matches. Cancel superseded requests and
  complete failures rather than leaving futures pending. A synchronous
  list-returning hook that performs network I/O is not this API.
  This is a core change, shared with any future language; the Clojure
  extension supplies candidates from advertised `cider/complete`, legacy
  `complete`, or bare `completions` on the tooling session, debounced.
  Request detail metadata only with parameters supported by the chosen
  operation; do not assume all completion operations have one schema.
- **Eldoc / arglist echo**: observe the active Clojure editor through
  `Editor.registerViewWatcher`, debounce changes of symbol/context, and
  use advertised `cider/eldoc` or legacy `eldoc`. Show the signature in
  the status bar. Bare `lookup` may supply an arglist fallback; silently
  omit unavailable detail. Never register a replacement `EditorHooks`.
- **Doc lookup**: `cljDoc` uses advertised `cider/info`, legacy `info`
  or bare `lookup`; enrich with `clojuredocs-lookup` only when advertised.
  Render the supported result in a help buffer.
- **Go to definition**: `Mode.getLinkAt` is synchronous and runs from
  Swing hover handling as well as navigation. It returns only cached
  runtime links or local tagger results and never performs socket I/O.
  An explicit `cljGoToDefinition` command resolves uncached symbols
  asynchronously via the supported info/lookup op, then follows the
  resulting file/line target on the EDT using existing jump machinery.
  Background lookup may populate the hover cache, keyed by project,
  namespace, symbol and text revision. Discard stale responses after
  edits, namespace changes or disconnect; slow/unavailable servers must
  not freeze hover or navigation.
- **Macroexpansion**: `cljMacroexpand1`/`cljMacroexpand` in a popup
  buffer, the form at point.
- **Inspector**: `cljInspectLastResult` and `cljInspectRegion` start
  inspection with an `eval` request carrying the
  middleware's `inspect` flag; there is no generic `cider/inspect` or
  `inspect-start` operation. Evaluate a selected expression explicitly,
  or inspect `*1` on the user session to inspect its last value without
  rerunning the original code. That `*1` inspection is a user-initiated
  eval, not an automatic observation, so the history rule above does not
  forbid it, but it does shift history: afterwards `*1` is still the
  inspected value, `*2` is the old `*1`, `*3` the old `*2`, and the old
  `*3` is gone. Say so in the command help, and test those values. Render the returned EDN-valued inspector
  document, then use advertised push/pop/page operations on that same
  session. Larger; last in this phase.

**Tests.** A delayed fake-server info response must not block the EDT
or synchronous `getLinkAt`; test cache hits, local fallback, successful
asynchronous navigation and stale-result rejection after an edit or
buffer switch.
Test view-watcher removal on shutdown and modern/legacy/bare capability
sets, including exact inspector request fields and session ownership.
Exercise popup accept/navigation/dismissal in simple and Vim insert modes,
with normal bindings restored after dismissal. Test an async refresh
across a command boundary, cancelled refresh, scroll and editor switch;
no global key binding may change.
Drive Tab, Enter, Ctrl-N/P and printable prefix edits through the real
Dispatcher/`handleJEvent` path, including paired pressed/typed events,
not just direct popup commands. Assert no global command runs, no duplicate
character is inserted, prefix typing keeps the popup alive, pending key
sequences keep precedence and existing popups retain their prior behavior.
Start with no popup and invoke `completeAtPoint` through command dispatch;
assert the async result opens it in file and mapped REPL input, but not
RAW_STDIN. No test may assume a popup was installed externally.

**Notification ownership and lifecycle.** Use the existing view watcher
for eldoc and a `Buffer.Follower` for clearing eval results and invalidating
per-buffer caches on edit/undo/reload. Followers may run on a worker
thread: invalidate pending work promptly and marshal UI changes to the
EDT. Attach followers when a view consumer or command first needs them;
use the view watcher to prune registrations for buffers removed from the
buffer list, and remove all followers on extension shutdown. Add
`Editor.unregisterViewWatcher` so shutdown removes its watcher as well.

### Phase 6: polish

- **Inline eval results** as virtual text: `=> 42` at `EOL` of the
  evaluated form's last line (Calva's inline results), cleared on next
  eval or edit through the buffer follower above. Reject late results
  after a source edit using the captured text revision.
- **Comment forms**: fold `(comment ...)` by default and retain it in
  file loads. The macro ignores its body and yields nil, so loading the
  enclosing file does not evaluate those body forms. Explicit source
  evaluation of a form inside a comment remains possible.
- **Vim structural mappings** follow
  [vim-sexp](https://github.com/guns/vim-sexp) and
  [vim-sexp-mappings-for-regular-people](https://github.com/tpope/vim-sexp-mappings-for-regular-people).
  Every example below was run in nvim 0.12 against vim-sexp `b2ff453`
  and tpope's mappings, local leader `\`.
  - **Tables.** Clojure, EDN, Lisp and Scheme each get a mode Vim table,
    and live Clojure REPL code uses Clojure's. The structural rows live in
    one shared core table layered under each mode's own rows, so they are
    written once. Clojure's evaluation rows stay in Clojure's table.
  - **Opt-out.** The `vimSexpMappings` preference (default true) drops the
    rows that take over core Vim keys: `W`, `B`, `E`, `gE`, `[[`, `]]`
    and the `<`/`>` pairs below. Local-leader rows and the new text objects
    shadow nothing and stay.
  - **Opaque lines.** On comment, string and REPL-transcript lines the
    element motions fall back to the WORD motions, as `(` and `)` fall back
    to sentences.
- **Movement**:
  - `W` and `B` move to the next or previous element head, bounded by the
    enclosing form. `WW` on `a` in `(a (b c) d)` goes `a` → `(` → `d`, and
    a third `W` stays on `d`; `ww` still goes `a` → `(` → `b`.
  - `E` and `gE` move to element tails: `EE` on `a` goes `a` → `)` → `d`;
    `gE` on `d` goes to `)`.
  - `[[` and `]]` move to the previous or next top-level form head. `[[`
    on `2` in `(1 (a b))` / `(d (c d) 2)` goes to the head of the current
    top-level form, `(d`; a second `[[` goes to `(1`. The same holds when
    both forms share a line. vim-sexp's default column-zero heuristic lands
    on `(c d)` there; the reader has no such limit.
  - `[e` and `]e` select the previous or next element: `]e` on `a` in
    `(a (b c) d)` enters Visual mode with `(b c)` selected. From Visual
    mode the selection becomes that one element, and in operator-pending
    mode `d]e` on `a` gives `(a  d)`.
  - `<I` and `>I` insert at the head or tail of the enclosing form; see
    Cursor insertion.
- **Indent**:
  - Core gains Vim's `=` operator: `={motion}` and Visual `=` reindent
    the covered lines through the mode's formatter, as `indentRegion` does.
  - Core `==` indents `[count]` enclosing syntactic forms without moving
    the caret, wherever the mode defines forms. In Clojure, EDN, Lisp and
    Scheme that is the enclosing form, or the current element at top level.
    In other modes `==` indents `[count]` lines, as in Vim.
  - `=-` indents the current top-level form (normal mode only).
  - `indentRemovesExtraWhitespace` (default false) makes indenting also
    remove trailing whitespace and whitespace just inside delimiters:
    `(   foo a` → `(foo a`, `[  b  c  ]` → `[b  c]`, `c   )` → `c)`. Runs
    of spaces between elements stay, since they are usually alignment.
    Two consecutive blank lines stay; longer runs shrink to two. vim-sexp's
    `g:sexp_indent_does_clean` does the same, except that it keeps one blank
    line.
  - `indentAlignsComments` (default false) makes indenting align the
    end-of-line comments of each group in the range to one column, two
    spaces after the group's longest code line. Only lines from the group's
    first comment to its last count, as in vim-sexp, so a `defn` docstring
    above the comments does not push them out. A blank line ends a group, as
    does a line that would put the column at or past `wrapCol`; that line
    counts for neither side. vim-sexp reaches the same column for one group
    but splits by cost (shift, group count, `textwidth`), splits at gaps of
    more than seven lines, leaves one space after an uncommented line and
    rounds to even columns.
  - Both preferences apply only in modes whose lexical contexts mark every
    literal (`Mode.lexicalContextsCoverLiterals`; see the Phase 6 review
    record for the list): delimiters are the mode's bracket pairs and
    comments its line-comment syntax. Strings, character literals, regexes
    and block comments are never changed.
- **Wrapping**: `wrapParens`, `wrapBrackets` and `wrapBraces` take an
  optional argument of space-separated words. An active selection takes
  precedence; otherwise `form` wraps the enclosing form instead of the
  element. `tail` puts the caret at the new closer instead of at the head.
  `insert` consumes any selection and readies the caret for typing: at the
  head, a space follows the opener when an element follows. A Vim row's
  `thenInsert` flag enters insert mode after its command succeeds and makes
  `.` repeat the command with the typed text.
  - `<LocalLeader>i` and `<LocalLeader>I` wrap the enclosing form in `()`
    with the caret at the head or tail: on `b` in `(a b c)`, `\i` gives
    `(| (a b c))` and `\I` gives `((a b c)|)`.
  - `<LocalLeader>[`, `<LocalLeader>]`, `<LocalLeader>{` and
    `<LocalLeader>}` do the same with `[]` and `{}`.
  - `<LocalLeader>w` and `<LocalLeader>W` wrap the element in `()` with
    the caret at the head or tail: `\w` gives `(a (| b) c)` and `\W`
    gives `(a (b|) c)`.
  - `<LocalLeader>e[`, `<LocalLeader>e]`, `<LocalLeader>e{` and
    `<LocalLeader>e}` wrap the element in `[]` or `{}`.
  - All of them pass `insert` and enter insert mode. A mode whose reader
    lacks the delimiters refuses them, as the commands do.
- **Text objects**:
  - `if` and `af` take the enclosing form without or with its delimiters,
    never its surrounding whitespace: `if` on `c` of `(a (b c) d)` selects
    `b c`. On a delimiter they take that form, so `vif` on the `(` of
    `(b c)` selects `b c`; outside any form, the current element.
  - `iF` and `aF` take the top-level form: `iF` on `c` selects `a (b c) d`.
  - `is` and `as` take a string or regex literal without or with its
    quotes. j has no sentence object, so nothing is shadowed.
  - `ie` and `ae` take an element: the string or comment at the caret, the
    form when on a delimiter, a reader-prefix chain with its datum, else the
    atom. `ae` adds the whitespace a deletion should take, and repeating it
    in Visual mode extends the selection by an element.
  - `iw` and `aw` stay Vim's word objects; vim-sexp defines no `w` object.
    With Clojure's identifier characters, `viw` on `foo-bar` selects
    `foo-bar`, and on `(` just `(`.
- **Cursor insertion**: new `insertAtHead` and `insertAtTail` commands,
  bound to `<I` and `>I`, move to the head or tail of the enclosing form
  and enter insert mode. At the head, a space follows the opener when an
  element follows: on `b` in `(a b)`, `<I` gives `(| a b)` and `>I` gives
  `(a b|)`. vim-sexp's `<LocalLeader>h` and `<LocalLeader>l` are not bound:
  `\l` would shadow Conjure's `\ls` and `\lv` in Clojure buffers.
- **Structural splicing**, existing commands newly bound except the drags:
  - `<LocalLeader>@`, `spliceSexp`: `(1 (2 3) 4)` → `(1 2 3 4)`.
  - `<LocalLeader>o`, `raiseSexp form`, replaces the parent with the
    enclosing form: on `3`, `(1 (2 3) 4)` → `(2 3)`.
  - `<LocalLeader>O`, `raiseSexp`, replaces the parent with the element:
    on `2`, `(1 (2 3) 4)` → `(1 2 4)`.
  - `>f` and `<f`, new `dragSexpForward form` and `dragSexpBackward form`,
    move the enclosing form: on `2`, `>f` gives `(1 4 (2 3))` and `<f`
    gives `((2 3) 1 4)`.
  - `>e` and `<e` move the element: on `2`, `>e` gives `(1 (3 2) 4)`.
  - `>)` and `<(`, `slurpForward` and `slurpBackward`, move the named
    delimiter outward: on `2`, `>)` gives `(1 (2 3 4))`.
  - `<)` and `>(`, `barfForward` and `barfBackward`, move it inward: on
    `2`, `<)` gives `(1 (2) 3 4)` and `>(` gives `(1 2 (3) 4)`.
  - These pairs take over Vim's shift operators with the `f`, `e`, `(`,
    `)` and `I` motions in these modes.
- **`expandSelection`** replaces `lispSelectSyntax` outright: every caller
  and binding moves, and Ctrl Shift M stays in Lisp and the Lisp shell.
  - The first use selects the form at or beside the caret, and each further
    use the enclosing one. As `lispSelectSyntax` does, the selection grows
    to whole lines when the form owns them.
  - It is reader-backed in Clojure, EDN, Lisp and Scheme and live REPL code.
    In Java and other modes without a reader it works through the mode's
    bracket matching: word, bracket contents, then the bracketed group.
  - `markSexp` remains: it marks to the end of the next form and never
    grows.
- **ClojureScript**: evaluate through an explicitly selected shadow-cljs
  build on its own nREPL clone. The file suffix alone does not change
  the JVM session's dialect. A `.cljc` buffer can opt into that build.
  Loads use the saved file on disk; region and form eval use the buffer text.

**Tests.** Loading a file with a throwing expression inside
`(comment ...)` must leave that body unevaluated and send the original file text.
An explicit region eval inside the comment sends that selected source.
Check inline-result invalidation on edit, undo and reload, including a
late server response.
Choose a CLJS target for a `.cljc` buffer and verify its requests go to
that session; reject stale results after switching dialects.
Each Vim structural example above is a test, in Clojure, EDN, Lisp and
Scheme where the delimiters exist. Further cases: the opt-out removes
exactly the rows that shadow core keys; element motions fall back to WORD
motions on comment, string and transcript lines; `==` in a mode without
forms indents lines; and the indent preferences leave strings and block
comments alone in every mode. Also check `expandSelection` growth and
whole-line extension in Lisp and Java, and that each wrap, drag and
insertion edit undoes in one step.

## Core boundaries

- Modes own lexical contexts, indentation preparation, structural operations
  and async completion. Unsupported operations leave the text unchanged.
- Formatter installation owns disposal and a generation number. Buffer text
  revision advances through edit, undo and reload, independently of
  restorable `modCount`.
- Strict Backspace can retract a just-typed delimiter using the buffer's
  position and revision record. Generated pairs do not set that record.
- Protected REPL input is a buffer policy shared by all views and edit
  paths. Writes to the transcript rebase undo and redo records above live
  input, including records inside compound edits.

The Clojure nREPL client stays in its extension. It does not replace the
global language client, discover Common Lisp shells or reuse their buffers.

## Protocol references and acceptance cases

- [nREPL protocol](https://spec.nrepl.org/): unique IDs and request lifetime
  through `done`, with session output allowed afterward or without an
  ID; test interleaving, orphan routing and terminal disconnect errors.
- [nREPL operations](https://nrepl.org/nrepl/1.7/ops.html): `eval :ns`
  requires an existing namespace; test first evaluation in a fresh runtime.
- [nREPL history](https://nrepl.org/nrepl/1.3/about/history.html): built-in
  `lookup` and `completions` arrived in 0.8; test bare-server capabilities.
- [nREPL evaluator](https://raw.githubusercontent.com/nrepl/nrepl/master/src/clojure/nrepl/middleware/interruptible_eval.clj):
  an explicit namespace is temporary; confirm persistent namespace
  tracking against a real pinned server. Eval shifts user result history;
  internal namespace/dialect observations must not use user-session evals.
- [nREPL session/input implementation](https://raw.githubusercontent.com/nrepl/nrepl/master/src/clojure/nrepl/middleware/session.clj):
  handle `need-input`, stdin replies and EOF without completing the eval early.
- [nREPL bencode implementation](https://raw.githubusercontent.com/nrepl/nrepl/master/src/clojure/nrepl/bencode.clj):
  byte-length string framing; test Unicode and fragmented binary reads.
- [cider-nrepl operations](https://docs.cider.mx/cider-nrepl/nrepl-api/ops.html):
  modern namespaced operations and legacy aliases; resolve from `describe`.
- [Inspector protocol](https://docs.cider.mx/cider-nrepl/0.62/tool-authors/inspector.html):
  start through `eval` with the inspection flag, then navigate on the
  same session.
- [Clojure reader](https://clojure.org/reference/reader) and
  [multimethods](https://clojure.org/reference/multimethods): metadata,
  conditional/map prefixes, complete symbol names and `defmethod` shape.
  String literals can contain physical newlines; quote wrapping preserves
  source line breaks while escaping quotes/backslashes.
- [Rich-comment evaluation](https://calva.io/eval-tips/#current-top-level-form):
  direct children of a comment form can be virtual top-level evaluation
  targets. Adopt this as j's command policy; the analogous clojure-mode
  behavior is configurable, not a universal CIDER default.
- [Indentation style](https://guide.clojure.style/#bindings-alignment):
  binding alignment differs from body indentation; pin concrete fixtures.
- [clojure-mode indentation rules](https://raw.githubusercontent.com/clojure-emacs/clojure-mode/master/clojure-mode.el):
  distinguish core body forms from ordinary argument alignment, including
  the chosen threading-macro defaults.
- [Paredit command definitions](https://paredit.org/cgit/paredit/plain/paredit.el):
  distinguish plain/directional splicing, splitting and joining; validate
  candidate source edits independently of typed electric pairs.
- [deps.edn alias merging](https://clojure.org/reference/deps_edn#_main_opts):
  the last main-options alias wins; put the generated nREPL alias last.
- [Namespace initialization](https://clojure.org/guides/repl/navigating_namespaces):
  `in-ns` alone does not perform the core referrals of `ns`; require
  successful setup evidence, not just namespace existence.
- [Process I/O and lifecycle](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/Process.html):
  drain stdout/stderr throughout the process lifetime and manage child
  ownership rather than relying on killing one launcher process.
- [Leiningen REPL launcher](https://raw.githubusercontent.com/technomancy/leiningen/master/src/leiningen/repl.clj):
  include subprocess evaluation in cleanup acceptance cases.
- [CIDER jack-in injection](https://docs.cider.mx/cider/basics/up_and_running.html):
  inject compatible middleware through launch configuration and verify
  actual capabilities after connection.
- [shadow-cljs server/discovery](https://shadow-cljs.github.io/docs/UsersGuide.html):
  recognize its marker, foreground server lifecycle, dedicated port and
  explicit deps/Lein classpath delegation. Session evaluator switches
  require dialect revalidation; marker presence does not select a backend.
- [JDK 20 thread changes](https://inside.java/2022/11/09/quality-heads-up/):
  `Thread.stop` can no longer be assumed to terminate work. Treat runtime
  interruption as a request, and slow namespace setup as a notice rather
  than an automatic reason to discard a live connection.
- [Schema API](https://plumatic.github.io/schema/schema.core.html) and
  [mount](https://github.com/tolitius/mount): use accurate qualified form
  names rather than guessing a library from an alias.
- [Core macro API](https://clojure.github.io/clojure/clojure.core-api.html#clojure.core/comment):
  `comment` ignores its body; file loading need not strip those forms.
- [nREPL server startup and discovery](https://github.com/nrepl/nrepl/blob/master/doc/modules/ROOT/pages/usage/server.adoc):
  explicit launcher/dependencies and `.nrepl-port`; test a plain project
  without a preconfigured nREPL alias and reject stale discovery files.
- Local integration acceptance: Clojure motions and null-position syntax
  iteration work over all collection/reader forms; ABCL clients, shells,
  commands and hooks remain independent; project connections and namespace
  setup cannot cross-wire requests; link hover never waits for network
  I/O on the EDT. Verify shutdown unregisters extension notifications.

## Deferred work

### Optional features

- `clj-kondo` diagnostics on save: show findings as `BELOW` virtual text or
  in a listing, and reject results for an edited buffer. Add a closeable
  `ExtensionContext.registerAfterSaveListener(Consumer<Buffer>)` subscription
  alongside `Extensions.hooks().afterSave`. Test ABCL coexistence in both
  load orders, removal and failure isolation.
- Parinfer: consider a `ClojureMode.parinfer` preference and a Java port or
  parinfer-rust JNI binding. The two transforms infer delimiters from
  indentation or indentation from delimiters. Check their interaction with
  `newlineAndIndent`, formatter state, undo and replay before enabling them
  on every edit path.
- Additional CLJS runtimes such as piggieback, inline arglist hints and
  Cursive-style `alt+enter` actions are outside the accepted scope. A shared
  client registry or broader registration SPI needs another consumer.

### Known gaps and earlier review notes

- **Structural edits and folding:** wrap redo restores text but not the
  selection or its direction. Some wraps of prefix operands or conditional
  splices are conservatively refused; doubly nested splices and conditional
  metadata or operand-kind changes need more validation. Explicit wraps
  can scan later siblings and tokens. Clojure refuses edits over nonempty
  column selections. A map whose entries include `#_` may refuse structural
  queries. `foldAll` on a metadata prefix on its own line shows that line
  rather than the form head. Changing `foldCommentForms` does not refold
  buffers already open.
- **Lisp, Scheme and Vim:** the Lisp shell has no reader snapshot and keeps
  the core element keys. Lisp multiline-string continuation indentation,
  `do` indentation, Vim `cw` and core count edge cases predate Phase 6.
  Scheme motions do not handle all dispatch-prefixed numbers, infinities
  and complex numbers. Scheme may rebuild its form cache for pair checks
  after edits. Literal insertion skips auto-wrap at the wrap column.
- **Reader and layout:** earlier reviews recorded incomplete duplicate-key
  detection, conservative conditional cardinality, unusual tag and namespace
  spellings, and small token-text copies. Legacy `:use`, `:refer-clojure
  :only`, mixed prefix groups, qualified `cljs.core` indentation and combined
  `:refer`/`:refer-macros` need fuller modeling. Reader-level preference
  errors lack offsets. Inline-comment splits, comma trivia and inert metadata
  or high-radix counts in cljfmt configuration, and large rule tables have
  known layout, validation or cost limits. Large forms cannot restart
  parsing at arbitrary interior offsets; simultaneous cold index builds can
  duplicate work. Embedded Web-mode formatting lacks multiline carry, and
  nested non-owning formatter delegates do not forward disposal.
- **REPL and transport:** prompt-line Ex and blockwise edits can refuse
  conservatively. Replayed raw EOF can become a Vim dedent, and a rejected
  protected completion can still be recorded. Concurrent source evals can
  supersede the tracked input request. Earlier protocol reviews noted
  close/clone and stdin races, heap amplification from large frames, and
  trace entries displacing diagnostic history. Long REPL input makes repeated
  line-index lookups expensive. Add deterministic boundary and lifecycle
  coverage; the older review log in `abcb575` lists the specific harness gaps.
- **Launcher, tags and test runner:** wrapper-orphan ownership is Linux-only.
  Same-plan restarts or concurrent target saves can report stale state.
  Bare reports miss manifest-only classpath entries and can confuse heading-like
  assertion text or duplicate basenames. Returning to the same report row can
  still allow a pending jump. Earlier tag reviews noted incomplete inactive-view
  coverage, raw control characters in status, permissive stored-tag Unicode
  escapes and flattened multiline exact-tag labels.

### Feasibility study: implementing the extension in Clojure

Research date: 2026-11-13. The Clojure implementation is an alternative
under study. The Java plan and its phases, dependencies, behavior, command
names and acceptance criteria remain unchanged.

**Technically feasible, with a small Java shell.** Most extension logic could
be Clojure: reader/index construction, indentation rules, structural edit
calculations, tag extraction, nREPL routing and tooling. Keep stable Java
classes at j's inheritance and registration boundaries. A packaged experiment
confirmed this arrangement against j's actual mode, formatter and command
APIs. It did not implement the language mode or establish its performance.

Licensing could prevent distribution of this version. Core source
headers license j under GPL-2.0-or-later; the
[Clojure distribution uses EPL-1.0](https://clojure.org/community/license).
The [Eclipse EPL-1.0 FAQ, question 32](https://www.eclipse.org/legal/epl/faq/)
identifies incompatibility with GPL combinations involving linking. This needs
a qualified licensing assessment of the proposed extension and distribution,
including any applicable permissions or exceptions. Separate jars, optional
installation and AOT compilation do not by themselves establish compatibility.
Do not assume j can simply be relicensed: its existing contributors' rights
matter. The technical options below are conditional on resolving this issue;
each additional library also needs its own license review.

#### Implementation choices

| Choice | Fit and cost |
|---|---|
| Current Java plan | Preserves the dependency-free extension and current build. Requires the planned custom reader, EDN and bencode implementation. |
| Java adapters, Clojure implementation | Best technical fit for an in-process alternative. Keeps j-facing types stable, permits ordinary Clojure development, and allows selective library reuse. Adds a runtime, bootstrap/build work and mixed-language debugging. |
| Almost entirely Clojure, using generated classes | Possible through `gen-class` and AOT. Replaces much adapter source with generated superclass constructors, protected-member exposures and static entry points. More build-order and initialization machinery, with the same runtime and licensing questions. |
| Separate Clojure worker process | Keeps its runtime outside j's JVM. Useful to investigate if in-process distribution or runtime costs are unacceptable; requires an IPC protocol, cancellation, revision checks and crash recovery. Immediate lexical queries still need a local implementation or cache. Licensing implications require separate assessment. |

`reify`/`deftype` can implement Java interfaces, but cannot replace arbitrary
subclasses of `AbstractMode`, `Formatter` or `CommandInterpreterBuffer`.
`proxy` supports inheritance but supplies runtime-generated classes rather
than the stable named entry classes wanted here. `gen-class` can supply those
classes through AOT. See the official [datatype reference](https://clojure.org/reference/datatypes)
and [compilation reference](https://clojure.org/reference/compilation).

Babashka running `build.clj` is a separate build process; it does not provide
a Clojure runtime to j. Compiling extension Clojure to JVM classes also does
not eliminate the Clojure runtime dependency.

#### API boundaries and ownership

Core should continue to know only Java contracts. Clojure namespaces and
implementation types belong inside `extensions/clojure/`, with no
`clojure.lang.*` imports, Clojure protocols or runtime initialization in core.
The same applies to the Lisp and Scheme backends for shared commands: using
their existing commands must not start this extension's Clojure runtime.

| Boundary | Java responsibility | Clojure responsibility |
|---|---|---|
| Discovery | Named `Extension` and `ModeProvider` implementations, service files and `ModeDescriptor` factories | Nothing during discovery; load implementation on demand |
| File and REPL modes | Named `ClojureMode`/`EdnMode`/`ClojureReplMode` subclasses, Java override signatures and property identities | Mode policy, keyword/indent tables and delegates for language operations |
| Formatting and syntax iteration | `Formatter`/iterator adapters, j's flags/segments/context types and embedded-formatter lifetime | Shared reader transitions, spans and lexical context; pure per-line scans |
| Forms, indentation and tags | Snapshot capture, revision validation and publication through existing Java APIs | Immutable form index, alias-aware rules, motions and proposed edit spans |
| Commands and structural edits | Public static entry methods, shared capability dispatch, buffer locks, undo grouping and mutation policy | Calculate edits and validate form/token boundaries from the supplied snapshot |
| REPL | `CommandInterpreterBuffer` subclass, editable source view, prompt/display mapping and Swing integration | Input completeness and protocol state; submit/eval decisions |
| Runtime client | Java callback/stage boundary and EDT scheduling | Connections, sessions, request routing, namespace/dialect state and capability-dependent operations |

The [extension command SPI](../src/org/armedbear/j/extension/ExtensionContext.java)
accepts a `Class` with a public **static** method taking no arguments or one
`String`; it cannot register an arbitrary Clojure function. Keep Java forwarding
methods for `clj` commands. The proposed shared, unprefixed commands remain
registered once in core and dispatch through Java mode capabilities, as in the
current plan. A broader function-registration SPI is optional work, not a
prerequisite for this alternative.

Capture `Editor.currentEditor()` and the target buffer/session at command
entry. Pass explicit context into asynchronous work; looking up the current
editor later can act on a different window. A worker receives an immutable
source snapshot and monotonic revision, and returns an edit plan or result.
The Java coordinator rechecks the revision and commits edits through the
planned locking, input-policy and undo paths. Clojure's immutable values do
not make mutable `Buffer`, `Line` or `Position` objects safe to share.

Keep Java return contracts exact: primitive `int`/`char` values where required,
actual `LexicalContext[]` arrays, `Optional`, Java collections and completion
stages. A Clojure vector is not a Java array, and `nil` is not a substitute for
an explicit `NEUTRAL` context. Use type hints and reflection warnings to catch
overload/boxing mistakes. Persistent maps and records are useful internally;
do not make core callers interpret keyword-keyed maps or depend on a
child-loader-generated record class. Calls should cross the bridge once per
line, query, command or protocol event, not once per scanned character.

Stable Java class names have a behavioral benefit:
[AbstractMode](../src/org/armedbear/j/AbstractMode.java) derives preference
keys from the mode class's simple name, and `Formatter` uses that name for its
format table. Anonymous proxy names would change those identities. Java
subclasses also provide a small, explicit surface for protected formatter
helpers and REPL state; Clojure can directly construct public `LineSegment`
and `LineSegmentList` objects without reflecting into protected fields.

#### Bootstrap, packaging and classloaders

Use Clojure's supported embedding API, `clojure.java.api.Clojure` and
`clojure.lang.IFn`, to require a trusted implementation namespace and obtain
its entry functions. Do not build the bridge on `RT`, compiler internals or
evaluation of user-supplied strings. A namespace can return an implementation
of a small extension-local Java interface through `reify`; hot Java calls
then use that typed interface. See [Calling Clojure from Java](https://clojure.org/reference/java_interop#_calling_clojure_from_java).

For example, after entering the extension's classloader scope:

```java
IFn require = Clojure.var("clojure.core", "require");
require.invoke(Clojure.read("j.clojure.engine")); // trusted namespace literal
Engine engine = (Engine) Clojure.var("j.clojure.engine", "make-engine").invoke();
```

`Engine` would be an extension-local Java interface whose signatures use j/JDK
types. Its Clojure implementation can hold immutable indexes and managed
client state. There is no need to generate a class for every implementation
function. Keep namespace top-level forms free of network access, worker startup
and project loading; perform owned setup explicitly.

Three properties of the [extension loader](../src/org/armedbear/j/extension/Extensions.java)
affect packaging, startup and shutdown:

- It uses parent-first `URLClassLoader`s, one per extension directory, and
  includes all jars in that directory. Bundle one pinned Clojure runtime and
  dependency closure beside this extension, not on j's parent classpath.
  A runtime in the parent wins over the bundled copy. Separate sibling
  loaders can own separate runtimes, but their generated types and Clojure
  values must not be exchanged as a shared ABI.
- Modes register **before** `Extension.initialize`. The loader scopes the
  thread context classloader during `initialize`, but not during provider
  construction, mode factories or later callbacks. Keep discovery Java-only.
  Scope and restore the extension context loader before the first Clojure
  initialization and at callback/worker entries which may load code or
  resources. Do this in `finally`, including on the EDT. The pinned
  [Clojure 1.12.4 loader implementation](https://raw.githubusercontent.com/clojure/clojure/clojure-1.12.4/src/jvm/clojure/lang/RT.java)
  consults that context; the packaged experiment reproduced failure with the
  wrong loader. Merely finding `clojure.java.api.Clojure` is insufficient.
- Current shutdown is not a hot-unload protocol: registrations and loader
  ownership are not comprehensively reversed. Do not promise install/uninstall
  or runtime replacement without restarting j. Development namespace reload
  can be a separate, explicit facility within one existing loader.

Production bootstrap needs a single initialization state and useful error
reporting. Discovery or an unrelated file must not start the runtime. Measure
first-use latency and consider initializing on a worker when a Clojure mode is
requested, with an explicit loading state before editing becomes available.
Do not block the EDT on `require`, return invented lexical answers while
loading, or retry a broken static initializer on every keystroke.

[build.clj](../build.clj) already resolves extension-specific dependencies and
copies their jars, but currently compiles only Java and copies selected
resources. It does not package `.clj`/`.cljc`/`.edn`, compile Clojure namespaces,
or run `clojure.test`. Supporting this alternative would require:

1. An explicit Clojure dependency in the extension's `deps.edn`, pinned with
   its transitive closure. Include all source/data resources in the extension
   jar, and resolve dependencies at build/install time, never on editor startup.
2. Java interfaces/adapters compiled first, followed by either source loading
   at runtime or an extension-scoped AOT step. Keeping adapters dependent only
   on interfaces avoids a Java/generated-class compilation cycle. AOT can
   reduce source-compilation cost, but still executes namespace initialization
   and needs runtime measurements. Clean outputs and deterministic source/AOT
   packaging prevent stale generated classes from masking edits.
3. A JVM `clojure.test` runner integrated into the existing bb workflow, plus
   Java harness tests. Babashka can launch the JVM through tools.build; an
   installed Clojure CLI need not become an editor runtime prerequisite.
4. Isolation checks for `clojure/` references and implementation namespace
   resources as well as the planned Clojure Java packages. Current `check-core`
   has a hard-coded package list and only checks the resource types it names.
   Run packaged loading tests with Clojure absent from the parent test classpath;
   the ordinary flat extension test classpath cannot prove isolation.

Start with source loading for a development experiment; compare source and
selective AOT startup before choosing release packaging. If namespace reload
is desired, cache Vars rather than dereferenced function values, or explicitly
replace typed delegates when reloading. AOT direct linking can bypass Var
redefinition, so enable it only where that tradeoff is intended; see the
[direct-linking documentation](https://clojure.org/reference/compilation#directlinking).

#### Libraries help, but do not supply the editor model

**Reader and structural editing.** `clojure.core/read` and `tools.reader`
return semantic forms. They are not substitutes for an error-tolerant source
index retaining delimiters, comments, discard prefixes and partially typed
tokens. Never read or evaluate a buffer in the embedded implementation's
namespace to discover its meaning. Reader aliases and tagged literals must
remain source syntax rather than execute project readers. The distinction
between source syntax and reader values is visible in the
[Clojure reader reference](https://clojure.org/reference/reader).

`rewrite-clj` is a stronger reuse candidate: it preserves comments/whitespace
and supplies node positions. Its guide documents some tolerated invalid
syntax, but also 1-based positions and newline normalization. Work with
source nodes, not `sexpr`, which loses source information and can reject
invalid forms. See the [rewrite-clj guide](https://github.com/clj-commons/rewrite-clj/blob/main/doc/01-user-guide.adoc).
In the local probe, cached version 1.2.50 round-tripped comments, discards and
reader conditionals, but threw on `(let [x`, an unfinished string, and
`\u00e`. This is evidence against treating that version's parser as a drop-in
editor reader, not a claim about every newer version or parsing API.

Evaluate a pinned candidate against the full malformed-input corpus before
depending on it. A custom tolerant lexer/index, or an explicit tolerant layer
around library nodes, remains substantial work. Whole-buffer reparsing for
every caret motion or indentation line remains unacceptable. Preserve the
planned incremental checkpoints, batch indentation and source-view rules.
Translate offsets deliberately: j uses raw Java string offsets, display
columns differ around tabs/prompts, and external positions/newline conventions
need mapping. Include supplementary Unicode, CRLF loading and literal
multiline strings in those tests. Source extraction must preserve the user's
text, including `#_` and literal newlines, under the existing command policies.

**nREPL and EDN.** A Clojure implementation could reuse nREPL's transport and
bencode support and `clojure.edn` for the specified data formats, reducing
hand-written protocol code. Only this alternative adds those dependencies;
the Java plan remains dependency-free. Pin and test the libraries, bound
incoming data and validate the indent-spec schema. Data parsing must not
invoke project code.

The high-level [nrepl.core client](https://github.com/nrepl/nrepl/blob/master/src/clojure/nrepl/core.clj)
uses lazy, blocking response sequences and request-id/done filtering. Do not
realize these on the EDT or assume a per-request sequence handles late output.
Use one owned receive/router loop, potentially over the library transport,
with the plan's explicit request/session ownership. `need-input`, output after
`done`, disconnect completion, cancellation, bounded logs and namespace/dialect
checks still need the same handling. Test these cases against both the
fake server and real nREPL.

**Runtime separation.** The editor's implementation runtime must stay separate
from the user's project runtime. Never add project dependencies to the
extension loader, `require` project namespaces in j, or host jack-in's server
inside the editor. Remote CLJ/CLJS dialect and nREPL capability handling remain
necessary even though the client itself is written in Clojure. The editor's
own development REPL, if offered later, would be a distinct opt-in facility,
not the project connection.

#### Concurrency, latency and maintenance

Use bounded, extension-owned executors for protocol and analysis work. Java
executor callbacks do not automatically carry all Clojure dynamic bindings;
pass explicit context or deliberately capture bindings, and scope the loader
separately. Clojure documents binding conveyance for its own concurrency
facilities in the [Vars reference](https://clojure.org/reference/vars).
Avoid implicit global `future`/agent pools for extension lifecycle work.
`shutdown-agents` affects the runtime's shared pools, not just this extension's
tasks; see its [API contract](https://clojure.github.io/clojure/clojure.core-api.html#clojure.core/shutdown-agents).

Immutable indexes are useful for publishing a revision-consistent snapshot
to background taggers. An atom can hold that snapshot, but side effects inside
retryable updates are unsafe: calculate/commit buffer edits outside `swap!`.
Do not return lazy sequences that later traverse mutable lines or perform
socket reads. Dispose followers, timers, callbacks, queues and executor tasks
explicitly on the same ownership boundaries as the Java plan. A namespace
global retaining a buffer or old index defeats disposal even with weak keys
elsewhere; temporary and embedded formatters must remain index-free.

The JVM can optimize Clojure code, but boxed loops, reflective calls and a map
per character could make formatter queries expensive. Use typed primitive
loops/arrays for scans, immutable structures at index/publication boundaries,
and no prefix-array allocation for a point query. Keep the existing linear
scan/visit acceptance guards. Compare allocations and warm p50/p95 latency
for the 8,000-pair line and multi-thousand-line indentation cases, alongside
cold startup, heap and class metadata. Avoid claiming parity from language
choice alone.

Development gets convenient data inspection and function reload, but not free
hot replacement of Java classes, registrations or runtime versions. Retain
`.clj` source paths/line metadata for stack traces and report exceptions through
j's logging/UI boundary. A mixed Java/Clojure test and debugging workflow must
be maintainable by the project; macro-heavy bridges would make it harder.

#### Evidence, estimated effort and decision gates

A temporary packaged probe was built under `/tmp/j-clojure-feasibility` using
the existing `build/test` harness through
`bb /tmp/j-clojure-feasibility/run.clj`. No production source or build changes
were needed for that experiment. Four tests passed:

- A Java `ModeProvider` discovered through `ServiceLoader` created a real
  `AbstractMode` subclass without initializing its Clojure namespace. A real
  formatter then called Clojure to construct j segments; indentation returned
  a primitive result, a query returned `LexicalContext[]`, and a registered
  static command reached Clojure with the actual `Editor`. Loader scope was
  restored afterward.
- Two sibling child loaders initialized distinct Clojure API classes.
- With Clojure in the parent, both children resolved the parent's runtime.
- The child runtime failed to initialize with the application's context
  loader. Bootstrap needs the extension's loader.

The probe used cached Clojure 1.12.4, spec.alpha 0.5.238,
core.specs.alpha 0.4.74, rewrite-clj 1.2.50 and tools.reader 1.5.2. These are
experiment versions, not recommendations or claims about current releases.
The three runtime/spec jars totaled 4,870,874 bytes (about 4.65 MiB), before
reader/nREPL dependencies and JVM heap/class metadata. One observed cold
first-format/bootstrap call took 346 ms. That small, machine-specific sample
is not a benchmark; it shows why synchronous source loading on a keystroke
needs investigation. Neither AOT startup nor a complete reader, REPL,
background lifecycle or long-line performance was demonstrated.

Estimated **additional integration effort**, relative to implementing the
current plan in Java, for one engineer comfortable with both Clojure and j's
Java internals:

| Work | Rough engineer-days |
|---|---:|
| Runtime packaging, resource rules, source/AOT build and test tasks | 3–5 |
| Stable adapters, lazy bootstrap, loader scope and lifecycle/error handling | 3–5 |
| Packaged integration tests, performance checks and mixed-language diagnostics | 3–5 |
| Library suitability experiments and malformed-input/protocol acceptance | 2–4 |
| Total before feature implementation savings | 11–19 (roughly 2–4 weeks) |

These are engineering estimates, not measured delivery times; they exclude
licensing resolution and unknown API changes. The probe reduces feasibility
uncertainty, but is not production-ready bootstrap code. Clojure may repay
some overhead through EDN/nREPL reuse and simpler data-driven rules; it does
not remove the custom tolerant index, structural correctness, UI integration
or protocol state machines. None of the seventeen listed core integration
requirements disappears; Java editor changes still need implementation and
regression coverage. There is insufficient evidence to promise an overall
schedule reduction for the full six-phase feature set.

Before adopting the alternative, resolve distribution compatibility, then
compare one complete file-editing slice against the Java baseline: packaged
mode loading, malformed reader input, indentation, one structural edit and
undo/replay. Add a real nREPL connection with raw stdin and disconnect handling;
measure startup and input-path performance; test failure/disposal and a
distribution with no Clojure installed in the parent. Keep existing Lisp,
Scheme, ABCL and Markdown-fence acceptance cases. Only then decide whether
the library and development benefits justify the added runtime and build
ownership. These are research decision gates, not new implementation phases.
