;; Board to text: the lines j displays, where each cell sits, and which
;; style each cell wants. Pure -- no editor types -- so the geometry is
;; testable on a bare JVM.
;;
;; One character per cell, one space between cells, a rounded
;; box-drawing frame around the board (the same BoxDrawing geometry
;; sudoku's frame uses, its rounded corners):
;;
;;   ╭─────────────────╮
;;   │ ■ F 1 · 1 · · · │
;;   │ F 2 · 1 · · 2 ■ │
;;   │ 1 · · · · 2 ■ ■ │
;;   │ 1 · · · 2 ■ ■ ■ │
;;   ╰─────────────────╯
;;
;; Unrevealed ■, flagged F, a revealed number 1-8, a revealed zero ·,
;; and mines on a loss as * (see :cell-style for who gets which face).
;; Unlike sudoku there is no title line: the status line already names
;; the game and its size, and a reveal can start at the very first row.
;;
;; Cell (r, c) holds its character at line 1 + r, column 2 + 2*c. render
;; returns
;;
;;   {:lines      the strings to setText
;;    :cell-pos   cell-index -> [line col] of the cell character
;;    :cell-style cell-index -> :hidden, :flag, :zero, :mine, :boom (the
;;                mine you stepped on), or the digit itself for a number;
;;                the cursor cell needs no style -- the block caret
;;                covers it}
;;    :status     the status-line string}
(ns org.armedbear.j.game.minesweeper.render
  (:require [org.armedbear.j.game.minesweeper.core :as core]))

(defn- cell-char
  "The one character for a cell: ■ unrevealed, F flagged, * a mine on a
  loss, · a revealed zero, the count for a number."
  [{:keys [mine? adj revealed? flagged?]}]
  (cond
    (not revealed?) (if flagged? "F" "■")
    mine? "*"
    (zero? adj) "·"
    :else (str adj)))

(defn- frame
  "A run of n fill characters between the two corner characters."
  [left fill right n]
  (apply str left (concat (repeat n fill) [right])))

(defn render
  "The display for a game state."
  [{:keys [rows cols board difficulty] :as game}]
  (let [inner (+ 1 (* 2 cols))
        lines (vec (concat
                    [(frame "╭" "─" "╮" inner)]
                    (map (fn [r]
                           (apply str "│ "
                                  (concat (interpose " "
                                                     (map #(cell-char (board (+ (* r cols) %)))
                                                          (range cols)))
                                          [" │"])))
                         (range rows))
                    [(frame "╰" "─" "╯" inner)]))
        cell-pos (zipmap (range (* rows cols))
                         (for [i (range (* rows cols))]
                           [(inc (quot i cols)) (+ 2 (* 2 (mod i cols)))]))
        cell-style (zipmap (range (* rows cols))
                           (for [i (range (* rows cols))]
                             (let [{:keys [mine? adj revealed? flagged?]} (board i)]
                               (cond
                                 (not revealed?) (if flagged? :flag :hidden)
                                 (= i (:boom game)) :boom
                                 mine? :mine
                                 (zero? adj) :zero
                                 :else adj))))]
    {:lines lines
     :cell-pos cell-pos
     :cell-style cell-style
     :status (str "Minesweeper " (name difficulty) " - " (core/flags-left game) " flags"
                  (when (:lost? game) " - boom!")
                  (when (core/won? game) " - cleared!"))}))
