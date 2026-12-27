import { z } from "zod";

export type ToolDef = { name: string; description: string; mutating: boolean; input: z.ZodType };

const pos = z.tuple([z.number().int(), z.number().int(), z.number().int()]);
const box = z.object({ min: pos, max: pos }); // inclusive
const BLOCK = z.string().regex(/^minecraft:[a-z0-9_]+$/);
const BLOCK_ID = z.string().min(1).regex(/^[a-z0-9_.-]+:[a-z0-9_./-]+$/);
const sessionId = z.string().uuid();
// Block state overrides, e.g. {facing:"north", half:"top"}. Values are scalars.
const states = z.record(z.string().min(1).max(32), z.union([z.string().max(64), z.number(), z.boolean()]))
  .refine((o) => Object.keys(o).length >= 1 && Object.keys(o).length <= 16, "states must have 1..16 entries");
// Partial state patch for edit_block_states: <=32 keys, lower-case property names, scalar values.
const statePatch = z.record(z.string().regex(/^[a-z0-9_]{1,32}$/, "state property names are lower_snake_case"),
  z.union([z.string().min(1).max(64), z.number(), z.boolean()]))
  .refine((o) => Object.keys(o).length >= 1 && Object.keys(o).length <= 32, "states must have 1..32 entries");
const yaw = z.union([z.literal(0), z.literal(90), z.literal(180), z.literal(270)]);

