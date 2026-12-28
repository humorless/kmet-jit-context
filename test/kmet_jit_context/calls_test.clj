(ns kmet-jit-context.calls-test
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is]]
            [kmet-jit-context.calls :as calls]))

(defn- facts [tool args]
  (mapv (fn [fact]
          (into {} (filter (comp some? val)) (select-keys fact [:tool :path :text :command])))
        (calls/facts {:tool-name tool :args args :cwd "/w" :project-dir "/w"})))

(defn- in-eval [code] (facts "eval" {:code code}))

(deftest ordinary-tools
  (is (= [{:tool "Write" :path "/w/a.md" :text "x"}] (facts "write" {"path" "a.md" "content" "x"})))
  (is (= [{:tool "Write" :path "/b.md" :text "x"}] (facts "write" {:path "/b.md" :content "x"})))
  (is (= [{:tool "Edit" :path "/w/a.md" :text "n1\nn2"}]
         (facts "edit" {:path "a.md" :edits [{:oldText "o1" :newText "n1"} {:old-text "o2" :new-text "n2"}]})
         (facts "edit" {:path "a.md" :edits "[{\"oldText\":\"o1\",\"newText\":\"n1\"},{\"oldText\":\"o2\",\"newText\":\"n2\"}]"})))
  (is (= [{:tool "Bash" :command "ls"}] (facts "bash" {:command "ls"})))
  (is (= [{:tool "Read" :path "/w/a.md"}] (facts "read" {:path "a.md"})))
  (is (= [] (facts "grep" {:path "a.md"}))))

(deftest paths-are-absolute-and-normal
  (is (= "/w/a.md" (:path (first (facts "write" {:path "./docs/../a.md" :content "x"})))))
  (is (= (str (fs/path (fs/home) "a.md")) (:path (first (facts "write" {:path "~/a.md" :content "x"}))))))

(deftest an-edit-without-a-list
  (is (= [{:tool "Edit" :path "/w/a.md" :text "n"}]
         (facts "edit" {:path "a.md" :oldText "o" :newText "n"})
         (facts "edit" {:path "a.md" :old-text "o" :new-text "n"}))))

(deftest every-fact-knows-where-it-is
  (is (= [{:cwd "/w/sub" :project-dir "/w"}]
         (map #(select-keys % [:cwd :project-dir])
              (calls/facts {:tool-name "eval" :args {:code "(bash \"ls\")"} :cwd "/w/sub" :project-dir "/w"})))))

(deftest calls-inside-eval
  (are [code expected] (= expected (in-eval code))
    "(write \"a.md\" (str \"x\" \"y\"))"
    [{:tool "Write" :path "/w/a.md" :text "x\ny"}]
    "(spit \"a.md\" \"x\")"
    [{:tool "Write" :path "/w/a.md" :text "x"}]
    "(core/edit \"a.md\" \"old\" \"new\")"
    [{:tool "Edit" :path "/w/a.md" :text "new"}]
    "(edit \"a.md\" [{:old-text \"o\" :new-text \"n\"}])"
    [{:tool "Edit" :path "/w/a.md" :text "o\nn"}]
    "(slurp \"a.md\")"
    [{:tool "Read" :path "/w/a.md"}]
    "(bash \"brepl x\")"
    [{:tool "Bash" :command "brepl x"}]
    "(p/shell {:dir \"/z\"} \"brepl\" \"x\")"
    [{:tool "Bash" :command "brepl x"}]
    "@(p/process [\"brepl\" \"x\"])"
    [{:tool "Bash" :command "brepl x"}]
    "(write \"b.md\" (read \"a.md\"))"
    [{:tool "Write" :path "/w/b.md" :text "a.md"} {:tool "Read" :path "/w/a.md"}]
    "(spit (str \"a\" \".md\") \"x\")" []
    "(bash (str \"brepl \" x))" []
    "(p/sh cmd \"x\")" []
    "(tools/call \"write\" {:path \"a.md\"})" []
    "(write \"a.md\"" []))

(deftest reader-syntax-does-not-hide-calls
  (is (= [{:tool "Write" :path "/w/a.md" :text "x"}]
         (in-eval "(map #(inc %) @y) ::a/b #?(:clj 1) #foo/bar {} (write \"a.md\" \"x\")"))))

(deftest named-strings
  (is (= [{:tool "Write" :path "/w/a.md" :text "body"}]
         (facts "eval" {"code" "(write ($ \"p\") ($ \"c\"))" "strings" {"p" "a.md" "c" "body"}})
         (facts "codemode" {:code "(write ($ \"p\") ($ \"c\"))" :strings {:p "a.md" :c "body"}}))))

(deftest odd-arguments-give-no-facts
  (are [tool args] (= [] (facts tool args))
    "eval" {}
    "eval" {:code 1}
    "eval" {:code "(write) (bash) (edit) (p/sh)"}
    "write" {:path 1 :content "x"}
    "write" nil
    "bash" {}))

(deftest reads-the-head-of-a-file-when-asked
  (let [file (str (fs/create-temp-file))
        text (fn [read-text? tool args]
               (:text (first (calls/facts {:tool-name tool :args args :cwd "/w" :project-dir "/w"
                                           :read-text? read-text?}))))]
    (spit file (str/join (repeat 9000 "a")))
    (is (= 8192 (count (text true "read" {:path file}))))
    (is (= 8192 (count (text true "eval" {:code (pr-str (list 'slurp file))}))))
    (is (nil? (text false "read" {:path file})))
    (is (nil? (text true "read" {:path "/no/such/file"})))
    (fs/delete file)))

(deftest mutations-become-writes
  (let [where {:cwd "/w" :project-dir "/w"}]
    (is (= [{:tool "Write" :path "/w/a.md" :text "x" :cwd "/w" :project-dir "/w"}
            {:tool "Write" :path "/b.md" :text "+y" :cwd "/w" :project-dir "/w"}]
           (calls/mutation-facts {:details {:mutations [{:path "a.md" :content "x"}
                                                        {:path "/b.md" :diff "+y"}]}}
                                 where)))
    (is (= [] (calls/mutation-facts {:content "done"} where)))))
