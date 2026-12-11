# Access modes (v0.15.0)

One policy surface decides who may approve mutating work. The mode applies to
direct mutating tool calls; the deny-list and plan hard limits stay a hard floor
in **every** mode.

## Modes

| Mode | Direct world ops / spawns | Direct actions | NBT write | Human approval |
|---|---|---|---|---|
| `askeverytime` | rejected (`needs_plan`) — use `submit_plan` | rejected (`needs_plan`) — plan items | rejected — plan NBT writes only | requester clicks ACCEPT in chat (TTL 120 s) |
| `autoapprove` | rejected (`needs_plan`) — plans execute immediately | plan items only | plan NBT writes only | none (server approves the plan) |
| `fullaccess` | allowed | allowed | allowed (deny-list + always-denied keys still apply) | none |

Notes:

- `askeverytime`/`autoapprove` keep the plan as the audit unit; `fullaccess` is
  the v0.14.x direct-call behavior. `confirm` never bypasses the gate.
- `session_start` requires `requester` (an online player name) in
  `askeverytime` — code `requester_required` / `requester_unknown`. Validate the
  name with `get_players` first. The requester receives the ACCEPT/CANCEL prompt.
- Gated direct calls: `set_block`, `fill_box`, `replace_blocks`,
  `clone_region`, `paste_template`, `save_template`, `clear_foundation`,
  `wall_run`, `floor_slab`, `undo_last`, `apply_ops`, `compose_zone`,
  `spawn_armor_stand`, `spawn_display`, `spawn_item_frame`, `summon_mob`, the six
  action tools, `set_nbt`, and `plan_layout` with `apply:true`. Reads stay
  allowed.

## Default and precedence

Since **v0.15.0 the default is `askeverytime`** (v0.14.x configs without
`access-mode` land here after upgrade). Precedence: env `MC_AI_ACCESS` >
`config.properties` `access-mode` > default.

| Runtime | Key |
|---|---|
| Paper / Fabric / NeoForge | `access-mode=<askeverytime\|autoapprove\|fullaccess>` in `config.properties`; env `MC_AI_ACCESS` wins |
| MCP server (broker) | env `MC_AI_ACCESS` |
| Bedrock behavior pack | not implemented; the pack reports `nbt_read/write=false` and broker plans use the broker mode |

Unknown values fall back to the default. The mode source is reported as
`env`, `file` or `default`.

## Command: `/aibuild access`

```
/aibuild access                               # print effective mode + source
/aibuild access <askeverytime|autoapprove|fullaccess>
```

Op-only (same permission as the other `/aibuild` admin commands). Changing the
mode writes `access-mode` to `config.properties`, applies **live** (no restart;
the router reads the mode per call), and emits one INFO audit line:

```
access mode fullaccess -> askeverytime by <actor>
```

When `MC_AI_ACCESS` is set, it keeps winning over the file and the chat reply
adds `- MC_AI_ACCESS overrides config.properties`.

## Plan approval flow (askeverytime)

1. The agent calls `submit_plan` with `summary`, optional `ops` or
   `ops_batches` (each batch <= 256 ops), up to 16 typed `actions` and up to 16
   `nbt` writes. One pending plan per session, max 16 plans per session.
2. The server stores the plan in memory and messages the requester:
   summary, counts, TTL, and two Adventure `RUN_COMMAND` buttons —
   ACCEPT `/aibuild plan approve <plan_id>` and CANCEL
   `/aibuild plan deny <plan_id>`. Only the requester or an op may decide.
3. On ACCEPT the **server** executes the stored plan batch by batch through the
   `apply_ops` executor/journal (no approval token is exposed to the client).
   `plan_status` reports `pending|approved|denied|expired|executed|failed` plus
   executed/remaining counters and the first error (never payloads).
4. TTL 120 s: an undecided plan becomes `expired` (also when the requester goes
   offline); nothing executes.

`autoapprove` executes the same `submit_plan` payload immediately (batches,
then NBT writes, then actions; stops at the first error). `fullaccess` still
accepts `submit_plan` for batching but never needs it.

Platform notes: Paper has full clickable chat approval; Fabric/NeoForge print
the prompt with `/aibuildplan approve|deny` commands (no clickable chat); the
**broker bridge has no in-game chat**, so `submit_plan` in `askeverytime`
returns `approval_unsupported` there — use the embedded adapter or switch to
`autoapprove`/`fullaccess`.

## Actions

The six action tools (`teleport_player`, `give_item`, `send_message`,
`set_time`, `set_weather`, `play_sound`) are **on by default since v0.15.0** in
every mode. In `askeverytime`/`autoapprove` they are plan items; `fullaccess`
executes them directly. An operator can set `enable-actions=false` (env
`MC_AI_ENABLE_ACTIONS=false`) to disable them everywhere on that adapter; calls
then fail with `actions_disabled`. See [actions.md](actions.md).

## Deny-list floor

The block deny-list (default `minecraft:bedrock`, `minecraft:barrier`,
`minecraft:command_block`) and the fixed NBT floor (structure/jigsaw block
entities) apply in every access mode, including `fullaccess`, and cannot be
overridden by plans, `confirm`, or mode switches. See
[deny-list.md](deny-list.md) and [nbt.md](nbt.md).

## Audit

- Mode switch: one INFO line with old/new mode and actor.
- Plan lifecycle: submit, approve, deny, expire (per plan id; no payloads).
- NBT writes: target, size, hash — never contents.
- Actions: one line per call, unchanged format.
