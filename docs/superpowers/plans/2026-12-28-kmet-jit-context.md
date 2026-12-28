# kmet-jit-context Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A kmet extension that delivers jit-context rule files at the moment they apply, in eval-only mode and with ordinary tools.

**Architecture:** `rules.clj` from jit-context is copied unchanged and loaded into the Babashka under kmet. `calls.clj` turns a kmet tool call into the facts that engine expects, `decide.clj` picks the rules that fire, and `core.clj` holds the hook, the session record and the `/jit-context` command.

**Tech Stack:** Babashka, kmet v0.6.4 (`:sci` extension), edamame, clojure.test, http-kit (fake model), tmux (TUI tests).

**Spec:** `docs/superpowers/specs/2026-12-28-kmet-jit-context-design.md`

## Global Constraints

- `src/jit_context/rules.clj` is never edited here; change it in jit-context and run `bb vendor`.
- User rules: `<agent dir>/jit-rules/` and `<agent dir>/jit-context.edn`. Project rules: `<project>/.claude/jit-rules/` and `<project>/.claude/jit-context.edn`. No bundled rules.
- A bug in the extension never blocks a call and never keeps kmet from starting. `next` is never wrapped in a `try` and never called twice.
- The manifest declares `:loader [:sci]`.
- Read the user's `~/.kmet` and `~/.claude` only. Tests run with their own `KMET_CODING_AGENT_DIR`.
- Lint must pass with no errors or warnings: `bb lint`, and `markdownlint-cli2 --config ~/.claude/markdownlint-cli2.jsonc <file.md>` for changed Markdown.
- A deviation from the spec gets an entry in `docs/decisions.md`.
- Commit locally as the steps say. Do not push, and do not install into `~/.kmet`.
- Policy: none, as the spec says.

## Review Focus

1. A tool result whose `:content` is a vector of blocks, not a string: the rule becomes one more text block and the blocks survive (Task 5).
2. Code with reader syntax such as `#(…)`, `@x`, `::a/b`, `#?(…)` and unknown tags: calls around it are still found (Task 3).
3. An unreadable or odd argument, such as a number as path or missing `code`: no fact, no exception (Task 3).
4. A rule whose `inject-file` cannot be read: the call goes through and the rule stays undelivered (Tasks 4 and 5).
5. The tool itself fails: its error result comes back with the `context` rule added, still marked as an error (Task 5).

## Files

| File | Responsibility |
| --- | --- |
| `src/extension.edn` | Manifest, exists |
| `src/jit_context/rules.clj`, `vendor.edn` | Engine copy and where it came from |
| `src/kmet_jit_context/calls.clj` | kmet call → facts |
| `src/kmet_jit_context/decide.clj` | facts + rules → block, append or nothing |
| `src/kmet_jit_context/core.clj` | Hook, session record, command; replaces the spike |
| `test/vendor.clj` | The `bb vendor` task |
| `test/kmet_jit_context/*_test.clj` | Unit tests |
| `test/e2e/fake_llm.clj`, `test/e2e/run.clj` | End-to-end tests; replace `test/e2e/spike.clj` |

---

### Task 1: Follow a symlinked rules directory (in `../jit-context`)

**Files:**

- Modify: `~/repo/jit-context/scripts/jit_context/rules.clj` (`load-dir`)
- Modify: `~/repo/jit-context/CHANGELOG.md` (under `[Unreleased]`)
- Test: `~/repo/jit-context/tests/test_jit_context.bb`

**Interfaces:**

- Produces: a commit whose `rules.clj` loads rules through a symlinked `jit-rules`. Task 2 copies it.

- [ ] **Step 1: Branch from `main`**

The repository is on `update-plugin-description`, which is one commit ahead of `main` and unrelated. Check that `git status --short` is empty, then run `git switch -c fix-symlinked-jit-rules main`.

- [ ] **Step 2: Write the failing test**, using the file's own `write-rule!` and `run-hook-env`

```clojure
(deftest symlinked-rules-dir-is-followed
  (let [real (str (fs/create-temp-dir {:prefix "jit-real"}))
        cfg (str (fs/create-temp-dir {:prefix "jit-cfg-link"}))]
    (write-rule! real "linked"
                 "---\nmode: context\ntriggers:\n  - tools: [Write]\n    globs: [\"**/*.txt\"]\n---\nLINKED RULE\n")
    (fs/create-sym-link (fs/path cfg "jit-rules") real)
    (is (str/includes?
         (str (:additionalContext
               (run-hook-env {"CLAUDE_CONFIG_DIR" cfg}
                             {:hook_event_name "PreToolUse" :session_id "test-linked-dir" :cwd "/tmp"
                              :tool_name "Write" :tool_input {:file_path "/p/x.txt" :content "x"}})))
         "LINKED RULE"))))
```

