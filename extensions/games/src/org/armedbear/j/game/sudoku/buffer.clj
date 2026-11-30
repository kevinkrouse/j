;; The Sudoku buffer: a thin gen-class over the shared game glue. The
;; mechanics -- render, save, clock, caret, status, open/confirm, help
;; plumbing -- live in game.glue and run off the spec registered here;
;; what is left in this class is the sudoku-specific state (note mode,
;; auto-clear) and the command surface CommandTable reflects.
;;
;; The buffer is read-only -- isReadOnly is overridden, not the protected
;; field, because Clojure's Reflector only reaches public members. That is
;; what makes stray keystrokes safe: an unmapped letter falls through to
;; the insert path, hits checkReadOnly, and is dropped. setText has no
;; such guard, so the game still re-renders freely.
;;
;; The commands are public statics on the gen-class so CommandTable can
;; reflect them with no instance; they find the buffer through the glue.
(ns org.armedbear.j.game.sudoku.buffer
  (:gen-class
   :name org.armedbear.j.game.SudokuBuffer
   :extends org.armedbear.j.Buffer
   :init init
   :constructors {[] []}
   :state state
   :methods [^{:static true} [sudoku [] void]
             ^{:static true} [sudoku [String] void]
             ^{:static true} [sudokuSetCell [String] void]
             ^{:static true} [sudokuErase [] void]
             ^{:static true} [sudokuNew [] void]
             ^{:static true} [sudokuUndo [] void]
             ^{:static true} [sudokuRedo [] void]
             ^{:static true} [sudokuToggleNote [] void]
             ^{:static true} [sudokuHint [] void]
             ^{:static true} [sudokuLeft [] void]
             ^{:static true} [sudokuRight [] void]
             ^{:static true} [sudokuUp [] void]
             ^{:static true} [sudokuDown [] void]
             ^{:static true} [sudokuHelp [] void]
             ^{:static true} [setConfirmProgress [java.util.function.BiPredicate] void]
             [game [] Object]
             [render [] Object]
             [newGame [Object] void]
             [restoreGame [Object] void]
             [setCell [String] void]
             [erase [] void]
             [toggleNote [] void]
             [hint [] void]
             [getAutoClear [] java.lang.Boolean]
             [setAutoClear [java.lang.Boolean] void]
             [move [Object] void]
             [undoMove [] void]
             [redoMove [] void]
             [tick [] void]
             [refresh [] void]
             [parkCaret [org.armedbear.j.Editor] void]
             [statusText [] String]])
  (:require [clojure.string :as str]
            [org.armedbear.j.game.glue :as glue]
            [org.armedbear.j.game.registry :as registry]
            [org.armedbear.j.game.sudoku.core :as core]
            [org.armedbear.j.game.sudoku.formatter :as formatter]
            [org.armedbear.j.game.sudoku.persist :as persist]
            [org.armedbear.j.game.sudoku.render :as render])
  (:import [org.armedbear.j Editor InputHandler$CaretShape]
           [org.armedbear.j.transients Transient$Binding
            Transient$Command Transient$Group Transient$Switch]))

