;; The Minesweeper formatter: colors the board from the buffer's render
;; map.
;;
;; The buffer goes to the superclass constructor, which sets the field
;; every inherited color method reads -- a gen-class subclass cannot
;; assign that protected field itself.
;;
;; Revealed numbers are colored by value -- 1 blue, 2 green, 3 red, 4
;; navy, 5 maroon, 6 cyan, 7 black, 8 gray -- each digit its own format,
;; resolved through the format table like any mode face: the theme's
;; MinesweeperMode.color.digit1..8, then DefaultTheme's light and dark
;; variants from the MinesweeperTheme provider, picked by the
;; background's brightness. Flags and mines take the shared error face
;; (bold for a flag), and the mine you stepped on sits on a washed error
;; ground, the way a sudoku conflict does. Hidden cells and revealed
;; zeros are plain text: the block caret covers the cursor cell.
(ns org.armedbear.j.game.minesweeper.formatter
  (:gen-class
   :name org.armedbear.j.game.MinesweeperFormatter
   :extends org.armedbear.j.Formatter
   :init init
   :constructors {[org.armedbear.j.Buffer] [org.armedbear.j.Buffer]}
   :state state)
  (:import [org.armedbear.j Buffer DefaultTheme FormatTable Formatter Line LineSegment LineSegmentList]))

(def ^:private F-TEXT 0)
(def ^:private F-FLAG 1)
(def ^:private F-MINE 2)
(def ^:private F-BOOM 3)

;; One format per digit value, 10..17: the digit's face is digit1..digit8,
;; so a theme can set MinesweeperMode.color.digit6 and change just the
;; sixes.
(defn- digit-format [d] (+ 9 d))

(defn- style-format [style]
  (case style
    :flag F-FLAG
    :mine F-MINE
    :boom F-BOOM
    (if (number? style) (digit-format style) F-TEXT)))

;; The buffer goes to the superclass constructor (which sets the field
;; every inherited color reads) and is kept in state for render-of, since
;; Formatter has no public getter for it.
(defn -init [buffer]
  [[buffer] {:buffer buffer}])

(defn make
  "A formatter drawing the board of a MinesweeperBuffer."
  [^Buffer buffer]
  (org.armedbear.j.game.MinesweeperFormatter. buffer))

;; Duck-typed on purpose, exactly as sudoku's formatter does it: naming
;; the buffer class here would close a compile-time cycle, and the gate
;; is the capability the glue contract gives every game buffer.
(defn- render-of [this]
  (let [buffer (:buffer (.-state this))]
    (when (and buffer
               (some #(and (= "render" (.getName ^java.lang.reflect.Method %))
                           (zero? (alength (.getParameterTypes ^java.lang.reflect.Method %))))
                     (.getMethods ^Class (.getClass buffer))))
      (.render buffer))))

;; The boom cell's ground: the error color washed toward the background,
;; so it reads as light red on a light theme and a muted red on a dark
;; one -- the same treatment sudoku gives a conflict.
(defn -getBackground [this format]
  (when (= format F-BOOM)
    (DefaultTheme/blend
     (.getColor ^Formatter this F-BOOM)
     (.getBackgroundColor ^Formatter this)
     0.75)))

;; The table is cached in the superclass, which nulls it from reset() --
;; called on every theme change -- so the board recolors with the new
;; theme.
(defn -getFormatTable [this]
  (or (.cachedFormatTable ^Formatter this)
      (let [ft (FormatTable. "MinesweeperMode")]
        (.addEntryFromPrefs ft F-TEXT "text")
        (.addEntryFromPrefs ft F-FLAG "flag" "escapeError")
        (.addEntryFromPrefs ft F-MINE "mine" "escapeError")
        (.addEntryFromPrefs ft F-BOOM "boom" "escapeError")
        (doseq [d (range 1 9)]
          (.addEntryFromPrefs ft (digit-format d) (str "digit" d)))
        (.setCachedFormatTable ^Formatter this ft)
        ft)))

;; The format of every character of a line: plain text, with each cell's
;; character in its style's format. A frame line has no cells and gets
;; nil, which formatLine paints plain.
(defn- cell-formats
  [render n]
  (let [fmts (reduce (fn [m [i [l c]]]
                       (if (= l n)
                         (assoc m c (style-format (get (:cell-style render) i)))
                         m))
                     {}
                     (:cell-pos render))]
    (when (seq fmts) fmts)))

(defn -formatLine [this line]
  (let [text (.getText ^Line line)
        n (.lineNumber ^Line line)
        render (render-of this)
        formats (when render (cell-formats render n))
        segments (LineSegmentList.)
        len (count text)]
    (if (nil? formats)
      (.addSegment segments (LineSegment. text F-TEXT))
      (let [fmt-at (fn [i] (get formats i F-TEXT))]
        (loop [i 0]
          (when (< i len)
            (let [f (fmt-at i)
                  j (loop [j (inc i)]
                      (if (and (< j len) (= f (fmt-at j)))
                        (recur (inc j))
                        j))]
              (.addSegment segments (LineSegment. text i j f))
              (recur j))))))
    segments))
