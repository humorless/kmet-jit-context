(ns kmet-jit-context.core
  "jit-context for kmet: rule files that reach the agent when they apply."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kmet-jit-context.calls :as calls]
            [kmet-jit-context.decide :as decide]
            [kmet.app.extensions.core :as extensions]
            [kmet.extension :as ext]
            [kmet.srce.core :as srce]))

;; ---- messages ----
;; The engine prints to *err*, which would draw over the TUI.

(def ^:private messages (atom []))

(defn- remember! [text]
  (swap! messages (fn [old]
                    (->> (concat old (remove str/blank? (str/split-lines (str text))))
                         distinct
                         (take-last 20)
                         vec))))

(defn- attempt
  "(f), or nil when it throws. A bug here must not fail the tool call."
  [f]
  (let [err (java.io.StringWriter.)]
    (try
      (binding [*err* err] (f))
      (catch Throwable e
        (remember! (str "error: " (or (ex-message e) (class e))))
        nil)
      (finally (remember! (str err))))))

;; ---- the engine ----

(defn- load-engine
  "jit-context.rules needs clj-yaml and future, which kmet's extension context
   lacks, so it is loaded into the Babashka underneath."
  [api]
  ((requiring-resolve 'clojure.core/load-file) (str (:extension-dir api) "/jit_context/rules.clj"))
  (let [engine-fn (fn [sym] @(requiring-resolve (symbol "jit-context.rules" (name sym))))]
    {:load-rules (engine-fn 'load-rules)
     :matches? (engine-fn 'matches?)
     :run-check (engine-fn 'run-check)
     :render (engine-fn 'render)}))

(defn- load-rules [engine api project-dir]
  ((:load-rules engine) {:config-dir (str (:agent-dir api))
                         :home (str (fs/home))
                         :project-dir project-dir}))

;; ---- what each session has seen ----

(defonce ^:private delivered (atom {}))

(defn- session-key [] (or (:id (extensions/get-session)) ::none))

(defn- project-dir [] (str (or (:cwd (extensions/get-session)) (System/getProperty "user.dir"))))

(defn- record [session]
  {:delivered? (fn [id] (contains? (get @delivered session) id))
   :claim! (fn [ids]
             (let [[old _] (swap-vals! delivered update session (fnil into #{}) ids)]
               (into #{} (remove (get old session #{})) ids)))})

;; ---- the hook ----

(defn- reads-content? [rules]
  (boolean (some #(and (contains? (:tools %) "Read") (:content %)) (mapcat :triggers rules))))

(defn- block-text [tool-name text]
  (if (#{"eval" "codemode"} tool-name)
    (str "Nothing in this call ran.\n\n" text)
    text))

(defn- hook [engine api {:keys [tool-name args] :as op} next]
  (let [{:keys [rules where record facts]}
        (attempt #(let [dir (project-dir)
                        rules (load-rules engine api dir)
                        where {:cwd dir :project-dir dir}]
                    {:rules rules
                     :where where
                     :record (record (session-key))
                     :facts (calls/facts (assoc where :tool-name tool-name :args args
                                                :read-text? (reads-content? rules)))}))
        {:keys [block append]} (when rules (attempt #(decide/before engine rules facts record)))]
    (if block
      {:block true :reason (block-text tool-name block)}
      (let [result (next op)
            late (when rules
                   (attempt #(decide/after engine rules (calls/mutation-facts result where) record)))]
        (or (attempt #(reduce decide/append-text result (keep identity [append late])))
            result)))))

(defn- init [api]
  (when-let [engine (attempt #(load-engine api))]
    (ext/on-tool api (fn [op next] (hook engine api op next)))
    (ext/on-event api :session-compact
                  (fn [_event _ctx] (swap! delivered dissoc (session-key)) nil)))
  nil)

(srce/defplugin plugin
  {:name :ext/jit-context
   :apply (fn [_ctx api] (init api))})
