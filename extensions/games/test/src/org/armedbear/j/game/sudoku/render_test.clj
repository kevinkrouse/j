;; Render invariants: the board's geometry, the cell map, the styles. Pure,
;; no editor.
(ns org.armedbear.j.game.sudoku.render-test
  (:require [clojure.test :refer [deftest is testing]]
            [org.armedbear.j.game.sudoku.core :as core]
            [org.armedbear.j.game.sudoku.render :as render]))

(defn- block
  "The nine characters of cell i's mini-grid, row-major."
  [r i]
  (let [[l c] (get (:cell-pos r) i)]
    (mapcat (fn [dl] (map (fn [dc] (nth (nth (:lines r) (+ l dl)) (+ c dc)))
                          [-1 0 1]))
            [-1 0 1])))

(deftest the-board-is-32-lines-of-37-columns
  (let [r (render/render (core/new-game :easy))
        lines (:lines r)]
    (is (= 32 (count lines)))
    (is (= "Sudoku easy" (first lines)))
    (is (= 37 (count (second lines))))
    (is (every? #(= 37 (count %)) (drop 1 lines)))))

(deftest the-frame-is-box-drawing
  (let [lines (:lines (render/render (core/new-game :easy)))]
    (is (= \┌ (first (lines 1))))
    (is (= \┐ (last (lines 1))))
    (is (= \├ (first (lines 11))))
    (is (= \├ (first (lines 21))))
    (is (= \└ (first (lines 31))))
    (is (= \┘ (last (lines 31))))
    (doseq [n (remove #{1 11 21 31} (range 2 31))]
      (is (= \│ (first (lines n))))
      (is (= \│ (last (lines n)))))))

(deftest cell-pos-points-at-the-center
  (let [g (core/new-game :easy)
        r (render/render g)]
    (is (= [3 2] (get (:cell-pos r) 0)))
    (is (= [3 34] (get (:cell-pos r) 8)))
    (is (= [29 2] (get (:cell-pos r) 72)))
    (is (= [29 34] (get (:cell-pos r) 80)))
    (doseq [i (range 81)
            :let [[l c] (get (:cell-pos r) i)
                  v (get (:board g) i)
                  ch (nth (nth (:lines r) l) c)]]
      (is (= ch (if (pos? v) (char (+ 48 v)) \·))))))

(deftest a-digit-sits-alone-in-the-middle-and-empties-are-nine-dots
  (let [g0 (core/new-game :easy)
        i (first (remove (:givens g0) (range 81)))
        g (core/set-cell g0 i 5)
        r (render/render g)]
    (is (= "    5    " (apply str (block r i))))
    (is (= "·········" (apply str (block r (nth (remove (:givens g0) (range 81)) 2)))))
    (let [given (first (:givens g0))]
      (is (= (str "    " (get-in g [:board given]) "    ") (apply str (block r given)))))))

(deftest cell-at-inverts-the-whole-mini-grid
  (let [r (render/render (core/new-game :easy))]
    (doseq [i (range 81)
            :let [[l c] (get (:cell-pos r) i)]
            dl [-1 0 1]
            dc [-1 0 1]]
      (is (= i (render/cell-at (+ l dl) (+ c dc)))))
    (is (every? nil? [(render/cell-at 0 0)    ; the title line
                      (render/cell-at 1 1)    ; a border line
                      (render/cell-at 11 5)   ; a mid border line
                      (render/cell-at 2 0)    ; a border column
                      (render/cell-at 2 12)   ; an intra-block border
                      (render/cell-at 2 36)   ; the right border
                      (render/cell-at 2 4)    ; the space between cells
                      (render/cell-at 32 2)])))) ; below the board

(deftest styles-name-givens-users-conflicts-and-the-cursor
  (let [g (core/new-game :easy)
        given (first (:givens g))
        empties (remove (:givens g) (range 81))
        a (first empties)
        b (second empties)
        digit ((:solution g) a)                 ; cannot conflict with a given
        g1 (-> g
               (assoc :cursor b)
               (core/set-cell a digit))
        r (render/render g1)]
    (is (= :given (get (:cell-style r) given)))
    (is (= digit (get (:cell-style r) a)))      ; the digit itself, for rainbow
    (is (= :empty (get (:cell-style r) (nth empties 2))))
    (is (= :cursor (get (:cell-style r) b)))
    ;; The face map is the style without the cursor override: the
    ;; formatter shades the cell's 3x3 from the face, so the caret
    ;; never punches a hole in a given's or a digit's shade.
    (is (= :empty (get (:cell-face r) b)))
    (is (= :given (get (:cell-face r) given)))))

(deftest conflicts-flag-duplicate-digits
  (let [g (core/new-game :easy)
        ;; Two distinct empty cells in row 0: fill both with 5.
        empties (remove (:givens g) (range 9))
        a (first empties)
        b (second empties)
        g1 (-> g (core/set-cell a 5) (core/set-cell b 5)
               ;; The cursor must not sit on either: it outranks conflict.
               (assoc :cursor (first (remove #{a b} (range 81)))))
        r (render/render g1)]
    (is (= :conflict (get (:cell-style r) a)))
    (is (= :conflict (get (:cell-style r) b)))))

(deftest the-cursor-wins-over-a-conflict
  (let [g (core/new-game :easy)
        empties (remove (:givens g) (range 9))
        a (first empties)
        b (second empties)
        g1 (-> g (core/set-cell a 5) (core/set-cell b 5) (assoc :cursor a))
        r (render/render g1)]
    (is (= :cursor (get (:cell-style r) a)))
    (is (= :conflict (get (:cell-face r) a)))   ; the shade stays under the caret
    (is (= :conflict (get (:cell-style r) b)))))

(deftest notes-show-every-candidate-at-its-own-position
  (let [g0 (core/new-game :easy)
        i (first (remove (:givens g0) (range 81)))
        g (assoc g0 :cursor (second (remove (:givens g0) (range 81)))) ; off i
        one (render/render (assoc g :notes {i #{7}}))
        many (render/render (assoc g :notes {i #{1 5 9}}))]
    ;; A lone mark shows as its digit at the position it names.
    (is (= "······7··" (apply str (block one i))))
    (is (= :note (get (:cell-style one) i)))
    ;; Every candidate is visible, each at its own position -- no ?.
    (is (= "1···5···9" (apply str (block many i))))
    (is (= \1 (nth (block many i) 0)))
    (is (= \5 (nth (block many i) 4)))
    (is (= \9 (nth (block many i) 8)))
    (is (= :note (get (:cell-style many) i)))
    ;; The digit still wins over marks, and an empty cell is still dots.
    (is (= "    5    " (apply str (block (render/render (core/set-cell g i 5)) i))))))

(deftest the-status-line-says-the-game-state
  (let [g (core/new-game :medium)
        r (render/render g)]
    (is (= "Sudoku medium - 0 moves" (:status r)))
    (is (= "Sudoku medium - 1 moves"
           (:status (render/render (core/set-cell g
                                                  (first (remove (:givens g) (range 81)))
                                                  5)))))
    (is (= "Sudoku medium - 0 moves - solved!"
           (:status (render/render (assoc g :board (:solution g))))))))
