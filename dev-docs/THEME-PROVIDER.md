# ThemeProvider: extensions supplying default styles

An extension that colors text through `FormatTable.addEntryFromPrefs` gets
its faces from, in order: the user's preferences (`SudokuMode.color.given`,
then `color.given`), the theme's, the links a thing points to, and finally
**DefaultTheme's built-in default** for the mode. That last step is the
problem: DefaultTheme is core Java, and the only way an extension can have a
built-in default -- the color its face gets when no theme or preference says
otherwise -- is to add a branch to DefaultTheme's string switch:

```java
// DefaultTheme.getColor(mode, thing, dark), current shape
} else if (mode == "SudokuMode") {
    if (thing == "given")
        return new Color(dark ? 0x79c0ff : 0x0550ae);
    ...
```

So the games extension had to patch core for its digit colors, and
Minesweeper would have to do it again. This design removes that: a
**`ThemeProvider`** service, an extension supplying the built-in defaults
for its own mode names, discovered and consulted exactly like
`ModeProvider` already is.

## The current resolution chain (verified)

`FormatTable.addEntryFromPrefs(format, thing, fallbacks...)`
(`src/org/armedbear/j/FormatTable.java:129`) resolves a face through, per
name in the link chain:

1. preferences: `<modeName>.color.<thing>` then `color.<thing>` (and
   `.style` likewise);
2. `DefaultTheme.getColor(modeName, name, dark)` (`FormatTable.java:141`)
   -- first the mode's own branch in the string switch, then the shared
   styles (`SHARED_COLORS`), then the editor-wide built-ins;
3. nothing: the theme's `text`.

`DefaultTheme.getStyle(mode, thing)` (`DefaultTheme.java:505`) and
`DefaultTheme.getLink(mode, thing)` (the `LINKS` table) are consulted the
same way for style bits and default links. `dark` comes from
`DefaultTheme.isDark(getBackground())`, so a built-in default is two
colors: one for light backgrounds, one for dark.

Extension discovery today (`src/org/armedbear/j/extension/Extensions.java`):
each extension jar gets its own `URLClassLoader`; `registerServices`
(:237) `ServiceLoader.load`s `ModeProvider` and `VcsBackend` from it
**before** any `Extension.initialize` runs, and `shutdown` (:277) clears
every per-loader registry so a reload cannot hand back stale classes.
`ModeList.register` skips a mode whose name is taken and logs
(:58) -- the collision pattern a provider registry copies.

## Design

One new interface, one registry, three consult sites. No change to
`FormatTable`, `Formatter`, or the preference grammar.

### The interface

```java
package org.armedbear.j.extension;

import java.awt.Color;

/**
 * Built-in default styles for one mode, the last fallback under the user's
 * preferences and the active theme. Registered through ServiceLoader like
 * ModeProvider; core never learns what a game's colors are.
 */
public interface ThemeProvider {
    /** The mode name this provider answers, exactly as FormatTable was
     *  built with it: "SudokuMode", "MinesweeperMode". */
    String modeName();

    /** The default color for thing, or null. dark picks the variant for
     *  text on a dark background. */
    Color getColor(String thing, boolean dark);

    /** Default TextStyle bits (Font/TextStyle), or -1 for none. */
    default int getStyle(String thing) {
        return -1;
    }

    /** The name thing links to by default, or null. */
    default String getLink(String thing) {
        return null;
    }
}
```

`getColor` is the whole requirement; `getStyle`/`getLink` are default
methods so a Java implementor that only colors things says only that. A
Clojure `gen-class :implements` provider is different: gen-class dispatches
every interface method -- defaults included -- to a var, so it must define
`-getStyle`/`-getLink` too (returning -1/nil), or the call throws at
runtime. A provider is plain data over strings -- no state, no lifecycle
-- so a Clojure extension implements it with a `gen-class :implements`
exactly like `GamesModes` implements `ModeProvider`.

### Registration

`Extensions.registerServices` gains a third block beside modes and VCS:

```java
try {
    for (ThemeProvider provider : ServiceLoader.load(ThemeProvider.class, loader))
        DefaultTheme.register(provider);
}
catch (Throwable e) {
    Log.error("theme in " + directory + " failed to register");
    Log.error(e);
}
```

and `Extensions.shutdown` calls `DefaultTheme.clearProviders()` beside
`loaders.clear()` -- same reason: the registry must not outlive the loader
whose classes it holds, or a reload resolves against a stale class.

The registry lives in `DefaultTheme` (not a new class) because DefaultTheme
is already the single built-in-default answer and its callers stay
untouched:

```java
private static final List<ThemeProvider> providers = new ArrayList<>();

public static synchronized void register(ThemeProvider provider) {
    for (ThemeProvider p : providers)
        if (p.modeName().equals(provider.modeName())) {
            Log.error("theme for " + provider.modeName() + " not registered: taken");
            return;
        }
    providers.add(provider);
}

public static synchronized void clearProviders() {
    providers.clear();
}
```