export const TOOLS: ToolDef[] = [
  { name: "session_start", mutating: false,
    description: "Reserve an absolute build region (origin+rotation+extent). Returns session_id and adapter capabilities. Required before any write. access-mode=askeverytime requires requester (online player name that receives the in-game ACCEPT/DENY prompt); other modes keep it optional (validated when present).",
    input: z.object({ name: z.string().min(1).max(64), origin: pos, rotation: z.union([z.literal(0), z.literal(90), z.literal(180), z.literal(270)]),
      extent: z.object({ dx: z.number().int().positive(), dy: z.number().int().positive(), dz: z.number().int().positive() }),
      fine_edit: z.boolean().optional(),
      requester: z.string().min(1).max(32).regex(/^[A-Za-z0-9_]+$/, "requester must be an online player name").optional(),
      adapter_id: z.string().min(1).max(64).optional() }) },
  { name: "session_end", mutating: true,
    description: "Close a session. keep_blocks=false reverts the whole session from snapshots. Always releases the footprint lock.",
    input: z.object({ session_id: sessionId, keep_blocks: z.boolean(), release_lock: z.boolean().default(true) }) },
  { name: "get_status", mutating: false,
    description: "Read-only status: sessions, queue depth, per-adapter TPS/MSPT and capabilities.",
    input: z.object({ session_id: sessionId.optional() }) },
  { name: "get_heightmap", mutating: false,
    description: "Compact top-down height grid (text) for review. Scale <= 128.",
    input: z.object({ session_id: sessionId, region: box.optional(), scale: z.number().int().min(8).max(128).optional() }) },
  { name: "fill_box", mutating: true,
    description: "PRIMARY BULK TOOL. Fill an axis-aligned box with a block. Must be inside the session extent. Asynchronous: returns ticket_id. Optional holes (1..16 boxes, each inside the fill box) are skipped, so windows/doors are carved in the same op. Optional states set block state properties (e.g. {facing:\"north\"}); adapters without block_states reject them.",
    input: z.object({ session_id: sessionId, box, block: BLOCK, states: states.optional(),
      holes: z.array(box).min(1).max(16).optional(), wait: z.boolean().optional() }) },
  { name: "wall_run", mutating: true,
    description: "SUGAR. Straight 1-block-thick wall from/to base endpoints (same y, along axis x or z) with height and material, compiled server-side into fill_box+holes op(s). fill_box carries at most 16 holes, so a wall with more openings (up to 32) splits into contiguous fill_box segments along the wall axis - each segment <=16 holes, geometries join with no gaps/overlaps, and every segment is journaled for undo. Openings carve window/door holes: door starts at the base row, window one row above it; offsets count from `from` toward `to`. Door height <= wall height; window height+1 <= wall height.",
    input: z.object({ session_id: sessionId, from: pos, to: pos.optional(), axis: z.enum(["x","z"]),
      height: z.number().int().min(1).max(64), material: BLOCK,
      openings: z.array(z.object({ offset: z.number().int().min(0).max(4095),
        width: z.number().int().min(1).max(256), height: z.number().int().min(1).max(64),
        type: z.enum(["window","door"]) })).max(32).optional() }) },
  { name: "floor_slab", mutating: true,
    description: "SUGAR. Thin floor slab compiled server-side into ONE fill_box op: the top layer sits at box.min.y and thickness (1..16, default 1) extends downward; box gives the horizontal footprint and the level.",
    input: z.object({ session_id: sessionId, box, material: BLOCK,
      thickness: z.number().int().min(1).max(16).optional() }) },
  { name: "replace_blocks", mutating: true,
    description: "Replace ONLY matching blocks with another block inside the session extent (mask replace); e.g. grass->dirt under paths or palette swaps. Optional to_states applies state properties to the replacement.",
    input: z.object({ session_id: sessionId, box, from: z.union([BLOCK_ID, z.array(BLOCK_ID).min(1).max(16)]), to: BLOCK_ID, to_states: states.optional() }) },
  { name: "set_block", mutating: true,
    description: "Fine-edit only: place ONE block. Do not use for bulk builds - use fill_box/clone_region/paste_template. Quota 512 calls/session. Optional states set block state properties (e.g. {facing:\"east\", half:\"top\"}).",
    input: z.object({ session_id: sessionId, pos, block: BLOCK, states: states.optional() }) },
  { name: "list_block_states", mutating: false,
    description: "READ-ONLY block-state catalog (v0.16): valid properties and allowed values for one block id (e.g. minecraft:oak_stairs -> facing/half/shape/waterlogged), bounded to 32 properties and 64 values per property. No session_id. Requires adapter capability state_enum (Paper embedded); other adapters return state_unsupported.",
    input: z.object({ block: BLOCK_ID }) },
  { name: "edit_block_states", mutating: true,
    description: "DEBUG-STICK STATE EDIT (v0.16): patch block state properties of ONE block inside the session extent while preserving its block id. Reads the current block, validates each patch key/value against the adapter block-state registry (state_invalid names block/property), merges only the given keys, then applies ONE journaled set_block op (fine-edit quota applies, one undo_last reverts it). merge=false is rejected; air and deny-listed ids return not_editable; this never touches NBT. Replies before/after states, changed keys and seq. Paper embedded is the reference; broker v1 returns state_unsupported.",
    input: z.object({ session_id: sessionId, pos, states: statePatch, merge: z.boolean().optional() }) },
  { name: "clone_region", mutating: true,
    description: "PRIMARY BULK TOOL. Copy a region inside the extent to another anchor. Optional mirror on one axis.",
    input: z.object({ session_id: sessionId, src: box, dst: pos, mirror: z.enum(["x","z"]).optional() }) },
  { name: "paste_template", mutating: true,
    description: "PRIMARY BULK TOOL. Paste a saved template at an anchor with rotation. Use for repeated modules (e.g., dorm wing x4).",
    input: z.object({ session_id: sessionId, template: z.string().min(1), anchor: pos, rotation: z.union([z.literal(0), z.literal(90), z.literal(180), z.literal(270)]).optional() }) },
  { name: "copy_region", mutating: true,
    description: "SESSION CLIPBOARD (v0.16). Snapshot a box (block id + states + relative pos) into the per-session clipboard; one clipboard per session, replaced by the next copy and cleared on session_end. Volume <= 262144 blocks. Follow with paste_clipboard or move_region. Broker v1 returns region_unsupported; the embedded Java adapter is the reference implementation.",
    input: z.object({ session_id: sessionId, box }) },
  { name: "paste_clipboard", mutating: true,
    description: "SESSION CLIPBOARD (v0.16). Paste the clipboard at anchor with rotation 0|90|180|270 (clockwise around +Y) and mirror none|x|z (mirror in the source frame before rotation); optional replace_air_only. Destination must stay inside the session extent; deny-listed blocks reject the paste with denied_block:<id>:<index>; unsupported state transforms reject with state_unsupported:<block>:<property>:<index> (stairs/logs/doors/trapdoors/torches/buttons/levers/fences/walls/rails/banners/signs are mapped). One journaled op, one undo snapshot. Broker v1 returns region_unsupported.",
    input: z.object({ session_id: sessionId, anchor: pos,
      rotation: z.union([z.literal(0), z.literal(90), z.literal(180), z.literal(270)]).optional(),
      mirror: z.enum(["none", "x", "z"]).optional(), replace_air_only: z.boolean().optional() }) },
  { name: "move_region", mutating: true,
    description: "SESSION CLIPBOARD (v0.16). Cut and move: copy src -> paste at dst -> clear src, journaled as 3 ordered ops (copy_region, paste_clipboard, guarded move_clear). delete_source must be true in v1. If the paste stage is rejected the source stays intact (move_aborted). undo_last ops=2 restores both halves. Layer-1 failures return {executed,error_index,error,remaining}. Broker v1 returns region_unsupported.",
    input: z.object({ session_id: sessionId, src: box, dst: pos, delete_source: z.boolean() }) },
  { name: "compose_zone", mutating: true,
    description: "PRIMARY BULK TOOL. Paste several templates at anchors in one call to compose a zone (1..64 placements).",
    input: z.object({ session_id: sessionId, placements: z.array(z.object({ template: z.string().regex(/^[a-z0-9_-]+$/), anchor: pos })).min(1).max(64) }) },
  { name: "save_template", mutating: false,
    description: "Save a region as a portable template (op-JSON) and optionally native export (.schem / .mcstructure) when the adapter supports it.",
    input: z.object({ session_id: sessionId, name: z.string().regex(/^[a-z0-9_-]+$/), region: box, export_native: z.boolean().optional() }) },
  { name: "list_templates", mutating: false,
    description: "List saved templates with dimensions and formats.",
    input: z.object({}) },
  { name: "clear_foundation", mutating: true,
    description: "Clear or level ground INSIDE the session extent only. Not terrain sculpting.",
    input: z.object({ session_id: sessionId, region: box, depth: z.number().int().min(1).max(32).optional() }) },
  { name: "queue_control", mutating: true,
    description: "Pause, resume, or cancel the session's placement queue. Cancel does NOT release the lock; use session_end.",
    input: z.object({ session_id: sessionId, action: z.enum(["pause","resume","cancel"]) }) },
  { name: "undo_last", mutating: true,
    description: "Revert the last N applied ops from the adapter snapshot ring buffer.",
    input: z.object({ session_id: sessionId, ops: z.number().int().min(1).max(64).optional() }) },
  { name: "get_players", mutating: false,
    description: "List online players of the adapter serving this session (name, dimension, x, y, z, health). Read-only; use returned coordinates as build anchors.",
    input: z.object({ session_id: sessionId }) },
  { name: "get_world_state", mutating: false,
    description: "World state for the adapter serving this session: time of day and weather. Read-only.",
    input: z.object({ session_id: sessionId }) },
  { name: "capture_view", mutating: false,
    description: "Vision hook. mode=ir returns an applied-vs-queued digest; heightmap returns a grid; topdown_png returns a height-shaded image capped to max_size px on its longest side (32..1024, default 512; nearest-neighbour downsample) with width/height/scale metadata. Prefer get_heightmap or scan_region for large zones. Falls back when unsupported.",
    input: z.object({ session_id: sessionId, mode: z.enum(["ir","heightmap","topdown_png"]), region: box.optional(),
      max_size: z.number().int().min(32).max(1024).optional() }) },
  { name: "spawn_armor_stand", mutating: true,
    description: "Decoration: spawn an armor stand at pos with an optional pose preset, size/visibility/arms flags, held item and 0/90/180/270 yaw. Entities are tracked per session for undo_last and session_end(keep_blocks=false). Entity budget 512/session.",
    input: z.object({ session_id: sessionId, pos,
      pose: z.enum(["standing","sitting","salute","sleeping","reading"]).optional(),
      small: z.boolean().optional(), invisible: z.boolean().optional(), arms: z.boolean().optional(),
      held_item: BLOCK_ID.optional(), rotation: yaw.optional() }) },
  { name: "spawn_display", mutating: true,
    description: "Decoration: spawn a Java display entity (kind item|block|text) at pos with scale, yaw and billboard mode. Java 1.20.2+ only; adapters advertise entity_decor in capabilities/session_start.",
    input: z.object({ session_id: sessionId, kind: z.enum(["item","block","text"]), pos,
      scale: z.number().min(0.1).max(8).optional(), rotation: yaw.optional(),
      item: BLOCK_ID.optional(), block: BLOCK_ID.optional(), text: z.string().min(1).max(256).optional(),
      billboard: z.enum(["fixed","vertical","horizontal","center"]).optional() }) },
  { name: "spawn_item_frame", mutating: true,
    description: "Decoration: spawn an item frame at pos facing north/south/east/west/up/down with an optional item. Best-effort on adapters that support frames (Bedrock spawns an empty frame).",
    input: z.object({ session_id: sessionId, pos,
      facing: z.enum(["north","south","east","west","up","down"]).optional(), item: BLOCK_ID.optional() }) },
  { name: "summon_mob", mutating: true,
    description: "Decoration: summon a mob by namespaced type (e.g. minecraft:pig) at pos with an optional custom name. Entities are tracked per session for undo_last and session_end(keep_blocks=false).",
    input: z.object({ session_id: sessionId, type: BLOCK_ID, pos, name: z.string().min(1).max(64).optional() }) },
  { name: "search_registry", mutating: false,
    description: "Read-only catalog search over block, entity, item or dimension ids (e.g. query 'stairs', 'cow', 'sword' or 'nether') to avoid guessing ids. Substring match on minecraft:<path>, sorted, paged, limit <= 50. Dimension queries return minecraft:overworld/the_nether/the_end plus datapack dimensions when the adapter can enumerate them. Java adapters use live registries; adapters advertising registry_search=false (e.g. Bedrock) return best-effort static lists. No session_id required; empty query browses the first page.",
    input: z.object({ kind: z.enum(["block","entity","item","dimension"]),
      query: z.string().max(64).optional(),
      limit: z.number().int().min(1).max(50).optional(),
      page: z.number().int().min(0).max(10000).optional() }) },
];

