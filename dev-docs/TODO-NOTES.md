# TODO notes in comments

Annotations like `TODO:`, `FIXME:`, `NOTE:` inside comments get three things:
a severity-colored highlight on the keyword, a mark on the scrollbar, and
commands to list them in the file, a directory, or the project. User docs go
to `doc/commands.html`, `doc/preferences.html` and `doc/themes.html` as each
phase lands.

## What others do

**todo-comments.nvim.** The closest model. Keywords are a table of
`FIX = { color = "error", alt = { "FIXME", "BUG", "FIXIT", "ISSUE" } }`,
`TODO = { color = "info" }`, `WARN = { alt = { "WARNING", "XXX" } }`,
`NOTE = { alt = { "INFO" } }`: each keyword maps to a severity color and a set
of aliases. A match is `KEYWORD:` (the colon keeps `TODO` in prose from
matching) inside a comment. Highlight styles the keyword itself (bold, wide
background); signs column shows an icon per severity; `:TodoQuickFix` lists
the project through ripgrep with a `\b(KEYWORDS):` regex; `]t`/`[t` jump
between todos in the buffer.

**IntelliJ.** Two default patterns, `TODO` and `FIXME`, each a regex with a
case-sensitivity flag and an icon; custom patterns can be added. Comments are
indexed during project analysis and listed in a TODO tool window scoped to
project / current file / scope / changelist; clicking an item jumps. The
error stripe shows a tick per TODO next to errors and search hits.

**Todo Tree (VS Code).** Tags (`TODO`, `FIXME`, `DEBUG`, `BUG`, `NOTE`,
`HACK`, `WARNING`) plus tag groups; ripgrep finds them in the workspace and a
tree view shows them by file and by tag; custom highlight colors per tag;
refresh on save and on a git-change timer.

**VS Code built-in task tags.** Each language extension declares
`taskTags` (default `TODO`, `FIXME`); the Problems panel's `Tags` tab lists
them per file. No severity, no colors.

**hl-todo (Emacs).** `hl-todo-keyword-faces` maps keyword to face
(`("TODO" . "#DC2626")`); highlighting only, project search is delegated to
`rgrep` (`hl-todo-rgrep`).

Taken here: todo-comments' keyword/alias/severity table and its
`KEYWORD:` match; IntelliJ's per-file and project scopes for the list;
todo-comments' in-buffer next/prev jump (commands only, no keys: those are
reserved for the future diagnostic navigation that will include todos).
Skipped: icons (no patched-font requirement), multiline TODO continuation
(IntelliJ indents following lines into one item; every line's own keyword
still matches under the simple rule, which is enough), per-tag tree views.

## Facts it rests on

- Highlighting is per-mode: each `Formatter.formatLine` builds a
  `LineSegmentList` of `(text, begin, end, format)` segments; `format` is a
  small int the mode's `FormatTable` maps to a color (`Formatter.java:288`).
  Format ids must stay below 128 (`FormatTable.java:73`).
- Sub-tokens inside a token already exist: `Formatter.addEscapedSegment`
  (`Formatter.java:514-527`) splits one segment by `Escapes.Span`s, but a
  span carries only `boolean error`, so it supports two sub-formats, not one
  per severity. `Escapes.Span`'s constructor is package-private
  (`Escapes.java:47-56`), so mode formatters can't build spans. The private
  static `piece(...)` (`Formatter.java:~565`) is reachable from a new
  `Formatter` helper, which is where the shared scan belongs.
