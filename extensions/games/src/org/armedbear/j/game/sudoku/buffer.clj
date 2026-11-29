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
            [org.armedbear.j.game.sudoku.core :as core]
            [org.armedbear.j.game.sudoku.persist :as persist]
            [org.armedbear.j.game.sudoku.render :as render])
  (:import [javax.swing Timer]
           [java.awt.event ActionListener]
           [org.armedbear.j ConfirmDialog Constants Editor InputHandler$CaretShape ModeList]
           [org.armedbear.j.transients Transient Transient$Binding Transient$Command Transient$Group Transient$Switch TransientPopup]))

(defn -init []
  [[] (atom {:game nil :render nil :notes? false :auto-clear? false
             :tick-start nil :timer nil :best-msg nil})])

(defn- fmt-time [secs]
  (str (quot secs 60) ":" (format "%02d" (mod secs 60))))

;; The clock: :elapsed in the game is the total banked at the last stop
;; (a save, a solve); tick-start is when the ticker last resumed. A tick
;; only repaints the status line -- it never re-renders or re-saves.
;; gen-class bodies resolve their calls at compile time, so this whole
;; block sits ahead of its callers and reaches the status text through
;; the runtime method (.statusText) rather than the later -statusText.
(defn- elapsed-secs [{:keys [game tick-start]}]
  (+ (or (:elapsed game) 0)
     (if (nil? tick-start) 0
         (long (/ (- (System/nanoTime) tick-start) 1e9)))))

(defn- editor-showing [this]
  (some #(when (= (.getBuffer %) this) %) (Editor/getEditorList)))

(defn- start-clock [this]
  (let [s @(.-state this)]
    (when (and (:game s) (nil? (:tick-start s)) (not (core/solved? (:game s))))
      (let [t (Timer. 1000 (reify ActionListener
                             (actionPerformed [_ _] (.tick this))))]
        (.start t)
        (swap! (.-state this) assoc :tick-start (System/nanoTime) :timer t)))))

;; Bank the running time into the game and stop the ticker.
(defn- stop-clock [this]
  (let [s @(.-state this)]
    (when-let [t (:timer s)] (.stop t))
    (swap! (.-state this)
           (fn [s]
             (-> s
                 (update :game #(when % (assoc % :elapsed (elapsed-secs s))))
                 (assoc :tick-start nil :timer nil))))))

;; The timer's callback: refresh the status line of every editor showing
;; the board. Once the buffer is gone from the list, stop: that is also
;; how the timer lets go of the buffer (a running timer would otherwise
;; hold a disposed buffer forever).
(defn -tick [this]
  (if (some #(identical? % this) (Editor/getBufferList))
    (doseq [editor (filter #(= (.getBuffer %) this) (Editor/getEditorList))]
      (.status editor (.statusText this)))
    (stop-clock this)))

;; The board was just completed: bank the time, weigh it against the
;; difficulty's best, and say so. Called from refresh only while the
;; clock was running, and stopping the clock here makes it one-shot.
(defn -finish [this]
  (stop-clock this)
  (let [secs (elapsed-secs @(.-state this))
        {:keys [best new?]}
        (persist/record-best! (get-in @(.-state this) [:game :difficulty]) secs)]
    (swap! (.-state this) assoc :best-msg
           (if new? " - new best!" (str " - best " (fmt-time best))))
    (when-let [editor (editor-showing this)]
      (.status editor (.statusText this)))))

;; The prompt before discarding an in-progress game, stubbable the way
;; StatusActions.confirm is: a test sets a BiPredicate (editor, question)
;; -> truthy through the setConfirmProgress command; the real one asks
;; with a dialog.
(def ^:private confirm-progress (atom nil))

(def ^:private new-game-question
  "Start a new game? Current game progress will be lost.")

(defn- confirm-new-game [game]
  (or (not (core/in-progress? game))
      (let [editor (Editor/currentEditor)]
        (if-let [f @confirm-progress]
          (.test ^java.util.function.BiPredicate f editor new-game-question)
          (= Constants/RESPONSE_YES
             (ConfirmDialog/showConfirmDialog editor new-game-question "Sudoku"))))))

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
  (stop-clock this)
  (swap! (.-state this) assoc :game (core/new-game difficulty) :notes? false :best-msg nil)
  (start-clock this))

;; A game read back from the save file: whole, as it was left, clock
;; included -- :elapsed carries the time banked before the restart.
(defn -restoreGame [this game]
  (stop-clock this)
  (swap! (.-state this) assoc :game game :notes? false :best-msg nil)
  (start-clock this))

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
  (when-let [game (:game @(.-state this))]
    (let [r (render/render game)]
      (swap! (.-state this) assoc :render r)
      (.setText this (str/join "\n" (:lines r)))
      ;; The save file tracks the board: rewritten after every command,
      ;; so a restart resumes exactly where the player left off. The
      ;; clock banks its time into the saved game as it goes.
      (persist/save (assoc game :elapsed (elapsed-secs @(.-state this))))
      ;; setText does not repaint on its own.
      (.repaint this))
    (when (and (:tick-start @(.-state this)) (core/solved? game))
      (-finish this))))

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
         (when (seq marks) (str " [" (str/join " " (sort marks)) "]"))
         ;; The clock reads live: banked time plus whatever the ticker has
         ;; run since the last bank; a solved board shows its final time.
         (when (:game s) (str " - " (fmt-time (elapsed-secs s))))
         (:best-msg s))))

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
           ;; A difficulty argument means "new game at this difficulty",
           ;; which discards progress -- so it asks first.
           (when (and arg (confirm-new-game (.game buf)))
             (.newGame buf diff))
           (refresh! buf editor))
       (let [mode (.getModeFromModeName (ModeList/getInstance) "Sudoku")
             buf (doto (org.armedbear.j.game.SudokuBuffer.)
                   (.setInitialized true)
                   (.setLoaded true)
                   (.setTitle "Sudoku"))]
         (.setMode buf mode)
         ;; The game in progress, if any, survives a restart: a fresh
         ;; board only when there is nothing to resume.
         (if-let [saved (persist/load-game)]
           (do (.restoreGame buf saved)
               (when (and arg (confirm-new-game (.game buf)))
                 (.newGame buf diff)))
           (.newGame buf diff))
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
  (on-game #(when (confirm-new-game (.game %))
              (.newGame % (:difficulty (.game %))))))

;; Tests stub the progress prompt the way StatusActions.confirm is
;; stubbed: a BiPredicate (editor, question) -> truthy; nil restores the
;; real dialog.
(defn -setConfirmProgress [^java.util.function.BiPredicate f]
  (reset! confirm-progress f))

(defn -sudokuUndo []
  (on-game #(.undoMove %)))

(defn -sudokuRedo []
  (on-game #(.redoMove %)))

(defn -sudokuToggleNote []
  (on-game #(.toggleNote %)))

(defn -sudokuHint []
  (on-game #(.hint %)))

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
              (when-let [buf (game-buffer)]
                (.getAutoClear buf)))
            (set [_ _editor v]
              (when-let [buf (game-buffer)]
                (.setAutoClear buf (boolean v))))))])]))))
