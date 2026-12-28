(ns e2e.spike
  "Which ways of writing README.md can the hook stop, and which only be told
   about afterwards? Drives a real kmet against a fake model that makes one
   tool call, and makes it again when the first was blocked.

   Usage: bb spike [kmet command]   (default: kmet)"
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.string :as str]
            [org.httpkit.server :as http]))

(def root (str (fs/cwd)))

(def cases
  ;; [label settings tool args expected]
  (let [ev (fn [code] ["eval" {:code code}])
        only {:eval-only true}]
    [["write tool" {} ["write" {:path "README.md" :content "new"}] :before]
     ["edit tool" {} ["edit" {:path "README.md" :edits [{:oldText "old" :newText "new"}]}] :before]
     ["write another file" {} ["write" {:path "notes.md" :content "new"}] :never]
     ["eval (write)" only (ev "(write \"README.md\" \"new\")") :before]
     ["eval (edit)" only (ev "(edit \"README.md\" \"old\" \"new\")") :before]
     ["eval (spit)" only (ev "(spit \"README.md\" \"new\")") :before]
     ["eval (bash)" only (ev "(bash \"echo new > README.md\")") :before]
     ["eval write, path built up" only (ev "(write (str \"READ\" \"ME.md\") \"new\")") :after]
     ["eval spit, path built up" only (ev "(spit (str \"READ\" \"ME.md\") \"new\")") :never]
     ["eval (read)" only (ev "(read \"README.md\")") :never]
     ["eval reads it, writes another" only
      (ev "(write \"notes.md\" (read \"README.md\"))") :false-alarm]]))

(defn- text-of [{:keys [content]}]
  (if (string? content) content (str/join (map :text content))))

(defn- answer [{:keys [messages]} [tool args]]
  (let [results (filter #(= "tool" (:role %)) messages)
        blocked? (and (= 1 (count results)) (str/starts-with? (text-of (first results)) "# RULE-MARKER"))
        call? (or (empty? results) blocked?)
        delta (if call?
                {:tool_calls [{:index 0 :id (str "call_" (count results)) :type "function"
                               :function {:name tool :arguments (json/generate-string args)}}]}
                {:content "done"})
        chunk (fn [d reason]
                (str "data: " (json/generate-string
                               {:id "x" :object "chat.completion.chunk" :model "fake"
                                :choices [{:index 0 :delta d :finish_reason reason}]}) "\n\n"))]
    (str (chunk (assoc delta :role "assistant") nil)
         (chunk {} (if call? "tool_calls" "stop"))
         "data: [DONE]\n\n")))

(defn- setup! [port settings]
  (let [dir (fs/create-temp-dir {:prefix "kmet-jit-context"})
        agent (str (fs/create-dirs (fs/path dir "agent")))
        project (str (fs/create-dirs (fs/path dir "project")))]
    (fs/create-dirs (fs/path agent "extensions"))
    (fs/create-dirs (fs/path agent "jit-rules"))
    (fs/create-sym-link (fs/path agent "extensions" "jit-context") (fs/path root "src"))
    (fs/copy (fs/path root "test/fixtures/readme-rule.md") (fs/path agent "jit-rules" "readme.md"))
    (spit (str project "/README.md") "old")
    (spit (str agent "/patch.edn") (pr-str {:rows [{:id :ext/jit-context :plugin :ext/jit-context}]}))
    (spit (str agent "/settings.edn") (pr-str (merge {:provider :fake :model "fake"} settings)))
    (spit (str agent "/models.edn")
          (pr-str {:providers {:fake {:name "Fake" :api :openai-completions :api-key "none"
                                      :base-url (str "http://127.0.0.1:" port "/v1")
                                      :default-model "fake"
                                      :models [{:id "fake" :name "Fake"}]}}}))
    {:agent agent :project project}))

(defn- run-case [kmet [label settings call expected]]
  (let [seen (atom [])
        project-dir (atom nil)
        server (http/run-server
                (fn [{:keys [body]}]
                  (let [request (json/parse-string (slurp body) true)]
                    (swap! seen conj {:results (mapv text-of (filter #(= "tool" (:role %)) (:messages request)))
                                      :tools (mapv (comp :name :function) (:tools request))
                                      :readme (slurp (str @project-dir "/README.md"))})
                    {:status 200 :headers {"content-type" "text/event-stream"}
                     :body (answer request call)}))
                {:ip "127.0.0.1" :port 0 :legacy-return-value? false})
        {:keys [agent project]} (setup! (http/server-port server) settings)
        _ (reset! project-dir project)
        {:keys [out err]} (p/shell {:dir project :out :string :err :string :continue true :timeout 60000
                                    :extra-env {"KMET_CODING_AGENT_DIR" agent}}
                                   kmet "--print" "go")
        _ (http/server-stop! server)
        after-first (first (filter #(= 1 (count (:results %))) @seen))
        rule? (some-> after-first :results first (str/includes? "RULE-MARKER"))
        got (cond (nil? after-first) :no-result
                  (not rule?) :never
                  (= "old" (:readme after-first)) (if (= :false-alarm expected) :false-alarm :before)
                  :else :after)
        final (slurp (str project "/README.md"))]
    (println (format "%-4s %-32s rule: %-12s README at end: %s"
                     (if (= got expected) "ok" "DIFF") label (name got) (str/trim final)))
    (when (not= got expected)
      (println "     expected" expected)
      (println "     requests" (pr-str (mapv #(update % :results (partial mapv (fn [s] (subs s 0 (min 300 (count s)))))) @seen)))
      (println "     output" (str/trim (str out err)))
      (println "     log" (when (fs/exists? (str agent "/jit-context.ednl")) (slurp (str agent "/jit-context.ednl")))))
    (= got expected)))

(defn -main [& [kmet]]
  (let [results (mapv #(run-case (or kmet "kmet") %) cases)]
    (println (count (filter true? results)) "of" (count results) "as expected")
    (System/exit (if (every? true? results) 0 1))))
