;; The generic game mode: one class for every game. The mode's whole
;; input story -- its keymap -- and its formatter come from the game's
;; spec, so registering a game registers its mode with no new class.
;; The display name is the spec's :mode-name; the format table keeps
;; the game's own name (the sudoku formatter builds "SudokuMode") so
;; theme faces are unaffected.
(ns org.armedbear.j.game.mode
  (:gen-class
   :name org.armedbear.j.game.GameMode
   :extends org.armedbear.j.AbstractMode
   :init init-mode
   :constructors {[long String Object] [int String]}
   :state state))

(defn -init-mode [id name spec]
  [[(int id) name] (atom {:spec spec})])

(defn -getFormatter [this buffer]
  ((:formatter (:spec @(.-state this))) this buffer))

(defn -setKeyMapDefaults [this km]
  ((:keys (:spec @(.-state this))) km))
