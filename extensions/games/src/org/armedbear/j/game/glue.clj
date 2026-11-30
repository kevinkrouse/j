;; The shared shape of a game buffer: the mechanics every game needs --
;; render, save, clock, caret, status, open/confirm, help popup --
;; specialized by a per-game spec (see registry).
;;
;; A game's buffer is a thin gen-class Buffer subclass whose state atom
;; carries :spec plus :game :render :tick-start :timer :best-msg (and
;; whatever else the game wants) and whose methods delegate here. The
;; spec names the buffer and mode classes, the persistence functions,
;; and the pure game functions the mechanics call, so a new game is a
;; pure core + render + keymap plus one spec entry -- no new mechanics.
;;
;; gen-class bodies resolve their calls at compile time, so every
;; function a buffer method needs lives here, and the buffer is reached
;; through its declared interface methods (.refresh, .statusText) with
;; the state atom read through the :state field every gen-class makes.
(ns org.armedbear.j.game.glue
  (:require [clojure.string :as str])
  (:import [javax.swing Timer]
           [java.awt.event ActionListener]
           [org.armedbear.j ConfirmDialog Constants Editor ModeList]
           [org.armedbear.j.transients Transient TransientPopup]))

(defn fmt-time [secs]
  (str (quot secs 60) ":" (format "%02d" (mod secs 60))))

;; ---- the clock ----
;; :elapsed in the game is the total banked at the last stop (a save, a
;; solve); :tick-start is when the ticker last resumed. A tick only
;; repaints the status line -- it never re-renders or re-saves. The
;; clock runs only while the spec's :clock-starts? answers true: a game
;; whose time begins with the first move (minesweeper) sits at 0:00
;; until then, and refresh calls start-clock after every command, so
;; the clock starts on the move that makes the game live.

(defn elapsed-secs [{:keys [game tick-start]}]
  (+ (or (:elapsed game) 0)
     (if (nil? tick-start) 0
         (long (/ (- (System/nanoTime) tick-start) 1e9)))))

