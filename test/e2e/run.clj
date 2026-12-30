(ns e2e.run
  "Drives a real kmet against a fake model, with its own agent directory.

   Usage: bb e2e [kmet command]   (default: kmet)"
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [e2e.fake-llm :as llm]))

(def root (str (fs/cwd)))
(def failures (atom 0))

(defn check [label ok? & details]
  (println (if ok? "  ok  " "  FAIL") label)
  (when-not ok?
    (swap! failures inc)
    (doseq [d details] (println "       " (pr-str d)))))

;; ---- rules ----

(defn rule [mode tools match & [extra]]
  (str "---\nmode: " mode "\ntriggers:\n  - tools: [" tools "]\n    " match "\n" extra "---\n"))

(def readme-rule (str (rule "deny-once" "Edit, Write" "globs: [\"**/README.md\"]") "# RULE readme\n"))
(def notes-rule (str (rule "context" "Edit, Write" "globs: [\"**/notes.md\"]") "# CONTEXT notes\n"))
(def content-rule (str (rule "context" "Read" "content: SECRET-WORD") "# CONTEXT content\n"))
(def guard-rule (str (rule "guard" "Bash" "command: '\\bbrepl\\b'"
                           "check:\n  port-open:\n    port-from:\n      - flag: \"-p\"\n")
                     "# RULE guard: port {{port}} is closed\n"))

;; ---- a kmet of its own ----

(defn setup!
  "RULES is {file-name content}, or a function that fills the agent directory."
  [port {:keys [settings rules src veto?]}]
  (let [dir (fs/create-temp-dir {:prefix "kmet-jit-context"})
        agent (str (fs/create-dirs (fs/path dir "agent")))
        project (str (fs/create-dirs (fs/path dir "project")))]
    (fs/create-dirs (fs/path agent "extensions"))
    (fs/create-sym-link (fs/path agent "extensions" "jit-context") (or src (fs/path root "src")))
    (if (fn? rules)
      (rules agent)
      (do (fs/create-dirs (fs/path agent "jit-rules"))
          (doseq [[file content] rules] (spit (str (fs/path agent "jit-rules" file)) content))))
    (spit (str project "/README.md") "old")
    (spit (str project "/notes.md") "old")
    (when veto?
      (fs/create-sym-link (fs/path agent "extensions" "veto") (fs/path root "test/fixtures/veto")))
    (spit (str agent "/patch.edn")
          (pr-str {:rows (for [id (cond-> [:ext/jit-context] veto? (conj :ext/veto))]
                           {:id id :plugin id})}))
    (spit (str agent "/settings.edn") (pr-str (merge {:provider :fake :model "fake"} settings)))
    (spit (str agent "/models.edn")
          (pr-str {:providers {:fake {:name "Fake" :api :openai-completions :api-key "none"
                                      :base-url (str "http://127.0.0.1:" port "/v1")
                                      :default-model "fake"
                                      :models [{:id "fake" :name "Fake"}]}}}))
    {:agent agent :project project}))

;; ---- one prompt with --print ----

(defn run-print
  "Runs CALLS. :results are the tool results the model got, each as [text
   README.md-at-that-time]."
  [kmet {:keys [calls] :as options}]
  (let [seen (atom [])
        project-dir (atom nil)
        {:keys [port stop]} (llm/start! (constantly calls)
                                        (fn [{:keys [results]}]
                                          (when (seq results)
                                            (swap! seen conj [(peek results) (slurp (str @project-dir "/README.md"))]))))
        {:keys [agent project]} (setup! port options)]
    (reset! project-dir project)
    (try
      (let [{:keys [out err]} (p/shell {:dir project :out :string :err :string :continue true :timeout 60000
                                        :extra-env {"KMET_CODING_AGENT_DIR" agent}}
                                       kmet "--print" "go")]
        {:results @seen
         :output (str/trim (str out err))
         :readme (slurp (str project "/README.md"))
         :notes (slurp (str project "/notes.md"))})
      (finally (stop)))))

(defn- ev [code] ["eval" {:code code}])
(def ^:private only {:eval-only true})
(def ^:private write-readme ["write" {:path "README.md" :content "new"}])

(defn- before? [{[[first-text first-readme] :as results] :results :keys [readme]}]
  (and (= 2 (count results)) (str/includes? first-text "# RULE readme")
       (= "old" first-readme) (= "new" readme)))

(defn- after? [{[[text readme] :as results] :results}]
  (and (= 1 (count results)) (str/includes? text "# RULE readme") (= "new" readme)))