/** World ops allowed inside apply_ops; session/control/spawn tools are excluded. Sugar ops are compiled per entry. */
export const BATCH_OP_TOOLS = ["set_block", "fill_box", "replace_blocks", "clone_region", "paste_template", "clear_foundation", "wall_run", "floor_slab"] as const;

const batchVariants = BATCH_OP_TOOLS.map((name) => {
  const def = TOOLS.find((t) => t.name === name)!;
  const { session_id: _omit, ...args } = (def.input as z.ZodObject<any>).shape;
  return z.object({ op: z.literal(name), ...args });
});

TOOLS.push({ name: "apply_ops", mutating: true,
  description: "BULK BATCH TOOL. Run 1..256 world ops in ONE call, in order: set_block, fill_box (incl. holes), replace_blocks, clone_region, paste_template, clear_foundation, wall_run, floor_slab (sugar compiled to fill_box; a wall with >16 openings adds one journaled fill_box per segment). Each op is journaled separately (undo_last still reverts step by step). At the first invalid or rejected op the batch stops: earlier ops still run and the reply is {executed, error_index, error, remaining}.",
  input: z.object({ session_id: sessionId,
    ops: z.array(z.discriminatedUnion("op", batchVariants as any)).min(1).max(256) }) });

TOOLS.push({ name: "plan_layout", mutating: true,
  description: "SERVER-SIDE PLANNER. Compute every coordinate for a multi-floor hotel block from compact params: corridor along X, two room rows split by the corridor, perimeter windows, ground-floor door, corner columns, optional stair core. Returns {ok, ops|ops_batches, summary{rooms_per_floor,total_rooms,ops_count,batches,blocks_estimate,...}} WITHOUT executing (dry run by default). Ops are fill_box/wall_run/floor_slab ready for apply_ops; plans above 256 ops return ops_batches (arrays of <=256 ops, order preserved) instead of ops - apply each batch through apply_ops. Limits are advisory: params beyond the recommended envelope (footprint<=256/side, floors<=64, floor_height<=16, corridor_width<=16, room<=64, window_spacing<=32, stair<=32, blocks_estimate<=300000) return {ok:false, code:'needs_confirmation', beyond:[{param,value,recommended}], blocks_estimate, advice}; ask the user, then re-call with confirm:true to proceed and receive the same list as warnings[]. Beyond the hard caps (footprint<=1024/side, floors<=256, floor_height<=32, corridor_width<=64, room<=256, window_spacing<=64, stair<=128, blocks_estimate<=2000000) returns {ok:false, code:'too_large'}; confirm cannot bypass. Fit failures return {ok:false, code:'fit', error, suggestions}; a failing footprint side beyond the recommended envelope also gets a machine-readable suggestions.compose hint for splitting the build. apply=true enqueues the same ops through the apply_ops path (requires session_id); ops_count counts plan ops, and walls with more than 16 openings expand to multiple journaled fill_box segments at apply time, so the journaled op count can exceed ops_count. Deterministic, no LLM.",
  input: z.object({ session_id: sessionId.optional(),
    origin: pos,
    footprint: z.object({ dx: z.number().int().min(5).max(1024), dz: z.number().int().min(5).max(1024) }),
    floors: z.number().int().min(1).max(256),
    floor_height: z.number().int().min(3).max(32),
    materials: z.object({ wall: BLOCK, floor: BLOCK, column: BLOCK.optional(), window: BLOCK.optional() }),
    corridor_width: z.number().int().min(1).max(64),
    room: z.object({ dx: z.number().int().min(2).max(256), dz: z.number().int().min(2).max(256) }),
    window_spacing: z.number().int().min(1).max(64).optional(),
    door: z.object({ w: z.number().int().min(1).max(8), h: z.number().int().min(1).max(4) }).optional(),
    stair_core: z.object({ dx: z.number().int().min(2).max(128), dz: z.number().int().min(2).max(128),
      position: z.enum(["nw","ne","sw","se"]) }).optional(),
    roof: z.boolean().optional(),
    confirm: z.boolean().optional(),
    apply: z.boolean().optional() }) });

