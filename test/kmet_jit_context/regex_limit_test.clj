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
      (is (< (- (cpu-ms) before) 500) "nothing goes on using the CPU")))
  ;; last, because this one does go on: it never reads the text, so the
  ;; deadline cannot stop it
  (let [stuck (re-pattern "(?:(?:(?:){1000}){1000}){1000}x")
        timed #(let [start (System/currentTimeMillis)]
                 [(timed-find stuck "aaaa") (- (System/currentTimeMillis) start)])
        [[found report] ms] (timed)
        [[found-again report-again] ms-again] (timed)]
    (is (= [nil nil] [found found-again]))
    (is (< ms 1000) "the caller gets away")
    (is (str/includes? report "rule.md"))
    (is (< ms-again 50) "it is not started a second time")
    (is (str/includes? report-again "rule.md"))
    (Thread/sleep 5000)
    (is (> (second (timed)) 100) "it is tried again once it has ended")))

(deftest a-match-that-fails-counts-as-none
  (let [[found report] (timed-find #"(a|b)*c" (str/join (repeat 200000 "a")))]
    (is (nil? found))
    (is (str/includes? report "rule.md"))))
