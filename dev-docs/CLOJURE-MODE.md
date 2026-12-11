# Clojure mode: plan

A Clojure language mode for j, as an extension: `extensions/clojure/`,
following the scheme extension's shape for the mode and the abcl extension's
shape for the runtime client. Lisp's editing machinery stays in core where it
belongs; everything Clojure-specific lives in the extension, and the nREPL
client is the piece j does not have and everything else hangs off.

**Electric pairs** (`ELECTRIC-PAIRS.md`) provide typed-delimiter behavior
in core. Reader-based structural commands enforce their own invariants
and can proceed independently. See Phase 0 and the dependency table.

## Phase progress

Delivery follows this table rather than the original phase numbers. A
phase is complete only when its acceptance checks and two independent,
antagonistic code reviews have finished. Fix P1/P2 findings before closing
the phase; record and report remaining P3 findings explicitly.

Across all slices, comments are part of acceptance: keep only concise comments
that explain a non-obvious reason, invariant or tradeoff. Remove comments that
merely narrate the code, restate names or duplicate nearby documentation.

| Order | Phase | Progress | Evidence / remaining work |
|---|---|---|---|
| 1 | 5a — shared completion and initial Java provider | Accepted; two independent reviews complete | Async API/popup, explicit trigger, cancellation, revision checks, Java keywords/buffer identifiers, Unicode prefixes and deterministic replay. Review repairs cover ordinary-quote state and text-cache invalidation; both have regression coverage. |
| 2 | 1 — Clojure/EDN modes, reader, motions, indentation and tags | Accepted — slices 1–5 and final phase-level pair complete | 1,357 Clojure/EDN, 163 affected core, 66 Scheme and 17 ABCL tests pass; 1,231 core classes are isolated. Actual editor/fence, runtime isolation, lifecycle and 5,000-line checks pass. The current full-core prerequisite timed out at 300 seconds; the earlier 3,321-test core result and current targeted checks remain recorded below. |
| 3 | 3 — nREPL client and REPL buffer | Accepted — slices 1–4 and phase-level pair complete | Protected interactive REPL input, reader-backed matching, raw stdin and tooling-input cancellation, exact region/defn/last-form/file selection with captured context, the per-session dialect classification/invalidation gate and verify/declaration commands. The phase-level pair found ten P2 gaps (out-of-project directory association, unknown-namespace prompt, tracing preferences, REPL region indent and Vim `o`, Enter matrix and menu item, ABCL coexistence tests, transcript-flag/undo/history matrices, multi-project isolation); all repaired and re-reviewed. The extension suite passes 1,677/1,677 and core 3,322/3,322. |
| 4 | 4a — namespace awareness and explicit initialization | Accepted — slices 1–4 and phase-level review complete | Pinned real nREPL verifies bootstrap, scoped eval, persistent switching, stdin/EOF and late output. Phase review also repaired namespace capture, load evidence, foreground interrupt selection and reconnect routing. |
| 5 | 5b — Clojure completion, eldoc, docs and navigation | Accepted — slices 1–5 and phase-level pair complete | Ctrl Space completes qualified members with fuzzy matching and candidate previews, opt-in completion as you type, Vim `K` looks up docs, pausing in a call shows its signature, and Alt `.`/`gd`/Ctrl+click go to a var's definition (jar sources open read-only). Macroexpand-1/Macroexpand show an expansion read-only without evaluating it; Inspect Region and Inspect Last Result open CIDER's inspector on the user session, navigable with Enter, Backspace and `n`/`p`. |
| Independent | 0 — shared electric pairs | Existing core implementation | Tracked separately in `ELECTRIC-PAIRS.md`; Clojure integration remains 1p. |
| 6 | 1p — Clojure typed-pair integration | Accepted — three review rounds complete | Clojure, EDN and live REPL code pair after any symbol or reader prefix, as paredit/smartparens do, with character literals, real-delimiter deletion/type-over/Enter and reader-validated wrapping; `electricPairs.openLine` defaults false in all three modes, each with its own key. Transcript, prompt and raw stdin never pair. |
| 7 | 4b — jack-in, reload and test runner | Accepted — slices 1–4 and phase-level review complete | Clojure evaluation keys in both edit modes, owned nREPL launch/restart, CIDER reload, and current-test/namespace/project runs with failure navigation. Scoped JVM, CIDER and Babashka verification and remaining review notes are recorded below. |
| 8 | 2 — structural editing | Accepted — two independent reviews complete | Shared form transformations, Vim form motions, strict deletion and literal repair in Clojure, EDN, Lisp and Scheme files and live Clojure REPL code. 1,085 focused tests, 25 guide examples, and editor drives in Clojure, Lisp and Scheme pass. Remaining P3: redoing a wrap restores its text but not its selection. |
| 9 | 6 — polish | Accepted — three independent reviews complete | Vim structural keys and text objects, form-aware indentation and cleanup, structural commands, `expandSelection`, Scheme indentation, quoted insert, inline eval results, comment folding, and ClojureScript through shadow-cljs. The third review fixed wrong-text paths in Vim and structural editing, unsafe cleanup inside literals, and ClojureScript error reporting. Optional clj-kondo diagnostics and Parinfer remain deferred. |

### Review record

- **Phase 6 — accepted:** commits `509e067` (plan),
  `31cb3ee` (Vim structural keys, motions, text objects, indentation,
  Scheme indentation), `b62c517` (inline results, comment folds) and
  `1ee9b45` (ClojureScript). Focused checks after the last edit: core vim,
  fold, doc and Lisp structural tests (1,103 + 44 + 28), Clojure focused
  suites (476 + 131 + 78), Scheme 173, `bb check-core` clean, and
  `RealShadowCljsTest` against shadow-cljs 3.6 with a node runtime.
  Follow-ups before review: `9ce1173` (comment alignment spans),
  `642f242` (odd-map brace wraps under `insert`), `b77ae57`/`d6a7a68`
  (`\l`/`\h` removed), `cbbe5d9` (caret on an opener targets that form),
  `c6eee7e` (quoted insert).
  - Independent review in four parts (structural edits, Vim layer,
    indentation and folds, runtime and quoted insert); fixes in `5ccc144`,
    `fb6e128`, `8d2daeb` and `5ffa410`. P1s: Lisp/Scheme element drags on
    an opener threw; the Java/Lisp-shell `expandSelection` bracket
    fallback selected wrong ranges; Lisp/Scheme `form` wraps of a
    selection skipped the selection check; `.` after a repeated
    `thenInsert` row did nothing; Scheme indentation rewrote multi-line
    strings and `#| |#` comments, including line paste. Main P2s: Clojure
    visual wraps ignored head/tail and `form` wraps ignored a prefixed or
    dispatch form; `expandSelection` on an opener or after a closer took
    the parent; Clojure refused top-level drags; a drag on a discard moved
    another element; Vim structural rows did not count for `.`; a refused
    Visual wrap kept the selection; `ae` and `==` misbehaved at the REPL
    prompt; Scheme ignored `[ ]` lists; full-line block comments moved the
    alignment column; quoted insert wrote into read-only buffers, bypassed
    Vim under Alt Q, and was cancelled by AltGr and dead keys. P3s fixed
    too: replaced CLJS sessions are closed, a result discarded after a
    dialect switch no longer reaches the REPL, `foldAll` folds `#_` forms,
    the Lisp shell keeps core `<`/`>`/`=`, and the docs now cover `=-`
    under the opt-out, line joining, and the Vim keys for drags and
    insertion. After the fixes: core focused tests 1,287, Clojure 2,076,
    Scheme 203, `RealShadowCljsTest` and `bb check-core` pass.
  - Second independent review, same four parts, over the whole phase;
    fixes in `dd1c873`, `432a121`, `e7416ae` and `ae36aa7`. P1s: an
    element drag could join the swapped elements (`(a@b)` to `(@ba)`),
    threw with no datum, and moved a live element from a discard in a
    prefix chain; an `insert` wrap left its selection to be typed over;
    Clojure checked a wrap before adding head space (a duplicate map key
    got through); a top-level metadata map was not the target;
    argument-taking commands edited the current editor, not the given one;
    a refused `.` of a wrap ran the recorded insert text as Normal-mode
    keys; `d]e` beside an unclosed form deleted to the end of the file;
    `V]ed` deleted the line; a blockwise wrap took whole lines; `E` stopped
    inside a surrogate pair; the indent cleanup changed JavaScript template
    strings and regexes and Perl regexes. Main P2s: `expandSelection` could
    drop part of a selection, misread `;` in Java, stalled on a
    one-character Visual selection, and split `#_` from its form; counted
    Vim edits took several undo steps; a refused `=-` lost the last change;
    Vim quoted insert lost AltGr characters, ignored Tab and survived a
    click; the cleanup ignored the mode's bracket pairs (XML and HTML text
    changed). The indent preferences now run only in Java, Python, Lisp,
    Clojure, EDN and Scheme, whose lexical contexts cover every literal. A
    `.cljc` load answered after a dialect switch is discarded like an eval.
    After the fixes: core focused tests 1,325, Clojure 2,063, Scheme 220,
    `RealShadowCljsTest` and `bb check-core` pass.
  - Out of scope, noted by the review: Lisp `=` reindents the continuation
    lines of multi-line strings (Lisp has no preserve scope; predates the
    phase); `foldAll` on `^{:doc …}` then `(defn …)` shows only the
    metadata line.
  - Third independent review over the whole phase. GPT-6.2 Astra started the
    review; Claude Opus finished after the runtime fell back on a Codex
    usage limit. Fixes: `569dd72` (Vim), `3ecdc97` (structural edits),
    `e8f18ef` (ClojureScript runtime), and `638f650` (indentation).
    Text objects no longer take an unrelated newline after `$` or overflow
    on large counts. Structural drags preserve token boundaries beside
    discards, comments and escaped delimiters; non-insert wraps retain their
    selections, and expanding a selection considers a form at its start.
    Vim quote prefixes agree on non-character keys. Shadow-cljs replies
    with stderr but no value are errors; queued `.cljc` requests do not go
    out on a route the buffer has left.
  - The indent preferences now apply in Java, Lisp files, Clojure files and
    REPL input, EDN and Scheme. The Lisp shell lacks cross-line lexical
    contexts, and Python does not recognize nested quotes in modern
    f-strings, so neither opts in. Lisp and Scheme recognize bar symbols;
    Lisp also carries nested block-comment depth across lines.
  - Third-review verification: 1,399 core, 676 Clojure and 218 Scheme tests
    passed (four assumption aborts, no failures); `RealShadowCljsTest`,
    `bb check-core` and `bb command-summaries` passed. Pre-existing Vim `cw`
    and core count edge cases, and Lisp `do` indentation, were out of scope.
  - Choices that differ from vim-sexp: comments are not elements; `vie`
    on `^` takes the metadata with its datum; repeated Visual `ae` extends;
    `dif` on `()` and `dis` on `""` change nothing.
  - Shadow-cljs 3.6 has no `ctx` field or `cljs-eval` op; a cloned
    session is switched with `shadow.cljs.devtools.api/nrepl-select`.
  - Recorded gaps: the Lisp shell has no reader snapshot, so its element
    keys and text objects keep their core meaning; a Clojure map holding
    `#_x` reads as having odd entries, so structural queries refuse inside
    it; changing `foldCommentForms` does not re-fold open buffers.

- **5a — accepted:** both independent reviews are complete. Repaired
  Java snapshot scanning so unfinished ordinary quotes reset at the next
  line, while block comments/text blocks retain their state. Repaired
  lost text-cache invalidation with revision-tagged cached snapshots.
  The Java completion and concurrent text-cache regression tests cover
  both findings; the later complete core run passed 3,317/3,317.
  Actual-editor smoke showed `return` for `ret` with Ctrl-Space; Tab
  accepted it and undo restored `ret`.
- **Phase 1, slice 1** (tolerant reader and core prerequisites). Numeric,
  escape and metadata rules are checked against Clojure 1.12.5's reader.
  - Round 1: `formAt` scanned siblings linearly against its contract;
    a "linearity" test asserted an invariant that always holds. Fixed with
    a max-end segment tree and operation-count scaling tests. Also fixed:
    metadata attached to its descriptor rather than its target, quadratic
    discard rescans, mutable token prefix lists, surrogate-pair character
    width, and descriptor forms leaking into motion targets.
  - Round 2: late mutable form attachment, a racy lookup diagnostic on the
    published index, recursive traversal overflowing on deep nesting, and
    closer-terminated prefixes or a bounded lone `#` reported as incomplete
    input. Fixed: final-only construction, call-local instrumentation,
    explicit-stack traversal, bounded errors marked invalid.
  - Round 3: nested metadata lost outer state (`^^String {} y`), outer
    carets were attributed to inner targets with quadratic prefix copies,
    invalid dispatches let discards steal later forms, prefixes accepted
    any operand type, bad string escapes and bounded character prefixes
    passed, open maps were flagged odd, standard numeric literals (`0x1F`,
    `2r101`, `42N`, `1.0M`) were symbols, and a test leaked a mode into the
    global registry. All fixed. Integration review then found `.5` read as
    a number and invalid digit-led tokens (`08`, `1/2N`) read as symbols;
    both now match Clojure (symbol and invalid number respectively).
  - Round 4: quadratic finalization of unclosed metadata descriptors that
    the operation counter hid; discards consumed as prefix operands
    (`^:private #_x y` decorated `x`); truncated string escapes split the
    token; repairable EOF numerics (`1e`, `0x`) reported invalid; `\u`/`\o`
    misread as radix escapes; surrogate `\uD800` accepted; regex, tag,
    namespaced-map, symbol-slash and reader-conditional clause grammar
    unvalidated; nested `#()` accepted; comparison sorts in the index
    build. Independent index repair is now accepted: stable offset counting
    replaces comparison sorts, constructor work is counted, and all three
    focused regressions pass. API smoke found the expected nested form and
    backward target; doubling the fixture grew work 110,103 → 220,199.
    Parser repairs from round 4 were then completed: immutable pending
    chains settled per frame, discard-transparent prefixes and the grammar
    validators. Focused tests 209/209; `"^{".repeat(n)` parses in linear
    wall time and 200,000-deep inputs parse on the default stack.
  - Round 5: a 218,400-source chain corpus and 300,000 random tiling cases
    agreed with Clojure except: `\"`, `\;` and `\ ` were treated as bare
    backslashes, so `(= c \") …` swallowed the rest of the buffer (P1);
    token runs ignored terminating macro characters (`a@b`, `1'x`);
    discarded subtrees skipped parity checks; a `#?@` splice was counted
    as one map entry; descriptors reached through a prefix leaked into
    motion; namespaced-map and conditional constructs lost their value
    kind; and babashka `#!` shebang lines and legacy `#^` metadata were
    rejected. These findings are repaired; focused suite 233/233 and the
    full core/extension run passed.
  - Round 6: Unicode whitespace, short octal string escape termination,
    reserved `:else`/`:none` conditional features and quadratic regex
    compiler setup. Fixed; focused suite 237/237. Syntax-only regex
    validation prepends an anchor, rejecting leading quantifiers first,
    to prevent search optimization even under inline `(?-i)` flags.
    Smoke: 100k/200k inline-case-sensitive regex bodies took 4.3/4.1 ms,
    versus 1,928/6,382 ms before the final repair. Boundary/error-recovery
    and character-literal smoke paths returned the expected forms.
    Slice 1 is accepted; the full phase remains in progress.
  - Reference-check corrections: `#?()` is valid empty conditional syntax;
    octal character escapes accept one to three digits (`\o7`, `\o77`,
    `\o377`), not exactly three. Conditional clauses are checked statically
    across all dialects rather than accepting malformed tails skipped by
    the JVM reader after a matching feature.
  - Accepted P3: duplicate-key detection is not implemented; unusual tag
    names read through discarded/metadata/empty-conditional forms and
    namespace names read through comments/discards remain unsupported.
    Conditional splice cardinality beneath outer prefixes and empty
    conditional cardinality are conservative, dialect-independent
    approximations. Tagged-literal result types are unknown without a
    runtime; no tagged reader is executed. NEL in qualified-symbol
    namespaces is not rejected. Maximum int argument indices are indexed
    without reproducing the runtime reader's enormous argument expansion.
    Remaining small token-classification substring copies are recorded.
