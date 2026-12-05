# Search results toolbar: plan

Implemented. The `Button` item and icon `Switch` are in the transient
framework (`Transient`, `FilterBar`, `TransientPopup`); the results buffers'
chips are `ListOccurrencesFilters`; rerun is `rerunSearch` (Ctrl Enter) and
preview is the bound-window `SearchPreviewBuffer`, following the caret.
Tests: `ListOccurrencesFilterBarTest`.

The `ListOccurrencesBuffer` / `ListOccurrencesInFilesBuffer` results buffer
gets a filter bar (`org.armedbear.j.transients.FilterBar`, the chips strip
already used by dir mode and the git log) over the listing. Every chip is
bound to the buffer's own `Search` / `FindInFiles`, so editing a chip edits
the search that made the buffer, and **rerun** re-executes it in place.
Turning on **preview** opens a window bound under the results window (as
mail's message window is under its mailbox) showing the file the caret is
on, read-only, with the match highlighted, following the caret.

## What exists

- `FilterBar` (`transients/FilterBar.java`): chips from
  `Mode.getFilters(editor)`; `Switch` and `Option` items only, and only
  with a non-null `Binding` (the bar has no values of its own). A click
  toggles a switch or opens an option's chooser (`OptionField`);
  `FilterBar.refreshAll(buffer)` re-lays the bar in every window on the
  buffer. An option chip renders as a plain label (the key's letter lit
  blue, no separate key glyph) followed by a shaded box holding the value
  and a `▾`, or the live field when open; the label is never inside the
  shading. An icon chip (icon switch or button) shows the icon alone, no
  key glyph; a plain text switch keeps its key glyph.
- `Transient` items: `Switch`, `Option` (choosers `Cycle`, `Field`,
  `Pick`), `Command`, `Prefix`. No icon-bearing item exists yet.
- `ListOccurrencesBuffer` (single buffer): a status line at the top
  ("Pattern found in N lines"), then a `File:`/`Buffer:` line, then
  `OccurrenceLine`s; built by `createBuffer` walking `search.find` over
  the source buffer. `search` is final, mutable (`Search` has setters),
  and cloned where needed.
- `ListOccurrencesInFilesBuffer` (find-in-files output): built and filled
  by the `FindInFiles` background process (`FindInFiles.startSearch`
  makes a fresh buffer per search and kills the old one). `FindInFiles`
  extends `Replacement` extends `Search`; carries files pattern, scope,
  includeSubdirs, listEachOccurrence, mode, searchFilesInMemory,
  replaceWith.
- `FindDialog` options: pattern, ignore case, whole words, regex,
  (+experimental multiline), list occurrences. `FindInFilesDialog`:
  pattern, replace-with, files, search-in scope (Project / Current file's
  directory / Open files), default excludes, ignore case, whole words,
  mode, regex, confirm changes, include subdirs, search in memory, list
  occurrences.
- Bound window machinery: `Frame.showSecondary(primaryEditor, buffer,
  focus)` splits a window under the primary one and reuses it; a
  `ViewBuffer` with `setOwner(list)` is secondary to the list (mail's
  `MessageBuffer` is the model). `Frame.getBoundWindow` /
  `getPrimaryWindow` find it; killing the primary closes the bound window.
- Search match highlighting in any window comes free from
  `Editor.setLastSearch` + `Property.HIGHLIGHT_SEARCH_MATCHES`.
- Icons: `Icons.getIconFromFile(name)` renders `images/svg/<name>.svg`
  (16x16, `currentColor`), cached; `Icons.getIconFromFile(name, size,
  color)` tints.

## Design

### 1. Transient framework: `Button` and icon switches

`transients/Transient.java`:

- New `Button(String key, String name, String description, String icon,
  String command)` item in the `Item` permits list. It is an icon-only
  chip in the filter bar that runs a j command when clicked (and, in a
  popup, when its key is pressed). `command` is dispatched like a
  `Command`'s.
- `Switch` gains an optional `String icon` (compact constructor keeps the
  existing 4-arity record usable via a canonical ctor with 5 components;
  add `of(...)` overloads / keep `Switch.of` for the no-icon case). A
  switch with an icon is drawn as an icon chip: lit when on, dim when
  off; clicking toggles as a text switch does.

Existing `new Switch(key, name, description, binding)` call sites
(DirectoryMode, LogFilters) must be updated to the new canonical
constructor arity — mechanical, keep `Switch.of` factories for the
unbound form.

`transients/FilterBar.java`:

- `refresh()` accepts `Switch`/`Button` with an icon: the chip is the
  icon's width (icon size + padding) instead of text; `Chip` gains an
  `icon` field; `paintComponent` draws it via
  `Icons.getIconFromFile(name, ch, color)` — text color when set/on,
  blended-dim when unset/off.
- `clicked(x)`: a `Button` click runs its command through
  `editor.getDispatcher().actionPerformed(new ActionEvent(...))`, like
  `TransientPopup.run`. A `Switch` with an icon toggles (existing switch
  path).
- Tooltips: button → `name`/`description`.

`transients/TransientPopup.java`:

- `act(Item)`: `case Button b -> run(...)` — dispatch its command (popup
  closes unless it stays). `getToolTipText` and `addValue` handle
  `Button` (icon name shown as text in the popup's rows; the popup keeps
  drawing text, no icons there — the popup is a keyboard surface).

### 2. The results buffer's filters

New `mode/list/ListOccurrencesFilters.java` (package-private) builds the
items, each bound to the buffer in the editor (`editor.getBuffer()
instanceof ListOccurrencesBuffer lo`), mirroring `LogFilters`' binding
style:

| key | item | binding get/set |
|---|---|---|
| `p` | Option "pattern" `Field("find.pattern")` | `search.getPattern()` / `setPattern` (+ `setRE(null)` so it recompiles) |
| `r` | Option "replace" `Field("replace.replacement")` | only when `search instanceof Replacement` with non-null `getReplaceWith()`; get/set replaceWith |
| `f` | Option "files" `Field("findInFiles.files")` | only for `FindInFiles`; `getFiles()` / `setFiles` (invalid pattern: keep old, status message) |
| `s` | Option "search in" `Pick` (Project directory / Current file's directory / Open files) | only for `FindInFiles`; maps to `getScope()`/`setScope` (project root via `ProjectRoot.find`) |
| `x` | Switch "regex" `--regexp` | `isRegularExpression()` / `setRegularExpression` |
| `i` | Switch "ignore case" `--ignore-case` | `ignoreCase()` / `setIgnoreCase` |
| `w` | Switch "whole words" `--word` | `wholeWordsOnly()` / `setWholeWordsOnly` |
| `l` | Switch "list occurrences" `--each` | only for `FindInFiles`: `getListEachOccurrence()` / `setListEachOccurrence` |
| `v` | Switch "preview" `--preview`, icon `preview.svg` | `lo.isPreview()` / `lo.setPreview(editor, on)` |
| `Ctrl Enter` | Button "rerun", icon `refresh.svg`, command `rerunSearch` | — |

Keys are bare letters, mapped in `ListOccurrencesMode`: the letter runs
`listOccurrencesFilter <name>` (toggles a switch, or opens the option's
field over its chip); `Ctrl Enter` runs `rerunSearch`.

Notes:

- The listing shows no pattern/options header: the bar is the live,
  editable view of the search. The only line above the occurrences is the
  status line ("Pattern found in ..."), kept at the top and updated in
  place when the search runs again.
- Changing a value does **not** re-run the search by itself (rerun is
  explicit), except preview, which acts immediately. The live listing
  does reflect the new pattern's matches (the formatter clones the
  search), so toggling ignore case re-highlights without a rerun.
- `ListOccurrencesMode.getFilters(editor)` returns the items for any
  `ListOccurrencesBuffer` (both subclasses); `null` otherwise. The mode
  also gets `getTransient` unchanged (none today; the bar alone is the
  ask).
- Keys above are the bar's chip labels; they are not new keymap keys.
  (FilterBar chips show their item key; the keys are pressed nowhere
  else. If a keymap is wanted later, map them in `ListOccurrencesMode`
  to commands that call `FilterBar.choose`/toggle.)

### 3. Rerun

New command `rerunSearch` (`CommandTable`: `add("rerunSearch", e ->
ListOccurrencesBuffer.rerunSearch())`), run with the results buffer
current (the button's editor is the window showing it).

- **Single-buffer list** (`ListOccurrencesBuffer` with a source buffer):
  rebuild in place — `empty()`, re-append the `File:`/`Buffer:` line,
  re-walk `search.find` over the source buffer, renumber, reframe windows
  on it. The status line is prepended at the top, updated in place. If the
  source buffer is gone/unloaded, status message, leave the buffer as it
  was.
- **Find in files**: re-run the same `FindInFiles` search into the same
  buffer: `FindInFiles.rerun(editor, findInFiles, existingBuffer)` —
  cancel any still-running search first (`FindInFiles.getFindInFiles()`,
  `cancel()`), `outputBuffer.clearListing()` (empties and re-seeds the
  "Searching..." status line), then `Background.start("FindInFiles",
  search)` with `setOutputBuffer(existing)` instead of a new buffer.
  `startSearch` gains the "reuse this buffer" path; the old-buffer-kill
  logic is skipped when rerunning into the same one.
- The `Search` object is mutated by the bar's bindings, so rerun simply
  re-executes `search` as it now is. For find-in-files the `FindInFiles`
  object itself is the search; rerun reuses it (clone not needed — the
  running process is cancelled first).

### 4. Preview

State on `ListOccurrencesBuffer`: `private boolean preview` +
`isPreview()` / `setPreview(Editor, boolean)`.

On:

- `SearchPreviewBuffer` (new, `mode/list/`): a `ViewBuffer` owned by the
  list buffer (`setOwner`), mode = the source file's mode (so syntax and
  match highlighting work), read-only, title the file's name. Its lines
  are a copy of the file buffer's lines around the match (a window of
  context, e.g. the whole file is fine — it is a live copy via
  `setLines`; keep it simple: copy all lines).
