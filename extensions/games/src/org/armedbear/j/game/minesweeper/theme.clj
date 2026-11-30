;; The Minesweeper theme: j's built-in default colors for the board,
;; supplied through the ThemeProvider service so the colors live with
;; the game and not in DefaultTheme. FormatTable consults these as the
;; last fallback, under the user's preferences and the active theme,
;; through the format names the faces have always had:
;; MinesweeperMode.color.digit1..8, flag.
(ns org.armedbear.j.game.minesweeper.theme
  (:gen-class
   :name org.armedbear.j.game.MinesweeperTheme
   :implements [org.armedbear.j.extension.ThemeProvider]))

(defn -modeName [_]
  "MinesweeperMode")

;; The classic minesweeper faces -- 1 blue, 2 green, 3 red, 4 navy,
;; 5 maroon, 6 cyan, 7 black, 8 gray -- deep shades on a light ground,
;; bright ones on a dark one. 7's black flips to near-white on a dark
;; ground, or it would be invisible.
(def ^:private colors
  {"digit1" [0x1976d2 0x42a5f5]
   "digit2" [0x2e7d32 0x66bb6a]
   "digit3" [0xd32f2f 0xef5350]
   "digit4" [0x0d47a1 0x82b1ff]
   "digit5" [0x8d2d2d 0xe57373]
   "digit6" [0x00838f 0x4dd0e1]
   "digit7" [0x1f2328 0xe6edf3]
   "digit8" [0x6e7781 0x8b949e]})

(defn -getColor [_this thing dark]
  (when-let [[light dark?] (colors thing)]
    (java.awt.Color. (if dark dark? light))))

;; A flag is bold; the error color itself comes through the face's link
;; to escapeError, not from here.
(defn -getStyle [_this thing]
  (if (= thing "flag") java.awt.Font/BOLD -1))

;; gen-class dispatches every interface method -- including Java's
;; default methods -- to a var, so the ones this provider does not
;; override still need a definition.
(defn -getLink [_this _thing]
  nil)