- **Phase 1, slice 2 — accepted:** core formatter installation is
  centralized behind a private field, monotonic generation and owning
  setter. Buffer/subclass disposal, comparison wrappers, Markdown fence
  caches and detached style-formatters release their resources. Relinking
  recreates the mode formatter or a remembered custom-constructor factory.
  Early lifecycle audit found two P2s: late loaders dereferenced a disposed
  buffer's null formatter, and relink lost custom formatting. Nullable local
  captures and remembered factories fix both; independent re-review found
  no remaining blocker in those repairs. Lifecycle/Markdown/compare checks:
  64/64 passing; the complete core suite passes 3,317/3,317. API smoke
  observed one release per old/current owner,
  detached old followers, generation advancement and a freshly constructed
  custom formatter after relink, with text retained.
  Accepted P3: a custom factory returning null does not replace the previous
  revival factory. Nested non-resource-owning HTML/message/log delegates
  do not yet forward disposal.
  Installed Clojure mode, carried-state formatter, null-safe syntax iterator
  and lazy incremental provider are implemented; 298/298 Clojure checks pass.
  Real-editor smoke verified mode selection, highlighting, typing and undo.
  An API smoke indexed 5,000 definitions in 26 chunks, then reparsed 147
  characters in one chunk after a near-end edit while sharing the other 25.
  It also observed revision/generation rejection, provider closure and a
  fresh current provider after relink.
  - Round 1 (two independent reviewers): fixed stale dispatch lookahead
    across checkpoints, compare-wrapper parsing/context, dependent-line
    repaint and pre-idle frame loss, and unintended EDN registration.
    Nine failing-before regressions now pass. Parser-ownership checks
    permit installed wrappers but keep detached formatters from clearing
    the installed owner's dirty state.
  - Other repairs: saturate semantic counts for convergence; clear the
    provider base on reload; remove an unused lexical constructor argument
    and unused keyword resource.
  - Accepted P3: neutral top-level checkpoints can reparse a whole large
    single form. They do not provide arbitrary interior-form restart.
  - Round 2 (two fresh reviewers): no new reader P1/P2. A latent parser
    lock inversion was reproduced with a queued writer/refresh regression
    and repaired by acquiring the buffer read lock before the formatter
    monitor. Capture generation before checking parser ownership, and
    recheck installed identity at publication. The 298-check suite passes.
    Lifecycle/Markdown/compare checks remain 64/64 passing; real-editor
    screenshots show a dependent definition face becoming plain text after
    changing `def` to `deff`, then undoing the edit.
  - Accepted P3: duplicate simultaneous index builds are not single-flight;
    an interrupted uncached caller can receive no index. Before indentation
    is enabled, splitting a line can briefly reuse stale preceding-line
    highlighting until idle parsing. Invalid reader prefixes retain the
    prefix face; reader diagnostics remain in the index.
  - Round 3 (two fresh reviewers): both verdicts correct, no P1/P2.
    Isolated accepted-tree retest: 3,317 core and 370 extension tests passed.
    A real compare-buffer API
    smoke observed STRING context and string faces on multiline docstring
    and regex continuations on both sides, with literal parentheses masked.
  - Accepted P3: a Clojure formatter installed in a Web-mode source view
    does not carry multiline state. Slice 3 now guards metadata's ownership
    check and dirty-flag update with the formatter commit mutex.
  - The first-slash correction for curated head faces in multi-slash symbols
    is integrated in slice 3.
    `ExtensionLoadingTest` is not standalone-isolated: mail setup needs
    startup-initialized directories. The standard full-suite entry point
    and actual editor startup both pass.
- **Phase 1, slice 3 — accepted:** reader-backed indentation, namespace
  resolution, EDN preferences, tagging and full-token identifiers are complete.
  - Line/region/Enter/paste share a private indentation layout. Published indexes
    remain immutable; formatter/index/tag publication uses the ownership commit
    guard, and parser flags use independent volatile storage.
  - Runtime repair: whitespace-only indentation and Enter edits now advance text
    revisions and invalidate cached text. Generic indentation/revision/selection
    checks pass 15/15, including endpoint preservation and undo.
  - Integrated Clojure checks pass 658/658; other extensions pass 72/72.
    Repairs include the ordinary Tab binding, `as->` shadowing, first-slash
    canonical names, explicit refers over core exclusions, sticky import
    ambiguity and conditional namespace selection. EDN accepts bare `%` symbols.
  - Actual core-loop smoke changed all 5,000 body lines: 90,007 layout token
    visits, 115,008 character visits, 30,005 reader characters, no abort.
    Tagging observed metadata-opening offsets, source-order conditional branches
    and distinct multimethod dispatch labels with a shared lookup name.
  - Real-editor smoke passed preference-loaded alias indentation (column 15),
    Enter/undo (column 3), local definition navigation and the tag-list dialog.
    Visual retest confirms distinct multimethod sidebar labels.
  - Project tags now use a mode-owned factory and escaped physical records.
    The API smoke round-trips a dotted namespace and two multiline dispatch
    maps with identical first header lines to their distinct source positions.
    Actual editor `makeTagFile`, namespace navigation, second-dispatch selection
    and both qualified-multifn/exact-label picker queries pass. Visual inspection
    confirms the selected source destinations and distinct sidebar labels.
  - Handwritten `.clj`/`.cljs`/`.cljc` and all-token goldens pass. Delegated
    tagging/identifier and data/schema/reload edge checks are integrated.
  - Round 1 (two independent antagonistic reviewers): fixed four P2 findings.
    Reload retires cached source under its write lock before parser/follower
    callbacks; Java qualification no longer hides dotted multifn names, while
    exact dispatch labels still match; unknown `with` spellings use normal
    alignment unless they begin `with-`; expression lookup scans the line once.
    The runtime smoke now rejects stale reload publication, resolves both picker
    query forms to the real metadata-prefixed opener, and rejects literal fragments
    on 50,000-character comment/string/regex lines (under 3 ms in this run).
  - Small P3 repairs cover bounded first-slash scans, dirty lexical flags in
    direct lookup callers, control-character labels, redundant test comments
    and production entry points used only by tests.
  - Recorded P3: static namespace facts do not yet model legacy `:use`,
    `:refer-clojure :only`, or mixed bare/vector prefix-libspec groups; explicitly
    qualified `cljs.core` heads lack built-in rules. Reader-level EDN errors lack
    a source offset (schema/read failures still report their path and cause).
    Short status-bar context retains raw control characters. Directory-string
    matching now has a real builder/manager/API smoke for dotted namespace,
    raw multifn and exact-label queries, but no permanent direct regression.
  - Round-3 core P3s: stored-tag `\u` decoding permits non-ASCII hex digits;
    legacy exact-tag completions can flatten multiline dispatch labels.
    Duplicate `TagFileManager` imports are behavior-neutral and left intact
    because their provenance was not established.
  - Follow-up P3: when one ClojureScript libspec contains both `:refer` and
    `:refer-macros` vectors, only the last vector supplies canonical names.
    Preferences for names dropped from the earlier vector can be missed.
  - Round 2 (two fresh independent reviewers): fixed three P2 findings.
    Non-discarded TAG tokens are rejected before schema decoding/hashing;
    12,000-prefix discarded subtrees remain ignored. Tagged payloads retain
    code profiles rather than inheriting quote semantics. Ctrl-T uses cached
    escaped presentation without changing raw identity or fuzzy-match text;
    shifted highlights are disabled. Removed the dead source-forms reference
    and covered unknown/truncated stored-record escapes.
  - Runtime proof: all deep-tag schema probes fail normally; `#js` function
    bodies use +2. Invalid preference startup still loads Clojure mode.
    Actual local/global picker rows show escaped controls and navigate to their
    real destinations; Java retains its short labels. Visual checks pass.
    A Clojure 1.12.5 identity data-reader oracle confirms tags do not imply quote.
  - Initial round 3: the core reviewer reports correct, no P1/P2. The two real
    language P2s are repaired: `cljs.test` has test-form profiles, and
    `:refer :all` retains spelling-based layouts without guessing canonical
    ownership. Binding profiles follow that fallback too: three `let`/`fn`
    shadowing regressions fail before the repair and pass afterward.
    All 658 Clojure checks pass. API probes give body indentation 2 for both
    test namespaces and refer-all core forms; canonical ownership remains null.
  - The reported expansion P1 was disproved: `Position.getIdentifier(Mode)`
    returns a raw substring, not nullable mode-adapter output. Frozen CLI and
    actual Alt-/ followed by undo pass; generic expansion is unchanged.
  - Final clean-archive `bb test-extensions` passed 3,319 core and 730 extension
    tests (658 Clojure, 72 others). `bb check-core` found 1,206 core classes
    and no extension code. The all-5,000-lines-changing, tagged-schema/function
    body, refer-all/test-form and directory-query API smokes also pass.
    Native Tab gives two spaces in the `.cljs` test body and four in the nested
    refer-all test body; both screenshots are visually checked.
  - The fresh core and language follow-up reviewers both report correct,
    with zero unresolved P1/P2. The combined-refer P3 is recorded above.
    Removed the flagged redundant sidebar-test comment and implied inequality
    assertion; the two exact-label assertions remain. All 658 affected checks
    pass again after that cleanup.
  - Slice 3 passed its three paired rounds and fresh follow-up pair.
    Slice 4 has not started; Phase 1 remains in progress.
- **Sidebar feedback follow-up — accepted:** group definitions under their
  nearest preceding namespace and distinguish functions, variables and types
  with existing icons. Private badges use declaration metadata without
  evaluation; computed privacy remains unknown. Keep electric pairs disabled
  until Phase 1p. The mode-switch regression reproduced a cached hierarchy
  callback from the previous mode; cache invalidation now passes both switch
  directions. Explicit Clojure tag-file eligibility preserves variables after
  semantic kind classification. All 703 Clojure checks pass, including actual
  source-to-tree and privacy-precedence tests. Native clicks reach private
  functions, private variables, public overrides and a second namespace;
  visual inspection confirms nested groups, distinct icons and private badges.
  - Initial clean-archive checks pass core 3,319, Clojure 696 and other
    extensions 72; 1,206 core classes are isolated.
  - Round 1: both reviewers report correct, zero unresolved P1/P2. The
    alleged stale-tag P2 was withdrawn: formatter installation already clears
    tags. The mode-switch regression now exercises lazy sidebar retagging
    without manually invoking the new tagger.
  - Fixed the verified P3 for `defmethod` name metadata: it refers to an
    existing Var and does not declare private visibility. A Clojure 1.12.5
    oracle and the added regression agree. The compare-cache concern was
    disproved by its relayout-to-`empty` view invalidation path.
  - Recorded P3 coverage gap: mode-switch regression covers the active view;
    inactive editors' cached-view clearing lacks a dedicated end-to-end case.
    Computed privacy is deliberately unknown and never evaluated.
  - Round 2: both reviewers report correct, zero P1/P2. Fixed two verified
    P3 boundaries before the final pair: JVM-only type declarations cannot
    declare Var privacy, while protocols can; metadata-map reader conditionals
    make key/value pairing unknown. Five added regressions match a Clojure
    1.12.5 oracle. Native inspection confirms no private badges on classes,
    computed privacy or conditional-map entries, and a badge on the private
    protocol.
  - Round 3: both reviewers report correct, zero unresolved P1/P2. Fixed
    its conditional-metadata-descriptor P3: unknown outer metadata must not
    inherit an inner private flag. The regression and Clojure oracle agree.
    Removed the redundant `lastView` reset: cloned views do not retain sidebar
    widgets. Editor-owned cached views still reset without changing positions.
  - Final clean-candidate checks pass all 703 Clojure tests and isolate 1,206
    core classes. Full clean core/other-extension suites pass 3,319/72; the
    final Clojure rerun covers the reviewed privacy guards and mode-switch
    cleanup. Native smoke and visual checks pass for all privacy boundaries,
    including the conditional descriptor. Remaining P3 coverage is recorded above.
- **Slice 3 cljfmt configuration follow-up — accepted:** replace the custom
  versioned schema and semantic indentation dispatch; do not retain an adapter.
  Implementation is split between the immutable configuration/matcher and the
  native layout evaluator under one shared contract.
  - Configuration/matcher and native application are implemented. All 749
    Clojure checks pass, including 87 pinned cljfmt conformance cases. The
    isolated parser smoke rejected hostile prefix chains. Full candidate checks
    pass core 3,319 and other extensions 72; core isolation checks 1,226 classes.
    The initial oracle's harness-added trailing-LF mismatch is repaired.
  - Round 1: one P2 identified cljfmt's `:legacy/merge-indents?` conversion.
    Implemented that conversion, raw-discard anchor/index distinctions, cursive
    set heads, single-line string heads and list-form refers. Cached selector
    results by head to avoid repeated regex matching; updated stale file-map
    wording.
  - Round 2: both reviewers report correct, zero unresolved P1/P2. Strengthened
    the alias regression by removing an earlier winning rule that masked a bad
    literal match; all 732 Clojure checks still pass. The regex-stack-overflow
    concern is disproved on the target JDK: 50,000 nested groups become the
    existing invalid-pattern diagnostic, not an escaping listener error.
  - Round 3: both reviewers report correct, zero unresolved P1/P2. Added two
    oracle cases that distinguish textual-key priority for overlapping regex
    and vector selectors; the final 734-check Clojure run passes.
  - Recorded P3 boundaries: commas before a BLOCK body or comment line follow
    native reader-whitespace semantics; leading trivia can change upstream's
    raw anchor/head style. Oracle/native probes confirm these rare layouts.
    Native validation rejects malformed legacy extras even when conversion
    would overwrite them. Large rule tables increase the per-form scan factor
    despite cached matching. Cost counters cover rows/anchors, not model
    preparation; source review and the command smoke cover that remaining gap.
    Splitting an inline comment with Enter can leave its new line at column 0;
    default comment preservation also prevents automatic repair by Tab/region.
    Actual command probes confirm this; manual whitespace editing remains.
    Inert descriptor validation can over-accept auto-resolved keywords and
    namespaced-map key collisions; quoted descriptors remain unsupported even
    though upstream treats the quote as a symbol character. Inert tag payloads
    are not compiled as selectors. High-radix counts ending in digit `N` are
    misread as a BigInt suffix (`36R1N` becomes 1 rather than 59). Oracle/native
    probes confirm the keyword, collision, quote and radix boundaries.
  - Acceptance round 1: both reviewers report correct, zero unresolved P1/P2.
    The conformance harness now validates every fixture configuration before
    preference reload, preventing last-valid/default fallback from masking a
    rejected positive case. All 734 checks pass; the real project's
    formatting-only configuration also loads.
  - Acceptance round 2: one reviewer accepted; the other found a P2 rejecting
    valid inert metadata such as legacy `^:replace`. Six oracle regressions
    fail before and pass after the scoped metadata decoder/radix repair.
    Configuration validates metadata descriptor/target types and nested data;
    ordinary EDN decoding stays strict. All 749 checks pass, including malformed
    metadata, executable descriptors, duplicate keys and hostile nesting.
    A 2,000-prefix metadata probe also passes. Documented deterministic regex
    overrides and namespace-scan extensions; added one blank-row WHY comment.
  - Acceptance round 3: both independent reviewers accept, zero unresolved
    P1/P2. All three paired implementation and three paired acceptance rounds
    are complete; remaining P3s are recorded above. The repaired full candidate
    passes core 3,319, Clojure 749 and other extensions 72; core isolation checks
    1,226 classes with no extension code.
  - Repaired native editor region, Enter, Tab and saved-preferences reload pass
    exact text and screenshot checks with metadata and uppercase-radix config.
    A 5,000-changing-line command smoke passes with 90,007 token visits,
    115,008 character visits, 30,005 reader characters, 226 ms elapsed and no
    abort; its published pre-edit snapshot stays immutable.
  - Acceptance: `:indents` replaces defaults; `:extra-indents` adds or overrides
    them. Support symbol, `#re` and namespace/name-vector selectors; ordered
    multi-rules, `:inner` depth/argument restrictions, `:block` line-boundary
    behavior and explicit `:default`.
  - Acceptance: current namespace, parsed aliases/refers and explicit
    `:alias-map`/`:refer-map` follow cljfmt precedence. Matching is spelling-based,
    not runtime or lexical binding analysis.
  - Acceptance: keep explicit preference-path loading and last-valid reload;
    reject the retired schema and malformed/unsafe data. No project discovery,
    code execution, runtime dependency or configuration I/O while indenting.
  - Acceptance: preserve immutable incremental indexes, command-local live
    anchors, incomplete-source behavior, literal bytes, dedicated closers and
    effective linear cost on 5,000 changing lines. Honor indentation enablement
    and cljfmt argument-indentation options without enabling whitespace reflow.
  - Acceptance: exercise a pinned cljfmt oracle, actual editor Tab/region/Enter
    and preference reload, plus existing lifecycle, isolation and regression
    suites. Migrate every old-schema caller, fixture and active document.
  - Each delivered implementation step and final acceptance require three
    paired antagonistic review rounds. Fix P1/P2 findings; record remaining P3s.
    Comments remain subject to the concise WHY/invariant rule above. Commit the
    accepted follow-up before starting slices 4–5; Phase 1 stays in progress.
