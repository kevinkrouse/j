;; The mode provider: one mode, "Sudoku", not selectable for files -- it
;; is opened by the :sudoku command, never by a file name.
;;
;; The factory is a java.util.function.IntFunction; Clojure's IFn already
;; implements that interface, so a plain fn is enough. The id is assigned
;; by ModeList (0 here means "assign one").
(ns org.armedbear.j.game.modes
  (:gen-class
   :name org.armedbear.j.game.GamesModes
   :implements [org.armedbear.j.extension.ModeProvider])
  (:require [org.armedbear.j.game.sudoku.mode]
            [org.armedbear.j.game.sudoku.buffer])
  (:import [java.util.function IntFunction]
           [org.armedbear.j.extension ModeDescriptor]
           [org.armedbear.j.game SudokuMode]))

(defn -modes [this]
  (list (ModeDescriptor. 0 ; id: assigned by ModeList
                         "Sudoku"
                         SudokuMode
                         (reify IntFunction
                           (apply [_ id] (SudokuMode. (int id) "Sudoku")))
                         false ; not selectable: no file names it
                         nil   ; no file patterns
                         []    ; no aliases
                         []))) ; no Markdown fence names
