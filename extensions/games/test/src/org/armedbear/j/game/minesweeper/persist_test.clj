;; Saving and loading the game in progress: a round trip, and the junk
;; that must read as "no game" rather than as a broken one.
(ns org.armedbear.j.game.minesweeper.persist-test
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [org.armedbear.j.game.minesweeper.core :as core]
            [org.armedbear.j.game.minesweeper.persist :as persist])
  (:import [java.nio.file Files]
           [org.armedbear.j Directories File]))

;; Each test gets its own state directory: Directories is global static
;; state, and the save file lives inside it.
(use-fixtures :each
  (fn [f]
    (Directories/initialize
     (File/getInstance (str (Files/createTempDirectory "j-persist-test"
                                                       (into-array java.nio.file.attribute.FileAttribute [])))))
    (f)))

(defn- played-game
  "A beginner game with the first reveal done and a flag down, so the
  save holds a placed board, not an empty one."
  []
  (-> (core/new-game :beginner)
      (core/reveal 40)
      (core/toggle-flag 0)
      (core/move :down)
      (assoc :elapsed 12)))

(deftest a-saved-game-loads-back-unchanged
  (let [g (played-game)]
    (persist/save g)
    (is (= g (persist/load-game)))))

(deftest saving-creates-its-directories
  (persist/save (played-game))
  (is (.isFile (persist/game-file))))

(deftest no-file-is-no-game
  (is (nil? (persist/load-game))))

(deftest junk-is-no-game
  (let [f (persist/game-file)]
    (.mkdirs (.getParentFile f))
    (spit (.getAbsolutePath f) "this is not edn at all")
    (is (nil? (persist/load-game)))))

(deftest a-wrong-version-is-no-game
  (let [f (persist/game-file)]
    (.mkdirs (.getParentFile f))
    (spit (.getAbsolutePath f) (pr-str {:version 99 :game (played-game)}))
    (is (nil? (persist/load-game)))))

(deftest a-board-missing-its-mines-is-no-game
  ;; Mines placed but the count wrong: a game that could never be won.
  (let [g (played-game)
        f (persist/game-file)]
    (.mkdirs (.getParentFile f))
    (spit (.getAbsolutePath f) (pr-str {:version 1
                                        :game (assoc g :board (mapv #(assoc % :mine? false) (:board g)))}))
    (is (nil? (persist/load-game)))))

(deftest an-empty-or-bogus-game-map-is-no-game
  ;; valid? must reject these by predicate, not by an NPE escaping into
  ;; load-game's catch: a map missing the dimension keys used to throw
  ;; at (* rows cols).
  (let [f (persist/game-file)]
    (.mkdirs (.getParentFile f))
    (doseq [bad [{} {:difficulty :nope} {:rows 9 :cols 9}]]
      (spit (.getAbsolutePath f) (pr-str {:version 1 :game bad}))
      (is (nil? (persist/load-game)) (str "rejected: " (pr-str bad))))))

(deftest a-fractional-bank-is-no-game
  ;; A fractional :elapsed would break the clock's mm:ss formatting.
  (let [g (assoc (played-game) :elapsed 1.5)
        f (persist/game-file)]
    (.mkdirs (.getParentFile f))
    (spit (.getAbsolutePath f) (pr-str {:version 1 :game g}))
    (is (nil? (persist/load-game)))))

(deftest a-finished-save-is-no-game
  ;; A cleared or blown board is never legitimately on disk (save
  ;; deletes it); restoring one would show an ended board whose finish
  ;; never fires and whose best time is never recorded.
  (let [g (core/reveal (core/new-game :beginner) 40)
        cleared (reduce core/reveal g
                        (remove #(:mine? ((:board g) %)) (range 81)))
        blown (core/reveal g (first (keep-indexed #(when (:mine? %2) %1) (:board g))))
        f (persist/game-file)]
    (.mkdirs (.getParentFile f))
    (doseq [done [cleared blown]]
      (spit (.getAbsolutePath f) (pr-str {:version 1 :game done}))
      (is (nil? (persist/load-game)) "a finished game reads as none"))))

(deftest a-save-overwrites-the-previous-one
  (persist/save (played-game))
  (let [g (played-game)]
    (persist/save g)
    (is (= g (persist/load-game)))))

(deftest a-fresh-or-finished-game-leaves-no-save
  (persist/save (played-game))
  (persist/save (core/new-game :beginner))
  (is (not (.isFile (persist/game-file))) "a fresh board is nothing to resume")
  (persist/save (played-game))
  (let [g (played-game)
        ;; Cell 0 carries played-game's flag, and a flagged cell never
        ;; reveals -- step on an unflagged mine, or the game lives.
        mine (first (keep-indexed #(when (and (:mine? %2) (not (:flagged? %2))) %1)
                                  (:board g)))]
    (persist/save (core/reveal g mine))
    (is (not (.isFile (persist/game-file))) "a blown board is nothing to resume")))

(deftest best-times-record-only-the-fastest-per-difficulty
  (is (:new? (persist/record-best! :beginner 120)))
  (is (not (:new? (persist/record-best! :beginner 180))))
  (is (:new? (persist/record-best! :beginner 90)))
  (is (:new? (persist/record-best! :expert 600)))
  (is (= {:beginner 90 :expert 600} (persist/load-best))))

(deftest a-junk-best-file-reads-as-none
  (persist/record-best! :beginner 60)
  (spit (.getAbsolutePath (persist/best-file)) "not edn")
  (is (nil? (persist/load-best))))
