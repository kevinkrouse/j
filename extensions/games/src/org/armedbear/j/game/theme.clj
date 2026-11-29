;; The Sudoku theme: j's built-in default colors for the board, supplied
;; through the ThemeProvider service so the colors live with the game and
;; not in DefaultTheme's per-mode switch. FormatTable consults these as
;; the last fallback, under the user's preferences and the active theme,
;; through the format names the faces have always had: SudokuMode.color.
;; digit1..9, given, note.
(ns org.armedbear.j.game.theme
  (:gen-class
   :name org.armedbear.j.game.SudokuTheme
   :implements [org.armedbear.j.extension.ThemeProvider]))

(defn -modeName [_]
  "SudokuMode")

;; The board: clues bold blue, and the digits you enter colored by value
;; -- red, orange, yellow, green, blue, purple, pink, brown, gray -- deep
;; shades on a light ground, bright ones on a dark one.
(def ^:private colors
  {"given"  [0x0550ae 0x79c0ff]
   "note"   [0x6e7781 0x8b949e]
   "digit1" [0xd32f2f 0xef5350]
   "digit2" [0xf57c00 0xffa726]
   "digit3" [0xbf9300 0xffee58]
   "digit4" [0x2e7d32 0x66bb6a]
   "digit5" [0x1976d2 0x42a5f5]
   "digit6" [0x6a1b9a 0xce93d8]
   "digit7" [0xd81b60 0xf06292]
   "digit8" [0x8d6e63 0xa1887f]
   "digit9" [0x757575 0x9e9e9e]})

(defn -getColor [_this thing dark]
  (when-let [[light dark?] (colors thing)]
    (java.awt.Color. (if dark dark? light))))

(defn -getStyle [_this thing]
  (if (= thing "given") java.awt.Font/BOLD -1))

;; gen-class dispatches every interface method -- including Java's default
;; methods -- to a var, so the ones this provider does not override still
;; need a definition: sudoku's faces link through FormatTable's own chain.
(defn -getLink [_this _thing]
  nil)