;; The spec: everything the glue needs to drive a sudoku, and the mode
;; provider needs to build one. The buffer class is named here so the
;; glue can find and instantiate it without knowing sudoku at all.
(registry/register!
 {:name "sudoku"
  :title "Sudoku"
  :mode-name "Sudoku"
  :doc "games.html"
  :class org.armedbear.j.game.SudokuBuffer
  :default-arg :easy
   ;; The game map's difficulty key, read when a finish is recorded; a
   ;; keyword is already a function, so the game's own key is the spec.
  :difficulty :difficulty
   ;; Command name = static method name on the buffer class; the
   ;; extension registers them all from here.
  :commands ["sudoku" "sudokuSetCell" "sudokuErase" "sudokuNew"
             "sudokuUndo" "sudokuRedo" "sudokuToggleNote" "sudokuHint"
             "sudokuLeft" "sudokuRight" "sudokuUp" "sudokuDown"
             "sudokuHelp"]
  :formatter (fn [_this buffer] (formatter/make buffer))
  :keys (fn [km]
          (doseq [[c cmd] [[\h "sudokuLeft"] [\l "sudokuRight"]
                           [\k "sudokuUp"] [\j "sudokuDown"]
                           [\n "sudokuNew"] [\u "sudokuUndo"]
                           [\r "sudokuRedo"] [\? "sudokuHelp"]
                           [\N "sudokuToggleNote"] [\H "sudokuHint"]
                           [\0 "sudokuErase"]]]
            (.mapKey km c cmd))
          (doseq [d (range 1 10)]
            (.mapKey km (char (+ 48 d)) (format "sudokuSetCell(\"%d\")" d)))
          (doseq [[code cmd] [[java.awt.event.KeyEvent/VK_LEFT "sudokuLeft"]
                              [java.awt.event.KeyEvent/VK_RIGHT "sudokuRight"]
                              [java.awt.event.KeyEvent/VK_UP "sudokuUp"]
                              [java.awt.event.KeyEvent/VK_DOWN "sudokuDown"]
                              [java.awt.event.KeyEvent/VK_SPACE "sudokuErase"]
                              [java.awt.event.KeyEvent/VK_BACK_SPACE "sudokuErase"]
                              [java.awt.event.KeyEvent/VK_DELETE "sudokuErase"]]]
            (.mapKey km code 0 cmd)))
  :new-game core/new-game
  :parse-arg core/parse-difficulty
  :finished? core/solved?
  :clock-starts? (constantly true)
  :won? core/solved?
  :in-progress? core/in-progress?
  :render render/render
  :save persist/save
  :load persist/load-game
  :record-best persist/record-best!})

(defn- spec []
  (registry/spec "sudoku"))

(defn -init []
  [[] (atom {:spec (spec) :game nil :render nil :notes? false
             :auto-clear? false :tick-start nil :timer nil :best-msg nil})])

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

;; The glue deals the game and starts the clock; note mode is sudoku's
;; own state, so it resets here.
(defn -newGame [this difficulty]
  (glue/new-game! this difficulty)
  (swap! (.-state this) assoc :notes? false))

(defn -restoreGame [this game]
  (glue/restore! this game)
  (swap! (.-state this) assoc :notes? false))

(defn -toggleNote [this]
  (swap! (.-state this) update :notes? not))

(defn -hint [this]
  (swap! (.-state this)
         (fn [s]
           (update s :game core/hint (get-in s [:game :cursor])))))

;; The transient popup's Switch reads and writes these through a Binding;
;; Boolean (not boolean) so the gen-class method matches Binding<Boolean>.
(defn -getAutoClear [this]
  (boolean (:auto-clear? @(.-state this))))

;; No refresh: the switch changes no rendered state, and setText empties
;; the buffer, which nulls the caret of every editor showing it -- the
;; block caret would vanish until the next game key re-parked it.
(defn -setAutoClear [this v]
  (swap! (.-state this) assoc :auto-clear? (boolean v)))

(defn -setCell [this d]
  (swap! (.-state this)
         (fn [s]
           ;; In note mode a digit toggles a pencil mark instead of
           ;; committing; the status line says which mode is active. With
           ;; auto-clear on, a committed digit also erases the same digit
           ;; from peers, so a placement never conflicts with the
           ;; player's own earlier digits (clues stay).
           (update s :game
                   (cond
                     (:notes? s) core/toggle-note
                     (:auto-clear? s) core/set-cell-auto-clear
                     :else core/set-cell)
                   (get-in s [:game :cursor]) d))))

(defn -erase [this]
  (swap! (.-state this)
         (fn [s]
           (let [i (get-in s [:game :cursor])]
             ;; In note mode -- or on a cell that holds no digit anyway --
             ;; erase clears the cell's pencil marks; otherwise the digit.
             (if (or (:notes? s) (zero? (get-in s [:game :board i])))
               (update-in s [:game :notes] dissoc i)
               (update s :game core/erase i))))))

