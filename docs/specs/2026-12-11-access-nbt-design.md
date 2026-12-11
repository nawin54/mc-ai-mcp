# v0.15.0 — Access modes, NBT access, and in-game plan approval

Status: **DRAFT for owner review** (2026-12-11). No implementation starts before this
spec is reviewed and a plan is written from it.

Owner decisions captured (2026-12-11):
- Access levels: `/aibuild access <askeverytime|autoapprove|fullaccess>`, set by an op.
- NBT: read **and write**, write gated by the access level.
- Registry IDs: block, entity, item, dimension.
- Approval notifications appear in the Minecraft chat of the player who ordered the build;
  the agent must ask the owner who that in-game player is.
- `actions` default **true** in every mode; deny-list and hard limits remain a hard floor.
- The server never calls an LLM; planning stays on the AI-host side.

## 1. Goals / non-goals

Goals:
- One policy surface (`access`) that decides who approves mutating work, replacing the
  ad-hoc combination of `enable-actions` + `ai-approval` for new flows.
- Read/写 NBT of entities and block entities, with the same policy gate.
- Registry search coverage for item and dimension ids (Paper-first).
- In-game ACCEPT/CANCEL for agent-submitted plans, delivered to the requesting player.

Non-goals:
- Raw NBT on Bedrock (capability `nbt_read/write=false`).
- Arbitrary server-side scripting or free-form commands.
- LLM calls inside the server.
- Changing deny-list semantics: bedrock/barrier/command_block stay blocked in every mode.

## 2. Mode semantics (approval flow)

| Mode | World ops / entity spawns | NBT write | Actions | Human approval |
|---|---|---|---|---|
| `askeverytime` | only via an **approved plan** (direct calls -> `needs_plan`) | only inside an approved plan, allowlisted tags | only inside an approved plan | requester clicks ACCEPT in chat |
| `autoapprove` | only via a plan, auto-approved by the server | only inside a plan, allowlisted tags | only inside a plan | none (server auto-approves) |
| `fullaccess` | direct tool calls allowed | direct calls allowed; arbitrary NBT except denied targets | direct tool calls allowed | none |

Notes:
- `askeverytime` and `autoapprove` keep the plan as the audit unit; `fullaccess` is the
  legacy direct-call behavior.
- Deny-list and plan hard limits apply in every mode; `confirm` never bypasses them.
- NBT allowlist for plan-based writes (v0.15.0): `CustomName`, `CustomNameVisible`,
  `PersistenceRequired`, `NoAI`, `Silent`, `Invulnerable`, basic `Attributes` entries,
  and item `display` components. Everything else requires `fullaccess`.
- `actions` availability defaults to true in all modes; the operator can set
  `enable-actions=false`, which disables the six action tools everywhere.

## 3. Policy engine

- Command: `/aibuild access <mode>` (op only, permission level matching existing admin
  commands), `/aibuild access` with no arg prints the effective mode and its source.
- Persisted as `access-mode=<mode>` in `config.properties`; env override
  `MC_AI_ACCESS=<mode>` wins over the file when set.
- Live apply: switching the mode does not require a restart; the router reads the mode
  per call. Switching emits one INFO audit line with old/new mode and the actor.
- Default on upgrade: **`askeverytime`** at release. Sequencing: during v0.15.0
  development the effective default stays `fullaccess` so existing direct flows keep
  working until the plan flow (T-100) is merged; the release commit flips the default to
  `askeverytime` and the release notes call out the change. This is a behavior change
  from v0.14.x. See Open Questions / Decisions.
- Enforcement points: MCP layer-1 validation + router (Java) and the TS broker path must
  return the same codes.

## 4. New tools (40 -> 44)

1. `submit_plan`
   - Input: `{session_id, requester?, summary (<=512), ops_batches? (each <=256 ops),
     actions? (<=16), nbt? (<=16 writes)}`.
   - `askeverytime`: requires `requester` (online player name); creates a pending plan,
     sends the chat prompt, returns `{plan_id, status:"pending", expires_in_s:120}`.
   - `autoapprove`: executes immediately in batches, returns
     `{plan_id, status:"executed", executed, remaining, batches}`.
   - `fullaccess`: not required; plans are still accepted for batching.
2. `plan_status`
   - Input: `{plan_id}`; returns `pending|approved|denied|expired|executed|failed`
     plus executed/remaining counts and the first error (bounded, no payload echo).
3. `get_nbt`
   - Input: `{session_id, target:"entity"|"block_entity", uuid?|pos?, path?}`.
   - Returns SNBT text or a JSON projection, size-capped (<=32KB), depth-capped (<=32).
   - Read-only; capability `nbt_read`.
4. `set_nbt`
   - Input: `{session_id, target, uuid?|pos?, nbt (SNBT, <=32KB), merge:boolean}`.
   - Gated per mode; deny-list block entities -> `denied_nbt`; capability `nbt_write`.
   - Audit records target/size/hash only; NBT contents are never logged.

`search_registry` gains `kind: item|dimension` (existing block|entity unchanged).

