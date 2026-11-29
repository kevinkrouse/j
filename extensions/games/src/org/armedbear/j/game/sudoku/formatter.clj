;; The Sudoku formatter: colors the board from the buffer's render map.
;;
;; The buffer goes to the superclass constructor, which sets the field
;; every inherited color method (background, caret, matching-bracket)
;; reads -- a gen-class subclass cannot assign that protected field
;; itself.
;;
;; Givens are bold; user digits are colored by value -- 1 red, 2 orange,
;; 3 yellow, ... 9 gray -- each digit its own format, resolved through
;; the format table like any mode face: the theme's
;; SudokuMode.color.digit1..9, then color.digit1..9, then DefaultTheme's
;; light and dark variants, picked by the background's brightness. A
;; conflict gets the error color on a light-red ground, through the
;; format background hook Display fills under the run. The cursor cell
;; needs no style of its own: the buffer asks for a block caret, which
;; covers it.
(ns org.armedbear.j.game.sudoku.formatter
  (:gen-class
   :name org.armedbear.j.game.SudokuFormatter
   :extends org.armedbear.j.Formatter
   :init init
   :constructors {[org.armedbear.j.Buffer] [org.armedbear.j.Buffer]}
   :state state)
  (:require [org.armedbear.j.game.sudoku.render :as render])
  (:import [org.armedbear.j Buffer DefaultTheme FormatTable Formatter Line LineSegment LineSegmentList]))

(def ^:private F-TEXT 0)
(def ^:private F-GIVEN 1)
(def ^:private F-CONFLICT 2)
(def ^:private F-NOTE 3)

;; One format per digit value, 10..18: the digit's face is digit1..digit9,
;; so a theme can set SudokuMode.color.digit6 and change just the sixes.
(defn- digit-format [d] (+ 9 d))

(defn- style-format [style]
  (case style
    ;; The cursor cell's digit is redrawn in the caret's background color,
    ;; so its own style does not matter.
    :cursor F-TEXT
    :conflict F-CONFLICT
    :given F-GIVEN
    :note F-NOTE
    (if (number? style) (digit-format style) F-TEXT)))

;; The buffer goes to the superclass constructor (which sets the field
;; every inherited color reads) and is kept in state for render-of, since
;; Formatter has no public getter for it.
(defn -init [buffer]
  [[buffer] {:buffer buffer}])

(defn make
  "A formatter drawing the board of a SudokuBuffer."
  [^Buffer buffer]
  (org.armedbear.j.game.SudokuFormatter. buffer))

;; Duck-typed on purpose: naming the buffer class here (require, instance?)
;; would close a compile-time cycle -- the buffer ns requires this one for
;; its spec's :formatter. The gate is the capability the glue contract
;; gives every game buffer -- a public no-arg render method -- so any
;; game buffer passes and a rename cannot silently drop the colors.
(defn- render-of [this]
  (let [buffer (:buffer (.-state this))]
    (when (and buffer
               (some #(and (= "render" (.getName ^java.lang.reflect.Method %))
                           (zero? (alength (.getParameterTypes ^java.lang.reflect.Method %))))
                     (.getMethods ^Class (.getClass buffer))))
      (.render buffer))))

;; A conflict's ground: the error color washed toward the background, so it
;; reads as light red on a light theme and a muted red on a dark one.
(defn -getBackground [this format]
  (when (= format F-CONFLICT)
    (DefaultTheme/blend
     (.getColor ^Formatter this F-CONFLICT)
     (.getBackgroundColor ^Formatter this)
     0.75)))

;; The table is cached in the superclass, which nulls it from reset() --
;; called on every theme change -- so the board recolors with the new
;; theme. The accessors exist because a gen-class subclass cannot assign
;; the protected field itself.
(defn -getFormatTable [this]
  (or (.cachedFormatTable ^Formatter this)
      (let [ft (FormatTable. "SudokuMode")]
        (.addEntryFromPrefs ft F-TEXT "text")
        (.addEntryFromPrefs ft F-GIVEN "given")
        (.addEntryFromPrefs ft F-CONFLICT "conflict" "escapeError")
        (.addEntryFromPrefs ft F-NOTE "note" "comment")
        (doseq [d (range 1 10)]
          (.addEntryFromPrefs ft (digit-format d) (str "digit" d)))
        (.setCachedFormatTable ^Formatter this ft)
        ft)))

(defn- cell-formats
  "The format of every character of a cell row: borders and the spaces
  between digits plain, each digit in its cell's style. A conflict's
  format covers the whole cell -- the digit and the spaces beside it --
  so its light-red ground reads as a block."
  [render n]
  (let [r (+ (* 3 (quot (- n 2) 4)) (mod (- n 2) 4))
        styles (:cell-style render)
        base (mapv (fn [col]
                     (if-not (even? col)
                       F-TEXT
                       (let [q (quot (- col 2) 2)]
                         (if (and (<= 0 q) (< (mod q 4) 3))
                           (style-format (styles (+ (* r 9) (+ (* 3 (quot q 4)) (mod q 4)))))
                           F-TEXT))))
                   (range 25))]
    (reduce (fn [fmts col]
              (if (= (fmts col) F-CONFLICT)
                (-> fmts (assoc (dec col) F-CONFLICT) (assoc (inc col) F-CONFLICT))
                fmts))
            base
            (range 2 23 2))))

(defn -formatLine [this line]
  (let [text (.getText ^Line line)
        n (.lineNumber ^Line line)
        render (render-of this)
        formats (when (and render (render/cell-line? n))
                  (cell-formats render n))
        segments (LineSegmentList.)
        len (count text)]
    (if (nil? formats)
      (.addSegment segments (LineSegment. text F-TEXT))
      (let [fmt-at (fn [i] (if (< i (count formats)) (formats i) F-TEXT))]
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
