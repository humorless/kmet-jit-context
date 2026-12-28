(ns e2e.fake-llm
  "An OpenAI-compatible endpoint on localhost. For each user message it makes a
   scripted list of tool calls, one per request, and then says done. A call
   whose result starts with a rule is made once more, as a model would."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [org.httpkit.server :as http]))

(defn text-of [{:keys [content]}]
  (if (string? content) content (str/join (map :text content))))

(defn blocked? [text]
  (or (str/starts-with? text "# RULE") (str/starts-with? text "Nothing in this call ran.")))

(defn- turn
  "The last user message and the tool results after it."
  [messages]
  (let [[after before] (split-with #(not= "user" (:role %)) (reverse messages))]
    {:prompt (some-> (first before) text-of str/trim)
     :results (mapv text-of (filter #(= "tool" (:role %)) (reverse after)))}))

(defn- next-call [calls results]
  (loop [[call & more :as calls] calls, [result & results] results, retried? false]
    (cond
      (nil? result) call
      (and (blocked? result) (not retried?)) (recur calls results true)
      :else (recur more results false))))

(defn- answer [call]
  (let [chunk (fn [delta reason]
                (str "data: "
                     (json/generate-string {:id "x" :object "chat.completion.chunk" :model "fake"
                                            :choices [{:index 0 :delta delta :finish_reason reason}]})
                     "\n\n"))
        delta (if-let [[tool args] call]
                {:tool_calls [{:index 0 :id (str "call_" (random-uuid)) :type "function"
                               :function {:name tool :arguments (json/generate-string args)}}]}
                {:content "done"})]
    (str (chunk (assoc delta :role "assistant") nil)
         (chunk {} (if call "tool_calls" "stop"))
         "data: [DONE]\n\n")))

(defn start!
  "Serve on a free port. (SCRIPT prompt) gives the calls, as [tool args].
   ON-TURN gets {:prompt :results} of each request before it is answered.
   Returns {:port :stop}."
  [script on-turn]
  (let [server (http/run-server
                (fn [{:keys [body]}]
                  (let [{:keys [prompt results] :as t} (turn (:messages (json/parse-string (slurp body) true)))]
                    (on-turn t)
                    {:status 200
                     :headers {"content-type" "text/event-stream"}
                     :body (answer (next-call (script prompt) results))}))
                {:ip "127.0.0.1" :port 0 :legacy-return-value? false})]
    {:port (http/server-port server) :stop #(http/server-stop! server)}))