;; Bank the running time into the game and stop the ticker.
(defn stop-clock [this]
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
(defn tick [this]
  (if (some #(identical? % this) (Editor/getBufferList))
    (doseq [editor (filter #(= (.getBuffer %) this) (Editor/getEditorList))]
      (.status editor (.statusText this)))
    (stop-clock this)))

;; The timer reaches the buffer through its declared .tick method at
;; runtime (the buffer delegates back to tick here), so the listener
;; names no glue symbol at compile time. Idempotent: a running clock is
;; left alone, and a game whose clock-starts? is false (not started
;; yet, or already over) never gets one.
(defn start-clock [this]
  (let [s @(.-state this)]
    (when (and (:game s) (nil? (:tick-start s))
               ((:clock-starts? (:spec s)) (:game s))
               (not ((:finished? (:spec s)) (:game s))))
      (let [t (Timer. 1000 (reify ActionListener
                             (actionPerformed [_ _] (.tick this))))]
        (.start t)
        (swap! (.-state this) assoc :tick-start (System/nanoTime) :timer t)))))

(defn editor-showing [this]
  (some #(when (= (.getBuffer %) this) %) (Editor/getEditorList)))

;; The board just ended: bank the time and, if it ended by winning,
;; weigh it against the difficulty's best and say so. refresh fires it
;; once per game (the :ended flag), whether or not the clock ever ran --
;; a minesweeper board cleared by the very first reveal records 0:00. A
;; game that can end without winning (minesweeper on a mine) answers
;; :won? false and records nothing.
(defn finish [this]
  (stop-clock this)
  (let [s @(.-state this)
        spec (:spec s)
        secs (elapsed-secs s)]
    (if ((:won? spec) (:game s))
      (let [{:keys [best new?]} ((:record-best spec) ((:difficulty spec) (:game s)) secs)]
        (swap! (.-state this) assoc :ended true :best-msg
               (if new? " - new best!" (str " - best " (fmt-time best)))))
      (swap! (.-state this) assoc :ended true :best-msg nil))
    (when-let [editor (editor-showing this)]
      (.status editor (.statusText this)))))

;; ---- the prompt before discarding an in-progress game ----
;; Stubbable the way StatusActions.confirm is: a test sets a BiPredicate
;; (editor, question) -> truthy through the game's setConfirmProgress
;; command; the real one asks with a dialog.
(def ^:private confirm-progress (atom nil))

(def ^:private new-game-question
  "Start a new game? Current game progress will be lost.")

(defn set-confirm-progress! [^java.util.function.BiPredicate f]
  (reset! confirm-progress f))

(defn confirm-new-game [spec game]
  (or (not ((:in-progress? spec) game))
      (let [editor (Editor/currentEditor)]
        (if-let [f @confirm-progress]
          (.test f editor new-game-question)
          (= Constants/RESPONSE_YES
             (ConfirmDialog/showConfirmDialog editor new-game-question
                                              (:title spec)))))))

;; ---- buffer mechanics ----

(defn find-buffer [spec]
  (some #(when (instance? (:class spec) %) %) (Editor/getBufferList)))

(defn refresh! [buf editor]
  (.refresh buf)
  (when editor
    (.parkCaret buf editor)
    (.status editor (.statusText buf))))

;; activate() reaches for the frame (checkBinding), which a frameless test
;; editor has none of; there, the buffer is made and listed, and the test
;; shows it itself.
(defn show! [editor buf]
  (.makeNext editor buf)
  (when (.getFrame editor)
    (.activate editor buf)))

;; Render the game into the buffer and bank the clock into the save
;; file. The clock gets its chance to start after every command -- a
;; game whose time begins with the first move starts on the move that
;; makes it live -- and a board that just ended finishes, once, tracked
;; by :ended, whether or not the clock ever ran.
(defn refresh [this]
  (let [s @(.-state this)
        spec (:spec s)
        game (:game s)]
    (when game
      (let [r ((:render spec) game)]
        (swap! (.-state this) assoc :render r)
        (.setText this (str/join "\n" (:lines r)))
        ((:save spec) (assoc game :elapsed (elapsed-secs s)))
        (.repaint this))
      (start-clock this)
      (when (and ((:finished? spec) game) (not (:ended s)))
        (finish this)))))

;; The clock and the best-time note are the glue's; whatever else the
;; game keeps in its state (sudoku's note mode, say) is the buffer's
;; business -- its -newGame resets that itself, after this. :ended
;; resets here so a fresh or resumed game can fire finish once.
(defn new-game! [this arg]
  (let [spec (:spec @(.-state this))]
    (stop-clock this)
    (swap! (.-state this) assoc :game ((:new-game spec) arg) :best-msg nil :ended false)
    (start-clock this)))

;; A game read back from the save file: whole, as it was left, clock
;; included -- :elapsed carries the time banked before the restart. A
;; game that arrives already over (only a corrupt save can hold one) is
;; marked ended: finish fires when the game ends while the buffer shows
;; it, not for a board that was already dead when it loaded.
(defn restore! [this game]
  (stop-clock this)
  (swap! (.-state this) assoc :game game :best-msg nil
         :ended ((:finished? (:spec @(.-state this))) game))
  (start-clock this))

(defn park-caret [this editor]
  (let [{:keys [game render]} @(.-state this)]
    (when-let [[l c] (and game render
                          (get (:cell-pos render) (:cursor game)))]
      (when-let [line (.getLine this (int l))]
        (.setDot ^Editor editor line (int c))
        ;; setDot moves the dot; the painted caret column is a display
        ;; field every core caret command syncs with moveCaretToDotCol.
        ;; Without it the block caret stays where it was drawn.
        (.moveCaretToDotCol ^Editor editor)))))

;; The status line: the render's status, the game's own tail (notes and
;; such), then the live clock and any best-time note.
(defn status-line [s tail]
  (str (or (get-in s [:render :status]) "")
       tail
       (when (:game s) (str " - " (fmt-time (elapsed-secs s))))
       (:best-msg s)))

;; ---- commands ----

;; Commands act only when the game is the buffer on screen; the mode
;; keymap already guarantees that for keys, but :sudokuUndo from a
;; command line elsewhere must not touch a hidden game.
(defn on-game [spec f]
  (let [editor (Editor/currentEditor)
        buf (find-buffer spec)]
    (when (and buf editor (= (.getBuffer editor) buf))
      (f buf)
      (refresh! buf editor))))

;; :game [arg]: show the game, resuming the saved one if there is no
;; buffer yet; an argument means "new game at this setting", which
;; discards progress -- so it asks first.
(defn open-game! [editor spec arg]
  (let [diff (or ((:parse-arg spec) arg) (:default-arg spec))]
    (if-let [buf (find-buffer spec)]
      (do (show! editor buf)
          (when (and arg (confirm-new-game spec (.game buf)))
            (.newGame buf diff))
          (refresh! buf editor))
      (let [mode (.getModeFromModeName (ModeList/getInstance) (:mode-name spec))
            ;; invokeConstructor, not (.getConstructor ...): the no-arg
            ;; getConstructor is varargs, which the Reflector cannot call.
            buf (doto (clojure.lang.Reflector/invokeConstructor
                       ^Class (:class spec) (object-array 0))
                  (.setInitialized true)
                  (.setLoaded true)
                  (.setTitle (:title spec)))]
        (.setMode buf mode)
        ;; The game in progress, if any, survives a restart: a fresh
        ;; board only when there is nothing to resume.
        (if-let [saved ((:load spec))]
          (do (.restoreGame buf saved)
              (when (and arg (confirm-new-game spec (.game buf)))
                (.newGame buf diff)))
          (.newGame buf diff))
        (.refresh buf)
        (show! editor buf)
        (.parkCaret buf editor)
        (.status editor (.statusText buf))))))

(defn help-popup [editor spec groups]
  (TransientPopup/open
   editor
   (Transient. (str "games." (:name spec)) (:title spec) (:doc spec) groups)))
