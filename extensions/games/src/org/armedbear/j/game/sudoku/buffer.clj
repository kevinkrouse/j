;; The Sudoku buffer: the single source of truth for game state, and the
;; commands that drive it.
;;
;; The buffer is read-only -- isReadOnly is overridden, not the protected
;; field, because Clojure's Reflector only reaches public members. That is
;; what makes stray keystrokes safe: an unmapped letter falls through to
;; the insert path, hits checkReadOnly, and is dropped. setText has no
;; such guard, so the game still re-renders freely.
;;
;; The commands are public statics on the gen-class so CommandTable can
;; reflect them with no instance; they find the buffer by scanning the
;; buffer list.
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
             ^{:static true} [sudokuLeft [] void]
             ^{:static true} [sudokuRight [] void]
             ^{:static true} [sudokuUp [] void]
             ^{:static true} [sudokuDown [] void]
             ^{:static true} [sudokuHelp [] void]
             [game [] Object]
             [render [] Object]
             [newGame [Object] void]
             [setCell [String] void]
             [erase [] void]
             [toggleNote [] void]
             [move [Object] void]
             [undoMove [] void]
             [redoMove [] void]
             [refresh [] void]
             [parkCaret [org.armedbear.j.Editor] void]
             [statusText [] String]])
  (:require [clojure.string :as str]
            [org.armedbear.j.game.sudoku.core :as core]
            [org.armedbear.j.game.sudoku.render :as render])
  (:import [org.armedbear.j Editor InputHandler$CaretShape ModeList]
           [org.armedbear.j.transients Transient Transient$Command Transient$Group TransientPopup]))

(defn -init []
  [[] (atom {:game nil :render nil :notes? false})])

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
  (swap! (.-state this) assoc :game (core/new-game difficulty) :notes? false))

(defn -toggleNote [this]
  (swap! (.-state this) update :notes? not))

(defn -setCell [this d]
  (swap! (.-state this)
         (fn [s]
           ;; In note mode a digit toggles a pencil mark instead of
           ;; committing; the status line says which mode is active.
           (update s :game
                   (if (:notes? s) core/toggle-note core/set-cell)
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
  (when-let [game (:game @(.-state this))]
    (let [r (render/render game)]
      (swap! (.-state this) assoc :render r)
      (.setText this (str/join "\n" (:lines r)))
      ;; setText does not repaint on its own.
      (.repaint this))))

(defn -parkCaret [this editor]
  (let [{:keys [game render]} @(.-state this)]
    (when-let [[l c] (and game render
                          (get (:cell-pos render) (:cursor game)))]
      (when-let [line (.getLine this (int l))]
        (.setDot ^Editor editor line (int c))
        ;; setDot moves the dot; the painted caret column is a display
        ;; field every core caret command syncs with moveCaretToDotCol.
        ;; Without it the block caret stays where it was drawn.
        (.moveCaretToDotCol ^Editor editor)))))

(defn -statusText [this]
  (let [s @(.-state this)
        marks (get-in s [:game :notes (get-in s [:game :cursor])])]
    (str (or (get-in s [:render :status]) "")
         (when (:notes? s) " - notes")
         ;; A one-character cell shows a lone mark or ?, so the cursor
         ;; cell's full set reads out here.
         (when (seq marks) (str " [" (str/join " " (sort marks)) "]")))))

(defn- game-buffer []
  (some #(when (instance? org.armedbear.j.game.SudokuBuffer %) %)
        (Editor/getBufferList)))

(defn- refresh! [buf editor]
  (.refresh buf)
  (when editor
    (.parkCaret buf editor)
    (.status editor (.statusText buf))))

;; activate() reaches for the frame (checkBinding), which a frameless test
;; editor has none of; there, the buffer is made and listed, and the test
;; shows it itself.
(defn- show! [editor buf]
  (.makeNext editor buf)
  (when (.getFrame editor)
    (.activate editor buf)))

(defn -sudoku
  ([] (-sudoku nil))
  ([^String arg]
   (let [editor (Editor/currentEditor)
         diff (or (core/parse-difficulty arg) :easy)]
     (if-let [buf (game-buffer)]
       (do (show! editor buf)
           (when arg (.newGame buf diff))
           (refresh! buf editor))
       (let [mode (.getModeFromModeName (ModeList/getInstance) "Sudoku")
             buf (doto (org.armedbear.j.game.SudokuBuffer.)
                   (.setInitialized true)
                   (.setLoaded true)
                   (.setTitle "Sudoku"))]
         (.setMode buf mode)
         (.newGame buf diff)
         (.refresh buf)
         (show! editor buf)
         (.parkCaret buf editor)
         (.status editor (.statusText buf)))))))

;; Commands act only when the game is the buffer on screen; the mode
;; keymap already guarantees that for keys, but :sudokuUndo from a
;; command line elsewhere must not touch a hidden game.
(defn- on-game [f]
  (let [editor (Editor/currentEditor)
        buf (game-buffer)]
    (when (and buf editor (= (.getBuffer editor) buf))
      (f buf)
      (refresh! buf editor))))

(defn -sudokuSetCell [^String arg]
  (on-game #(.setCell % arg)))

(defn -sudokuErase []
  (on-game #(.erase %)))

(defn -sudokuNew []
  (on-game #(.newGame % (:difficulty (.game %)))))

(defn -sudokuUndo []
  (on-game #(.undoMove %)))

(defn -sudokuRedo []
  (on-game #(.redoMove %)))

(defn -sudokuToggleNote []
  (on-game #(.toggleNote %)))

(defn -sudokuLeft []
  (on-game #(.move % :left)))

(defn -sudokuRight []
  (on-game #(.move % :right)))

(defn -sudokuUp []
  (on-game #(.move % :up)))

(defn -sudokuDown []
  (on-game #(.move % :down)))

(defn -sudokuHelp []
  (let [editor (Editor/currentEditor)]
    (TransientPopup/open
     editor
     (Transient.
      "games.sudoku"
      "Sudoku"
      "games.html"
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
         (Transient$Command/of "n" "sudokuNew" "new game")])]))))