- Comment tokens are NOT emitted in one place per mode:
  - Java `endToken` `:296-317` (C and JS reuse JavaFormatter; CFormatter
    `:35-36` and HtmlFormatter `:39` number their ids after
    `JAVA_FORMAT_LAST = 11` at `:58`).
  - HTML does not extend JavaFormatter: only `<script>` lines go through
    `javaFormatter.formatLine` (`HtmlFormatter.java:120-130`); its own
    `<!-- -->` comments are emitted at `:124` (whole line), `:203` (closing
    `-->`) and `:368` (`endLine`) — three places. HTML shares Java's format
    table (`:613-616`), so it can reuse Java's new ids.
  - Markdown emits no segments: it fills a per-character `formats[]` array
    (`set(i, stop, COMMENT)` at `:454`, `:456`, `:1159`), so it needs a
    variant that overwrites a `formats[]` range, not a segment splitter.
  - XML emits comments at `:147` and also on the `suppressed != 0` path at
    `:129`. Makefile has two sites: `endToken` `:73` and `addToken` `:95`
    (lines starting with `#`). Perl, Shell and Makefile call
    `addSegment(String, format)` with a separate token string, so the helper
    takes `begin=0, end=len` there.
- `FormatTable.resolve` (`:236-254`) checks preferences along every chain,
  fallbacks included, before any `DefaultTheme` built-in: a theme's
  `color.comment` preference beats `DefaultTheme`'s color for a format
  registered with the `"comment"` fallback. Every `themes/*` file sets
  `color.comment`, and `FormatTableTest.aFallbacksPreferencesBeatDefaultTheme`
  (`:150-156`) pins this. So the new formats must be registered with no
  fallback, as Markdown's `todo` is (`MarkdownFormatter.java:1296`).
- The shared style name `todo` is currently Markdown's task-state color:
  `DefaultTheme.SHARED_COLORS` `{ "todo", 0x9a6700, 0xe3b341 }`
  (`DefaultTheme.java:145`), `addEntryFromPrefs(TODO, "todo")`
  (`MarkdownFormatter.java:1296`, format id `TODO = 22` at `:75`, used for
  `- [ ]` boxes and marks at `:873`), `color.todo` in all 30 `themes/*`
  files, `doc/themes.html:58`, `doc/markdownmode.html:165`,
  `dev-docs/MARKDOWN-MODE.md:81,148,441`, the golden file
  `test/golden/sample.md.golden:9` (`todo"[ ]"`; `GoldenTest.segments` prints
  `entry.getName()`, so it must be regenerated with `GOLDEN_UPDATE=1`), and
  tests (`FormatTableTest.java:152-155`, `MarkdownFormatterTest.java:176,188,198`).
  Phase 0 renames it to `todoItem`. `MarkdownTasks.java`'s `"todo"` strings
  (`:99,:171`) are the task *state* name (`task todo` command), not the color
  name: they stay.
- Markdown fenced code re-encodes embedded formats with
  `EMBED_FORMAT = (1 << 12) - 1` (`MarkdownFormatter.java:109-111`), so ids
  under 4096 also color inside fenced blocks for free. After Java's bump to
  14 the highest ids are 25 (HTML) and 35 (Markdown), well under 128.
- Scrollbar marks: `ScrollMarks.java` rebuilds a snapshot per editor on
  staleness (`modCount` covers edits, `:150-166`); `Kind` (`:43-62`) is an
  enum whose ordinal is paint priority and whose `changeLane()` decides lane
  vs full width; `Walk.run()` (`:296-352`) is one pass over the lines. The
  search source's 20 ms deadline and `searchTooSlow` flag
  (`SEARCH_TIME` `:77`, `:263-268`, `:310-315`) are keyed to the search
  matcher and clear `searchMarks` when tripped — a second source needs its
  own deadline and its own too-slow flag. Colors come from an exhaustive
  `switch` over `Kind` reading `color.scrollMark*` prefs (`:647-689`);
  `ScrollMarksTest` and `VerticalScrollBar.colors` size by
  `Kind.values().length`, so new kinds don't break them. There is no
  `isInCommentState`: per-line comment membership comes from
  `Mode.lexicalContexts(buffer, line, end)` (`Mode.java:~585`, implemented by
  Java, CSS, Lisp, Markdown, Properties, Python, Shell, XML) or the point
  query `Mode.lexicalContext`.
