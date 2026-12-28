(ns kmet-jit-context.core
  "Spike: one hard-wired rule, README.md, to learn what kmet's on-tool hook can
   see and stop. Reads the rule text from <agent-dir>/jit-rules/readme.md."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kmet.app.config :as cfg]
            [kmet.extension :as ext]
            [kmet.srce.core :as srce]))

(defonce ^:private delivered? (atom false))

(defn- in-agent-dir [& path]
  (str (apply fs/path (cfg/get-agent-dir) path)))

(defn- log! [m]
  (spit (in-agent-dir "jit-context.ednl") (str (pr-str m) "\n") :append true))

(defn- rule-text []
  (str/replace (slurp (in-agent-dir "jit-rules" "readme.md")) #"(?s)\A---\n.*?\n---\n" ""))

(defn- readme? [path]
  (boolean (re-find #"(?i)(?:^|/)README\.md\z" (str path))))

(defn- arg [args k]
  (or (get args k) (get args (name k))))

(defn- eval-writes-readme?
  "A guess from the source text: it names README.md and calls something that
   can write."
  [args]
  (let [source (str (arg args :code) "\n" (str/join "\n" (vals (arg args :strings))))]
    (boolean (and (re-find #"(?i)\bREADME\.md\b" source)
                  (re-find #"\((?:core/)?(?:write|edit|spit|bash)\s|\((?:clojure\.core/spit|fs/(?:write|copy|move)|p/)" source)))))

(defn- about-to-write? [{:keys [tool-name args]}]
  (case tool-name
    ("write" "edit") (readme? (arg args :path))
    "eval" (eval-writes-readme? args)
    false))

(defn- wrote-readme? [result]
  (boolean (some (comp readme? :path) (get-in result [:details :mutations]))))

(defn- claim! []
  (compare-and-set! delivered? false true))

(defn- hook [{:keys [tool-name args] :as op} next]
  (if (and (about-to-write? op) (claim!))
    (do (log! {:tool tool-name :outcome :denied :args args})
        {:block true :reason (rule-text)})
    (let [result (next op)
          late? (and (wrote-readme? result) (claim!))]
      (log! {:tool tool-name :outcome (if late? :added-after :passed) :args args
             :mutations (mapv :path (get-in result [:details :mutations]))})
      (cond-> result
        late? (update :content str "\n\n" (rule-text))))))

(srce/defplugin plugin
  {:name :ext/jit-context
   :apply (fn [_ctx api]
            (ext/on-tool api hook)
            (ext/on-event api :session-start (fn [_ _] (reset! delivered? false)))
            (ext/on-event api :session-compact (fn [_ _] (reset! delivered? false)))
            nil)})