- [ ] **Step 3: Run `bb test`.** Expected: only `symlinked-rules-dir-is-followed` fails.
- [ ] **Step 4: In `load-dir`, glob `(fs/real-path dir)` instead of `dir`.** The `fs/directory?` check stays in front, so a missing directory or a dangling link still gives no rules.
- [ ] **Step 5: Run `bb test` and `bb lint`.** Expected: 0 failures, no lint findings.
- [ ] **Step 6: Add to `CHANGELOG.md` under `[Unreleased]`**

```markdown
### Fixed

- A `jit-rules` directory that is itself a symlink no longer loads zero rules in silence.
```

- [ ] **Step 7: Lint the changelog and commit** the three files: `Follow a symlinked jit-rules directory`.

### Task 2: Vendor the engine

**Files:**

- Create: `src/jit_context/rules.clj`, `vendor.edn`, `test/vendor.clj`, `test/kmet_jit_context/vendor_test.clj`, `LICENSE`
- Modify: `bb.edn`

**Interfaces:**

- Consumes: the Task 1 commit in `../jit-context`.
- Produces: `vendor.edn` = `{:repo "https://github.com/humorless/jit-context" :commit "<full sha>" :sha256 "<hex>"}`; `(vendor/sha256 path) → hex string`; tasks `bb vendor` and `bb test`.

- [ ] **Step 1: Commit what exists** (design, plan, decisions, spike), so later diffs are readable: `Design and spike`.
- [ ] **Step 2: Write the failing test**

```clojure
(deftest the-engine-is-an-unchanged-copy
  (is (= (:sha256 (edn/read-string (slurp "vendor.edn")))
         (vendor/sha256 "src/jit_context/rules.clj"))))
```

- [ ] **Step 3: Add `bb test`** to `bb.edn`, in the shape `../kmet-skill-patch/bb.edn` uses: `run-tests` over all unit test namespaces, exit 1 on any failure or error. Run it. Expected: it fails because `vendor` does not exist.
- [ ] **Step 4: Implement `vendor/-main`** (no arguments). It throws `"uncommitted changes in ../jit-context/scripts/jit_context/rules.clj"` when `git status --porcelain` lists that file, otherwise copies it and writes `vendor.edn` with the last commit that touched it (`git log -1 --format=%H -- <file>`). Add the `vendor` task.
- [ ] **Step 5: Run `bb vendor`, then `bb test`.** Expected: 1 test, 0 failures. Add a space to the copy, see the test fail, and run `bb vendor` again.
- [ ] **Step 6: Copy `LICENSE`** from `../kmet-skill-patch` after checking that jit-context has the same license; if not, stop and ask.
- [ ] **Step 7: Run `bb lint` and commit:** `Vendor the jit-context rule engine`.

### Task 3: From a kmet call to facts

**Files:**

- Create: `src/kmet_jit_context/calls.clj`
- Test: `test/kmet_jit_context/calls_test.clj`

**Interfaces:**

- Produces:
  - `(calls/facts {:keys [tool-name args cwd project-dir read-text?]}) → [fact …]`. A fact is `{:tool :path :text :command :cwd :project-dir}`, with keys that do not apply absent or nil. `:path` is an absolute string.
  - `(calls/mutation-facts result {:keys [cwd project-dir]}) → [fact …]`, one `"Write"` fact per entry of `(get-in result [:details :mutations])`, `:text` from `:content` or `:diff`.

- [ ] **Step 1: Write the failing tests.** `facts` below is a helper with `:cwd "/w"` and `:project-dir "/w"` that keeps only `:tool :path :text :command` and drops nils; `in-eval` calls it with `"eval"` and `{:code s}`.