First provider wins on a name collision, and the loser is logged -- the
`ModeList.register` pattern. Providers are consulted **before** the
built-in switch, which makes them general (an extension could even shadow
a core mode's default; documented, not encouraged) and lets core branches
migrate out one at a time with no ordering dance.

### The three consult sites

`getColor(mode, thing, dark)` grows a prelude, ahead of the `intern`-`==`
chain:

```java
if (mode != null) {
    Color c = providerColor(mode, thing, dark);   // scan providers, first modeName match answers
    if (c != null)
        return c;
    ...
```

`getStyle(mode, thing)` and `getLink(mode, thing)` gain the same prelude
(`getStyle` returns the first provider whose `getStyle` is not -1;
`getLink` the first non-null). The mode's own switch branch, `SHARED_COLORS`,
`LINKS`, and the editor-wide built-ins all stay as the fallback they are
today -- a provider answers *instead of* a mode branch, not instead of the
shared styles.

`FormatTable` needs no change: it already funnels every built-in lookup
through these three functions, and `listStyles` labels the source
`default <thing>` regardless of who answered, which stays true.

### Ordering, timing, lifetime

- Providers register in `registerServices`, before any `initialize`, so
  before any extension formatter can build a `FormatTable`. Format tables
  are built lazily and rebuilt on theme change (`Formatter.reset`), so
  every resolution happens after registration.
- `DefaultTheme.getColor` is also called with `mode == null` (Display,
  look-and-feel) -- those paths never consult providers.
- An extension disabled by preference registers nothing, and its mode is
  unregistered too, so nothing resolves its names.
- Reload: `shutdown` clears providers with the loaders, so a reloaded
  extension's fresh classes answer.
- A provider that throws is the extension's bug; the call sites do not
  catch (same stance as ModeProvider factories).

## Migration: sudoku moves out of core

The games extension adds `game/theme.clj`:

```clojure
(ns org.armedbear.j.game.theme
  (:gen-class
   :name org.armedbear.j.game.SudokuTheme
   :implements [org.armedbear.j.extension.ThemeProvider]))

(defn -modeName [_] "SudokuMode")

(defn -getColor [_this thing dark]
  (case thing
    "given"     (Color. (if dark 0x79c0ff 0x0550ae))
    "note"      (Color. (if dark 0x8b949e 0x6e7781))
    "digit1"    (Color. (if dark 0xef5350 0xd32f2f))
    ...
    nil))

(defn -getStyle [_this thing]
  (if (= thing "given") java.awt.Font/BOLD -1))
```

plus a `META-INF/services/org.armedbear.j.extension.ThemeProvider` naming
it. DefaultTheme's `SudokuMode` branches in `getColor` and `getStyle` are
deleted -- moved verbatim, same hex values, so every face resolves to the
identical color and the existing tests are the migration check. The face
names (`SudokuMode.color.digit1..9`, `given`, `note`) do not change, so
`doc/games.html` and any theme that already sets them are unaffected.

Minesweeper then never touches core: its `MinesweeperTheme` provider
supplies `digit1..8` (the classic blue/green/red/navy/maroon/cyan/black/
gray, light and dark variants) beside its mode. The Minesweeper design's
"DefaultTheme addition" step becomes a provider in the games jar.

Later candidates, each its own commit when someone cares: the other
mode branches (`BinaryMode`, `DirectoryMode`, `MarkdownMode`, ...) could
migrate to providers in their own extensions, shrinking DefaultTheme to
the editor-wide built-ins and shared styles. Not in scope here -- the
mechanism and one migrated game prove it.

## Testing

- `ThemeColorsTest` (or a new `ThemeProviderTest`): register a toy
  provider, assert `getColor`/`getStyle`/`getLink` answer for its mode
  and only its mode; assert a second provider for the same mode is
  refused (and logged); assert `clearProviders` restores the built-in
  answers. A provider registered for a core mode shadows its branch --
  assert that too, since it is now documented behavior.
- `FormatTableTest`: a table built for the toy mode resolves through the
  provider and `listStyles` labels it `default <thing>`.
- Games: the existing formatter test (`theFormatterColorsTheBoard...`)
  and `ThemeColorsTest` sudoku assertions (if any) must not move --
  byte-identical colors before and after the branch deletion is the
  migration proof.
- `bb test` full suite: the DefaultTheme branch deletion must be
  invisible to every core test.

## Phased plan

1. `ThemeProvider` interface; `DefaultTheme` registry + three preludes;
   `Extensions.registerServices` block + `shutdown` clear; unit tests
   with a toy provider.
2. Games: `game/theme.clj` (`SudokuTheme`) + services entry; delete
   DefaultTheme's `SudokuMode` branches; full suite green unchanged.
3. Minesweeper (games Phase 5) ships its provider from the start -- no
   DefaultTheme edit anywhere in its history.
