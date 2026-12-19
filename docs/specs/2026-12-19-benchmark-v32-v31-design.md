# 2026-12-19 benchmark — build-aesthetics v32 vs v31 (Paper → Fabric)

Status: **APPROVED** (2026-12-19, owner "go"). Thai version for owner reading:
`docs/specs/2026-12-19-benchmark-v32-v31-design.th.md`. Implementation follows the
written plan.

## 1. Goal

Run a fairer, blind A/B benchmark of `build-aesthetics` **v32** (`134a1ee`) vs
**v31** (`6898d0f`) after closing the Fabric adapter read-tool gap that blocked
the 2026-12-18 Fabric round.

- Two rounds: **Round 1 Paper** (45 min), **Round 2 Fabric** (45 min).
- Different briefs per round:
  - Round 1: a case absent from both skills (new style/brief).
  - Round 2: a case present in both skills (controlled style/brief).
- Same builder model on both sides (Deepseek Flash 1214 Tokenrouter), with a
  pause/clear/restart rule for provider errors.
- Three blind judges; J2 is now **gemini-helium** (smoke-tested).

## 2. Owner decisions captured (2026-12-19)

- Fix Fabric `deep` + `map` read tools before the benchmark.
- Builder model: **Deepseek Flash 1214 Tokenrouter**, not Sandbase.
- Builder children are child sessions of the main session (inherit workspace),
  started through a standby flow so the owner can set effort **High** in UI;
  the main session also uses Tokenrouter at **Max**.
- Round 1 brief: **Ancient Egyptian temple + sacred pool courtyard** (unseen by
  both skill versions).
- Round 2 brief: **Byzantine chapel + walled courtyard** (present in both).
- Timing: **45 minutes per round** (Paper 45 + Fabric 45; nominal ~90 min total,
  both sides build concurrently in each round).
- Error rule: pause clocks, clear only the affected side, restart that side's
  45:00 timer; other side resumes its remaining time; max 2 retries per side.
- Retry session: resume the same child (`send_message_to_chat_session`) to keep
  effort High; record the failed-attempt-context caveat.
- J2: **gemini-helium**; fallback `gemini-3.8-flash` → `gemini-3.7-flash`.
- Paper world: archive the current world (with prior builds) to G cold, then
  reset a clean flatworld.
- Judge rubric, blind protocol, capture style, and reporting format stay the
  same as the 2026-12-18 round.

## 3. Variables

| Variable | Round 1 (Paper) | Round 2 (Fabric) |
|---|---|---|
| Brief | Ancient Egyptian temple + sacred pool courtyard (new) | Byzantine chapel + walled courtyard (existing; reuse previous `BRIEF.md` unchanged) |
| Skills | v31 vs v32 | v31 vs v32 |
| Site A | v31 | v32 |
| Site B | v32 | v31 |
| Build time | 45 min, both start together | 45 min, both start together |
| Builder | Deepseek Flash 1214 Tokenrouter (High) | same |
| Judges | J1 luna High / J2 helium Medium / J3 Sandbase High | same |

- Builder model key: `byok:qoder-custom-caf4d439-1fe4-4a16-ad91-e4b961ab0dbb/deepseek%2Fdeepseek-v4.1-flash-1214-free`
- J1: `byok:qoder-custom-ff414029-dc92-4be7-bb1a-b32d864f6a0a/gpt-6-luna`
- J2: `byok:qoder-custom-33835a25-2368-42d3-a210-83f4e9a3b47f/gemini-helium`
  (fallback: `byok:qoder-custom-af454f7a-6f9a-4e57-a52e-9484e5a0c390/gemini-3.8-flash`
  → `byok:qoder-custom-af454f7a-6f9a-4e57-a52e-9484e5a0c390/gemini-3.7-flash`)
- J3: `byok:qoder-custom-e59069f7-db45-48e0-aeb4-3a4e0b64508a/deepseek%2Fdeepseek-v4.1-flash-1214%3Afree`
  (fallback: `byok:qoder-custom-caf4d439-1fe4-4a16-ad91-e4b961ab0dbb/deepseek%2Fdeepseek-v4.1-flash-1214-free`)

### Skill snapshots (local-only)

- `build-aesthetics-v31` — extracted from skill repo commit `6898d0f`.
- `build-aesthetics-v32` — snapshot of commit `134a1ee`.
- Both copies get their frontmatter name changed to match the directory name so
  children can load them by exact name; installed global `build-aesthetics`
  stays at v32. Delete both local copies after the benchmark.

