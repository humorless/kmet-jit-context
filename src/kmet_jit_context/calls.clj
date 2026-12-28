(ns kmet-jit-context.calls
  "Turns one kmet tool call into the facts jit-context matches rules against.
   An eval call is parsed, and each file or shell call in it gives a fact.

   edamame and cheshire are resolved when they are needed: requiring them here
   keeps kmet v0.6.4 from loading the extension."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(def ^:private head-bytes 8192)

(defn- read-head
  "The first 8 KB of a file, or nil when it cannot be read."
  [path]
  (try
    (when (fs/regular-file? path)
      (with-open [in (java.io.FileInputStream. (str path))]
        (String. (.readNBytes in head-bytes) "UTF-8")))
    (catch Exception _ nil)))

(defn- arg [args & ks]
  (some #(or (get args %) (get args (name %))) ks))

(defn- path-fact [tool path text {:keys [cwd read-text?]}]
  (when (string? path)
    (let [path (str (fs/normalize (fs/path cwd (fs/expand-home path))))]
      {:tool tool
       :path path
       :text (if (= "Read" tool) (when read-text? (read-head path)) text)})))

(defn- shell-fact [command]
  (when (string? command) {:tool "Bash" :command command}))

;; ---- calls inside eval ----

(def ^:private verbs
  '{read :read, core/read :read, slurp :read
    write :write, core/write :write, spit :write
    edit :edit, core/edit :edit
    bash :shell, core/bash :shell, p/sh :shell, p/shell :shell, p/process :shell})

(defn- parse [code]
  (try
    ((requiring-resolve 'edamame.core/parse-string-all) code {:all true
                                                              :read-cond :allow
                                                              :features #{:clj :bb}
                                                              :auto-resolve (fn [alias] (if (= :current alias) 'user alias))
                                                              :readers (fn [_] identity)})
    (catch Exception _ nil)))

(defn- named-string
  "The value of a ($ \"name\") form."
  [form strings]
  (when (and (seq? form) (= '$ (first form)) (string? (second form)))
    (let [k (second form)]
      (or (get strings k) (get strings (keyword k))))))

(defn- literal [form strings]
  (if (string? form) form (named-string form strings)))

(defn- literals
  "Every string inside FORM. ($ \"name\") counts as its value."
  [form strings]
  (cond
    (string? form) [form]
    (named-string form strings) [(named-string form strings)]
    (coll? form) (mapcat #(literals % strings) form)))

(defn- shell-command [args strings]
  (let [words (mapcat #(if (vector? %) % [%]) (remove map? args))]
    (when (literal (first words) strings)
      (str/join " " (keep #(literal % strings) words)))))

(defn- form-fact [form strings opts]
  (let [[verb path & more :as call] form
        text (fn [forms] (str/join "\n" (literals forms strings)))]
    (case (when (symbol? verb) (verbs verb))
      :read (path-fact "Read" (literal path strings) nil opts)
      :write (path-fact "Write" (literal path strings) (text more) opts)
      ;; (edit path old new) or (edit path edits)
      :edit (path-fact "Edit" (literal path strings) (text (if (next more) (rest more) more)) opts)
      :shell (shell-fact (shell-command (rest call) strings))
      nil)))

(defn- code-facts [args opts]
  (let [code (arg args :code)
        strings (arg args :strings)]
    (when (string? code)
      (->> (tree-seq coll? seq (parse code))
           (filter seq?)
           (keep #(form-fact % strings opts))))))

;; ---- kmet's tools ----

(defn- new-texts
  "What an edit puts in the file. kmet also takes one edit without a list."
  [args]
  (let [edits (arg args :edits)
        edits (if (string? edits)
                (try ((requiring-resolve 'cheshire.core/parse-string) edits true) (catch Exception _ nil))
                edits)]
    (->> (conj (if (sequential? edits) (vec edits) []) args)
         (keep #(when (map? %) (arg % :newText :new-text)))
         (str/join "\n"))))

(defn facts
  "The facts of a tool call, for jit-context.rules/matches?. READ-TEXT? asks for
   the head of files that are read, which costs a file access."
  [{:keys [tool-name args cwd project-dir] :as opts}]
  (->> (case tool-name
         "read" [(path-fact "Read" (arg args :path) nil opts)]
         "write" [(path-fact "Write" (arg args :path) (str (arg args :content)) opts)]
         "edit" [(path-fact "Edit" (arg args :path) (new-texts args) opts)]
         "bash" [(shell-fact (arg args :command))]
         ("eval" "codemode") (code-facts args opts)
         nil)
       (keep identity)
       (mapv #(assoc % :cwd cwd :project-dir project-dir))))

(defn mutation-facts
  "What kmet says an eval call wrote, as Write facts. This includes paths that
   were computed; spit is not reported."
  [result {:keys [cwd project-dir] :as opts}]
  (->> (get-in result [:details :mutations])
       (keep (fn [{:keys [path content diff]}]
               (path-fact "Write" path (or content diff) opts)))
       (mapv #(assoc % :cwd cwd :project-dir project-dir))))
