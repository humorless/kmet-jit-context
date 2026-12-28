# kmet-jit-context: design

## Intent

Rules in `~/.claude/jit-rules/` reach Claude Code at the moment they apply. The same person also uses kmet, which has no such mechanism: it only loads `AGENTS.md` and `CLAUDE.md`, in full, for every session. This extension makes the same rule files work in kmet, including its eval-only mode.

## Goals

- A rule file written for [jit-context](https://github.com/humorless/jit-context) works in kmet unchanged.
- It works with `:eval-only true` and with kmet's ordinary tools.
- `deny-once` and `guard` rules arrive before the action whenever the action can be read from the call.
- A bug in the extension never blocks work, nor keeps kmet from starting.

## Non-goals

- Claude Code's own path rules (`~/.claude/rules/`). Write a jit rule instead.
- Bundled rules. The user brings their own.
- Finding file writes inside shell commands, such as `echo x > README.md`. jit-context does not do this either.
- Security. An agent can get around every rule here; a rule is a reminder, not a sandbox.
- Jolt. The manifest declares `[:sci]`, as in kmet-skill-patch.

## Anti-goals

- A second engine that drifts from jit-context.
- False alarms that teach the agent to ignore blocks.

## Approaches

| Approach | For | Against |
| --- | --- | --- |
| **A. Copy `rules.clj` unchanged, write an adapter** (chosen) | Rules behave the same in both; no extra process | Must be copied again after an engine change; a runaway regex keeps its thread in a long-lived process |
| B. Run `jit_context.bb` for each call | Reuses state and log too | About 50 ms per call; needs `bb` and a jit-context install |
| C. A kmet-specific engine | Free to change | Two engines that drift, while jit-context still changes often |

Chosen by the user on 2026-12-28.

## What the user sees

Rules come from two directories. The closer one wins when ids are equal, as in jit-context:

| Layer | Rules | Config |
| --- | --- | --- |
| user | `<agent dir>/jit-rules/` | `<agent dir>/jit-context.edn` |
| project | `<project>/.claude/jit-rules/` | `<project>/.claude/jit-context.edn` |

`<agent dir>` is `~/.kmet/agent` unless kmet was told otherwise. The project directory stays `.claude` because the engine fixes it, and because one set of project rules then serves both agents. To share the user's rules: `ln -s ~/.claude/jit-rules ~/.kmet/agent/jit-rules`. This needs a fix in jit-context first, see [The engine copy](#the-engine-copy).

What each mode does:

| Mode | In kmet |
| --- | --- |
| `guard`, check fails | The call does not run; the result is the rule text. Every time. |
| `deny-once` | The same, but only the first time in a session |
| `context` | The call runs, and the rule text is added to the end of its result, once per session |

When an `eval` or `codemode` call is blocked, the text starts with `Nothing in this call ran.`, because one call can hold many steps.

`/jit-context` lists each loaded rule with its layer, mode, file and whether it has fired in this session, then every message from the engine about a file it skipped, then the directories it looked in.

## Parts

| File | Does | Needs kmet |
| --- | --- | --- |
| `src/jit_context/rules.clj` | The engine, an unchanged copy, loaded outside the extension's own context | no |
| `src/kmet_jit_context/calls.clj` | Turns one kmet tool call into jit-context facts | no |
| `src/kmet_jit_context/decide.clj` | Picks the rules that fire, given facts and what was delivered | no |
| `src/kmet_jit_context/core.clj` | Hook, session record, command | yes |

### The engine copy

`vendor.edn` at the repository root records the jit-context commit and the SHA-256 of `rules.clj`. `bb vendor` copies the file from a sibling `../jit-context` checkout and rewrites `vendor.edn`; it refuses when that file has uncommitted changes. A unit test compares the hash, so an edit to the copy fails. An engine change is made in jit-context first.

One change is needed there before the first copy. `load-dir` finds no rules, and says nothing, when `jit-rules` is itself a symlink, because `fs/glob` does not enter a symlinked root. Resolve the directory with `fs/real-path` first, and add a test. Seen on 2026-12-28: 0 files through the link, 5 through its real path. Until then, linking the files one by one works.

The engine takes the user directory as `:config-dir`; pass the agent directory. Pass no `:bundled-dir`.

**Loading it.** An extension namespace cannot require the engine: kmet's extension context has no `future` and does not offer `clj-yaml`, and `kmet.app.yaml` does not read lists such as `[Edit, Write]`. Load it into the Babashka that runs kmet instead, from `:apply`:

```clojure
((requiring-resolve 'clojure.core/load-file)
 (str (:extension-dir api) "/jit_context/rules.clj"))
```

and reach its functions with `requiring-resolve`. Tried on kmet v0.6.4: the user's five rules loaded and matched, and the check, the regex limit and capturing `*err*` worked. kmet does not document this route and may close it. If loading fails, the extension starts without rules and `/jit-context` shows the error: kmet refuses to start when an extension throws in `:apply`.

`calls.clj` and `decide.clj` are ordinary extension namespaces. `decide.clj` receives the engine's functions as arguments, so it can be tested without kmet.

### From a call to facts

A fact is what `rules/matches?` takes: `:tool :path :text :command :cwd :project-dir`. One kmet call gives zero or more facts.

| kmet tool | Fact |
| --- | --- |
| `read` | `Read`, with the first 8 KB of the file as `:text` when some rule needs it |
| `write` | `Write`, `:text` is the content |
| `edit` | `Edit`, `:text` is the new texts of all edits (`newText`, `new-text`, or `edits` as a JSON string) |
| `bash` | `Bash` |
| `eval`, `codemode` | one fact for each call found in the source, see below |
| anything else | none |

Arguments may have string or keyword keys. Paths are made absolute against the session's cwd before matching.

For `eval` and `codemode`, parse `code` with `edamame.core` (kmet shares it with extensions) and walk all forms:

| Call | Fact |
| --- | --- |
| `read`, `core/read`, `slurp` | `Read` |
| `write`, `core/write`, `spit` | `Write` |
| `edit`, `core/edit` | `Edit` |
| `bash`, `core/bash`, `p/sh`, `p/shell`, `p/process` | `Bash` |
| `tools/call`, `tools/call!` with a literal name, `tools/read` and the like | as the ordinary tool; kmet also runs the hook for these inner calls, so skip them here |

- The path or command must be a string, or `($ "name")` with that name in the call's `strings`. Several string arguments to `p/sh` are joined with spaces. Otherwise the call gives no fact.
- `:text` is every string literal inside the content arguments, joined with newlines. Models often write `(write "a.md" (str "…" "…"))`.
- Quoted forms and `comment` are not skipped. A false alarm there costs one retry.
- Source that does not parse gives no facts. The evaluation will fail by itself.

In 170 past `eval` calls on the user's machine, 167 parsed, and 223 of 231 file and shell calls had a literal path or command.

### Deciding

The same order as jit-context's `pre-tool-use`, over all facts of the call together:

1. Guard rules whose check fails: block with their texts. Nothing is recorded.
2. Else, matching `deny-once` rules not yet delivered: record them and block with their texts. Matching `context` rules wait for the retry.
3. Else, record the matching `context` rules, run the call, and add their texts to the result, whether it succeeded or not.

Texts are joined with `\n---\n\n`, and are built before anything is recorded, so a failure leaves a rule undelivered.

After the call has run, look at `(get-in result [:details :mutations])`, which kmet fills for `write` and `edit` inside `eval`. Each entry has `:path` and `:content` or `:diff`. Treat each as a `Write` fact and add the texts of matching `context` and `deny-once` rules not yet delivered. This catches computed paths; computed paths given to `spit` stay invisible.

### The session record

An atom in memory: `{session-id #{rule-id}}`. Recording is one `swap-vals!`, so of several parallel calls exactly one delivers a rule.

- The session comes from `kmet.app.extensions.core/get-session`, read on each call. With no session, one shared key is used.
- `/new` needs no handling: it has another id. Going back to an old session in the same process finds its old record, and its context still holds the rules.
- `:session-compact` drops the record of that session.
- Restarting kmet or `/reload` empties the record, so a rule may arrive a second time. That is harmless.

### When something goes wrong

- An exception before the call runs: let the call through. After it ran: return its result unchanged. `next` itself is never wrapped, and never called twice. kmet turns a throwing hook into a failed call, so this matters.
- The engine reports skipped files and slow regexes on `*err*`, which would draw over the TUI. Bind `*err*` to a writer around engine calls and keep the last messages for `/jit-context`.
- A regex that runs past 100 ms counts as no match, but its thread goes on until it ends. Accepted, and named in the README.

Rules are read again on each call, so an edited rule applies at once. For the user's five rules this took about 3 ms, so there is no cache.

## Differences from Claude Code to put in the README

- `inject-file: ~/.claude/…` means the agent directory, as the engine reads it. So `brepl-guide` uses its short built-in text unless `~/.kmet/agent/skills/brepl/SKILL.md` exists.
- `MultiEdit` never occurs; rules that list it still work.
- One session record covers every agent that shares the session.
- Project rules are looked up in the directory kmet runs in, not in a parent.

## Testing

- **Unit** (`bb test`): `calls` and `decide` without kmet; the engine hash.
- **End to end** (`bb e2e`), a real kmet with a fake model, grown from `bb spike`, which it replaces:
  - each row of the spike's table, with two expected changes: `(bash "echo new > README.md")` now gives nothing, and reading README.md while writing another file no longer raises a false alarm
  - `guard` with a closed and an open port, from `(bash "brepl …")`
  - `context`: the text is in the result once, and not on the second call
  - two rules in one `eval`
  - a broken rule file: the others still work, and `/jit-context` names it
  - an engine file that does not load: kmet starts, tools work, and `/jit-context` shows the error
  - `jit-rules` as a symlink to a directory
  - in the TUI: `/new` and compaction bring a rule back
- **Real model**, by hand before release: the README task from the spike, 5 runs in eval-only and 5 with ordinary tools. One earlier ordinary-tools run ended without a README for an unknown reason, so watch for that and keep the session files.

## Policy

None: no value here is a business decision someone else would change. The rules themselves are the user's data.

## Left to the builder

Names inside the namespaces, the exact layout of `/jit-context`, and how the end-to-end tests are organised.
