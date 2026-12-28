(ns kmet-jit-context.decide
  "Picks the rules that fire, in the order jit-context's own hook uses.
   ENGINE is jit-context.rules as {:matches? :run-check :render}, and RECORD
   says what this session has seen: {:delivered? id->bool, :claim! ids->the
   ids that were not delivered before}. A rule that throws is reported on
   *err* and left out, so it cannot silence the others."
  (:require [clojure.string :as str]))

(def ^:private separator "\n---\n\n")

(defn- join [rules]
  (when (seq rules)
    (str/join separator (map :text rules))))

(defn- attempt
  "(f), or nil when it throws because of RULE."
  [rule f]
  (try
    (f)
    (catch Exception e
      (binding [*out* *err*]
        (println (str "error in rule " (:id rule) ": " (or (ex-message e) (class e)))))
      nil)))

(defn- with-text [{:keys [render]} rule vars]
  (attempt rule #(assoc rule :text (render rule vars))))

(defn- matches-any? [{:keys [matches?]} rule facts]
  (attempt rule #(some (partial matches? rule) facts)))

(defn- failed-check
  "RULE with its text, when its check fails for one of the FACTS it matches."
  [{:keys [matches? run-check] :as engine} rule facts]
  (when-let [{:keys [vars]}
             (attempt rule (fn []
                             (some #(when (matches? rule %)
                                      (let [check (run-check rule %)]
                                        (when-not (:ok? check) check)))
                                   facts)))]
    (with-text engine rule vars)))

(defn- undelivered [engine rules facts {:keys [delivered?]}]
  (->> rules
       (remove #(= :guard (:mode %)))
       (remove (comp delivered? :id))
       (filterv #(matches-any? engine % facts))))

(defn- deliver!
  "The joined text of RULES. Text is built before a rule is claimed, so a rule
   without one is tried again on the next call."
  [engine rules {:keys [claim!]}]
  (when-let [rules (seq (keep #(with-text engine % {}) rules))]
    (let [claimed (claim! (mapv :id rules))]
      (join (filter (comp claimed :id) rules)))))

(defn before
  "What to do with a call that has not run: {:block text}, {:append text} or
   nil."
  [engine rules facts record]
  (if-let [failing (seq (keep #(failed-check engine % facts)
                              (filter #(= :guard (:mode %)) rules)))]
    {:block (join failing)}
    (let [hits (undelivered engine rules facts record)
          {denies true others false} (group-by #(= :deny-once (:mode %)) hits)]
      (if-let [text (deliver! engine denies record)]
        {:block text}
        (some->> (deliver! engine others record) (hash-map :append))))))

(defn after
  "The text to add once a call has run and turned out to write FACTS, or nil."
  [engine rules facts record]
  (deliver! engine (undelivered engine rules facts record) record))

(defn append-text
  "RESULT with TEXT at the end of what the model will read: the reason when
   another hook stopped the call, else the content, a string or a list of
   blocks."
  [result text]
  (if (:block result)
    (update result :reason #(str (or % "Tool execution was blocked") "\n\n" text))
    (update result :content
            (fn [content]
              (if (sequential? content)
                (conj (vec content) {:type :text :text text})
                (str content "\n\n" text))))))
