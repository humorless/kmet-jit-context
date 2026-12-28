(ns kmet-jit-context.decide-test
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]
            [jit-context.rules :as rules]
            [kmet-jit-context.decide :as decide]))

(def ^:private engine
  {:matches? rules/matches? :run-check rules/run-check :render rules/render})

(def ^:private ^:dynamic *dir* nil)

(use-fixtures :each
  (fn [t]
    (fs/with-temp-dir [dir {}]
      (binding [*dir* dir] (t)))))

(defn- rule! [id frontmatter body]
  (fs/create-dirs (fs/path *dir* "jit-rules"))
  (spit (str (fs/path *dir* "jit-rules" (str id ".md")))
        (str "---\n" frontmatter "\n---\n" body)))

(defn- on-write [mode]
  (str "mode: " mode "\ntriggers:\n  - tools: [Write]\n    globs: [\"**/*.md\"]"))

(defn- guard! [port]
  (rule! "guard" (str "mode: guard\ntriggers:\n  - tools: [Bash, Write]\n"
                      "check:\n  port-open:\n    port-from:\n      - value: " port)
         "nothing on {{port}}"))

(defn- loaded []
  (rules/load-rules {:config-dir (str *dir*) :home "/nonexistent" :project-dir "/w"}))

(defn- new-record []
  (let [delivered (atom #{})]
    {:state delivered
     :delivered? #(contains? @delivered %)
     :claim! (fn [ids]
               (let [[old _] (swap-vals! delivered into ids)]
                 (into #{} (remove old) ids)))}))

(def ^:private write-md {:tool "Write" :path "/w/a.md" :text "x" :cwd "/w" :project-dir "/w"})
(def ^:private bash {:tool "Bash" :command "brepl x" :cwd "/w" :project-dir "/w"})

(defn- free-port []
  (with-open [s (java.net.ServerSocket. 0)] (.getLocalPort s)))

(deftest failing-guard-blocks-every-time
  (let [port (free-port)
        record (new-record)]
    (guard! port)
    (dotimes [_ 2]
      (is (= {:block (str "nothing on " port)} (decide/before engine (loaded) [bash] record))))
    (is (= #{} @(:state record)))))

(deftest passing-guard-is-silent
  (with-open [s (java.net.ServerSocket. 0)]
    (guard! (.getLocalPort s))
    (is (nil? (decide/before engine (loaded) [bash] (new-record))))))

(deftest guard-goes-before-deny-once
  (let [port (free-port)
        record (new-record)]
    (guard! port)
    (rule! "deny" (on-write "deny-once") "DENY")
    (is (= {:block (str "nothing on " port)} (decide/before engine (loaded) [write-md] record)))
    (is (= #{} @(:state record)))))

(deftest deny-once-blocks-once
  (let [record (new-record)]
    (rule! "deny" (on-write "deny-once") "DENY")
    (is (= {:block "DENY"} (decide/before engine (loaded) [write-md] record)))
    (is (nil? (decide/before engine (loaded) [write-md] record)))))

(deftest context-waits-for-the-retry
  (let [record (new-record)]
    (rule! "deny" (on-write "deny-once") "DENY")
    (rule! "context" (on-write "context") "CONTEXT")
    (is (= [{:block "DENY"} {:append "CONTEXT"} nil]
           (vec (repeatedly 3 #(decide/before engine (loaded) [write-md] record)))))))

(deftest several-facts-one-delivery
  (rule! "deny" (on-write "deny-once") "DENY")
  (is (= {:block "DENY"}
         (decide/before engine (loaded) [bash write-md (assoc write-md :path "/w/b.md")] (new-record)))))

(deftest two-rules-are-joined
  (rule! "b" (on-write "deny-once") "B")
  (rule! "a" (on-write "deny-once") "A")
  (is (= {:block "A\n---\n\nB"} (decide/before engine (loaded) [write-md] (new-record)))))

(deftest after-adds-context-and-deny-once
  (let [record (new-record)]
    (guard! (free-port))
    (rule! "a" (on-write "deny-once") "A")
    (rule! "b" (on-write "context") "B")
    (is (= "A\n---\n\nB" (decide/after engine (loaded) [write-md] record)))
    (is (nil? (decide/after engine (loaded) [write-md] record)))))

(deftest failed-render-claims-nothing
  (let [record (new-record)
        broken (assoc engine :render (fn [_ _] (throw (ex-info "unreadable" {}))))]
    (rule! "deny" (on-write "deny-once") "DENY")
    (binding [*err* (java.io.StringWriter.)]
      (is (nil? (decide/before broken (loaded) [write-md] record))))
    (is (= #{} @(:state record)))))

(defn- fails-for
  "The engine, but the text of rule ID cannot be built."
  [id]
  (assoc engine :render (fn [rule vars]
                          (if (= id (:id rule))
                            (throw (ex-info "unreadable" {}))
                            (rules/render rule vars)))))

(deftest one-bad-rule-does-not-silence-the-others
  (let [record (new-record)
        err (java.io.StringWriter.)]
    (rule! "bad" (on-write "deny-once") "BAD")
    (rule! "good" (on-write "deny-once") "GOOD")
    (rule! "context" (on-write "context") "CONTEXT")
    (binding [*err* err]
      (is (= [{:block "GOOD"} {:append "CONTEXT"} nil]
             (vec (repeatedly 3 #(decide/before (fails-for "bad") (loaded) [write-md] record))))))
    (is (= #{"good" "context"} @(:state record)))
    (is (str/includes? (str err) "rule bad: unreadable"))))

(deftest one-bad-guard-does-not-silence-the-others
  (guard! (free-port))
  (rule! "deny" (on-write "deny-once") "DENY")
  (binding [*err* (java.io.StringWriter.)]
    (is (= {:block "DENY"} (decide/before (fails-for "guard") (loaded) [write-md] (new-record))))))

(deftest lost-claim-is-silent
  (rule! "deny" (on-write "deny-once") "DENY")
  (is (nil? (decide/before engine (loaded) [write-md] (assoc (new-record) :claim! (constantly #{}))))))

(deftest text-is-added-to-any-result
  (is (= {:content "out\n\nRULE" :is-error true}
         (decide/append-text {:content "out" :is-error true} "RULE")))
  (is (= {:content [{:type :image :data "…"} {:type :text :text "RULE"}]}
         (decide/append-text {:content [{:type :image :data "…"}]} "RULE")))
  (is (= "RULE" (str/trim (:content (decide/append-text {} "RULE")))))
  ;; kmet shows only the reason of a call that another hook stopped
  (is (= {:block true :reason "no\n\nRULE"}
         (decide/append-text {:block true :reason "no"} "RULE"))))
