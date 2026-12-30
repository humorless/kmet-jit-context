(ns kmet-jit-context.real-rules-test
  "Rules in use, from jit-context and my own directory, against sample calls."
  (:require [babashka.fs :as fs]
            [clj-yaml.core :as yaml]
            [clojure.test :refer [deftest is testing]]
            [jit-context.rules :as rules]
            [kmet-jit-context.calls :as calls]))

(def ^:private dirs ["test/fixtures/rules" "examples"])
(def ^:private real-rules (mapcat #(rules/load-dir % :user {:config-dir "/none" :home "/none"}) dirs))

(def ^:private diagram "```mermaid\nflowchart LR\n```")

(defn- write [path content] ["write" {:path path :content content}])
(defn- edit [path text] ["edit" {:path path :edits [{:oldText "a" :newText text}]}])
(defn- bash [command] ["bash" {:command command}])
(defn- ev [form] ["eval" {:code (pr-str form)}])

(defn- fired [dir [tool args]]
  (let [facts (calls/facts {:tool-name tool :args args :cwd dir :project-dir dir :read-text? true})]
    (set (map :id (filter (fn [rule] (some #(rules/matches? rule %) facts)) real-rules)))))

(def ^:private cases
  [[(write "README.md" "x") #{"writing-readme"}]
   [(write "sub/readme.md" "x") #{"writing-readme"}]
   [(write "README.txt" "x") #{}]
   [(write "README.md" diagram) #{"mermaid" "writing-readme"}]
   [(edit "docs/decisions.md" "x") #{"decisions"}]
   [(write "decisions.md" "x") #{}]
   [(ev '(spit "docs/decisions.md" "x")) #{"decisions"}]
   [(write "a.mmd" "x") #{"mermaid"}]
   [(write "a.md" diagram) #{"mermaid"}]
   [(write "a.md" "x") #{}]
   [(ev '(write "a.md" ($ "body"))) #{}]
   [(ev (list 'write "a.md" diagram)) #{"mermaid"}]
   [["read" {:path "zod.ts"}] #{"zod"}]
   [["read" {:path "plain.ts"}] #{}]
   [(ev '(slurp "zod.ts")) #{"zod"}]
   [(write "b.tsx" "const z = require('zod')") #{"zod"}]
   [(write "b.vue" "import x from \"zod/v4\"") #{"zod"}]
   [(write "b.py" "import \"zod\"") #{}]
   [(write "b.ts" "import \"zodiac\"") #{}]
   [(bash "brepl -e 1") #{"brepl-guide" "nrepl-down"}]
   [(bash "cd x && brepl <<'EOF'\n1\nEOF") #{"brepl-guide" "nrepl-down"}]
   [(bash "x=$(brepl 1)") #{"brepl-guide" "nrepl-down"}]
   [(bash "brepl balance a.clj") #{}]
   [(bash "which brepl") #{}]
   [(ev '(bash "brepl -p 7888 1")) #{"brepl-guide" "nrepl-down"}]
   [(ev '(p/shell "brepl" "-e" "1")) #{"brepl-guide" "nrepl-down"}]
   [(bash "npm publish") #{"npm-publish"}]
   [(bash "npm run build && pnpm publish --access public") #{"npm-publish"}]
   [(bash "yarn npm publish") #{"npm-publish"}]
   [(bash "npm publish --dry-run") #{}]
   [(bash "npm view publish") #{}]
   [(bash "npx cypress run") #{"dev-server-down"}]
   [(bash "npm run test:e2e") #{"dev-server-down"}]
   [(bash "pnpm e2e") #{"dev-server-down"}]
   [(bash "npm test") #{}]])

(deftest they-mean-what-clj-yaml-says
  (doseq [f (mapcat #(fs/glob % "*.md") dirs)
          :let [frontmatter (first (rules/split-frontmatter (slurp (str f))))]]
    (testing (str f)
      (is (= (yaml/parse-string frontmatter) (rules/parse-frontmatter frontmatter))))))

(deftest they-fire-on-their-calls-only
  (fs/with-temp-dir [dir {}]
    (spit (str dir "/zod.ts") "import { z } from \"zod\";\n")
    (spit (str dir "/plain.ts") "const zod = 1;\n")
    (doseq [[call ids] cases]
      (testing (pr-str call)
        (is (= ids (fired (str dir) call)))))))

(deftest the-first-port-source-wins
  (fs/with-temp-dir [dir {}]
    (let [rule (first (filter #(= "nrepl-down" (:id %)) real-rules))
          port #(get-in (rules/run-check rule {:tool "Bash" :command % :cwd (str dir)}) [:vars "port"])]
      (is (= "1667" (port "brepl x")))
      (spit (str dir "/.nrepl-port") "59997\n")
      (is (= "59997" (port "brepl x")))
      (is (= "59998" (port "brepl --port 59998 x"))))))