/** Ops verify_plan can expand into expected cells (replace/clone/template/clear depend on live state). */
export const VERIFY_OP_TOOLS = ["set_block", "fill_box", "wall_run", "floor_slab"] as const;

const verifyVariants = VERIFY_OP_TOOLS.map((name) => {
  const def = TOOLS.find((t) => t.name === name)!;
  const { session_id: _omit, ...args } = (def.input as z.ZodObject<any>).shape;
  return z.object({ op: z.literal(name), ...args });
});

const planCell = z.object({ pos, block: BLOCK_ID, states: states.optional() });
const VERIFY_MAX_CELLS = 262_144;

TOOLS.push(
  { name: "scan_region", mutating: false,
    description: "Read-only compact scan of a box inside the session extent: top-12 block palette (id+count), min/max top height and water/lava flags. detail=palette|height|both (default both). Text-only; use instead of screenshots to inspect large builds.",
    input: z.object({ session_id: sessionId, box, detail: z.enum(["palette","height","both"]).optional() }) },
  { name: "scan_light", mutating: false,
    description: "Read-only light scan of a box inside the session extent: block/sky/effective light (0..15), min/max/avg + 16-bin histogram per channel, dark cells below threshold (default 8; max 256 rows) and truncated flag. Java effective=max(block,sky); Bedrock returns total-only effective with block/sky=null and supports boxes <=8192 cells. Returns light_unsupported when the adapter lacks read_light.",
    input: z.object({ session_id: sessionId, box, threshold: z.number().int().min(0).max(15).optional() }) },
  { name: "get_block", mutating: false,
    description: "Read one block inside the session extent: namespaced id plus its block state properties (e.g. {id:\"minecraft:oak_stairs\",states:{facing:\"east\"}}). Returns block=null for air. Read-only, no image.",
    input: z.object({ session_id: sessionId, pos }) },
  { name: "verify_plan", mutating: false,
    description: "Read-only PASS/FAIL check that blocks inside the session extent match an expected plan: {ops:[set_block|fill_box|wall_run|floor_slab]} (expanded server-side, overlap = last wins) or {cells:[{pos,block}]}, optionally limited to box. Compares block ids (states ignored) and returns at most 10 mismatches (pos/expected/actual); compact reply <=2KB.",
    input: z.object({ session_id: sessionId,
      expected: z.union([
        z.object({ ops: z.array(z.discriminatedUnion("op", verifyVariants as any)).min(1).max(256) }),
        z.object({ cells: z.array(planCell).min(1).max(VERIFY_MAX_CELLS) }),
        z.array(z.discriminatedUnion("op", verifyVariants as any)).min(1).max(256),
      ]),
      box: box.optional() }) },
  { name: "find_blocks", mutating: false,
    description: "Read-only search: every position of 1..16 block ids inside a box of the session extent, returned as {positions:[{pos,id}], total, truncated} with at most 256 positions (total counts all matches). Text-only; use instead of step-by-step get_block sweeps.",
    input: z.object({ session_id: sessionId, box, blocks: z.array(BLOCK_ID).min(1).max(16) }) },
  { name: "get_entities", mutating: false,
    description: "Read-only list of non-player entities (type, uuid, pos) inside the session extent, or inside box when given (max 256 rows; total/truncated flags). Use to check spawned decorations or mobs without screenshots.",
    input: z.object({ session_id: sessionId, box: box.optional() }) },
  { name: "clear_entities", mutating: true,
    description: "CLEAR ENTITIES (v0.17): remove non-player entities inside the session extent, or inside box when given, filtered by types (default minecraft:item + minecraft:experience_orb). Named entities are preserved unless include_named:true; limit 1..512 (default 256). Returns {removed, by_type, truncated}. Paper embedded is the reference; broker/other adapters return entity_clear_unsupported in v0.17.0.",
    input: z.object({ session_id: sessionId, box: box.optional(),
      types: z.array(BLOCK_ID).min(1).max(32).optional(),
      include_named: z.boolean().optional(),
      limit: z.number().int().min(1).max(512).optional() }) },
  { name: "get_biome", mutating: false,
    description: "Read-only dominant biome of a box inside the session extent plus the top-3 biome counts, sampled per column at the box mid-Y. Returns {biome, counts:[{id,count}], sampled}.",
    input: z.object({ session_id: sessionId, box }) },
);

