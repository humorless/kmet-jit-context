---
mode: guard
triggers:
  - tools: [Bash]
    command: '(?m)(?:^|[;&|(])\s*(?:(?:npx|pnpm|yarn)\s+)?cypress\s+(?:run|open)\b'
  - tools: [Bash]
    command: '(?m)(?:^|[;&|(])\s*(?:npm|pnpm|yarn)\s+(?:run\s+)?(?:test:)?e2e\b'
check:
  port-open:
    port-from:
      - value: 3000
---
# dev-server-down
