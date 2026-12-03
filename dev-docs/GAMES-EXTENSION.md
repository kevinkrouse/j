# Games extension: design plan

A new extension, `games`, that adds playable games to j. It is written in
**Clojure**, compiled ahead-of-time to JVM bytecode, and packaged exactly like
the other extensions under `extensions/`. The first game is **Sudoku**;
**Minesweeper** is designed as the second, against the spec contract the
first proved out.

This is the design: how a Clojure extension plugs into j's extension system,
how a game is rendered and driven inside a text editor that has no notion of a
"board", and what the build has to learn to compile it. The verified facts
below come from compiling the exact bridge shapes against `build/classes`; the
traps section records what bit during that verification.

- [Why Clojure, and what it buys](#why-clojure-and-what-it-buys)
- [The bridge: what j sees](#the-bridge-what-j-sees)
- [Architecture](#architecture)
- [Extension layout](#extension-layout)
- [Clojure↔Java: which construct to use](#clojurejava-which-construct-to-use)
- [Sudoku: the game](#sudoku-the-game)
- [Interaction: keys without an input handler](#interaction-keys-without-an-input-handler)
- [Rendering: a board made of text](#rendering-a-board-made-of-text)
- [Minesweeper: the game](#minesweeper-the-game)
- [Build integration](#build-integration)
- [Testing](#testing)
- [Traps](#traps)
- [Phased plan](#phased-plan)

## Why Clojure, and what it buys

Sudoku's interesting half — generation, solving, uniqueness checking,
difficulty rating — is pure, recursive, backtracking-heavy logic over small
immutable data. That is the shape Clojure is good at and Java is verbose at.
The other half — a `Buffer`, a `Mode`, a keymap, a formatter — is j's fixed
Java surface that has to be named and subclassed exactly.

The design keeps those halves apart:

- **Pure Clojure** (`core.clj`, `render.clj`): no `org.armedbear.j` imports.
  Board representation, generation, solving, validation, and board→text
  rendering. Testable with `clojure.test` on a bare JVM, no editor.
- **Thin Java-named glue** (`extension.clj`, `mode.clj`, `buffer.clj`):
  `gen-class` shells that extend/implement j's types and delegate to the pure
  namespaces. This is the only code that touches `Editor`, `Buffer`, `KeyMap`.

The pure half is where the game lives; the glue is where it meets the editor.
A second game later reuses the same glue shape and brings its own pure core.

## The bridge: what j sees

j discovers extensions with `java.util.ServiceLoader` from jars under
`lib/extensions/<name>/`, each in its own `URLClassLoader` (see
`org.armedbear.j.extension.Extensions`). A Clojure extension is invisible to
that mechanism *unless* it is AOT-compiled: `ServiceLoader` reads
`META-INF/services/...` from the jar and `Class.forName`s the named class, so
the class must exist as bytecode in the jar. Clojure's REPL/`load` model does
not produce that; `gen-class` does.

Three verified properties make the whole thing work:

1. **`gen-class` emits a stable-named class** that can `:extends` a Java class
   and `:implements` a Java interface, with the super constructor called
   correctly. `org.armedbear.j.game.GameMode extends AbstractMode` with a
   `(int, String, Object)` super call works from Clojure (Clojure primitives are
   `long`/`double`, so the ctor signature is `[long String]` and `-init`
   narrows to the super's `int`).
2. **`gen-class` exposes `public static` methods** — exactly the shape
   `CommandTable.registerCommand(name, owner, methodName)` and `Command.run`
   reflect on. A `^{:static true}` method on a `gen-class` is a real static
   that core can invoke with no instance.
3. **The class's static initializer loads its namespace.** Top-level `def`s
   are bound by the time any `gen-class` method runs, so a command can read
   game state and call sibling functions without a separate `require`. (A
   bare `deftype` does *not* do this — see [Traps](#traps).)

At runtime the extension's `URLClassLoader` contains `j-games.jar` **and**
the Clojure jars staged beside it, with core's loader as parent. So
`clojure.lang.*` resolves, core classes resolve, and the games classes
resolve — all from one loader, with no core dependency on Clojure.

## Architecture

```mermaid
flowchart TD
    subgraph boot["Startup (cheap)"]
        SL["ServiceLoader<br/>META-INF/services"] --> GE["GamesExtension<br/>:implements Extension"]
        GE -->|registerCommand| CT["CommandTable"]
        GE -->|register ModeProvider| ML["ModeList"]
    end

    subgraph run["User runs :sudoku"]
        CT -->|reflect static| CMD["GamesExtension.sudoku()"]
        CMD -->|new| SB["SudokuBuffer<br/>:extends Buffer (read-only)"]
        CMD -->|setMode| SM["GameMode<br/>:extends AbstractMode"]
        SB -->|pure| CORE["sudoku.core<br/>generate / solve / validate"]
        SB -->|pure| RND["sudoku.render<br/>board → text + cell map"]
        RND -->|setText| SB
        SB -->|repaint| DISP["Display"]
    end

    subgraph keys["Key handling (no InputHandler)"]
        KE["JEvent"] -->|getKeyMapForMode| KM["GameMode keymap<br/>(spec :keys)"]
        KM -->|digit / hjkl / n| CMD2["sudoku commands"]
        CMD2 -->|mutate state| SB
        CMD2 -->|re-render| RND
    end
```

The buffer is the single source of truth for game state. Every command reads
and mutates the Clojure state held in the buffer, re-renders the board to
text via the pure render namespace, and calls `setText` + `repaint`. The
editor caret is parked on the current cell's text position; the buffer asks
for a block caret, so the caret itself marks the cursor cell.

## Extension layout

Mirrors the existing extensions (`mail`, `scheme`, `abcl`): a `deps.edn`, a
`src` tree under `org/armedbear/j/game/`, a `META-INF/services` pair, and a
`test` tree.

```
extensions/games/
  deps.edn                              # org.clojure/clojure only
  games.iml                             # IDEA module, like the others
  src/
    META-INF/services/
      org.armedbear.j.extension.Extension        # → org.armedbear.j.game.GamesExtension
      org.armedbear.j.extension.ModeProvider     # → org.armedbear.j.game.GamesModes
    org/armedbear/j/game/
      extension.clj        # GamesExtension  (gen-class implements Extension)
      modes.clj            # GamesModes      (gen-class implements ModeProvider)
      registry.clj         # the game specs, registered at ns load
      glue.clj             # shared mechanics: render/save/clock/caret/status/open
      mode.clj             # GameMode        (gen-class extends AbstractMode)
      sudoku/
        core.clj           # PURE: board, generate, solve, validate, difficulty
        render.clj         # PURE: board → lines + cell→(line,col) + styles
        persist.clj        # save/load game + best times under <state>/games
        formatter.clj      # SudokuFormatter (gen-class extends Formatter)
        buffer.clj         # SudokuBuffer (gen-class extends Buffer; registers spec)
  test/
    src/
      org/armedbear/j/game/sudoku/
        core_test.clj      # clojure.test: pure logic
        render_test.clj    # clojure.test: board→text invariants
        persist_test.clj   # clojure.test: save/load + best times
        ModeWiringTest.java   # JUnit: mode registers, keymap binds
        BufferRenderTest.java # JUnit: buffer renders, read-only, caret snap
```

The namespace name equals the file path under `src` (e.g.
`src/org/armedbear/j/game/sudoku/core.clj` → `org.armedbear.j.game.sudoku.core`),
which is what the build's namespace discovery relies on. `:gen-class :name`
matches the namespace so the emitted `.class` lands where the package
convention expects.

## Clojure↔Java: which construct to use

Verified against `build/classes`:

| Need | Construct | Why |
|---|---|---|
| Implement an interface (`Extension`, `ModeProvider`, `Opener`) | `gen-class :implements` | Stable name for `ServiceLoader`; static methods for commands. `deftype` also works but has no static-method story. |
| Extend a class (`Buffer`, `AbstractMode`) | `gen-class :extends` | Only `gen-class`/`proxy` can extend a class; `gen-class` gives a **stable name**, which `AbstractMode` needs because preferences key on the class's simple name (`GameMode.keymap` style). |
| Extend a class with an unstable name | `proxy` | Works, but the generated name (`...proxy$org.armedbear.j.AbstractMode$ff19274a`) breaks preference keying and stack traces. Avoid for anything user-facing. |
| Pure data / value types in the game core | `deftype` or plain maps/vectors | No J superclass; use whatever reads best. |

Rule of thumb: **anything j names, `gen-class`.** The pure core uses ordinary
Clojure data.

## Sudoku: the game

### Board representation (pure)

An 81-element vector, index `= row*9 + col`, value `0` for empty and `1..9`
otherwise. Everything else derives from it:

- `solution` — a full, valid 81-vector.
- `givens` — the set of indices that are clues (never editable).
- `notes` — a map `index → #{candidates}` for pencil marks.
- `cursor` — the current cell index.
- `difficulty` — `:easy :medium :hard :expert`.
- `history` — a stack of prior states for in-game undo (`u`), independent of
  j's text undo (which `setText` resets anyway).

### Generation

1. Fill a solved grid by backtracking with a **randomized digit order** per
   cell, so boards vary.
2. Dig holes: remove cells one at a time (random order), and after each
   removal **count solutions** and **rate** the puzzle; keep the removal
   only if the puzzle still has exactly one solution and still rates at
   or below the difficulty's technique ceiling. Stop at the clue target.
3. Difficulty is the technique ceiling -- the hardest ladder move a
   puzzle may need (singles / naked pair / pointing / hidden pair) --
   with the clue target as where digging stops trying. `dig-technique`
   digs a few grids and keeps the first that reaches the ceiling.

Counting solutions with an early cutoff at 2 keeps generation fast: the
uniqueness test never explores the full space once two solutions are found.

### Validation

A move is legal if the digit doesn't repeat in the cell's row, column, or
3×3 box among the *committed* digits. Conflicts are not blocked (the player
may want to see them); they are **highlighted** by the formatter. The puzzle
is solved when every cell matches the solution.

## Interaction: keys without an input handler

j's `Editor.getInputHandler()` only recognizes `editMode == "vim"`, so an
extension cannot install a custom `InputHandler`. The game therefore uses the
**mode keymap**, which `handleKeyMapEvent` consults for every buffer via
`buffer.getKeyMapForMode() → mode.getKeyMap(buffer)`.

The buffer is **read-only**. Clojure cannot set the protected `readOnly`
field (the Reflector only reaches public members), so `SudokuBuffer`
overrides the `isReadOnly()` method to return `true` instead. This is
load-bearing and verified: `Editor.checkReadOnly()` calls `buffer.isReadOnly()`,
so an unmapped keystroke falls through to `dispatchKeyTyped`'s insert path,
hits `insertNormalChar → checkReadOnly()`, and is blocked — a stray letter
can never corrupt the board. Programmatic writes are unaffected: `setText`
has no read-only guard, so the game still re-renders freely. Every key the
game wants is bound by the game spec's `:keys` fn, applied through
`GameMode.setKeyMapDefaults`.

| Key | Command | Effect |
|---|---|---|
| `↑ ↓ ← →` / `k j h l` | `sudokuUp/Down/Left/Right` | Move cursor cell (wraps within the grid) |
| `1`–`9` | `sudokuSetCell(n)` | Enter digit at cursor if legal |
| `0` / `Space` / `⌫` / `Delete` | `sudokuErase` | Clear the cell (if not a given); on an empty cell, or in note mode, clear its pencil marks instead |
| `N` | `sudokuToggleNote` | Toggle note mode: digits pencil-mark candidates instead of committing |
| `H` | `sudokuHint` | Reveal the cursor cell (its solution digit, as a move) |
| `n` | `sudokuNew` | New game at the same difficulty; asks first if the current game has progress |
|`:sudoku easy\|medium\|hard\|expert`|`sudoku(String)`|New game at a difficulty; asks first if the current game has progress|
| `u` | `sudokuUndo` | Undo last move (game history) |
| `r` | `sudokuRedo` | Redo last undo move (game history) |
| `?` | `sudokuHelp` | Open the transient help popup |

Digit entry uses the keymap's argument form: `mapKey('1', "sudokuSetCell(1)")`.
`KeyMapping.createKeyMapping` splits the `(...)` into the command's parameter,
and `Editor.parseCommand` hands it to the static method as a `String`. One
command, nine bindings — no nine near-identical methods.

Movement is by **cell**, not character: the command computes the target cell's
text position from the render's cell map and moves the caret there. Arrow keys
are `KEY_PRESSED` events bound in the mode keymap, so they never reach the
buffer's normal character-wise caret motion.

## Rendering: a board made of text

j renders buffers as text lines through a `Formatter` that emits
`LineSegment`s. The board is drawn with Unicode box-drawing characters,
three cells wide and three rows tall per block. A cell is a 3×3
mini-grid: an entered or given digit sits alone in the middle, a pencil
mark shows as its digit at the position that digit names (1 top-left …
9 bottom-right), and an empty cell is nine `·` — 32 lines, 37 columns:

```
┌───────────┬───────────┬───────────┐
│    ···    │··· ···    │···     ···│
│ 5  ···  4 │··· ···  1 │···  2  ···│
│    7··    │··· ···    │···     ···│
├───────────┼───────────┼───────────┤
```

Every candidate of a cell is visible in its natural position, so there
is no `?` collapse; the status line still reads out the cursor cell's
marks in note mode.

Cell `(r, c)` spans text rows `2 + 10*(r/3) + 3*(r%3)` .. `+2` and
columns `1 + 12*(c/3) + 4*(c%3)` .. `+2` (the block borders and the
spaces between cells shift them); its center — where an entered digit
sits and where the caret parks — is at the middle of that span.

`sudoku.render` is pure and returns, for a board state:

- `lines` — the strings to `setText`.
- `cell-pos` — a map `cell-index → [line col]` of the cell's center, so
  movement commands can park the caret.
- `cell-style` — a map `cell-index → style` (`:cursor` on the cursor
  cell, else the face: `:given`, the digit itself for a user entry,
  `:note` for a cell carrying pencil marks, `:conflict`, or `:empty`).
- `cell-face` — the same map without the `:cursor` override: the
  formatter shades the cell's whole 3×3 from the face, so the caret
  never punches a hole in a given's or a digit's shade.
- `cell-notes` — the `index → #{digits}` pencil marks, passed
  through from the game state.

The spec's `:formatter` (wired through `GameMode.getFormatter`) returns
sudoku's formatter, whose `formatLine` consults
`cell-face` (and `cell-style` at the cursor cell's center) by `(line, col)`
and colors accordingly: each cell's whole 3×3 mini-grid takes its face's
format — givens in one bold
face, user digits colored **by value** — 1 red, 2 orange, 3 yellow, 4
green, 5 blue, 6 purple, 7 pink, 8 brown, 9 gray. Each digit value is its
own format (10..18) with its own face (`digit1..digit9`), resolved
through the format table like any mode's colors: the theme's
`SudokuMode.color.digit6`, then `color.digit6`, then `DefaultTheme`'s
built-in light and dark variants — the same mechanism BinaryMode's byte
colors use, so a theme can override any single digit's color with no
code. The formatter caches its table in the superclass through
`Formatter.cachedFormatTable`/`setCachedFormatTable` — the same field
`Formatter.reset()` nulls on every theme change, so the board recolors
with the new theme; the accessors exist because a Clojure `gen-class`
subclass cannot assign the protected field itself (Reflector is
public-only), and `Formatter(Buffer)` plays the same role for the buffer
field every inherited color reads. That shade is what makes the
mini-grid read as one unit:
`Formatter.getBackground(int)` (null by default) is a core hook
`Display.drawText` fills under a run before drawing it, and the formatter
answers with the format's own color washed 85% toward the background for
the given and digit formats — a light tint of the digit's color on a
light theme, a muted shade on a dark one. A conflict keeps the stronger
wash: the error color at 75%, which covers the whole cell. A cell's
pencil-mark characters take a `note` face (falling back to `comment`, so
they read muted on any theme) and no shade — marks are not picked
digits. The cursor is not a format:
`SudokuBuffer` overrides
`getCaretShape()` to return `BLOCK`, so the caret itself covers the cursor
cell's center and redraws that character inverted; the center character
takes the `:cursor` style (F-TEXT, no ground) so the caret's own block
fills the hole in the shade cleanly. That hook is new in core:
`Buffer.getCaretShape()` (null by default, "use the input handler's") is
consulted by `Display.caretShape()` before the handler fallback — a buffer
that drives its own cursor can ask for a block caret without an
`InputHandler`.

The box-drawing characters are drawn as geometry, not font glyphs, the way
kitty does it: `BoxDrawing` (called from `Display.drawBoxCell`) fills
rectangles from the cell edges to the cell center for the arms each line
and junction connects, so vertical bars abut across rows and junctions
meet exactly — font glyphs leave gaps. It covers the whole box-drawing
block (U+2500–U+257F: light, heavy and double lines, dashed and dotted
lines, rounded corners, diagonals, and every light/heavy arm combination)
and the block elements (U+2580–U+259F: eighth bands, dithered shades,
quadrants), mirroring kitty's `box_drawing.py` primitives — a line is
centered on the cell middle with a thickness by level, a double line is
two light lines straddling the middle by a gap, a dashed line is a line at
its level drawn as dashes at a period, and each junction arm carries its
own level so the mixed light/heavy characters meet correctly. Diagonals
are antialiased strokes; rounded corners are a rasterized superellipse
(kitty's rectircle), cached per cell size and mirrored to all four
corners. A box cell takes one fixed cell (like a control character) in
`drawText`, `measureLine`, `drawControlShades`, `plainWidth`, and the
block caret's glyph redraw, so every measurement agrees.

Re-render is whole-board: a 9×9 board is 14 lines and trivial to rebuild.
Each command calls `render` → `setText` → `repaint`. `setText` resets the
buffer's modified/undo state, which is fine — game undo is internal.

## Minesweeper: the game

The second game, and the proof that Phase 4's claim holds: Minesweeper is
`minesweeper/core.clj` + `render.clj` + `persist.clj` + one spec entry in
`minesweeper/buffer.clj`. No new mechanics in `glue.clj` -- with one
contract change it forces, below.

### Spec contract change: finished? and won?

The glue currently stops the clock and calls `finish` when `:solved?`,
and `finish` always records a best time. Minesweeper ends two ways --
cleared (record a best) or blown (stop the clock, record nothing) -- so
the spec splits into two predicates:

- `:finished?` -- the game is over either way; the clock stops and
  `finish` fires. (Sudoku: `solved?`.)
- `:won?` -- the game ended by winning; only then does `finish` call
  `:record-best`. (Sudoku: `solved?` again.)

The end message itself is not the glue's business: it lives in the
render's status line, the way sudoku's `solved!` already does. Sudoku's
spec gains the two keys as aliases of `core/solved?`; no sudoku behavior
changes.

### Board representation (pure)

A game is a plain map:

- `:rows` `:cols` `:mines` -- the preset's dimensions and mine count.
- `:board` -- a flat vector of `rows*cols` cell maps, index `= row*cols +
  col`, each `{:mine? :adj :revealed? :flagged?}`. `:adj` is the count of
  mining neighbors, computed once at placement.
- `:mines-placed?` -- false until the first reveal (see Generation).
- `:cursor` -- the current cell index (the game-map key the glue's
  caret parking expects).
- `:difficulty` -- `:beginner :intermediate :expert`.
- `:lost?` -- a mine has been revealed.
- `:elapsed` -- banked clock time, as in every game.

Derived, never stored: `finished?` = `lost?` or every non-mine cell is
revealed; `won?` = finished and not lost; flags-remaining = `:mines`
minus the count of `:flagged?`.

Presets: `:beginner` 9x9 / 10 mines, `:intermediate` 16x16 / 40,
`:expert` 16x30 / 99 (rows x cols). `parse-difficulty` accepts exactly
those three names.

### Generation: deferred until the first click

`new-game` deals an empty board with **no mines**: `:mines-placed?`
false. The first reveal places the mines randomly among all cells except
the clicked cell and its eight neighbors -- the standard safe opening, so
the first click never loses and usually opens a region. Then `:adj` is
computed for every cell. Later reveals just look at the board.

This keeps generation O(mines) at deal time and needs no rejection loop
(no "regenerate until the first cell is safe").

`reveal` cascades: revealing a zero-adj cell reveals its unrevealed,
unflagged neighbors, and their zero-adj neighbors in turn -- an explicit
stack, not recursion, so a full-open beginner board cannot blow the
stack. Revealing a mine sets `:lost?` and reveals every mine (the board
shows what you stepped on). A reveal on a flagged cell does nothing;
flags are the player's claim, not a hint.

`chord` (the classic both-click, bound to a key): on a revealed cell with
`:adj == n` flagged neighbors, reveal every unrevealed non-flagged
neighbor -- that is where a wrong flag can still lose the game.

`toggle-flag` flips `:flagged?` on an unrevealed cell. There is no undo
(see Interaction), so nothing needs history for flags or reveals.

### Validation

Nothing is illegal: every key does something on any board state (reveal,
flag, move). The only terminal event is stepping on a mine, and the game
handles it by ending, not by refusing. This is what lets the whole game
run through the same read-only-buffer, re-render-everything path as
sudoku.

### Interaction

| Key | Command | Effect |
|---|---|---|
| `↑ ↓ ← →` / `h j k l` | `minesweeperUp/Down/Left/Right` | Move cursor cell (clamps at the edges -- no wrap: the board is rectangular and wrapping hides the frame) |
| `Space` / `Enter` | `minesweeperReveal` | Reveal the cursor cell (cascade on zero cells) |
| `f` | `minesweeperFlag` | Toggle a flag on an unrevealed cell |
| `c` | `minesweeperChord` | Chord the cursor cell: reveal its neighbors if flags match its number |
| `n` | `minesweeperNew` | New game at the same difficulty; asks first if in progress |
| `:minesweeper beginner\|intermediate\|expert` | `minesweeper(String)` | New game at a size; asks first if in progress |
| `?` | `minesweeperHelp` | Transient help popup |

No `u`/`r`: minesweeper has no undo -- a reveal is the bet, and undoing a
cascade would undo luck. The keymap simply does not bind them. No digits,
no note mode: the per-game state this buffer keeps beyond the glue's is
nothing at all, which is the point -- the spec proves the glue is
game-agnostic.

`in-progress?` = at least one reveal has happened and the game is not
finished (flags alone are not progress -- clearing a flag-laden fresh
board should not ask).

### Rendering

One character per cell, one space between cells, a rounded box-drawing
frame around the board (the same `BoxDrawing` geometry sudoku's frame
uses, its rounded corners):

```
╭─────────────────╮
│ ■ F 1 · 1 · · · │
│ F 2 · 1 · · 2 ■ │
│ 1 · · · · 2 ■ ■ │
│ 1 · · · 2 ■ ■ ■ │
╰─────────────────╯
```

Cell characters:
- unrevealed `■` (a plain glyph, not box geometry -- every monospace font
  carries U+25A0, so it needs no `BoxDrawing` case)
- flagged `F` (bold, error color)
- a revealed number `1`-`8`
- a revealed zero `·`
- and mines on a loss as `*` (the one you stepped on on the error background).

Number colors are the classic minesweeper faces -- 1 blue, 2 green, 3
red, 4 navy, 5 maroon, 6 cyan, 7 black, 8 gray -- through the same
format-table mechanism as sudoku's digits: a `MinesweeperMode` format
table with faces `digit1..digit8` (theme-overridable as
`MinesweeperMode.color.digit4` etc.), with light/dark built-in variants
picked by background brightness -- 7's black needs a light variant on
dark themes. The built-in variants come from a `MinesweeperTheme`
`ThemeProvider` in the games jar (see `dev-docs/THEME-PROVIDER.md`), not
a DefaultTheme edit -- the same shape sudoku's digit colors migrate to.

`minesweeper.render` returns the same render map the glue and formatter
expect: `:lines`, `:cell-pos` (`index -> [line col]`, so the block caret
parks on the cell character), `:cell-style` (`:hidden :flag :boom :mine
:zero`, or the digit itself for a number -- the formatter maps a digit
style to `digit<n>` exactly as sudoku's does), and `:status`
("Minesweeper beginner - 8 flags" while playing; " - cleared!" or
" - boom!" at the end). The glue appends the clock and best-time note.
The clock starts with the first reveal, not with the buffer: the spec's
`:clock-starts?` is `in-progress?`, so a board that has only been
flagged (or merely looked at) reads 0:00.

Expert is 30 columns: 63 characters wide with the frame and the spaces
between cells -- wide enough to matter on small windows, but j scrolls
horizontally and the board never reflows.

### Persistence and best times

`minesweeper/persist` mirrors sudoku's exactly, under
`<state>/games/minesweeper/`: `game.edn` (the whole game map, written on
every refresh by the glue; deleted when finished -- a dead or won game is
nothing to resume) and `best.edn` (`{difficulty seconds}`, atomic write,
junk file reads as none). `record-best!` is called only on a win (the
glue's `:won?` gate) and keeps the fastest per size.

### Testing

- `minesweeper/core_test.clj` (pure): mine count and `:adj` correctness
  over many seeds; first-click safety (clicked cell and neighbors never
  mine); cascade opens exactly the zero-connected region; chord
  semantics; `finished?`/`won?` on win, loss, and mid-game; flags block
  reveal but not chord.
- `minesweeper/render_test.clj` (pure): line count = rows+2, every cell
  index present in `:cell-pos`, status strings per state.
- `minesweeper/persist_test.clj`: round-trip, `valid?` rejects junk,
  best times per size.
- JUnit glue tests ride the existing harness: buffer renders and is
  read-only, first reveal never loses, flag/reveal/chord flows, loss
  reveals all mines and stops the clock, a win records a best, resume
  after restart, and -- new coverage the single-game registry never had
  -- both game buffers coexist: `find-buffer` per spec class, each
  game's commands act only on their own buffer, and the shared
  confirm-progress stub still answers the right game.

## Build integration

`bb extensions` today compiles each extension with `javac` and copies a fixed
set of resources. A Clojure extension needs an AOT step instead of `javac`.
Changes to `build.clj`:

1. **Detect Clojure.** An extension is Clojure if `src/**/*.clj` is non-empty.
   Branch in `extensions`: Clojure → `clojure-aot!`; otherwise the existing
   `javac-against!`. (A games extension has no `.java`, so the branch avoids
   running `javac` on an empty source set.)

2. **`clojure-aot!` helper.** Shell to a real `java` (babashka's Sci cannot
   `compile`) with the classpath assembled from core classes + the extension's
   Clojure deps, mirroring how `run` shells to `java`:

   ```clojure
   (defn- clojure-namespaces [src]
     "ns symbols from .clj files under src: path → dotted ns."
     (->> (fs/glob src "**.clj")
          (map (fn [f]
                 (-> (fs/relativize (fs/path src) (fs/path f))
                     str
                     (clojure.string/replace #"\.clj$" "")
                     (clojure.string/replace "/" "."))))
          sort))

   (defn- clojure-aot! [{:keys [src classes basis]}]
     (let [cp (join-paths (concat [(abs-path classes-dir)]   ; core classes
                                  (lib-jars basis)            ; clojure + deps
                                  [(abs-path classes)]))
           nss (clojure-namespaces src)]
       (b/shell "java" "-cp" cp
                "-Dclojure.compile.path" (abs-path classes)
                "clojure.main" "-e"
                (str "(doseq [n '" nss "] (compile n))"))))
   ```

   `compile` loads each namespace's dependencies, so order among the
   extension's own namespaces doesn't matter. The `META-INF/services` copy,
   the `b/jar`, and the `lib-jars` staging loop all stay as they are — the
   Clojure jars land beside `j-games.jar` and the extension's loader picks
   them up at runtime.

3. **`check-core` guard.** Add the games packages to `extension-packages` so
   core can never reference them:
   `"game"` in the `j` vector, which yields `org/armedbear/j/game/` and
   `org.armedbear.j.game.`. (Games classes live in `build/extensions/games`,
   not `build/classes`, so this is defensive and consistent with the other
   extensions.)

4. **`bb fmt`.** `fmt-paths` globs the repo root only, so extension `.clj`
   is currently unformatted. Extend it to include `extensions/**/*.clj` so
   `bb fmt` / `bb fmt-check` cover the Clojure sources.

5. **`bb deps` / flake.** No new toolchain: `java` (JDK 25) and the Clojure
   jars from Maven Central are enough. `deps.edn` names `org.clojure/clojure`
   (1.12.x) and the `central` repo, exactly like `abcl/deps.edn` names ABCL.

## Testing

Two layers, matching the two halves:

- **Pure logic — `clojure.test`.** `core_test.clj` and `render_test.clj` run
  on a bare JVM with no editor: generation always yields a valid full grid;
  every generated puzzle has exactly one solution; the solver solves what the
  generator makes; validation flags row/column/box conflicts; render produces
  a fixed line count and a cell map covering all 81 cells. `test-extensions`
  runs the discovered `*_test.clj` namespaces via `clojure.test/run-tests`.
  The test JVM includes core's compiled classes so the persistence tests can
  use j's state directories without starting an editor.

- **Glue — JUnit, on the existing harness.** `ModeWiringTest` and
  `BufferRenderTest` use `EditorHarness` like the other extension tests: the
  mode registers under "Sudoku", its keymap binds the digits and movement
  keys, the buffer is read-only, `setText` produces the expected board, and
  the caret snaps to the right cell position. These prove the `gen-class`
  bridge actually wires into j, which the pure tests cannot.

## Traps

Verified during the bridge probes; each is a real failure mode:

- **`gen-class` dispatches every interface method to a var, including
  Java `default` methods.** An `-implements` class must define a `-method`
  for each one or the call throws `getLink (ns/-getLink not defined?)`
  at runtime -- the Java default body is never reached. A provider that
  does not override a default still defines the var (e.g.
  `(defn -getLink [_ _] nil)` in `game/theme.clj`).
- **`deftype` referencing top-level `def`s throws `Var$Unbound`** at runtime
  unless the namespace's `__init` is loaded first. `gen-class` avoids this:
  its static initializer loads the namespace, so a `gen-class` command can
  read top-level state immediately. This is the reason the glue uses
  `gen-class`, not `deftype`.
- **`gen-class` super-constructor types are `long`/`double`, not `int`.**
  `AbstractMode(int, String)` must be declared `[long String]` in
  `:constructors` and narrowed inside `-init` (`[(int id) name]`), or you
  get `method 'void <init>()' not found` / "Only long and double primitives
  are supported".
- **`proxy` names are unstable.** They work but break preference keying
  (`AbstractMode` keys preferences on the class's simple name) and stack
  traces. Use `gen-class` for anything j or the user names.
- **No `InputHandler` for extensions.** `getInputHandler()` is hardcoded to
  `editMode == "vim"`. Setting `editMode=games` yields `null` and an
  "unknown editMode" log line. Drive input through the mode keymap instead.
- **Read-only is what makes stray keys safe — but set it by overriding
  `isReadOnly()`, not the field.** Clojure's `set!` cannot reach the
  protected `readOnly` field (Reflector is public-only). Override the method;
  `checkReadOnly()` calls it. `setText` has no guard, so the game still
  writes its own board.
- **Caret stays a bar — unless the buffer says otherwise.** No
  `InputHandler` means `Display.caretShape()` returns `BAR`. `Buffer` now
  has a `getCaretShape()` hook (null = the handler's); `SudokuBuffer`
  returns `BLOCK` and the caret covers the cursor cell.
- **`setDot` does not move the painted caret.** The caret's column is a
  `Display` field (`caretCol`) that every core caret command syncs with
  `Editor.moveCaretToDotCol()` after moving the dot. A buffer that parks
  the caret itself must call it too, or the block caret stays where it was
  drawn while the dot moves invisibly.
- **`bb` cannot AOT-compile.** Babashka is a Sci interpreter with no
  `compile`. The AOT step must shell to a real `java` with Clojure on the
  classpath.
- **`bb fmt` misses extension Clojure** until `fmt-paths` is widened.

## Phased plan

**Phase 1 — skeleton + playable board (the vertical slice).**
1. `extensions/games/deps.edn` (Clojure), `META-INF/services` pair.
2. `extension.clj` (`GamesExtension`) registering the `sudoku` command and
   the mode provider; `modes.clj` (`GamesModes`).
3. `sudoku/core.clj`: board vector, valid-solution generator, unique-solution
   digger, validation.
4. `sudoku/render.clj`: board → lines + cell map + styles.
5. `sudoku/mode.clj` (`SudokuMode`): keymap (digits, movement, new, erase),
   formatter (cell colors).
6. `sudoku/buffer.clj` (`SudokuBuffer`): holds state, read-only, render +
   caret snap; `sudoku()` command opens/activates it.
7. Build: `clojure-aot!`, `check-core` guard, `fmt-paths` widening.
8. Tests: pure `clojure.test` for core/render; JUnit glue tests for wiring.

**Phase 2 — depth.**
- ~~Pencil-mark notes (`notes` map, `n`-toggle, render notes in-cell).~~
  Done: `N` toggles note mode; digits mark candidates in the cell (a
  lone mark shows as its digit, several as `?`, the cursor cell's full
  set in the status line); committing a digit clears its own cell's
  notes and the same digit from peers' notes; notes never enter the undo
  history.
- ~~Hint (`H`) and reveal; conflict auto-clear option.~~
  Done: `H` reveals the cursor cell (the solution digit, committed as a
  move; givens and already-correct cells are untouched). The help popup's
  Assist group has an `auto-clear` switch (a `Transient$Switch` bound to
  the buffer): with it on, `set-cell-auto-clear` also erases the same
  digit from peers — one move, so undo restores everything.
- ~~Difficulty by solving-technique depth, not just clue count.~~
  Done: `core/rate` solves a board with a ladder of human techniques
  (naked/hidden singles, naked pair, pointing/claiming, hidden pair) and
  rates it by the hardest needed; a board the ladder cannot finish rates
  `:guess`. Each difficulty is a ceiling (`:singles`/`:pair`/
  `:pointing`/`:hidden-pair`) plus the clue target where digging stops;
  `dig-rated` keeps a removal only while the puzzle stays unique and
  within the ceiling, and `dig-technique` retries a few grids (bounded
  by a 1s budget) aiming to reach it. The ceiling is a guarantee: no
  generated board ever needs guessing.
- ~~In-game timer and best-times per difficulty (persisted under
  `<state>/games/sudoku/`).~~
  Done: a 1s `javax.swing.Timer` per buffer drives the status-line clock
  (`banked :elapsed + live since tick-start`); the banked time rides in
  the saved game, so a restart resumes the clock too. Solving banks the
  final time, stops the clock, and `persist/record-best!` keeps the
  fastest per difficulty in `<state>/games/sudoku/best.edn`; the status
  says `new best!` or the standing time. The timer self-stops once the
  buffer leaves the buffer list.
- ~~`sudokuHelp` overlay.~~ Done: the `?` transient popup (Move / Play /
  Assist groups), including the auto-clear switch.

**Phase 3 — persistence.**
- ~~One game in progress at a time, saved as EDN under j's state
  directory (`<state>/games/sudoku/game.edn`), rewritten atomically
  after every move.~~
  Done: `persist.clj` — `save` writes the whole game (board, solution,
  givens, notes, cursor, difficulty, history, redo, moves) through
  `AtomicFiles`, and deletes the file when the game is not in progress
  (fresh or solved: nothing to resume); `load-game` returns the saved
  game only if the file parses and validates (shape, and every given
  still holding its solution digit), else nil and a warning.
- ~~`:sudoku` resumes the saved game when there is one.~~
  Done: a new buffer restores the save instead of dealing a board; a
  difficulty argument on a resumed in-progress game asks first.
- ~~Prompt before discarding progress: "Start a new game? Current game
  progress will be lost."~~
  Done: `n` and `:sudoku <difficulty>` ask through a stubbable confirm
  hook (a static `BiPredicate`, the `StatusActions.confirm` pattern)
  when `core/in-progress?` (moves > 0 and not solved).

**Phase 4 — more games.**
- ~~Generalize the glue: a `GameBuffer`/`GameMode` base shape and a game
  registry, so the next game (2048, Minesweeper) is a new pure core +
  render + a keymap, reusing the buffer/mode/extension scaffolding.~~
  Done: `game/glue.clj` holds the mechanics (render/save/clock/caret/
  status/open/confirm/help plumbing, driven through a spec map read off
  the buffer's state atom), `game/registry.clj` holds the specs, and
  `game/mode.clj` is one generic `GameMode` whose keymap and formatter
  come from the spec. The extension registers every game's commands and
  mode descriptors from the registry. Sudoku's buffer is now a thin
  delegate: its spec plus the sudoku-specific state (note mode,
  auto-clear) and command surface. A new game is a spec entry, a pure
  core + render + persist, and its own command surface -- no new
  mechanics. (The spec contract is documented in `registry.clj`.)

**Phase 5 — Minesweeper** (design in [Minesweeper: the game](#minesweeper-the-game)).
- ~~Spec contract change first: `:finished?`/`:won?` (sudoku aliases both
  to `solved?`); the glue's `finish` records a best only when `:won?`.
  Sudoku's tests must not move.~~
  Done: the spec contract splits; `finish` banks the clock either way
  and calls `:record-best` only on a win. Sudoku's spec aliases both
  keys to `core/solved?`; its tests did not move. A follow-up adds a
  third clock key: `:clock-starts?` gates `start-clock` (minesweeper:
  `in-progress?`, so the clock starts on the first reveal, not when
  the buffer opens; sudoku: `(constantly true)`), and `refresh` offers
  it after every command and fires `finish` on a `:finished?` board
  once, tracked by an `:ended` flag -- so a board cleared by the very
  first reveal records 0:00 even though the clock never ran.
- ~~Pure `minesweeper/core` (presets, deferred mine placement with
  first-click safety, reveal/cascade, flag, chord, predicates) +
  `render` + `persist`, with their `clojure.test` suites.~~
  Done: `minesweeper/core.clj`, `render.clj`, `persist.clj` under the
  games jar, mirroring sudoku's shape. The cascade is an explicit stack;
  a loss reveals every mine and remembers `:boom` (the cell you stepped
  on); flags survive the deferred placement. 32 pure tests.
- ~~`MinesweeperBuffer` + spec + keymap + formatter + help popup;
  `MinesweeperTheme` provider for the digit1..8 faces (ThemeProvider,
  `dev-docs/THEME-PROVIDER.md` -- no core edit).~~
  Done: the buffer keeps no state beyond the glue's at all -- the spec
  drives everything. `MinesweeperFormatter` colors digits 1..8, flags
  and mines through the shared escapeError face, and the boom cell on a
  washed error ground; `MinesweeperTheme` supplies the classic faces
  with light/dark variants.
- ~~JUnit glue tests, including the two-games-coexist cases the
  single-game registry never exercised.~~
  Done: `MinesweeperBufferTest` (18 tests: open/reveal/cascade/flag
  flows driven through the keymap, loss records nothing, win records a
  best, resume, corrupt save, difficulty confirm, formatter, help
  popup, and both games coexisting with keys routed to the buffer on
  screen) plus minesweeper cases in `ModeWiringTest` (including that
  `c` is bound; chord semantics live in the pure suite's hand-built
  board).
- ~~`doc/games.html`: a Minesweeper section beside Sudoku's.~~
  Done.
