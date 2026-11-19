(ns portable)
#?(:clj (def platform :jvm)
   :cljs (def platform :browser))
(defn same [x]
  #?(:clj x
     :cljs x))
