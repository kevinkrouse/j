;; The games extension: registers every game's commands and modes from
;; the registry, so adding a game means adding a spec -- this class only
;; loads the game namespaces so their specs register.
;;
;; gen-class, not deftype: its static initializer loads this namespace, so
;; the command's public static methods are bound before anything calls
;; them, and the command can name sibling defs without a separate require.
(ns org.armedbear.j.game.extension
  (:gen-class
   :name org.armedbear.j.game.GamesExtension
   :implements [org.armedbear.j.extension.Extension])
  (:require [org.armedbear.j.game.registry :as registry]
            [org.armedbear.j.game.minesweeper.buffer]
            [org.armedbear.j.game.sudoku.buffer]))

(defn -getName [_]
  "games")

(defn -getVersion [_]
  "0.1.0")

(defn -initialize [this context]
  (doseq [spec (registry/all)]
    ;; The owner class, not its name: core resolves command classes with
    ;; Class.forName on its own loader, which cannot see this one.
    (doseq [cmd (:commands spec)]
      (.registerCommand context cmd (:class spec) cmd))))
