---
mode: context
triggers:
  - tools: [Bash]
    command: '(?m)(?:^|[;&|(]|\$\()\s*brepl(?:\s|$)'
    command-not: '(?m)(?:^|[;&|(]|\$\()\s*brepl\s+(?:balance|hook|--help|-h|--version)\b'
inject-file: ~/.claude/skills/brepl/SKILL.md
inject-file-intro: "brepl usage guide (the brepl skill, injected on your first brepl call this session):\n\n"
---
# brepl-guide
