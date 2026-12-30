(ns jit-context.rules
  "Rule files: Markdown with YAML frontmatter that states when a rule fires and
  how. The body is the text injected into the agent's context."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.walk :as walk]))

(def tool-names #{"Edit" "Write" "MultiEdit" "Bash" "Read"})
(def modes #{"context" "deny-once" "guard"})

(def ^:private bom (str (char 0xFEFF)))

(defn- normalize
  "Drops a leading BOM and turns CRLF into LF, so files saved on Windows parse."
  [s]
  (-> (if (str/starts-with? s bom) (subs s 1) s)
      (str/replace "\r\n" "\n")))

(defn split-frontmatter
  "Returns [frontmatter body] when s starts with a --- block, else nil."
  [s]
  (when-let [[_ fm body] (re-find #"(?s)\A---\n(.*?)\n---(?:\n|\z)(.*)" (normalize s))]
    [fm body]))

(defn strip-frontmatter [s]
  (or (second (split-frontmatter s)) (normalize s)))

(defn- invalid! [reason]
  (throw (ex-info reason {:reason reason})))

(defn yaml-parser
  "kmet's own YAML parser. It is internal to kmet, so it is looked up when it
  is needed: requiring it here would keep kmet from starting if it were gone."
  []
  (requiring-resolve 'kmet.app.yaml/parse))

(defn- flow-list
  "kmet's parser reads a subset of YAML and leaves [a, 'b', \"c\"] a string.
  Its items when X is one, else X."
  [x]
  (if-let [[_ items] (when (string? x) (re-matches #"\[(.*)\]" x))]
    (mapv (fn [[_ double-quoted single-quoted plain]]
            (cond double-quoted (edn/read-string double-quoted)
                  single-quoted (str/replace single-quoted "''" "'")
                  :else (str/trim plain)))
          (re-seq #"(\"(?:[^\"\\]|\\.)*\")|'((?:[^']|'')*)'|([^,\s\"'][^,]*)" items))
    x))

(defn- flow-lists [trigger]
  (if (map? trigger)
    (reduce (fn [t k] (if (contains? t k) (update t k flow-list) t)) trigger [:tools :globs])
    trigger))

(defn- check-quotes!
  "Refuses a quoted value that kmet's parser would shorten without a word."
  [line]
  (when-let [[_ value] (re-matches #"[ -]*(?:[\w-]+: +)?([\"'].*)" line)]
    (let [[quoted] (or (re-matches #"(\"(?:[^\"\\]|\\[0abtnvfre \"/\\N_LPxuU])*\")\s*(?:#.*)?" value)
                       (re-matches #"('(?:[^']|'')*')\s*(?:#.*)?" value))
          quoted (when quoted (re-find #"^(?:\"(?:[^\"\\]|\\.)*\"|'(?:[^']|'')*')" quoted))]
      (cond
        (nil? quoted) (invalid! (str "cannot read the quotes, use single quotes for a backslash: " (str/trim line)))
        (re-find #"''.* #" quoted) (invalid! (str "cannot read '' before a #: " (str/trim line)))))))

(defn- check-list-indent!
  "Refuses a list in line with its key: kmet's parser takes it for no list."
  [line next-line]
  (when-let [[_ before] (re-matches #"([ -]*)[\w-]+:\s*(?:#.*)?" line)]
    (when-let [[_ indent] (re-find #"^( *)- " next-line)]
      (when (= (count before) (count indent))
        (invalid! (str "indent the list under " (str/trim line)))))))

(defn parse-frontmatter
  "The frontmatter as a map with keyword keys."
  [s]
  (let [lines (remove str/blank? (str/split-lines s))]
    (run! check-quotes! lines)
    (dorun (map check-list-indent! lines (rest lines))))
  (let [m (walk/keywordize-keys ((yaml-parser) s))]
    (if (sequential? (:triggers m))
      (update m :triggers (partial mapv flow-lists))
      m)))

(defn- as-list [x]
  (cond (nil? x) []
        (sequential? x) (vec x)
        :else [x]))

(defn- regex [s field]
  (when (coll? s) (invalid! (str field " is not text, put it in quotes")))
  (when (some? s)
    (try (re-pattern (str s))
         (catch Exception e (invalid! (str "bad regex in " field ": " (ex-message e)))))))

(defn- path-matcher [glob]
  (.getPathMatcher (java.nio.file.FileSystems/getDefault) (str "glob:" glob)))

(defn- parse-glob [g]
  (let [g (str/lower-case (str g))]
    (try (path-matcher g) g
         (catch Exception e (invalid! (str "bad glob " g ": " (ex-message e)))))))

(defn- parse-trigger [t]
  (when-not (map? t) (invalid! "each trigger must be a map"))
  (let [tools (mapv str (as-list (:tools t)))]
    (when (empty? tools) (invalid! "a trigger has no tools"))
    (doseq [tool tools]
      (when-not (tool-names tool) (invalid! (str "unknown tool: " tool))))
    {:tools (set tools)
     :globs (mapv parse-glob (as-list (:globs t)))
     :content (regex (:content t) "content")
     :command (regex (:command t) "command")
     :command-not (regex (:command-not t) "command-not")}))

;; ---- regex time limit ----
;; Rule regexes may come from a cloned project. A pattern such as (a*)*\1b
;; backtracks for minutes, so every match gets a time budget.

(def regex-budget-ms 100)

(defn- with-deadline
  "S as a CharSequence that throws once MS have passed. A match reads its text
  through charAt, so this stops it; Java's regexes ignore an interrupt."
  [^String s ms]
  (let [end (+ (System/currentTimeMillis) ms)]
    (reify CharSequence
      (length [_] (.length s))
      (charAt [_ i]
        (when (> (System/currentTimeMillis) end)
          (throw (ex-info (str "timed out after " ms " ms") {})))
        (.charAt s i))
      (subSequence [_ start stop] (.subSequence s start stop))
      (toString [_] s))))

(defonce ^:private stuck
  ;; regex text -> the thread it got stuck in; not started again while that runs
  (atom {}))

(defn- find-in-thread
  "[:found match], [:failed reason], or nil when RE did not end in time."
  [re s]
  (let [result (promise)
        thread (doto (Thread. (fn []
                                (deliver result
                                         (try [:found (re-find re (with-deadline s regex-budget-ms))]
                                              (catch Throwable e [:failed (or (ex-message e) (class e))])))))
                 (.setDaemon true)
                 (.start))]
    (or (deref result (* 2 regex-budget-ms) nil)
        (do (swap! stuck assoc (str re) thread) nil))))

(defn- stuck? [re]
  (boolean (some-> ^Thread (@stuck (str re)) .isAlive)))

(defn timed-find
  "re-find with a time limit. A match that takes too long, or overflows the
  stack, is reported on stderr with the rule file and counts as none.

  The deadline ends a match that reads its text. One that does not, such as
  (?:(?:){9999}){9999}, cannot be stopped, so the caller only stops waiting."
  [re s file]
  (let [[status value] (when-not (stuck? re) (find-in-thread re s))]
    (if (= :found status)
      value
      (binding [*out* *err*]
        (println (str "jit-context: regex " (or value "cannot be stopped, and is skipped until it ends")
                      " in " file ": " re))
        nil))))

;; ---- named checks ----
;; A rule file only selects a check and passes parameters; it never runs a
;; command. Project rules arrive with cloned repositories.

(defn- ->port [s]
  ;; kmet's extension context has no parse-long
  (try (Long/parseLong (str/trim s)) (catch NumberFormatException _ nil)))

(defn- resolve-in [base p]
  (str (.resolve (fs/path (or base ".")) (str p))))

(defn- parse-port-source [src]
  (when-not (and (map? src) (= 1 (count src))) (invalid! "each port-from entry needs exactly one of flag, file, value"))
  (let [[k v] (first src)]
    (case k
      :flag (do (regex v "port-from flag") {:flag (str v)})
      :file {:file (str v)}
      :value (if (integer? v) {:value v} (invalid! "port-from value must be an integer"))
      (invalid! (str "unknown port-from source: " (name k))))))

(def ^:private check-parsers
  {:port-open (fn [params]
                (let [sources (as-list (:port-from params))]
                  (when (empty? sources) (invalid! "port-open needs port-from"))
                  {:port-from (mapv parse-port-source sources)}))})

(defn- parse-check [check]
  (when-not (and (map? check) (= 1 (count check))) (invalid! "check must name exactly one check"))
  (let [[k params] (first check)
        parse (or (check-parsers k) (invalid! (str "unknown check: " (name k))))]
    {k (parse params)}))

(defn- inside? [path dir]
  (boolean (and dir (fs/starts-with? (fs/canonicalize path) (fs/canonicalize dir)))))

(defn- source-port [src {:keys [tool command cwd project-dir]} {:keys [layer file]}]
  (cond
    (:flag src) (when (and (= "Bash" tool) command)
                  (some-> (timed-find (re-pattern (str "(?:" (:flag src) ")\\s+(\\d+)")) command file)
                          second ->port))
    (:file src) (let [f (resolve-in cwd (:file src))]
                  (when (and (fs/regular-file? f)
                             (or (not= :project layer) (inside? f project-dir)))
                    (try (->port (slurp f)) (catch Exception _ nil))))
    :else (:value src)))

(defn- port-open? [port]
  (try (with-open [s (java.net.Socket.)]
         (.connect s (java.net.InetSocketAddress. "127.0.0.1" (int port)) 300)
         true)
       (catch Exception _ false)))

(def ^:private check-runners
  {:port-open (fn [{:keys [port-from]} facts rule]
                (let [port (some #(source-port % facts rule) port-from)]
                  {:ok? (boolean (and port (port-open? port)))
                   :vars {"port" (if port (str port) "unknown")}}))})

(defn run-check
  "Runs a guard rule's check: {:ok? boolean :vars {placeholder value}}."
  [rule facts]
  (let [[k params] (first (:check rule))]
    ((check-runners k) params facts rule)))

(defn expand-path
  "~/.claude/ is the config dir (sandboxed runs have their own), ~/ is HOME,
  and a relative path is relative to the rule file's directory."
  [p {:keys [config-dir home dir]}]
  (let [p (str p)]
    (str (cond (str/starts-with? p "~/.claude/") (fs/path config-dir (subs p 10))
               (str/starts-with? p "~/") (fs/path home (subs p 2))
               (fs/absolute? p) (fs/path p)
               :else (fs/path dir p)))))

(defn- safe-id
  "The id names the rule's marker file, so it must be one plain path segment."
  [id]
  (if (and (re-matches #"[\w.-]+" id) (not (#{"." ".."} id)))
    id
    (invalid! (str "id must be letters, digits, '.', '_' or '-': " id))))

(defn- check-project-paths!
  "A project rule may come from a cloned repository, so the files it names must
  stay inside the project."
  [{:keys [inject-file check]} project-dir]
  (when (and inject-file (not (inside? inject-file project-dir)))
    (invalid! (str "inject-file outside the project: " inject-file)))
  (doseq [src (get-in check [:port-open :port-from])
          :let [f (:file src)]
          :when f]
    (when (or (fs/absolute? f) (str/starts-with? f "~")
              (some #{".."} (str/split f #"[/\\\\]")))
      (invalid! (str "port-from file outside the project: " f)))))

(defn parse-rule-file
  "Parses one rule file. Throws ex-info with :reason when it is invalid.
  opts: {:config-dir s :home s :project-dir s}."
  [path layer opts]
  (let [file (str (fs/absolutize path))
        dir (str (fs/parent file))
        [fm body] (or (split-frontmatter (slurp file)) (invalid! "no frontmatter"))
        m (try (parse-frontmatter fm)
               (catch Exception e (invalid! (str "bad YAML: " (ex-message e)))))
        _ (when-not (map? m) (invalid! "frontmatter is not a map"))
        mode (some-> (:mode m) name)
        triggers (as-list (:triggers m))]
    (when-not (modes mode) (invalid! (str "unknown mode: " (:mode m))))
    (when (empty? triggers) (invalid! "no triggers"))
    (when (and (:check m) (not= "guard" mode)) (invalid! "check is only allowed with mode guard"))
    (when (and (= "guard" mode) (not (:check m))) (invalid! "mode guard needs a check"))
    (cond-> {:id (safe-id (or (some-> (:id m) str) (str/replace (str (fs/file-name file)) #"\.md\z" "")))
             :layer layer
             :file file
             :dir dir
             :mode (keyword mode)
             :triggers (mapv #(assoc (parse-trigger %) :file file) triggers)
             :body body
             :inject-file (some-> (:inject-file m) (expand-path (assoc opts :dir dir)))
             :inject-file-intro (some-> (:inject-file-intro m) str)
             :check (some-> (:check m) parse-check)}
      (= :project layer) (doto (check-project-paths! (:project-dir opts))))))

(defn load-dir
  "Every *.md directly in dir, sorted by id. An invalid file is reported on
  stderr and left out; a missing dir has no rules. The dir may be a symlink,
  which fs/glob would not enter."
  [dir layer opts]
  (if-not (and dir (fs/directory? dir))
    []
    (->> (fs/glob (fs/real-path dir) "*.md")
         (map str)
         sort
         (keep (fn [f]
                 (try (parse-rule-file f layer opts)
                      (catch Exception e
                        (binding [*out* *err*]
                          (println (str "jit-context: skipped " f ": " (ex-message e))))
                        nil))))
         (sort-by :id)
         vec)))

(defn read-config [f]
  (if-not (fs/regular-file? f)
    {}
    (try (let [m (edn/read-string (slurp (str f)))]
           (if (map? m) m (throw (ex-info "not a map" {}))))
         (catch Exception e
           (binding [*out* *err*] (println (str "jit-context: ignored " f ": " (ex-message e))))
           {}))))

(defn drop-disabled
  "Removes the rules in the given layers that the config disables."
  [rules {:keys [disable-bundled disable]} layers]
  (let [ids (set (map #(if (keyword? %) (name %) (str %)) (as-list disable)))]
    (remove (fn [{:keys [layer id]}]
              (and (layers layer)
                   (or (and disable-bundled (= :bundled layer)) (contains? ids id))))
            rules)))

(defn load-rules
  "Bundled, then user, then project rules; the closer layer wins. A layer's
  config file disables rules of the farther layers."
  [{:keys [bundled-dir config-dir project-dir] :as opts}]
  (let [bundled (load-dir bundled-dir :bundled opts)
        user (load-dir (str (fs/path config-dir "jit-rules")) :user opts)
        project (when project-dir
                  (load-dir (str (fs/path project-dir ".claude" "jit-rules")) :project opts))
        user-cfg (read-config (fs/path config-dir "jit-context.edn"))
        project-cfg (if project-dir (read-config (fs/path project-dir ".claude" "jit-context.edn")) {})
        farther (-> (concat bundled user)
                    (drop-disabled user-cfg #{:bundled})
                    (drop-disabled project-cfg #{:bundled :user}))]
    (->> (concat farther project)
         (reduce (fn [by-id rule] (assoc by-id (:id rule) rule)) {})
         vals
         (sort-by :id)
         vec)))

;; ---- matching ----

(defn- candidate-path
  "Path relative to the project when the file is inside it, else absolute; lower-cased."
  [path project-dir]
  (let [abs (fs/absolutize path)
        proj (some-> project-dir fs/absolutize)]
    (str/lower-case
     (str (if (and proj (fs/starts-with? abs proj)) (fs/relativize proj abs) abs)))))

(defn- glob-match?
  "Java glob, plus: a leading **/ also matches zero directories."
  [glob candidate]
  (let [m #(.matches ^java.nio.file.PathMatcher (path-matcher %) (fs/path candidate))]
    (or (m glob)
        (and (str/starts-with? glob "**/") (m (subs glob 3))))))

(defn- found? [re s file] (boolean (and s (timed-find re s file))))

(defn- trigger-matches? [t {:keys [tool path text command project-dir]}]
  (and (contains? (:tools t) tool)
       (or (empty? (:globs t))
           (boolean (and path
                         (let [c (candidate-path path project-dir)]
                           (some #(glob-match? % c) (:globs t))))))
       (or (nil? (:content t)) (found? (:content t) text (:file t)))
       (or (nil? (:command t)) (found? (:command t) command (:file t)))
       (or (nil? (:command-not t)) (not (found? (:command-not t) command (:file t))))))

(defn matches?
  "True when any of the rule's triggers matches the tool call's facts."
  [rule facts]
  (boolean (some #(trigger-matches? % facts) (:triggers rule))))

(defn render
  "The text to inject: the inject-file (with its intro) when it exists, else the
  body, with the given vars filled in."
  [rule vars]
  (let [f (:inject-file rule)
        text (if (and f (fs/regular-file? f))
               (str (:inject-file-intro rule) (strip-frontmatter (slurp f)))
               (:body rule))]
    (reduce-kv (fn [s k v] (str/replace s (str "{{" k "}}") (str v)))
               text
               vars)))
