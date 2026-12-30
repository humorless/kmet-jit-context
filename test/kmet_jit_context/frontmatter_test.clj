(ns kmet-jit-context.frontmatter-test
  "Rules are read with kmet's YAML subset. clj-yaml says what they mean."
  (:require [babashka.fs :as fs]
            [clj-yaml.core :as yaml]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [jit-context.rules :as rules]))

(defn- as-clj-yaml? [frontmatter]
  (is (= (yaml/parse-string frontmatter) (rules/parse-frontmatter frontmatter))))

(deftest reads-the-examples-as-clj-yaml-does
  (doseq [f (fs/glob "examples" "*.md")]
    (testing (str f)
      (as-clj-yaml? (first (rules/split-frontmatter (slurp (str f))))))))

(deftest reads-every-field-as-clj-yaml-does
  (as-clj-yaml? (str/join "\n" ["id: my-rule"
                                "mode: guard            # context | deny-once | guard"
                                "triggers:"
                                "  - tools: [Bash]"
                                "    command: '(?m)(?:^|[;&|(]|\\$\\()\\s*brepl(?:\\s|$)'"
                                "    command-not: 'it''s'  # a comment: ''"
                                "  - tools: [Read, Edit,Write]"
                                "    globs: [\"**/*.clj\", '**/*.{edn,cljc}', \"a b/\\\"c\\\".md\", plain.md]"
                                "    content: '[abc]'"
                                "inject-file: ~/notes/sql.md"
                                "inject-file-intro: \"read this:\\n\\n\""
                                "check:"
                                "  port-open:"
                                "    port-from:"
                                "      - flag: '-p|--port'"
                                "      - file: .nrepl-port"
                                "      - value: 1667"])))

(deftest reads-tools-and-globs-that-are-not-in-brackets
  (as-clj-yaml? "triggers:\n  - tools: Edit\n    globs: '**/*.md'")
  (as-clj-yaml? "triggers:\n  - tools:\n      - Edit\n      - Write\n    globs:\n      - '**/*.md'")
  (as-clj-yaml? "triggers:\n  - tools: []"))

(defn- problem
  "Why FRONTMATTER is refused, or nil."
  [frontmatter]
  (try (rules/parse-frontmatter frontmatter) nil (catch Exception e (ex-message e))))

(deftest what-kmet-would-misread-is-refused
  (testing "a # after a doubled quote, taken for a comment"
    (is (problem "command: 'it''s # x'")))
  (testing "a string that goes on in the next line"
    (is (problem "content: 'a\n  b'")))
  (testing "a backslash that YAML does not know, dropped"
    (is (problem "content: \"next\\.jdbc\"")))
  (testing "a list that is not indented, taken for nothing"
    (is (problem "triggers:\n- tools: [Read]"))
    (is (problem "triggers:\n  - tools: [Read]\n    globs:\n    - '*.md'"))
    (is (problem "triggers:\n  - tools:\n    - Read")))
  (testing "but not these"
    (is (nil? (problem "content: 'next\\.jdbc' # it's\ncommand: \"a\\\\b \\\"c\\\"\"")))
    (is (nil? (problem "triggers:\n  - tools:\n      - Read\n    globs:\n      - '*.md'")))))

(deftest a-pattern-that-is-a-map-is-refused
  (fs/with-temp-dir [dir {}]
    (let [err (java.io.StringWriter.)]
      (spit (str dir "/colon.md") "---\nmode: context\ntriggers:\n  - tools: [Bash]\n    command: (?m)^x: y\n---\nx")
      (is (= [] (binding [*err* err] (rules/load-dir dir :user {}))))
      (is (str/includes? (str err) "command")))))

(deftest what-kmet-cannot-read-is-reported
  (fs/with-temp-dir [dir {}]
    (let [err (java.io.StringWriter.)]
      (spit (str dir "/inline.md") "---\nmode: context\ntriggers: [{tools: [Read]}]\n---\nx")
      (spit (str dir "/two-lines.md") "---\nmode: context\ntriggers:\n  - tools: [Read,\n      Edit]\n---\nx")
      (is (= [] (binding [*err* err] (rules/load-dir dir :user {}))))
      (is (str/includes? (str err) "inline.md"))
      (is (str/includes? (str err) "two-lines.md")))))
