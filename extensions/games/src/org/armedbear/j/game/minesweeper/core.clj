;; Minesweeper: the game itself, with no editor in sight.
;;
;; A game is a plain map:
;;
;;   {:rows :cols :mines   the preset's dimensions and mine count
;;    :board     a flat vector of rows*cols cell maps, index = row*cols +
;;               col, each {:mine? :adj :revealed? :flagged?}; :adj is the
;;               count of mining neighbors, computed once at placement
;;    :mines-placed?  false until the first reveal (see place-mines)
;;    :cursor    the cell the caret is on
;;    :difficulty :beginner :intermediate :expert
;;    :lost?     a mine has been revealed
;;    :boom      the index of the mine that ended the game, or nil
;;    :elapsed   banked clock time, as in every game}
;;
;; Mines are placed on the first reveal, never on the clicked cell or its
;; eight neighbors -- the standard safe opening, so the first click never
;; loses and usually opens a region, and no rejection loop is needed.
;;
;; The game ends two ways: cleared (every non-mine cell revealed) or
;; blown (a mine revealed, which reveals every mine). Both are finished;
;; only clearing is winning -- the glue records a best time for that one.
(ns org.armedbear.j.game.minesweeper.core
  (:require [clojure.string :as str]))

(def difficulties
  "The presets: rows x cols and the mine count."
  {:beginner {:rows 9 :cols 9 :mines 10}
   :intermediate {:rows 16 :cols 16 :mines 40}
   :expert {:rows 16 :cols 30 :mines 99}})

(defn parse-difficulty
  "A difficulty keyword from a user string; nil for anything else."
  [s]
  (when-let [k (when (string? s)
                 (keyword (str/lower-case (str/trim s))))]
    (when (contains? difficulties k) k)))

(defn neighbors
  "The indices of the cells around i, clamped to the board -- no wrap:
  the board is rectangular and wrapping would leak diagonals."
  [{:keys [rows cols]} i]
  (let [r (quot i cols) c (mod i cols)]
    (for [dr [-1 0 1] dc [-1 0 1]
          :when (not (and (zero? dr) (zero? dc)))
          :let [r' (+ r dr) c' (+ c dc)]
          :when (and (<= 0 r' (dec rows)) (<= 0 c' (dec cols)))]
      (+ (* r' cols) c'))))

(defn new-game
  "A fresh game at the given difficulty keyword: an empty board with no
  mines yet -- the first reveal places them around the clicked cell. The
  cursor starts at the middle, the classic opening spot."
  [difficulty]
  (let [{:keys [rows cols mines]} (difficulty difficulties)]
    {:rows rows
     :cols cols
     :mines mines
     :board (vec (repeat (* rows cols)
                         {:mine? false :adj 0 :revealed? false :flagged? false}))
     :mines-placed? false
     :cursor (quot (* rows cols) 2)
     :difficulty difficulty
     :lost? false
     :boom nil
     :elapsed 0}))

(defn- place-mines
  "Scatter the mines among all cells except the safe one and its
  neighbors, then count every cell's mining neighbors. Takes the game
  before any cell is revealed; flags the player already placed survive."
  [game safe]
  (let [safe (into #{safe} (neighbors game safe))
        mines (set (take (:mines game)
                         (remove safe (shuffle (range (* (:rows game) (:cols game)))))))]
    (-> game
        (assoc :mines-placed? true)
        (assoc :board
               (mapv (fn [i]
                       {:mine? (contains? mines i)
                        :adj (count (filter mines (neighbors game i)))
                        :revealed? false
                        :flagged? (:flagged? ((:board game) i))})
                     (range (* (:rows game) (:cols game))))))))

(defn- cascade
  "Reveal i and, if it is a zero, everything connected to it through
  zeros -- an explicit stack, not recursion, so a full-open expert board
  cannot blow it. Flags stop the flood: a flagged cell is the player's
  claim, not a hole in the region."
  [game i]
  (loop [stack [i] board (:board game)]
    (if-let [j (first stack)]
      (let [cell (board j)]
        (if (or (:revealed? cell) (:flagged? cell))
          (recur (next stack) board)
          (recur (cond-> (next stack)
                   (zero? (:adj cell)) (into (neighbors game j)))
                 (assoc board j (assoc cell :revealed? true)))))
      board)))

(defn finished?
  "The game is over: blown, or every non-mine cell revealed. Before the
  first reveal nothing is placed, so nothing is won."
  [{:keys [lost? mines-placed? board]}]
  (or lost?
      (and mines-placed? (every? #(or (:mine? %) (:revealed? %)) board))))

(defn won?
  "The game ended by clearing the board, not by stepping on a mine."
  [game]
  (and (finished? game) (not (:lost? game))))

(defn in-progress?
  "Whether there is progress to lose: at least one reveal has happened
  and the game is not finished. Flags alone are not progress -- clearing
  a flag-laden fresh board should not ask."
  [game]
  (and (:mines-placed? game) (not (finished? game))))

(defn flags-left
  "The mine count minus the flags placed; what the status line shows."
  [{:keys [mines board]}]
  (- mines (count (filter :flagged? board))))

(defn reveal
  "Reveal the cell at index i, cascading out through the zeros. The
  first reveal places the mines around i, so it never loses. A flagged
  cell does nothing -- flags are the player's claim, not a hint.
  Stepping on a mine ends the game and reveals every mine."
  [game i]
  (if (or (finished? game) (:flagged? ((:board game) i)))
    game
    (let [game (if (:mines-placed? game) game (place-mines game i))
          cell ((:board game) i)]
      (cond
        (:mine? cell)
        (-> game
            (assoc :lost? true :boom i)
            (update :board #(mapv (fn [c] (assoc c :revealed? (or (:revealed? c) (:mine? c)))) %)))
        :else (assoc game :board (cascade game i))))))

(defn toggle-flag
  "Flip the flag on an unrevealed cell; nothing else takes a flag."
  [game i]
  (if (or (finished? game) (:revealed? ((:board game) i)))
    game
    (update-in game [:board i :flagged?] not)))

(defn chord
  "The classic both-click: on a revealed number whose flagged neighbors
  match its count, reveal every unrevealed unflagged neighbor -- that
  is where a wrong flag can still lose the game."
  [game i]
  (let [cell ((:board game) i)]
    (if (or (finished? game)
            (not (:revealed? cell))
            (not= (:adj cell)
                  (count (filter #(:flagged? ((:board game) %)) (neighbors game i)))))
      game
      (reduce reveal game
              (remove #(:flagged? ((:board game) %)) (neighbors game i))))))

(defn move
  "Move the cursor one cell in direction kw (:left :right :up :down),
  clamping at the edges -- no wrap: the board is rectangular and
  wrapping hides the frame."
  [game kw]
  (let [{:keys [rows cols cursor]} game
        r (quot cursor cols)
        c (mod cursor cols)
        r' (case kw
             :up (max 0 (dec r))
             :down (min (dec rows) (inc r))
             r)
        c' (case kw
             :left (max 0 (dec c))
             :right (min (dec cols) (inc c))
             c)]
    (assoc game :cursor (+ (* r' cols) c'))))