- Shown with `editor.getFrame().showSecondary(listWindow, previewBuffer,
  false)` — focus stays in the list. The window is the list window's
  bound window, inside the same panel/split, not a new top-level split.
  A preview is a side pane: `SearchPreviewBuffer.secondaryVertical()` is
  true, so it splits beside the list, and `hidesLocationBar()` is true,
  so its window has no location bar of its own.
- The preview window gets `setLastSearch(searchCopy)` so matches
  highlight (same trick as `gotoSource`).

Follow the caret: `ListOccurrencesBuffer.afterCommand(editor)` — when
`preview` is on and the command moved dot onto an `OccurrenceLine`/
`FileLine` (cheap check: dot line changed since last follow), resolve
source file + line (the logic `findOccurrenceAtDot` already uses: walk
back to the `File: ` line / use `OccurrenceLine.getSourceLine`) and
refresh the preview buffer + place its caret on the source line. Use a
one-shot `Timer` (~100 ms, as `LogBuffer.FOLLOW_DELAY`) to coalesce.

Off: close the bound window (`Frame.closeEditor(bound)` after
`previewBuffer.kill()`), like mail does when the preview buffer is
replaced.

Killing the list buffer already closes its bound window (Buffer.kill /
Frame machinery handle paired buffers; ViewBuffer.kill defers to owner).