- **Mode documentation follow-up — accepted:** extract the Clojure guide to
  `doc/mode-clojure.html`. Existing Lisp, Markdown and XML guides use
  `doc/mode-<language>.html`; retain the generic Modes overview, keyboard edit
  modes and the unrelated Lisp/Java interoperability topic.
  - Acceptance: preserve all language-topic content and anchors; update overview,
    contents and inbound links without compatibility stubs. Short descriptions
    remain in the overview until they warrant a dedicated topic.
  - Acceptance: verify actual rendered navigation, local targets and distribution
    inclusion. Complete three paired antagonistic review rounds, fix major
    findings, record minor findings and commit the accepted documentation slice.
  - Round 1: both reviews identified P2 `id`-only headings that j's own help
    viewer cannot target. Replaced them with named anchors; all seven fail
    before and resolve to the exact rendered headings after, using `WebLoader`.
    Configuration details are now subsections of one configuration section.
  - Browser checks cover 117 local links across six pages, with no missing
    targets or anchors. The real distribution copy rule includes the four new
    topic names and CSS, without obsolete topic files.
  - Recorded pre-existing P3s: incomplete Clojure filename/preference listings,
    website-relative docs requiring deployment layout, and stale ignored
    distribution output. Renames preserve the three existing guides byte-for-byte;
    the historical changelog's encoding is unchanged.
  - Round 2: both reviewers report correct, zero unresolved P1/P2. Browser
    navigation reaches all four guides from both Contents and Modes and returns
    through Top. Named section links render without overflow; native reference
    offsets match all seven headings. The new Clojure topic is explicitly
    included in staging/commit scope.
  - Round 3: both reviewers accept, zero unresolved P1/P2. All three paired
    review rounds and browser/native-loader/distribution-copy checks are complete.
    Pre-existing P3s remain recorded above; no language behavior changed.
