(ns kmet-jit-context.examples-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]
            [jit-context.rules :as rules]))

(def ^:private examples (rules/load-dir "examples" :user {}))

(deftest every-example-loads
  (is (seq examples))
  (is (= (set (map #(str (fs/strip-ext (fs/file-name %))) (fs/glob "examples" "*.md")))
         (set (map :id examples)))))

(deftest writing-readme-fires-on-a-readme-only
  (let [rule (first (filter #(= "writing-readme" (:id %)) examples))
        fires? #(rules/matches? rule {:tool "Write" :path % :text "x" :project-dir "/p"})]
    (is (= :deny-once (:mode rule)))
    (is (fires? "/p/README.md"))
    (is (not (fires? "/p/notes.md")))))
