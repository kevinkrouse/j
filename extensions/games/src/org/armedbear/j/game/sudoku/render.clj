;; Board to text: the lines j displays, where each cell sits, and which
;; style each cell wants. Pure -- no editor types -- so the geometry is
;; testable on a bare JVM.
;;
;; The board is drawn with Unicode box-drawing characters, three cells
;; wide and three rows tall per block. A cell is a 3x3 mini-grid: a
;; pencil mark shows as its digit at the position that digit names (1
;; top-left ... 9 bottom-right), an entered or given digit sits alone
;; in the middle, and an empty cell is nine dots:
;;
;;   ┌───────────┬───────────┬───────────┐
;;   │·2· ··· ···│··· ··· ···│··· ··· ···│
;;   │ 5  4·· ···│··· ··· ···│··· ··· ···│
;;   │··· ··· ···│··· ··· ···│··· ··· ···│
;;   ├───────────┼───────────┼───────────┤
;;
;; The first cell holds the entered digit 5 (alone in the middle), the
;; second the pencil marks 2 and 4 at their own positions. Every
;; candidate of a cell is visible in its natural position, so there is
;; no "?" collapse and no status-line readout needed for the grid. The
;; formatter paints a light shade of the digit's own color behind the
;; whole 3x3 of an entered or given digit -- the shade is what makes
;; the mini-grid read as one unit.
;;
;; Cell (r, c) spans text rows 2 + 10*(r/3) + 3*(r%3) .. +2 and
;; columns 1 + 12*(c/3) + 4*(c%3) .. +2 (the block borders and the
;; spaces between cells shift them); its center -- where an entered
;; digit sits and where the caret parks -- is at the middle of that
;; span. render returns
;;
;;   {:lines      the strings to setText
;;    :cell-pos   cell-index -> [line col] of the cell's center
;;    :cell-style cell-index -> :cursor on the cursor cell, else the
;;                face: :given, the digit itself for a user entry,
;;                :conflict, :note, or :empty
;;    :cell-face  the same map without the :cursor override -- the
;;                formatter shades the whole 3x3 from the face while
;;                the caret covers the center
;;    :cell-notes cell-index -> #{digits}, the pencil marks
;;    :status     the status-line string}
;;
;; :cursor wins over :conflict, which wins over :given/:user: the block
;; caret covers the cell's center and redraws that character inverted,
;; so the cell's own style must not fight the caret.
(ns org.armedbear.j.game.sudoku.render
  (:require [org.armedbear.j.game.sudoku.core :as core]))

(def ^:private top    "┌───────────┬───────────┬───────────┐")
(def ^:private mid    "├───────────┼───────────┼───────────┤")
(def ^:private bottom "└───────────┴───────────┴───────────┘")

(defn- cell-chars
  "The three characters of one mini-grid row (sub-row sr) of a cell:
  an entered or given digit alone in the middle, pencil marks at the
  positions they name, an empty cell as dots."
  [v notes sr]
  (mapv (fn [sc]
          (let [d (inc (+ (* 3 sr) sc))]
            (cond
              (pos? v) (if (= d 5) (str v) " ")
              (some #{d} notes) (str d)
              :else "·")))
        (range 3)))

(defn- cell-line
  "The text row for board row r's mini-grid row sr:
  │aaa bbb ccc│ddd eee fff│..."
  [board notes r sr]
  (apply str
         (concat
          (mapcat (fn [bc]
                    (concat ["│"]
                            (interpose " "
                                       (mapv (fn [ci]
                                               (let [idx (+ (* r 9) (* 3 bc) ci)]
                                                 (apply str (cell-chars (board idx) (notes idx) sr))))
                                             (range 3)))))
                  (range 3))
          ["│"])))

(defn cell-line?
  "Whether line n holds cell characters (as opposed to a border or the
  title). Cell rows come in runs of three, then a border: borders sit
  at lines 1, 11, 21, 31."
  [n]
  (and (<= 2 n 31) (not= 9 (mod (- n 2) 10))))

(defn render
  "The display for a game state."
  [{:keys [board cursor difficulty moves notes] :as state}]
  (let [lines (vec (concat
                    [(str "Sudoku " (name difficulty))]
                    [top]
                    (mapcat (fn [br]
                              (concat (mapcat (fn [r3]
                                                (mapv #(cell-line board notes (+ (* 3 br) r3) %) (range 3)))
                                              (range 3))
                                      [(if (= 2 br) bottom mid)]))
                            (range 3))))
        cell-pos (zipmap (range 81)
                         (for [i (range 81)]
                           [(+ 3 (* 10 (quot (core/row-of i) 3)) (* 3 (mod (core/row-of i) 3)))
                            (+ 2 (* 12 (quot (core/col-of i) 3)) (* 4 (mod (core/col-of i) 3)))]))
        conflicts (core/conflicts board)
        cell-face (zipmap (range 81)
                          (for [i (range 81)]
                            (cond
                              (conflicts i) :conflict
                              ((:givens state) i) :given
                              (pos? (board i)) (board i)
                              (seq (notes i)) :note
                              :else :empty)))
        cell-style (assoc cell-face cursor :cursor)]
    {:lines lines
     :cell-pos cell-pos
     :cell-style cell-style
     :cell-face cell-face
     :cell-notes notes
     :status (str "Sudoku " (name difficulty) " - " moves " moves"
                  (when (core/solved? state) " - solved!"))}))

(defn cell-at
  "The cell whose mini-grid covers [line col], or nil -- any of the
  nine characters, not just the center, for mouse clicks and
  caret-restoring."
  [line col]
  (when (cell-line? line)
    (let [n (- line 2)
          q (- col 1)
          bc (quot q 12)]
      (when (and (<= 0 q) (<= 0 bc 2)
                 (not= 3 (mod q 4)))
        (+ (* 9 (+ (* 3 (quot n 10)) (quot (mod n 10) 3)))
           (* 3 bc)
           (quot (mod q 12) 4))))))
