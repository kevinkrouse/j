# Visual whitespace: plan

Two settings, like nvim's `list` and `listchars`: `showWhitespace`, a
global boolean that turns the marks on and off, and `whitespaceStyle`, a
comma list saying which invisible characters of a line the display marks
and with what glyphs: its tabs, its spaces, its end, its trailing run.
`whitespaceStyle` is scoped like every other property: global in `prefs`,
per mode (`JavaMode.whitespaceStyle`), per buffer. They replace today's
`visibleTabs`, which is a global static that rewrites tabs into `^` in the
formatter (`Editor.tabsAreVisible`, `Utilities.makeTabsVisible`), and
nothing else. From TODO: "change setting to `visualWhitespace` similar to
nvim `listchars` setting — with a comma separated list of values:
`tabs,space,eol,trail`".

## What others do

**Vim and Neovim.** `list` turns the marks on; `listchars` is a comma list
of `name:value` pairs saying what to draw: `eol:$` (vim's default; nvim's
default is `tab:> ,trail:-,nbsp:+`, with no eol mark) at the end of every
line, `tab:>-` (a `>` in the tab's first cell, `-` in the rest; one
character is allowed too), `space:·` for every space, `trail:·` for the
spaces and tabs at a line's end, which wins over `space:` and `tab:`
there, and `extends:`/`precedes:` in the first and last column when the
line is scrolled sideways. The marks are drawn in `NonText`, a dim face,
and are display only: the buffer, the caret and `y` never see them. `list`
is local to a window and `listchars` global or window-local, so a mode or
an autocmd can set them per file.

**VS Code.** `editor.renderWhitespace`: `none`, `boundary` (spaces between
words, not leading or trailing), `selection`, `trailing`, `all`. The glyphs
are fixed — `·` for a space, `→` for a tab — and drawn in a dim color over
the selection. `renderControlCharacters` marks the C0 pictures separately.

**Emacs.** `whitespace-mode` with `whitespace-style`: a list naming `tabs`,
`trailing`, `space`, `newline-mark` and the like; each is a `display`
property that substitutes a face or a glyph at display time. Off by
default; `whitespace-mode` turns it on per buffer,
`global-whitespace-mode` everywhere.

**IntelliJ.** One checkbox, "Always show whitespace", drawing `·` and `→`
in a dim color, plus visual guides at fixed columns. No per-kind choice.

**Helix.** `whitespace.render`: `none`, `all`, `space`, `tab`, with a style
per kind. No end-of-line mark.

**What they agree on.** The marks are drawn, never inserted: the buffer,
the column mapping, copying and the caret are untouched. They are dimmer
than text, in their own color. Trailing whitespace gets its own kind, and
it wins over the plain space mark. There is a switch that turns them all
on, separate from what they look like; nvim scopes it per window and
emacs per buffer, VS Code and IntelliJ keep it global.

## For j

### The settings

```java
public static final Property SHOW_WHITESPACE = createProperty("showWhitespace", false);
public static final Property WHITESPACE_STYLE = createProperty("whitespaceStyle", "tabs,space,trail");
```

`SHOW_WHITESPACE` is a boolean in the boolean section, read with
`Editor.preferences().getBooleanProperty` — global only, like
`shareSearch`: the marks are an editor-wide display choice, and the
`showWhitespace` command toggles the preference itself, so one key press
marks every window at once. `WHITESPACE_STYLE` goes in the string section
next to `CONCEAL`, which it follows in every way: read with
`buffer.getStringProperty`, so `prefs`, `JavaMode.whitespaceStyle` and
`Buffer.setProperty` all reach it. The style says what the marks look
like; `showWhitespace` says whether they are drawn at all.

The style's value is a comma list of kinds, each optionally with its glyph:

| Kind | Bare default | With a value | Marks |
|---|---|---|---|
| `tabs` | `»` | `tabs:>` — first cell; a second character (`tabs:>-`) fills the tab's remaining cells | each tab, at its start column |
| `space` | `·` | `space:␣` | every space that is not trailing |
| `eol` | `↵` | `eol:$` | one cell past the line's last character |
| `trail` | `·` | `trail:~` | the spaces and tabs at the line's end, instead of their `tabs`/`space` marks |

`none` or the empty string marks nothing, whatever `showWhitespace` says.
Unknown names are ignored, as `conceal` ignores unknown kinds. A glyph the
font lacks (`canDisplay`, cached per font as `controlGlyphs` is) falls
back to an ASCII one, whether it is the default or one the user gave:
`tabs` `>`, its fill character a plain space, `space` and `trail` `.`,
`eol` `$`.

Parsing lives in a small immutable `WhitespaceStyle` — the four glyphs, or
null per kind — built once per distinct property string and kept in a
static map keyed by the string, so there is nothing to invalidate when
prefs or a buffer's property change. With `showWhitespace` off, a line
costs one boolean check; with it on, one map lookup and a null check.

### Drawing