```clojure
(deftest ordinary-tools
  (is (= [{:tool "Write" :path "/w/a.md" :text "x"}] (facts "write" {"path" "a.md" "content" "x"})))
  (is (= [{:tool "Write" :path "/b.md" :text "x"}] (facts "write" {:path "/b.md" :content "x"})))
  (is (= [{:tool "Edit" :path "/w/a.md" :text "n1\nn2"}]
         (facts "edit" {:path "a.md" :edits [{:oldText "o1" :newText "n1"} {:old-text "o2" :new-text "n2"}]})
         (facts "edit" {:path "a.md" :edits "[{\"oldText\":\"o1\",\"newText\":\"n1\"},{\"oldText\":\"o2\",\"newText\":\"n2\"}]"})))
  (is (= [{:tool "Bash" :command "ls"}] (facts "bash" {:command "ls"})))
  (is (= [{:tool "Read" :path "/w/a.md"}] (facts "read" {:path "a.md"})))
  (is (= [] (facts "grep" {:path "a.md"}))))

(deftest calls-inside-eval
  (are [code expected] (= expected (in-eval code))
    "(write \"a.md\" (str \"x\" \"y\"))"  [{:tool "Write" :path "/w/a.md" :text "x\ny"}]
    "(spit \"a.md\" \"x\")"               [{:tool "Write" :path "/w/a.md" :text "x"}]
    "(core/edit \"a.md\" \"old\" \"new\")" [{:tool "Edit" :path "/w/a.md" :text "new"}]
    "(slurp \"a.md\")"                    [{:tool "Read" :path "/w/a.md"}]
    "(bash \"brepl x\")"                  [{:tool "Bash" :command "brepl x"}]
    "(p/shell {:dir \"/z\"} \"brepl\" \"x\")" [{:tool "Bash" :command "brepl x"}]
    "@(p/process [\"brepl\" \"x\"])"      [{:tool "Bash" :command "brepl x"}]
    "(write \"b.md\" (read \"a.md\"))"    [{:tool "Write" :path "/w/b.md" :text "a.md"} {:tool "Read" :path "/w/a.md"}]
    "(spit (str \"a\" \".md\") \"x\")"    []
    "(tools/call \"write\" {:path \"a.md\"})" []
    "(write \"a.md\""                     []))

(deftest reader-syntax-does-not-hide-calls
  (is (= [{:tool "Write" :path "/w/a.md" :text "x"}]
         (in-eval "(map #(inc %) @y) ::a/b #?(:clj 1) #foo/bar {} (write \"a.md\" \"x\")"))))

(deftest named-strings
  (is (= [{:tool "Write" :path "/w/a.md" :text "body"}]
         (facts "eval" {"code" "(write ($ \"p\") ($ \"c\"))" "strings" {"p" "a.md" "c" "body"}})
         (facts "codemode" {:code "(write ($ \"p\") ($ \"c\"))" :strings {:p "a.md" :c "body"}}))))

(deftest odd-arguments-give-no-facts
  (are [tool args] (= [] (facts tool args))
    "eval" {} "eval" {:code 1} "write" {:path 1 :content "x"} "write" nil "bash" {}))
```

  Two more tests use a temporary file of 9000 `a` characters: with `:read-text? true` the `Read` fact has 8192 characters of `:text`, for the `read` tool and for `(slurp …)`; with false it has none. One test covers `mutation-facts` with a `:content` entry, a `:diff` entry, and a result without `:details` (`[]`).

- [ ] **Step 2: Run `bb test`.** Expected: the new namespace fails to load.
- [ ] **Step 3: Implement `calls.clj`.** Parse with

  ```clojure
  (e/parse-string-all code {:all true :read-cond :allow :features #{:clj :bb}
                            :auto-resolve (fn [a] (if (= :current a) 'user a))
                            :readers (fn [_] identity)})
  ```

  and walk with `tree-seq coll? seq`; a parse failure gives `[]`. Which symbols count is the spec's table under "From a call to facts". Decisions the tests do not show:

  - Shell calls: join the string arguments and the strings in vector arguments; skip maps. The first of them must be a literal, else no fact.
  - `edit` with three or more arguments: `:text` comes from the third. Otherwise: every string literal after the path, old texts included.
  - The text of `($ "name")` is that string's value, not its name.

- [ ] **Step 4: Run `bb test` and `bb lint`.** Expected: 0 failures, no findings.
- [ ] **Step 5: Commit:** `Read facts from kmet tool calls`.

### Task 4: Decide which rules fire

**Files:**

- Create: `src/kmet_jit_context/decide.clj`
- Test: `test/kmet_jit_context/decide_test.clj`

**Interfaces:**