- Project search: `FindInFiles` is `public final` (`FindInFiles.java:50`) and
  its per-line test is `find(s)`/`findDelimited(s, mode)` (`:478`), all
  `final` in `Search` (`Search.java:176,220,224`); `processFile` (`:469`),
  `searchFile` (`:442`) and `processFileInternal` (`:566`) are private. There
  is no per-line seam to override by subclassing — one must be added. It does
  already provide PROJECT/DIRECTORY/OPEN_FILES scopes (`:120-128`),
  gitignore-aware walking through `ProjectFiles.Walker` (`:400-413`), binary
  and unreadable skips, background execution, and clickable results in
  `ListOccurrencesInFilesBuffer`. `ListOccurrencesBuffer.gotoSource` places
  the caret by cloning the buffer's `Search` and calling `s.find(mode, dot)`
  (`:207-212`), so a todo search must also carry a keyword regex as its
  pattern.
- Commands: `CommandTable.add(name, run)` (`:817`), keymap defaults in
  `KeyMap.java` (search keys `:233-247`), docs in `doc/commands.html` then
  `bb command-summaries`. `Ctrl-Alt D` is free globally but bound in Lisp
  modes (`LispMode.java:109` `downList`, `LispShellMode.java:107`
  `describe`), which shadow it there. `Ctrl-Alt J/K` are unbound and stay
  that way: reserved for the future `nextDiagnostic`/`previousDiagnostic`,
  which will include todos.
- Preferences: no list type; comma-separated strings split by the caller
  (`extension/Extensions.java:314-323` is the pattern).
  `Property.createProperty(key, default)` for a string with a default.

## Design

**Rename `todo` → `todoItem` (phase 0).** Markdown's task-state color takes
the name `todo`, which the annotation family should not share. The rename
touches: `DefaultTheme.SHARED_COLORS` entry, `MarkdownFormatter`'s
`addEntryFromPrefs(TODO, "todo")` (the format id `TODO = 22` becomes
`TODO_ITEM = 22`), `color.todo` → `color.todoItem` in all 30 `themes/*`
files, `doc/themes.html:58`, `doc/markdownmode.html:165`,
`dev-docs/MARKDOWN-MODE.md:81,148,441`, the golden file
`test/golden/sample.md.golden` (regenerate with `GOLDEN_UPDATE=1`), and the
tests that name the style (`FormatTableTest.java:152-155`,
`MarkdownFormatterTest.java:176,188,198`). `MarkdownTasks.java`'s `"todo"`
strings are the task-state command word, not the color name, and stay. No
migration: a user's stale `color.todo` simply stops resolving and the
`DefaultTheme` fallback applies. Phase 1 doesn't technically depend on this
(no name collision exists), but the family reads better after it.

**Keywords and match rule.** One preference, `todoKeywords`, a
comma-separated list of `KEYWORD[:SEVERITY]`, default

```
TODO,FIXME:ERROR,BUG:ERROR,HACK:WARN,XXX:WARN,NOTE,INFO
```

Severity is one of `ERROR`, `WARN`, `INFO` (default `INFO`), mapping to three
new shared colors `color.todoError` (red), `color.todoWarn` (yellow),
`color.todoInfo` (blue) — three severities, not five: INFO/NOTE share blue,
BUG/XXX ride ERROR/WARN.

The match rule is todo-comments' colon rule, used identically in all three
phases: a keyword matches inside a comment at a word boundary,
case-sensitive, followed by `:` — `TODO:`, `FIXME:`. No colon, no match:
`// see the NOTE` and `// TODO fix` don't match. That is the whole
false-positive story, and it makes the highlight, the marks and the search
regex (`\b(TODO|FIXME|...):`) agree by construction. One compiled regex per
severity, `Matcher.find` over the comment text; no pre-check (an
uppercase-letter scan filters almost nothing).