- **Phase 1, slice 4 — accepted:** shared structural editing dispatch and
  language-owned motion/deletion policies; no Phase 2 editing commands or
  Phase 1p pairing enablement.
  - The shared capability and active-mode dispatcher are implemented. Each
    operation is explicit; unsupported modes have no Common Lisp fallback.
    Position-only mark queries resolve the buffer owning the mark's lines.
  - Lisp/Scheme and Clojure backend work are independent implementation steps.
    Lisp keeps its static API signatures and existing algorithms; Scheme adds
    typed spans, datum-comment grouping and shared nested-comment transitions.
    Clojure reuses its formatter-owned reader for motions and token-safe edits.
  - Both implementation steps are delivered. Actual editor smoke covers shared
    Scheme motions/selection, nested-comment matching, literal Enter and undo;
    Common Lisp's static forward/backward API; and Clojure literal deletion,
    metadata-aware marking, explicit wrapping via the command finder and undo.
    Xvfb screenshots confirm the Clojure selection and wrapped source.
  - Current verification passes 3,321 core, 1,292 Clojure, 66 Scheme and 17
    ABCL tests. Native ABCL primitives move active Clojure/Scheme carets and
    inactive owning marks without moving the active plain-text caret.
    Core isolation passes 1,231 classes. Browser guide navigation and all 11
    affected native help anchors pass.
  - Acceptance: exercise real motion/selection changes, Lisp API wrappers and
    inactive Clojure/Scheme marks. Scheme highlighting, cursors, matching,
    pairing context and motions must agree on nested block comments.
  - Acceptance: cover every complete/provisional character-token deletion
    boundary, both selection directions, direct commands, replay and one undo.
    Wrapping must validate form/escape/context boundaries and affected parents,
    preserving source text, selection direction and unrelated existing errors.
  - Acceptance: keep the Clojure pair table empty; verify actual editor paths
    and affected suites. Review both delivered steps and core integration in
    three sequential paired antagonistic rounds, fix P1/P2 and record P3, then
    commit the accepted slice. Phase 1 and the separate EDN slice remain open.
  - Shared/Lisp/Scheme review round 1 found three P2s, all reproduced and
    repaired: insertion after refused deletion, lost Scheme brace-pair
    Backspace/Enter behavior, and refused long Scheme booleans. Regression
    tests and actual command smoke cover the repairs. Minor repairs include
    quoted-dot refusal, `@` inside identifiers and carried depth above the
    base-state mask.
  - Recorded P3s: operation enum names appear in status messages; the ABCL
    regression covers inactive Clojure/Scheme marks but not a separate inactive
    Common Lisp mark; Scheme pair-role lookup rebuilds the full form cache
    after each text revision. Scheme dialect limitations are documented.
  - Round 2 (both steps; Clojure's first paired round) found three P2s, all
    reproduced and repaired. markSexp left the display caret and goal column
    at the start; it now synchronizes the caret, confirmed by test and Xvfb
    (Col 32). Wrapping ignored discard ownership, so `#_a b` became
    `#_(a b)`; edits now check raw physical operands. Wrapping refused valid
    edits beside unrelated parent defects; candidates now pass when every
    defect keeps its original source owner. Reader-conditional operands stay
    checked separately.
  - Round 2 minor repairs: empty selections use ordinary parenthesis
    insertion, and a Scheme caret just before an error span can move backward.
    Recorded P3s: typing over a selection replaces it without
    character-token extension, as before; Scheme `|...|` text is refused by
    motion but is not quoted-symbol aware in highlighting; Scheme still
    retains its discarded-span list for regression assertions.
  - After repairs: 3,321 core, 1,276 Clojure, 66 Scheme and 17 ABCL tests pass.
  - Round 3: the shared/Lisp/Scheme reviewer found no P1/P2, completing that
    step's three rounds. Recorded P3: Scheme numbers with dispatch prefixes and
    infinities/complex parts (`#i+inf.0`, `#e1+2i`) are refused as motion
    targets. A throwaway smoke ran the shared command with extensions absent
    and in both Scheme/Clojure registration orders, with identical results.
  - Clojure round 2 found three P2s, all repaired with regressions. An
    even-width wrap inside an already-invalid reader conditional could shift
    later branches; valid `#?@` branch wraps were refused when parsed outside
    their collection; an invalid dispatch such as `#[a]` could capture the new
    wrapper. P3 repairs: down-list searches only the parent's children, comment
    wraps start after the full marker, and the token-state doc was trimmed.
    Now 1,280 Clojure tests pass.
  - Clojure round 3 found two P2s, both repaired with regressions. Motion at
    end of input ignored an unclosed parent, so backward motion was refused
    after `(foo x)` in an unfinished `defn`. Wrapping could change a map's
    entry parity when the reader skips the check because the map receives a
    `#?@` splice; such wraps now require an even count change. P3 repair: a
    selection may begin with a whole comment. Recorded P3s: wrapping a reader
    prefix's complete operand (`'foo` to `'(foo)`) is refused conservatively;
    motions starting inside a metadata descriptor map use the enclosing form.
    1,283 Clojure tests pass.
  - Follow-up pair: the motion/deletion reviewer found no P1/P2 (recorded P3:
    down-list from inside a string or comment enters the next real
    collection). The wrapping reviewer found three P2s in spliced-map parity:
    prefixed maps, prefixed or multi-value branch selections, and selected or
    nested `#?@` values. The check now treats any such count as unknown and
    refuses it for a map receiving a splice. Regressions cover all reported
    inputs, and all 1,283 Clojure tests pass.
  - Second follow-up pair found three P2s, all repaired with regressions. A
    `#?` branch value under `#?@` passes its selected branch's elements
    through. A selection starting inside whitespace bypassed the invalid-
    dispatch guard (`#?  :clj [a]`). A future `{` wrapper around a splice
    would create a map with unknown arity. Now a wrap reaching a spliced map
    through any reader conditional is refused; direct wraps need an even
    count change. Conditionals receiving splices refuse internal wraps, `{`
    wrappers refuse selected splices, and the guard starts from containing
    whitespace. Recorded P3: a doubly nested splice
    (`{#?@(:clj #?@(:clj [[:a 1]]))}`) can still pass an interior wrap.
    1,283 Clojure tests pass.
  - Third follow-up pair found one P1 and one P2, both repaired with
    regressions. A top-level wrap starting at the end of a commented line was
    parsed without the comment, so `(ns a) ; note(\n(foo))` lost its opener
    to the comment. Top-level candidates now include the preceding token's
    whole top-level value. The invalid-dispatch guard refused wraps after bad
    atoms such as `08`; it now applies to invalid `#` dispatches and to
    prefixes awaiting input at EOF. Recorded P3s: conditional
    metadata/splice operands can still change kind invisibly; plain `#?`
    paths into a spliced map are refused conservatively.
    1,284 Clojure tests pass.
  - Fourth follow-up pair found one P1 and two P2s, all reproduced by
    regressions and repaired. An opener at a line comment's end could still be
    absorbed when the closer completed an unclosed parent or a later comment
    quote. A provisional lone `#` and pending prefixes behind comments,
    descriptors or nested discards could capture the wrapper. The token
    heuristics are replaced by one invariant: the candidate must contain the
    wrapper as a new unprefixed value at the opener, with the parent's discard
    state. Top-level candidates include the earliest pending value and the
    preceding token. This also removes the over-refusals after bad atoms and
    bounded `#` tokens. 1,291 Clojure tests pass.
  - Fifth follow-up pair: one reviewer found two P2s, both repaired with
    regressions. Wraps two or more levels inside `#_` were refused because the
    candidate parent lost an outer discard; discard state is now compared
    with the reparsed parent. A dangling `^` could take the wrapper as its
    descriptor (`(f ^ ( ))`); any prefix operand, descriptor or target at the
    opener is now refused. The other reviewer reviewed the repaired source and
    found no P1/P2 or new P3. 1,292 Clojure tests pass. One more pair is
    required because repairs followed the last round.
  - Final smoke repeats character deletion/undo, metadata-aware marking,
    explicit wrapping/undo and forward motion in the actual editor. The
    wrapped selection renders correctly at Col 33. Headless command smoke
    confirms Common Lisp compatibility, Scheme nested-comment behavior,
    refusal without insertion and all 11 native help anchors. Core isolation
    still passes 1,231 classes.
  - Final integration review found no P1/P2. Recorded P3s: Clojure refuses
    every nonempty column-selection deletion, even without character tokens;
    insertion over such a selection is also refused. This limitation is
    documented in the user guide. Redo restores wrapped text but not the
    wrapped selection or its direction; single-step undo restores the original
    text and selection.
  - Final independent pair accepts the repaired code with no P1/P2. This
    completes the required review rounds and the post-repair pair. Recorded
    P3s: the raw-value ownership scan visits later siblings after the selection;
    the prefix-capture check scans tokens after the wrapper although only
    preceding prefixes can capture it. Both are explicit-wrap costs, not
    per-keystroke work. A wrap may repair an existing parent arity defect;
    preserving unrelated defects does not require retaining a repaired one.
    Phase 1 remains in progress pending slice 5 and phase-level acceptance.
- **Phase 1, slice 5 — accepted:** separate EDN file mode over the shared
  reader infrastructure, with data-only formatting, indentation and editing.
  Shared formatter/layout policy and the EDN adapter/routing are independent
  implementation steps. Both reuse the same tolerant incremental reader;
  neither initializes a runtime, custom data readers or Clojure preferences.
  - Acceptance follows the seven EDN checks below: separate file/name/fence
    routing, lexical goldens, real data-only editing/indentation paths,
    formatter lifecycle and stale-publication guards, prepared-region cost,
    negative code capabilities and actual editor/fence smoke.
  - Three sequential paired antagonistic review rounds follow each delivered
    implementation step. Fix P1/P2, record P3, keep only short WHY/invariant
    comments, then commit the accepted slice before starting another.
  - Both implementation steps are delivered. EDN has an independent
    descriptor and `AbstractMode` adapter; its formatter and prepared layout
    share reader ownership with Clojure but use an explicit data policy.
    All 1,357 Clojure/EDN, 163 affected core, 66 Scheme and 17 ABCL tests pass.
    The umbrella `bb test-extensions` attempt timed out after 300 seconds in
    its core-suite prerequisite; the extension suites were then run directly.
  - Actual editor smoke opens `deps.edn` as EDN, indents a code-looking list
    at the data column (Col 12), inserts a newline and undoes it, deletes and
    restores a character literal, marks nested data and renders an EDN
    Markdown fence. Screenshots confirm ordinary symbol faces and data layout.
    A separate smoke invokes six direct Lisp source commands on tagged EDN
    data and confirms ABCL remains uninitialized.
  - Round 1: both independent reviewers accept both steps, with no P1/P2.
    Minor repairs remove code-only semantic cursor/frame work from EDN
    rendering, make the fixed-settings comment and test name precise, compare
    embedded font style as well as color, and cover deletion/undo in an
    unclosed collection. Data cache reuse now depends only on lexical state.
  - Follow-up smoke confirms all 4,999 unchanged EDN lines reuse their
    styled-line cache after a top-level nesting edit. Core isolation remains
    clean at 1,231 classes. The EDN guide renders without horizontal overflow,
    is linked from Modes and Contents, and all three native help anchors load.
  - Round 2: both independent reviewers accept both steps with no P1/P2.
    Its carried-string coverage gap is closed by a passing regression:
    opening a quote repaints later data as string content; closing it repaints
    ordinary data faces again. The final module run passes 1,357 tests.
    Actual editor JVM initialization logs show `ClojureModes` and `EdnMode`
    initialize, but neither `ClojureMode` nor `ClojureIndentPreferences` does.
    The packaged editor/fence smoke passes again after the cache repair.
  - Round 3: both independent reviewers accept both implementation steps,
    slice 5's seven acceptance checks and Phase 1 integration, with no P1/P2.
    The EDN guide now states that comment-only lines retain their indentation.
    Recorded P3: the separate adapters duplicate motion bindings, identifier
    predicates and lock-scoped indentation entry points; keeping EDN free of
    inherited code behavior is the deliberate tradeoff. The current full core
    suite is unverified because of the recorded timeout; core implementation
    is unchanged, the prior 3,321-test run passed, and all 163 affected core
    tests pass now. Earlier accepted P3s remain recorded in their slice entries.
    Phase 1 is accepted; Phase 3 is next. Phase 1p electric pairing and Phase 2
    structural commands remain separate, unstarted phases.
- **Phase 3, slice 1 — accepted:** extension-local asynchronous nREPL
  transport/session API. Wire utilities, a language-neutral nREPL connection
  and Clojure session policy have explicit separate ownership.
  - Acceptance: UTF-8 byte framing, fragmented/consecutive messages, malformed
    input and bounded decoding; two independent clone sessions, capability
    discovery and reliable namespace metadata without synthetic user evals.
  - Acceptance: connection-wide unique IDs, interleaved user/tooling streams,
    exactly-once terminal futures, late/orphan output, stdin/interrupt
    acknowledgements and persistent versus explicit evaluation namespaces.
  - Acceptance: nonblocking connect/write/close, bounded pending work,
    handshake failure/timeout and every termination path; graceful close
    releases both server sessions when reachable.
  - Acceptance: configurable bounded trace/output retention with explicit
    cursor gaps and truncation, including a million-message hidden consumer.
    Trace-off does not hide output or diagnostics. Fake TCP servers and a
    pinned real JVM nREPL smoke exercise the delivered API.
  - No editor commands, project manager or REPL editing are advertised in
    this slice. No global `LanguageClient`/`Session` registration, ABCL changes
    or runtime dependencies. Three sequential paired antagonistic rounds
    cover each delivered step; repair P1/P2, record P3 and keep concise
    WHY/invariant comments before committing the accepted slice.
  - Wire utilities are delivered: all 34 isolated bencode/journal tests pass,
    including seeded nested Unicode round-trips, malformed/truncated input,
    byte/depth limits, concurrent batch reads and million-message retention
    with tracing on/off. A real nREPL 1.3.0 / Clojure 1.11.3 socket smoke
    passes clone, describe, Unicode eval and close; trace-off retains output.
    Real target-session metadata confirms explicit-namespace evaluation does
    not change the persistent namespace.
  - Design clarification: follow [Conjure's nREPL module](https://github.com/Olical/conjure/blob/main/fnl/conjure/remote/nrepl.fnl)
    in separating remote protocol
    machinery from language policy. `NreplConnection` owns TCP, framing,
    request IDs, pending callbacks, raw message delivery and clone cleanup;
    `NreplSession` owns user/tooling roles, namespaces and Clojure requests.
    The connection has no Clojure forms, namespaces, dialects or editor types.
    Both initially ship in this extension; no speculative core runtime SPI or
    unused transport implementations are added.
  - Initial extraction check: 65 isolated tests passed, including four neutral
    connection tests compiled without `NreplSession` or editor classes.
    They exercise arbitrary operations and clone counts, streamed versus
    terminal results, serialized shutdown delivery and reserved control
    capacity under ordinary request saturation.
  - Regressions cover the earlier combined-class P2s: disconnect cannot
    overtake an in-flight callback, and handshake timeout still releases
    clone IDs learned during cleanup. A new failing regression exposed
    event-consumer exceptions suppressing `DONE`; each typed delivery is
    now isolated. Internal describe/clone terminals stay out of user events.
  - The extracted API also passes the pinned real-server smoke: Unicode,
    isolated user/tooling value history, persistent and temporary namespaces,
    two stdin waits, blank line versus EOF, interrupt, source load and
    authoritative post-load namespace metadata. An independent `ls-sessions`
    query confirms both owned clones are released after `closed()`.
    Fresh paired reviews of the extracted code are recorded below.
  - Extracted round 1: one P2, fixed. An unpaired surrogate or oversized
    outgoing frame previously aborted the healthy connection and skipped
    clone cleanup. Writer-side sizing/Unicode validation now rejects only
    that request before any socket bytes, without whole-frame buffering.
    Both cases failed before and pass after repair; unrelated work and
    subsequent requests still complete and graceful close releases clones.
  - Follow-through regressions repair rejected stdin losing its blocked
    evaluation and prevent late error acknowledgements restoring a finished
    wait. Failed loads also refresh namespace metadata while connected.
    A real Clojure metadata smoke reproduced and fixed the P3 source-column
    offset: editor columns remain zero-based; nREPL gets one-based columns.
    All 69 isolated slice tests pass after these repairs.
  - Recorded P3s from round 1: a late clone future can win the race with
    local close; an already-delivered `DONE` can race a close-failed future;
    fatal JVM errors in I/O loops do not settle stages; valid large frames
    have object-count heap amplification beyond their wire-byte bound.
    These failure transitions have no permanent regression yet, but packaged
    runtime smoke now verifies refused connect and an actual socket reset
    during a write: exactly one ordered termination, with no later output.
    Source line/column/file metadata is likewise checked on the real server
    rather than pinning copied wire fields.
  - Extracted round 2: both reviewers accept all four production classes;
    zero P1/P2. Additional recorded P3s: overlapping low-level stdin sends
    can temporarily restore a superseded wait; a post-load describe may
    race a newer eval namespace observation; load invalidation has no
    unknown-namespace event, so callers re-read the namespace on submission
    and completion. Wire-coordinate and rejected-load repairs have real
    server smoke rather than permanent fake-server copying assertions.
    A redundant private `Snippet.full()` wrapper is a minor style note.
  - Current verification: 1,426 Clojure-module tests pass, including 69 slice
    tests; six neutral connection tests compile/run without session or
    editor classes. All seven extension jars build, and core remains clean
    at 1,231 classes. Packaged real-server checks cover invalid-input retry,
    invalid-load namespace recovery, source coordinates and prior protocol
    behavior; an independent query again confirms both clones are released.
  - Extracted round 3: both reviewers accept all four classes and their
    tests with zero P1/P2. Adopted both reviewers' identical P3 guard:
    follow-up describe requires `raw.accepted()`, so unsupported or
    backpressured loads do not send an unrelated namespace event. The
    existing missing-operation regression failed before and passes after
    this repair. Accepted loads rejected by encoding still refresh state,
    as the packaged real-server smoke confirms.
  - Additional recorded P3: `DISCONNECTED` may arrive while a pending
    request's failure continuation is still finishing; every request still
    settles exactly once. Async consumers retain connection ownership.
    The other recorded P3s remain nonblocking. Final module, packaging,
    isolation and real-server checks above pass after the final repair.
    Slice 1 is accepted; Phase 3 remains open, with slice 2 next.
  - Post-acceptance six-reviewer pass over the commit: zero P1/P2, six
    new P3s recorded. `NreplJournal.trim` evicts the oldest entry of any
    kind, so tracing on shrinks output/diagnostic history faster than the
    entry cap alone implies (a trace-first eviction policy would better
    match the trace-on-must-not-hide-output rule). `BencodeTest` checks the
    reader's byte/depth limits at the boundary but not `validate`/`write`
    agreement at exactly 32 MiB or depth 128/129, which the connection's
    preflight depends on. `NreplSessionTest` never asserts that nothing
    reaches the listener after `DISCONNECTED`, nor that it arrives exactly
    once; both hold today only via the delivery monitor plus the CLOSED
    check. No test has USER and TOOLING waiting at once with a USER stdin
    rejection that must leave the TOOLING wait untouched. `FakeNreplServer`
    swallows every `IOException`, including its own queue overflow and
    `Bencode.read` rejections from the client, so `assertHealthy` stays
    clean while the reader exits with the socket open and tests fail later
    as bare timeouts. Its `awaitDisconnected` latch fires on any reader
    exit, including the harness's own `disconnect`, so it can pass without
    the client closing. None changes delivered behavior; all are harness or
    coverage gaps.
- **Phase 3, slice 2 — accepted:** project-keyed connections, discovery
  and endpoint hints, bounded output and protocol-message consoles with
  batched EDT delivery, the `ClojureExtension`/`clj*` command wiring, and
  ABCL coexistence.
  - Acceptance: `NreplClient` keys sessions by project and replaces a
    same-key connection without leaking; `ProjectDiscovery` finds the
    nearest `deps.edn`/`project.clj`/`shadow-cljs.edn`/`bb.edn` marker
    and keys stably across symlinks and normalization; `EndpointHints`
    reads a `.nrepl-port`/shadow-cljs port with explicit host/port
    winning; `ClojureConnect.parseEndpoint` accepts `host:port` and a
    bare port (loopback default) and rejects out-of-range, blank and
    non-numeric input. The output console receives session events and the
    messages console receives journal trace and diagnostics, both bounded
    in lines and per-line length, coalesced onto the EDT with an explicit
    drop marker. `ClojureExtension` owns one runtime, registers
    `cljConnect`/`cljDisconnect`/`cljShowOutput`/`cljShowMessages`, and
    a JVM shutdown hook (since `Extension.shutdown()` is not called on the
    normal exit path). It never calls `registerLanguageClient` or
    `registerHooks`, so the global client stays ABCL's.
  - Coexistence proof: loading the built extension tree leaves
    `Extensions.languageClient()` as `AbclClient` and all four `clj*`
    commands registered to `ClojureCommands`; the extension's runtime is
    a separate instance, never the global slot. The phase-level gate
    found this was a one-order manual check without the CL Eval Region
    isolation case; the repair added `ClojureAbclCoexistenceTest` (both
    load orders, whole-tree load, command-only registration, CL Eval
    Region/Defun report no shell with nothing sent to nREPL). The gate
    also found the out-of-project directory association (spec 2140) was
    not implemented despite this slice's "associations" claim; the repair
    added `ClojureAssociations` and the connect-time directory prompt.
  - Round 1 (two independent reviewers): two P1s and seven P2s. The
    console lifecycle was broken — disposed consoles stayed in the buffer
    list and a console on screen crashed the next repaint with a null
    formatter, and once core killed a console the show commands failed for
    the rest of the connection. Repaired with core's `FindInFiles`
    pattern: `relink()` before show, `kill()` on live teardown. The
    messages cursor could move backwards when the pump thread and a show
    raced; `pumpMessages` is now `synchronized(connection)` and drains
    `dropped`/`hasMore`. `NreplClient.connect` returned the map value
    after the put (a racing disconnect returned null) and raced `close()`
    (a session leaked); all three methods are now `synchronized` and
    `connect` returns its local handle. The connect status callback ran
    off the EDT; it is wrapped in `invokeLater`. A single unbounded line
    could grow forever; a per-line cap breaks it. The endpoint dialog
    connected on cancel; cancel is now distinct from a blank answer.
  - Round 2 (two fresh reviewers): two P2s. The user's close (Esc/q) set
    the dead flag, so output routed while a console was hidden was lost.
    Repaired by separating the user's `kill()` (no dead flag) from the
    runtime's `retire()` (sets the flag, kills if listed); `relink()`
    clears the flag and re-adds to the buffer list. The per-line-cap test
    could not fail (5000 chars under a 10000 cap); it now appends 25000
    and asserts the exact break. `trimToCap` left line numbers stale after
    `deleteLines`; it renumbers now.
  - Round 3 (two fresh reviewers): zero P1/P2. Fixed three P3s: an
    exactly-full line followed by its own newline gained a spurious blank
    line (a line terminator now closes the line without forcing a break,
    and a CRLF pair is never split); `startPump` could schedule the pump
    twice (the schedule moved inside the null guard); the no-marker
    fallback and `discover` returned normalized rather than canonical
    paths (both now use the shared `canonical`). The concurrent
    connect/disconnect/close stress test was rewritten to record worker
    failures in an `AtomicReference` and rethrow them, so a dead worker
    thread can no longer satisfy the liveness check.
  - Accepted P3: the stress test's race window is narrow and did not
    reproduce without `synchronized` in a 300 ms run; it guards against
    gross regressions (null handle, never-closed session) rather than
    deterministically catching the race.
  - Post-commit four-reviewer pass over `0bbad6073`: one P2 and several
    P3s. The P2 was real — the coalescer's pending queue was bounded by
    chunk count, not total characters, and session output bypasses the
    journal, so a flood of large frames could queue gigabytes while the
    EDT lagged (the earlier "journal cap bounds the steady state" claim
    was wrong for the output console). Fixed: the coalescer now caps
    pending characters as well as chunks, and `deliver` trims mid-batch
    once the batch alone has added a full window. P3 repairs: a directory
    buffer now keys from the directory itself (a marker in that directory
    is found); tooling-session events no longer print in the user's
    output console; the drop marker no longer glues onto a partial line
    and is routed through the bounded insert; a CRLF split across two
    chunks no longer adds a blank line; a stale connect callback can no
    longer overwrite a newer status (`isCurrent` guard); remote (SSH/FTP/
    HTTP) buffers no longer resolve to a local project; the show and
    disconnect commands work when run from a console window (the console
    carries its project key); the shutdown hook now waits up to one
    second for each session to close cleanly. Test hygiene: the bounded
    and trim tests now assert the exact line count and walk the line list
    independently, and cover a full line followed by its terminator, a
    CRLF straddling the cap, and a CRLF across chunks.
  - Verification: 81 new slice-2 extension tests pass (connect/disconnect/
    close races, project discovery, endpoint parsing, console coalescing
    and bounds, runtime routing and pump, retire/relink lifecycle); the
    whole Clojure extension package is 150. The full `bb test-extensions`
    passes 3,321 core, 1,507 Clojure and 115 other-extension tests;
    `bb check-core` isolates 1,231 core classes with no extension code.
    Slice 2 is accepted; Phase 3 remains open, with slice 3 next.
- **Phase 3, slice 3 — accepted:** audited protected editing and undo paths,
  prompt-free reader-backed matching, multiline indentation and history,
  raw stdin and EOF, retry after rejected stdin, and cancellation of tooling
  input requests. Typed pairs remain disabled pending Phase 1p.
  - Three sequential independent review pairs and post-repair pairs covered
    mutation boundaries, raw-input state, replay and matching. P2 repairs
    include selection/undo atomicity, history replacement, Vim puts and
    joins, rejected stdin recovery, tooling-session input cancellation,
    and code-mode Ctrl-D replay at a raw prompt. Final independent pairs
    found no P1/P2 in the tooling or replay repairs.
  - Accepted P3s: Vim Ex linewise commands can conservatively refuse the
    prompt line; blockwise operations on the prompt line can be refused
    even when their actual text would be editable. A raw EOF Ctrl-D recorded
    in an insert change replays as Vim dedent rather than another EOF.
  - Verification: 102 focused REPL/session tests pass on the final code;
    55 affected core tests pass. The full extension and core suites passed
    before the final tooling-cancellation repair (3,322 core, 1,565
    Clojure and the other extension suites). A live nREPL tooling read was
    interrupted without disconnecting. GUI drives in both standard and Vim
    input modes exercised repeated raw reads, blank input and Ctrl-D EOF;
    a Vim drive also replayed code-mode Ctrl-D at a raw-input prompt.
    The phase-level gate found this overstated: the indentation matrix
    (region indent, Vim `o`, `useTabs`, long prompts) and the history
    matrix (multiline string entries, prompt-width changes, exact
    resubmission) were untested, the Vim raw-read drive had no committed
    script, and region indent / Vim `o` / newline-and-indent were in fact
    no-ops in the REPL. The repair implemented the real indentation scope
    in `ClojureReplMode.prepareIndentation`, added the REPL menu Newline
    item, and added `ClojureReplIndentTest`, `ClojureReplEnterTest`,
    `ClojureReplHistoryTest`, `ClojureReplUndoRebaseTest` and
    `ClojureReplFlagTest` covering those matrices plus undo rebasing per
    record kind and physical-flag survival.
- **Phase 3, slice 4 — accepted:** exact region/defn/last-form/file source
  evaluation with captured context, the per-session dialect classification
  and routing gate, runtime profiles and session verification/declaration
  commands.
  - Three sequential independent review pairs and post-repair pairs covered
    the selection rules, capture race, gate placement, classification and
    profile persistence. P2 repairs include source-eval need-input tracking
    (registered on the EDT before the response can arrive, live prompt
    committed before the raw prompt), unclosed-`comment` and discard-before-
    head refusals, spaced `cljConnect` option forms, the DIALECT event
    re-read under session replacement, declared-versus-classified reporting,
    loopback-normalized profile keys, and order-independent `:refer-clojure`
    filters whose rename alias is referred only when `comment` is actually
    referred. The final pairs found no P1/P2.
  - Accepted P3s: a second concurrent source command can overwrite the
    tracked source-eval id (recovery via `cljInterrupt`); a source eval's
    need-input behind a later REPL eval waits for `cljInterrupt`; repeated
    `:exclude`/`:rename` options, set-literal `:exclude`, `:refer`, multiple
    `:refer-clojure` clauses and CLJS rename/exclude merging keep
    conservative behavior.
  - Verification: 39 focused source/dialect tests pass on the final code;
    the full suites pass 3,322 core and 1,620 Clojure-extension tests.
    Live nREPL drives exercised region/defn/last-form/file eval, a
    `(read-line)` form opening the raw prompt from a source command, and
    profile persistence across reconnects. Slice 4 is accepted; Phase 3
    remains open pending phase-level acceptance.
- **Phase 3 — accepted:** the phase-level two-review gate over the whole
  nREPL client and REPL buffer.
  - The gate pair audited the spec's requirement lists and Tests paragraph
    against the code and test tree. Both reviewers requested changes: ten
    P2 gaps, none recorded as accepted P3s or deferred anywhere.
  - Implementation repairs: `ClojureAssociations` plus the connect-time
    directory prompt implement the out-of-project association (spec 2140),
    with nearest-marker-or-association precedence and canonical-path
    agreement; the REPL prompt starts unknown (`??`) and re-reads the
    session namespace at submit, DONE and connect, resetting on session
    replacement (spec 2133/2208); `ClojureMode.logMessages` and the three
    limit preferences are wired into every new journal, malformed values
    falling back to defaults (spec 2058); `ClojureReplMode.prepareIndentation`
    returns a real scope so region indent, `newlineAndIndent` and Vim
    `o`/`O` behave as in a file buffer, and the REPL menu gained the
    Newline item (spec 2226/2267).
  - Test repairs: `ClojureAssociationTest`, `ClojureAbclCoexistenceTest`
    (both load orders, whole-tree load, command-only registration, CL Eval
    Region/Defun report no shell), `ClojureRuntimeIsolationTest` (unconnected
    B, reconnect A, editor switch during connect, stdin never crosses
    projects, disconnect isolation), `ClojureReplFlagTest`,
    `ClojureReplUndoRebaseTest` (per undo-record kind, negative-delta trim,
    second window), `ClojureReplHistoryTest`, `ClojureReplIndentTest` and
    `ClojureReplEnterTest` close the spec's mandated matrices.
  - The cider/legacy/bare operation-name mapping is explicitly deferred to
    Phase 5b (recorded at the spec's describe bullet); Phase 3 records
    advertised ops and gates the ops it sends itself.
  - Post-repair pair: both reviewers approve with zero P1/P2. All six P3s
    repaired (malformed-association repair on connect, relative directory
    answers resolved against the buffer, association user docs, per-instance
    runtime shutdown closing every pump, unclosed fake server, malformed
    limit preference fallback test).
  - Verification: core 3,322/3,322; Clojure extension 1,677/1,677 (57 new
    tests). Phase 3 is accepted; Phase 4a may start.

- **4a slice 1 — namespace setup:** three independent review pairs completed.
  Repaired `.cljc` branch selection, caret-scoped initialization, explicit
  retries during an existence check, handshake ordering, and failure
  diagnostics. Setup for an edited declaration waits until earlier evals
  using the old declaration finish; replacement fails outstanding waiters.
  The final pair found no P1/P2; the reported wait-status doc mismatch was
  corrected. An Xvfb editor drive against Clojure 1.11.3 / nREPL 1.3.0
  initialized a namespace, evaluated an aliased call, and kept `user` at
  the prompt. The full Clojure extension suite passed 1,737/1,737. The core
  prerequisite passed 3,321/3,322; an unrelated `SvnCommitTest`
  temporary-directory deletion failed in teardown.

- **4a slice 2 — namespace policy and invalidation:** three independent
  review pairs completed. `cljSwitchNamespace` waits for the setup gate and
  sends an unscoped `in-ns`; a tracked `cljLoadFile` takes a place on the
  setup chain, holds later namespace checks, and credits the last complete
  `ns` form per declared namespace as evidence on success. Persistent
  namespace observations are ordered by dispatch, so a reply sent before a
  later load or switch, and the describe after a load, cannot overwrite a
  newer namespace; tooling evals always name `:ns`. An idle REPL prompt gets
  a transcript note when the namespace changes. No P1/P2 findings; P3
  repairs fixed a false note after a load, made its regression test
  deterministic, strengthened the no-declaration load test, added
  declaration-extraction tests and trimmed duplicated class documentation.
  An Xvfb drive against Clojure 1.11.3 / nREPL 1.3.0 loaded a file, evaluated
  an aliased form, switched namespace and ran `(shout)` at an
  `app.core [clj]=>` prompt. The full Clojure extension suite passes
  1,757/1,757.

- **4a slice 3 — cancellation and tooling-session replacement:** a setup
  interrupt targets its tooling eval ID. If the eval does not finish in
  five seconds, its waiters fail and other namespaces can use a fresh
  tooling session without waiting for the retired request. A second stuck
  session requires reconnect; the user session stays usable. Review repairs
  prevent an edited `ns` form in the old queue from restarting the cancelled
  setup and keep late `need-input` or `done` from intervening in replacement.
  An Xvfb drive against Clojure 1.11.3 / nREPL 1.3.0 observed the configured
  one-second slow notice in the status and REPL, cancelled a waiting `require`
  with `cljInterrupt`, evaluated another namespace and kept the `user` prompt.
  The fake server covers the case in which the retired request never sends `done`.
  Three paired review rounds and post-repair reviews are complete. Regressions
  cover REPL code and stdin drafts, replacement handshake failure, malformed
  late replies, cancellation races and reconnect guidance. The final review
  pair found no blockers; the extension suite passes 1,788/1,788. Two minor
  findings are accepted: a test-only subsecond threshold displays as `0s`
  (the preference accepts whole seconds), and the exhaustive status switch
  includes `NONE`, handled before that switch by the command.

- **4a slice 4 — real-server acceptance:** `bb test` runs three tests
  against a child JVM with Clojure 1.11.3 and nREPL 1.3.0. Run just these
  with `bb test RealNreplTest`; narrower test runs report when the fixture
  was not selected. The server starts in `user`; tooling initializes
  `app.core` and its alias. A scoped eval sees the alias without moving
  the user session; an unscoped `in-ns` persists. Separate tests exercise
  `read-line`, EOF and future output delivered after the originating eval's
  `done`. All three slice review rounds and the post-repair pair completed.

- **4a phase review — accepted:** source with no declaration now reserves
  the observed user namespace through completion and refuses an unknown
  namespace. A load that was never sent preserves readiness; a dispatched
  load cannot leave stale evidence for an incomplete final declaration.
  Gate results are read-only. A foreground interrupt distinguishes an
  actual blocking setup from a command merely awaiting editor dispatch.
  Reconnect fences old output, journal entries and failed-eval recovery.
  The existing policy remains: an explicit successful file load can
  re-establish evidence, and non-setup tooling input retains Phase 3's
  cancellation policy. Final independent re-review found no remaining
  blocker. Bare `bb test` passed 3,322 core and three real-server tests;
  after phase repairs, all 1,799 Clojure extension tests and all three
  real-server tests passed. Next: Phase 5b.

- **5b slice 1 — completion:** Ctrl Space merges reader identifiers with an
  advertised CIDER, legacy or bare nREPL completion op on the tooling session.
  A scoped literal probe prevents bare nREPL from silently resolving a missing
  namespace against `user`; the popup offers explicit initialization instead.
  Source and REPL drives exercised remote-only candidates, prefix refresh and
  missing-namespace guidance. Paired reviews drove fixes for cold reader work
  on the EDT, stale project/tooling routes, repeated hints, split responses and
  cancelled requests exhausting the shared transport. Disconnect during an
  in-flight request remains a transport failure (Phase 3); the provider drops
  retired results. A live connection losing only its eligible tooling route
  returns no runtime candidates. The generic popup's
  pre-existing recording of a rejected protected edit remains a P3; this slice
  does not change replay or allow edits in the REPL transcript.

- **5b slice 2 — documentation and eldoc:** Vim `K` and `cljDoc` open
  documentation; a debounced, read-only tooling query shows the innermost
  call's argument lists in the status bar without overwriting command
  messages. Qualified member completion accepts a bare trailing slash
  without changing the reader's validation rules. An Xvfb drive with
  nREPL 1.3.0 checked source and REPL member completion, hint display and
  dismissal, command-message priority, and explicit documentation.
  Verification: 43 core, 42 extension and 6 real-server tests passed.

- **5b slice 3 — completion popup UX:** the shared popup previews the
  highlighted candidate's documentation beside the list (late replies for an
  earlier candidate are discarded), ranks exact, prefix, then in-order fuzzy
  matches inside a literal qualifier, and opens after ordinary symbol edits
  when `ClojureMode.completeAsYouType` is set. Clojure adds one bounded browse
  query (`""`, qualifier, `:`/`::` or `.`) beside the typed query. A pending
  automatic popup leaves Escape to the input handler; source comments with a
  cold index send a request the worker rejects without network traffic.
  Verification: 56 core, 43 extension and 7 real-server tests passed; an
  Xvfb drive checked `str/jn`, `Integer/psInt`, a comment and live REPL input.
  Follow-up: rows reuse the finders' renderer, with the sidebar tag icon
  (`CompletionCandidate.Kind`, static badge on Java statics, a hexagon for
  namespaces), matched characters marked, and the source
  (`buffer`, `nrepl`, `keyword`) dimmed at the right. `completeAsYouType` and
  `completeAsYouTypeDelay` (default 200 ms) are global preferences that a mode
  may override; the Clojure REPL follows Clojure mode.
  Documentation sources: `ClojureMode.clojureDocs` appends clojuredocs.org
  see-alsos, examples and notes from its export, cached and refreshed weekly.
  Java classes and members resolve on the tooling session through `ns-map`
  and `RT/classForNameNonLoading` (no class initialization); their text comes
  from jdkDocPath, else from `generateJdkDocs`, which runs the project JDK's
  `javadoc` over its `lib/src.zip` into the cache (user-chosen over Oracle's
  click-through archive or mirroring docs.oracle.com). `jdkHelp` searches the
  same directories.
  `cljDoc` displays Markdown with Clojure examples and navigable symbols.
  `quickDoc` (Ctrl-Q) and the completion preview share a non-focusable pane
  that follows documentation links in place. Javadoc generation keeps a
  per-version log outside its temporary directory.
  Review repairs: a click past long hidden Markdown markup maps by the
  columns that show, so a narrow window finds the column; an automatic popup
  offering only the typed word closes, leaving Enter and Tab alone;
  `completionDocumentation` (default true, mode-overridable, REPL follows
  Clojure mode) starts each popup with or without the preview, and Ctrl-Q in
  the popup hides it or shows it at once; quickDoc closes when another window
  or buffer becomes current. The clojuredocs export never holds documentation
  back for the network: the first download runs while lookups show the
  server's text, a stale copy serves while it refreshes, and a download that
  isn't an export never replaces it. A `cljDoc` buffer keeps the namespace it
  was looked up in, so an `in-ns` at the REPL leaves its links working.
  JDK documentation reads JDK 11-16 markup as well as 17 and later's, finds
  constructors by their escaped ids, shows a linked overload's own
  description, maps online URLs of nested classes to their local pages, and
  sends links to pages the local copy lacks (`docs/specs`, left-out modules)
  to Oracle's page for the same release.

- **5b slice 4 — definition lookup:** `Mode.findDefinitionAtDot` makes
  `findDefinitionAtDot`, Vim `gd` and followed definition links mode-dispatched
  (default: the tags). Clojure source and REPL code ask the tooling session's
  info/lookup op for the var's `file`/`line` (read-only, the documentation
  path's namespace probe and route), then follow `path#L42`; a `jar:file:`
  location opens the archive entry read-only through the new `jar:` followLink
  target and `ArchiveMode.entryBuffer` (which also repaired archive entry
  opening, broken by `Buffer.createBuffer(null)`). Unplaced or unknown names
  fall back to the tags. `getLinkAt` stays synchronous: it returns runtime links
  cached per buffer text revision and still-current route, else the tags', and
  on a miss starts one background lookup per symbol (negative answers expire
  after 10 s, as an eval can define a name without editing the buffer).
  Following a link always asks the runtime again, so reloads never send it to a
  stale line. Ctrl+click in Clojure buffers (`cljFollowLink`) resolves symbols
  not hovered yet; `cljGoToDefinition` is the explicit command. Verification: fake-server tests for non-blocking hover,
  pending dedupe, stale-revision rejection, runtime precedence, dropped
  navigation after an edit, tag fallback and disconnected use; protocol tests
  for top-level and nested locations; a real nREPL test for jar and loaded-file
  vars; core tests for jar targets, shared entry buffers and mode dispatch; an
  Xvfb drive opened `clojure.core/map` from the Clojure jar at its `defn`.
  Paired review repaired Ctrl+click off a symbol (no tag picker or nearby
  name), a caret just after a symbol, `!` in archive paths, the REPL
  transcript's missing tags and the command docs; the re-review found none
  left. Suites: core 3,471; Clojure extension 1,863 plus the new tests; the
  games extension's pure Clojure tests fail on origin/master too (core
  classes are not on their classpath).

- **5b slice 5 — macroexpansion and inspection; phase accepted:**
  `cljMacroexpand1`/`cljMacroexpand` expand the innermost complete list at
  the caret in source or live REPL code on the tooling session, after the
  read-only namespace probe: CIDER's `cider/macroexpand`, then legacy
  `macroexpand` (qualified symbols), else a bare-server eval that reads the
  text as data (read-eval off, reader conditionals allowed), refuses anything
  but one form and runs only the expander. A read-only panel shows the
  result; editing or leaving the buffer, or expanding again, interrupts the
  request so a never-ending expansion cannot hold the tooling session.
  `cljInspectRegion` sends a selection through Eval Region's ordered queue
  and namespace setup with CIDER's `inspect` flag on the user session;
  `cljInspectLastResult` evaluates `*1` itself, queued behind earlier
  submissions; both refuse before any setup or send without an advertised
  inspector. Each inspector start or navigation takes the session's next
  generation, so only the newest is current, navigation from a replaced
  rendering is refused, and a rendering is never a REPL value. The panel
  reads modern vector and legacy list directives; Enter, Backspace, `n`, `p`
  and `q` work in Vim normal mode too. Verification: fake-server tests for
  op negotiation, cancellation interrupts, generation ownership, refusal and
  queue order; a real CIDER 0.50.2 test for session ownership, `*1/*2/*3`
  and navigation paths; a real bare nREPL test running the generated
  expander (qualified vars, `.cljc` branch, two forms and `#=` refused,
  nothing evaluated); Xvfb drives in simple and Vim modes. The phase-level
  pair found nothing in slices 1–4 and repaired the `*1` queue bypass and
  raw-stdin acceptance. The slice pair and its re-reviews repaired
  macroexpansion cancellation (explicit and on leaving the buffer), the
  inspector caret's window and column, Vim keys, the key docs and `.cljc`
  reads; the final check confirmed both last repairs and found that
  navigation left unfocused inspector windows without a caret, repaired as
  it proposed. Suites: core
  3,471 plus 11 real-server tests; Clojure extension 1,885; every other
  extension passes.

- **1p — typed-pair integration; accepted:** core gains
  `Mode.canPairAfter` (default: a quote never pairs after a word or
  another quote) and `Mode.isPairDelimiter`, now also gating type-over.
  Research (clojure-mode, paredit, smartparens, electric-pair-mode, CIDER,
  Cursive) found no Clojure tool that refuses an opener after a symbol, so
  by the user's decision Clojure, EDN and the REPL always allow it and the
  reader-prefix policy class was deleted. Typed `\(`/`\)` insert literally,
  never typing over; Backspace/Delete remove a whole character token;
  delete-both and Enter expansion need real delimiter tokens; typed
  selections use the reader wrapping policy, including comment and
  docstring bodies. `electricPairs.openLine` defaults false in
  `ClojureMode`, `EdnMode` and `ClojureReplMode`; the opt-in layout puts the
  closer at the opener's column, and a closer-only line below the opener's
  next line now indents that way in the REPL too, as in files. The REPL
  enables pairs only in live CODE input: its formatter reports transcript
  and prompt OPAQUE and indexes bulk contexts by physical offset, Ctrl-J and
  local Enter go through the shared `newlineAndIndent`, and structural
  editing exposes deletion and wrapping only. Round 1 repaired the balance
  scan spending its budget on a long transcript (opaque lines now cost one
  step) and a pre-existing truncated-seed bug (a line-start overflow now
  falls back to generating the closer), and made raw-stdin
  `insertParentheses` wrap plainly. Round 2 found no P1/P2. Round 3
  accepted both halves; its coverage notes added typed comment/docstring
  wrapping, REPL backward wrap, forward literal Delete and Enter after `\(`.
  Recorded P3s: Scheme type-over now consults its structural forms (an
  O(buffer) rebuild per closer keystroke, and no type-over inside Scheme
  comments or `#\)`); the literal path skips auto-wrap at the wrap column;
  REPL Ctrl-J refuses column selections like `newlineAndIndent`; empty
  lines cost nothing in the balance walk (pre-existing); REPL
  `sourceLineIndexOf` walks the input, so a balance walk over thousands of
  input lines is quadratic. Verification: Xvfb drives in simple and Vim
  modes against a live nREPL (file prefixes, literals, `bad?()`, opt-in
  expansion in files and the REPL, a paired REPL form submitted and
  evaluated). Suites: core 3,472 plus 11 real-server tests; Clojure
  extension 1,961; every other extension passes.

- **4b slice 1 — key bindings and current-form evaluation; accepted:**
  `Mode.getVimKeyMapResource` gives a mode a vim table matched before the
  global one; `KeyStrokeTrie.matchLayered` lets a partial mode binding fall
  back to the global command, and a missed longer mapping now replays every
  key after the shorter binding. `let maplocalleader` binds `<localleader>`,
  and leaders containing whitespace are encoded as keys. `Region.ofSelection`
  gives commands vim's characterwise/linewise selection and refuses blocks.
  Review rounds repaired a three-key fallback that dropped the middle key, a
  whitespace local leader that split the table's key column, a discarded atom
  selected as live data by `cljEvalCurrentForm`, stale mode tables after a
  leader change, and key tests that bypassed the extension's registrations.
  Verification: Xvfb drives against a live nREPL ran `,ee`, `,er`, visual
  `,E` and simple-mode Ctrl Alt X.

- **4b slice 4 — jack-in and the owned runtime; accepted** (delivered before
  slices 2 and 3, which share no code with it): `ClojureLaunchPlan` lists a
  project's targets from its root markers (a `bb.edn` beside a JVM project is
  never offered) and builds exact argv: the Clojure CLI with a collision-free
  `-Sdeps` alias activated last, Leiningen through `update-in`, Babashka's own
  server, and `npx shadow-cljs server` with top-level `:deps`/`:lein`
  delegation, its `:cache-root` port file and refusal of a server already
  running. Precedence: the project's own command, its remembered target for the
  buffer kind (`clj`/`cljs`), `ClojureMode.jackInCommand`, a sole target;
  choices are saved in the state directory only after confirmation.
  `OwnedClojureProcess` drains both pipes in 4 KiB chunks to EOF, trusts only a
  fresh port file or announcement, and stops its tree TERM then KILL, through a
  `setsid` process group on Linux. `ClojureRuntime` keeps one launch per project,
  serialized across replacement, restart, disconnect and shutdown.
  Review rounds repaired: a failing console sink stopping the drain; wrapper
  orphans escaping the tree; global-command and frontend-choice precedence;
  choices saved before confirmation; an unreadable store being overwritten;
  shadow delegation read from comments and nested maps, character literals and
  dangling `#_`; EDT file and socket I/O; process-group pid reuse; and test gaps
  (bounded queue under a held EDT, cancel during startup, override timeout,
  backend/frontend classpaths). Recorded P3s: the flood test's throughput bound
  catches per-chunk sleeps of about 2 ms or more, not 1 ms; process-group
  ownership is Linux-only, and elsewhere a wrapper's orphans are not owned.
  Verification: real Clojure CLI jack-in with a conflicting user alias in the
  cider and bare profiles (advertised operations checked), and an Xvfb drive of
  `cljJackIn`, Ctrl Alt X, `cljShowProcess` and `cljDisconnect` leaving no process.

