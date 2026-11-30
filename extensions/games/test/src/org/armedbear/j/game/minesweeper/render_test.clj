;; Pure render geometry: line counts, the frame, cell positions, the
;; style map, the status strings. No editor.
(ns org.armedbear.j.game.minesweeper.render-test
  (:require [clojure.test :refer [deftest is testing]]
            [org.armedbear.j.game.minesweeper.core :as core]
            [org.armedbear.j.game.minesweeper.render :as render]))

(deftest lines-are-the-frame-plus-one-per-row
  (doseq [[d rows cols] [[:beginner 9 9] [:intermediate 16 16] [:expert 16 30]]]
    (let [r (render/render (core/new-game d))
          width (+ 3 (* 2 cols))]
      (is (= (+ rows 2) (count (:lines r))) (str d " line count"))
      (is (every? #(= width (count %)) (:lines r)) (str d " every line is the frame width"))
      (is (.startsWith (first (:lines r)) "╭"))
      (is (.endsWith (first (:lines r)) "╮"))
      (is (.startsWith (last (:lines r)) "╰"))
      (is (.endsWith (last (:lines r)) "╯"))
      (doseq [line (drop 1 (butlast (:lines r)))]
        (is (.startsWith line "│ "))
        (is (.endsWith line " │"))))))

(deftest every-cell-has-a-position-on-its-row-and-column
  (doseq [[d rows cols] [[:beginner 9 9] [:expert 16 30]]]
    (let [g (core/new-game d)
          {:keys [cell-pos]} (render/render g)]
      (is (= (* rows cols) (count cell-pos)))
      (doseq [i (range (* rows cols))]
        (let [[l c] (cell-pos i)]
          (is (= l (inc (quot i cols))) (str "line of " i))
          (is (= c (+ 2 (* 2 (mod i cols)))) (str "column of " i))
          ;; The position really holds the cell character.
          (is (= "■" (subs (nth (:lines (render/render g)) l) c (inc c)))))))))

(defn- opened-game
  "A beginner game with the first reveal done and still in progress. On
  a rare board the centre opening cascades over everything, and flag
  and reveal are no-ops on a finished game -- retry until the opening
  leaves the game live."
  []
  (let [g (core/reveal (core/new-game :beginner) 40)]
    (if (core/finished? g) (recur) g)))

(deftest styles-name-every-cell-state
  (let [g (opened-game)
        styles (:cell-style (render/render g))]
    (is (= 81 (count styles)))
    (is (or (= :zero (styles 40)) (number? (styles 40)))
        "the revealed opening is a zero or a number")
    (let [hidden (first (keep #(when (= :hidden (val %)) (key %)) styles))
          _ (assert hidden "a beginner opening leaves hidden cells")
          flagged (core/toggle-flag g hidden)
          styles (:cell-style (render/render flagged))]
      (is (= :flag (styles hidden)))
      (is (= :hidden (styles (first (keep #(when (= :hidden (val %)) (key %)) styles))))))
    (let [mine (first (keep-indexed #(when (:mine? %2) %1) (:board g)))
          lost (core/reveal g mine)
          styles (:cell-style (render/render lost))]
      (is (= :boom (styles mine)))
      (is (= :mine (styles (first (remove #{mine} (keep-indexed #(when (:mine? %2) %1) (:board lost)))))))
      (is (or (= :zero (styles 40)) (number? (styles 40)))
          "a revealed cell keeps its face after a loss"))))

(deftest status-strings-per-state
  (let [g (core/new-game :beginner)]
    (is (= "Minesweeper beginner - 10 flags" (:status (render/render g))))
    (is (= "Minesweeper beginner - 9 flags"
           (:status (render/render (core/toggle-flag g 0)))))
    (let [opened (opened-game)
          mine (first (keep-indexed #(when (:mine? %2) %1) (:board opened)))
          lost (core/reveal opened mine)]
      (is (.endsWith (:status (render/render lost)) " - boom!")))
    (let [g2 (core/reveal (core/new-game :beginner) 40)
          cleared (reduce core/reveal g2
                          (remove #(:mine? ((:board g2) %)) (range 81)))]
      (is (.endsWith (:status (render/render cleared)) " - cleared!")))))
