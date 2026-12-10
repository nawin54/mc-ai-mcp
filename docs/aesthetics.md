# Building aesthetics — a practical guide for AI builders

Read this in Thai: [aesthetics.th.md](aesthetics.th.md)

This guide is the canonical, human-readable version of the `build-aesthetics`
skill, which ships in the separate **mc-ai-mcp-skill** repository (folder
`build-aesthetics/`). It explains the rules; the skill bundle carries the same
rules in operational form plus a tool map and worked, op-level recipes.

Scope: mc-ai-mcp **v0.13.0 — 40 tools** (the 30-tool core below remains valid; v0.13.0 adds deep reads `find_blocks`/`get_entities`/`get_biome`, `build_guide`, and opt-in actions — see `docs/adapters/`). Every tool name below is real and
callable. Nothing in this guide requires a tool that does not exist; if an
adapter does not support a capability (block states, `spawn_display`,
`fill_box.holes`), the fallback is stated inline.

## Why a playbook

AI builders fail the same way beginners do: they place a final-looking wall in
one pass, in one material, on unblended terrain, and the result reads as
generated. Human builders work in passes — massing, verify, detail, polish —
and they constrain themselves (few materials, fixed proportions, repeated
motifs). This guide encodes the passes and the constraints as the mc-ai-mcp
workflow: rough volumes with `fill_box` / `wall_run` / `floor_slab`,
verification with text tools, and detail applied last as a deliberate wave.

## The build loop

| Phase | What you do | Tools |
|---|---|---|
| 1. Recon | Reserve the site; read terrain, time, and ids | `session_start`, `get_heightmap`, `get_world_state`, `search_registry` |
| 2. Blockout | Massing only: floors, walls, openings | `plan_layout` (dry run) or hand-authored ops |
| 3. Apply | One batch per phase, engine order | `apply_ops` (≤256 ops/call): `clear_foundation` → `floor_slab` → `wall_run` → `fill_box` |
| 4. Verify | PASS/FAIL against the plan, in text | `verify_plan` (block ids only; states ignored) |
| 5. Detail | State blocks + decoration entities | `apply_ops` (`set_block` with `states`), `spawn_armor_stand`, `spawn_item_frame`, `spawn_display`, `summon_mob` |
| 6. Polish | Palette passes and fixes | `replace_blocks`, `undo_last` |
| 7. Evidence | Two screenshots' worth of vision, no more | `capture_view` at the start and end only |

Between phases 2 and 6, read the world with `scan_region` (palette + height
summary), `get_block` (single block + states), and `verify_plan` — text costs a
fraction of a screenshot and is machine-checkable.

## Composition

- **Silhouette before surface.** The build must read at 64+ blocks: vary the
  roofline (gable, chimney, dormer), and break long facades with a projecting
  wing, porch, or tower. A single extruded box is the clearest AI tell.
- **Rule of thirds.** Place the entrance or the dominant feature near 1/3 of
  the facade width. Perfectly centered symmetry reads stamped; asymmetric
  massing reads built.
- **Scale.** 1 block = 1 meter; the player is about 1.8 blocks tall. A cozy
  room is 5–7 blocks across; a hall 9–12. Doors always feel "small" at build
  scale — trust the number, not the intuition.

## Palette discipline

- Choose **3–5 base blocks + 1 accent** before placing anything, and stay
  within that set. Example: stone bricks + andesite + deepslate bricks as base,
  dark oak as accent.
- Create **texture variance without new colors**: stairs, slabs, and wall
  versions of the same material family (e.g. stone bricks with stone brick
  stairs and walls) give depth for free.
- **Avoid noise.** More than about 6 materials on a single facade reads as
  static. Repeat window modules and pilaster rhythms instead of sprinkling
  variety; one accent material per sightline.

## Depth and layering

- **Inset by 1.** Windows sit 1 block behind the wall plane, doors in a
  1-block-deep reveal. Flat facades read as cardboard.
- **Overhang by 1.** Upper floors, eaves, and roof edges extend 1 block past
  the wall below; upside-down stairs under eaves give the shadow line.
- **Frame the openings.** Trapdoors as shutters, stairs as sills and lintels,
  wall blocks with posts — never bare glass floating in a flat wall.

## Lighting design

- Lanterns (or torches early) every **6–8 blocks** along paths, corridors, and
  under eaves. Spacing consistency reads better than fixture variety.
- **Hide the light.** Lanterns under eaves (`hanging: "true"`), light blocks
  recessed behind stairs or slabs, lamps inside canopies. The goal is lit
  surfaces, not visible lamps. Confirm the light block id with
  `search_registry` (kind `block`, query `light`) — Java and Bedrock differ.
