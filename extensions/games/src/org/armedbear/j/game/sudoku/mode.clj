;; SudokuMode: the mode j names. Its formatter lives in formatter.clj;
;; the keymap here is the game's whole input story -- there is no
;; InputHandler for extensions (Editor.getInputHandler is hardcoded to
;; editMode == "vim"), so every key the game wants is bound here. Digits
;; use the keymap's argument form, sudokuSetCell("5"), so one command
;; covers nine bindings.
(ns org.armedbear.j.game.sudoku.mode
  (:gen-class
   :name org.armedbear.j.game.SudokuMode
   :extends org.armedbear.j.AbstractMode
   :init init-mode
   :constructors {[long String] [int String]})
  (:require [org.armedbear.j.game.sudoku.formatter :as formatter])
  (:import [java.awt.event KeyEvent]))

(defn -init-mode [id name]
  [[(int id) name]])

(defn -getFormatter [this buffer]
  (formatter/make buffer))

(defn -setKeyMapDefaults [this km]
  (doseq [[c cmd] [[\h "sudokuLeft"] [\l "sudokuRight"]
                   [\k "sudokuUp"] [\j "sudokuDown"]
                   [\n "sudokuNew"] [\u "sudokuUndo"]
                   [\r "sudokuRedo"] [\? "sudokuHelp"]
                   [\N "sudokuToggleNote"] [\H "sudokuHint"]
                   [\0 "sudokuErase"]]]
    (.mapKey km c cmd))
  (doseq [d (range 1 10)]
    (.mapKey km (char (+ 48 d)) (format "sudokuSetCell(\"%d\")" d)))
  (doseq [[code cmd] [[KeyEvent/VK_LEFT "sudokuLeft"]
                      [KeyEvent/VK_RIGHT "sudokuRight"]
                      [KeyEvent/VK_UP "sudokuUp"]
                      [KeyEvent/VK_DOWN "sudokuDown"]
                      [KeyEvent/VK_SPACE "sudokuErase"]
                      [KeyEvent/VK_BACK_SPACE "sudokuErase"]
                      [KeyEvent/VK_DELETE "sudokuErase"]]]
    (.mapKey km code 0 cmd)))
