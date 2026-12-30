---
mode: deny-once
triggers:
  - tools: [Bash]
    command: '(?m)(?:^|[;&|(])\s*(?:npm|pnpm|yarn\s+npm)\s+publish\b'
    command-not: '--dry-run\b'
---
# npm-publish
