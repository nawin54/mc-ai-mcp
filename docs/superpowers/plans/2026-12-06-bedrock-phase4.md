# Phase 4 — Bedrock BDS adapter (behavior pack + server-net bridge)

Status: started 2026-12-06 (after v0.6.1). Ledger: T-046..T-049.
Gate (spec): "behavior pack, WS bridge ผ่าน server-net, watermark; shed ≤16³ บน BDS
ผ่าน tools; restart resume; allow-list ทำงาน; PNG fallback ถูก" (spec §295);
one-click bridge script is the Phase 4 deliverable (spec §368).

## Verified facts (T-038 spike, re-checked 2026-12-06)

- Latest stable BDS = **1.26.66.1** (net-secondary links API; preview 1.27.0.20
  exists but stays out of scope — v1 targets stable).
- Beta APIs experiment NBT key is `gametest` (byte 1 inside `experiments`
  compound) per Bedrock Wiki up to 1.21.120 — but the T-038 spike showed BDS
  1.26.66 **dropped** the patched key on startup (world saved without it).
- `@minecraft/server-net` (WebSocket client) is the only outbound transport for
  BDS scripts; `config/default/permissions.json` must allow it.
- MC 26.x versioning suggests script APIs may have moved toward stable — if
  server-net loads without the experiment, the whole blocker disappears.

## Hypotheses for the T-038 blocker (to resolve in T-046, in order)

1. **H1 — server-net (or the module set) is stable in BDS 1.26.x**: a manifest
   with stable version aliases loads without any experiment. Cheapest; test first.
2. **H2 — experiment key changed in 26.x**: BDS accepts the file only with a new
   key (e.g. renamed gametest / structured differently). Detect by diffing the
   level.dat BDS rewrites against what we wrote.
3. **H3 — patch timing/tool bug**: our npatch2.py wrote valid-but-rejected tags
   (e.g. extra keys experiments_ever_used typed wrong) or patched the wrong file.
   Cross-check with a world exported by a client that has Beta APIs enabled.
4. **H4 — patching unsupported by BDS at all** in 26.x: fallback = ship a
   client-created world template with Beta APIs on (documented one-click step)
   OR use BDS preview where stable modules likely landed.

## Architecture (per spec)

- `bedrock/behavior_pack/` — TypeScript adapter (esbuild → pack): connects OUT
  via `@minecraft/server-net` WebSocket to the broker/connector WS endpoint
  (BDS cannot listen; embedded/direct modes are impossible on Bedrock).
- Data plane parity: Op IR JSON (same schema), `fill_box`/`set_block`/
  `copy`-tier tools applied via `@minecraft/server` APIs with the Bedrock budget
  (≤2048 ops/tick, shed ≤16³ regions), watermark persisted to scoreboard/dynamic
  properties for restart resume, guardrail layer 2 (bounds/budget/permission).
- Secrets: `@minecraft/server-admin` variables only, never inside the pack
  (allow-list file + admin variables).
- `bedrock/bridge/` + `/aibuild`-equivalent one-click script: provisions the pack
  into `behavior_packs/`, patches `world_behavior_packs.json`, ensures
  `permissions.json` allow-list entries, starts/stops the WS endpoint, prints a
  paste-ready MCP client JSON.
- PNG: `topdown_png` renders server-side for every adapter (Java embedded since B2,
  JS broker since B2) from the adapter's heightmap lines.

## Tasks

### T-046 — Module availability spike on BDS 1.26.66 (blocker truth)
Boot a fresh BDS with a probe pack whose manifest requires
`@minecraft/server` (stable), `@minecraft/server-net` and
`@minecraft/server-admin`; read the script log for module resolution. Branch:
- loads without beta → go straight to T-047 (no experiment needed);
- needs beta → try H2 (level.dat key variants, verify via re-read + world diff);
- neither → H4 fallback path (client-exported world template + docs).

### T-047 — Bedrock adapter implementation
`bedrock/behavior_pack` TS: WS client (reconnect/backpressure/heartbeat per
connector protocol), session_start/fill_box/set_block/compose-tier handlers,
≤2048 ops/tick budget with background shedding, watermark via dynamic
properties, allow-list guard. esbuild bundle; manifest module versions pinned to
what T-046 proved.

### T-048 — Real-server smoke
Fresh BDS + pack + broker on loopback: 15 tools listed (capability-gated), a
16³ fill drains to queue depth 0, template export (.mcstructure + portable IR),
restart mid-queue → resume from watermark, allow-list blocks an unlisted id.

### T-049 — One-click bridge script + docs + release
Provisioning script (idempotent, prints MCP JSON, rotates token file), README
section (EN + TH), release notes; tag after evidence.

## Risks (from spec)

- server-net signature drift → pin module version + feature flag; BDS stable only.
- BDS storage small → keep watermark only; op log stays on MCP server.
- Beta APIs required at all → one-click script must handle the level.dat patch
  with a verified key or ship the world template workaround.

## Release packaging rules (owner, 2026-12-06 second wave)

- Next release asset naming: **every file carries `v` before the release
  version** — `mc-ai-mcp-<loader>-<mc-version>-vX.Y.Z.jar` (drop the no-`v`
  LTS style; `paper-vX.Y.Z` and `fabric-26.X-vX.Y.Z` already comply).
- Release notes / asset ordering: group order **paper → bedrock → fabric →
  neoforge**; inside each group list supported MC versions **oldest on top,
  newest at bottom**.
- Bedrock scope honesty: v1 transport is **BDS-only** (@minecraft/server-net is
  dedicated-server-only; client-hosted worlds cannot open a WS transport). Do
  not claim client-world support until a separate mechanism exists.

