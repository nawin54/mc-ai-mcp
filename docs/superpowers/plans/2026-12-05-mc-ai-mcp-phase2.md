# mc-ai-mcp Phase 2 — large builds & template library

Status: started 2026-12-05 (after v0.3.0). Extends the ledger with T-024..T-027.
Goal: make school/lobby/house/zone-scale builds actually safe and repeatable on
all three Java adapters, without TPS collapse and without per-op `set_block` loops.

Current state (v0.3.0): 14 tools; bulk ops `fill_box`/`clone_region`/`paste_template`
cap at 100k blocks per call and are executed as ONE op inside one tick; Paper drain
applies the whole queue in a single tick; templates are saved per-adapter only.

## Tasks

### T-024 — Chunked bulk ops + honest caps

- ToolRouter (Java) and TS handlers: split a large `fill_box` / `clone_region` /
  `paste_template` into sub-ops of <= CHUNK_BLOCKS (2048) enqueued back-to-back;
  each sub-op keeps the same tool type and a derived payload.
- `bulkOpsPerCall` becomes the CALL total (raise default to 262,144 = 64³) while
  per-chunk guard stays at 2048; responses report `chunks` and the seq range.
- Existing per-op validation (`out_of_extent`, `op_too_large`) still applies per chunk.
- Tests: Java ToolRouterTest + TS handlers test — 64³ fill => 128 chunk ops, each
  <= 2048 blocks; over-limit call rejected; parity of chunk counts Java/TS.

### T-025 — Budgeted op runner shared by all adapters

- New `mcai.common.BudgetedOpRunner`: FIFO per session, applies ops with
  `BudgetMath.opsForTick/msForTick`, stops on deadline, acks each op, resumes next tick.
- Paper / Fabric / NeoForge embedded drains and broker op handlers all use it
  (Paper currently applies the whole queue in one tick — this fixes that).
- get_status depth remains correct; partial progress visible via journal state.
- Tests: FakeWorldOps + slow-op simulation proves per-tick work <= deadline and
  no op is lost or double-applied across ticks.

### T-026 — Builtin template library + `compose_zone`

- Ship 3 small builtin op-JSON templates in core resources (e.g. `hut-8x8`,
  `tower-r6`, `walkway-4x16`); TemplateStore lists builtin + local saved; adapter
  `list_templates` marks builtin ones.
- New 15th tool `compose_zone`: `{session_id, placements:[{template, anchor}...]}`
  validated against extent and known templates, expanded into chunked
  `paste_template` ops so one call composes a multi-module zone.
- Wire the tool everywhere: schema/tools/compose_zone.json, core tool-schemas copy,
  ToolRouter + McpHttpEndpoint descriptions (embedded), TS schemas + handlers
  (broker), tool-count assertions 14 -> 15.
- Tests: Java router compose (2 placements => 2 paste ops; unknown template and
  out-of-extent rejected) + TS parity.

### T-027 — Large-build soak + release v0.4.0

- Real server (Paper preferred; Fabric/NeoForge spot-check) soak: chunked
  96x48x96 (~442k blocks) fill and a compose_zone with builtin templates; sample
  MSPT across the run; verdict JSON: MSPT < 40 throughout, all chunks applied,
  template composed.
- README EN/TH: large-build guidance (bulk rule + chunk behavior + compose_zone),
  evidence line; release notes EN-only; bump 0.4.0 (server, plugin yml, mods
  metadata); tag + GitHub release with 3 jars; verifier closes ledger.

## Constraints (unchanged)

- Guardrails stay two-layer; AI still never loops `set_block` for bulk work.
- MCP server never calls an LLM; keys stay on the host (or opt-in direct mode).
- Every task closes only on verifier-captured fresh evidence; `.agent/` local-only.
- T-019 (Bedrock one-click bridge) stays pending until Phase 4.

## Version matrix decision (2026-12-06)

Owner decision: reduce to a **5-jar matrix** — Paper merges both tracks, mods stay
per-target:

| Loader | Files | Targets |
|---|---|---|
| Paper/Purpur | **1 jar** (pending compat test) | one build compiled against 1.21.x API that also runs on latest 26.x |
| Fabric | 2 jars | 1.21.1 LTS + latest JE release (26.x if confirmed) |
| NeoForge | 2 jars | 21.1.x (MC 1.21.1) + latest NeoForge for the latest JE release |

Single-jar multi-version is only possible for Paper (Bukkit API); Fabric/NeoForge
must be separate remapped artifacts per target. Bedrock stays "current major
only" when Phase 4 lands.

Prerequisite: T-028 spike must (a) confirm the actual latest JE version and that
Yarn/Fabric API/NeoForge/Paper builds exist for it, (b) test the two Paper builds
first (1.21.x and 26.x) for API compatibility, then try a single Paper jar running
on both servers; the 5-file plan only ships if that compat test passes — otherwise
fall back to 6 files (Paper x2).
