# mc-ai-mcp

**English** · [Read this in Thai](README.th.md)

> MCP-first world-building bridge for Minecraft. AI agents (Claude, Codex, Cursor, Qoder, any MCP host) build large structures through 15 guarded MCP tools. Version **0.4.0** adds chunked large builds (2048-block chunks, 64^3 per call), a builtin prefab library, and the `compose_zone` tool.

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/nawin54/mc-ai-mcp)](https://github.com/nawin54/mc-ai-mcp/releases)

---

## Choose your mode (30 seconds)

| You have... | Use | How |
|---|---|---|
| A Paper/Purpur 1.21.x server and an AI app that speaks MCP | **Embedded (easiest)** | Drop the plugin in, type `/aibuild setup` in-game, paste the printed JSON into your AI app |
| A server where no outside AI can connect (no inbound ports), but outbound internet works | **Direct-AI (opt-in)** | `/aibuild ai mode direct` then set `base_url`, `api_key`, `model`; build with `/aibuild build "..."` |
| Many servers, or you want AI keys to never touch any game server | **Broker (advanced)** | Run the small MCP server separately; plugins dial out to it |

All three modes can run side by side. Bedrock (BDS) always needs the broker/bridge because Bedrock scripts cannot listen on a port.

## Easy install (plugin only)

1. Download `mc-ai-mcp-paper-0.4.0.jar` from [Releases](https://github.com/nawin54/mc-ai-mcp/releases) into `plugins/`.
2. Start Paper once with embedded mode enabled:
   `MC_AI_EMBEDDED=true MC_AI_EMBEDDED_HOST=0.0.0.0 java -Xmx2G -jar paper.jar nogui`
   (open TCP port **8877** if the AI app runs on another machine).
3. Join the game as an admin and run `/aibuild setup`. It prints:
   - the MCP endpoint URL and LAN candidates,
   - a ready-to-paste JSON block with the bearer token,
   - `/aibuild setup rotate` to invalidate the old token instantly.
4. Paste the JSON into your MCP client (see [MCP JSON examples](#mcp-json-examples)) and start building with the 15 tools.

### Mods (Fabric / NeoForge)

The same MCP server works with the Fabric and NeoForge builds; only the adapter jar changes.

1. Download `mc-ai-mcp-fabric-0.4.0.jar` (needs Fabric Loader 0.16+ and Fabric API for MC 1.21.1) or
   `mc-ai-mcp-neoforge-0.4.0.jar` (NeoForge 21.1.77+, MC 1.21.1) into `mods/`.
2. Start the server once to generate `config/mc-ai-mcp/config.properties`, set
   `embedded-mcp=true` (and `embedded-host=0.0.0.0` if the AI app is remote), restart.
3. Run `/aibuild setup` in game and paste the printed JSON into your MCP client.

### Which URL goes in the JSON?

Use the **same address players use to join the game**, with port 8877:
`http://YOUR-SERVER-ADDRESS:8877/mcp`

- Same machine as the AI app: `http://127.0.0.1:8877/mcp`
- Domain with SRV record: the domain still works, port stays 8877
- Behind BungeeCord/Velocity: use the real host of the plugin server, not the proxy
- `curl http://YOUR-SERVER-ADDRESS:8877/health` from the AI machine should return `{"ok":true}`

## Direct-AI mode (opt-in, in-game settings)

For hosts where nothing outside can reach the server (for example managed free hosts without port openings), but the server itself can make outbound HTTPS requests:

```
/aibuild ai mode direct
/aibuild ai base_url https://api.your-provider.example/v1
/aibuild ai api_key sk-...        (echo is masked; stored in plugins/mc-ai-mcp/config.properties)
/aibuild ai model your-model
/aibuild ai effort med            (off|low|med|high|max)
/aibuild build "build a 10x10 stone hut with a door"
```

Warnings by design: the API key is stored **in plaintext** in `plugins/mc-ai-mcp/config.properties` (admin-only file). Prefer Embedded or Broker mode when possible. If the host blocks outbound internet too, no direct mode can work.

## MCP JSON examples

Native HTTP (Cursor / VS Code / Claude Code and other HTTP-capable hosts):

```json
{"mcpServers":{"mc-ai-mcp":{"type":"http","url":"http://YOUR-SERVER-ADDRESS:8877/mcp","headers":{"Authorization":"Bearer TOKEN"}}}}
```

Universal `command+args` form (any client that supports stdio servers), token inline:

```json
{"mcpServers":{"mc-ai-mcp":{"command":"node","args":["%LOCALAPPDATA%\\mc-ai-mcp\\mcp-bridge.mjs","--url","http://YOUR-SERVER-ADDRESS:8877/mcp","--token","TOKEN"]}}}
```

Token-file variant (keeps the token out of process listings): pass `--token-file path\to\token.txt`; the bridge also accepts the `MCP_TOKEN` env var. See `mcp.json.example`, `mcp.stdio.example`, `mcp.stdio.tokenfile.example`.

## Advanced: broker mode (multi-server)

```bash
npm ci
(cd mcp-server && npx tsc -p tsconfig.json)
MCP_PORT=8876 MCP_AUTH_TOKENS=<agent-token> ADAPTER_TOKENS='{"paper-1":"<adapter-token>"}' node mcp-server/dist/server.js
# per game server:
MC_AI_CONNECTOR_URL=ws://<broker>:8876/adapter MC_AI_ADAPTER_TOKEN=<adapter-token> MC_AI_ADAPTER_ID=paper-1 ...
```

Or `docker compose up`. Agents connect to `http://<broker>:8876/mcp`. In this mode the AI key never touches any game server.

## MCP tools (15)

| Group | Tools |
|---|---|
| Session & QA | `session_start`, `session_end`, `get_status`, `get_heightmap` |
| Building | `fill_box`, `clone_region`, `paste_template`, `compose_zone`, `save_template`, `list_templates`, `clear_foundation`, `set_block` (quota 512) |
| Safety & vision | `queue_control`, `undo_last`, `capture_view` (`ir`, `heightmap`; `topdown_png` = Phase 4) |

Bulk rule: `fill_box` / `clone_region` / `paste_template` / `compose_zone`; `set_block` is a fine-edit tool with a hard quota. Two guardrail layers (tool router + world adapter) enforce extents, quotas, and budgets.

## Large builds

- Calls may cover up to **262,144 blocks (64^3)**; the router splits them into **2,048-block chunks** and the adapters drain those chunks under a per-tick budget, so a big fill never blocks one tick.
- Three prefab modules are built in: `hut-8x8`, `tower-r6`, `walkway-4x16`. `list_templates` reports them under `builtin`.
- `compose_zone` pastes 1-64 modules in one call:

```json
{"session_id":"<uuid>","placements":[
  {"template":"hut-8x8","anchor":[0,64,0]},
  {"template":"walkway-4x16","anchor":[8,64,0]}
]}
```

Each placement becomes one queued `paste_template` op; anchors are validated against the session extent. `save_template` regions are capped at 8,192 blocks (module scale), and replacing a huge volume with air triggers light updates — split big clears into smaller regions.

## Build & test

```bash
npm test                                        # 47 JS tests (incl. stdio bridge)
bash ./gradlew build --no-daemon                          # all Java modules (core, Paper, Fabric, NeoForge)
bash ./gradlew :java:platform-paper:shadowJar             # plugin jar
bash ./gradlew :java:platform-fabric:build                # Fabric mod jar
bash ./gradlew :java:platform-neoforge:build              # NeoForge mod jar
```

## Evidence (real runtime)

- v0.1.0 gate on Paper 1.21.1: house = 374 real blocks; TPS ~20.0 (60 samples, 10 min); `kill -9` resume replayed 98 blocks; guards enforced; gitleaks clean.
- v0.2.0 embedded mode: JSON-RPC `initialize/tools/list/tools/call` on `:8877` with no broker; a real fill placed 64 stone blocks in-world; live token rotation; direct-AI plan path covered by fake-provider tests that end in real queued/applied ops.
- v0.3.0 Fabric + NeoForge: real dedicated-server smokes on Fabric (loader 0.16.5) and NeoForge 21.1.77 — mod 0.3.0 loaded, embedded endpoint served `initialize 2025-06-18` + 14 tools, `fill_box`/`set_block`/`save_template` produced a 257-block template (256 stone + 1 gold) from the live world; 19 common + 41 core Java tests green on CI.
- v0.4.0 large builds: Purpur 1.21.1 soak placed **442,368 blocks** (96x48x96) in 384 chunks plus ~3.5M rewrite writes with TPS 20.0 in every sample and no new tick warnings; `compose_zone` placed hut+tower+walkway and the exported `soak-hut` template (320 blocks) matched the live world; Paper 1.21.1 smoke: 15 tools, compose + save (208-op hut template), no warnings; 24 common + 45 core + 48 JS tests green.

See `docs/runbooks/phase1-gate.md`, `docs/specs/2026-12-05-mc-ai-mcp-design.md`, and `docs/superpowers/plans/2026-12-05-mc-ai-mcp-v0.2.md`.

## Platform support

The same plugin jar runs across the Paper family; each mod loader keeps its own jar.
Versions below are the ones verified in real-server smokes.

| Family | Verified versions | Notes |
|---|---|---|
| Paper / Purpur / Spigot / CraftBukkit | 1.21.1, 1.21.11 | one plugin jar (`paper-plugin.yml` + `plugin.yml`); `/aibuild` via lifecycle/Brigadier on Paper, executor on Spigot |
| Paper (latest) | 26.3 (build 273, JDK 25) | the same 1.x plugin jar enables and runs embedded mode |
| Folia | 1.21.4, 1.21.11 | embedded mode; sessions stay within one region (<= 8 chunks); broker is disabled on Folia for now |
| Fabric | 1.21.1 (loader 0.16.5) | 26.x builds land with the v0.5.0 matrix |
| NeoForge | 21.1.x (MC 1.21.1) | 26.x builds land with the v0.5.0 matrix |
| Bedrock (BDS) | — | planned (Phase 4); needs the bridge, no Bedrock binary published yet |

Note: the published **v0.4.0** release assets predate the Spigot / Folia /
lifecycle-command fixes. The versions above describe `main` and ship in **v0.5.0**.

## Security

- Embedded and broker modes: the AI key stays with the AI app. Games hold only scoped broker tokens (env-only) or an auto-generated embedded token (rotatable).
- Direct-AI mode (opt-in): key in the plugin config file, plaintext, masked in chat, never logged — documented risk, admin-only commands.
- Repo hygiene: gitleaks in pre-commit and CI, GitHub secret scanning + push protection, Apache-2.0 SPDX files.

## Contributing

DCO sign-off required (`git commit -s`). See `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SECURITY.md`.

## License & disclaimer

Apache-2.0. Not affiliated with Mojang Studios or Microsoft. "Minecraft" is a trademark of Mojang Studios. No game assets are distributed in this repository.
