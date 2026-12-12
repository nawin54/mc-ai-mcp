# Region transforms (v0.16, T-106): copy / paste / move with rotation and mirror

Status: implemented on `feat/v016-region` (embedded Java reference implementation).
Three tools are added on top of the existing `clone_region` / `save_template` /
`paste_template` machinery: **`copy_region`**, **`paste_clipboard`** and
**`move_region`** (44 -> 47 tools).

## Session clipboard

- `copy_region {session_id, box}` snapshots the box into a **per-session clipboard**
  held in adapter memory only (never on disk). Exactly one clipboard per session;
  the next `copy_region` replaces it.
- Each entry stores the block id, its state properties (when the adapter can read
  them, see below) and the position relative to the box minimum.
- The clipboard is cleared by `session_end` (the session lock expiry path also
  drops it because the whole session registry entry ends).
- Volume cap: **262,144 blocks** per clipboard (`REGION_CLIPBOARD_MAX_VOLUME`),
  matching `DEFAULT_BULK_CALL_CAP`. `copy_region` boxes are also chunk-capped by
  the same per-call volume budget in layer 1.
- State capture: adapters that implement `WorldOps.blockStateAt` (Paper:
  `BlockData.getAsString()`, Fabric: block id + properties) snapshot full block
  states. Other adapters return `null` and the clipboard falls back to bare ids
  (states are lost; this is reported as a `states_lost` warning on paste).

## paste_clipboard

`paste_clipboard {session_id, anchor, rotation=0|90|180|270, mirror=none|x|z,
replace_air_only?}` places the clipboard with its min corner at `anchor`.

- Execution is server-side from the snapshot: the executor transforms the entry
  list once, then writes blocks directly (never N individual `set_block` MCP
  calls). The whole paste is **one journaled op with one undo snapshot** of the
  destination box.
- Rotation is clockwise around +Y when viewed from above; mirror is applied in
  the source frame *before* rotation. `mirror:x` flips east/west, `mirror:z`
  flips north/south.
- The destination box (`anchor` + clipboard dimensions) must stay inside the
  session extent and within the volume budget; otherwise the op is rejected
  (`out_of_extent`, `op_too_large`).
- Deny-list: if any snapshot entry is a denied block the paste is rejected
  before any write with `denied_block:<id>:<index>` (index = entry order
  x,y,z with z fastest). Nothing is placed silently.
- `replace_air_only: true` skips cells whose current block is not air.

### State mapping (rotation / mirror)

Supported property transforms (`RegionTransforms`):

| property | rotate 90/270 | rotate 180 | mirror x / z |
|---|---|---|---|
| `facing` (N/E/S/W) | N->E->S->W | N<->S, E<->W | x: E<->W; z: N<->S |
| `axis` (x/y/z) | x<->z | unchanged | unchanged |
| `rotation` (0..15, banners/signs) | +4 / +12 mod 16 | +8 mod 16 | x: (8-v) mod 16; z: (-v) mod 16 |
| `shape` (stairs) | unchanged | unchanged | `left`<->`right` (inner/outer kept) |
| `shape` (rails) | north_south<->east_west; ascending swaps N/S or E/W | unchanged | rail shape unchanged (all shapes are axis-aligned) |
| `hinge` (doors) | unchanged | unchanged | `left`<->`right` |
| `north/east/south/west` booleans (fences, walls) | keys permute | N<->S, E<->W | x: E<->W; z: N<->S |
| `half`, `open`, `powered`, `waterlogged`, `up`, `type`, `face`, `in_wall`, `snowy`, `lit`, `age`, `level`, ... | unchanged | unchanged | unchanged |

Identity properties are preserved verbatim (they do not depend on the
horizontal frame).

Any other property that would need to change under a rotation/mirror is
**never guessed**: the paste is rejected with
`state_unsupported:<block>:<property>` and reports the entry index. With
`rotation=0` and `mirror=none` every state is copied verbatim. Blocks whose type
has no entry in the table but carry states are treated as unsupported (strict
mode); the error code is documented here and lists the offending
block/property.

Rotation/mirror of block *types* is not attempted (no red->blue palette swaps,
no stairs<->slab family mapping).

## move_region

`move_region {session_id, src box, dst anchor, delete_source:true}` is compiled
into **three journaled ops in order**:

1. `copy_region` of `src` (clipboard tagged with a generated `move_id`),
2. `paste_clipboard` at `dst` (rotation 0, no mirror) with the same `move_id`,
3. `move_clear` of `src` guarded by `move_id`.

The clear op only runs when the tagged paste succeeded; if the paste is
rejected (deny-list, unsupported state, extent) the source is left intact
(`move_aborted`). Layer 1 validates what is knowable without reading the world
(src box and dst box extents, volumes, `delete_source`); the reply for a
layer-1 failure is the partial shape
`{executed, error_index, error, remaining}` used by `apply_ops`.
Undo: the paste pushes a destination snapshot and the clear pushes a source
snapshot, so `undo_last {ops:2}` restores both halves (one `undo_last` reverts
the clear first).

Only `delete_source=true` is accepted in v1 (cut semantics); a copy-only move is
`copy_region` + `paste_clipboard`.

## Constraints (v1)

- Source, destination and clipboard live inside **one session extent**; no
  cross-session moves. No free-form selections or brushes.
- The clipboard is memory-only and cleared on `session_end`.
- Deny-list is a hard floor on placement (checked again at apply time).
- `move_region` does not validate clipboard contents at layer 1 (the clipboard
  is produced by the first journaled stage); the guarded clear keeps the source
  safe when the paste fails.
- Broker (TS) mode: the three tools are **registered** with schemas and
  descriptions, but handlers return `region_unsupported` in v1. The embedded
  Java adapters are the reference implementation. Diagnostics use the same
  error code.

## Limits

| item | value |
|---|---|
| clipboard volume | 262,144 blocks |
| per-call bulk budget (layer 1) | `DEFAULT_BULK_CALL_CAP` = 262,144 |
| snapshots per paste / clear | 1 each |
| move ops per call | 3 (copy, paste, clear) |
| rotations | 0, 90, 180, 270 (clockwise) |
| mirrors | none, x, z |
