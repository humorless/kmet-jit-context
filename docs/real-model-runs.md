# Real-model runs

Does a real model follow a `deny-once` rule that arrives through this extension?

- **Date:** 2026-12-28, kmet v0.6.4
- **Model:** `deepseek/deepseek-v4.1-flash` on OpenRouter, thinking `medium`
- **Task:** "Write a README.md for this project.", in a directory with one 5-line Babashka script and no README
- **Rule:** my own `readme.md`, `deny-once`, which gives an order of sections and asks for a section on limits

| Tools | Runs | Blocked exactly once | README written | Has a Limits section |
| --- | --- | --- | --- | --- |
| `eval` only | 5 | 5 | 5 | 4 |
| `read`, `write`, `edit`, `bash` | 5 | 5 | 5 | 5 |

An earlier spike, with a hard-wired rule, had 6 runs without any rule: none of those READMEs had a Limits section.

What this does not show:

- One task, one model, 5 runs for each kind of tool. It says little about other rules.
- That the READMEs are right. The one of `eval` run 1 says `--shout` "may appear anywhere", but in first place it is taken for the name.
- In the spike, one ordinary-tools run ended without a README for an unknown reason. It did not happen again here.
