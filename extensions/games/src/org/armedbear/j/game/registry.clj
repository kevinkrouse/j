;; The game registry: each game's buffer namespace registers a spec map
;; at load time; the extension and the mode provider build everything --
;; commands, modes -- from the registered specs, and game.glue drives
;; the buffer through them.
;;
;; The spec contract:
;;   :name          registry key and transient id suffix ("sudoku")
;;   :title         buffer title, dialog title, popup title ("Sudoku")
;;   :mode-name     the name j shows for the mode ("Sudoku")
;;   :doc           help topic the popup links (a doc/ page name)
;;   :class         the buffer gen-class (no-arg constructor)
;;   :commands      command names = static method names on :class
;;   :default-arg   the setting a bare :game command deals with
;;   :difficulty    accessor game -> difficulty key (a keyword works)
;;   :formatter     [mode buffer] -> the game's Formatter
;;   :keys          [keymap] -- binds the game's whole keymap
;;   :new-game      [arg] -> a fresh game map
;;   :parse-arg     [string] -> the setting, or nil
;;   :finished?     [game] -> truthy when the game is over, won or lost;
;;                  finish fires once (records a best if :won?)
;;   :clock-starts? [game] -> truthy when the clock should be running;
;;                  refresh offers the clock after every command, so a
;;                  game whose time begins with the first move (via
;;                  in-progress?) sits at 0:00 until then (sudoku:
;;                  (constantly true))
;;   :won?          [game] -> truthy when it ended by winning; only then
;;                  is :record-best called (a game that cannot lose, like
;;                  sudoku, answers the same as :finished?)
;;   :in-progress?  [game] -> truthy when there is progress to lose
;;   :render        [game] -> {:lines :status :cell-pos}
;;   :save / :load  persist the game map (load: nil when none)
;;   :record-best   [difficulty secs] -> {:best :new?}
;;
;; The game map itself: a plain map with :cursor (whatever the cursor
;; indexes into :cell-pos), :difficulty (per :difficulty above), and
;; :elapsed (the clock banks it; games ignore it otherwise). A new game
;; is a new spec plus its own command surface -- no new mechanics.
(ns org.armedbear.j.game.registry)

(defonce ^:private specs (atom {}))

(defn register! [spec]
  (swap! specs assoc (:name spec) spec)
  spec)

(defn spec [name]
  (get @specs name))

(defn all []
  (sort-by :name (vals @specs)))
