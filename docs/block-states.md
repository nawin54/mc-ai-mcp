# Block states (v0.16)

Debug-stick-style block **state** editing for one block, separate from NBT.
Tool count: 47 -> 49 (`edit_block_states`, `list_block_states`).

`set_block` / `fill_box` / `replace_blocks` / `paste_clipboard` already accept
full state maps. The new pair adds a *partial* patch (id-preserving) and a
registry catalog of valid properties/values, so an agent no longer has to
guess `facing=...` / `half=...` values.

## `list_block_states`

```
list_block_states {"block":"minecraft:oak_stairs"}
```

- No `session_id`; read-only (same shape as `search_registry`).
- Reply: `{block, properties:[{name, values:[...]}], value_limit, truncated_values?}`.
- Bounded: at most 32 properties and 64 values per property; value strings are
  lower-case and capped at 64 chars. `truncated_values` lists property names
  whose value list was cut.
- `unknown_block` when the id is not a block; `state_unsupported` when the
  adapter cannot enumerate (see capability matrix).

## `edit_block_states`

```
edit_block_states {"session_id":"<uuid>","pos":[x,y,z],
                   "states":{"facing":"south"},"merge":true}
```

Semantics:

1. Read the current block (`id` + **all** current states) inside the session extent.
2. Reject `minecraft:air` and deny-listed ids with `not_editable`.
3. Validate every patch key against the adapter block-state registry:
   unknown property or value -> `state_invalid` naming block and property
   (`block=minecraft:oak_stairs property=facing value=sideways ...`).
   `merge:false` is rejected (`schema`); v1 only patches.
4. Merge the patch into the current states (`id` is preserved; other properties
   keep their current values) and enqueue **one** `set_block` journal op with the
   merged map, through the existing validate/journal/quota path. One
   `undo_last` reverts the edit exactly (single-cell snapshot stores the full
   state string on Paper).
5. Reply: `{pos, block, before:{id,states}, after:{id,states}, changed:[keys],
   seq, ticket_id}`.

Limits: patch <= 32 keys, property name `[a-z0-9_]{1,32}`, value string <= 64.
The fine-edit quota (default 512/session) applies because the underlying op is
`set_block`.

Audit: one INFO line per edit
`state audit: who=... session=... pos=x,y,z block=... changed=k1,k2 seq=...`
(keys only, never values).

No NBT is read or written; block-entity NBT stays on `get_nbt` / `set_nbt`.

## Capability matrix (v0.16)

| Adapter | apply `states` (set_block/fill) | `edit_block_states` | `list_block_states` | session caps |
|---|---|---|---|---|
| Paper (embedded) | yes | yes (live registry) | yes (live registry) | `state_edit`, `state_enum` |
| Fabric / NeoForge (embedded) | yes (best-effort parse) | `state_unsupported` (v0.16) | `state_unsupported` (v0.16) | false |
| Bedrock (broker v1) | no | `state_unsupported` | `state_unsupported` | false |
| Broker mode (TS, v1) | agent-side | `state_unsupported` (documented) | `state_unsupported` (documented) | false |

Paper reads the live registry through `CraftBlockData#getState()` and NMS
`StateHolder#getProperties()` / `Property#getName()` / `Property#getPossibleValues()`
(method-name reflection, soft-fail; per-block describe cache capped at 256).
Fabric/NeoForge already parse states at write time; exposing the new tools there
is a later wiring task, so those adapters answer `state_unsupported` instead of
silently skipping validation.

## Error codes

| Code | When |
|---|---|
| `schema` | malformed pos/states, >32 keys, value >64 chars, `merge:false` |
| `session_inactive` | session missing/expired |
| `out_of_extent` | pos outside the session extent |
| `state_unsupported` | adapter has no block-state registry (session cap `state_edit`/`state_enum` false) |
| `not_editable` | air, deny-listed block id, or unresolvable block id |
| `state_invalid` | unknown property or value for this block id |
| `fine_edit_quota` | 512 set_block calls/session exhausted |
| `unknown_block` | `list_block_states` id is not a block |

## Examples

```
list_block_states {"block":"minecraft:oak_stairs"}
-> {"block":"minecraft:oak_stairs","properties":[
     {"name":"facing","values":["north","east","south","west"]},
     {"name":"half","values":["top","bottom"]},
     {"name":"shape","values":["straight","inner_left","inner_right","outer_left","outer_right"]},
     {"name":"waterlogged","values":["true","false"]}]}

edit_block_states {"session_id":"...","pos":[1,64,1],"states":{"facing":"south"}}
-> {"pos":[1,64,1],"block":"minecraft:oak_stairs",
    "before":{"id":"minecraft:oak_stairs","states":{"facing":"east","half":"top",...}},
    "after":{"id":"minecraft:oak_stairs","states":{"facing":"south","half":"top",...}},
    "changed":["facing"],"seq":12,"ticket_id":"...:12"}

edit_block_states {"...","states":{"facing":"sideways"}}
-> {error:"block=minecraft:oak_stairs property=facing value=sideways ...", code:"state_invalid"}
```