- Consumes: facts from Task 3; rules from `jit-context.rules/load-rules`.
- Produces, where `engine` is `{:matches? (fn [rule fact]) :run-check (fn [rule fact] {:ok? :vars}) :render (fn [rule vars] string)}` and `record` is `{:delivered? (fn [id]) :claim! (fn [ids] newly-claimed-id-set)}`:
  - `(decide/before engine rules facts record) → nil | {:block text} | {:append text}`
  - `(decide/after engine rules facts record) → nil | text`

- [ ] **Step 1: Write the failing tests** with the real engine (`jit-context.rules` loads directly under `bb test`) and rule files in a temporary directory. Name and assert:

| Test | Assertion |
| --- | --- |
| `failing-guard-blocks-every-time` | `{:block …}` twice, `{{port}}` filled in, nothing claimed |
| `passing-guard-is-silent` | with a `ServerSocket` open on the port: `nil` |
| `guard-goes-before-deny-once` | only the guard text; the `deny-once` rule is not claimed |
| `deny-once-blocks-once` | `{:block …}`, then `nil` |
| `context-waits-for-the-retry` | both match: first `{:block deny-text}`, then `{:append context-text}`, then `nil` |
| `several-facts-one-delivery` | two facts that match one rule: its text once |
| `two-rules-are-joined` | `(= (str a "\n---\n\n" b) text)`, ordered by id |
| `after-adds-context-and-deny-once` | both texts, guard ignored; the second call gives `nil` |
| `failed-render-claims-nothing` | `:render` throws: `before` throws, the record is empty |
| `lost-claim-is-silent` | `:claim!` returns `#{}`: `nil` |

- [ ] **Step 2: Run `bb test`.** Expected: the new namespace fails to load.
- [ ] **Step 3: Implement both functions.** The order is the spec's "Deciding". A rule matches when any fact does. A guard is checked against each fact it matches, and the first failure counts. Render every candidate before `:claim!`, and join only the ones it returns.
- [ ] **Step 4: Run `bb test` and `bb lint`.** Expected: 0 failures, no findings.
- [ ] **Step 5: Commit:** `Decide which rules fire`.

### Task 5: Hook it into kmet

**Files:**

- Replace: `src/kmet_jit_context/core.clj`
- Create: `test/e2e/fake_llm.clj`, `test/e2e/run.clj`, rule fixtures in `test/fixtures/rules/`
- Delete: `test/e2e/spike.clj`, `test/fixtures/readme-rule.md`
- Modify: `bb.edn` (`e2e` replaces `spike`)

**Interfaces:**

- Consumes: `calls/facts`, `calls/mutation-facts`, `decide/before`, `decide/after`.
- Produces: `plugin` named `:ext/jit-context`; `bb e2e [kmet command]`; `fake_llm` able to answer with a scripted list of tool calls, repeating one when its result starts with a rule marker or `Nothing in this call ran.`

- [ ] **Step 1: Write the failing end-to-end cases** (`kmet --print`), starting from the spike's server and setup. Record what the model receives and the file's content at that time.

| Case | Expected |
| --- | --- |
| `write` and `edit` tools; eval `write`, `edit`, `spit`, literal path | rule before the write; README written after the retry |
| eval `write`, computed path | rule after the write |
| eval `spit`, computed path; eval `(bash "echo new > README.md")` | no rule |
| eval reads README.md and writes `notes.md` | no rule |
| a blocked eval | result starts with `Nothing in this call ran.`; a blocked `write` tool's does not |
| `guard`, eval `(bash "brepl -p N x")`, port closed / open | blocked on both tries / runs |
| `context` rule, two matching calls | text in the first result only, after the tool's own output |
| `context` rule, the tool fails | error text and rule text both there |
| two `deny-once` rules in one eval | both texts in one block |
| one broken rule file beside a good one | the good one works |
| `jit-rules` a symlink to a directory | the rule works |
| `inject-file` that is a directory, or not readable | the call goes through |
| `rules.clj` replaced by `(` in a copy of `src` | kmet answers and the write happens |

