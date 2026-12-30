---
mode: context
triggers:
  - tools: [Read, Edit, Write, MultiEdit]
    globs: ["**/*.{ts,tsx,mts,cts,js,jsx,mjs,cjs,vue,svelte}"]
    content: '(?:from|import|require\()\s*[''"]zod(?:/[^''"]*)?[''"]'
---
# zod
