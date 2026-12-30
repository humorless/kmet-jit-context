# kmet-jit-context

A [kmet](https://github.com/kmetia/kmet-agent) extension for just-in-time context: rules that reach the agent when they apply. A rule is a Markdown file that says when it fires: on a file path, on what a file contains, or on a shell command. The agent gets the text at that moment, and can be held back until it has read it, so you can keep such rules out of `AGENTS.md`.

It also works with kmet's `:eval-only true`, where the agent has a single tool and every file change is a piece of Clojure code.

```mermaid
flowchart LR
    A["Agent's tool call<br/>write, edit, bash, read, eval"] --> X{"Does a rule match?"}
    X -- "no" --> R["The call runs"]
    X -- "context" --> C["The call runs,<br/>rule text after its result"]
    X -- "deny-once, guard" --> D["The call does not run,<br/>the agent gets the rule text"]
    D -. "tries again" .-> A
```

## Rationale

kmet has no rules that load for certain files or commands. Its usual places for instructions each leave something to the agent:

| Place | When the agent gets the text | What can go wrong |
| --- | --- | --- |
| `AGENTS.md` | In every session, in full | It takes attention from the rules that matter now, and the agent has to remember it when the time comes |
| A skill | When the agent decides to load it, or you type `/skill:name`; until then it sees only the name and description | The agent has to notice that it applies |
| A rule here | When a tool call matches | It is only as good as the pattern you write; see [Limits](#limits) |

Keep a rule in `AGENTS.md` when it matters in every session, and use a skill for a longer way of working that no file or command gives away. If you need something the agent cannot get around, use a sandbox: these rules are reminders.

A rule can arrive in two ways, because holding a call back costs the agent a second try. When the agent can still fix things afterwards, the text follows the call's result (`context`). When it has to know before it acts, the call is held back first (`deny-once`).

## Example: a README that follows your outline

This rule holds back the first write to any `README.md`:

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

I tried a longer one, [`examples/writing-readme.md`](examples/writing-readme.md), with a real model: in 10 of 10 runs it was held back once and then wrote the README, and 9 had the section on limits the rule asks for. In an earlier round, none of 6 runs without a rule had one. That is one task and one small model; see [the runs](docs/real-model-runs.md).

## Install

Needs kmet on Babashka. I tested it with v0.6.4 only. The first line of kmet's screen names the runtime: `kmet (babashka)`.

1. Install the package:

   ```sh
   kmet install git:github.com/humorless/kmet-jit-context//src
   ```

2. Turn it on by adding its row to `~/.kmet/agent/patch.edn`:

   ```clojure
   {:rows [{:id :ext/jit-context :plugin :ext/jit-context}]}
   ```

   If the file already has `:rows`, add the inner map to them.

3. Make a directory for your rules, and put one there. This one is my own outline for a README; edit it to taste:

   ```sh
   mkdir -p ~/.kmet/agent/jit-rules
   curl -fsSL -o ~/.kmet/agent/jit-rules/writing-readme.md https://raw.githubusercontent.com/humorless/kmet-jit-context/main/examples/writing-readme.md
   ```

4. Start kmet again and type `/jit-context`. It lists `writing-readme`.

5. In a project you can experiment in, ask the agent to write a `README.md`. Its first attempt is held back and the next one goes through. `/jit-context` now marks the rule `fired`.

To undo it, take the row out again, then run `kmet remove git:github.com/humorless/kmet-jit-context//src`. Your rules stay where they are.

## Write a rule

A rule is one `.md` file: frontmatter that says when it fires, then the text the agent receives. Its id is the file name without `.md`, or `id:` in the frontmatter. Indent lists under their key, and put regular expressions in single quotes: the frontmatter is [a subset of YAML](#limits).

### Choose what happens when it fires

| `mode` | What happens |
| --- | --- |
| `context` | The call runs, and the rule text follows its result, once per session |
| `deny-once` | The first matching call does not run; the next one does |
| `guard` | The call does not run as long as the rule's check fails |

"Once" starts over after `/new`, after compaction, and when kmet restarts.

### Say which calls it is for

A rule fires when any of its `triggers` matches. Within one trigger, every field must match:

| Field | Matches |
| --- | --- |
| `tools` | Required. Any of `Read`, `Write`, `Edit`, `Bash`, with a capital letter. They cover kmet's tools of those names and the same calls inside `eval`; there, `slurp` counts as `Read`, `spit` as `Write`, and `p/shell`, `p/sh` and `p/process` as `Bash` |
| `globs` | The file's path, ignoring case: relative to the project for a file inside it, absolute for one outside |
| `content` | A regular expression, searched in the new text for `Write` and `Edit`, and in the first 8 KB of the file for `Read` |
| `command`, `command-not` | Regular expressions, searched in the shell command. `command-not` rules a command out |

This rule adds its text when the agent reads or changes Clojure code that uses `next.jdbc`:

```markdown
---
mode: context
triggers:
  - tools: [Read, Edit, Write]
    globs: ["**/*.clj"]
    content: 'next\.jdbc'
---
# next.jdbc

Pass values as parameters. Never build SQL with `str`.
```

### Hold a command back until a port answers

A `guard` rule needs a `check`. There is one, `port-open`, which tries a port on your own machine. This rule stops `brepl` while no nREPL is running:

```markdown
---
mode: guard
triggers:
  - tools: [Bash]
    command: '^brepl\b'
check:
  port-open:
    port-from:
      - flag: '-p|--port'
      - file: .nrepl-port
      - value: 1667
---
# Nothing answers on port {{port}}

Start nREPL first, then try again.
```

The first source that gives a port is used: the number after a flag in the command, a number in a file, or a fixed value.

### Use a file you already have as the text

With `inject-file: ~/notes/sql.md` in the frontmatter, the agent gets that file instead of the rule's own text, which is used when the file does not exist. A relative path starts at the rule's directory. `inject-file-intro` is put in front of the file's content.

### Choose where the rule applies

| Place | Applies to |
| --- | --- |
| `~/.kmet/agent/jit-rules/` | every project |
| `<project>/.kmet/jit-rules/` | that project |

`<project>` is the directory you started kmet in; the ones above it are not searched. When both places have a rule with the same id, the project's wins. To turn off some of your own rules in a project, list their ids in `<project>/.kmet/jit-context.edn`: `{:disable ["readme"]}`.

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

## Limits

- **Paths that code computes.** Inside `eval`, a path or command is seen before the call runs only when it is a string given directly to `write`, `edit`, `spit`, `read`, `slurp` or `bash`, not through `(fs/file "…")` or `->`. If `write` or `edit` gets a computed path, the rule comes after the write. If `spit` does, it never comes. In 170 of my own past `eval` calls, 223 of 231 file and shell calls had it written out.
- **Files written by shell commands**, such as `echo x > README.md`, do not match a file rule.
- **Rules from a cloned repository** put text in front of your agent, as its `AGENTS.md` does. They cannot run commands, and `inject-file` cannot reach outside the project.
- **A very slow regular expression** in a rule is stopped after 100 ms and counts as no match. `/jit-context` names the rule. One that repeats without reading any text, such as `(?:(?:){9999}){9999}`, cannot be stopped: your agent goes on, but a CPU core stays busy until it ends.
- **The frontmatter is a subset of YAML.** It is read with kmet's own parser, plus `[…]` on one line for `tools` and `globs`. Indent a list under its key, and put regular expressions in single quotes. A rule that cannot be read is skipped, and `/jit-context` gives the reason.
- **That parser is internal to kmet.** A new version may move it. kmet would then start without rules, and `/jit-context` would say so.

## Credits

The idea of just-in-time context comes from Lukas Domagala's talk [Just in Time Context for Agents](https://www.youtube.com/watch?v=_yd3ADQ0xCk). The rule engine started as the one in [jit-context](https://github.com/humorless/jit-context).

## Development

To run kmet with your checkout, link it instead of installing the package (step 1 of [Install](#install)). Your edits apply when kmet restarts; to undo it, delete the link.

```sh
mkdir -p ~/.kmet/agent/extensions
ln -s "$PWD/src" ~/.kmet/agent/extensions/jit-context
```

The tasks:

```sh
bb test     # unit tests; the first run downloads kmet's sources
bb e2e      # a real kmet against a fake model; needs tmux
bb lint     # clj-kondo and cljfmt
```

Changes are in [CHANGELOG.md](CHANGELOG.md), choices and their reasons in [docs/decisions.md](docs/decisions.md).

## License

[MIT](LICENSE)