- **4b slice 2 — reload; accepted:** `NreplSession.runtimeAction` sends a
  middleware operation on the user session under the automatic-routing
  dialect gate, keeping the reply's own fields; `userOperation` picks the
  advertised `cider/` name before the legacy one. `ClojureReload` takes a turn
  on the setup chain (`NamespaceSetup.beforeRefresh`) and the ordered source
  queue, so a reload is sent after earlier requests and later namespace setups
  wait for it; a sent `refresh`/`refresh-all` drops all readiness evidence.
  Only `cljReload` offers a confirmed `cljLoadFile` of the current buffer on a
  server without refresh. Review rounds repaired: `refresh-clear` resetting the
  dialect declaration and dropping evidence (it runs no code); failures and
  interrupts missing from the messages buffer; CIDER's analyzed cause chain
  shown only as an exception class; docs that claimed a reload waits for
  earlier evaluations to finish (it is sent after them; the server orders
  them). Verification: an Xvfb drive against a real Clojure CLI with
  cider-nrepl 0.50.2 reported `reloaded 1 namespace`, then `failed in
  app.core` after a broken form was saved.

- **4b slice 3 — test runner; accepted:** `cljRunTests` runs the test
  at point, the source namespace or the project; Vim binds `tc`/`tn`/`ta`
  under the local leader. The current-test scope runs exactly the named
  var with its fixtures, even in a namespace with a `test-ns-hook`.
  Namespace and project runs use CIDER when available, with a
  `clojure.test` fallback; Babashka uses classpath discovery for project
  scope because its built-in test operations only see loaded namespaces.
  The read-only project listing links failures to their reported local
  source lines. Review repairs covered namespace aliases and reader
  conditionals, report counts and fixture errors, project source
  provenance, and lookup of unambiguous failure locations without
  blocking editor input. Verification: 259 focused tests, 14 live server
  tests (`bb test RealCiderTest RealNreplTest`), and Xvfb editor drives of
  the scopes and failure jumps in simple and Vim modes.
  Remaining limits: the bare backend uses runtime-reported directory
  classpaths, not manifest-only entries. Printed reports cannot always
  distinguish multiline assertion text resembling report headings or
  distinguish an external helper sharing a local test's basename.