## 5. Plan approval UX (askeverytime)

- `session_start` gains optional `requester`. Required when mode=`askeverytime`
  (error `requester_required`). The agent must ask the owner for the in-game player name
  and validate it with `get_players` before submitting.
- Chat prompt to the requester: plan summary, op/batch counts, TTL, and two clickable
  buttons (Adventure `RUN_COMMAND`): ACCEPT `/aibuild plan approve <id>` and CANCEL
  `/aibuild plan deny <id>`. Only the requester or an op may click.
- TTL 120 s; on expiry the plan becomes `expired` and the message is edited/removed when
  the server supports it.
- On ACCEPT the **server executes** the stored plan batch-by-batch (same executor and
  journal as `apply_ops`), so no approval token is exposed to the client (no TOCTOU).
- If the requester goes offline before approval, the plan expires; `plan_status` reports
  the reason.
- If the requester declines, nothing executes; the denial is audited.

## 6. NBT access details

- Read targets: entity by `uuid` or `pos`; block entity by `pos` (inside session extent).
- Write targets: same; entity must be inside the extent or spawned by the session.
- Denied targets: block entities whose block id is on the deny-list (default
  bedrock/barrier/command_block), plus structure/jigsaw blocks as a fixed floor.
- Size/depth caps as above; `merge` merges maps, `replace` overwrites (replace is
  `fullaccess` only).
- Adapter capabilities: Paper `nbt_read=true, nbt_write=true` (NMS, Mojang mappings);
  Fabric/NeoForge 1.21.x best-effort (documented per build); Bedrock both false.

## 7. Registry expansion

- `search_registry kind=item`: Paper `Registry.ITEM` / Material names; Bedrock static
  best-effort list (`registry_search=false`).
- `search_registry kind=dimension`: Paper dimension keys (`minecraft:overworld`,
  `the_nether`, `the_end`, datapack dimensions when available); Bedrock static.
- Pagination, substring match and `limit<=50` unchanged.

## 8. Data model and lifecycle

- In-memory per session: ordered map of plans (max 16), each with items, status,
  timestamps, TTL and result counters. Cleared on `session_end`.
- Plan payloads are not persisted to disk; the session journal keeps executed ops as today.
- `plan_status` responses are bounded (counts + first error), never echo NBT/op payloads.

## 9. Security and audit

- Op-only mode switching; env override wins; every switch audited.
- Deny-list is a hard floor in all modes (placement and NBT targets).
- Typed arguments only; no free-form command string anywhere.
- Audit lines: mode changes, plan submit/approve/deny/expire, NBT writes
  (target/size/hash), and all six actions (unchanged format).
- Rate limits: 1 pending plan per session at a time; max 16 plans per session; TTL applies.

## 10. Adapter matrix

| Feature | Paper 1.21.x | Fabric/NeoForge 1.21.x | Bedrock |
|---|---|---|---|
| access modes | full | full | policy in pack config (map modes best-effort) |
| plan approval chat | full (Adventure) | best-effort (server chat API) | not supported (no clickable chat) |
| NBT read/write | full | best-effort (capability flags) | false |
| registry item/dimension | full | registry-dependent | static lists |

## 11. Testing

- Unit: mode transitions; `needs_plan` vs direct; plan state machine (pending ->
  approved/denied/expired -> executed/failed); requester binding; NBT caps/deny;
  no payload in audit/status.
- Parity: Java router and TS broker return the same codes/results.
- Live Paper gate: askeverytime plan accepted/denied/expired; autoapprove executes;
  fullaccess direct; NBT read/write on cow and chest; command_block NBT denied;
  registry item/dimension queries; actions in plans.
- Owner prompt update: new `/aibuild access` steps + chat ACCEPT/CANCEL evidence.

## 12. Rollout

- Version v0.15.0; docs: `docs/adapters/access.md`, `docs/adapters/nbt.md`, README tool
  table 44, skills repo refresh; release notes call out the default-mode change and the
  `enable-actions` default remaining true.
- Backward compatibility: v0.14.x configs keep working; without `access-mode` the server
  uses the new default (`askeverytime`) and `enable-actions` defaults to true.

## 13. Decisions (2026-12-11 overnight, reversible on owner review)

The owner asked to proceed with v0.15.0 overnight. The following recommended answers are
adopted for implementation; change them in this section if the morning review disagrees:

1. Default access mode: `fullaccess` during development, **`askeverytime` in the release
   build** (safe default; release notes call it out).
2. NBT allowlist for plan-based writes: the v0.15.0 list in section 2 (CustomName,
   CustomNameVisible, PersistenceRequired, NoAI, Silent, Invulnerable, basic Attributes,
   item display components); everything else needs `fullaccess`.
3. Plan TTL: 120 s for access-mode approval; the direct-AI preview keeps its 60 s.
4. Actions inside plans for `askeverytime`/`autoapprove`: yes (actions are plan items);
   `fullaccess` executes them directly. `enable-actions` default flips to true only in the
   release build (v0.15.0), together with the release notes.