/** Live actions; adapters allow them by default since v0.15.0 (opt out with enable-actions=false). */
const PLAYER = z.string().min(1).max(32).regex(/^[A-Za-z0-9_]+$/, "player must be an online player name");
const ACTION_TOOL_NAMES = ["teleport_player", "give_item", "send_message", "set_time", "set_weather", "play_sound"] as const;
export { ACTION_TOOL_NAMES };

TOOLS.push(
  { name: "teleport_player", mutating: true,
    description: "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Teleport an online player by exact name to block coordinates. Typed args only; no free-form commands.",
    input: z.object({ player: PLAYER, pos }) },
  { name: "give_item", mutating: true,
    description: "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Give 1..64 of a namespaced item id to an online player ('minecraft:diamond'); rejects when the inventory cannot hold the stack.",
    input: z.object({ player: PLAYER, item: BLOCK_ID, count: z.number().int().min(1).max(64) }) },
  { name: "send_message", mutating: false,
    description: "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Send a private chat message (<=256 chars) to one online player; not a broadcast.",
    input: z.object({ player: PLAYER, message: z.string().min(1).max(256) }) },
  { name: "set_time", mutating: true,
    description: "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Set world time: day|noon|night|midnight or an explicit tick value 0..24000.",
    input: z.object({ time: z.union([z.enum(["day", "noon", "night", "midnight"]), z.number().int().min(0).max(24000)]) }) },
  { name: "set_weather", mutating: true,
    description: "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Set world weather clear|rain|thunder with an optional duration_s (1..3600) after which clear is restored (best-effort per adapter).",
    input: z.object({ weather: z.enum(["clear", "rain", "thunder"]), duration_s: z.number().int().min(1).max(3600).optional() }) },
  { name: "play_sound", mutating: false,
    description: "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Play a namespaced sound id ('minecraft:ui.button.click') for one online player (player) or at block coords (pos); exactly one of player|pos.",
    input: z.object({ sound: BLOCK_ID, player: PLAYER.optional(), pos: pos.optional() }) },
);