Nothing is drawn while `showWhitespace` is off; the paint pass reads the
preference once, not per line. The marks then go on at paint time, over
the detabbed cells `formatLine` already lays out. `textArray` is never
rewritten, so `measureLine`, `getColumn`, `characterWidth`, the caret,
selection and `drawnText` are untouched — the whole geometry question the
`^` substitution sidesteps today by luck (`^` plus filler spaces keeps the
column count) simply does not arise.

A new `Display.drawWhitespaceMarkers(g2d, line, totalChars, y)`, called
beside `drawEndOfLine` in `paintTextLine` (Display.java:1790) and
`paintComponentInternal` (Display.java:3117) — both run whatever
`totalChars` is, so the eol mark survives on empty lines and lines
scrolled entirely off the left, which `drawText`'s `totalChars > 0` guard
would lose. Both calls come after `drawText`, so the marks show over the
selection and the current line's background, as nvim's do.

Which glyph, if any, belongs at a cell is one classifier, a method from
`(line, textArray, formatArray, i, style)` to the glyph or null, built
from the style and the line: the tab spans, the trailing run, the eol
column. `drawCharacterInCaret` consults the same classifier before its
early returns — it currently returns early on exactly the cells that
carry marks (`c == ' ' || c == '\t'`, and past the line's end), so the
mark under a block caret is drawn in the caret's inverted color from the
classifier, not from `textArray`. The eol mark is drawn there when the
caret is past the end.

The x of a mark comes from one left-to-right walk that mirrors
`drawControlShades` (Display.java:2687): the same run boundaries, the same
`runWidth`, `controlAdvance` and `HIDDEN` handling, so the marks line up
with the glyphs even in a proportional font, past concealed cells, and
across `endsOnColumn` runs. Within a run, a cell's x is the run's
`GlyphVector` position at that cell. Indexing `textArray` at `col - shift`
and multiplying by `charWidth` would not: cells are not fixed-width.
A run's consecutive marks are drawn as one shaped string, with
`layoutGlyphVector` when ligatures are on, the way text is: a font that
ligates the mark glyphs ligates them here too, so `tabs:>-` draws as one
long arrow. The shaped glyphs are clipped to the span of the cells they
mark, so a ligature joins its neighbors inside those cells and never
pushes a later mark off its own cell.

The classifier's inputs:

- **tabs and trail** need the tab spans, which the detabbed text has lost.
  Walk the raw line and track columns the way `colorBrackets` already does
  (`c == '\t'` adds `tabWidth - col % tabWidth`), then index `textArray`
  at `col - shift`. A tab's mark is drawn in its first visible cell, and
  the second `tabs:` character, if any, in the cells after it. Trailing
  whitespace is found from the line's last non-space offset; its cells
  take the `trail` glyph instead.
- **space** marks every `textArray` cell that is a plain space, is not in
  a tab span, and is before the trailing run.
- **eol** marks the cell at `buffer.getCol(line, line.length()) - shift`,
  on empty lines too, clipped at the window's edge like any other glyph.
- Cells with `HIDDEN` (concealed markup) get no mark.

The color is a new theme thing, `whitespaceMark`, drawn dimmer than
`muted`: an explicit `color.whitespaceMark` / `JavaMode.color.whitespaceMark`
(a user pref or a theme) is taken as-is, resolved with
`formatter.getFormatTable().resolveColor("whitespaceMark", false)`, which
skips the built-in defaults; with none set, marks take the blame text's
shade, `DefaultTheme.blend(background, foreground, 0.35)` — the same
`BlameText.SHADE` — so they track any theme's background.
It is not a `DefaultTheme.LINKS` entry: a fixed color could not track
custom backgrounds, and `SHARED_COLORS` is contractually 4.5:1 or better.
The name is not `whitespace`:
BinaryFormatter already registers its byte color under `"whitespace"`
(BinaryFormatter.java:141), and `FormatTable`'s prefs lookup falls back
from `BinaryMode.color.whitespace` to the global `color.whitespace`, so a
user setting the global name would silently recolor the whitespace bytes
in every binary buffer.

Utility modes opt out the way they already do for `RAINBOW_DELIMITERS` and
`HIGHLIGHT_BRACKETS`: `BinaryMode`, `WebMode` and `DirectoryMode` set
`setProperty(Property.WHITESPACE_STYLE, "none")` in their constructors,
along with the VCS status and log modes (both the new `VcsStatusMode` and
the older svn `StatusMode`), `ArchiveMode`, `ManMode`, `OutputBuffer`, and
the shell command output buffer, whose aligned columns are made of
padding spaces no user means to see. The list buffers (occurrences, tags,
registers) keep marks: their lines are copied user or source text, not
padded columns. A mode that wants marks back overrides the property like
any other.

### The `showWhitespace` command

A new command, `showWhitespace` (`WindowCommands.showWhitespace`),
toggles the global preference and repaints:

```java
public static void showWhitespace(Editor editor) {
    Preferences prefs = Editor.preferences();
    boolean show = !prefs.getBooleanProperty(Property.SHOW_WHITESPACE);
    prefs.setProperty(Property.SHOW_WHITESPACE, show ? "true" : "false");
    for (int i = 0; i < Editor.getEditorCount(); i++)
        Editor.getEditor(i).getDisplay().repaint();
    editor.status(show ? "Whitespace visible" : "Whitespace hidden");
}
```

`Preferences.setProperty` changes only the in-memory copy — the `prefs`
file is written by hand, or from the buffer `editPrefs` opens, and
`Buffer.save` reloads preferences when that file is written — so the
toggle is for the session, and a line in `prefs` makes it permanent. That
is how every other preference behaves at runtime, and it is what the old
`visibleTabs` static did too.

`visibleTabs` becomes an alias for it, the way `sr` and `lr` alias longer
commands: `abbreviation("visibleTabs", WindowCommands::showWhitespace)`
in `CommandTable.init`, which runs by name and keeps it out of
`getCommands()` — the fuzzy action list — though Alt-X completion and
`apropos` still offer it, as they do `sr` and `lr`. Ctrl Alt T
(`KeyMap.java:352`) maps to `showWhitespace` now. Then the old mechanism
goes:

- `WindowCommands.visibleTabs` goes; `Editor.tabsAreVisible` /
  `setTabsAreVisible` and the static field go with it.
- `Formatter.getDetabbedText` always detabs. The fourteen formatters that
  call `Utilities.makeTabsVisible` directly drop their `if
  (tabsAreVisible)` branches and just detab: the eight in `src` — CSS,
  HTML, Makefile, Perl, PHP, Python, Ruby, Shell — and six in
  `extensions`: Mailbox, Tcl, Autoconf, Verilog, VHDL and Scheme.
- `Utilities.makeTabsVisible` goes with them.
- `PrintPainter` detabs on its own and never saw the marks; printing is
  unchanged.
- `PropertiesFixTest.tabIndentedCommentIsCommentUnderShowTabs` reflects on
  the `tabsAreVisible` field, so it throws once the field is gone; delete
  the test — its premise, a `^` in the rendered text, no longer exists.
- The `visibleTabs` line in `command-summaries.properties` (the action
  finder's summaries) becomes
  `showWhitespace=Toggles whether whitespace marks are drawn (see whitespaceStyle).`
- `doc/commands.html` loses both the `visibleTabs` entry (line 7568) and
  its index `<li>` (line 573).
- Two stale comments go too: the commented-out `visibleTabs` keymap line
  in `extensions/abcl/src/org/armedbear/lisp/emacs.lisp:291`, and the
  `tabsAreVisible` reference in `dev-docs/ESCAPE-SEQUENCES.md:346`.

### Phases

1. Done. The two properties, the parser, the four kinds, the paint pass,
   the `showWhitespace` command with `visibleTabs` as its alias, docs.
   Tests in `test/src/org/armedbear/j/WhitespaceStyleTest.java`, built
   like `ControlCharacterTest` on `EditorHarness` and the offscreen
   paint:
   - parsing: bare names, `name:glyph`, `none`, empty, unknown names;
   - a tab's mark lands on its start column and a `getColumn` round-trip
     over a marked line returns the same column it would with the feature
     off — the marks change no geometry;
   - a concealed Markdown span before a tab: the tab mark's x equals
     `measureLine` at its column, pinning the walk against hidden cells
     and proportional fonts;
   - `trail` wins over `space` and `tabs` in the trailing run; a line of
     only spaces is all trail;
   - `eol` on a normal line, an empty line, and a line scrolled past it;
   - a block caret on a tab cell and on the eol cell draws the mark
     inverted, not blank;
   - a hidden (concealed) cell takes no mark;
   - `showWhitespace` off draws nothing whatever the style says; on, the
     default style marks tabs, spaces and trails but no `eol`;
   - a binary or web buffer draws no marks with `showWhitespace` on;
   - the mode scope: `JavaMode.whitespaceStyle` set, global unset;
   - `showWhitespace` toggles the preference and repaints every editor,
     and `visibleTabs` runs the same command.
2. `extends` and `precedes`: marks in the window's first and last column
   when `shift` hides text on that side, as nvim's. Nothing else waits on
   them.

### Docs

- `doc/preferences.html`: `showWhitespace` and `whitespaceStyle` entries
  by `tabWidth`, with the kinds, the default glyphs, and the mode-scoped
  form.
- `doc/commands.html`: a `showWhitespace` entry with the Ctrl Alt T
  mapping; the `visibleTabs` entry goes, since an abbreviation is not
  listed as a command of its own.

### Open questions

- Whether `space` should mean VS Code's `boundary` (interior spaces only)
  rather than every space; nvim marks every one, and `trail` already
  splits off the end, so nvim's reading is kept unless interior-only
  proves prettier.
- Whether a `nbsp` kind is worth it once `ESCAPE-SEQUENCES.md` lands its
  pictures; a non-breaking space is invisible in exactly the way this
  feature is about.