- **Night readability.** Walkable interiors and paths should reach light level
  8+; check `get_world_state` and, for exteriors, review once at night with
  `capture_view` if your host supports vision.

## Environment integration

- **Terrain blending.** `clear_foundation` levels the build pad inside the
  session extent only — it is not terrain sculpting. Outside the pad, blend
  with a transition ring (coarse dirt, gravel, andesite, mossy variants)
  instead of a hard cut. Use `get_heightmap` to pick the site; a 1–2 block
  slope into the foundation beats a 6-block cliff.
- **Path edging.** 1-block borders (slabs, stairs, cobble) stop paths
  dissolving into grass; `replace_blocks` grass→path for worn trails; let the
  border curve — perfect rectangles read generated.
- **Foliage.** Cluster, don't sprinkle: 2–3 leaf types per tree mass, bushes at
  corners, flowers in patches. Foliage should overlap the architecture (vines,
  overgrown planters) rather than sit politely beside it.

## Proportions

| Rule | Value | Tool expression |
|---|---|---|
| Floor height | **4–5** blocks floor-to-ceiling plate | `plan_layout` `floor_height: 4–5`; manual walls `wall_run` with the floor row at the base |
| Doorway | **1×2** (width×height) | `wall_run` opening `{width:1, height:2, type:"door"}` |
| Window rhythm | every **3** blocks | `plan_layout` `window_spacing: 3`; manual `openings` at offsets 3, 6, 9… |
| Window size | 2×2 typical; 2 high needs wall height ≥ 3 | `wall_run` `height` ≥ `opening.height + 1` |

In `wall_run`, door openings start at the wall base row and window openings
one row above; both compile into a single `fill_box` + holes op. Set the wall
base one row above the floor block so the door threshold sits flush with the
floor top — a 1-block door lip is the most common proportion bug.

## Detailing pass

After the blockout passes `verify_plan`, add a second, deliberate layer:

- **Fences and walls** as trim and railings.
- **Buttons** at head height as fake hardware, one per 3–4 blocks.
- **Trapdoors** as shutters, floor hatches, and barrel lids.
- **Item frames** (`spawn_item_frame`): maps in shops, one lived-in corner
  per room.
- **Banners** via block states (`minecraft:white_banner`,
  `states: {rotation:"8"}`) beside doors.
- **Armor stands** (`spawn_armor_stand`) with `arms:true`, a pose
  (`standing|sitting|salute|sleeping|reading`), and a `held_item` for guards
  and vignettes.
- **Rule of thumb:** detail the primary sightline (approach + entrance) at one
  element per 3–4 blocks; leave backs and hidden faces plain.

## Workflow hygiene and budgets

| Rule | Why |
|---|---|
| `search_registry` before every new id | Guessed ids fail the whole batch |
| Carve openings in `fill_box.holes` (≤16) or `wall_run.openings` (≤32) | One op instead of dozens of air fills |
| Batch with `apply_ops` (1–256 ops per call) | Fewer round trips; stops at first error and returns `{executed, error_index, error, remaining}` |
| `set_block` is fine-edit only: 512 calls/session | Reserve it for final one-offs; defaults are configurable via `limits.fineEditMaxCalls` |
| Entities (stands, frames, displays, mobs): 512/session | Tracked for `undo_last` and `session_end(keep_blocks:false)` |
| All writes inside the extent reserved by `session_start` | Out-of-extent ops are rejected |
| `undo_last` reverts 1–64 ops step by step | Both `apply_ops` entries and sugar ops journal per op |

## Adapter notes

- Adapters without block-state support reject `states` on `fill_box` /
  `set_block` / `replace_blocks`.
- `spawn_display` needs the `entity_decor` capability (Java 1.20.2+);
  elsewhere use item frames and blocks.
- Bedrock v0.12.1 ignores `fill_box.holes` (known gap): carve doors and windows
  with `fill_box` of `minecraft:air` after the wall.
- `capture_view` `topdown_png` is Java-only (Phase 4); `ir` and `heightmap`
  modes fall back gracefully.

## Where to go next

- Skill: `build-aesthetics/SKILL.md` in the mc-ai-mcp-skill repository
- Tool map (all 30 tools, grouped):
  `build-aesthetics/references/tool-map.md` (same repository)
- Recipes (inn, cottage, path + lighting, vignette, verify, error recovery):
  `build-aesthetics/references/recipes.md` (same repository)
