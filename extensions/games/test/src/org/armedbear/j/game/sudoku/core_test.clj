;; Pure logic tests: generation, solving, validation, moves. No editor, no
;; display -- this runs on a bare JVM via the build's clojure-test step.
(ns org.armedbear.j.game.sudoku.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [org.armedbear.j.game.sudoku.core :as core]))

(deftest peers-are-the-right-20
  (is (= 81 (count core/peers)))
  (is (every? #(= 20 (count %)) core/peers))
  (is (not-any? nil? (map core/peers (range 81))))
  (is (not ((core/peers 0) 0)))
  (is ((core/peers 0) 1))   ; same row
  (is ((core/peers 0) 9))   ; same column
  (is ((core/peers 0) 10))  ; same box
  (is (not ((core/peers 0) 81))))

(deftest units-are-27-units-of-9
  (let [u (core/units)]
    (is (= 27 (count u)))
    (is (every? #(= 9 (count %)) u))
    (is (= [0 1 2 3 4 5 6 7 8] (first u)))
    (is (= [0 9 18 27 36 45 54 63 72] (nth u 9)))
    (is (= [0 1 2 9 10 11 18 19 20] (nth u 18)))
    (is (= [60 61 62 69 70 71 78 79 80] (last u)))))

(deftest valid-full?-checks-every-unit
  (let [sol (:solution (core/new-game :easy))]
    (is (core/valid-full? sol))
    (is (not (core/valid-full? (assoc sol 0 (sol 1)))))  ; duplicate in row 0
    (is (not (core/valid-full? (assoc sol 0 0))))))      ; a hole

(deftest generated-puzzles-are-unique-and-consistent
  (doseq [d [:easy :medium :hard :expert]]
    (let [g (core/new-game d)]
      (testing (str d)
        (is (core/valid-full? (:solution g)))
        (is (= 1 (core/count-solutions (:board g))))
        (is (every? #(pos? ((:board g) %)) (:givens g)))
        (is (every? #(zero? ((:board g) %))
                    (remove (:givens g) (range 81))))
        (is (= (:solution g)
               (apply assoc (:board g)
                      (mapcat (fn [i] [i ((:solution g) i)])
                              (remove (:givens g) (range 81))))))))))

(deftest clue-counts-match-difficulty
  (is (<= (count (:givens (core/new-game :easy))) 40))
  (is (>= (count (:givens (core/new-game :expert))) 22)))

(deftest generated-boards-rate-within-their-difficulty
  ;; The difficulty's technique ceiling is a guarantee: a generated board
  ;; never needs a harder ladder move than its difficulty allows, and
  ;; never needs guessing at all.
  (doseq [d [:easy :medium :hard :expert]]
    (let [g (core/new-game d)
          r (core/rate (:board g))
          order '(:singles :pair :pointing :hidden-pair)]
      (is (= (some #{r} order) r) (str d " rates within the ladder"))
      (is (<= (.indexOf order r) (.indexOf order (get-in core/difficulties [d :ceiling])))
          (str d " stays at or below its ceiling")))))

(deftest the-rater-solves-what-it-rates
  (is (= :singles (core/rate (:solution (core/new-game :easy))))))

(deftest count-solutions-distinguishes-unique-from-ambiguous
  (let [g (core/new-game :easy)
        unique (:board g)
        ;; Blank out a whole row: many completions.
        ambiguous (assoc unique 0 0)]
    (is (= 1 (core/count-solutions unique)))
    (is (>= (core/count-solutions ambiguous 3) 1))))

(deftest conflicts-flags-row-column-and-box-duplicates
  (let [b (vec (repeat 81 0))]
    (is (= #{0 1} (core/conflicts (assoc b 0 5 1 5))))
    (is (= #{0 9} (core/conflicts (assoc b 0 5 9 5))))
    (is (= #{0 10} (core/conflicts (assoc b 0 5 10 5))))
    (is (= #{0 1 9 10} (core/conflicts (assoc b 0 5 1 5 9 5 10 5))))
    (is (empty? (core/conflicts b)))
    (is (empty? (core/conflicts (:solution (core/new-game :easy)))))))

(deftest set-cell-enters-and-protects-givens
  (let [g (core/new-game :easy)
        given (first (:givens g))
        empty (first (remove (:givens g) (range 81)))]
    (is (= 5 (get-in (core/set-cell g empty 5) [:board empty])))
    (is (= 1 (:moves (core/set-cell g empty 5))))
    (is (= (:board g) (:board (core/set-cell g given 5))))   ; given untouched
    (is (= (:board g) (:board (core/set-cell g empty 0))))   ; 0 is not a digit
    (is (= (:board g) (:board (core/set-cell g empty 10))))  ; out of range
    (is (= (:board g) (:board (core/set-cell g empty "x")))) ; not a number
    (is (= (:board g) (:board (core/set-cell g -1 5))))
    (is (= (:board g) (:board (core/set-cell g 81 5))))
    (is (= 7 (get-in (core/set-cell g empty "7") [:board empty]))))) ; string digit

(deftest erase-clears-only-playable-cells
  (let [g (core/new-game :easy)
        given (first (:givens g))
        empty (first (remove (:givens g) (range 81)))
        filled (core/set-cell g empty 4)]
    (is (zero? (get-in (core/erase filled empty) [:board empty])))
    (is (= (get-in g [:board given])
           (get-in (core/erase filled given) [:board given])))
    (is (= (:board (core/erase filled empty))
           (:board (core/erase (core/erase filled empty) empty))))))

(deftest undo-redo-round-trips-the-board
  (let [g (core/new-game :easy)
        empty (first (remove (:givens g) (range 81)))
        g1 (core/set-cell g empty 3)
        g2 (core/set-cell g1 empty 6)]
    (is (= (:board g1) (:board (core/undo g2))))
    (is (= (:board g2) (:board (core/redo (core/undo g2)))))
    (is (= (:board g) (:board (core/undo (core/undo g2)))))
    (is (= (:board g1) (:board (core/undo g2))))
    (is (= g (core/undo g))) ; nothing to undo
    (is (= g2 (core/redo g2))) ; nothing to redo
    (is (= 2 (:moves (core/redo (core/undo g2)))))))

(deftest a-new-move-clears-the-redo-stack
  (let [g (core/new-game :easy)
        empty (first (remove (:givens g) (range 81)))
        g1 (core/set-cell g empty 3)
        undone (core/undo g1)
        fresh (core/set-cell undone empty 8)]
    (is (empty? (:redo fresh)))))

(deftest moves-wrap-within-the-grid
  (let [g (core/new-game :easy)]
    (is (= 8 (:cursor (core/move (assoc g :cursor 0) :left))))
    (is (= 0 (:cursor (core/move (assoc g :cursor 8) :right))))
    (is (= 72 (:cursor (core/move (assoc g :cursor 0) :up))))
    (is (= 0 (:cursor (core/move (assoc g :cursor 72) :down))))
    (is (= 1 (:cursor (core/move (assoc g :cursor 0) :right))))
    (is (= 9 (:cursor (core/move (assoc g :cursor 0) :down))))))

(deftest solved-means-matching-the-solution
  (let [g (core/new-game :easy)]
    (is (not (core/solved? g)))
    (is (core/solved? (assoc g :board (:solution g))))))

(deftest parse-difficulty-accepts-only-known-names
  (is (= :hard (core/parse-difficulty "hard")))
  (is (= :hard (core/parse-difficulty "HARD")))
  (is (= :easy (core/parse-difficulty " easy ")))
  (is (nil? (core/parse-difficulty "impossible")))
  (is (nil? (core/parse-difficulty "")))
  (is (nil? (core/parse-difficulty nil)))
  (is (nil? (core/parse-difficulty 42))))

(deftest notes-toggle-on-empty-cells-only
  (let [g (core/new-game :easy)
        empty (first (remove (:givens g) (range 81)))
        given (first (:givens g))
        filled (core/set-cell g empty 3)
        n1 (core/toggle-note g empty 5)
        n2 (core/toggle-note n1 empty 7)]
    (is (= #{5} (get-in n1 [:notes empty])))
    (is (= #{5 7} (get-in n2 [:notes empty])))
    (is (= #{7} (get-in (core/toggle-note n2 empty 5) [:notes empty])))
    (is (nil? (get-in (core/toggle-note n1 empty 5) [:notes empty]))) ; last mark drops the entry
    (is (= g (core/toggle-note g given 5)))   ; givens take no notes
    (is (= filled (core/toggle-note filled empty 5))) ; filled cells neither
    (is (= g (core/toggle-note g empty 0)))   ; not a digit
    (is (= #{5} (get-in (core/toggle-note g empty "5") [:notes empty]))) ; string digit
    (is (= (:moves g) (:moves n2)))           ; notes are not moves
    (is (= (:history g) (:history n2)))))     ; and never enter undo history

(deftest committing-a-digit-clears-related-notes
  (let [g (core/new-game :easy)
        a (first (remove (:givens g) (range 81)))
        b (first (remove (:givens g) (core/peers a))) ; an empty peer of a
        d ((:solution g) a)
        e (inc (mod d 9))                             ; a different digit
        noted (assoc g :notes {a #{d} b #{d e}})
        placed (core/set-cell noted a d)]
    (is (nil? (get-in placed [:notes a])))       ; own cell's notes gone
    (is (= #{e} (get-in placed [:notes b])))))   ; peer's same digit gone

(deftest undo-and-redo-prune-the-notes-the-board-invalidates
  (let [g (core/new-game :easy)
        a (first (remove (:givens g) (range 81)))
        b (first (remove (:givens g) (core/peers a)))
        d ((:solution g) a)
        e (inc (mod d 9))
        placed (core/set-cell g a d)             ; clears notes as it commits
        undone (core/undo placed)
        ;; Marks added while the digit is undone...
        remarked (-> undone
                     (core/toggle-note a e)
                     (core/toggle-note b d))
        redone (core/redo remarked)]
    (is (= #{e} (get-in remarked [:notes a])))   ; marks live while undone
    (is (nil? (get-in redone [:notes a])))       ; redo's board refills a
    (is (nil? (get-in redone [:notes b])))))     ; and d next to a at b

(deftest hint-reveals-the-cursor-cell
  (let [g (core/new-game :easy)
        a (first (remove (:givens g) (range 81)))
        sa (get-in g [:solution a])
        given (first (:givens g))
        g1 (assoc g :cursor a)
        h1 (core/hint g1 a)]
    (is (= sa (get-in h1 [:board a])))
    (is (= 1 (:moves h1)))
    (is (= (:board g) (:board (core/undo h1))))  ; undo takes it back
    (is (= g (core/hint g given)))               ; givens are untouched
    (is (= h1 (core/hint h1 a)))                 ; already revealed
    (is (= g1 (core/hint g1 99)))                ; out of range
    ;; A wrong digit under the cursor is overwritten, not skipped.
    (let [wrong (core/set-cell g1 a (if (= sa 1) 2 1))
          fixed (core/hint wrong a)]
      (is (= sa (get-in fixed [:board a])))
      (is (= 2 (:moves fixed))))))

(deftest auto-clear-erases-the-same-digit-from-peers
  (let [g (core/new-game :easy)
        ;; A row with three empty cells: an easy board's 40 givens can
        ;; leave any given row with only one or two, so search for one.
        empties (some (fn [r]
                        (let [e (remove (:givens g) (range (* 9 r) (+ (* 9 r) 9)))]
                          (when (>= (count e) 3) e)))
                      (range 9))
        a (first empties)
        b (second empties)
        g1 (-> g (core/set-cell a 5) (core/set-cell b 5))
        ;; Committing 5 at a third cell wipes both peers' 5s.
        c (first (remove #{a b} empties))
        cleared (core/set-cell-auto-clear g1 c 5)]
    (is (= 5 (get-in cleared [:board c])))
    (is (zero? (get-in cleared [:board a])))
    (is (zero? (get-in cleared [:board b])))
    (is (= (inc (:moves g1)) (:moves cleared))) ; still one move
    (is (= (:board g1) (:board (core/undo cleared)))) ; undo restores both
    ;; A given holding the digit is never erased: a synthetic row where
    ;; cell 0 is a given 5, cell 1 a user 5, and 5 goes to cell 2.
    (let [st {:board (assoc (vec (repeat 81 0)) 0 5 1 5)
              :solution (vec (repeat 81 0))
              :givens #{0}
              :cursor 2
              :notes {}
              :history []
              :redo []
              :moves 0}
          cleared (core/set-cell-auto-clear st 2 5)]
      (is (zero? (get-in cleared [:board 1])))
      (is (= 5 (get-in cleared [:board 0]))))
    ;; A no-op commit stays a no-op.
    (is (= g1 (core/set-cell-auto-clear g1 a 5)))))