- **4b phase review — accepted:** reviewed launcher ownership and
  replacement, reload and test ordering, interrupt routing and mode-local
  mappings. Recorded launcher P3s: restarting with the same plan can let
  a stale failure reach the status bar, and concurrently completed target
  saves can remember the older choice. A pending test source jump can
  still open its target if the caret leaves and then returns to the same
  row before lookup finishes.


### Phase 1 work slices

Keep the overall phase in progress until all its acceptance criteria pass:

1. Tolerant source-span reader, malformed-input/reader-prefix corpus,
   formatter-owned pairing opacity, fence precedence and isolation guards.
2. Installed Clojure mode/formatter/syntax iterator, incremental reader
   ownership and complete formatter installation/disposal lifecycle.
3. Indentation preparation, namespace-aware rules and EDN preferences;
   tags, identifier extraction, golden fixtures and performance guards.
4. Shared motion/deletion dispatch, Lisp compatibility and Scheme backend;
   token-safe literal edits, wrapping/encoding validation and acceptance.
5. Separate EDN mode: `.edn`/mode-name/fence routing, shared incremental
   reader infrastructure, data-only formatting/indentation and safe editing;
   EDN fixtures, lifecycle/performance checks and actual editor acceptance.

After each numbered slice, run three sequential antagonistic review rounds,
with two independent reviewers in each round, before starting the next slice.
Fix every P1/P2 finding, rerun behavioral checks and record accepted P3s.
P1/P2 repairs after the last round require another independent review pair.
These slice gates supplement rather than replace the phase-level two-review gate.
Commit each accepted slice after its verification and review gates, before
starting the next. Use a one-line summary and a four-to-five-sentence
explanatory paragraph, without a `Co-Authored-By` trailer.

Do not advertise Phase 1 as delivered merely because its reader or initial
syntax slice is available. Its pair table stays empty until Phase 1p.

### Phase 3 work slices

Phase 3 remains open until all four slices and the phase-level acceptance
pass. Apply the same three sequential paired review rounds and post-repair
pair rule after each delivered step and slice, then commit accepted slices.

1. **Transport/session API — accepted:** dependency-free bencode, bounded journal,
   asynchronous socket ownership, two server sessions, request routing,
   output/control events, namespace observations and bounded termination.
   Prove the API against fake servers and a pinned real JVM server; this is
   usable protocol behavior, not editor command registration.
2. **Project connection and consoles:** extension-owned project client,
   canonical project discovery/associations, endpoint hints and explicit
   connect/disconnect, runtime profiles, ABCL coexistence, bounded output and
   protocol-message consoles with batched EDT delivery. No implicit launch
   or borrowed project connection.
3. **Protected interactive REPL — accepted:** buffer-owned CODE/RAW_STDIN edit ranges,
   audited core mutation paths and transcript-write undo rebasing; separate
   editable source view, formatter/matching, prompts, Enter/Ctrl-J/Tab,
   history, streaming output and two-window/replay behavior. Keep typed pairs
   disabled without the separate Phase 1p acceptance.
4. **Source evaluation and dialect gate:** exact region/defn/last-form/file
   selection, rich comments/discards, captured context, per-session dialect
   classification/invalidation and verify/declaration commands. Install the
   automatic-routing gate before exposing source evaluation. Finish the full
   fake/real-server, editor, ABCL coexistence and phase-level review acceptance.

These slices partition implementation, not the Phase 3 specification below.
Deferred UI/protection/dialect checks remain mandatory in their named slices;
accepting the transport API alone never marks Phase 3 delivered.

### Phase 4a work slices

Phase 4a covers the namespace-awareness portion of Phase 4: readiness,
explicit initialization, the interactive namespace policy, cancellation and
the real-server acceptance. Jack-in, reload and the test runner remain 4b.
Apply the same three sequential paired review rounds and post-repair pair
rule after each slice, commit accepted slices, and finish with the
phase-level two-review gate.

1. **Source namespace facts and setup gate:** reader-backed extraction of
   the file's namespace name and complete `ns` form, captured with the
   source at invocation; one setup gate per connection generation and
   namespace, keyed by the `ns` source text; tooling-session bootstrap of
   the complete `ns` form, existence rechecks before reusing evidence,
   shared waiters, serialized setups, failure without readiness and an
   ordered queue of source submissions. File evals run on the user session
   with an explicit `:ns` once ready; files without `ns` use the captured
   user namespace. `cljInitializeNamespace` reruns setup explicitly.
2. **Interactive namespace policy and invalidation:** `cljSwitchNamespace`,
   tracked `cljLoadFile` readiness and ordering of later namespace checks,
   invalidation on connection replacement and missing namespaces, explicit
   namespaces on every tooling request, and persistent-namespace tracking
   that tooling, late and explicit-namespace responses never overwrite.
3. **Cancellation and tooling-session replacement:** `cljInterrupt` of a
   blocking setup by its tooling eval ID, control messages bypassing queued
   prerequisites, the configurable slow-setup notice, bounded explicit
   cancellation, retiring a stuck tooling session behind a cloned
   replacement, and the stop-cloning limit.
4. **Real-server acceptance:** a pinned Clojure/nREPL integration fixture
   run through `bb test`, covering temporary `:ns` bindings, persistent
   `in-ns`, namespace bootstrap, `read-line`/EOF and late future output;
   then the phase-level review.

### Phase 4b work slices

Phase 4b covers the rest of Phase 4: launching and owning a runtime,
reload and the test runner, plus key bindings for the source-evaluation
commands. Apply the same three sequential paired review rounds and
post-repair pair rule after each slice, commit accepted slices, and finish
with the phase-level two-review gate. Each slice binds the commands it adds.

