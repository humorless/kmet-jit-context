# Decisions

## 2026-12-28 — Port jit-context as a kmet extension, matching eval by its source text

Superseded by: 2026-12-28 — Parse eval source into calls, and share the engine unchanged

Before: jit-context runs only as a Claude Code hook. In kmet's eval-only mode every file change happens inside one `eval` call, and it was not known what a hook could still stop.

Decision: build on `ext/on-tool`. For `write` and `edit`, match the path. For `eval`, search the source text before it runs, and when that misses, add the rule to the result if the result lists a matching file.

Reason: a spike on the installed kmet v0.6.4, with one hard-wired README.md rule.

With a fake model (`bb spike`), when the rule reached the model:

| How README.md is written | Rule arrives |
| --- | --- |
| `write` or `edit` tool | before the write |
| `eval` with `write`, `edit`, `spit` or `bash`, path spelled out | before the write |
| `eval` with `write`, path built up | after the write |
| `eval` with `spit`, path built up | never |
| `eval` that reads README.md and writes another file | false alarm, one retry |

With `deepseek/deepseek-v4.1-flash` and the real README rule, asked to write a README for a one-file project:

| Mode | Runs | Held back once | README written |
| --- | --- | --- | --- |
| eval-only | 5 | 5 | 5 |
| direct tools | 5 | 5 | 4 |

- One direct run ended with no README and no output, after the block and one `bash` call. The cause is unknown: `--print` saved no session. It did not happen in 4 more runs.
- All 9 finished READMEs had a Limits section; none of the 6 written without the extension did.

Not tested: the TUI, `/new`, compaction, several rules, `guard` mode.

## 2026-12-28 — Parse eval source into calls, and share the engine unchanged

Superseded by, for loading it into the Babashka under kmet: 2026-12-30 — Read rules with kmet's YAML parser, as ordinary extension code

Superseded by, for the shared engine: 2026-12-29 — Keep our own rule engine, and stop a slow regex at its deadline

Before: the spike searched `eval` source for `README.md` next to a writing function.
Decision: parse the source and turn each file or shell call in it into the facts jit-context's engine takes. Copy `rules.clj` from jit-context unchanged, and load it into the Babashka under kmet, not as an extension namespace.
Reason: command rules are anchored to the start of a command, so they miss `(bash "brepl …")` in raw source, and the search raised false alarms. Of 170 past `eval` calls, 167 parsed, and 223 of 231 file and shell calls had a literal path or command. The engine needs `clj-yaml` and `future`, which kmet v0.6.4 does not give extensions; loaded underneath, the user's five rules matched. The cost is relying on a route kmet does not document. Design: docs/superpowers/specs/2026-12-28-kmet-jit-context-design.md.

## 2026-12-28 — Resolve edamame and cheshire when they are used

Superseded by, for cheshire: 2026-12-30 — Read rules with kmet's YAML parser, as ordinary extension code

Before: the design says kmet shares `edamame.core` with extensions, so `calls.clj` could require it.
Decision: `calls.clj` reaches edamame and cheshire with `requiring-resolve` at the time of use, as the engine is reached.
Reason: on kmet v0.6.4 the extension did not load with those requires ("no source for namespace kmet.app.extensions.libs"), and kmet then does not start. The late lookup works under kmet and plain Babashka alike. clj-kondo does not check those two calls; the end-to-end tests do.

## 2026-12-28 — A rule that fails is left out by itself

Before: the design lets a call through when anything throws before it runs, so one rule with an unreadable `inject-file` silenced every other rule for that call. It also adds a rule's text to `:content`, and reads new text only from `edits`.
Decision: catch failures per rule and name the rule in `/jit-context`. When another hook stops the call, add the text to its `:reason`. Read a top-level `newText` too.
Reason: a review reproduced all three on kmet v0.6.4: the good rule never arrived; kmet shows only the reason of a stopped call, so a `context` rule was marked as fired but not seen; and kmet accepts an edit without a list, which got past `content` rules.

## 2026-12-29 — Project rules live in .kmet, not .claude

Before: project rules came from `<project>/.claude/jit-rules/`, because the engine fixes that path and one set then served kmet and Claude Code.
Decision: read `<project>/.kmet/jit-rules/` and `<project>/.kmet/jit-context.edn` instead. `.claude` is no longer read. The engine stays an unchanged copy: `rule_files.clj` asks it for the user's rules, then adds the project's itself.
Reason: the two agents need different rules, and kmet keeps a project's settings, skills and extensions in `.kmet/`. The cost is using two private functions of the engine, `read-config` and `drop-disabled`; the copy is pinned by its hash, and the unit tests call both.

## 2026-12-29 — Keep our own rule engine, and stop a slow regex at its deadline

Before: `rules.clj` was an unchanged copy of jit-context's, checked by hash and refreshed with `bb vendor`. It ran each rule regex in a `future` and stopped waiting after 100 ms.
Decision: edit `rules.clj` here, and remove `bb vendor`, `vendor.edn` and the hash test. Match against a `CharSequence` that throws once the 100 ms have passed. It runs in a daemon thread that the caller leaves after 200 ms, and a regex is not started again while its thread still runs. A match that overflows the stack is reported and counts as none too.
Reason: jit-context 0.5.0 is a TypeScript mod for Claude Code, so there is nothing left to copy. The `future` was made for a hook process that exits after each call; kmet stays open, and in a test a runaway match used 1006 ms of CPU in the second after its time limit. kmet's `spawn` alone would not help, because Java's regexes ignore an interrupt. The thread is there because a security review found regexes that never read the text, so never meet the deadline: without it, `(?:(?:(?:){1000}){1000}){1000}x` in a cloned project's rule held the caller for 3.2 s. The cost is a slower match: about 4 ms instead of 0.2 ms for 100 KB of text. The engine is still loaded into the Babashka under kmet, for `clj-yaml`.

## 2026-12-30 — Read rules with kmet's YAML parser, as ordinary extension code

Before: `rules.clj` needed `clj-yaml`, so it was loaded into the Babashka under kmet with `load-file`. JSON came from `cheshire` the same way.
Decision: require `rules.clj` like any other namespace, read YAML with `kmet.app.yaml` and JSON with `kmet.net.json`. Split `[…]` in `tools` and `globs` ourselves. Refuse frontmatter that kmet's parser would misread without a word. Look the YAML parser up at run time, so that kmet still starts if it is gone.
Reason: [kmet's maintainer](https://github.com/kmetia/kmet-agent/issues/35) says the old way "only works accidentally", and that `kmet.app.yaml` is internal but can be required. The alternative is a YAML library in `deps.edn`: YAMLStar 0.1.28 is about 15,000 lines and does not find its own parser inside kmet v0.6.4. A comparison with `clj-yaml` found four silent misreadings: a `#` after `''`, a quoted value over two lines, an unknown backslash in double quotes, and a list in line with its key, which would have made a rule without `globs` match every file. The unit tests take kmet v0.6.4 as a dependency and compare with `clj-yaml`.
