; functions
(ns sample)
(defn ^:private f [x]
  (let [y 1]
    (+ x y)))
(defmethod render :brief [x]
  {:value x})
