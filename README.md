# mc-ai-mcp

**English** · [Read this in Thai](README.th.md)

MCP-first world-building for Minecraft servers. AI agents (Claude, Codex, Cursor,
Qoder, any MCP host) call **51 guarded MCP tools** to place large structures on a
Paper-family, Fabric, or NeoForge server.

Current release: **v0.18.0** — one Paper-family plugin jar plus legacy Paper
1.16.5/1.18.2/1.20.1, exact-version Fabric and NeoForge jars (legacy islands +
every 1.21.x patch), shared 26.X jars, the Bedrock (BDS) behavior pack with a
one-click bridge, and `mcstructure-cli` for Bedrock client worlds/Realms
(offline structure delivery). v0.18.0 adds **`scan_light`** (block/sky/effective
light 0-15, min/max/avg + histogram, dark cells below threshold, default 8;
Paper/Fabric/NeoForge block+sky, Bedrock total-only, unsupported adapters return
`light_unsupported`) and fixes NBT errors on Paper so invalid SNBT returns
`nbt_parse` instead of `deep read unavailable` — **51 tools**, see
[docs/adapters/light.md](docs/adapters/light.md). Everything from v0.17.0 stays:
`clear_entities` (remove item drops, XP orbs and other non-player entities by
type in the session extent or a box; named entities preserved by default; Paper
embedded is the reference), see [docs/adapters/clear-entities.md](docs/adapters/clear-entities.md).
Everything
from v0.16.0 stays: three WorldEdit-style region transforms
(`copy_region`/`paste_clipboard`/`move_region` with rotation, mirror and
block-state mapping) plus two debug-stick tools (`edit_block_states` partial
id-preserving patches + `list_block_states` registry catalog; Paper embedded is
the reference), see [docs/region-transforms.md](docs/region-transforms.md) and
[docs/block-states.md](docs/block-states.md). Everything from v0.15.0
stays: **access modes**
(`/aibuild access askeverytime|autoapprove|fullaccess`; the default is
`askeverytime`, so mutating tool calls need an approved plan), **in-game plan
approval** (`submit_plan`/`plan_status`, requester ACCEPT/CANCEL in chat, server
execution, 120 s TTL), **NBT read/write** (`get_nbt`/`set_nbt`, Paper-first,
mode-gated with a plan allowlist) and `search_registry` item/dimension kinds.
Everything from v0.14.x
stays, including the reliability
fixes (advisory-first `plan_layout` with `ops_batches`, robust `summon_mob`,
wall splits for >16 openings) and the v0.14.0/v0.13.0 capability wave: deep
text reads (`find_blocks`/`get_entities`/`get_biome`), a `build_guide`
aesthetics checklist, six **action tools** (teleport/give/message/time/weather/
sound — **on by default since v0.15.0**; set `enable-actions=false` to
disable) with a per-call audit line, a configurable **block deny-list**
(bedrock/barrier/command_block by default, enforced in the router, the executor
and the Bedrock pack), and a direct-AI **plan preview with Accept/Cancel**
approval (60 s auto-cancel). Every release file carries `v` before the version
(`mc-ai-mcp-<loader>-<mc>-v0.18.0.jar`).

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/nawin54/mc-ai-mcp)](https://github.com/nawin54/mc-ai-mcp/releases)

## Quick start (plugin, embedded mode)

1. Drop `mc-ai-mcp-paper-v0.18.0.jar` from
   [Releases](https://github.com/nawin54/mc-ai-mcp/releases) into `plugins/`.
2. Start once with embedded mode on:
   `MC_AI_EMBEDDED=true MC_AI_EMBEDDED_HOST=0.0.0.0 java -Xmx2G -jar paper.jar nogui`
   (open TCP **8877** if the AI app runs on another machine).
3. As an admin, run `/aibuild setup`. It prints the endpoint URL, LAN candidates,
   and a paste-ready JSON block containing the bearer token. `/aibuild setup rotate`
   invalidates the old token immediately.
4. Paste the JSON into your MCP client and build.

## Pick a mode

| You have | Mode | How |
|---|---|---|
| A Paper-family server and an MCP-speaking AI app | **Embedded** (fewest moving parts) | Plugin only; `/aibuild setup` prints the JSON |
| No inbound reachability, but outbound HTTPS works | **Direct-AI** (opt-in) | `/aibuild ai mode direct`, set `base_url`, `api_key`, `model`, then `/aibuild build "..."` |
| Several servers, or AI keys must never touch a game server | **Broker** | Run the MCP server separately; plugins dial out |

All modes can run side by side. Bedrock (BDS) always needs the broker/bridge
because Bedrock scripts cannot listen on a port.

## Access modes (v0.15.0)

Mutating tool calls follow one policy, switched live by an op:

```
/aibuild access askeverytime|autoapprove|fullaccess     # no-arg prints mode + source
```

- **`askeverytime` (default since v0.15.0)** — direct world ops, the six
  actions and `set_nbt` return `needs_plan`; submit work with `submit_plan`,
  the requesting player gets ACCEPT/CANCEL buttons in chat (120 s TTL) and the
  **server** executes the stored plan. `session_start` needs `requester`.
- **`autoapprove`** — the same plans execute immediately, no human click.
- **`fullaccess`** — v0.14.x direct-call behavior.

The block deny-list and the NBT deny floor apply in every mode. Env
`MC_AI_ACCESS` overrides `config.properties`. Details:
[docs/adapters/access.md](docs/adapters/access.md),
[docs/adapters/nbt.md](docs/adapters/nbt.md).

## Install the mods (Fabric / NeoForge)

The MCP server and tool set are the same; only the adapter jar changes.

1. Pick the jar for your exact game version into `mods/`.
   Fabric: `mc-ai-mcp-fabric-<your-mc-version>-v0.18.0.jar` for every MC 1.21.x
   patch (1.21.1 through 1.21.11; each needs Fabric API), or
   `mc-ai-mcp-fabric-26.X-v0.18.0.jar` for MC 26.1–26.3 (loader-only).
   NeoForge: `mc-ai-mcp-neoforge-<your-mc-version>-v0.18.0.jar` for MC 1.21.1,
   1.21.3, 1.21.4, 1.21.5, 1.21.8, 1.21.10, or 1.21.11 (NeoForge never shipped
   for 1.21.2/1.21.6/1.21.7/1.21.9), or `mc-ai-mcp-neoforge-26.X-v0.18.0.jar` for
   MC 26.1–26.3. Only the 26.X files are series jars (marked by `v`); everything
   else is an exact-version build.
2. Start once to generate `config/mc-ai-mcp/config.properties`, set
   `embedded-mcp=true` (add `embedded-host=0.0.0.0` if the AI app is remote), restart.
3. Run `/aibuild setup` and paste the JSON into your MCP client.

## Which URL goes in the JSON

Use the plugin server's own host with port **8877**:
`http://YOUR-SERVER-ADDRESS:8877/mcp`. That is usually the address players join
with; behind BungeeCord/Velocity, use the backend server's host, not the proxy.

- Same machine: `http://127.0.0.1:8877/mcp`
- SRV-record domain: the domain works, port stays 8877
- `curl http://YOUR-SERVER-ADDRESS:8877/health` should return `{"ok":true}`

## Direct-AI mode (opt-in, configured in game)

For hosts where nothing outside can reach the server, but the server can make
outbound HTTPS requests:

```
/aibuild ai mode direct
/aibuild ai base_url https://api.your-provider.example/v1
/aibuild ai api_key sk-...        (chat echo masked; the console logs player commands - prefer editing the file)
/aibuild ai model your-model
/aibuild ai effort med            (off|low|med|high|max)
/aibuild build "build a 10x10 stone hut with a door"
```

The API key is stored **in plaintext** in `plugins/mc-ai-mcp/config.properties`,
an admin-only file. Prefer Embedded or Broker mode when you can. If the host
blocks outbound internet, direct mode cannot work.

Plans ask for approval first: `/aibuild build "..."` renders a preview (ops
count, bounding box, palette) with clickable [ACCEPT]/[CANCEL] buttons and the
console fallback `/aibuild plan accept|cancel`; the offer auto-cancels after
60 s and only the player who started it can resolve it. Set
`/aibuild ai approval false` to apply plans immediately (`ai-approval=true` by
default).

## MCP JSON examples

Native HTTP (Cursor / VS Code / Claude Code and other HTTP-capable hosts):

```json
{"mcpServers":{"mc-ai-mcp":{"type":"http","url":"http://YOUR-SERVER-ADDRESS:8877/mcp","headers":{"Authorization":"Bearer TOKEN"}}}}
```

Universal `command+args` form (any stdio-capable client), token inline:

```json
{"mcpServers":{"mc-ai-mcp":{"command":"node","args":["%LOCALAPPDATA%\\mc-ai-mcp\\mcp-bridge.mjs","--url","http://YOUR-SERVER-ADDRESS:8877/mcp","--token","TOKEN"]}}}
```

Token-file variant: `--token-file path\to\token.txt` keeps the token out of
process listings; the bridge also reads `MCP_TOKEN`. See `mcp.json.example`,
`mcp.stdio.example`, `mcp.stdio.tokenfile.example`.

## Broker mode (multi-server)

```bash
npm ci
(cd mcp-server && npx tsc -p tsconfig.json)
MCP_PORT=8876 MCP_AUTH_TOKENS=<agent-token> ADAPTER_TOKENS='{"paper-1":"<adapter-token>"}' node mcp-server/dist/server.js
# per game server:
MC_AI_CONNECTOR_URL=ws://<broker>:8876/adapter MC_AI_ADAPTER_TOKEN=<adapter-token> MC_AI_ADAPTER_ID=paper-1 ...
```

`docker compose up` works too. Agents connect to `http://<broker>:8876/mcp`. In
this mode the AI key never touches a game server.

## MCP tools (51)

| Group | Tools |
|---|---|
| Session & QA | `session_start`, `session_end`, `get_status`, `get_heightmap` |
| Plans & approval | `submit_plan` (summary + up to 64 batches x 256 ops, 16 typed actions, 16 NBT writes; `askeverytime` -> requester ACCEPT/CANCEL in chat, TTL 120 s; `autoapprove` executes immediately), `plan_status` (pending/approved/denied/expired/executed/failed + counters + first error; never echoes payloads) — direct mutating calls outside `fullaccess` return `needs_plan` |
| World awareness | `get_players` (online players + positions), `get_world_state` (time, weather), `search_registry` (block/entity/item/dimension id catalog, paged, no session needed), `scan_region` (top-12 palette, min/max height, water/lava flags — text, no screenshot), `scan_light` (v0.18: block/sky/effective light 0-15, min/max/avg + 16-bin histogram per channel, dark cells below threshold default 8 capped 256 + `dark_total`/`truncated`; Java effective=max(block,sky), Bedrock total-only, `light_unsupported` when `read_light=false`), `get_block` (one id + state properties), `find_blocks` (every position of 1-16 ids in a box, ≤256 positions + total/truncated), `get_entities` (non-player entities in a box: type/uuid/pos, ≤256), `get_biome` (dominant biome + top-3 counts, per-column sampling), `verify_plan` (PASS/FAIL vs expected ops/cells, ≤10 mismatches, ≤2KB) |
| NBT (Paper-first) | `get_nbt` (one entity by uuid/pos or a block entity by pos -> SNBT <=32KB, depth <=32, optional subtree path), `set_nbt` (merge/replace; deny-list + always-denied keys enforced in every mode; plan writes limited to an allowlist; audited by target/size/hash only) |
| Builder guide | `build_guide` (read-only aesthetics checklist: composition, palette, lighting, proportions, detailing, the canonical build loop; no session, no LLM) |
| Building | `apply_ops` (batch 1-256 ops/call, per-op journal + undo, stop-at-first-error), `fill_box`, `clone_region`, `copy_region` (session clipboard, <=262,144 blocks, block states), `paste_clipboard` (rotation 0/90/180/270, mirror x/z, `replace_air_only`, state mapping with `state_unsupported` rejects, one undo snapshot), `move_region` (cut/move as copy+paste+guarded clear, undo restores both), `paste_template`, `compose_zone`, `save_template`, `list_templates`, `clear_foundation`, `set_block` (quota 512), `replace_blocks` (mask replace), `wall_run` (wall + window/door openings), `floor_slab` (thin floor), `plan_layout` (server-side multi-floor hotel planner: dry-run ops + `summary`, `apply:true` enqueues via apply_ops, advisory size limits - beyond the recommended envelope needs `confirm:true` and hard ceilings answer `too_large`, fit-check with numeric suggestions) |
| Decoration | `spawn_armor_stand` (pose presets), `spawn_display` (item/block/text, 1.19.4+ servers), `spawn_item_frame`, `summon_mob` — tracked per session for `undo_last` / `session_end`, cap 512 entities/session |
| Entities | `clear_entities` (v0.17: remove non-player entities in the session extent or `box` by `types` — default `minecraft:item` + `minecraft:experience_orb`; named entities preserved unless `include_named:true`; `limit` 1..512 default 256; returns `{removed, by_type, truncated}`; players never removed; not journaled/undo; Paper embedded reference, broker/other adapters return `entity_clear_unsupported`; direct calls outside `fullaccess` return `needs_plan`) — see [docs/adapters/clear-entities.md](docs/adapters/clear-entities.md) |
| Actions | `teleport_player`, `give_item` (1-64, rejects full inventory), `send_message` (≤256 chars, private), `set_time` (day/night or ticks), `set_weather` (clear/rain/thunder + duration), `play_sound` (player or coords) — **on by default since v0.15.0** (set `enable-actions=false` to disable); typed args only, no free-form commands; one audit line per call (`action audit: who/tool/args/result/dur`) |
| Block states & guards | `list_block_states` (v0.16: valid properties + allowed values for a block id, bounded 32 props x 64 values) and `edit_block_states` (v0.16 debug-stick patch: id-preserving merge of `states` after registry validation, one journaled `set_block`, one undo, deny-listed/air -> `not_editable`, unknown property/value -> `state_invalid`; Paper embedded is the reference, others return `state_unsupported`) — block states only, never NBT. `set_block` / `fill_box` / `replace_blocks` accept optional `states` / `to_states`; `fill_box` also takes `holes` (1..16 boxes skipped inside the fill box) and `wall_run` compiles to `fill_box`+`holes` (walls with >16 openings split into contiguous segments, each <=16 holes); adapters without `block_states` reject states. Deny-list `denied-blocks` (default `minecraft:bedrock,minecraft:barrier,minecraft:command_block`; empty disables) rejects placements in the router + executor and on Bedrock; `/aibuild config deny <list\|add <id>\|remove <id>>` applies live |
| Safety & vision | `queue_control` (pause/resume/cancel), `undo_last`, `capture_view` (`ir`, `heightmap`, `topdown_png` PNG on every adapter; `topdown_png` is capped to `max_size` px on the longest side — optional 32..1024, default 512, nearest-neighbour downsample with width/height/scale metadata; for large zones prefer `get_heightmap` or `scan_region`) |

Bulk rule: `fill_box` / `clone_region` / `paste_template` / `compose_zone`.
`set_block` is a fine-edit tool with a hard quota. Two guardrail layers (tool
router and world adapter) enforce extents, quotas and per-tick budgets.

## Large builds

- One call may cover up to **262,144 blocks (64^3)**; the router splits it into
  **2,048-block chunks**, and adapters drain those chunks under a per-tick budget
  so a big fill never blocks a single tick.
- Builtin prefabs: `hut-8x8`, `tower-r6`, `walkway-4x16`; `list_templates` lists
  them under `builtin`.
- `compose_zone` pastes 1-64 modules in one call:

```json
{"session_id":"<uuid>","placements":[
  {"template":"hut-8x8","anchor":[0,64,0]},
  {"template":"walkway-4x16","anchor":[8,64,0]}
]}
```

Each placement becomes one queued `paste_template` op, validated against the
session extent. `save_template` regions are capped at 8,192 blocks (module scale).
Replacing a huge volume with air triggers light updates; split big clears into
smaller regions.

## Platform support

One plugin jar covers the Paper family; each mod loader keeps its own jar. Versions
below were verified in real-server smokes.

| Family | Verified versions | Notes |
|---|---|---|
| Paper / Purpur / Spigot / CraftBukkit | Paper 1.21.1, 1.21.4, 1.21.7, 1.21.9, 1.21.11; Spigot 1.21.1, 1.21.11; **legacy 1.16.5, 1.18.2, 1.20.1** | one main jar (`paper-plugin.yml` + `plugin.yml`); legacy exact jars from `platform-paper-<v>` (Java 17 bytecode; 1.16.5 needs `-DPaper.IgnoreJavaVersion=true`) |
| Paper (latest) | 26.1.2, 26.2, 26.3 (JDK 25) | the same 1.x plugin jar enables and runs embedded mode |
| Folia | 1.21.4, 1.21.11, 26.2 | embedded mode; sessions stay within one region (<= 8 chunks); broker is disabled on Folia for now |
| Fabric | **legacy 1.16.5, 1.18.2, 1.20.1** + every 1.21.x patch, 26.1.2–26.3 | legacy jars: era forks (command API v1/v2, LiteralText, Registry.BLOCK, bundled slf4j on 1.16.5); 26.X is one loader-only file. Tested fabric-api floors: 0.139.4+1.21.11, 0.92.13+1.20.1, 0.77.0+1.18.2, 0.42.0+1.16 (optional on 1.16.5) |
| NeoForge | 21.1.77, 21.3.100, 21.4.161, 21.5.101, 21.8.57, 21.10.64, 21.11.48, 26.1.2.130–26.3 | exact-version jars for every NF-supported patch (no NF release for 1.21.2/6/7/9); the 26.X jar is the only series file (ranges `[26.1,26.4)` / `[26.1.0,)`) |
| Bedrock (BDS) | 1.26.66.1 (beta APIs experiment auto-patched by setup.py) | live mode: BDS-only (`@minecraft/server-net` is dedicated-server-only); behavior pack + one-click `bridge/setup.py`; broker mode; 2048 ops/tick, watermarks. Client worlds/Realms: offline via `mcstructure-cli` (export portable template -> `.mcstructure` -> Structure Block import) |

## Build and test

Gradle 9.9.3 (wrapper) runs on a **Java 25** daemon; modules compile with the
Java 21 toolchain. CI installs JDK 21 and 25.

```bash
npm test                                        # 192 JS tests (incl. stdio bridge)
bash ./gradlew build --no-daemon                # all Java modules
bash ./gradlew :java:platform-paper:shadowJar   # plugin jar
bash ./gradlew :java:platform-fabric:build           # Fabric 1.21.1 mod jar
bash ./gradlew :java:platform-fabric-1.21.X:build    # Fabric 1.21.X series jar
bash ./gradlew :java:platform-fabric26:build         # Fabric 26.X series jar (26.3)
bash ./gradlew :java:platform-neoforge:build         # NeoForge 1.21.1 mod jar
bash ./gradlew :java:platform-neoforge-1.21.X:build  # NeoForge 1.21.X series jar
bash ./gradlew :java:platform-neoforge26:build       # NeoForge 26.X series jar (26.3)
```

## Evidence (real runtime)

Released versions:

- v0.1.0, Paper 1.21.1: 374-block house; TPS 20.0 (60 samples over 10 minutes);
  `kill -9` resume replayed 98 blocks.
- v0.2.0, embedded mode: JSON-RPC `initialize/tools/list/tools/call` on `:8877`;
  a real 64-block stone fill; live token rotation.
- v0.3.0, Fabric 0.16.5 and NeoForge 21.1.77: mod loaded, `initialize 2025-06-18`,
  14 tools, 257-block template (256 stone + 1 gold) exported from the live world.
- v0.4.0: Purpur 1.21.1 soak placed **442,368 blocks** (96x48x96) in 384 chunks
  plus ~3.5M rewrite writes; TPS 20.0 in every sample, no new tick warnings in the
  measured window; `compose_zone` hut+tower+walkway and a 320-block exported
  template matched the live world.

v0.5.0 loader matrix (verified): the same plugin jar on Paper 1.21.1,
Paper 1.21.11 (build 132), Paper 26.3 (build 273, JDK 25), Spigot 1.21.1 and
1.21.11 (CraftBukkit 4598), Folia 1.21.4 and 1.21.11. Each smoke ran 15 tools,
fill + `compose_zone` + `save_template` (208-op hut), queue depth 0, `/aibuild`
via RCON; Fabric 26.3 (loader-only mixin, no Fabric API) and NeoForge 26.3 both
ran the same smoke. Test counts: 24 common + 46 core + 48 JS tests.

v0.6.1 per-version matrix (verified): all 21 release jars were booted on their
own dedicated server and passed the embedded smoke (15 tools, fill drained to
depth 0, template export): Paper 1.21.1; Fabric 1.21.1 through 1.21.11 (each
exact jar); Fabric 26.X on 26.2; NeoForge 21.1.77, 21.3.100, 21.4.161, 21.5.101,
21.8.57, 21.10.64, 21.11.48; NeoForge 26.X on 26.2.0.95. The v0.6.0 paper code
(same as this release) additionally covered Paper 1.21.4/1.21.7/1.21.9/1.21.11/
26.1.2/26.2/26.3 and Folia 1.21.4/1.21.11/26.2. Release notes:
`docs/releases/v0.6.1.md`.

Runbooks and design: `docs/runbooks/phase1-gate.md`,
`docs/specs/2026-12-05-mc-ai-mcp-design.md`,
`docs/superpowers/plans/2026-12-05-mc-ai-mcp-v0.2.md`.

## Security

- Embedded and broker modes keep the AI key on the AI app side. Game servers hold
  scoped broker tokens (env-only) or an auto-generated, rotatable embedded token.
- Direct-AI mode (opt-in) stores the key in plaintext in the plugin config
  and masks it in chat. Paper/Fabric/NeoForge log player-issued commands to
  the server console, so prefer setting the key by editing
  `config.properties` rather than typing it in chat. Documented risk (ADR-011).
- Repo hygiene: gitleaks in pre-commit and CI, GitHub secret scanning + push
  protection, Apache-2.0 SPDX files.

## Contributing

DCO sign-off required (`git commit -s`). See `CONTRIBUTING.md`,
`CODE_OF_CONDUCT.md`, `SECURITY.md`.

## License & disclaimer

Apache-2.0. Not affiliated with Mojang Studios or Microsoft. "Minecraft" is a
trademark of Mojang Studios. No game assets are distributed here.