### 5. Icons

New `images/svg/preview.svg`: an eye, same house style as `search.svg` /
`refresh.svg` (16x16 viewBox, `currentColor`, stroke 1, round caps).
`refresh.svg` exists already — the rerun button uses it. The switches are
icon chips too: `regex.svg` (a dot and an asterisk), `ignore-case.svg`
(an A and an a), `whole-words.svg` (a dot between two brackets) and
`list-occurrences.svg` (three lines with a marked span each).

## Files

- `src/org/armedbear/j/transients/Transient.java` — `Button`, `Switch.icon`
- `src/org/armedbear/j/transients/FilterBar.java` — icon chips, button clicks
- `src/org/armedbear/j/transients/TransientPopup.java` — `Button` act/tooltip
- `src/org/armedbear/j/mode/dir/DirectoryMode.java`,
  `src/org/armedbear/j/vcs/log/LogFilters.java` — `Switch` ctor update
- `src/org/armedbear/j/mode/list/ListOccurrencesFilters.java` — new
- `src/org/armedbear/j/mode/list/ListOccurrencesMode.java` — `getFilters`
- `src/org/armedbear/j/mode/list/ListOccurrencesBuffer.java` — header
  factored out, preview state, `afterCommand` follow, `rerunSearch`
- `src/org/armedbear/j/mode/list/ListOccurrencesInFilesBuffer.java` —
  header factored out, rerun support
- `src/org/armedbear/j/mode/list/SearchPreviewBuffer.java` — new
- `src/org/armedbear/j/FindInFiles.java` — rerun-into-existing-buffer path
- `src/org/armedbear/j/CommandTable.java` — `rerunSearch`
- `src/org/armedbear/j/images/svg/preview.svg` — new
- `test/src/org/armedbear/j/transients/FilterBarTest.java` or a new
  `ListOccurrencesFilterBarTest` — bar present on a results buffer,
  toggles flip the search, rerun refills, preview opens/closes the bound
  window
- `TODO.md` — check off "show preview of the matched lines" and "update
  search options to redo the search"

## Order of work

1. Framework: `Button` + icon `Switch` + FilterBar/Popup rendering and
   clicks; update existing `Switch` call sites; existing transient tests
   green.
2. Filters + bindings + `getFilters`; rerun for the single-buffer list;
   rerun for find-in-files.
3. Preview buffer, follow, open/close.
4. Tests + docs.

## Risks / notes

- `Search` is mutable and shared (`editor.getLastSearch()` may be the
  same object); editing it from the bar edits the editor's last search
  too. Acceptable and arguably right (the bar edits "the search"); the
  formatter already clones per-buffer.
- `FindInFiles` holds a `frame` and an `editor` from the original
  invocation; rerun reuses them — results still land in the same output
  buffer, which is what we want.
- A running find-in-files must be cancelled before rerun, or two
  processes append to one buffer.
- `FilterBar` currently skips items without a binding; `Button` has none —
  the bar must not skip it (it is always "set" in its own way: no × chip).
- The preview copy is a snapshot; edits to the file while preview is open
  are not reflected until the caret re-visits the occurrence. Acceptable
  for v1.