/** NBT target selector shared by get_nbt/set_nbt and plan nbt writes. */
const nbtTarget = {
  target: z.enum(["entity", "block_entity"]),
  uuid: z.string().regex(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i).optional(),
  pos: pos.optional(),
};
const NBT_MAX_TOOL_BYTES = 32 * 1024;

TOOLS.push(
  { name: "get_nbt", mutating: false,
    description: "READ-ONLY NBT (v0.15): serialize one entity (uuid or pos) or block entity (pos) inside the session extent as SNBT (<=32KB, depth<=32). Optional path (dotted compound keys, e.g. 'Attributes') projects a subtree. Returns {target,format:'snbt',nbt,bytes,hash}. Requires adapter capability nbt_read; code nbt_unsupported otherwise. Player NBT is never exposed.",
    input: z.object({ session_id: sessionId, ...nbtTarget, path: z.string().min(1).max(64).regex(/^[A-Za-z0-9_.-]+$/).optional() }) },
  { name: "set_nbt", mutating: true,
    description: "NBT WRITE (v0.15): merge (default) or replace SNBT (<=32KB, depth<=32) onto one entity (uuid|pos) or block entity (pos) inside the session extent. Requires adapter capability nbt_write. fullaccess: direct writes allowed except the deny-list (bedrock/barrier/command_block/structure_block/jigsaw) and always-denied keys (Command, clickEvent, pages, selectors, UUID). askeverytime|autoapprove: direct calls return needs_plan - put writes in submit_plan.nbt instead, limited to the allowlist (CustomName, CustomNameVisible, PersistenceRequired, NoAI, Silent, Invulnerable, Attributes, Item). replace=true requires fullaccess. Audit records target/size/hash only, never contents.",
    input: z.object({ session_id: sessionId, ...nbtTarget,
      nbt: z.string().min(1).max(NBT_MAX_TOOL_BYTES), merge: z.boolean().optional() }) },
);

