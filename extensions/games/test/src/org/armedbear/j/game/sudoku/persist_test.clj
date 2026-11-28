;; Saving and loading the game in progress: a round trip, and the junk
;; that must read as "no game" rather than as a broken one.
(ns org.armedbear.j.game.sudoku.persist-test
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [org.armedbear.j.game.sudoku.core :as core]
            [org.armedbear.j.game.sudoku.persist :as persist])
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
  "A fresh easy game with a few committed moves, so the save holds more
  than a starting board: notes, history, redo, a moved cursor."
  []
  (let [g (core/new-game :easy)
        empties (remove (:givens g) (range 81))
        a (first empties)
        b (second empties)
        da (get-in g [:solution a])
        db (get-in g [:solution b])]
    (-> g
        (core/set-cell a da)
        (core/set-cell b db)
        (core/toggle-note a 3)
        core/undo
        core/redo)))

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
    (spit (.getAbsolutePath f) "not edn {[")
    (is (nil? (persist/load-game)))
    (spit (.getAbsolutePath f) "{:board [1 2 3]}")
    (is (nil? (persist/load-game)))))

(deftest a-wrong-version-is-no-game
  (let [g (played-game)
        f (persist/game-file)]
    (.mkdirs (.getParentFile f))
    (spit (.getAbsolutePath f) (pr-str {:version 99 :game g}))
    (is (nil? (persist/load-game)))))

(deftest a-board-contradicting-its-clues-is-no-game
  ;; Shape alone is not enough: a save whose givens no longer match the
  ;; solution is an unwinnable game, and must not resume.
  (let [g (played-game)
        gi (first (:givens g))
        d (get-in g [:board gi])
        wrong (assoc-in g [:board gi] (if (= d 9) 1 (inc d)))
        f (persist/game-file)]
    (.mkdirs (.getParentFile f))
    (spit (.getAbsolutePath f) (pr-str {:version 1 :game wrong}))
    (is (nil? (persist/load-game)))))

(deftest a-save-overwrites-the-previous-one
  (persist/save (played-game))
  (let [g (played-game)]
    (persist/save g)
    (is (= g (persist/load-game)))))

(deftest a-fresh-or-finished-game-leaves-no-save
  ;; The file tracks "in progress": a board nobody has played, or one
  ;; already solved, is nothing to resume, and saving it clears the file.
  (let [g (played-game)]
    (persist/save g)
    (is (.isFile (persist/game-file)))
    (persist/save (core/new-game :easy))
    (is (not (.isFile (persist/game-file))))
    (persist/save g)
    (persist/save (assoc g :board (:solution g)))
    (is (not (.isFile (persist/game-file))))))
