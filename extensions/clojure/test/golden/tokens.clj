; reader token classes
(ns sample.tokens)
nil true false
42 -3/4 1.5M ##Inf ##-Inf ##NaN
\a \newline \u03bb \o141 \(
:key ::auto :cfg/path ::alias/path
user/name % %1 %&
"line\n" #"a[()]"
#'value @reference ~form ~@forms
'quoted `syntax-quoted
^:private value ^Type other
^{:doc "notes"} named
#_(def ignored 0)
#{:one :two}
#:cfg{:key 1}
#::{:key 2}
#::alias{:key 3}
#uuid "550e8400-e29b-41d4-a716-446655440000"
#inst "2026-01-01T00:00:00Z"
#js {:answer 42}
#custom/tag [x y]
#(list % %1 %&)
#?(:clj (def on-jvm 1) :cljs (def in-browser 2))
#?@(:clj [(def jvm-extra 3)] :cljs [(def browser-extra 4)])
(defn- hidden [x] x)
(def text "first
  second
last")
(def pattern #"first
   [()]
last")
#! reader comment
#= blocked