/** Curated aesthetics topics served by build_guide (content lives in handlers.ts). */
export const BUILD_GUIDE_TOPICS = ["composition", "palette", "lighting", "proportions", "detailing", "loop"] as const;TOOLS.push({ name: "build_guide", mutating: false,
  description: `READ-ONLY CHECKLIST, no session_id, no LLM. Curated aesthetics playbook for builds covering ${BUILD_GUIDE_TOPICS.join("|")}: silhouette and scale, palette discipline, lighting spacing, proportions, the detailing pass and the canonical build loop (plan_layout dry run -> apply_ops -> verify_plan -> detail -> polish). Omit topic to return every topic. Unknown topic returns code invalid_topic listing valid topics.`,
  input: z.object({ topic: z.string().min(1).max(32).optional() }) });

/** One typed action call inside a plan (action tool + its validated args, no session_id). */
const planActionVariants = ACTION_TOOL_NAMES.map((name) => {
  const def = TOOLS.find((t) => t.name === name)!;
  return z.object({ tool: z.literal(name), args: def.input });
});

export const PLAN_MAX_OPS_PER_BATCH = 256;
export const PLAN_MAX_BATCHES = 64;
export const PLAN_MAX_ACTIONS = 16;
export const PLAN_MAX_NBT_WRITES = 16;

