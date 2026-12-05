# Contributing to mc-ai-mcp

Thanks for helping! This project uses the **Developer Certificate of Origin (DCO)** — every commit must be signed off:

```bash
git commit -s -m "feat: ..."
```

## Ground rules

1. No secrets in code, logs, journals, or commits — gitleaks runs pre-commit and in CI, and GitHub push protection is enabled.
2. Keep both layers' tests green:
   ```bash
   npm test
   bash ./gradlew build --no-daemon
   ```
3. Bulk-building rule: new adapters/features must not encourage per-block `set_block` loops for large builds.
4. Apache-2.0 SPDX headers on new source files; no Minecraft game assets.

## PR checklist

- [ ] Tests added/updated and passing (paste command + summary)
- [ ] `git commit -s` sign-off on every commit
- [ ] No secrets: `gitleaks detect --no-banner` clean
- [ ] Docs updated (README EN/TH, runbook) when behavior changes

Open an issue first for larger design changes. Be kind — see `CODE_OF_CONDUCT.md`.
