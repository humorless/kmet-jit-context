(ns kmet-jit-context.regex-limit-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [jit-context.rules :as rules]))

(def ^:private runaway #"(a|aa)+\1b")
(def ^:private long-text (str/join (repeat 80 "a")))

(defn- timed-find
  "[what timed-find returns, what it reports]"
  [re s]
  (let [err (java.io.StringWriter.)]
    [(binding [*err* err] (rules/timed-find re s "rule.md")) (str err)]))

(defn- cpu-ms []
  (.toMillis (.get (.totalCpuDuration (.info (java.lang.ProcessHandle/current))))))

(deftest a-match-in-time-is-re-find
  (is (= [["-p 1667" "1667"] ""] (timed-find #"-p (\d+)" "brepl -p 1667")))
  (is (= [nil ""] (timed-find #"nope" "brepl -p 1667"))))

(deftest a-runaway-match-counts-as-none-and-stops
  (let [start (System/currentTimeMillis)
        [found report] (timed-find runaway long-text)]
    (is (nil? found))
    (is (< (- (System/currentTimeMillis) start) 1000))
    (is (str/includes? report "timed out after 100 ms in rule.md"))
    (let [before (cpu-ms)]
      (Thread/sleep 1000)
      (is (< (- (cpu-ms) before) 500) "nothing goes on using the CPU"))))

(deftest a-match-that-fails-counts-as-none
  (let [[found report] (timed-find #"(a|b)*c" (str/join (repeat 200000 "a")))]
    (is (nil? found))
    (is (str/includes? report "rule.md"))))
