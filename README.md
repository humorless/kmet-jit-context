# kmet-jit-context

Rules that reach the agent when they apply, for [kmet](https://github.com/kmetia/kmet-agent). A rule is a Markdown file that says when it fires: on a file path, on what a file contains, or on a shell command. The agent gets the text at that moment, and can be held back until it has read it, so you can keep such rules out of `AGENTS.md`.

It reads the same rule files as [jit-context](https://github.com/humorless/jit-context) for Claude Code, so one set serves both agents. It also works with kmet's `:eval-only true`, where the agent has a single tool and every file change is a piece of Clojure code.

```mermaid
flowchart LR
    A["Agent's tool call<br/>write, edit, bash, read, eval"] --> X{"Does a rule match?"}
    X -- "no" --> R["The call runs"]
    X -- "context" --> C["The call runs,<br/>rule text after its result"]
    X -- "deny-once, guard" --> D["The call does not run,<br/>the agent gets the rule text"]
    D -. "tries again" .-> A
```

## Why not put it all in AGENTS.md

kmet loads `AGENTS.md` and `CLAUDE.md` in full, for every session. A rule for one kind of file is then there in every session, and the agent still has to remember it when the time comes. jit-context's README has [the longer argument](https://github.com/humorless/jit-context#why) and measurements for Claude Code.

Keep a rule in `AGENTS.md` when it matters in every session. If you need something the agent cannot get around, use a sandbox: these rules are reminders.

## Example

This rule holds back the first write to any `README.md`. Save it as `~/.kmet/agent/jit-rules/readme.md`:

```markdown
---
mode: deny-once
triggers:
  - tools: [Edit, Write]
    globs: ["**/README.md"]
---
# Before writing a README

Include a section on limits. Never invent the author's motives: ask, or leave them out.
```

The agent's first `(write "README.md" …)` does not run. It gets this instead, and then writes the file with the rule in mind:

```text
Nothing in this call ran.

# Before writing a README

Include a section on limits. …
```

I tried a longer rule like this with a real model: in 10 of 10 runs it was held back once and then wrote the README, and 9 had the section the rule asks for. That is one task and one small model; see [the runs](docs/real-model-runs.md).

## Install

Needs kmet on Babashka. I tested it with v0.6.4 only. The first line of kmet's screen names the runtime: `kmet (babashka)`.

1. Install the package:

   ```sh
   kmet install git:github.com/humorless/kmet-jit-context//src
   ```

   Or, from a checkout, so that your edits apply after a restart:

   ```sh
   mkdir -p ~/.kmet/agent/extensions
   ln -s "$PWD/src" ~/.kmet/agent/extensions/jit-context
   ```

2. Turn it on by adding its row to `~/.kmet/agent/patch.edn`:

   ```clojure
   {:rows [{:id :ext/jit-context :plugin :ext/jit-context}]}
   ```

   If the file already has `:rows`, add the inner map to them.

3. Add a rule, such as the one above. If you already have rules for Claude Code, share them:

   ```sh
   ln -s ~/.claude/jit-rules ~/.kmet/agent/jit-rules
   ```

4. Start kmet again and type `/jit-context`. It lists your rules.

To undo it, take the row out again, then run `kmet remove git:github.com/humorless/kmet-jit-context//src` or delete the `extensions/jit-context` link. Your rules stay where they are.

## Write a rule

The frontmatter is described in [jit-context's README](https://github.com/humorless/jit-context#writing-a-rule), with [examples to copy](https://github.com/humorless/jit-context/tree/main/examples). In kmet the modes do this:

| Mode | What happens |
| --- | --- |
| `context` | The call runs, and the rule text follows its result, once per session |
| `deny-once` | The first matching call does not run; the next one does |
| `guard` | The call does not run as long as the rule's check fails |

"Once" starts over after `/new`, after compaction, and when kmet restarts.

Rules live in two places. The project's rule wins when both have the same id:

| Place | Applies to |
| --- | --- |
| `~/.kmet/agent/jit-rules/` | every project |
| `<project>/.claude/jit-rules/` | that project, in kmet and Claude Code |

An edited rule applies from the next tool call.

## See which rules loaded

`/jit-context` shows each rule, and `fired` when this session has had it. A rule file with a mistake is skipped, and named here with the reason:

```text
Rules
  decisions  user  deny-once  /Users/me/.kmet/agent/jit-rules/decisions.md
  readme  user  deny-once  fired  /Users/me/.kmet/agent/jit-rules/readme.md

Messages
  jit-context: skipped /Users/me/.kmet/agent/jit-rules/old.md: unknown mode: nope
```

This is the only place that reports problems. If the extension itself fails, your tool calls go through as if it were not there.

## Differences from the Claude Code version

- `inject-file: ~/.claude/…` means kmet's agent directory, `~/.kmet/agent/…`. Without a file there, the rule's own text is used.
- kmet has no `MultiEdit`. Rules that list it still work.
- Subagents that share a session share its record, so a rule reaches only the first of them.
- Project rules are looked up in the directory you started kmet in, not in one above it.
- There is no log file and no bundled rule.

## Limits

- **Paths that code computes.** Inside `eval`, a path or command is seen before the call runs only when it is a string given directly to `write`, `edit`, `spit`, `read`, `slurp` or `bash`, not through `(fs/file "…")` or `->`. If `write` or `edit` gets a computed path, the rule comes after the write. If `spit` does, it never comes. In 170 of my own past `eval` calls, 223 of 231 file and shell calls had it written out.
- **Files written by shell commands**, such as `echo x > README.md`, do not match a file rule.
- **Rules from a cloned repository** put text in front of your agent, as its `AGENTS.md` does. They cannot run commands.
- **A very slow regular expression** in a rule counts as no match after 100 ms, but goes on using a CPU core until it ends or you quit kmet.
- **Loading depends on a detail of kmet.** The rule engine needs libraries that kmet does not give to extensions, so it is loaded into the Babashka underneath. kmet does not document this, and a new version may close it. kmet would then start without rules, and `/jit-context` would say so.

## Credits

The idea of just-in-time context comes from Lukas Domagala's talk [Just in Time Context for Agents](https://www.youtube.com/watch?v=_yd3ADQ0xCk). The rule engine is an unchanged copy of the one in [jit-context](https://github.com/humorless/jit-context).

## Development

```sh
bb test     # unit tests
bb e2e      # a real kmet against a fake model; needs tmux
bb lint     # clj-kondo and cljfmt
bb vendor   # copy the rule engine from ../jit-context
```

Do not edit `src/jit_context/rules.clj` here: a test compares its hash. Choices and their reasons are in [docs/decisions.md](docs/decisions.md).

## License

[MIT](LICENSE)