**Highlight (phase 1).** The split happens once, in `Formatter.addSegment`:
every mode's segments funnel through its four overloads, so the 6-argument
one checks `FormatTable.isCommentFormat(format)` and, for a comment format,
splits the segment at the keyword hits `TodoKeywords.scan` finds, the
keyword piece in the severity's format. No mode registers anything:
`FormatTable.todoSeverityFormats()` adds the three shared entries itself,
lazily on the first comment line, under the fixed ids `TODO_ERROR`/`TODO_WARN`/
`TODO_INFO` (120-122, above every mode's own and under the lookup array's
limit), with no fallback -- a `"comment"` fallback would let every theme's
`color.comment` preference beat the built-in severity color. A late entry
rebuilds the lookup array (`addEntry` handles `list == null`). Markdown
needs nothing extra: its `formats[]` array is emitted through the same
`addSegment`, and fenced code re-encodes embedded ids under 4096, so
severity ids under 128 color inside fenced blocks for free. Themes need no
new files: `DefaultTheme.SHARED_COLORS` gets the three light/dark pairs,
and `doc/themes.html` lists the names. The result buffer formatters
(CheckPath, ListOccurrences, Diff, VCS log/status, Jdb) register
`"comment"` too but hold no source comments; the scan costs them one regex
pass per comment line. Extension formatters (Tcl, Asm, Autoconf, Verilog,
VHDL, Scheme) are out of scope: their comments keep the comment color.