### Builder child sessions

1. Main creates two child sessions with `create_chat_session` **without
   `workspaceId`** (inherit this session's location/workspace), explicit model
   = Tokenrouter key, `callbackMode: supervise`, and a standby prompt: reply
   `READY` only, no tools, no file reads, wait for the next message.
2. Owner sets effort **High** for each child in Qoder UI.
3. Main sends the real build prompt to each child via
   `send_message_to_chat_session`; both timers start together (45:00).
4. The main session's own model/effort (Tokenrouter Max) is owner-controlled
   and not changed by the benchmark tooling.

No-peek rule: children may only use their assigned skill and mc-ai-mcp tools
inside their own site extent. They must not read workspace/project files,
`.agent/benchmark`, skill repos, other sessions, `get_status`/session snooping,
or the other side's site. Transcripts are audited afterwards.

## 4. Fabric read parity (prerequisite)

### Required capabilities on Fabric 1.21.11

`session_start` must report `read_deep=true`, `read_map=true`,
`read_entities=true`, and these tools must work through embedded MCP:
`scan_region`, `get_block`, `verify_plan`, `find_blocks`, `get_entities`,
`get_biome`.

### Implementation

- `java/platform-fabric/src/shared/java/mcai/fabric/FabricWorldOps.java`
  - Use `blockStateAt()` as the `DeepRead.Source`.
  - Add entity-box helper: load needed chunks, exclude players, return
    `DeepRead.EntityRow` rows bounded by `DeepRead.ENTITY_LIMIT` with total.
  - Add biome sampling at the box mid-height using `ServerWorld.getBiome(...)`
    and registry ids.
- `java/platform-fabric/src/shared/java/mcai/fabric/FabricMod.java`
  - Build `Providers.Deep` (`scan`, `block`, `verify` via `DeepRead`) and
    `Providers.MapRead` (`findBlocks`, `entities`, `biome`), marshalling to the
    server thread (`server.execute` + future timeout 5 s, like `heightmapNow`).
  - Embedded wiring: `router.setDeepReader(deep)`,
    `router.setMapReader(mapReader)`, `router.setErrorProvider(executor::recentErrors)`.
  - Broker wiring: `client.setDeepResponder(deep)`,
    `client.setMapResponder(mapReader)`.
- Reuse shared `DeepRead` and `Providers` interfaces; do not duplicate Paper
  logic or change Paper/NeoForge behavior.

### Out of scope

- Fabric `state_edit`/`state_enum`, `nbt_read`/`nbt_write`, `clear_entities`
  remain unsupported (not needed for the benchmark's recon path; record if a
  child hits them).
- The reflection permission bug in `platform-fabric-1.21.2`–`1.21.10` command
  variants is a separate follow-up.

### Verification before benchmark

1. `./gradlew :java:platform-fabric-1.21.11:build` and `remapJar`.
2. Deploy jar to `D:\Desktop\mc-test-fabric\mods\mc-ai-mcp-fabric-1.21.11-v0.17.0.jar`,
   restart Fabric.
3. Via MCP: `session_start` capabilities true; `get_block` at y=92 returns
   `minecraft:grass_block`; `scan_region` shows the flatworld palette;
   `find_blocks` finds grass blocks; `get_entities` returns an empty list;
   `get_biome` returns plains; `verify_plan` passes; finish with
   `session_end keep_blocks=false`.
4. Commit/push to `main`, wait for CI green, update `.agent` journal/HANDOFF/
   JOURNEY. Do not create a release tag unless asked.

## 5. Sandbox and preflight

- Paper: archive the current world (contains the 2026-12-18 v17/v31 builds) to
  `G:\mc-ai-mcp-cold\world-bench-20261218-paper\`, then reset a clean flatworld
  with the same settings as before (bedrock 1 + stone 150 + dirt 5 + grass 1,
  plains, no structures, mob spawning off, keep_inventory).
- Fabric: verify the world is still clean (sessions reverted after the failed
  Fabric round).
- Run servers one at a time (both use game port 25565 and embedded MCP 8877):
  Paper for Round 1, Fabric for Round 2.
- Per round: forceload both sites, `time set noon`, weather clear, freeze
  `advance_time`/`advance_weather`; remove forceload after capture.
- Sites: 96×96 extent, y 93..156, surface y=92, origins unchanged:
  A `(-176, 93, -112)`, B `(16, 93, -112)`; gap 96 blocks.
- Preflight gate before each round: Fabric fix verified (as applicable),
  capabilities/tools work, RCON, both skill snapshots available, owner effort
  set, owner says "เริ่มได้".

## 6. Timing, error handling, and fairness

- Base duration: **45 minutes per round** (Paper 45 + Fabric 45 = ~90 minutes
  nominal); both children start together; stop early if both finish.
- Provider or runtime error on either side:
  1. Pause both clocks.
  2. Clear only the affected site (`session_end keep_blocks=false`; verify the
     site is flat/clean).
  3. Send a fresh restart prompt to the **same child** via
     `send_message_to_chat_session` (keeps effort High): state that the world
     was cleared, start over from zero, ignore/overwrite previous block state.
  4. Reset that side's timer to 45:00; the other side resumes its remaining
     time.
  5. Max 2 retries per side; a third failure stops the round and asks the owner.
- Record every attempt in `attempt-log.json` (time, error evidence, active time,
  retry count). Error retries may extend a round beyond 45 minutes; total both
  rounds is >= 90 minutes.
- No separate one-time continuation rule; all fatal errors follow the restart
  rule above.
- Blind labels are randomized per round; the mapping is stored in
  `blind-map.json` and hidden from judges.
- Judging is blind, image-only, with no tools; `workspaceId: null`. Same rubric:
  10 aspects (1–10, 2 decimals), overall, pairwise per-aspect/overall winner and
  % better, improvement notes. J3 shares a different provider/model from the
  Tokenrouter builder; record any remaining judge caveats.

## 7. Capture and judging

- Real Minecraft client capture (HUD hidden), same camera rig protocol as the
  2026-12-18 round: 4 elevated corners, 4 side elevations, aerial, interior
  views at multiple heights (add upper-interior views for tall volumes; keep
  identical camera positions/heights for both sites within a round), and MCP
  `capture_view` topdown PNG.
- Retry captures until color/black-frame checks pass; if a view cannot be
  captured, fall back to topdown and record the limitation.
- Contact sheets: ≤3 images per build; judges see anonymized labels A/B.
- Judges per round:
  - J1 `gpt-6-luna` High.
  - J2 `gemini-helium` Medium (smoke test passed; fallback 3.8 → 3.7).
  - J3 Deepseek Flash 1214 Sandbase High (fallback Tokenrouter).
- If a judge errors, try its fallback chain; if all options fail, stop and ask
  the owner (do not silently drop a judge).

## 8. Artifacts and deliverables

- Spec: this file (`docs/specs/2026-12-19-benchmark-v32-v31-design.md`).
- Implementation plan (after spec approval): `docs/superpowers/plans/2026-12-19-benchmark-v32-v31.md`.
- Fabric fix commit on `main` + CI green + deployed test jar.
- Benchmark artifacts: `.agent/benchmark/2026-12-19/`
  - `PLAN.md`, `BRIEFS/round1.md`, `BRIEFS/round2.md`, prompts
  - `paper/`, `fabric/` screenshots/sheets/topdowns
  - `judges/J1.json`, `J2.json`, `J3.json`, `aggregate.json`, `blind-map.json`,
    `attempt-log.json`, `REPORT.md`
  - backup copy at `G:\mc-ai-mcp-cold\bench-20261219\`
- Cleanup: save-all, stop server, remove forceloads, delete local v31/v32 skill
  copies, keep worlds, update `.agent` journal/HANDOFF/JOURNEY; do not edit the
  skill for v33 until the owner reviews the report.

## 9. Acceptance criteria

- Fabric: required capabilities true; all six read tools succeed against the
  flatworld; CI green; no secret in commits/logs.
- Benchmark: preflight evidence saved; both rounds completed or stopped with a
  recorded owner decision; capture/transcript/no-peek checks done; judge JSON
  parsed; aggregate recomputed from judge scores; report includes scores,
  pairwise %, retry/caveat log, and improvement notes.
- Handoff: journal event + HANDOFF + JOURNEY updated at each milestone; G cold
  backup exists.

## 10. Risks and caveats

- n=1 build per skill per brief: results are directional, not statistically
  conclusive.
- Image-only judging; framing/camera limitations apply similarly to both sides.
- Retried children keep the failed attempt in context (recorded caveat).
- Shared Fabric module must still compile across Fabric 1.21.x variants; CI
  full build verifies.
- Tokenrouter provider instability is mitigated by the retry rule but can still
  extend wall-clock time.
- No secrets, tokens, or personal data in artifacts, logs, commits, or journal.