(defn- texts [run]
  ;; two entries at least, so a check on a missing result fails and does not throw
  (let [found (mapv first (:results run))]
    (into found (repeat (- 2 (count found)) ""))))

(defn- silent? [run]
  (and (seq (:results run)) (not-any? #(re-find #"# (RULE|CONTEXT)" %) (texts run))))

(defn- guard-call [port] (ev (str "(bash \"echo brepl -p " port " ran-it\")")))

(defn- broken-engine! []
  (let [dir (str (fs/create-temp-dir {:prefix "kmet-jit-context-src"}))]
    (fs/copy-tree (fs/path root "src") dir)
    (let [rules (str dir "/jit_context/rules.clj")]
      ;; as if kmet had moved its YAML parser
      (spit rules (str/replace (slurp rules) "kmet.app.yaml/parse" "kmet.app.no-yaml/parse")))
    dir))

(defn- print-cases []
  (let [closed (with-open [s (java.net.ServerSocket. 0)] (.getLocalPort s))
        open (java.net.ServerSocket. 0)
        readme {"readme.md" readme-rule}]
    [["write tool" {:rules readme :calls [write-readme]}
      #(and (before? %) (str/starts-with? (first (texts %)) "# RULE readme"))]
     ["edit tool" {:rules readme :calls [["edit" {:path "README.md" :edits [{:oldText "old" :newText "new"}]}]]}
      before?]
     ["edit tool, edits as a JSON string"
      {:rules {"readme.md" (str (rule "deny-once" "Edit" "content: new") "# RULE readme\n")}
       :calls [["edit" {:path "README.md" :edits "[{\"oldText\":\"old\",\"newText\":\"new\"}]"}]]}
      before?]
     ["eval write" {:settings only :rules readme :calls [(ev "(write \"README.md\" \"new\")")]}
      #(and (before? %) (str/starts-with? (first (texts %)) "Nothing in this call ran."))]
     ["eval edit" {:settings only :rules readme :calls [(ev "(edit \"README.md\" \"old\" \"new\")")]} before?]
     ["eval spit" {:settings only :rules readme :calls [(ev "(spit \"README.md\" \"new\")")]} before?]
     ["eval write, computed path: told afterwards"
      {:settings only :rules readme :calls [(ev "(write (str \"READ\" \"ME.md\") \"new\")")]} after?]
     ["eval spit, computed path: not seen"
      {:settings only :rules readme :calls [(ev "(spit (str \"READ\" \"ME.md\") \"new\")")]} silent?]
     ["eval bash redirect: not seen"
      {:settings only :rules readme :calls [(ev "(bash \"echo new > README.md\")")]} silent?]
     ["eval reads README, writes another file: no false alarm"
      {:settings only :rules readme :calls [(ev "(write \"notes.md\" (read \"README.md\"))")]} silent?]
     ["guard, port closed: blocked every time"
      {:settings only :rules {"guard.md" guard-rule} :calls [(guard-call closed)]}
      #(and (= 2 (count (texts %)))
            (every? (fn [t] (str/includes? t (str "port " closed " is closed"))) (texts %)))]
     ["guard, port open: runs"
      {:settings only :rules {"guard.md" guard-rule} :calls [(guard-call (.getLocalPort open))]}
      #(and (silent? %) (str/includes? (first (texts %)) "ran-it"))]
     ["context: after the output, once"
      {:rules {"notes.md" notes-rule}
       :calls [["write" {:path "notes.md" :content "1"}] ["write" {:path "notes.md" :content "2"}]]}
      #(let [[a b] (texts %)]
         (and (re-find #"(?s)\S.*\n\n# CONTEXT notes" a) (not (str/includes? b "CONTEXT")) (= "2" (:notes %))))]
     ["context: a failed call keeps its error"
      {:rules {"notes.md" notes-rule} :calls [["edit" {:path "notes.md" :edits [{:oldText "nope" :newText "x"}]}]]}
      #(let [[a] (texts %)]
         (and (re-find #"(?s)\S.*\n\n# CONTEXT notes" a) (= "old" (:notes %))))]
     ["context: another hook stops the call"
      {:veto? true :rules {"notes.md" notes-rule}
       :calls [["write" {:path "notes.md" :content "1"}] ["write" {:path "notes.md" :content "2"}]]}
      #(let [[a] (texts %)]
         (and (str/includes? a "VETOED") (str/includes? a "# CONTEXT notes") (= "2" (:notes %))))]
     ["context: by the content of a file read in eval"
      {:settings only :rules {"content.md" content-rule}
       :calls [(ev "(spit \"secret.txt\" \"SECRET-WORD\")") (ev "(count (slurp \"secret.txt\"))")]}
      #(str/includes? (second (texts %)) "# CONTEXT content")]
     ["a runaway regex counts as no match, beside a good rule"
      {:rules (assoc readme "slow.md" (str (rule "deny-once" "Write" "content: '(a|aa)+\\1b'") "# RULE slow\n"))
       :calls [["write" {:path "README.md" :content (str/join (repeat 80 "a"))}]]}
      #(and (str/includes? (first (texts %)) "# RULE readme") (not-any? (fn [t] (str/includes? t "RULE slow")) (texts %))
            (= (str/join (repeat 80 "a")) (:readme %)))]
     ["globs in single quotes, and a comma inside one"
      {:rules {"readme.md" (str (rule "deny-once" "Edit,Write" "globs: ['**/*.{txt,md}', \"x\"]") "# RULE readme\n")}
       :calls [write-readme]} before?]
     ["two rules in one eval"
      {:settings only
       :rules (assoc readme "notes.md" (str (rule "deny-once" "Write" "globs: [\"**/notes.md\"]") "# RULE notes\n"))
       :calls [(ev "(do (write \"README.md\" \"new\") (write \"notes.md\" \"new\"))")]}
      #(and (before? %) (str/includes? (first (texts %)) "# RULE notes") (= "new" (:notes %)))]
     ["a broken rule file beside a good one"
      {:rules (assoc readme "broken.md" "---\nmode: nope\n---\nx") :calls [write-readme]} before?]
     ["jit-rules is a symlink"
      {:rules (fn [agent]
                (let [real (str (fs/create-temp-dir {:prefix "jit-real"}))]
                  (spit (str real "/readme.md") readme-rule)
                  (fs/create-sym-link (fs/path agent "jit-rules") real)))
       :calls [write-readme]} before?]
     ["a project rule"
      {:rules (fn [agent]
                (let [dir (fs/create-dirs (fs/path (fs/parent agent) "project" ".kmet" "jit-rules"))]
                  (spit (str dir "/readme.md") readme-rule)))
       :calls [write-readme]} before?]
     ["an inject-file that cannot be read: the call goes through"
      {:rules (fn [agent]
                (fs/create-dirs (fs/path agent "jit-rules"))
                (let [locked (str agent "/locked.md")]
                  (spit locked "secret")
                  (fs/set-posix-file-permissions locked "---------")
                  (spit (str agent "/jit-rules/readme.md")
                        (str (rule "deny-once" "Write" "globs: [\"**/README.md\"]" (str "inject-file: " locked "\n")) "# RULE"))))
       :calls [write-readme]}
      #(and (silent? %) (= "new" (:readme %)))]
     ["and does not silence a good rule"
      {:rules (fn [agent]
                (fs/create-dirs (fs/path agent "jit-rules"))
                (let [locked (str agent "/locked.md")]
                  (spit locked "secret")
                  (fs/set-posix-file-permissions locked "---------")
                  (spit (str agent "/jit-rules/readme.md") readme-rule)
                  (spit (str agent "/jit-rules/bad.md")
                        (str (rule "deny-once" "Write" "globs: [\"**/README.md\"]" (str "inject-file: " locked "\n")) "# RULE"))))
       :calls [write-readme]}
      before?]
     ["an engine that does not load: kmet still works"
      {:src (broken-engine!) :rules readme :calls [write-readme]}
      #(and (silent? %) (= "new" (:readme %)) (str/includes? (:output %) "done"))]]))

;; ---- the TUI, in tmux ----

(defn- tmux [& args]
  (apply p/shell {:out :string :err :string :continue true} "tmux" "-L" "kmet-jit-context-e2e" args))

(defn- screen [] (:out (tmux "capture-pane" "-p" "-J" "-t" "e2e" "-S" "-300")))

(defn- wait-for [label f]
  (loop [n 150]
    (or (f)
        (if (pos? n)
          (do (Thread/sleep 200) (recur (dec n)))
          (throw (ex-info (str "timed out waiting for " label) {}))))))

(defn- send! [text]
  (tmux "send-keys" "-t" "e2e" "-l" text)
  ;; kmet takes an Enter right after a burst for part of a paste
  (Thread/sleep 500)
  (tmux "send-keys" "-t" "e2e" "Enter"))

(def ^:private tui-script
  {"WRITE" [(ev "(write \"README.md\" \"new\")")]})

(defn- with-tui
  "Runs (F env) with a TUI open. (:ask env) sends a prompt and returns the tool
   results of its turn."
  [kmet options f]
  (let [turns (atom [])
        {:keys [port stop]} (llm/start! #(get tui-script %) #(swap! turns conj %))
        {:keys [agent project]} (setup! port (update options :settings merge only))]
    (tmux "kill-server")
    (tmux "new-session" "-d" "-s" "e2e" "-x" "200" "-y" "60" "-c" project
          "-e" (str "KMET_CODING_AGENT_DIR=" agent) kmet)
    (try
      (wait-for "the TUI" #(str/includes? (screen) "fake"))
      (Thread/sleep 1500)
      (f {:agent agent
          :project project
          :turns turns
          :ask (fn [prompt]
                 (let [before (count @turns)
                       wrote? (fn [t] (and (= prompt (:prompt t))
                                           (some #(str/includes? % "wrote") (:results t))))]
                   (send! prompt)
                   (let [t (wait-for prompt #(some (fn [t] (when (wrote? t) t)) (drop before @turns)))]
                     ;; let the turn settle
                     (Thread/sleep 700)
                     (:results t))))})
      (catch Exception e
        (check (ex-message e) false)
        (println (screen))
        (println (pr-str @turns)))
      (finally (tmux "kill-server") (stop)))))

(defn- shows? [& parts]
  (try (wait-for "the report" #(let [s (screen)] (every? (partial str/includes? s) parts)))
       (catch Exception _ false)))

(defn- line-of [text] (first (filter #(str/includes? % text) (str/split-lines (screen)))))

(defn- blocked-first? [results] (llm/blocked? (first results)))

(defn- tui-resets [kmet]
  (with-tui kmet {:rules {"readme.md" readme-rule}}
    (fn [{:keys [ask]}]
      (check "first write is blocked" (blocked-first? (ask "WRITE")))
      (check "second write is not" (not (blocked-first? (ask "WRITE"))))
      (send! "/new")
      (Thread/sleep 1500)
      (check "after /new it is blocked again" (blocked-first? (ask "WRITE")))
      (check "and then not" (not (blocked-first? (ask "WRITE"))))
      (send! "/compact keep:1")
      (wait-for "compaction" #(re-find #"(?i)compacted" (screen)))
      (Thread/sleep 1500)
      (check "after compaction it is blocked again" (blocked-first? (ask "WRITE"))))))

(defn- tui-report [kmet]
  (with-tui kmet {:rules {"readme.md" readme-rule "notes.md" notes-rule
                          "broken.md" "---\nmode: nope\n---\nx"
                          (str "esc" (char 27) "[31mred.md") "---\nmode: nope\n---\nx"
                          (str "nel" (char 155) "31mred.md") "---\nmode: nope\n---\nx"}}
    (fn [{:keys [ask agent project]}]
      (ask "WRITE")
      (send! "/jit-context")
      (check "/jit-context names the directories"
             (shows? (str (fs/path (fs/file-name agent) "jit-rules")) ".kmet/jit-rules") (screen))
      (check "the rule that fired" (some->> (line-of "readme  user") (re-find #"user.*deny-once.*fired")) (screen))
      (check "the rule that did not"
             (some->> (line-of "notes  user") (re-find #"user.*context")) (screen))
      (check "  is not marked" (not (re-find #"fired" (str (line-of "notes  user")))))
      (check "the broken file" (shows? "broken.md" "nope") (screen) project)
      (check "a file name cannot send terminal codes" (shows? "esc[31mred.md" "nel31mred.md") (screen)))))

(defn- tui-broken-engine [kmet]
  (with-tui kmet {:src (broken-engine!) :rules {"readme.md" readme-rule}}
    (fn [_]
      (send! "/jit-context")
      (check "/jit-context says the engine did not load" (shows? "The rule engine did not load:") (screen)))))

(defn -main [& [kmet]]
  (let [kmet (or kmet "kmet")]
    (println "--print")
    (doseq [[label options ok?] (print-cases)]
      (let [result (run-print kmet options)]
        (check label (ok? result) result)))
    (println "TUI, resets")
    (tui-resets kmet)
    (println "TUI, /jit-context")
    (tui-report kmet)
    (println "TUI, broken engine")
    (tui-broken-engine kmet))
  (println (if (zero? @failures) "all passed" (str @failures " failed")))
  (System/exit (min 1 @failures)))