(defn -move [this kw]
  (swap! (.-state this) update :game core/move kw))

(defn -undoMove [this]
  (swap! (.-state this) update :game core/undo))

(defn -redoMove [this]
  (swap! (.-state this) update :game core/redo))

(defn -refresh [this]
  (glue/refresh this))

(defn -tick [this]
  (glue/tick this))

(defn -parkCaret [this editor]
  (glue/park-caret this editor))

;; The sudoku tail of the status line: note mode, and the cursor cell's
;; full mark set -- a one-character cell shows a lone mark or ?, so the
;; set reads out here. The glue adds the clock and the best-time note.
(defn -statusText [this]
  (let [s @(.-state this)
        marks (get-in s [:game :notes (get-in s [:game :cursor])])]
    (glue/status-line
     s
     (str (when (:notes? s) " - notes")
          (when (seq marks) (str " [" (str/join " " (sort marks)) "]"))))))

;; ---- commands ----

(defn -sudoku
  ([] (-sudoku nil))
  ([^String arg]
   (glue/open-game! (Editor/currentEditor) (spec) arg)))

(defn -sudokuSetCell [^String arg]
  (glue/on-game (spec) #(.setCell % arg)))

(defn -sudokuErase []
  (glue/on-game (spec) #(.erase %)))

(defn -sudokuNew []
  (glue/on-game (spec)
                #(when (glue/confirm-new-game (spec) (.game %))
                   (.newGame % (:difficulty (.game %))))))

;; Tests stub the progress prompt the way StatusActions.confirm is
;; stubbed: a BiPredicate (editor, question) -> truthy; nil restores the
;; real dialog.
(defn -setConfirmProgress [^java.util.function.BiPredicate f]
  (glue/set-confirm-progress! f))

(defn -sudokuUndo []
  (glue/on-game (spec) #(.undoMove %)))

(defn -sudokuRedo []
  (glue/on-game (spec) #(.redoMove %)))

(defn -sudokuToggleNote []
  (glue/on-game (spec) #(.toggleNote %)))

(defn -sudokuHint []
  (glue/on-game (spec) #(.hint %)))

(defn -sudokuLeft []
  (glue/on-game (spec) #(.move % :left)))

(defn -sudokuRight []
  (glue/on-game (spec) #(.move % :right)))

(defn -sudokuUp []
  (glue/on-game (spec) #(.move % :up)))

(defn -sudokuDown []
  (glue/on-game (spec) #(.move % :down)))

(defn -sudokuHelp []
  (glue/help-popup
   (Editor/currentEditor) (spec)
   [(Transient$Group.
     "Move"
     [(Transient$Command. "h" "sudokuLeft" "left" true)
      (Transient$Command. "j" "sudokuDown" "down" true)
      (Transient$Command. "k" "sudokuUp" "up" true)
      (Transient$Command. "l" "sudokuRight" "right" true)])
    (Transient$Group.
     "Play"
     [(Transient$Command. "N" "sudokuToggleNote" "toggle note mode" true)
      (Transient$Command/of "0" "sudokuErase" "erase the cell")
      (Transient$Command. "u" "sudokuUndo" "undo" true)
      (Transient$Command. "r" "sudokuRedo" "redo" true)
      (Transient$Command/of "n" "sudokuNew" "new game")])
    (Transient$Group.
     "Assist"
     [(Transient$Command/of "H" "sudokuHint" "reveal the cursor cell")
      ;; The switch lives on the game buffer, not the popup's args, so
      ;; it survives the popup closing; the binding reads and writes it
      ;; through the buffer the editor shows.
      (Transient$Switch.
       "a" "auto-clear" "auto-clear conflicts"
       (reify Transient$Binding
         (get [_ _editor]
           (when-let [buf (glue/find-buffer (spec))]
             (.getAutoClear buf)))
         (set [_ _editor v]
           (when-let [buf (glue/find-buffer (spec))]
             (.setAutoClear buf (boolean v))))))])]))
