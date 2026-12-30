---
mode: guard
triggers:
  - tools: [Bash]
    command: '(?m)(?:^|[;&|(]|\$\()\s*brepl(?:\s|$)'
    command-not: '(?m)(?:^|[;&|(]|\$\()\s*brepl\s+(?:balance|hook|--help|-h|--version)\b'
check:
  port-open:
    port-from:
      - flag: '-p|--port'
      - file: .nrepl-port
      - value: 1667
---
# nrepl-down
