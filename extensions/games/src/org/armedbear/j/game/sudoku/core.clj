;; Sudoku: the game itself, with no editor in sight.
;;
;; A board is an 81-element vector, index = row*9 + col, 0 for empty and
;; 1..9 otherwise. A game state is a plain map:
;;
;;   {:board     the player's board
;;    :solution  the full valid grid it was dug from
;;    :givens    #{idx} the clues, never editable
;;    :notes     idx -> #{digits} pencil marks on empty cells
;;    :cursor    the cell the caret is on
;;    :difficulty :easy :medium :hard :expert
;;    :history   [state] prior boards for undo
;;    :redo      [state] undone boards for redo
;;    :moves     count of committed moves}
;;
;; Generation fills a solved grid with a randomized backtracking pass, then
;; digs holes in random order, keeping a removal only when the puzzle still
;; has exactly one solution. The solution counter stops at two, so the
;; uniqueness test never explores the full space once a second solution is
;; found.
(ns org.armedbear.j.game.sudoku.core
  (:require [clojure.string :as str]))

(defn row-of [i] (quot i 9))
(defn col-of [i] (mod i 9))
(defn box-of [i] (+ (* 3 (quot (row-of i) 3)) (quot (col-of i) 3)))

(defn- peer?
  "Whether j shares a row, column or box with i, itself out."
  [i j]
  (and (not= i j)
       (or (= (row-of i) (row-of j))
           (= (col-of i) (col-of j))
           (= (box-of i) (box-of j)))))

