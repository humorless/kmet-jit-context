(ns kmet-jit-context.vendor-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [vendor]))

(deftest the-engine-is-an-unchanged-copy
  (is (= (:sha256 (edn/read-string (slurp "vendor.edn")))
         (vendor/sha256 "src/jit_context/rules.clj"))))
