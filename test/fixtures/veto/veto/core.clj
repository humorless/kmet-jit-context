(ns veto.core
  "A hook of someone else's that stops the first tool call."
  (:require [kmet.extension :as ext]
            [kmet.srce.core :as srce]))

(defonce ^:private stopped? (atom false))

(srce/defplugin plugin
  {:name :ext/veto
   :apply (fn [_ctx api]
            (ext/on-tool api (fn [op next]
                               (if (compare-and-set! stopped? false true)
                                 {:block true :reason "VETOED"}
                                 (next op))))
            nil)})
