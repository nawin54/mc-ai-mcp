# NBT access (v0.15.0)

Two tools read and write raw NBT (SNBT text) on entities and block entities.
Writes are gated by the [access mode](access.md); reads are always allowed on
adapters that advertise the capability.

## Tools

| Tool | Input | Notes |
|---|---|---|
| `get_nbt` | `{session_id, target: "entity"\|"block_entity", uuid?\|pos?, path?}` | read-only; entity by `uuid` or `pos`, block entity by `pos`; optional dotted `path` projects a subtree; returns `{target, format:"snbt", nbt, bytes, hash}` |
| `set_nbt` | `{session_id, target, uuid?\|pos?, nbt (SNBT), merge?}` | `merge` (default `true`) merges maps; `replace:true` overwrites and is **`fullaccess` only**; returns `{target, merge, bytes, hash}` |

Caps (both tools): SNBT payload **<= 32 KB**, nesting **depth <= 32** (codes
`nbt_too_large`, `nbt_too_deep`). Targets must be inside the session extent
(or spawned by the session); player NBT is never exposed.

## Denied targets and keys

The write deny floor applies in **every** mode, `fullaccess` included:

- Block entities on the block deny-list (default `minecraft:bedrock`,
  `minecraft:barrier`, `minecraft:command_block`) -> `denied_nbt`.
- Fixed NBT floor: `minecraft:structure_block`, `minecraft:jigsaw` -> always denied.
- Always-denied keys (any mode): `Command`, `clickEvent`/`ClickEvent`,
  `hoverEvent`/`HoverEvent`, `URL`, `pages`/`filtered_pages`, `Trusted`, `Lock`,
  `author`, `Bukkit.update`, `Brain`, `SpawnData`, `entity`, `Entities`, `UUID`,
  `id` -> `denied_nbt`. These spread beyond the bounded NBT surface (commands,
  external links, entity retargeting).

## Mode gating

| Mode | Direct `set_nbt` | Writes inside `submit_plan` |
|---|---|---|
| `askeverytime` | `needs_plan` | allowed, **plan allowlist only**; approver clicks ACCEPT |
| `autoapprove` | `needs_plan` | allowed, plan allowlist only; executes immediately |
| `fullaccess` | allowed (deny floor above still applies) | allowed |

Plan allowlist (top-level keys, <= 16 writes per plan): `CustomName`,
`CustomNameVisible`, `PersistenceRequired`, `NoAI`, `Silent`, `Invulnerable`,
`Attributes`, `Item` (item `display` components). Any other key needs
`fullaccess`; plan writes always merge (`merge:false` -> `schema`).

## Adapter capabilities

| Adapter | `nbt_read` | `nbt_write` | Notes |
|---|---|---|---|
| Paper-family main jar (1.21.x + 26.x) | `true`* | `true`* | NMS reflection (Mojang mappings); *true when the startup probe resolves, otherwise both stay false and an INFO line explains it; verified on Paper 1.21.x |
| Paper legacy 1.16.5 / 1.18.2 / 1.20.1 | `false` | `false` | bridge not wired on legacy NMS |
| Fabric 1.16.5–26.x, NeoForge 21.x–26.x | `false` (best-effort, off in v0.16.0) | `false` | capability flags stay false; nothing is advertised |
| Bedrock BDS | `false` | `false` | scripts have no NBT path |

When the adapter capability is false the tools return **`nbt_unsupported`**
(`adapter does not support get_nbt/set_nbt (requires NMS access)`); broker mode
checks the same capability flags, so the code is identical on both paths. A
plan containing NBT writes on a capability-off adapter fails at the NBT step
with `nbt_unsupported`.

## Audit and logging

Every write audits **target, size and SHA-256 hash only** — NBT contents never
enter audit lines, plan status replies, or errors. `plan_status` is bounded to
counters plus the first error and never echoes SNBT. Reads are not audited
line-by-line (they are read-only and bounded by the same caps).
