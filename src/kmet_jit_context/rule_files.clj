(ns kmet-jit-context.rule-files
  "Where kmet's rules live. The engine looks for project rules in .claude, so
   it is asked for the user's rules only, and the project's are added here from
   .kmet, where kmet keeps a project's other settings."
  (:require [babashka.fs :as fs]))

(defn project-rules-dir [project-dir]
  (str (fs/path project-dir ".kmet" "jit-rules")))

(defn load-rules
  "The user's rules and the project's, sorted by id. The project's rule wins
   when both have the same id, and its config can disable the user's."
  [{:keys [load-rules load-dir read-config drop-disabled]} {:keys [agent-dir home project-dir]}]
  (let [opts {:config-dir agent-dir :home home}
        config (read-config (fs/path project-dir ".kmet" "jit-context.edn"))
        user (drop-disabled (load-rules opts) config #{:user})
        project (load-dir (project-rules-dir project-dir) :project (assoc opts :project-dir project-dir))]
    (->> (concat user project)
         (reduce (fn [by-id rule] (assoc by-id (:id rule) rule)) {})
         vals
         (sort-by :id)
         vec)))
