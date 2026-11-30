;; The mode provider: one GameMode per registered game, none selectable
;; for files -- a game mode is opened by the game's command, never by a
;; file name.
;;
;; The factory is a java.util.function.IntFunction; Clojure's IFn already
;; implements that interface, so a plain fn is enough. The id is assigned
;; by ModeList (0 here means "assign one").
(ns org.armedbear.j.game.modes
  (:gen-class
   :name org.armedbear.j.game.GamesModes
   :implements [org.armedbear.j.extension.ModeProvider])
  (:require [org.armedbear.j.game.registry :as registry]
            [org.armedbear.j.game.minesweeper.buffer]
            [org.armedbear.j.game.sudoku.buffer])
  (:import [java.util.function IntFunction]
           [org.armedbear.j.extension ModeDescriptor]
           [org.armedbear.j.game GameMode]))

(defn -modes [this]
  (for [spec (registry/all)]
    (ModeDescriptor. 0 ; id: assigned by ModeList
                     (:mode-name spec)
                     GameMode
                     (reify IntFunction
                       (apply [_ id] (GameMode. (int id) (:mode-name spec) spec)))
                     false ; not selectable: no file names it
                     nil   ; no file patterns
                     []    ; no aliases
                     []))) ; no Markdown fence names
