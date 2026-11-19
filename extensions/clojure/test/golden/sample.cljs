(ns browser)
(defn click? [event]
  (when event
    (js/alert "ready")))
(def state {:ready true
            :count 2})