- [ ] **Step 2: Run `bb e2e`.** Expected: most cases fail against the spike extension.
- [ ] **Step 3: Implement `core.clj`.**
  - Load the engine in `:apply` as the spec shows, inside a `try`; keep the error and register the hook only when it loaded. The command is registered either way.
  - Session: `(kmet.app.extensions.core/get-session)` on each call; key `(:id session)` or `::none`; cwd `(:cwd session)` or `user.dir`. The project directory is the cwd.
  - Record: one atom `{session-key #{rule-id}}`, claimed with one `swap-vals!`. `:session-compact` drops the current session's key.
  - Hook: `before` in a `try` that yields `nil` on any `Throwable`; then `(next op)` outside any `try`; then `after` and the append in a `try` that yields the untouched result.
  - Append: a string `:content` gets `"\n\n"` and the text; a sequential one gets `{:type :text :text text}` at the end. Put this in `decide/append-text` `(result, text) → result`, with a unit test for both shapes and for `:is-error true` surviving.
  - `read-text?` is true when some rule has a trigger with `"Read"` and `:content`.
  - Bind `*err*` to a `StringWriter` around every engine call, and keep the last 20 distinct lines.
- [ ] **Step 4: Run `bb test`, `bb e2e` and `bb lint`.** Expected: all pass. If `*err*` or the engine behaves differently under kmet than here, record it in `docs/decisions.md`.
- [ ] **Step 5: Commit:** `Deliver jit-context rules in kmet`.

### Task 6: `/jit-context`, `/new` and compaction in the TUI

**Files:**

- Modify: `src/kmet_jit_context/core.clj`, `test/e2e/run.clj`

**Interfaces:**

- Consumes: `plugin` and the fake model from Task 5; the tmux helpers in `../kmet-skill-patch/test/e2e/run.clj` (copy them, with their own tmux socket name `kmet-jit-context-e2e`).
- Produces: the `/jit-context` command, shown with `(ext/ui-chat-info api "jit-context" text)`.

- [ ] **Step 1: Write the failing TUI cases**, each run in eval-only mode:
  - `/jit-context` shows each rule's id, layer, mode and file; `fired` only on the one that fired; the name of a broken rule file; both directories looked in.
  - With the broken engine from Task 5, it shows `The rule engine did not load:` and the error.
  - A `deny-once` rule fires, stays silent on a second write, and fires again after `/new`.
  - The same after `/compact`. The fake model must answer the summary request; wait until the screen or the requests show that compaction ended.
- [ ] **Step 2: Run `bb e2e`.** Expected: the command cases fail. The `/new` and `/compact` cases may already pass; if so, check that they fail with the `:session-compact` handler removed.
- [ ] **Step 3: Implement the report.** It loads the rules afresh, so messages about broken files are current.
- [ ] **Step 4: Run `bb test`, `bb e2e` and `bb lint`.** Expected: all pass, and `tmux -L kmet-jit-context-e2e ls` finds no server.
- [ ] **Step 5: Commit:** `Add /jit-context and test session resets`.

### Task 7: README and real-model check

**Files:**

- Create: `README.md`, `docs/real-model-runs.md`
- Modify: `docs/decisions.md`

- [ ] **Step 1: Run the README task from the spike with the real model**, 5 times eval-only and 5 times with ordinary tools: installed kmet, its own agent directory with `auth.edn` symlinked, and `~/.claude/jit-rules` linked as `jit-rules`. Keep the session files. For each run record: blocked or not, README written or not, and anything odd. If a run ends without a README, read its session file and state the cause, or that it is unknown.
- [ ] **Step 2: Write the results** to `docs/real-model-runs.md`: model, date, counts, limits.
- [ ] **Step 3: Write `README.md`** following `~/.claude/jit-rules/readme.md`. It must contain: both install routes (`kmet install git:github.com/humorless/kmet-jit-context//src` and a symlink to `src`), the `patch.edn` row, sharing rules with `ln -s ~/.claude/jit-rules ~/.kmet/agent/jit-rules`, `/jit-context` as the check, how to undo it, every line of the spec's "Differences from Claude Code", the calls it cannot see (computed `spit` paths, writes inside shell commands), the runaway regex thread, and that kmet does not document the way the engine is loaded. The GitHub route only works once the repository is published; say so in the hand-over, not in the README.
- [ ] **Step 4: Run the symlink install steps** in a fresh agent directory, exactly as the README gives them. Expected: `/jit-context` lists the user's five rules.
- [ ] **Step 5: Run every check once more:** `bb test`, `bb e2e`, `bb lint`, and markdownlint on each Markdown file. Expected: all pass.
- [ ] **Step 6: Commit:** `README and real-model results`.
