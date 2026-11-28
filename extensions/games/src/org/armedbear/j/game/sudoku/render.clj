;; Board to text: the lines j displays, where each cell's digit sits, and
;; which style each cell wants. Pure -- no editor types -- so the geometry
;; is testable on a bare JVM.
;;
;; The board is drawn with Unicode box-drawing characters, three cells wide
;; and three rows tall per block, empty cells as ·:
;;
;;   ┌───────┬───────┬───────┐
;;   │ 5 3 · │ 7 · · │ · · · │
;;   │ 6 · · │ · · · │ · · · │
;;   │ 6 · · │ · · 1 │ 9 · 5 │
;;   ├───────┼───────┼───────┤
;;
;; A cell holds one character, so pencil marks cannot all fit: a lone mark
;; shows as its digit, two or more as ?, and the cursor cell's full set
;; goes in the status line.
;;
;; Cell (r, c) holds its digit at line 2 + 4*(r/3) + r%3, column
;; 2 + 2*c + 2*(c/3) (the block borders shift the columns). render returns
;;
;;   {:lines      the strings to setText
;;    :cell-pos   cell-index -> [line col] of the digit
;;    :cell-style cell-index -> :given, the digit itself for a user entry,
;;                :conflict, :note (a pencil mark shown in the cell),
;;                :cursor, or :empty
;;    :cell-notes cell-index -> #{digits}, the pencil marks
;;    :status     the status-line string}
;;
;; :cursor wins over :conflict, which wins over :given/:user: the block
;; caret covers the cursor cell and redraws its digit inverted, so the
;; cell's own style must not fight the caret.
(ns org.armedbear.j.game.sudoku.render
  (:require [org.armedbear.j.game.sudoku.core :as core]))

(def ^:private top    "┌───────┬───────┬───────┐")
(def ^:private mid    "├───────┼───────┼───────┤")
(def ^:private bottom "└───────┴───────┴───────┘")

(defn- cell-char
  "The one character for a cell: its digit, a lone pencil mark, ? when
  there are several (the full set shows in the status line), or ·."
  [v notes]
  (cond
    (pos? v) (str v)
    (= 1 (count notes)) (str (first notes))
    (seq notes) "?"
    :else "·"))

(defn- cell-line
  "The text row for board row r: │ d d d │ d d d │ d d d │"
  [board notes r]
  (apply str
         (concat
          (mapcat (fn [bc]
                    (concat ["│ "]
                            (mapcat (fn [ci]
                                      (let [idx (+ (* r 9) (* 3 bc) ci)]
                                        [(str (cell-char (board idx) (notes idx)) " ")]))
                                    (range 3))))
                  (range 3))
          ["│"])))

(defn cell-line?
  "Whether line n holds cell digits (as opposed to a border or the title)."
  [n]
  (and (<= 2 n 12) (not= 1 (mod n 4))))

(defn render
  "The display for a game state."
  [{:keys [board cursor difficulty moves notes] :as state}]
  (let [lines (vec (concat
                    [(str "Sudoku " (name difficulty))]
                    [top]
                    (mapcat (fn [br]
                              (concat (mapv #(cell-line board notes (+ (* 3 br) %)) (range 3))
                                      [(if (= 2 br) bottom mid)]))
                            (range 3))))
        cell-pos (zipmap (range 81)
                         (for [i (range 81)]
                           [(+ 2 (* 4 (quot (core/row-of i) 3)) (mod (core/row-of i) 3))
                            (+ 2 (* 2 (core/col-of i)) (* 2 (quot (core/col-of i) 3)))]))
        conflicts (core/conflicts board)
        cell-style (zipmap (range 81)
                           (for [i (range 81)]
                             (cond
                               (= i cursor) :cursor
                               (conflicts i) :conflict
                               ((:givens state) i) :given
                               (pos? (board i)) (board i)
                               (seq (notes i)) :note
                               :else :empty)))]
    {:lines lines
     :cell-pos cell-pos
     :cell-style cell-style
     :cell-notes notes
     :status (str "Sudoku " (name difficulty) " - " moves " moves"
                  (when (core/solved? state) " - solved!"))}))

(defn cell-at
  "The cell whose digit is at [line col], or nil. The inverse of
  :cell-pos, for mouse clicks and caret-restoring."
  [line col]
  (let [r (+ (* 3 (quot (- line 2) 4)) (mod (- line 2) 4))
        q (when (>= col 2) (quot (- col 2) 2))
        c (when q (+ (* 3 (quot q 4)) (mod q 4)))]
    (when (and q (cell-line? line) (even? col) (< (mod q 4) 3)
               (<= 0 r 8) (<= 0 c 8))
      (+ (* r 9) c))))
