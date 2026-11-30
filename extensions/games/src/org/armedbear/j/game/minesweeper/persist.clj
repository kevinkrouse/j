;; Saving and restoring the one game in progress.
;;
;; The state lives in one EDN file under j's state directory, rewritten
;; atomically after every move, so a restart resumes exactly where the
;; player left off. A file that does not parse, or parses to something
;; that is not a game, is treated as no game at all: the player gets a
;; fresh board, and the bad file is overwritten by the next save.
(ns org.armedbear.j.game.minesweeper.persist
  (:require [clojure.edn :as edn]
            [org.armedbear.j.game.minesweeper.core :as core])
  (:import [org.armedbear.j Directories File Log]
           [org.armedbear.j.util AtomicFiles]))

(def ^:private save-version 1)

(defn game-file
  "The one file holding the game in progress."
  []
  (File/getInstance
   (File/getInstance
    (File/getInstance (Directories/getStateDirectory) "games")
    "minesweeper")
   "game.edn"))

(defn- valid-cell?
  "One cell map, as core makes them."
  [{:keys [mine? adj revealed? flagged?]}]
  (and (boolean? mine?) (boolean? revealed?) (boolean? flagged?)
       (integer? adj) (<= 0 adj 8)))

(defn- valid?
  "Whether a read-back save is a game, not garbage. Shape is checked
  cell by cell, and once mines are placed their count must be the
  preset's: a save whose board lost a mine mid-game would be a game the
  player could never clear. A finished game -- blown or cleared -- is
  never legitimately on disk (save deletes it), and restoring one would
  show an ended board whose finish never fires, so it reads as no game."
  [{:keys [version game]}]
  (and (= version save-version)
       (map? game)
       (let [{:keys [rows cols mines board mines-placed? cursor difficulty
                     lost? boom elapsed]} game]
         (and (every? integer? [rows cols mines])
              (pos? rows) (pos? cols) (pos? mines)
              (= (select-keys game [:rows :cols :mines])
                 (select-keys (difficulty core/difficulties) [:rows :cols :mines]))
              (let [n (* rows cols)]
                (and (vector? board) (= n (count board))
                     (every? valid-cell? board)
                     (boolean? mines-placed?)
                     (not (and mines-placed? (not= mines (count (filter :mine? board)))))
                     (integer? cursor) (<= 0 cursor (dec n))
                     (boolean? lost?) (not lost?)
                     ;; at least one safe cell still closed: the game is live
                     (some #(not (or (:mine? %) (:revealed? %))) board)
                     (or (nil? boom)
                         (and (integer? boom) (<= 0 boom (dec n))))
                     ;; integer: a fractional bank would break the clock's
                     ;; mm:ss formatting
                     (integer? elapsed)))))))

(defn save
  "Keep the game in the save file while it is in progress, and remove the
  file when it is not: a fresh, cleared, or blown board is nothing to
  resume. Writes whole or not at all. Never throws: a disk that will not
  take the game must not interrupt play."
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
      (Log/warn (str "minesweeper: could not save the game: " e)))))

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
            (Log/warn "minesweeper: ignoring an unreadable saved game")))))
    (catch Exception e
      (Log/warn (str "minesweeper: could not read the saved game: " e)))))

(defn best-file
  "The one file holding the best time per difficulty."
  []
  (File/getInstance
   (File/getInstance
    (File/getInstance (Directories/getStateDirectory) "games")
    "minesweeper")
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
      (Log/warn (str "minesweeper: could not read the best times: " e)))))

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
              (Log/warn (str "minesweeper: could not save the best time: " e))))
          {:best secs :new? true}))))