1. **Key bindings and current-form evaluation:** Clojure mode binds its
   commands in both edit modes.
   - Simple mode follows Lisp mode's `Ctrl Alt` bindings: `Ctrl Alt X`
     `cljEvalDefn` (Lisp's `evalDefunLisp`), `Ctrl Alt R` `cljEvalRegion`
     (`evalRegionLisp`), `Ctrl Alt E` `cljEvalLastExpression`, `Ctrl Alt K`
     `cljLoadFile`, `Ctrl Alt C` `cljInterrupt` (the REPL's interrupt key),
     `Ctrl Alt Z` `cljShowRepl` and `Alt F1` `cljDoc` (Lisp's `hyperspec`).
   - Vim mode follows Conjure's `<localleader>` mappings, buffer-local to
     Clojure mode: `ee` current form, `er` root form (`cljEvalDefn`),
     visual `E` selection (`cljEvalRegion`), `ef`/`eb` `cljLoadFile` (one
     command loads the buffer's text), `ei` interrupt, `cf`/`cd`
     connect/disconnect, `ls`/`lv` the REPL, `gd` definition, `x1`/`xr`
     macroexpansion and `v1` `cljInspectLastResult`. `K` and `gd` stay
     global and dispatch through the mode.
   - Core: a mode may supply a vim key table, matched before the global
     table in that mode's buffers. A complete mode binding wins, a partial
     one waits with the global binding as its fallback, and an unmatched
     sequence goes to the global table, so the default backslash leader and
     local leader share prefixes safely. `<localleader>` follows a vimrc's
     `let maplocalleader`, as `<leader>` follows `mapleader`.
   - A command run from a vim visual selection sees vim's selection: the
     character under the caret for `v`, whole lines for `V`; a block is
     refused. A row's `endVisual` argument leaves visual mode after it.
   - `cljEvalCurrentForm` sends the innermost complete form containing the
     caret, collections with their reader prefixes; a caret on an opening
     delimiter or prefix belongs to that form, as vim's cursor does.
     Discarded or incomplete forms are refused, like `cljEvalDefn`.
2. **Reload:** `cljReload`, `cljReloadAll` and `cljReloadClear` per the
   reload contract above, with Conjure's `rr`/`ra`/`rc` bindings.
3. **Test runner:** `cljRunTests` for the current test, namespace and
   project, a results listing with jump-to-line and the bare
   `clojure.test` fallback, with Conjure's `tc`/`tn`/`ta` bindings.
4. **Jack-in and the owned runtime:** launch candidates and command
   construction, `cider`/`bare` profiles, bounded process drains and
   `cljShowProcess`, process-tree ownership and cleanup, and `cljRestart`
   (Conjure's `car`), with the launcher tests above; then the phase review.

### Phase 5b work slices

1. **Completion:** connect `completeAtPoint` to source and mapped REPL code,
   with local identifiers, capability-negotiated tooling requests, captured
   namespace/dialect and generation, cancellation and real-server acceptance.
   A trailing slash is a valid completion prefix even before a member is
   typed: `str/` lists public vars of the namespace actually aliased to `str`,
   and `Integer/` lists public static methods and fields of the resolved class.
   Accepting a candidate preserves the typed qualifier.
2. **Eldoc and documentation:** `showDocumentationAtPoint` (`cljDoc`, Vim
   Normal `K`) uses read-only info/lookup. Pausing in a call shows its
   signature via negotiated eldoc or bare lookup.
3. **Completion popup UX:** extend the shared popup before definition lookup.
   - Preview documentation for the **highlighted candidate**, not the word at
     the caret. Show available arglists and docs alongside the list without
     taking focus. Cancel on selection changes or dismissal; a late reply
     for the previous candidate must never replace the current preview.
   - Offer opt-in **completion as you type**: debounce ordinary symbol edits
     and open or refresh the list without Ctrl Space. Keep explicit invocation;
     Escape suppresses reopening for the dismissed prefix. Never trigger from
     Vim normal-mode movement, a transcript, raw stdin, comments or strings.
     An optional inline preview must not edit the buffer until accepted.
   - Add **fuzzy symbol matching** to the shared popup. Rank exact and prefix
     matches before ordered subsequences, with stable ties. Match the member
     portion inside a typed qualifier (`str/jn` can find `str/join`, not a
     different namespace's `join`). Providers must supply a sufficiently broad
     candidate set: re-ranking prefix-filtered results alone cannot do this.
4. **Definition lookup:** local/cached hover links, asynchronous explicit
   navigation and invalidation when the buffer or runtime changes.
5. **Macroexpansion and inspection — delivered:** explicit commands, correct
   session ownership and inspection history, then the phase-level review.

## What others do

**Emacs: clojure-mode + CIDER.** Two layers. `clojure-mode` is the major
mode: font-lock with contextual function face, a data-driven indent spec
(`put-clojure-indent`, `defn`-style forms, threading macros), sexp motions
from Emacs's own syntax table, paredit on top. `cider-mode` is a minor mode
bound to it that talks nREPL: eval of form/region/file, completion, eldoc
(arglist and doc in the echo area), go to definition, macroexpansion,
testing, debugging (`#break` instrumentation), inspector, stacktrace
analysis, hot reload (`tools.namespace` via `cider/refresh`). The split is
the important design fact: the *mode* needs no runtime, and the *client*
needs no mode. CIDER's features are only as good as the cider-nrepl
middleware the user runs in their project. Bare nREPL includes `eval`,
`load-file`, `stdin` and `interrupt`, and modern versions also supply
`completions` and `lookup` (since 0.8). Discover the actual capabilities
with `describe`; use those core operations where available and degrade
individual missing features rather than requiring cider-nrepl wholesale.

**nvim: conjure + vim-sexp / nvim-paredit + tree-sitter.** Conjure is the
client: evaluate form/selection/file under a localleader prefix, results in
a log buffer that keeps the conversation, completion through the editor's
completion framework, doc lookup. It speaks nREPL for Clojure and stdio
for a dozen other languages; the client abstraction is exactly what j's
`LanguageClient`/`Session` SPI copies. Structural editing is separate
plugins: vim-sexp (motions and selection over s-expressions, no
auto-pairing) or nvim-paredit (full paredit on a tree-sitter parse:
slurp, barf, raise, splice, split, wrap, structural backspace). Tree-sitter
gives them a real parse tree; j has no tree-sitter, so this extension's
source-span reader supplies structural information shared with its formatter.

**IntelliJ: Cursive.** The IDE end of the spectrum: structural editing on
its own PSI parse, rainbow parens, nREPL REPL with CLJ/CLJS sessions, a
real debugger (JDI breakpoints, not reader-tag instrumentation), refac-
toring, test runner. Most of it is out of scope for j; what's worth
copying is the structural-editing command set and the REPL buffer's
behavior (namespace tracking, `alt+enter`-style quick actions later).

**VS Code: Calva.** CIDER distilled: Paredit, inline evaluation results,
jack-in (launch the project's REPL for you), formatting via `zprint`,
clojure-lsp for completion and navigation. Calva's jack-in is the model
for "start the REPL from the editor" rather than requiring one already
running.

**parinfer.** Not a mode, a transformation: two pure functions over the
buffer text. *Indent mode* takes indentation as authoritative and fixes
the parens to match it; *paren mode* takes the parens as authoritative and
fixes the indentation. Typing a close paren in indent mode closes the
innermost open form at the caret's column. It makes balanced parens
effortless without paredit's keybindings, at the cost of the user not
fully controlling both columns. parinfer-rust is the maintained
implementation, shipped as a native library with bindings for vim/emacs/
sublime. It is deliberately *not* in the plan's core phases: it fights
`newlineAndIndent` and the formatter's own state, and it only pays off
once the mode's own editing is solid. Listed as a possible later layer.

## What j has today

Core already carries a complete Common Lisp mode and an extension SPI that
was built with exactly this in mind.

- **`LispMode`** (`src/org/armedbear/j/mode/lisp/LispMode.java`):
  hand-written char-state highlighting (`LispFormatter`, no regex),
  whole-buffer cross-line state in `Line.flags()`, sexp motions
  (`forwardSexp`, `backwardSexp`, `markSexp`, `downList`,
  `backwardUpList`), and `getCorrectIndentation` with hard-coded CL
  tables (`specials[]`, `definers`, `with-*`, `do`/`loop`/`let`
  special cases). The indentation logic is CL-specific and not data
  driven.
- **`LispShellBuffer` extends `ShellBuffer` extends
  `CommandInterpreterBuffer`**: process REPL plumbing — prompt regex,
  stdin/stdout reader threads, input history, multi-line input gated on
  sexp completeness (`findContainingSexp`), ANSI stripping. No VT100
  emulation.
- **The extension SPI** (`src/org/armedbear/j/extension/`):
  `ModeProvider`/`ModeDescriptor` register modes by file regex and
  aliases; `LanguageClient`/`Session`/`EvalRequest`/`EvalHandler` are a
  Conjure-shaped eval SPI that already supports async eval, remote
  `connect(host, port)`, and interrupt. `Extensions.load()` scans
  `lib/extensions/*` and `~/.config/j/extensions/*`, one classloader
  per directory, `ServiceLoader` discovery. `bb extensions` builds any
  directory under `extensions/` with a `deps.edn`; `bb check-core`
  rejects references to a hard-coded extension-package list. Phase 1
  must add both Clojure packages before relying on that check.
- **Rainbow delimiters** (`Property.RAINBOW_DELIMITERS`, `Display` +
  `Formatter.getRainbowColor`): depth-colored parens already exist,
  per-buffer.
- **Virtual text** (`VirtualTextLayer`, placements `EOL`/`ABOVE`/`BELOW`/
  `TOP`/`BACKGROUND`): the surface for inline eval results and, later,
  inline arglist hints.
- **Notifications**: `Editor.registerViewWatcher` reports command/view
  changes, and `Buffer.addFollower` reports edits, undo and reload.
  `EditorHooks` is a separate single global slot, already occupied by
  ABCL; registering Clojure hooks there would replace ABCL's hooks.
  View-watcher removal and composable save notification need small core
  additions, specified below.
- **Completion**: `CompletionPopup<T>` is the location-bar widget. Shared
  Phase 5a now adds in-buffer completion through `CompletionCommands`,
  `Mode.getCompletions`, immutable requests and cancellation; Java is the
  first provider, using keywords and identifiers from the current buffer.
- **Electric pairs** are core work tracked in `ELECTRIC-PAIRS.md` and
  already have implementation and tests in progress. Phase 0 means
  accepting that implementation and its remaining integration work,
  not writing another Clojure-specific pairing handler. Both the simple-mode dispatcher
  (`Dispatcher.java:303`) and vim insert (`VimInputHandler.typeInsertKey`)
  go through `EditCommands.insertNormalChar`, so one hook under it
  covers both, as `ELECTRIC-PAIRS.md` assumes.

Three gaps worth naming before the phases:

1. **Finish typed-pair integration.** Accept the core behavior from
   `ELECTRIC-PAIRS.md` and test Clojure's character-literal exceptions.
   Structural commands remain independently implementable.
2. **No nREPL client anywhere.** The `LanguageClient` SPI has one
   implementation (embedded ABCL) and it is in-process, not socket, not
   bencode.
3. **Clojure completion integration.** The shared Phase 5a surface and
   initial Java provider now exist. Clojure candidates still need the
   reader, connection and namespace context from Phases 1, 3 and 4a.

## The extension

`extensions/clojure/`, deps-free like scheme (bencode and EDN are written
by hand; see Phase 3), built by `bb extensions`, dropped into
`~/.config/j/extensions/clojure/` by users.

```
extensions/clojure/
  deps.edn                      ; :deps {} — see Phase 3 for why
  src/
    META-INF/services/
      org.armedbear.j.extension.ModeProvider      → ClojureModes
      org.armedbear.j.extension.Extension         → ClojureExtension
    org/armedbear/j/mode/clojure/
      ClojureModes.java           ; ModeProvider: Clojure, EDN and Clojure REPL descriptors
      ClojureMode.java            ; extends AbstractMode; Clojure-specific reader rules
      EdnMode.java                ; extends AbstractMode; data-only policy over shared reader infrastructure
      ClojureFormatter.java       ; extends Formatter (LispFormatter is final)
      ClojureReader.java          ; source spans, reader forms, delimiter matching/completeness
      ClojureSyntaxIterator.java  ; line-local masking using carried lexer flags; null-position safe
      ClojureForms.java           ; motions and structural edits over reader spans
      ClojureTagger.java          ; defn/defmacro/defmethod tags
      ClojureGlobalTag.java       ; source-name lookup and dispatch-aware stored destinations
      ClojureTagFormat.java       ; single-line escaped fields and display labels
      ClojureIndentSpec.java      ; data-driven indent table
      ClojureIndentPreferences.java ; preference-event I/O and last-valid rules
      ClojureIndentation.java     ; private command-scoped live-line anchors
      ClojureIndentationModel.java ; compiled cljfmt ancestor-rule layout
      ClojureNamespaceEnvironment.java ; static dialect-specific namespace facts
      ClojureIdentifiers.java     ; full-token identifier queries
      Edn.java                   ; data-only preferences and later explicitly EDN-valued fields
      ClojureReplBuffer.java      ; extends CommandInterpreterBuffer directly, nREPL-backed
      ClojureReplMode.java        ; the REPL buffer's mode
      ClojureReplFormatter.java   ; transcript rendering over the separate editable source view
      ClojureReplSourceView.java  ; prompt-free input, lexical checkpoints and display-column mapping
      ClojureReplPairMatcher.java ; matching over the source view; transcript never matches
    org/armedbear/j/extension/clojure/
      ClojureExtension.java       ; owns its client locally; registers clj commands
      NreplClient.java            ; extension-local connections by project dir
      NreplConnection.java        ; language-neutral nREPL RPC and TCP lifecycle
      NreplSession.java           ; Clojure user/tooling sessions and namespace policy
      Bencode.java                ; UTF-8 framing
      NreplJournal.java           ; bounded protocol/output retention
      NreplOps.java               ; typed wrappers: complete, info, eldoc, ...
      NreplMessages.java          ; *nrepl-messages* log buffer
  test/
    src/...                      ; golden formatter tests, bencode round-trip, fake nREPL server
    golden/sample.clj{,.golden}  ; and .cljs, .cljc; slice 5 adds .edn
```

### Mode claims

Core's `LISP_MODE` descriptor (`BuiltinModes.java:186`) has no aliases;
`clojure` and `clj` are in its **fenceNames** list. Its file regex matches
`.cl` (Common Lisp), not `.clj`/`.cljs`/`.cljc`. The extension registers:

- name `Clojure`, aliases `clj`, `cljs`, `cljc` (name lookup already
  accepts `clojure`, ignoring case); EDN uses a separate descriptor.
- file regex `.+\.clj[sc]?$`.
- fence names `clojure`, `clj`, `cljs`, `cljc`.

Slice 5 adds mode name `EDN` (case-insensitive `edn` lookup), file regex
`.+\.edn$` and fence name `edn`. Do not add EDN as a Clojure alias or broaden
the Clojure filename regex. Both file modes ship in the same extension.

Filename lookup already favors later entries, but fence lookup currently
returns the first match. Change `ModeList.getModeIdForFenceName` to favor
later registrations too. Retain the built-in Lisp fence names as a
fallback when the extension is absent; with Clojure loaded, its explicit
fence names win. Do not remove nonexistent aliases or rely on alias
registration to affect fences. Test file/name/fence resolution separately,
with and without the extension, and preserve other built-in fence mappings.

**Use `AbstractMode`, not `LispMode`, as the base.** The protected Lisp
constructor does not make its editing rules language-independent.
`findContainingSexp` counts only `()`, its private forward walker stops
partway through `[a b]`, and the static motion commands dispatch through
the CL singleton. Its syntax and identifier hooks are final; the CL
identifier table even treats `[]` and `{}` as symbol characters. A new
formatter cannot correct those inherited motions or identifier lookups.

`ClojureReader` owns form spans and incomplete-input detection for
lists, vectors, maps, sets, strings/regexes, character literals, comma
whitespace, comments, metadata and reader prefixes, including discard
and reader conditionals. Preserve source offsets and report incomplete
forms without evaluating them. `ClojureForms` implements the mode's
motions against those spans. `ClojureSyntaxIterator` shares lexical token
recognition, with a separate line-local contract described in Phase 1.
The mode supplies its own identifier rules and lookup for qualified
symbols/keywords, formatter, indentation, tagger, pair table and keymap.
No Clojure editing command delegates to the CL singleton walkers.

## Phases

**Implementation priority: completion, eldoc and navigation first.** Keep
the original phase numbers as stable references, but follow the delivery
order below rather than numerical order. Split the former Phase 5 into
shared editor infrastructure (5a, first) and Clojure tooling (5b, after its
reader/runtime prerequisites). Phase 2 structural editing and typed-pair
integration are outside that critical path.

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
    `defproject`. Curated keeps the face honest: `def` and `defn` light
    up, a random `deffoo` that isn't a known definer doesn't get a
    false definition face.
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

**Scheme work in Phase 1.** Scheme currently has no form reader or sexp
motions; an adapter alone cannot supply them. Add a small form-span
scanner and motion backend under `extensions/scheme` for lists/vectors,
strings, character literals, quote/quasiquote/unquote prefixes and
comments. Step 13's lexical-context cursor returns contexts, **not tokens**.
Phase 1 must add an extension-local `SchemeTokenScanner` with typed spans
and a form grouper; it cannot group a context array. Phase 1 does not
wait for step 13: whichever of the two lands second extracts the small
string, escape, character and block-comment transition helpers so both
use one copy, preserving step 13's point/bulk API when it exists. The
form scanner adds prefix operands and `#;` datum-comment consumption as
explicit Phase 1 grammar work; step 13 itself promises neither.
**Nested block comments must agree everywhere.** `SchemeFormatter` keeps
one comment state with no depth, so `#| a #| b |# (c) |#` highlights
`(c)` as code. In the same Phase 1 change as the scanner, add a nesting
depth to `SchemeFormatter`'s carried comment state (parseBuffer, line
highlighting, `isInComment`, and step 13's cursor if present). Test that
highlighting, pairing, matching and motions agree on nested comments,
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

The core of the whole thing, and the piece with the most research behind
it. nREPL is bencoded maps over a TCP socket; the client lifecycle per
the spec: `clone` → session id, `describe` → capability map, then `eval`
with `:session`, responses streamed (`out`, `value`, `err`, `status
done`). Best practices the spec insists on, all adopted:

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
no caller for a Clojure `LanguageClient`/`Session` implementation in this
design; do not require those interfaces or add unused sync/classpath
methods merely to resemble ABCL. Reuse suitable request/result value
types if helpful; a future SPI adapter needs an actual consumer and
separate scope, not global registration.

`NreplConnection.connect` returns immediately; `connected()` means TCP is
ready, not that a language handshake has completed. `request(fields,
onResponse)` accepts arbitrary nREPL operations, snapshots request data and
assigns IDs. The global observer receives live raw frames; the request
observer receives matched frames until `done`, and `result()` retains only
the terminal frame rather than an unbounded stream. `closed()` settles after
socket cleanup and the termination observer. Message and termination
observers run serially on connection workers and must return promptly;
Swing consumers enqueue work on the EDT.

`NreplSession.ready()` additionally requires separate user/tooling clones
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
and any processes it owns. A future multi-language core registry is a
separate change, not an assumed capability of the current SPI.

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

The features that make the REPL interactive *from the buffer*. Phase 5a
delivers the shared completion infrastructure first. This Clojure integration
depends on Phase 4's buffer-namespace resolution and explicit initialization
action as well as Phase 3's connection and capability support; it does not
wait for jack-in, reload or the test runner. Completion/info/eldoc requests
use the captured buffer namespace on the tooling session, not its last
bootstrap namespace or whichever REPL prompt happens to be visible.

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

For optional save-triggered diagnostics in Phase 6, add an independent
`ExtensionContext.registerAfterSaveListener(Consumer<Buffer>)` subscription
returning an `AutoCloseable`. Notify subscribers after a successful save,
alongside the existing `Extensions.hooks().afterSave` call; do not replace
or wrap the global hook slot. Keep callbacks cheap, isolate subscriber
failures, and close subscriptions on shutdown. Test ABCL hooks and Clojure
listeners together in both load orders, including listener removal and
failure isolation. These are explicit core additions, not assumed SPI
features.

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
- **`clj-kondo` diagnostics** (later, optional): run kondo on save,
  report as `BELOW` virtual text or a listing. Use the save-listener
  subscription above and reject results for a changed buffer. Out of
  scope until that subscription and diagnostics surface exist.
- **Parinfer** (later, optional): a `ClojureMode.parinfer` preference
  running the two transformation functions on edit. Deferred
  deliberately: it changes every edit path and should only land after
  Phases 1–2 are stable, and it needs a Java port (parinfer-rust via JNI,
  or a small hand-written port — the algorithm is ~300 lines).
- **ClojureScript**: use the same client with an explicitly configured
  shadow-cljs/piggieback runtime and its namespace behavior. A common
  mode covers `clj`/`cljs`/`cljc`; Phase 1 already handles their
  conditional/namespaced-map source syntax. Choose the CLJS
  runtime/session within the project's connection explicitly.
  A `.cljs` suffix alone cannot turn a JVM session into a
  CLJS session. Runtime selection and namespace behavior need separate
  tests rather than being assumed free after Phase 4.

**Tests.** Loading a file with a throwing expression inside
`(comment ...)` must leave that body unevaluated and send the original file text.
An explicit region eval inside the comment sends that selected source.
Check inline-result invalidation on edit, undo and reload, including a
late server response, and save-listener cleanup if diagnostics are enabled.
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

## Order and dependencies

The phase numbers identify scope; this table defines delivery order. The
first tooling milestone is completion, eldoc, docs and definition lookup
against an explicitly connected CLJ runtime. Macroexpansion and inspection
follow within 5b, with the inspector last.

| Order | Phase | Depends on |
|---|---|---|
| 1 | 5a — shared completion API, popup, command and removable watchers | bring forward core text revision (change 15); deterministic async test provider, no Clojure/runtime dependency |
| 2 | 1 — reader, mode, motions, indent, tags | 5a's text revision; shared motion/deletion coordinator with result-based literal deletion and token-boundary selection extension, scoped indentation preparation and complete formatter lifecycle, Scheme span scanner/form grouper sharing recognition helpers with step 13 in whichever order they land, nested block-comment depth in `SchemeFormatter`, formatter-owned opaque-line predicate, fence precedence and isolation check; pair table explicitly empty |
| 3 | 3 — nREPL client, REPL buffer | 1; buffer-owned input policy, event-path input gating separate from eval activity, a REPL `PairMatcher` over the separate source view (no core change), undo-record rebasing for transcript writes above the active input; no Phase 2 dependency; pairing requires separate 1p integration |
| 4 | 4a — namespace awareness and explicit initialization | 3; the namespace-awareness portion of Phase 4, including readiness, cancellation and missing-namespace acceptance; existing-runtime connect is sufficient |
| 5 | 5b — Clojure completion, eldoc, docs, navigation, macroexpansion and inspection | 5a, 1, 3, 4a; capability discovery, captured namespace/dialect and read-only lookup rules; no jack-in/reload/test-runner dependency |
| 6 | 4b — jack-in, reload and test runner | 3, 4a; the remaining Phase 4 work |
| 7 | 2 — structural editing | 1; shared structural command registrations; per-buffer just-typed delimiter record in the insertion coordinator |
| 8 | 1p — Clojure typed-pair integration | 0, 1; `canPairAfter`, delimiter-role and selection-wrap policies; Phase 1 deletion/encoder/validation and stable closing-line indentation; pair table enabled atomically with them |
| 9 | 6 — polish | 1–5, including both parts of 4 and 5; save subscriptions for optional diagnostics |
| independent | 0 — electric pairs, `ELECTRIC-PAIRS.md`, core | nothing; required only for 1p, not for the first tooling milestone |

Phase 5a starts immediately. Its completion contract and popup are verified
with a test provider before a language/runtime is available; 5b supplies
Clojure candidates and the remaining tooling once the reader, connection
and namespace requirements exist. The 4a/4b labels split the existing Phase
4 scope, preserving all behavior and acceptance cases. Tests for namespace
support land with 4a; launcher/reload/test-runner tests land with 4b.

Phase 0 is shared typed-pair work with its own plan. Phases 1–2 supply
reader/motion and structural-editing behavior independently; their edit
invariants do not come from auto-pairing. Test the composition when both
are available. Phase 1 ships an empty pair table and its reusable string
encoder/reader validation. Phase 1p installs all safety hooks and then
enables the table in the same reviewable change, without requiring
Phase 2. Phase 3's input policy is also independent of Phase 2.
Phases 1–2 need no runtime, including the explicitly scoped
Scheme motion backend. Phase 3 remains the runtime risk center: bencode,
the socket lifecycle and the fake-server test de-risk Clojure integration
before 5b uses it. Core integration work is itemized below rather than
assumed to be extension-local. Eldoc/doc/goto can land independently of
the popup within 5b, with their own notification lifecycle and asynchronous
lookup, if completion integration takes longer.

## Core changes (the short list)

1. **Phase 0: electric pairs** — `ELECTRIC-PAIRS.md` in full: the
   `ElectricPairs` handler under `EditCommands.insertNormalChar`,
   `Mode.getPairs()`, the rule set (type-over, balance, backspace,
   Enter, selection wrap), one undo step, vim `.` and macro replay.
   Shared typed-character behavior for all participating modes.
2. Phase 1: make Markdown fence-name lookup favor later registrations,
   with tests for the Clojure override and built-in Lisp fallback.
   Keep the existing built-in fence names; there are no Clojure aliases
   on `LISP_MODE` to remove.
3. Phase 1: extend `build.clj`'s `extension-packages` with both Clojure
   packages (slash/dotted encodings), plus negative isolation tests.
4. Phases 1–2: shared `StructuralEditing` mode capability and unprefixed
   command dispatch. Migrate existing Lisp motion registrations once in
   core; keep Lisp, Scheme and Clojure algorithms in their respective
   backends, and register new shared structural names only in core.
   Preserve static Lisp motion entry points as dispatcher wrappers for
   ABCL, and include the new Scheme form scanner/basic motion backend
   as explicit sibling-extension work in Phase 1. Step 13's context cursor
   supplies no tokens; the new Scheme scanner shares recognition helpers
   with it and owns its additional datum/form grammar.
5. Phase 5a: an async in-buffer completion hook on `Mode` with cancellation,
   immutable request context and completion UI through existing
   `CaretPopup` ownership, keymap and replacement APIs. Extend core popup
   dispatch with opt-in text-entry keys in simple/Vim insert modes, and
   prefix-edit retention through the command lifecycle; current popup
   gating alone cannot support completion there.
   The hook returns a completion stage, never a blocking candidate list.
6. Phase 5a: add view-watcher removal to the existing registration API.
   Reuse `Buffer.Follower` for edits; no replacement global hooks or new
   caret/edit event system is required.
7. Phase 6, only with save-triggered diagnostics: independent,
   closeable after-save subscriptions alongside existing ABCL hooks.
8. Typed-pair integration: a contextual opener-left-boundary hook such
   as `Mode.canPairAfter`, preserving the current default quote guard.
   Include delimiter-role checks for Backspace/Enter and a mode selection
   wrapping policy for the WRAP branch. Clojure supplies reader/literal
   handling; do not weaken identifier rules or rely on a skipped override.
9. Phase 1: replace the global `STATE_DISABLED` comparison in lexical
   queries with the formatter-owned opaque-line predicate, preserving
   C's pairing behavior without imposing its flag encoding on other modes.
10. Phase 1: scoped indentation preparation around core line/region
    indentation, with default no-op behavior. Clojure's prepared form
    index survives managed leading-whitespace edits within that scope.
11. Phase 1: consult per-mode token-safe deletion inside core Backspace/
    Delete coordinators used by Vim replay and direct commands. Phase 2
    adds strict editing/repair actions through that path; key bindings
    alone implement neither policy.
12. Phase 3: buffer-owned editable-range and CODE/RAW_STDIN policy, queried
    by all core user mutation paths and all views of that buffer. This supplies
    raw-input bypass independently of Phase 2 or an editor-local counter.
    Enforce it on the Dispatcher/key-event path while nREPL eval activity
    is tracked separately from `Buffer.isBusy`, and at mutation boundaries
    for paste/register, Tab/indent, kill/cut, Vim operators, selection edits
    and undo/replay. Separate privileged protocol output from user edits;
    rejected cross-boundary operations leave text and undo state untouched.
13. Phase 3: when a privileged transcript write inserts lines above
    them, rebase pending undo records: every saved line number and every
    saved buffer line count, in both undo and redo state, including
    records inside compound edits (`UndoInsertString` derives its range
    from the saved line count). Asynchronous output then never drops or
    misdirects the active input's undo history. REPL matching needs no
    core change: it uses the existing `Mode.getPairMatcher()`.
14. Phase 1: centralize all formatter installations/replacements, including
    unchanged-mode and file-open paths, with no-op disposal defaults.
    Forward disposal to owned embedded formatters, keep embedded Clojure
    formatting index-free, and release installed providers on disposal.
15. Phase 5a (brought forward from Phase 1): monotonic buffer text revision
    independent of restorable `modCount`, advanced by all mutation paths
    including undo/reload, for
    coherent immutable snapshots and stale-result checks.
16. Phase 2: a per-buffer provisional-delimiter record, (position, text
    revision), set by the shared insertion coordinator only for a
    delimiter typed alone, never for a generated pair, and cleared by any
    other command, so strict Backspace can
    take back a just-typed delimiter consistently in live keys, Vim `.`
    replay and macros.
17. Phase 5a: the shared unprefixed `completeAtPoint` command, dispatching
    to `Mode.getCompletions`; no mode registers its own trigger.

The remaining Clojure implementation is extension-local. Using
`AbstractMode` avoids changing Lisp's final hooks; a direct
`CommandInterpreterBuffer` REPL avoids Common Lisp shell discovery;
keeping `NreplClient` local avoids replacing the global language client.
The extended `bb check-core` check enforces the Clojure package boundary.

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

## Feasibility study: implementing the extension in Clojure

Research date: 2026-11-13. This section explores an alternative implementation;
it does **not** adopt it, change the Java implementation above, or change any
phase, dependency, behavior, command name or acceptance criterion.

**Technically feasible, with a small Java shell.** Most extension logic could
be Clojure: reader/index construction, indentation rules, structural edit
calculations, tag extraction, nREPL routing and tooling. Keep stable Java
classes at j's inheritance and registration boundaries. A packaged experiment
confirmed this arrangement against j's actual mode, formatter and command
APIs. It did not implement the language mode or establish its performance.

There is also a potential **distribution blocker** to resolve before choosing
this approach. Core source headers license j under GPL-2.0-or-later; the
[Clojure distribution uses EPL-1.0](https://clojure.org/community/license).
The [Eclipse EPL-1.0 FAQ, question 32](https://www.eclipse.org/legal/epl/faq/)
identifies incompatibility with GPL combinations involving linking. This needs
a qualified licensing assessment of the proposed extension and distribution,
including any applicable permissions or exceptions. Separate jars, optional
installation and AOT compilation do not by themselves establish compatibility.
Do not assume j can simply be relicensed: its existing contributors' rights
matter. The technical options below are conditional on resolving this issue;
each additional library also needs its own license review.

### Implementation choices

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

### API boundaries and ownership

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

### Bootstrap, packaging and classloaders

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

The actual [extension loader](../src/org/armedbear/j/extension/Extensions.java)
has three important consequences:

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

### Libraries help, but do not supply the editor model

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
hand-written protocol code. This is a substantive departure from the current
dependency-free plan, confined to this alternative. Pin and test dependencies;
bound incoming data and validate the indent-spec schema rather than accepting
arbitrary values. Data parsing must not invoke project code.

The high-level [nrepl.core client](https://github.com/nrepl/nrepl/blob/master/src/clojure/nrepl/core.clj)
uses lazy, blocking response sequences and request-id/done filtering. Do not
realize these on the EDT or assume a per-request sequence handles late output.
Use one owned receive/router loop, potentially over the library transport,
with the plan's explicit request/session ownership. `need-input`, output after
`done`, disconnect completion, cancellation, bounded logs and namespace/dialect
checks still require the planned behavior. A library is not evidence that
those cases are solved. Test against both the fake server and real nREPL.

**Runtime separation.** The editor's implementation runtime must stay separate
from the user's project runtime. Never add project dependencies to the
extension loader, `require` project namespaces in j, or host jack-in's server
inside the editor. Remote CLJ/CLJS dialect and nREPL capability handling remain
necessary even though the client itself is written in Clojure. The editor's
own development REPL, if offered later, would be a distinct opt-in facility,
not the project connection.

### Concurrency, latency and maintenance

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

### Evidence, estimated effort and decision gates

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
- Putting Clojure in the parent made both children resolve the same runtime,
  demonstrating the parent-first isolation limitation.
- Initializing the child runtime with the application's context loader failed,
  demonstrating why bootstrap loader scope is required.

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
