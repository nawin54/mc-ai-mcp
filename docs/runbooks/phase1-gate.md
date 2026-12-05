# Phase 1 Exit Gate Runbook (mc-ai-mcp)

Environment: Windows 10 + Git Bash; Java 21 Temurin; Node 24; Docker 29.6; local Gradle dist `.tools/gradle-8.10.2` (gitignored; CI uses committed wrapper via `bash ./gradlew`).
Runtime artifacts live in `.gate/` (gitignored). Gate tokens below are throwaway local values.

## A. Broker (MCP server)

```bash
npm ci
(cd mcp-server && npx tsc -p tsconfig.json)   # dist/
( MCP_PORT=8876 MCP_AUTH_TOKENS=gate-token \
  ADAPTER_TOKENS='{"paper-1":"gate-adapter-token"}' \
  nohup node mcp-server/dist/server.js > .gate/broker.log 2>&1 & )
curl -s http://127.0.0.1:8876/health   # {"ok":true}
```

Note: port 8765 is taken by the user's token-monitor service — the gate uses **8876**.

## B. Paper 1.21.1 (Fill v3 API; legacy v2 is sunset)

```bash
cd .gate/paper
URL=$(curl -s "https://fill.papermc.io/v3/projects/paper/versions/1.21.1/builds?channel=STABLE" \
  | python -c "import sys,json;print(json.load(sys.stdin)[0]['downloads']['server:default']['url'])")
curl -fsSL -o paper.jar "$URL"        # build 133, sha256 checked against API
printf 'eula=true\n' > eula.txt
printf 'online-mode=false\nmotd=mc-ai-gate\nview-distance=4\nspawn-protection=0\n' > server.properties
```

## C. Plugin jar (shadow/fat — Jackson+core bundled)

```bash
./.tools/gradle-8.10.2/bin/gradle :java:platform-paper:shadowJar
cp java/platform-paper/build/libs/platform-paper-all.jar .gate/paper/plugins/
( MC_AI_CONNECTOR_URL=ws://127.0.0.1:8876/adapter \
  MC_AI_ADAPTER_TOKEN=gate-adapter-token MC_AI_ADAPTER_ID=paper-1 \
  nohup java -Xms1G -Xmx2G -jar paper.jar nogui > latest.log 2>&1 & )
# expect: "Done (…)" and "[mc-ai-mcp] mc-ai-mcp adapter connected as paper-1"
```

## D. House build via MCP

```bash
npx tsx testdata/e2e/house.plan.ts 8876 gate-token
# expect ok:true, heightmap_lines=32, nonzero_columns>=21, template saved, session_end
```

## E. TPS soak (10 min)

```bash
npx tsx .gate/soak.plan.ts 8876 gate-token 10   # writes .gate/tps-samples.log + soak-verdict.json
# pass: every sample AFTER the first 60 s warmup (Paper 1-min rolling TPS average) is >= 19.5
# (the script marks warmup=true samples and computes the verdict itself; exit 0 = pass)
```

## F. Kill -9 resume

```bash
npx tsx .gate/kill9.plan.ts 8876 gate-token enqueue   # prints READY_FOR_KILL
# kill -9 the paper java pid mid-placement, restart paper (same C command)
npx tsx .gate/kill9.plan.ts 8876 gate-token verify   # depth->0 + far pad present
```

## G. Guard checks

```bash
npx tsx .gate/guards.plan.ts 8876 gate-token
# expect out_of_extent + fine_edit_quota errors
```

## H. Secret audit

```bash
gitleaks detect --no-banner --config .gitleaks.toml   # full history, "no leaks found"
```

## I. Public flip (only after A-H pass)

```bash
gh api -X PATCH repos/nawin54/mc-ai-mcp --input - <<<'{"security_and_analysis":{"secret_scanning":{"status":"enabled"},"secret_scanning_push_protection":{"status":"enabled"}}}'
gh repo edit --visibility public --accept-visibility-change-consequences
# re-run PATCH; expect enabled
```

## J. Release

```bash
git tag -a v0.1.0 -m "Phase 1 MVP" && git push origin v0.1.0
gh release create v0.1.0 --generate-notes
```