TOOLS.push({
  name: "submit_plan", mutating: true,
  description: "PLAN APPROVAL (v0.15). Submit a build plan: summary (1..512), ops (1..256 batch ops) OR ops_batches (1..64 batches, each 1..256 ops), and/or up to 16 typed actions, and/or up to 16 NBT writes (target+uuid|pos+nbt SNBT, merge default true; plan writes are limited to the allowlist CustomName/CustomNameVisible/PersistenceRequired/NoAI/Silent/Invulnerable/Attributes/Item and always-denied keys are rejected). access-mode=askeverytime: requires requester (arg or session_start requester, online), stores a pending plan, messages the requester with ACCEPT/DENY (TTL 120s) and returns {plan_id,status:'pending',expires_in_s}; poll plan_status. access-mode=autoapprove|fullaccess: executes immediately - ops batches first, then NBT writes, then actions - and returns {plan_id,status,executed,remaining,batches,nbt_total,nbt_executed,first_error?}. Execution uses the apply_ops journal and stops at the first error. This broker bridge has no in-game chat approval: askeverytime returns code approval_unsupported (use the embedded adapter or /aibuild access autoapprove|fullaccess).",
  input: z.object({
    session_id: sessionId,
    requester: z.string().min(1).max(32).regex(/^[A-Za-z0-9_]+$/).optional(),
    summary: z.string().min(1).max(512),
    ops: z.array(z.discriminatedUnion("op", batchVariants as any)).min(1).max(PLAN_MAX_OPS_PER_BATCH).optional(),
    ops_batches: z.array(z.array(z.discriminatedUnion("op", batchVariants as any)).min(1).max(PLAN_MAX_OPS_PER_BATCH))
      .min(1).max(PLAN_MAX_BATCHES).optional(),
    actions: z.array(z.discriminatedUnion("tool", planActionVariants as any)).min(1).max(PLAN_MAX_ACTIONS).optional(),
    nbt: z.array(z.object({ ...nbtTarget, nbt: z.string().min(1).max(NBT_MAX_TOOL_BYTES), merge: z.boolean().optional() }))
      .min(1).max(PLAN_MAX_NBT_WRITES).optional(),
  }) });

TOOLS.push({
  name: "plan_status", mutating: false,
  description: "Read-only plan status by plan_id: pending|approved|denied|expired|executed|failed plus executed/remaining/batches/actions counters and the first error. Replies are bounded and never echo op payloads.",
  input: z.object({ plan_id: z.string().min(1).max(64) }) });

/** Direct calls are allowed only in access-mode=fullaccess; other modes return needs_plan. */
const ACCESS_NOTE = " Direct calls require access-mode=fullaccess; askeverytime|autoapprove return"
  + " code needs_plan - submit the same work through submit_plan and poll plan_status.";
const ACCESS_GATED_DESCRIPTIONS = new Set([
  "set_block", "fill_box", "replace_blocks", "clone_region", "paste_template", "save_template",
  "copy_region", "paste_clipboard", "move_region",
  "clear_foundation", "wall_run", "floor_slab", "undo_last", "apply_ops", "compose_zone",
  "spawn_armor_stand", "spawn_display", "spawn_item_frame", "summon_mob",
  "teleport_player", "give_item", "send_message", "set_time", "set_weather", "play_sound",
  "plan_layout", "set_nbt", "edit_block_states", "clear_entities",
]);
for (const tool of TOOLS) {
  if (ACCESS_GATED_DESCRIPTIONS.has(tool.name)) tool.description += ACCESS_NOTE;
}

export function getTool(name: string): ToolDef {
  const t = TOOLS.find((x) => x.name === name);
  if (!t) throw new Error(`unknown tool: ${name}`);
  return t;
}