## Overnight checklist — ALL remaining items (owner asleep, 2026-12-06 ~23:30)

T-047 finish (ETA 1–1.5 h)
- [ ] ServerVariables discovery: log `ServerVariables.names`; test config file shapes under bds/config to find the BDS variables file contract; wire `mcai:broker_url` / `mcai:token` from it (fallback: dynamic property / default url).
- [ ] Broker integration: run mcp-server (dist) on 127.0.0.1:8787 with `ADAPTER_TOKENS={"bedrock-1":"...test token"}`; pack registers with the real token (hub must NOT close 4001); trigger one dispatch via broker path.
- [ ] Block-write proof: strict readback in pack (throw chunk_not_loaded / write_failed; ack "rejected" with reason), heightmap centered on snapped spawn origin and reported `origin`; probe asserts air->fill->heightmap delta (e.g. y=250 fill shows "6y" pairs).
- [ ] Allowlist guard: enforce via @minecraft/server-admin `AllowList` API for any op that carries a requester playerId (reject unlisted); unit-level run in T-048.
- [ ] Per-session watermark keys (`{sess: seq}` instead of global "all"); keep restart-resume semantics.
- [ ] Remove debug INTROSPECT/raw-msg logging after green; keep `[mcai]` lifecycle logs.
- [ ] Implement `save_template` capture (region -> portable IR JSON via ack/report) and `undo` snapshot capture (push pre-state on first write per session); compose-tier server-side passthrough already covered by dispatch.

T-048 real-server smoke (ETA 1–1.5 h)
- [ ] Fresh BDS + pack + broker loopback: `initialize`+tools list on broker MCP side, session_start for bedrock adapter.
- [ ] `fill_box` 16^3 stone at air layer drains to queue depth 0 through the REAL broker queue.
- [ ] Template export: save region -> portable IR JSON + `.mcstructure` note (Bedrock native export is a stub with capability flag true; document real limits honestly if not implemented).
- [ ] Kill BDS mid-queue -> restart -> watermark resume (no duplicate writes, queue completes).
- [ ] Allow-list: unlisted player id blocked (server-admin AllowList), listed id allowed.
- [ ] Evidence JSONs + logs saved under .gate/bedrock/.

T-049 one-click + docs + release v0.7.0 (ETA 2–3 h)
- [ ] `bedrock/bridge/setup.py` one-click: copy pack to behavior_packs, patch world_behavior_packs.json, patch level.dat experiments (header-aware), ensure permissions.json includes @minecraft/server-net, write config (variables or dynamic props), print paste-ready MCP client JSON + token.
- [ ] Idempotent re-run; works from clean BDS zip; does not touch worlds beyond listed files.
- [ ] README EN + TH: Bedrock/BDS section (BDS-only honesty, beta APIs note, one-click usage); keep EN zero-Thai.
- [ ] docs/releases/v0.7.0.md (EN): include Bedrock pack zip asset + paper/fabric/neoforge jars rebuilt at 0.7.0; naming rule v-on-every-file; ordering paper->bedrock->fabric->neoforge, oldest->newest per group.
- [ ] Build all jars 0.7.0 (fix fabric-1.21.1 mod range to exact '1.21.1' first), package .gate/artifacts/v0.7.0, SHA256SUMS.
- [ ] Commit -s, push, tag v0.7.0, GitHub release with jars + bedrock pack zip + sums (release overnight under standing owner autonomy, like v0.5.0/T-037).

T-050 hygiene (ETA 20–30 m, after T-049)
- [ ] fabric-1.21.1 exact-range nit verified by jar audit in release.
- [ ] Kill leftover smoke servers/probes; move completed .gate/bedrock smoke dirs and stale evidence to G cold storage; keep active set on D.
- [ ] Journal checkpoint + memory update; morning summary with booted-vs-sampled table.

T-051 ledger closure (ETA 20–40 m)
- [ ] T-038: close as superseded by T-046 via verifier child (start + claim + complete with note).
- [ ] T-019: close via T-049 deliverable (one-click bridge) with verifier child.
- [ ] T-046..T-049 already closed by r8/r9/...; ensure zero open tasks besides none.

## Known limitation (2026-12-07 00:55, hardening)
Heightmap requests that arrive within ~1-2 s of a fresh BDS boot / reconnect can
observe partially loaded chunks and report an off-by-one height (saw "70"=252
once; recheck returned "6z"=251 and template capture proved stone@250/gold@251).
Hardening idea (T-050 candidate): pack delays heightmap replies until ticking
area + first heartbeat, or client retries once. Not a data-integrity issue.

## Bedrock offline mode (client worlds / Realms) — T-052

`@minecraft/server-net` is dedicated-server-only, so client-hosted worlds and
Realms can never run a live bridge. The supported alternative is offline
delivery: export a portable template as a Bedrock `.mcstructure` file and import
it with a Structure Block (or bundle it into a world template and upload to
Realms).

```
npm run --prefix mcp-server build
node mcp-server/dist/mcstructure-cli.js builtin:hut-8x8 out/hut-8x8.mcstructure
# or: node mcp-server/dist/mcstructure-cli.js my-template.json out/x.mcstructure
```

Verified: unit roundtrip test; builtin hut-8x8 exports to a 2-layer structure
(size 8x5x8, 208 filled, palette stone_bricks/oak_planks/dark_oak_planks,
origin [0,0,0]) that parses cleanly with amulet-nbt. Real-client import remains
an owner playtest item.