**Scrollbar marks (phase 2).** Three new `Kind`s, `TODO_ERROR`, `TODO_WARN`,
`TODO_INFO`, inserted before `SEARCH` so search hits paint on top, full width
like SEARCH and BOOKMARK (added to `changeLane()`'s exclusion list). `Walk`
gets its own source: per line, `TodoKeywords.scan` the line text; when a
keyword matches, confirm it's inside a comment via `TodoSearch.contexts`
(one bulk pass up to the last hit; a formatter that cannot answer in bulk
falls back to the mode's comment markers, and a mode with no marker at all
accepts the match — the highlight is the authority, the marks are a
locator). Guard it with its own 20 ms deadline (`TODO_TIME`) and its
own too-slow flag, separate from the search source's, so a slow todo scan
never suppresses search marks. One mark per hit, the keyword and colon as
tooltip text. Colors: `case TODO_ERROR -> todoColor("color.scrollMarkTodoError",
"todoError", dark)`, the shared severity color made vivid like a search mark.
Edits already invalidate the snapshot through `modCount`; no new repaint
trigger is needed.

**Find commands (phase 3).**
- A seam in `FindInFiles`: a `BiPredicate<Line, Mode> lineMatcher` field
  that the file-reading path (`processFile`, each line as a `TextLine`,
  the file read as its own mode via `ModeList.getModeForFileName`), the
  in-memory paths (`findMatchingLine` for the first hit) and
  `processFileInternal`'s occurrence walk consult, defaulting to today's
  `find(s)`/`findDelimited(s, mode)`. `FindInFiles` stays `final`. The
  dialog launch is extracted as `startSearch(editor, search)`.
- `listTodos` (Ctrl-Alt D): `TodoSearch.listTodos` builds a `FindInFiles`
  with the matcher set to `TodoSearch.lineMatches` (the mode's formatter
  answers lexical contexts from the line alone, else the mode's comment
  markers guess line-locally, so a keyword in a block comment continued
  from the line before is missed in files, as in Markdown's fenced code),
  the pattern set to `TodoKeywords.regex` so `gotoSource` lands the caret
  on the keyword, `highlightsMatches` off so the jump does not make the
  keyword regex the last search (its pattern matches prose too; the dot
  and mark show the one match), and scope PROJECT when the
  buffer has a project root, else its directory with subdirectories.
  Results, jumping, cancel and the status line come free from
  `ListOccurrencesInFilesBuffer`. Registered in `CommandTable`, a
  `populateSearchMenu` item and the action-finder `search` icon. In Lisp
  buffers Ctrl-Alt D stays `downList` (mode keymaps shadow the global);
  the command is still reachable from the menu and the action finder.
- `nextTodo` / `previousTodo`: in-buffer jumps, modeled on
  `nextChange`/`previousChange` (`KeyMap.java:222-223`), scanning
  forward/backward from the dot with `TodoSearch.contexts` for comment
  membership, landing on the keyword, wrapping with a status message. No
  keymap defaults: `Ctrl-Alt J/K` are reserved for the future
  `nextDiagnostic`/`previousDiagnostic`, which will subsume these once LSP
  diagnostics land.

**Out of scope:** icons and gutter signs, multiline item continuation,
per-tag tree views, TODO-specific LSP integration, writing a TODO insertion
command, extension-mode formatters.

## Phases and touch points

0. **Rename `todo` → `todoItem`**
   - `DefaultTheme.java:145` (`SHARED_COLORS`), `MarkdownFormatter.java:75`
     (`TODO` → `TODO_ITEM`), `:873`, `:1296`.
   - `color.todo` → `color.todoItem` in all 30 `themes/*` files.
   - `doc/themes.html:58`, `doc/markdownmode.html:165`,
     `dev-docs/MARKDOWN-MODE.md:81,148,441`.
   - Regenerate `test/golden/sample.md.golden` (`GOLDEN_UPDATE=1`).
   - Tests: `FormatTableTest.java:152-155`, `MarkdownFormatterTest.java`
     (`:176,188,198` and any other `todo(...)` run names).
1. **Highlight**
   - `Formatter.java`: the 6-argument `addSegment` splits a comment segment
     at the `TodoKeywords.scan` hits; the other three overloads route
     through it. `TodoKeywords.java` compiles the `todoKeywords` preference
     into one regex per severity, cached until the value changes.
     `FormatTable.isCommentFormat` and `todoSeverityFormats` answer from a
     name-index cache invalidated on `addEntry`.
   - `Property.java`: `TODO_KEYWORDS` with the default above.
   - `DefaultTheme.java`: `todoError`/`todoWarn`/`todoInfo` in
     `SHARED_COLORS` (light/dark pairs), registered with no fallback.
   - No mode formatter changes: `FormatTable.todoSeverityFormats()`
     registers the three shared entries lazily under fixed ids
     (120-122); `addEntry` rebuilds the lookup array for a late entry.
   - Tests: `TodoHighlightTest` (keyword inside `//`, `/* */` continued
     across lines, `KEYWORD:` vs bare `KEYWORD` in prose, case sensitivity,
     word boundary, keyword in a string not colored, two keywords on one
     line, XML/HTML/Python/Lisp/Makefile/Markdown comments, and a
     `color.comment`-set theme still shows the severity color);
     `MarkdownFencedCodeTest.aTodoInFencedJavaIsColoredAsInJavaMode`.
2. **Scrollbar**
   - `ScrollMarks.java`: three `Kind`s before `SEARCH`, `changeLane()`
     exclusions, `Walk` source with its own deadline and too-slow flag,
     lexicalContext comment check, colors switch, tooltip.
   - `doc/preferences.html`: `color.scrollMarkTodo*` rows;
     `dev-docs/SCROLLBAR-MARKS.md` colors table.
   - Tests in `ScrollMarksTest.java` modeled on the search-mark tests.
3. **Find**
   - `FindInFiles.java`: `lineMatcher` seam consulted by `processFile`,
     the in-memory paths and `processFileInternal`, defaulting to current
     behavior; the dialog launch extracted as `startSearch`.
   - `TodoSearch.java`: `lineMatches` (the matcher), `listTodos`,
     `nextTodo`/`previousTodo`.
   - `CommandTable` entries `listTodos`/`nextTodo`/`previousTodo`, `KeyMap`
     default for `listTodos` only (Ctrl-Alt D), search menu, action-finder
     icon.
   - `doc/commands.html` entries + `bb command-summaries`;
     `doc/preferences.html` for `todoKeywords`.
   - Tests (`TodoSearchTest`): the matcher per mode (comment yes, string
     and prose no, a mode that cannot say accepts); the regex and the scan
     agree line by line; `nextTodo`/`previousTodo` walk the hits, skip a
     keyword outside a comment, wrap with a status. The seam's default
     path is unchanged code, covered by the existing FindInFiles tests;
     the full `listTodos` launch is not unit-testable headless (a
     frameless editor NPEs in `FindInFiles.run`).
