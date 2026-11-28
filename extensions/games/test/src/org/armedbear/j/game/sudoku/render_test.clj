;; Render invariants: the board's geometry, the cell map, the styles. Pure,
;; no editor.
(ns org.armedbear.j.game.sudoku.render-test
  (:require [clojure.test :refer [deftest is testing]]
            [org.armedbear.j.game.sudoku.core :as core]
            [org.armedbear.j.game.sudoku.render :as render]))

(deftest the-board-is-14-lines-of-25-columns
  (let [r (render/render (core/new-game :easy))
        lines (:lines r)]
    (is (= 14 (count lines)))
    (is (= "Sudoku easy" (first lines)))
    (is (= 25 (count (second lines))))
    (is (every? #(= 25 (count %)) (drop 1 lines)))))

(deftest the-frame-is-box-drawing
  (let [lines (:lines (render/render (core/new-game :easy)))]
    (is (= \┌ (first (lines 1))))
    (is (= \┐ (last (lines 1))))
    (is (= \├ (first (lines 5))))
    (is (= \├ (first (lines 9))))
    (is (= \└ (first (lines 13))))
    (is (= \┘ (last (lines 13))))
    (doseq [n [2 3 4 6 7 8 10 11 12]]
      (is (= \│ (first (lines n))))
      (is (= \│ (last (lines n)))))))

(deftest cell-pos-points-at-the-digit
  (let [g (core/new-game :easy)
        r (render/render g)
        lines (:lines r)]
    (is (= [2 2] (get (:cell-pos r) 0)))
    (is (= [2 22] (get (:cell-pos r) 8)))
    (is (= [12 2] (get (:cell-pos r) 72)))
    (is (= [12 22] (get (:cell-pos r) 80)))
    (doseq [i (range 81)
            :let [[l c] (get (:cell-pos r) i)
                  v (get (:board g) i)
                  ch (nth (lines l) c)]]
      (is (= ch (if (pos? v) (char (+ 48 v)) \·))))))

(deftest cell-at-inverts-cell-pos
  (let [r (render/render (core/new-game :easy))]
    (doseq [i (range 81)
            :let [[l c] (get (:cell-pos r) i)]]
      (is (= i (render/cell-at l c))))
    (is (every? nil? [(render/cell-at 0 0)    ; the title line
                      (render/cell-at 1 1)    ; a border line
                      (render/cell-at 5 2)    ; a mid border line
                      (render/cell-at 2 0)    ; a border column
                      (render/cell-at 2 24)   ; the right border
                      (render/cell-at 2 3)    ; an odd column
                      (render/cell-at 14 2)])))) ; below the board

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
    (is (= :cursor (get (:cell-style r) b)))))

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
    (is (= :conflict (get (:cell-style r) b)))))

(deftest notes-show-as-a-lone-digit-or-a-question-mark
  (let [g0 (core/new-game :easy)
        i (first (remove (:givens g0) (range 81)))
        g (assoc g0 :cursor (second (remove (:givens g0) (range 81)))) ; off i
        [l c] (get (:cell-pos (render/render g)) i)
        one (render/render (assoc g :notes {i #{7}}))
        many (render/render (assoc g :notes {i #{1 5 9}}))]
    ;; A cell holds one character: a lone mark shows as its digit,
    ;; several collapse to ? (the full set goes in the status line).
    (is (= \7 (nth (nth (:lines one) l) c)))
    (is (= :note (get (:cell-style one) i)))
    (is (= \? (nth (nth (:lines many) l) c)))
    (is (= :note (get (:cell-style many) i)))
    ;; The digit still wins over marks, and an empty cell is still ·.
    (is (= \5 (nth (nth (:lines (render/render (core/set-cell g i 5))) l) c)))))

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