(def peers
  "Every cell that shares a row, column or box with each cell, itself out."
  (mapv (fn [i] (into #{} (filter (partial peer? i)) (range 81)))
        (range 81)))

(defn units
  "The 27 rows, columns and boxes as index vectors."
  []
  (concat
   (for [r (range 9)] (mapv #(+ (* r 9) %) (range 9)))
   (for [c (range 9)] (mapv #(+ (* % 9) c) (range 9)))
   (for [b (range 9)]
     (mapv #(let [k %]
              (+ (* 27 (quot b 3)) (* 3 (mod b 3)) (* 9 (quot k 3)) (mod k 3)))
           (range 9)))))

(defn valid-full?
  "Whether board is complete and every unit holds 1..9 once."
  [board]
  (every? (fn [unit] (= #{1 2 3 4 5 6 7 8 9} (set (map board unit)))) (units)))

(defn conflicts
  "The indices whose committed digit repeats in its row, column or box."
  [board]
  (into #{}
        (filter (fn [i]
                  (let [v (board i)]
                    (and (pos? v) (some #(= v (board %)) (peers i))))))
        (range 81)))

(defn- candidates
  "The digits a cell could take given its peers' committed digits; nil for
  a filled cell."
  [board i]
  (when (zero? (board i))
    (let [used (into #{} (keep board) (peers i))]
      (remove used (range 1 10)))))

(defn count-solutions
  "How many completions board has, stopping at limit (default 2: enough to
  tell unique from ambiguous). MRV: branch on the emptiest cell first."
  ([board] (count-solutions board 2))
  ([board limit]
   (let [empties (filter #(zero? (board %)) (range 81))]
     (if (empty? empties)
       1
       (let [cell (apply min-key #(count (candidates board %)) empties)
             cands (seq (candidates board cell))]
         (if (nil? cands)
           0
           (loop [cs cands total 0]
             (if (or (nil? cs) (>= total limit))
               total
               (let [n (count-solutions (assoc board cell (first cs)) (- limit total))]
                 (recur (next cs) (+ total n)))))))))))

(defn- fill
  "Complete board's empties by backtracking with a randomized digit order,
  so boards vary; nil if the partial board cannot be completed."
  [board i]
  (cond
    (= i 81) board
    (pos? (board i)) (fill board (inc i))
    :else (some (fn [d] (fill (assoc board i d) (inc i)))
                (shuffle (candidates board i)))))

(defn- dig
  "Remove cells from a solved grid in random order, keeping a removal only
  while the puzzle still has exactly one solution, down to target clues."
  [solution target]
  (loop [board solution, remaining (shuffle (range 81)), clues 81]
    (if (or (empty? remaining) (<= clues target))
      board
      (let [i (first remaining)
            trial (assoc board i 0)]
        (if (= 1 (count-solutions trial))
          (recur trial (next remaining) (dec clues))
          (recur board (next remaining) clues))))))

(def difficulties
  "The target clue count per difficulty; digging stops there or when no
  further removal keeps the solution unique."
  {:easy 40 :medium 32 :hard 26 :expert 22})

(defn parse-difficulty
  "A difficulty keyword from a user string; nil for anything else."
  [s]
  (when-let [k (when (string? s)
                 (keyword (str/lower-case (str/trim s))))]
    (when (contains? difficulties k) k)))

(defn new-game
  "A fresh game at the given difficulty keyword. The cursor starts on the
  first blank cell, where the player is most likely to play first."
  [difficulty]
  (let [solution (fill (vec (repeat 81 0)) 0)
        board (dig solution (difficulty difficulties))
        givens (into #{} (filter #(pos? (board %))) (range 81))]
    {:board board
     :solution solution
     :givens givens
     :notes {}
     :cursor (first (remove givens (range 81)))
     :difficulty difficulty
     :history []
     :redo []
     :moves 0}))

(defn solved?
  "Whether every cell matches the solution."
  [{:keys [board solution]}]
  (= board solution))

(defn in-progress?
  "Whether the game is worth keeping across a restart: the player has
  committed at least one move and the board is not yet solved. A fresh
  board and a finished one are not in progress."
  [state]
  (and (pos? (:moves state)) (not (solved? state))))

(defn- snapshot [state]
  (select-keys state [:board :cursor :moves]))

(defn- clear-note
  "Drop digit d from cell j's pencil marks in a notes map, dropping the
  cell's entry when that was its last mark."
  [notes j d]
  (if-let [ns (notes j)]
    (let [ns' (disj ns d)]
      (if (empty? ns') (dissoc notes j) (assoc notes j ns')))
    notes))

(defn- prune-notes
  "Drop the marks a board invalidates: those on its filled cells, and each
  placed digit from its peers' marks. Undo and redo restore a board
  without re-running set-cell's clearing, so they prune instead; notes
  themselves never enter the history."
  [notes board]
  (reduce (fn [m i]
            (if (pos? (board i))
              (reduce (fn [mm j] (clear-note mm j (board i))) (dissoc m i) (peers i))
              m))
          notes (range 81)))

(defn set-cell
  "Enter digit d (1..9) at cell i. Givens and out-of-range digits leave the
  state untouched; a legal-looking but conflicting digit is allowed and
  flagged by the renderer, not blocked."
  [state i d]
  ;; Digits arrive as strings from the keymap.
  (let [d (if (string? d)
            (some-> (re-matches #"[1-9]" (str/trim d)) parse-long)
            d)]
    (if (or (not (<= 0 i 80))
            (not (some #(= d %) (range 1 10)))
            ((:givens state) i)
            (= d (get-in state [:board i])))
      state
      (-> state
          (update :history conj (snapshot state))
          (assoc :redo [] :moves (inc (:moves state)))
          (assoc-in [:board i] d)
          ;; A committed digit retires its own cell's notes, and the same
          ;; digit from every peer's notes: the marks were candidates, and
          ;; this placement invalidates them.
          (update :notes (fn [notes]
                           (reduce (fn [m j] (clear-note m j d))
                                   (dissoc notes i)
                                   (peers i))))))))

(defn erase
  "Clear cell i, unless it is a given."
  [state i]
  (if (or (not (<= 0 i 80))
          ((:givens state) i)
          (zero? (get-in state [:board i])))
    state
    (-> state
        (update :history conj (snapshot state))
        (assoc :redo [] :moves (inc (:moves state)))
        (assoc-in [:board i] 0))))

(defn toggle-note
  "Toggle pencil mark d (1..9) on empty cell i; givens and filled cells
  leave the state untouched. Notes are free-form: they never enter the
  move history, so `u` steps over them."
  [state i d]
  (let [d (if (string? d)
            (some-> (re-matches #"[1-9]" (str/trim d)) parse-long)
            d)]
    (if (or (not (<= 0 i 80))
            (not (some #(= d %) (range 1 10)))
            ((:givens state) i)
            (pos? (get-in state [:board i])))
      state
      (let [notes (:notes state)
            ns (notes i)
            notes' (if (contains? ns d)
                     (let [ns' (disj ns d)]
                       (if (empty? ns') (dissoc notes i) (assoc notes i ns')))
                     (assoc notes i (conj (or ns #{}) d)))]
        (assoc state :notes notes')))))

(defn set-cell-auto-clear
  "Like set-cell, but the committed digit also clears the same digit from
  peers that hold it: the new placement wins and the old one is erased.
  One move -- the snapshot set-cell pushed already covers both changes,
  so undo restores the pre-move board with the peer's digit back."
  [state i d]
  (let [s (set-cell state i d)]
    (if (= s state)
      state
      (let [d (if (string? d)
                (some-> (re-matches #"[1-9]" (str/trim d)) parse-long)
                d)]
        (reduce (fn [st j]
                  (if (and (= d (get-in st [:board j]))
                           (not ((:givens st) j)))
                    (assoc-in st [:board j] 0)
                    st))
                s (peers i))))))

(defn hint
  "Reveal the cursor cell: commit the solution's digit there, notes and
  all, as any move. Givens and cells already showing it are untouched."
  [state i]
  (if (or (not (<= 0 i 80))
          ((:givens state) i)
          (= (get-in state [:board i]) (get-in state [:solution i])))
    state
    (set-cell state i (get-in state [:solution i]))))

(defn move
  "Move the cursor one cell in direction kw (:left :right :up :down),
  wrapping within the grid."
  [state kw]
  (let [c (:cursor state)
        r (row-of c)
        col (col-of c)
        target (case kw
                 :left  (+ (* r 9) (mod (dec col) 9))
                 :right (+ (* r 9) (mod (inc col) 9))
                 :up    (+ (* (mod (dec r) 9) 9) col)
                 :down  (+ (* (mod (inc r) 9) 9) col))]
    (assoc state :cursor target)))

(defn undo
  "Restore the previous board and cursor, keeping the redo stack. The
  restored board prunes the notes it invalidates."
  [state]
  (if-let [prev (peek (:history state))]
    (-> state
        (assoc :board (:board prev) :cursor (:cursor prev) :moves (:moves prev))
        (update :notes prune-notes (:board prev))
        (update :history pop)
        (update :redo conj (snapshot state)))
    state))

(defn redo
  "Re-apply the last undone move, pruning the notes it invalidates."
  [state]
  (if-let [next (peek (:redo state))]
    (-> state
        (assoc :board (:board next) :cursor (:cursor next) :moves (:moves next))
        (update :notes prune-notes (:board next))
        (update :redo pop)
        (update :history conj (snapshot state)))
    state))
