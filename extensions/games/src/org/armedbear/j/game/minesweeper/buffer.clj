;; The Minesweeper buffer: a thin gen-class over the shared game glue.
;; The mechanics -- render, save, clock, caret, status, open/confirm,
;; help plumbing -- live in game.glue and run off the spec registered
;; here; what is left in this class is the command surface CommandTable
;; reflects. Minesweeper keeps no state beyond the glue's at all -- no
;; note mode, no options -- which is the point: the spec proves the glue
;; is game-agnostic.
;;
;; The buffer is read-only -- isReadOnly is overridden, not the protected
;; field, because Clojure's Reflector only reaches public members. That
;; is what makes stray keystrokes safe: an unmapped letter falls through
;; to the insert path, hits checkReadOnly, and is dropped.
;;
;; The commands are public statics on the gen-class so CommandTable can
;; reflect them with no instance; they find the buffer through the glue.
(ns org.armedbear.j.game.minesweeper.buffer
  (:gen-class
   :name org.armedbear.j.game.MinesweeperBuffer
   :extends org.armedbear.j.Buffer
   :init init
   :constructors {[] []}
   :state state
   :methods [^{:static true} [minesweeper [] void]
             ^{:static true} [minesweeper [String] void]
             ^{:static true} [minesweeperReveal [] void]
             ^{:static true} [minesweeperFlag [] void]
             ^{:static true} [minesweeperChord [] void]
             ^{:static true} [minesweeperNew [] void]
             ^{:static true} [minesweeperLeft [] void]
             ^{:static true} [minesweeperRight [] void]
             ^{:static true} [minesweeperUp [] void]
             ^{:static true} [minesweeperDown [] void]
             ^{:static true} [minesweeperHelp [] void]
             ^{:static true} [setConfirmProgress [java.util.function.BiPredicate] void]
             [game [] Object]
             [render [] Object]
             [newGame [Object] void]
             [restoreGame [Object] void]
             [reveal [] void]
             [flag [] void]
             [chord [] void]
             [move [Object] void]
             [tick [] void]
             [refresh [] void]
             [parkCaret [org.armedbear.j.Editor] void]
             [statusText [] String]])
  (:require [org.armedbear.j.game.glue :as glue]
            [org.armedbear.j.game.minesweeper.core :as core]
            [org.armedbear.j.game.minesweeper.formatter :as formatter]
            [org.armedbear.j.game.minesweeper.persist :as persist]
            [org.armedbear.j.game.minesweeper.render :as render]
            [org.armedbear.j.game.registry :as registry])
  (:import [org.armedbear.j Editor InputHandler$CaretShape]
           [org.armedbear.j.transients Transient Transient$Command Transient$Group]))

;; The spec: everything the glue needs to drive a minesweeper, and the
;; mode provider needs to build one. finished? and won? differ here --
;; a blown board ends the game but records no best time.
(registry/register!
 {:name "minesweeper"
  :title "Minesweeper"
  :mode-name "Minesweeper"
  :doc "games.html"
  :class org.armedbear.j.game.MinesweeperBuffer
  :default-arg :beginner
   ;; The game map's difficulty key, read when a finish is recorded; a
   ;; keyword is already a function, so the game's own key is the spec.
  :difficulty :difficulty
   ;; Command name = static method name on the buffer class; the
   ;; extension registers them all from here.
  :commands ["minesweeper" "minesweeperReveal" "minesweeperFlag" "minesweeperChord"
             "minesweeperNew" "minesweeperLeft" "minesweeperRight"
             "minesweeperUp" "minesweeperDown" "minesweeperHelp"]
  :formatter (fn [_this buffer] (formatter/make buffer))
  :keys (fn [km]
          (doseq [[c cmd] [[\h "minesweeperLeft"] [\l "minesweeperRight"]
                           [\k "minesweeperUp"] [\j "minesweeperDown"]
                           [\space "minesweeperReveal"] [\f "minesweeperFlag"]
                           [\c "minesweeperChord"] [\n "minesweeperNew"]
                           [\? "minesweeperHelp"]]]
            (.mapKey km c cmd))
          (doseq [[code cmd] [[java.awt.event.KeyEvent/VK_LEFT "minesweeperLeft"]
                              [java.awt.event.KeyEvent/VK_RIGHT "minesweeperRight"]
                              [java.awt.event.KeyEvent/VK_UP "minesweeperUp"]
                              [java.awt.event.KeyEvent/VK_DOWN "minesweeperDown"]
                              [java.awt.event.KeyEvent/VK_SPACE "minesweeperReveal"]
                              [java.awt.event.KeyEvent/VK_ENTER "minesweeperReveal"]]]
            (.mapKey km code 0 cmd)))
  :new-game core/new-game
  :parse-arg core/parse-difficulty
  :finished? core/finished?
   ;; The clock starts with the first reveal, not with the buffer: a
   ;; board nobody has opened yet shows 0:00. Flags alone are not a
   ;; move -- in-progress? already says no.
  :clock-starts? core/in-progress?
  :won? core/won?
  :in-progress? core/in-progress?
  :render render/render
  :save persist/save
  :load persist/load-game
  :record-best persist/record-best!})

