;; The games extension: registers the sudoku command and the mode provider.
;;
;; gen-class, not deftype: its static initializer loads this namespace, so
;; the command's public static methods are bound before anything calls
;; them, and the command can name sibling defs without a separate require.
(ns org.armedbear.j.game.extension
  (:gen-class
   :name org.armedbear.j.game.GamesExtension
   :implements [org.armedbear.j.extension.Extension])
  (:require [org.armedbear.j.game.sudoku.buffer])
  (:import [org.armedbear.j.game SudokuBuffer]))

(defn -getName [_]
  "games")

(defn -getVersion [_]
  "0.1.0")

(defn -initialize [this context]
  ;; The owner class, not its name: core resolves command classes with
  ;; Class.forName on its own loader, which cannot see this one.
  (.registerCommand context "sudoku" SudokuBuffer "sudoku")
  (.registerCommand context "sudokuSetCell" SudokuBuffer "sudokuSetCell")
  (.registerCommand context "sudokuErase" SudokuBuffer "sudokuErase")
  (.registerCommand context "sudokuNew" SudokuBuffer "sudokuNew")
  (.registerCommand context "sudokuUndo" SudokuBuffer "sudokuUndo")
  (.registerCommand context "sudokuRedo" SudokuBuffer "sudokuRedo")
  (.registerCommand context "sudokuToggleNote" SudokuBuffer "sudokuToggleNote")
  (.registerCommand context "sudokuHint" SudokuBuffer "sudokuHint")
  (.registerCommand context "sudokuLeft" SudokuBuffer "sudokuLeft")
  (.registerCommand context "sudokuRight" SudokuBuffer "sudokuRight")
  (.registerCommand context "sudokuUp" SudokuBuffer "sudokuUp")
  (.registerCommand context "sudokuDown" SudokuBuffer "sudokuDown")
  (.registerCommand context "sudokuHelp" SudokuBuffer "sudokuHelp"))
