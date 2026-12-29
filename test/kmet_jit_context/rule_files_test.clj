(ns kmet-jit-context.rule-files-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is use-fixtures]]
            [jit-context.rules :as rules]
            [kmet-jit-context.rule-files :as rule-files]))

(def ^:private engine
  {:load-rules rules/load-rules
   :load-dir rules/load-dir
   :read-config @#'rules/read-config
   :drop-disabled @#'rules/drop-disabled})

(def ^:private ^:dynamic *dir* nil)

(use-fixtures :each
  (fn [t]
    (fs/with-temp-dir [dir {}]
      (binding [*dir* dir] (t)))))

(defn- spit-in! [path content]
  (let [file (fs/path *dir* path)]
    (fs/create-dirs (fs/parent file))
    (spit (str file) content)))

(defn- rule! [path & [extra]]
  (spit-in! path (str "---\nmode: context\ntriggers:\n  - tools: [Read]\n" extra "---\nx")))

(defn- loaded []
  (mapv (juxt :id :layer)
        (rule-files/load-rules engine {:agent-dir (str (fs/path *dir* "agent"))
                                       :home (str *dir*)
                                       :project-dir (str (fs/path *dir* "project"))})))

(deftest project-rules-come-from-the-kmet-directory
  (rule! "agent/jit-rules/a.md")
  (rule! "project/.kmet/jit-rules/b.md")
  (rule! "project/.claude/jit-rules/c.md")
  (is (= [["a" :user] ["b" :project]] (loaded))))

(deftest the-project-wins-when-ids-are-the-same
  (rule! "agent/jit-rules/a.md")
  (rule! "project/.kmet/jit-rules/a.md")
  (is (= [["a" :project]] (loaded))))

(deftest a-project-turns-off-user-rules-only
  (rule! "agent/jit-rules/a.md")
  (rule! "agent/jit-rules/b.md")
  (rule! "project/.kmet/jit-rules/c.md")
  (spit-in! "project/.kmet/jit-context.edn" "{:disable [\"a\" \"c\"]}")
  (is (= [["b" :user] ["c" :project]] (loaded))))

(deftest a-project-rule-cannot-reach-outside-the-project
  (spit-in! "secret.md" "secret")
  (rule! "project/.kmet/jit-rules/a.md" "inject-file: ../../../secret.md\n")
  (is (= [] (binding [*err* (java.io.StringWriter.)] (loaded)))))
