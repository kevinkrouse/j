;; Saving and restoring the one game in progress.
;;
;; The state lives in one EDN file under j's state directory, rewritten
;; atomically after every move, so a restart resumes exactly where the
;; player left off. A file that does not parse, or parses to something
;; that is not a game, is treated as no game at all: the player gets a
;; fresh board, and the bad file is overwritten by the next save.
(ns org.armedbear.j.game.sudoku.persist
  (:require [clojure.edn :as edn]
            [org.armedbear.j.game.sudoku.core :as core])
  (:import [org.armedbear.j Directories File Log]
           [org.armedbear.j.util AtomicFiles]))

(def ^:private save-version 1)

(defn game-file
  "The one file holding the game in progress."
  []
  (File/getInstance
   (File/getInstance
    (File/getInstance (Directories/getStateDirectory) "games")
    "sudoku")
   "game.edn"))

(defn- valid?
  "Whether a read-back save is a game, not garbage. Shape is checked
  cell by cell, and every given must still hold its solution digit: a
  save whose clues contradict the solution would be an unwinnable game."
  [{:keys [version game]}]
  (and (= version save-version)
       (map? game)
       (let [{:keys [board solution givens cursor difficulty moves notes]} game]
         (and (vector? board) (= 81 (count board))
              (every? #(and (integer? %) (<= 0 % 9)) board)
              (vector? solution) (= 81 (count solution))
              (every? #(and (integer? %) (<= 1 % 9)) solution)
              (set? givens) (every? #(and (integer? %) (<= 0 % 80)) givens)
              (every? #(= (board %) (solution %)) givens)
              (integer? cursor) (<= 0 cursor 80)
              (contains? core/difficulties difficulty)
              (integer? moves) (<= 0 moves)
              (map? notes)
              (every? (fn [[k v]]
                        (and (integer? k) (<= 0 k 80) (set? v)))
                      notes)))))

(defn save
  "Keep the game in the save file while it is in progress, and remove the
  file when it is not: a fresh or finished board is nothing to resume.
  Writes whole or not at all. Never throws: a disk that will not take the
  game must not interrupt play."
  [game]
  (try
    (let [f (game-file)]
      (if (core/in-progress? game)
        (do (.mkdirs (.getParentFile f))
            (AtomicFiles/write (.toPath f)
                               (.getBytes (pr-str {:version save-version :game game}) "UTF-8")
                               true))
        (.delete f)))
    (catch Exception e
      (Log/warn (str "sudoku: could not save the game: " e)))))

(defn load-game
  "The saved game, or nil if there is none worth resuming: no file, an
  unreadable file, or a file that is not a game."
  []
  (try
    (let [f (game-file)]
      (when (.isFile f)
        (let [state (edn/read-string
                     (String. (java.nio.file.Files/readAllBytes (.toPath f)) "UTF-8"))]
          (if (valid? state)
            (:game state)
            (Log/warn "sudoku: ignoring an unreadable saved game")))))
    (catch Exception e
      (Log/warn (str "sudoku: could not read the saved game: " e)))))

(defn best-file
  "The one file holding the best time per difficulty."
  []
  (File/getInstance
   (File/getInstance
    (File/getInstance (Directories/getStateDirectory) "games")
    "sudoku")
   "best.edn"))

(defn load-best
  "The saved best times {difficulty seconds}, or nil if there are none."
  []
  (try
    (let [f (best-file)]
      (when (.isFile f)
        (let [m (edn/read-string
                 (String. (java.nio.file.Files/readAllBytes (.toPath f)) "UTF-8"))]
          (when (map? m) m))))
    (catch Exception e
      (Log/warn (str "sudoku: could not read the best times: " e)))))

(defn record-best!
  "Offer a finished time for the difficulty: it stands if it beats the
  stored one. Returns {:best the time now on file :new? whether this one
  won}."
  [difficulty secs]
  (let [best (load-best)
        prev (get best difficulty)]
    (if (and (number? prev) (<= prev secs))
      {:best prev :new? false}
      (do (try
            (let [f (best-file)]
              (.mkdirs (.getParentFile f))
              (AtomicFiles/write (.toPath f)
                                 (.getBytes (pr-str (assoc best difficulty secs)) "UTF-8")
                                 true))
            (catch Exception e
              (Log/warn (str "sudoku: could not save the best time: " e))))
          {:best secs :new? true}))))
