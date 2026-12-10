# Denied blocks (v0.13.0)

A user-configurable deny-list of block ids that build ops must never place.
Default:

```
minecraft:bedrock,minecraft:barrier,minecraft:command_block
```

The list is enforced in **two layers** on every block-placing path:

1. **MCP layer 1 (before enqueue)** — fast rejection, no queue slot consumed.
2. **Adapter apply (layer 2)** — the op is checked again when it reaches the
   world, so a layer-1 bypass, a stale list, or a direct queue write still
   cannot place a denied block.

A rejected op returns error code **`denied_block`** with the offending id in the
message (`denied_block: minecraft:bedrock`). `get_status` and adapter
capabilities are unchanged.

## Where the list lives

| Runtime | Key | Notes |
|---|---|---|
| Paper / Fabric / NeoForge | `denied-blocks` in `plugins/mc-ai-mcp/config.properties` (Paper) or `config/mc-ai-mcp/config.properties` (Fabric/NeoForge) | comma list; env `MC_AI_DENIED_BLOCKS` wins |
| Bedrock behavior pack | `deniedBlocks` in `scripts/config.js` | pack dynamic property `mcai:denied_blocks` (comma list) wins; value `none` disables |
| MCP server (layer 1) | env `MCP_DENIED_BLOCKS` (comma list) | process-wide snapshot used by the validator; omitted -> same default |

An **empty value** (`denied-blocks=`, empty env, `deniedBlocks: []`, or
`mcai:denied_blocks=none`) disables the list explicitly. Omitting the key keeps
the default three ids.

The Java adapters precompute the list into a `Set` on config load/reload, so the
per-op cost is one hash lookup (no per-op list scan).

## Commands (Java adapters)

```
/aibuild config deny list
/aibuild config deny add <namespace:path>
/aibuild config deny remove <namespace:path>
```

Changes are persisted to `config.properties` immediately and applied live to the
executor and the embedded MCP router (no restart). Ids must be lowercase
`namespace:path` (e.g. `minecraft:tnt`, `modid:block_name`); invalid ids are
rejected with a usage line. Bedrock has no chat command — edit `config.js` or set
the pack property and restart the server.

## What is checked

| Path | Layer 1 | Adapter apply |
|---|---|---|
| `set_block` | `block` | `block` |
| `fill_box` | `block` | `block` |
| `wall_run` / `floor_slab` (sugar -> `fill_box`) | `material` | compiled `block` |
| `replace_blocks` | `to` (replacing a denied block *away* stays allowed) | `to` |
| `apply_ops` | every inner op via the same validator | every inner op |
| `paste_template` / `compose_zone` | not in the call (only the template name) — adapter-side only | every stored template op's block |
| `plan_layout apply=true` | compiled ops through `apply_ops` | same as `fill_box` |

Not blocked: `clone_region` copies existing world data verbatim (moving a
bedrock block that already exists is not a placement of a new id), and
decoration items (`spawn_item_frame`/`spawn_display` item stacks) are not world
blocks. Use `clear_foundation` or `replace_blocks` to remove denied blocks that
already exist.

## Notes

- Block *states* do not matter: `minecraft:command_block` with any state is
  denied by id.
- The MCP-server list is a per-process snapshot (`MCP_DENIED_BLOCKS`). When it
  differs from the adapter list, the adapter list wins: the adapter check is the
  authoritative one.
- Bedrock enforces the same four ops; a denied paste fails before any block is
  written, and the ack reason is `denied_block:<id>`.
