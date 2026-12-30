<!-- markdownlint-configure-file {"MD024": {"siblings_only": true}} -->

# Changelog

What changed for people who use this extension. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). The reasons are in [docs/decisions.md](docs/decisions.md).

There are no numbered versions yet: `kmet install` gives you the current `main`.

## [Unreleased]

### Added

- First version, 2026-12-28: rules in the modes `context`, `deny-once` and `guard`, for kmet's tools and for the calls inside `eval`, and `/jit-context` to list them.
- An example rule, [`examples/writing-readme.md`](examples/writing-readme.md).

### Changed

- **Breaking, 2026-12-29:** a project's rules are read from `<project>/.kmet/jit-rules/` instead of `<project>/.claude/jit-rules/`, and its config from `<project>/.kmet/jit-context.edn`. Move the files; the old place is no longer read, and nothing warns you.
- **Breaking, 2026-12-30:** the frontmatter is read with kmet's own YAML parser, which knows less of YAML. A list has to be indented under its key, a quoted value has to end on its line, and `[…]` works on one line for `tools` and `globs` only. `/jit-context` names the rules it cannot read.
- The rule engine runs as ordinary extension code. It no longer depends on a way of loading that kmet does not support.

### Fixed

- A slow regular expression no longer goes on using a CPU core after its 100 ms. The exception is one that repeats without reading any text; it is skipped until it ends.
- A regular expression that overflows the stack is named in `/jit-context` with its rule file, and counts as no match.