(defn- spec []
  (registry/spec "minesweeper"))

(defn -init []
  [[] (atom {:spec (spec) :game nil :render nil :tick-start nil :timer nil :best-msg nil})])

(defn -isReadOnly [this]
  true)

;; The board drives its own cursor: the caret is the cell cursor, so it
;; covers the cell it sits on.
(defn -getCaretShape [this]
  InputHandler$CaretShape/BLOCK)

(defn -game [this]
  (:game @(.-state this)))

(defn -render [this]
  (:render @(.-state this)))

(defn -newGame [this difficulty]
  (glue/new-game! this difficulty))

(defn -restoreGame [this game]
  (glue/restore! this game))

(defn -reveal [this]
  (swap! (.-state this) update :game core/reveal (:cursor (:game @(.-state this)))))

(defn -flag [this]
  (swap! (.-state this) update :game core/toggle-flag (:cursor (:game @(.-state this)))))

(defn -chord [this]
  (swap! (.-state this) update :game core/chord (:cursor (:game @(.-state this)))))

(defn -move [this kw]
  (swap! (.-state this) update :game core/move kw))

(defn -refresh [this]
  (glue/refresh this))

(defn -tick [this]
  (glue/tick this))

(defn -parkCaret [this editor]
  (glue/park-caret this editor))

;; Minesweeper adds nothing to the status line: the render's status
;; already carries the size and the flags, and the glue appends the
;; clock and the best-time note.
(defn -statusText [this]
  (glue/status-line @(.-state this) ""))

;; ---- commands ----

(defn -minesweeper
  ([]
   (glue/open-game! (Editor/currentEditor) (spec) nil))
  ([^String arg]
   (glue/open-game! (Editor/currentEditor) (spec) arg)))

(defn -minesweeperReveal []
  (glue/on-game (spec) #(.reveal %)))

(defn -minesweeperFlag []
  (glue/on-game (spec) #(.flag %)))

(defn -minesweeperChord []
  (glue/on-game (spec) #(.chord %)))

(defn -minesweeperNew []
  (glue/on-game (spec)
                #(when (glue/confirm-new-game (spec) (.game %))
                   (.newGame % (:difficulty (.game %))))))

;; Tests stub the progress prompt the way StatusActions.confirm is
;; stubbed: a BiPredicate (editor, question) -> truthy; nil restores the
;; real dialog.
(defn -setConfirmProgress [^java.util.function.BiPredicate f]
  (glue/set-confirm-progress! f))

(defn -minesweeperLeft []
  (glue/on-game (spec) #(.move % :left)))

(defn -minesweeperRight []
  (glue/on-game (spec) #(.move % :right)))

(defn -minesweeperUp []
  (glue/on-game (spec) #(.move % :up)))

(defn -minesweeperDown []
  (glue/on-game (spec) #(.move % :down)))

(defn -minesweeperHelp []
  (glue/help-popup
   (Editor/currentEditor) (spec)
   [(Transient$Group.
     "Move"
     [(Transient$Command. "h" "minesweeperLeft" "left" true)
      (Transient$Command. "j" "minesweeperDown" "down" true)
      (Transient$Command. "k" "minesweeperUp" "up" true)
      (Transient$Command. "l" "minesweeperRight" "right" true)])
    (Transient$Group.
     "Play"
     [(Transient$Command/of "Space" "minesweeperReveal" "reveal the cell")
      (Transient$Command. "f" "minesweeperFlag" "toggle a flag" true)
      (Transient$Command. "c" "minesweeperChord" "chord the cell" true)
      (Transient$Command/of "n" "minesweeperNew" "new game")])]))
