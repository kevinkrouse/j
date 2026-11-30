;; Pure minesweeper: no editor, no files. The invariants the game lives
;; on -- the first click never loses, the numbers match the mines, the
;; cascade opens exactly the zero-connected region -- over many random
;; seeds, plus the small hand-built boards where a subtle bug (a wrap, a
;; flag that blocks a chord) hides from random ones.
(ns org.armedbear.j.game.minesweeper.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [org.armedbear.j.game.minesweeper.core :as core]))

(defn- mine-set [game]
  (into #{} (keep-indexed #(when (:mine? %2) %1)) (:board game)))

(defn- opened-game
  "A beginner game with the first reveal done and still in progress. On
  a rare board the centre opening cascades over everything, and reveal
  and flag are no-ops on a finished game -- retry until the opening
  leaves the game live."
  []
  (let [g (core/reveal (core/new-game :beginner) 40)]
    (if (core/finished? g) (recur) g)))

(deftest presets-are-the-classic-sizes
  (is (= {:rows 9 :cols 9 :mines 10} (:beginner core/difficulties)))
  (is (= {:rows 16 :cols 16 :mines 40} (:intermediate core/difficulties)))
  (is (= {:rows 16 :cols 30 :mines 99} (:expert core/difficulties))))

(deftest parse-difficulty-accepts-exactly-the-presets
  (is (= :beginner (core/parse-difficulty "beginner")))
  (is (= :expert (core/parse-difficulty "  EXPERT ")))
  (is (nil? (core/parse-difficulty "impossible")))
  (is (nil? (core/parse-difficulty nil)))
  (is (nil? (core/parse-difficulty ""))))

(deftest new-game-is-empty-and-unplaced
  (doseq [d (keys core/difficulties)]
    (let [{:keys [rows cols mines] :as g} (core/new-game d)]
      (is (= (* rows cols) (count (:board g))))
      (is (every? #(not (:mine? %)) (:board g)))
      (is (not (:mines-placed? g)))
      (is (not (core/finished? g)))
      (is (not (core/in-progress? g)))
      (is (= mines (core/flags-left g)))
      (is (= 0 (count (filter :revealed? (:board g))))))))

(deftest first-click-never-loses
  (dotimes [n 200]
    (doseq [d (keys core/difficulties)]
      (let [g (core/new-game d)
            i (rand-int (* (:rows g) (:cols g)))
            g (core/reveal g i)]
        (is (not (:lost? g)) "first reveal must not hit a mine")
        (is (:mines-placed? g))
        (is (not ((mine-set g) i)))
        (is (every? #(not ((mine-set g) %)) (core/neighbors g i))
            "the clicked cell's neighbors are mine-free too")))))

(deftest mines-are-placed-exactly-once-and-counted-right
  (dotimes [n 50]
    (let [g (-> (core/new-game :beginner) (core/reveal 40))
          b (:board g)]
      (is (= 10 (count (filter :mine? b))))
      (doseq [i (range 81)]
        (is (= (:adj (b i))
               (count (filter :mine? (map b (core/neighbors g i))))))))))

(deftest cascade-opens-exactly-the-zero-region
  (dotimes [n 50]
    (let [g (-> (core/new-game :beginner) (core/reveal 0))
          opened (into #{} (keep-indexed #(when (:revealed? %2) %1)) (:board g))]
      (is (opened 0))
      ;; Completeness: every opened zero's unflagged non-mine neighbors
      ;; are opened too -- the flood reached them all. (The soundness
      ;; direction, that every opened cell borders an opened zero or is
      ;; one, holds by construction and proves nothing.)
      (is (every? (fn [z]
                    (every? opened
                            (remove #(or (:flagged? ((:board g) %))
                                         (:mine? ((:board g) %)))
                                    (core/neighbors g z))))
                  (filter #(zero? (:adj ((:board g) %))) opened)))
      (is (every? #(not (:mine? ((:board g) %))) opened)
          "a cascade never opens a mine"))))

(deftest flags-block-reveal-not-chord
  (let [g (opened-game)
        i (first (keep-indexed #(when (and (not (:mine? %2)) (not (:revealed? %2))) %1)
                               (:board g)))
        _ (assert i "a beginner board leaves unrevealed safe cells")
        _ (assert (not (:flagged? ((:board g) i))))]
    (is (:revealed? ((:board (core/reveal g i)) i)) "a fresh cell reveals")
    (let [f (core/toggle-flag g i)]
      (is (:flagged? ((:board f) i)))
      (is (identical? f (core/reveal f i)) "a flagged cell does not reveal")
      (is (not (:flagged? ((:board (core/toggle-flag f i)) i))) "flag flips back"))))

(deftest a-flag-placed-before-the-first-reveal-survives-it
  ;; place-mines rebuilds the whole board vector; it must carry the
  ;; player's flags across, or flagging before the opening click would
  ;; silently erase the flag.
  (let [g (-> (core/new-game :beginner) (core/toggle-flag 0))
        g (core/reveal g 40)]
    (is (:mines-placed? g))
    (is (:flagged? ((:board g) 0)))
    (is (not (:revealed? ((:board g) 0))))))

(deftest a-flagged-cell-refuses-the-first-reveal-too
  ;; The flag gate runs before mine placement: a flagged cell does not
  ;; open, and the mines stay unplaced until some other cell opens.
  (let [g (-> (core/new-game :beginner) (core/toggle-flag 40))]
    (is (identical? g (core/reveal g 40)))
    (is (not (:mines-placed? g)))))

(deftest stepping-on-a-mine-ends-it-and-shows-every-mine
  (let [g (opened-game)
        mine (first (keep-indexed #(when (:mine? %2) %1) (:board g)))
        lost (core/reveal g mine)]
    (is (:lost? lost))
    (is (core/finished? lost))
    (is (not (core/won? lost)))
    (is (not (core/in-progress? lost)))
    (is (= mine (:boom lost)))
    (is (every? :revealed? (filter :mine? (:board lost))))
    (is (identical? lost (core/reveal lost 0)) "a dead game reveals nothing more")
    (is (identical? lost (core/toggle-flag lost 0)) "or takes flags")))

(deftest clearing-the-board-wins
  (let [g (core/reveal (core/new-game :beginner) 40)
        safe (remove #(:mine? ((:board g) %)) (range 81))
        cleared (reduce core/reveal g safe)]
    (is (core/finished? cleared))
    (is (core/won? cleared))
    (is (not (:lost? cleared)))
    (is (not (core/in-progress? cleared)))
    (is (every? :revealed? (remove :mine? (:board cleared))))
    (is (every? (comp not :revealed?) (filter :mine? (:board cleared)))
        "the mines stay buried on a win")))

(deftest in-progress-needs-a-reveal-not-a-flag
  (let [g (core/new-game :beginner)]
    (is (not (core/in-progress? g)))
    (is (not (core/in-progress? (core/toggle-flag g 0)))
        "flags alone are not progress")
    (let [opened (opened-game)]
      (is (core/in-progress? opened))
      (let [mine (first (keep-indexed #(when (:mine? %2) %1) (:board opened)))]
        (is (not (core/in-progress? (core/reveal opened mine))))))))

(deftest chord-reveals-neighbors-only-when-flags-match
  ;; A hand-built board: one mine at index 0 of a 3x3, so cell 4 is a 1
  ;; whose only mine neighbor is 0.
  (let [base (assoc (core/new-game :beginner)
                    :mines-placed? true
                    :rows 3 :cols 3 :mines 1
                    :board (mapv (fn [i]
                                   {:mine? (= i 0)
                                    :adj (count (filter #{0} (core/neighbors {:rows 3 :cols 3} i)))
                                    :revealed? false
                                    :flagged? false})
                                 (range 9)))
        opened (core/reveal base 4)]
    (is (:revealed? ((:board opened) 4)))
    (is (not (:revealed? ((:board opened) 0))) "the mine sits unrevealed")
    ;; Chord without the flag: the count does not match, nothing happens.
    (is (identical? opened (core/chord opened 4)))
    (let [flagged (core/toggle-flag opened 0)
          chorded (core/chord flagged 4)]
      (is (every? :revealed? (map (:board chorded) (remove #{0} (core/neighbors flagged 4))))
          "a matched chord opens every unflagged neighbor")
      (is (not (:revealed? ((:board chorded) 0))) "the flag itself stays closed"))
    ;; A wrong flag: chord reveals the mine and loses.
    (let [wrong (core/toggle-flag opened 8)
          boom (core/chord wrong 4)]
      (is (:lost? boom) "a wrong flag under a chord is the classic loss"))))

(deftest move-clamps-at-the-edges
  (let [g (assoc (core/new-game :beginner) :cursor 0)]
    (is (= 0 (:cursor (core/move g :left))))
    (is (= 0 (:cursor (core/move g :up))))
    (is (= 1 (:cursor (core/move g :right))))
    (is (= 9 (:cursor (core/move g :down))))
    (let [g (assoc (core/new-game :beginner) :cursor 80)]
      (is (= 80 (:cursor (core/move g :right))))
      (is (= 80 (:cursor (core/move g :down))))
      (is (= 79 (:cursor (core/move g :left))))
      (is (= 71 (:cursor (core/move g :up)))))))

(deftest neighbors-are-clamped-not-wrapped
  (let [g (core/new-game :beginner)]
    (is (= #{1 9 10} (set (core/neighbors g 0))) "a corner has three neighbors")
    (is (= #{30 31 32 39 41 48 49 50} (set (core/neighbors g 40))) "the middle has eight")
    (is (every? #(<= 0 % 80) (core/neighbors g 0)) "nothing wraps off the board")))
