# Clear entities (v0.17.0)

`clear_entities` removes non-player entities inside the session extent (or a
`box`) filtered by entity type. It exists for cleanup after terrain prep:
breaking trees/blocks leaves item drops and XP orbs, and mobs buried by placed
blocks suffocate and drop items. Tool count: 49 -> 50.

## Tool

| Tool | Input | Notes |
|---|---|---|
| `clear_entities` | `{session_id, box?, types?, include_named?, limit?}` | mutating; returns `{removed, by_type, truncated}` |

## Parameters

| Param | Type | Default | Notes |
|---|---|---|---|
| `session_id` | uuid | required | active session |
| `box` | `{min:[x,y,z],max:[x,y,z]}` | session extent | must be inside the session extent (`out_of_extent`) |
| `types` | array of 1..32 namespaced entity ids | `["minecraft:item","minecraft:experience_orb"]` | trimmed and lower-cased; invalid id -> `schema` |
| `include_named` | boolean | `false` | when false, entities with a custom name are kept |
| `limit` | integer 1..512 | `256` | max entities removed per call; more matches -> `truncated:true` |

## Safety

- **Players are never removed** (`Player` entities are skipped).
- **Named entities are preserved** unless `include_named:true` (an entity with
  a custom name set is kept).
- Only entities whose type is in `types` are removed; everything else is left
  alone. The default types only touch item drops and XP orbs - decorations
  (armor stands, item frames, displays) are untouched unless their types are
  listed.
- Matching is by block position inside the box (inclusive) and exact entity
  type id (`minecraft:item`, `minecraft:zombie`, ...).
- Chunks in the box are loaded before scanning.
- The call is **not journaled**: `undo_last` does not restore removed entities,
  and `session_end` does not bring them back. Removed drops/orbs/mobs are gone.
- `truncated:true` means more matching entities were found beyond `limit`; call
  again (or raise `limit`) to remove the rest.

## Access mode gating

`clear_entities` is a mutating tool and is access-gated like the other mutating
tools: a direct call outside `fullaccess` returns **`needs_plan`**. It is not a
plan op in v0.17.0 (plans accept batch ops, the six action tools and NBT
writes), so use `/aibuild access fullaccess` to call it directly.

## Examples

```
clear_entities {"session_id":"<uuid>"}
-> {"removed":42,"by_type":{"minecraft:item":40,"minecraft:experience_orb":2},"truncated":false}

clear_entities {"session_id":"<uuid>",
                "box":{"min":[-1800,70,-300],"max":[-1641,170,-221]},
                "types":["minecraft:zombie","minecraft:cow"],
                "include_named":false,"limit":64}
-> {"removed":3,"by_type":{"minecraft:zombie":2,"minecraft:cow":1},"truncated":false}
```

## Adapter support (v0.17.0)

| Adapter | `clear_entities` | Notes |
|---|---|---|
| Paper embedded (1.21.x + 26.x) | yes | reference implementation (Bukkit `world.getEntities()`) |
| Paper legacy 1.16.5 / 1.18.2 / 1.20.1 | yes | shared plugin source |
| Folia embedded | `entity_clear_unsupported` | entity-clear provider disabled on Folia |
| Fabric / NeoForge embedded | `entity_clear_unsupported` | v0.17.0 |
| Bedrock (broker) | `entity_clear_unsupported` | v0.17.0 |
| Broker mode (TS) | `entity_clear_unsupported` | handler returns the code in v0.17.0 |

## Error codes

| Code | When |
|---|---|
| `schema` | `types` not 1..32 valid namespaced ids, `limit` outside 1..512, malformed box |
| `session_inactive` | session missing/expired |
| `out_of_extent` | box outside the session extent |
| `needs_plan` | direct call outside `fullaccess` |
| `entity_clear_unsupported` | adapter has no entity-clear provider (broker, Fabric/NeoForge, Bedrock, Folia) |

## When to use

- After terrain prep, `clear_foundation` or `move_region` when broken blocks
  leave item drops or XP orbs behind.
- To remove mobs trapped or suffocating inside placed blocks.
- Before `verify_plan` / `capture_view` when leftover entities clutter the
  build area.

Use `get_entities` first to inspect what is there, scope the cleanup with
`box`, and list specific mob types in `types`. Set `include_named:true` only
when intentionally removing named entities (pets, named mobs, named
decorations).
