(ns kmet-jit-context.decide
  "Picks the rules that fire, in the order jit-context's own hook uses.
   ENGINE is jit-context.rules as {:matches? :run-check :render}, and RECORD
   says what this session has seen: {:delivered? id->bool, :claim! ids->the
   ids that were not delivered before}."
  (:require [clojure.string :as str]))

(def ^:private separator "\n---\n\n")

(defn- join [rules]
  (when (seq rules)
    (str/join separator (map :text rules))))

(defn- failed-check
  "RULE with its text, when its check fails for one of the FACTS it matches."
  [{:keys [matches? run-check render]} rule facts]
  (some (fn [fact]
          (when (matches? rule fact)
            (let [{:keys [ok? vars]} (run-check rule fact)]
              (when-not ok? (assoc rule :text (render rule vars))))))
        facts))

(defn- undelivered [{:keys [matches?]} rules facts {:keys [delivered?]}]
  (->> rules
       (remove #(= :guard (:mode %)))
       (remove (comp delivered? :id))
       (filterv (fn [rule] (some #(matches? rule %) facts)))))

(defn- deliver!
  "The joined text of RULES. All text is built before anything is claimed, so
   a failure leaves the rules for the next call."
  [{:keys [render]} rules {:keys [claim!]}]
  (when-let [rules (seq (mapv #(assoc % :text (render % {})) rules))]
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
          denies (filter #(= :deny-once (:mode %)) hits)]
      (if (seq denies)
        (some->> (deliver! engine denies record) (hash-map :block))
        (some->> (deliver! engine hits record) (hash-map :append))))))

(defn after
  "The text to add once a call has run and turned out to write FACTS, or nil."
  [engine rules facts record]
  (deliver! engine (undelivered engine rules facts record) record))

(defn append-text
  "RESULT with TEXT at the end of its content, a string or a list of blocks."
  [result text]
  (update result :content
          (fn [content]
            (if (sequential? content)
              (conj (vec content) {:type :text :text text})
              (str content "\n\n" text)))))
