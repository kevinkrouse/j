# Word highlight: all occurrences of the word under the caret

Passive highlighting of every whole-word occurrence, in the current buffer, of the
word the caret sits on. Modeled on VS Code's textual wordHighlighter
(`wordHighlighter.ts` + `textualHighlightProvider.ts`), built on j's existing
hlsearch machinery. Branch: `highlight-word`.

## Behavior contract

- After the caret has been still for `DEBOUNCE_MILLIS` (100 ms), the word under it
  is found with `Mode.getIdentifier(dot)` — the mode's own identifier rules,
  including Lisp's `:keywords`. Where the mode finds no identifier (plain
  punctuation, whitespace, past EOL) → no highlights.
- Matches are whole-word, case-sensitive: a `Search` with
  `wholeWordsOnly=true, ignoreCase=false`, painted per line with
  `matchesOnLine(mode, line)` — exactly how hlsearch paints.
- Subtle translucent grey background, its own color, never the search color.
- Marks in the vertical scroll bar, like search marks.
- No requery when the caret moves within the highlights: if the word under the
  new caret position equals the currently highlighted word, keep the highlights,
  restart nothing (VS Code's `isValid` word-range trick).
- Any buffer edit cancels the pending computation and clears the highlights
  (VS Code stops on typing; we cancel instead of requerying).
- Not a search: `n`/`N`, `lastSearch`, and the search's scroll marks are
  untouched. The layers coexist: word highlight painted under search matches,
  search under the incsearch caret match.
- Suppressed while a selection spans more than one line or reaches outside the
  word at the dot (VS Code's "selection must surround one word at most").
  A selection inside one word (double-click) still highlights it.
- Off unless `highlightWordUnderCursor` is true (default true).

## Design (revised after review)

Review findings folded in: full repaint on clear (`repaintDisplay()` sets the
REPAINT flag + scrollbar, Editor.java:1854); snapshot dot/mark by line identity +
offset, never the live mutable `Position`; selection checked before the
same-word keep path; double-click parks dot *after* the word, so a selection
looks up the identifier at `end-1` and requires containment; mode and
enablement revalidated on every observation; follower callbacks run under the
buffer write lock → marshal to EDT, generation-guarded so a queued cancel
cannot kill newer work; `setText()` replaces lines without modCount → guard on
`firstLine` identity too; WORD scroll-mark budget measured independently of
SEARCH's.

Edit policy: an edit cancels the pending computation and clears; nothing is
looked for until the caret moves again (VS Code's behavior, and the user's
"cancel in-flight on edit"). Edits in this window are seen in the observation
snapshot (modCount moved); edits in another window, and reloads, arrive
through the buffer follower, on whichever thread made them (text edits under
the write lock, reloads after it), marshalled to the EDT only when the caller
is not already there. The follower clears but leaves `seen` alone: the edit's
own caret and mark updates (a delete clearing the selection, a reload
restoring the caret) are not navigation, and the next observation's modCount
move is what ends the wait. An edit that lands while the timer is armed is
caught again in `compute()` by the scheduled modCount, checked under the same
read lock as the publication: the word it was going to look for may be gone.
One accepted wrinkle: the first caret move after a sibling-window edit is read
as "same edit, still nothing" and does not schedule — the second move does.
Distinguishing a caret that moved because of typing from one that moved by
navigation isn't possible from the observation alone, and re-highlighting
while typing is the worse failure.

### New file: `src/org/armedbear/j/WordHighlighter.java`

One per `Editor`, lazily created in `commandRan()`. Published state: buffer,
firstLine, mode, word, `Search(word, false, true)` (literal, case-sensitive,
mode-delimited whole words), modCount. Observation snapshot (values, not live
objects): buffer, firstLine, mode, dot line-identity + offset, mark
line-identity + offset + presence, modCount. One-shot `javax.swing.Timer`
(100 ms, pattern `MarkdownFences`), created lazily.

Entry points (all EDT):

- `onCommand(Editor)` — from `Editor.commandRan()` (Editor.java:1340) AND
  `Editor.updateDisplay()` (covers click-inside-selection
  Dispatcher.java:387-405 and scroll-bar mark jumps, which skip
  `commandRan`). Order matters:
  1. property off or null dot (image views) → clear + repaint;
  2. modCount moved → clear + repaint, update snapshot, return (no reschedule);
  3. snapshot unchanged → return (cheap; fires on every handled event);
  4. buffer/firstLine changed → clear;
  5. selection-aware word at dot equals published word → keep, update
     snapshot, return (covers caret within the word AND onto another
     occurrence — VS Code's `isValid`);
  6. else clear + repaint, update snapshot, `timer.restart()`.
- Timer fires → `compute()`: recheck property, resolve word (selection rule +
  `Mode.getIdentifier` under `lockRead`), publish, `repaintDisplay()`.
- Word resolution: caret only → `getIdentifier(dot)` (null on punctuation/EOL;
  no preceding-word fallback). Selection: same line, nonempty → identifier at
  `end-1`, then require the selection inside the word's range (double-click
  parks dot at the exclusive end). Multi-line/block → null.
- `Buffer.Follower` registered only while published: `textChanged`/`reloaded`
  (covers other-window edits, undo, reload; runs under write lock) →
  `invokeLater` generation-guarded clear.
- `dispose()` on `Editor.removeEditor(s)` — stop timer, unregister follower.

Exposed state (via Editor, null-safe when no highlighter yet):

- `getWordHighlightMatches(Line)` — null unless published and
  `modCount`/`firstLine` still match (covers `setText` and undo-restored
  modCount).
- `getWordHighlightMatcher()` — key `(buffer, firstLine, mode, word)`.

### `Editor.java`

- Field `WordHighlighter wordHighlighter` + lazy getter `wordHighlighter()`,
  which returns null once `wordHighlighterDisposed` is set (a closed window
  stays closed: `commandRan()` still runs once after the command that closed
  it). `commandRan()` calls `onCommand()` through the getter, so the first
  command creates the highlighter even when the property is off (the
  observation is what notices the preference). `updateDisplay()` observes
  through the field directly, never creating one.
- `disposeWordHighlighter()` sets the flag and disposes; called from
  `removeEditor`.
- Public getters delegating to it (`getWordHighlightMatches`,
  `getWordHighlightMatcher`), returning null when absent.

### `Display.java`

`highlightSearchMatches` (Display.java:3667) gains one line: fill
`editor.getWordHighlightMatches(line)` with
`formatter.getWordHighlightBackgroundColor()` **before** the two search fills,
so search stays visually on top. `fillSpans` is already private and reusable.

### `Formatter.java`

`getWordHighlightBackgroundColor()`, mirroring `getSearchMatchBackgroundColor`
(Formatter.java:193): mode/global `COLOR_WORD_HIGHLIGHT_BACKGROUND`, else
`DefaultTheme.getColor("wordHighlightBackground")`.

### `DefaultTheme.java`

- Add `"wordHighlightBackground"` to `BUILT_IN_NAMES` (~line 204).
- Fallback (~line 505): `new Color(128, 128, 128, 80)` — translucent grey,
  subtle on both light and dark backgrounds (VS Code uses `#575757` at 72 %
  alpha dark / 25 % light; one translucent grey covers both).
- No theme files touched: themes can add `color.wordHighlightBackground`
  later; the built-in fallback is the default everywhere.

### `Property.java`

- `HIGHLIGHT_WORD = createProperty("highlightWordUnderCursor", true)`.
- `COLOR_WORD_HIGHLIGHT_BACKGROUND = createProperty("color.wordHighlightBackground")`.

### `ScrollMarks.java`

- `Kind.WORD("Word")` placed **before** `SEARCH` (drawn under it); excluded in
  `changeLane()` like SEARCH/BOOKMARK.
- `Walk` gets a second matcher pass beside the search one: own budget
  (`WORD_TIME`, same 20 ms), own `wordTooSlow` flag, own mark list — a slow
  word scan never suppresses search marks and vice versa.
- `current()`/snapshot gain a `wordKey` equality check beside `searchKey`.
- `colors()`: `case WORD -> preference("color.scrollMarkWord",
  dark ? new Color(0x9a9a9a) : new Color(0x707070))` — a grey mark; the
  `vivid()` gold fallback used for search would make word marks
  indistinguishable from search marks.

### `doc/preferences.html`

Document `highlightWordUnderCursor`, `color.wordHighlightBackground`,
`color.scrollMarkWord` next to the `highlightSearchMatches` section.

## Explicit non-goals

- No LSP/semantic layer (j has none); textual whole-word only, like VS Code's
  fallback provider.
- No `n`/`N` navigation over these hits (user's call; may revisit).
- No cross-buffer/multi-window highlight propagation (VS Code `multiFile`).
- No focus-in trigger: a window shows highlights after its first command.

## Tests

`test/src/org/armedbear/j/WordHighlightTest.java`, following
`VimHlsearchTest` + `EditorHarness` (assert spans strings, not pixels). The
harness drives `Editor.wordHighlightNow()` (observe + compute without the
delay) and `wordHighlightObserve()` (observe only); two tests drive the real
Swing timer, waiting on its armed flag rather than sleeping: publication
after the rest, and an edit during the debounce cancelling it:

- word under caret → `"start-end ..."` spans on each matching line;
- caret on whitespace and past EOL → none (what counts as a word is the
  mode's: the Lisp test covers a colon that is part of one);
- case-sensitive: `foo` under caret does not highlight `Foo`;
- whole-word: `foo` does not match `foobar`;
- caret moved within an existing highlight (onto another occurrence) → same
  word kept, nothing cleared, nothing scheduled;
- edit clears (modCount guard), a fresh look reads the new text; replacing
  the buffer's lines clears (firstLine guard); buffer switch shows nothing
  until the next look; an edit's own caret/mark updates (delete of a
  selection) do not count as navigation;
- double-click-style single-word selection (dot at the exclusive end) → hits;
  multi-word and multi-line selections → none; vim visual selections take in
  their last character (`v3l` on `foo bar` reaches the space → none);
  turning a selection rectangular clears what is up;
- property off → nothing; off again while highlights are up → the next
  observation clears them;
- not a search: lastSearch null, no search spans; coexists with vim hlsearch
  spans and both scrollbar kinds; `:nohlsearch` takes the search's away and
  leaves the word's; `n` still walks the search;
- scroll marks: Kind.WORD marks on the match lines, fresh until the word
  changes, and a zero word budget drops them without touching search marks.
