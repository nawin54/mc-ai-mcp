import { validateCall, registerTemplate, TEMPLATES, BUILTIN_TEMPLATES } from "../validation/layer1.js";
import type { Ctx } from "../validation/layer1.js";
import { ACTION_TOOL_NAMES, BUILD_GUIDE_TOPICS } from "./schemas.js";
import { chunkPayload } from "./chunks.js";
import { DEFAULT_MAX_SIZE, renderHeightPngWithMeta } from "./png.js";
import { compileSugar, compileWallRuns } from "./sugar.js";
import { computePlan } from "./planLayout.js";
import { logActionAudit } from "../timing.js";
import { DEVELOPMENT_DEFAULT_ACCESS_MODE } from "../config.js";
import { PlanError, PlanStore, type Plan } from "../plans/planStore.js";
import { allowlistViolation, deniedKeyViolation, nbtBytes, nbtHash, summarizeNbtWrite, validateNbt }
  from "./nbt.js";

/** Process-local fallback store for callers (tests) that do not pass ctx.plans. */
const defaultPlanStore = new PlanStore();
const plansOf = (ctx: Ctx): PlanStore => ctx.plans ?? defaultPlanStore;
const planNow = (ctx: Ctx): number => (ctx.clock ? ctx.clock() : Date.now());
const REQUESTER_NAME = /^[A-Za-z0-9_]{1,32}$/;

/** Online check for a requester name; skips when no hub is attached (unit-test contexts). */
async function validateRequesterOnline(ctx: Ctx, adapterId: string, name: string): Promise<void> {
  if (!REQUESTER_NAME.test(name)) {
    throw Object.assign(new Error("requester must be an online player name (1..32 [A-Za-z0-9_])"), { code: "requester_unknown" });
  }
  if (!ctx.hub) return;
  let players: any[];
  try {
    players = await ctx.hub.requestPlayers(adapterId, "", 5000) as any[];
  } catch {
    throw Object.assign(new Error(`requester ${name} is not online on this adapter`), { code: "requester_offline" });
  }
  if (!players.some((p) => String(p?.name ?? "").toLowerCase() === name.toLowerCase())) {
    throw Object.assign(new Error(`requester ${name} is not online on this adapter; ask the owner for an online player name`),
      { code: "requester_offline" });
  }
}

/** Bounded plan view: status + counters + first error, never op/action/NBT payloads. */
function planView(plan: Plan, store: PlanStore, now: number): Record<string, unknown> {
  const out: Record<string, unknown> = {
    plan_id: plan.id,
    status: plan.status,
    ops_total: store.opsTotal(plan),
    batches: plan.opsBatches.length,
    executed: plan.executed,
    remaining: plan.remaining,
    actions_total: plan.actions.length,
    actions_executed: plan.actionsExecuted,
  };
  if (plan.nbtWrites.length) {
    out.nbt_total = plan.nbtWrites.length;
    out.nbt_executed = plan.nbtExecuted;
  }
  if (plan.requester) out.requester = plan.requester;
  out.summary = plan.summary.length > 200 ? plan.summary.slice(0, 200) : plan.summary;
  if (plan.status === "pending") out.expires_in_s = Math.max(0, Math.round((plan.expiresAt - now) / 1000));
  if (plan.errorIndex >= 0) out.error_index = plan.errorIndex;
  if (plan.firstError) out.first_error = plan.firstError;
  return out;
}

/** One typed action from a plan (same adapter/policy checks as the direct action tools). */
async function requestPlanAction(ctx: Ctx, adapterId: string, call: { tool: string; args: Record<string, unknown> }) {
  if (!ctx.hub?.requestAction) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
  const m = ctx.hub.metrics();
  const list: any[] = Array.isArray(m) ? m : m ? [m] : [];
  const online = list.filter((x) => x?.online);
  const target = online.find((x) => x.adapterId === adapterId) ?? online.find((x) => x.adapterId === "paper-1") ?? online[0];
  if (!target) throw Object.assign(new Error("no online adapter for actions"), { code: "adapter_offline" });
  if (target.capabilities?.actions !== true) {
    throw Object.assign(new Error("actions_disabled: opt-in actions are turned off on this adapter"), { code: "actions_disabled" });
  }
  const res = await ctx.hub.requestAction(String(target.adapterId), { tool: call.tool, args: call.args });
  if (!res.ok) throw Object.assign(new Error(res.error ?? "action failed on adapter"), { code: res.code ?? "action_failed" });
  return res.result ?? { ok: true };
}

/** Curated aesthetics checklist per build_guide topic; mirrors the Java BUILD_GUIDE map 1:1. */
export const BUILD_GUIDE: Record<(typeof BUILD_GUIDE_TOPICS)[number], string> = {
  composition: [
    "composition - checks",
    "- Silhouette before surface: vary the roofline (gable/chimney/dormer); break long facades with a wing/porch/tower. A single extruded box is the clearest AI tell.",
    "- Rule of thirds: entrance or dominant feature near 1/3 of the facade width; perfectly centered symmetry reads stamped, asymmetric massing reads built.",
    "- Scale: 1 block ~ 1 m, player ~1.8 blocks; cozy room 5-7 across, hall 9-12. Doors feel small at build scale - trust the numbers.",
    "- Must read at 64+ blocks; fix massing in blockout before any detail.",
  ].join("\n"),
  palette: [
    "palette - checks",
    "- Pick 3-5 base blocks + 1 accent before placing anything and stay inside that set (e.g. stone bricks + andesite + deepslate bricks, dark oak accent).",
    "- Texture variance without new colors: stairs/slabs/wall versions of the same family give depth for free.",
    "- Avoid noise: max ~6 materials per facade; repeat window modules and pilaster rhythms, one accent per sightline.",
    "- Depth: windows inset 1, doors in a 1-block reveal, eaves/floors overhang 1; frame openings (trapdoor shutters, stair sills).",
  ].join("\n"),
  lighting: [
    "lighting - checks",
    "- Lanterns (torches early) every 6-8 blocks along paths, corridors and under eaves; spacing consistency beats fixture variety.",
    '- Hide the light: hanging lanterns under eaves ({hanging:"true"}), light blocks recessed behind stairs/slabs; confirm ids with search_registry (kind block, query light).',
    "- Night readability: interiors and paths reach light level 8+; check get_world_state; use scan_light on rooms/walkable boxes (threshold 8, watch dark cells) and one night capture_view only if the host supports vision.",
  ].join("\n"),
  proportions: [
    "proportions - checks",
    "- Floor height 4-5 blocks floor-to-ceiling (plan_layout floor_height 4-5; manual wall_run with the floor row at the base).",
    '- Doorway 1x2: wall_run opening {width:1, height:2, type:"door"}.',
    "- Window rhythm every 3 blocks (plan_layout window_spacing 3; manual openings at offsets 3, 6, 9...); 2x2 typical, wall height >= opening height + 1.",
    "- Set the wall base one row above the floor block so the door threshold is flush - a 1-block door lip is the most common proportion bug.",
  ].join("\n"),
  detailing: [
    "detailing - checks (after verify_plan PASS)",
    "- Add a deliberate second layer: fences/walls as trim and railings; trapdoors as shutters, hatches and lids.",
    '- Buttons at head height as fake hardware, one per 3-4 blocks; banners via states ({rotation:"8"}) beside doors.',
    "- Item frames (spawn_item_frame) for maps/shops, one lived-in corner per room; armor stands (spawn_armor_stand, arms:true, pose standing|sitting|salute|sleeping|reading, held_item) for guards and vignettes.",
    "- Detail the primary sightline (approach + entrance) at one element per 3-4 blocks; leave backs and hidden faces plain.",
  ].join("\n"),
  loop: [
    "loop - canonical build loop",
    "1. Recon: session_start (reserve site); get_heightmap, get_world_state, search_registry.",
    "2. Blockout: plan_layout dry run (no apply) -> ops + summary; or hand-authored wall_run/floor_slab/fill_box ops.",
    "3. Apply: apply_ops (<=256 ops/call) in engine order clear_foundation -> floor_slab -> wall_run -> fill_box.",
    "4. Verify: verify_plan PASS/FAIL in text (block ids only, states ignored); scan_region/get_block for reads.",
    "5. Detail: apply_ops set_block with states; spawn_armor_stand/spawn_item_frame/spawn_display/summon_mob.",
    "6. Polish: replace_blocks palette passes; undo_last for fixes.",
    "7. Evidence: capture_view only at start and end (vision budget, max 2); never per step.",
  ].join("\n"),
};

/** build_guide reply: one topic or every topic concatenated (<=4KB). */
export function buildGuideReply(topic?: string): { topic: string; content: string } | { topics: string[]; content: string } {
  if (topic) return { topic, content: BUILD_GUIDE[topic as (typeof BUILD_GUIDE_TOPICS)[number]] };
  return {
    topics: [...BUILD_GUIDE_TOPICS],
    content: BUILD_GUIDE_TOPICS.map((t) => BUILD_GUIDE[t]).join("\n\n"),
  };
}

const isSugar = (name: string) => name === "wall_run" || name === "floor_slab";
/** v1 region transforms: schemas exist for parity, execution is embedded-adapter only. */
const REGION_TOOLS = new Set<string>(["copy_region", "paste_clipboard", "move_region"]);
/** v0.16 block-state tools: embedded Java (Paper) is the reference; broker v1 documents state_unsupported. */
const STATE_TOOLS = new Set<string>(["edit_block_states", "list_block_states"]);
const VERIFY_MAX_CELLS = 262_144;
const ACTION_TOOLS = new Set<string>(ACTION_TOOL_NAMES);

/** Direct-call tools that need an approved plan outside fullaccess (parity with ToolRouter). */
const ACCESS_GATED_TOOLS = new Set<string>([
  "set_block", "fill_box", "replace_blocks", "clone_region", "paste_template", "save_template",
  "copy_region", "paste_clipboard", "move_region",
  "clear_foundation", "wall_run", "floor_slab", "undo_last", "apply_ops", "compose_zone",
  "spawn_armor_stand", "spawn_display", "spawn_item_frame", "summon_mob",
  ...ACTION_TOOL_NAMES, "set_nbt", "edit_block_states", "clear_entities",
]);

/** Access policy gate; runs before validation/side effects, like the Java router. */
function accessGate(name: string, raw: any, ctx: Ctx): void {
  const mode = ctx.config.accessMode ?? DEVELOPMENT_DEFAULT_ACCESS_MODE;
  if (mode === "fullaccess") return;
  const gated = ACCESS_GATED_TOOLS.has(name) || (name === "plan_layout" && raw?.apply === true);
  if (!gated) return;
  throw Object.assign(new Error(`access mode ${mode} requires an approved plan for ${name}; `
    + "set /aibuild access fullaccess to allow direct calls"), { code: "needs_plan" });
}

/** Compact, secret-free audit summary of typed action args. */
export function summarizeAction(name: string, v: any): string {
  switch (name) {
    case "teleport_player": return `player=${v.player} pos=${v.pos.join(",")}`;
    case "give_item": return `player=${v.player} item=${v.item} count=${v.count}`;
    case "send_message": {
      const msg = String(v.message);
      return `player=${v.player} message="${msg.length > 40 ? msg.slice(0, 40) + "..." : msg}"`;
    }
    case "set_time": return `time=${String(v.time)}`;
    case "set_weather": return `weather=${v.weather}${v.duration_s !== undefined ? ` duration_s=${v.duration_s}` : ""}`;
    case "play_sound": return `sound=${v.sound} ${v.player ? `player=${v.player}` : `pos=${(v.pos ?? []).join(",")}`}`;
    default: return "";
  }
}

type Cell = { pos: [number, number, number]; block: string };

const cellKey = (p: number[]) => `${p[0]},${p[1]},${p[2]}`;

/** Expands expected verify_plan ops (overlap = last wins) or explicit cells into a cell map. */
function expectedCells(expected: any): Map<string, Cell> {
  const cells = new Map<string, Cell>();
  const putFill = (b: { min: number[]; max: number[] }, block: string, holes?: Array<{ min: number[]; max: number[] }>) => {
    const inHole = (x: number, y: number, z: number) =>
      (holes ?? []).some((h) => x >= h.min[0] && x <= h.max[0] && y >= h.min[1] && y <= h.max[1] && z >= h.min[2] && z <= h.max[2]);
    for (let x = b.min[0]; x <= b.max[0]; x++)
      for (let y = b.min[1]; y <= b.max[1]; y++)
        for (let z = b.min[2]; z <= b.max[2]; z++) {
          if (inHole(x, y, z)) continue;
          const pos: [number, number, number] = [x, y, z];
          cells.set(cellKey(pos), { pos, block });
        }
  };
  const ops = Array.isArray(expected) ? expected : expected?.ops;
  if (ops) {
    for (const entry of ops) {
      const { op, ...args } = entry;
      if (op === "set_block") {
        cells.set(cellKey(args.pos), { pos: args.pos, block: args.block });
      } else if (op === "fill_box") {
        putFill(args.box, args.block, args.holes);
      } else {
        const c = compileSugar(op, args);
        if (!c.ok) throw Object.assign(new Error(c.error), { code: "schema" });
        putFill(c.box, c.block, c.holes);
      }
      if (cells.size > VERIFY_MAX_CELLS) {
        throw Object.assign(new Error("expected expands to too many cells; limit the plan or pass box"), { code: "op_too_large" });
      }
    }
  } else if (Array.isArray(expected?.cells)) {
    for (const c of expected.cells) cells.set(cellKey(c.pos), { pos: c.pos, block: c.block });
    if (cells.size > VERIFY_MAX_CELLS) throw Object.assign(new Error("too many expected cells"), { code: "op_too_large" });
  } else {
    throw Object.assign(new Error("expected must be ops[] or {cells:[...]}"), { code: "schema" });
  }
  return cells;
}

/** Keeps a tool reply compact (<=2KB) by trimming mismatch rows. */
function cap2kb(out: any): any {
  if (JSON.stringify(out).length <= 2048) return out;
  const trimmed = { ...out, mismatches: [...out.mismatches], truncated: true };
  while (trimmed.mismatches.length > 0 && JSON.stringify(trimmed).length > 2048) trimmed.mismatches.pop();
  return trimmed;
}

function requireCap(ctx: Ctx, adapterId: string, cap: "read_deep" | "read_map" | "read_entities", tool: string): void {
  const m: any = ctx.hub?.metrics?.(adapterId);
  const caps = Array.isArray(m) ? m[0]?.capabilities : m?.capabilities;
  if (caps && caps[cap] === false) {
    throw Object.assign(new Error(`adapter does not support ${tool}`), { code: "adapter_unsupported" });
  }
}

/** Target capability check for NBT tools (parity with ToolRouter nbt_unsupported). */
function requireNbtCap(ctx: Ctx, adapterId: string, cap: "nbt_read" | "nbt_write", tool: string): void {
  const m: any = ctx.hub?.metrics?.(adapterId);
  const caps = Array.isArray(m) ? m[0]?.capabilities : m?.capabilities;
  if (!caps || caps[cap] !== true) {
    throw Object.assign(new Error(`adapter does not support ${tool} (requires NMS access)`), { code: "nbt_unsupported" });
  }
}

/** Light capability check for scan_light (parity with ToolRouter light_unsupported). */
function requireLightCap(ctx: Ctx, adapterId: string): void {
  const m: any = ctx.hub?.metrics?.(adapterId);
  const caps = Array.isArray(m) ? m[0]?.capabilities : m?.capabilities;
  if (!caps || caps.read_light !== true) {
    throw Object.assign(new Error("adapter does not support scan_light (read_light=false)"), { code: "light_unsupported" });
  }
}

/** Executes one validated plan NBT write against the adapter; content never enters audit. */
async function requestPlanNbtWrite(ctx: Ctx, adapterId: string, sessionId: string,
                                   write: Plan["nbtWrites"][number]) {
  if (!ctx.hub?.requestNbtWrite) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
  requireNbtCap(ctx, adapterId, "nbt_write", "set_nbt");
  return ctx.hub.requestNbtWrite(adapterId, sessionId, write, write.nbt, write.merge);
}

const extentBox = (s: { origin: [number, number, number]; extent: { dx: number; dy: number; dz: number } }) =>
  ({ min: s.origin as [number, number, number],
     max: [s.origin[0] + s.extent.dx - 1, s.origin[1] + s.extent.dy - 1, s.origin[2] + s.extent.dz - 1] as [number, number, number] });

/** Compiles sugar op(s) to fill_box payloads; walls with >16 openings split into contiguous segments. */
function sugarPayloads(name: string, value: any): any[] {
  const res: any = name === "wall_run"
    ? compileWallRuns(value)
    : (() => { const c = compileSugar(name, value); return c.ok ? { ok: true, fills: [c] } : c; })();
  if (!res.ok) throw Object.assign(new Error(res.error), { code: "schema" });
  return res.fills.map((c: any) => ({
    session_id: value.session_id, box: c.box, block: c.block, ...(c.holes ? { holes: c.holes } : {}),
  }));
}

/**
 * Journals one ops array through the apply_ops path (1..256 world ops, sugar
 * compiled, chunked). Stops at the first invalid op and reports
 * {executed, error_index, error, code, remaining}; used by apply_ops and plans.
 */
function enqueueOps(sid: string, ops: any[], ctx: Ctx): any {
  const s = ctx.sessions.get(sid);
  let first = 0;
  let last = 0;
  for (let i = 0; i < ops.length; i++) {
    const { op, ...args } = ops[i];
    const inner = validateCall(op, { ...args, session_id: sid }, ctx);
    if (!inner.ok) {
      return {
        executed: i, error_index: i, error: inner.error, code: inner.code, remaining: ops.length - i - 1,
        ...(first ? { seq: first, seq_end: last } : {}),
      };
    }
    const opName = isSugar(op) ? "fill_box" : op;
    const opValues = isSugar(op) ? sugarPayloads(op, { ...inner.value, session_id: sid }) : [inner.value];
    for (const opValue of opValues) {
      for (const payload of chunkPayload(opName, opValue)) {
        const queued = ctx.queue.enqueue(sid, opName, payload);
        if (!first) first = queued.seq;
        last = queued.seq;
      }
    }
  }
  ctx.hub?.dispatchPending?.(sid, s.adapterId);
  return { ticket_id: `${sid}:${first}`, seq: first, seq_end: last, executed: ops.length, remaining: 0 };
}

/** Executes a stored plan: ops batches, then NBT writes, then actions; stops at the first error. */
async function executePlan(plan: Plan, ctx: Ctx): Promise<Record<string, unknown>> {
  const store = plansOf(ctx);
  const now = planNow(ctx);
  store.approve(plan, now);
  let executed = 0;
  for (let bi = 0; bi < plan.opsBatches.length; bi++) {
    let res: any;
    try {
      res = enqueueOps(plan.sessionId, plan.opsBatches[bi] as any[], ctx);
    } catch (e: any) {
      store.failed(plan, executed, 0, 0, -1, `session_inactive: ${e.message}`, planNow(ctx));
      return planView(plan, store, planNow(ctx));
    }
    executed += res.executed ?? 0;
    if (res.error_index !== undefined) {
      const absolute = executed - (res.executed ?? 0) + res.error_index;
      store.failed(plan, executed, 0, 0, absolute, `op[${absolute}] ${res.code}: ${res.error}`, planNow(ctx));
      return planView(plan, store, planNow(ctx));
    }
  }
  let nbtExecuted = 0;
  if (plan.nbtWrites.length) {
    const s = ctx.sessions.get(plan.sessionId);
    for (let i = 0; i < plan.nbtWrites.length; i++) {
      try {
        await requestPlanNbtWrite(ctx, s.adapterId, plan.sessionId, plan.nbtWrites[i]);
      } catch (e: any) {
        store.failed(plan, executed, nbtExecuted, 0, -1,
          `nbt[${i}] ${e.code ?? "internal"}: ${e.message}`, planNow(ctx));
        return planView(plan, store, planNow(ctx));
      }
      nbtExecuted++;
    }
  }
  let actionsExecuted = 0;
  for (let i = 0; i < plan.actions.length; i++) {
    const call = plan.actions[i];
    try {
      const s = ctx.sessions.get(plan.sessionId);
      await requestPlanAction(ctx, s.adapterId, call);
    } catch (e: any) {
      store.failed(plan, executed, nbtExecuted, actionsExecuted, -1,
        `action[${i}] ${e.code ?? "internal"}: ${e.message}`, planNow(ctx));
      return planView(plan, store, planNow(ctx));
    }
    actionsExecuted++;
  }
  store.executed(plan, executed, nbtExecuted, actionsExecuted, planNow(ctx));
  return planView(plan, store, planNow(ctx));
}

export async function handleTool(name: string, raw: unknown, ctx: Ctx) {
  accessGate(name, raw, ctx);
  const r = validateCall(name, raw, ctx);
  if (!r.ok) throw Object.assign(new Error(r.error), { code: r.code });
  if (REGION_TOOLS.has(name)) {
    throw Object.assign(new Error("region_unsupported: broker mode does not implement region transforms in v1; "
      + "use the embedded Java adapter (Paper/Fabric/NeoForge)"), { code: "region_unsupported" });
  }
  if (STATE_TOOLS.has(name)) {
    throw Object.assign(new Error("state_unsupported: broker v1 does not implement block-state editing/enumeration; "
      + "use the embedded Java adapter (Paper is the reference)"), { code: "state_unsupported" });
  }
  if (ACTION_TOOLS.has(name)) {
    if (!ctx.hub?.requestAction) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    const m = ctx.hub.metrics();
    const list: any[] = Array.isArray(m) ? m : m ? [m] : [];
    const online = list.filter((x) => x?.online);
    const target = online.find((x) => x.adapterId === "paper-1") ?? online[0];
    const started = performance.now();
    const who = ctx.auditWho?.() ?? "mcp";
    try {
      if (!target) throw Object.assign(new Error("no online adapter for actions"), { code: "adapter_offline" });
      if (target.capabilities?.actions !== true) {
        throw Object.assign(new Error("actions_disabled: opt-in actions are turned off on this adapter "
          + "(set enable-actions=true in the adapter config or pack property and restart)"), { code: "actions_disabled" });
      }
      const res = await ctx.hub.requestAction(String(target.adapterId), { tool: name, args: r.value });
      if (!res.ok) throw Object.assign(new Error(res.error ?? "action failed on adapter"), { code: res.code ?? "action_failed" });
      logActionAudit({ who, tool: name, args: summarizeAction(name, r.value), ok: true, ms: performance.now() - started });
      return res.result ?? { ok: true };
    } catch (e: any) {
      logActionAudit({ who, tool: name, args: summarizeAction(name, r.value), ok: false, code: e.code ?? "internal", ms: performance.now() - started });
      throw e;
    }
  }
  if (name === "build_guide") return buildGuideReply(r.value.topic);
  if (name === "session_start") {
    const adapterId = (raw as any).adapter_id ?? "paper-1";
    const requester: string | undefined = r.value.requester;
    const mode = ctx.config.accessMode ?? DEVELOPMENT_DEFAULT_ACCESS_MODE;
    if (requester) {
      await validateRequesterOnline(ctx, adapterId, requester);
    } else if (mode === "askeverytime") {
      throw Object.assign(new Error("access mode askeverytime requires requester "
        + "(online player name that receives the approval prompt)"), { code: "requester_required" });
    }
    const s = ctx.sessions.start({ ...r.value, fineEdit: r.value.fine_edit ?? false, adapterId, now: ctx.now });
    const rawMetrics = (ctx.hub?.metrics(s.adapterId) ?? {}) as any;
    const m = Array.isArray(rawMetrics) ? rawMetrics[0] : rawMetrics;
    return { ...s, capabilities: {
      topdown_png: !!m?.capabilities?.topdown_png,
      native_templates: !!m?.capabilities?.native_templates,
      entity_decor: !!m?.capabilities?.entity_decor,
      block_states: !!m?.capabilities?.block_states,
      registry_search: !!m?.capabilities?.registry_search,
      read_deep: !!m?.capabilities?.read_deep,
      read_map: !!m?.capabilities?.read_map,
      read_entities: !!m?.capabilities?.read_entities,
      read_light: !!m?.capabilities?.read_light,
      actions: !!m?.capabilities?.actions,
      nbt_read: !!m?.capabilities?.nbt_read,
      nbt_write: !!m?.capabilities?.nbt_write,
      state_edit: !!m?.capabilities?.state_edit,
      state_enum: !!m?.capabilities?.state_enum,
      plan_approval: mode !== "askeverytime",
    } };
  }
  if (name === "session_end") {
    const s = ctx.sessions.get(r.value.session_id);
    ctx.queue.cancelAll(s.id);
    if (ctx.hub && (!ctx.hub.isOnline || ctx.hub.isOnline(s.adapterId))) {
      ctx.queue.enqueue(s.id, "session_end", { session_id: s.id, keep_blocks: r.value.keep_blocks });
      ctx.hub.dispatchPending?.(s.id, s.adapterId);
    }
    plansOf(ctx).clear(s.id);
    return ctx.sessions.end(s.id, r.value.keep_blocks);
  }
  if (name === "get_status") {
    const list = ctx.sessions.list();
    return {
      sessions: list.map((s) => {
        const recent = ctx.queue.recentRejected(s.id);
        return recent.length ? { ...s, recent_errors: recent } : s;
      }),
      queue: list.map((s) => ({ session_id: s.id, depth: ctx.queue.depth(s.id) })),
      adapters: ctx.hub?.metrics() ?? [],
    };
  }
  if (name === "get_heightmap" || name === "capture_view") {
    const s = ctx.sessions.get(r.value.session_id);
    if (name === "capture_view" && r.value.mode === "ir") {
      return {
        mode: "ir",
        sessions: ctx.sessions.list().map((x) => ({ id: x.id, name: x.name, depth: ctx.queue.depth(x.id) })),
        adapters: ctx.hub?.metrics() ?? [],
      };
    }
    if (!ctx.hub) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    const lines = await ctx.hub.requestHeightmap(
      s.id, s.adapterId, 5000,
      { minX: s.origin[0], minY: s.origin[1], minZ: s.origin[2], dx: s.extent.dx, dy: s.extent.dy, dz: s.extent.dz },
    );
    if (name === "capture_view") {
      if (r.value.mode === "topdown_png") {
        const maxSize = r.value.max_size ?? DEFAULT_MAX_SIZE;
        const rendered = renderHeightPngWithMeta(lines, maxSize);
        const cols = lines.length ? lines[0].length / 2 : 0;
        return {
          mode: "topdown_png",
          png_base64: rendered.png.toString("base64"),
          width: rendered.width,
          height: rendered.height,
          rows: lines.length,
          cols,
          scale: cols ? rendered.width / cols : 0,
          max_size: maxSize,
          downsampled: rendered.downsampled,
          lines,
          note: "height-shaded preview; material colours are not yet included. Image is capped to max_size px on its longest side (nearest-neighbour downsample); prefer get_heightmap or scan_region for large zones",
        };
      }
      return { mode: "heightmap", lines };
    }
    return { lines };
  }
  if (name === "get_players") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    return { players: await ctx.hub.requestPlayers(s.adapterId, s.id, 5000) };
  }
  if (name === "scan_region") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub?.requestScanRegion) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    requireCap(ctx, s.adapterId, "read_deep", "scan_region");
    const detail: string = r.value.detail ?? "both";
    const scan = await ctx.hub.requestScanRegion(s.adapterId, s.id, r.value.box,
      { palette: detail !== "height", height: detail !== "palette" });
    return { detail, ...scan };
  }
  if (name === "scan_light") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub?.requestScanLight) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    requireLightCap(ctx, s.adapterId);
    return ctx.hub.requestScanLight(s.adapterId, s.id, r.value.box, r.value.threshold ?? 8);
  }
  if (name === "get_block") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub?.requestGetBlock) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    return { block: await ctx.hub.requestGetBlock(s.adapterId, s.id, r.value.pos) };
  }
  if (name === "verify_plan") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub?.requestVerifyPlan) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    requireCap(ctx, s.adapterId, "read_deep", "verify_plan");
    const cells = [...expectedCells(r.value.expected).values()];
    const lo: [number, number, number] = [Infinity, Infinity, Infinity];
    const hi: [number, number, number] = [-Infinity, -Infinity, -Infinity];
    for (const c of cells) for (let d = 0; d < 3; d++) {
      lo[d] = Math.min(lo[d], c.pos[d]);
      hi[d] = Math.max(hi[d], c.pos[d]);
    }
    if (cells.length && !ctx.sessions.contains(s, { min: lo, max: hi })) {
      throw Object.assign(new Error("expected cells outside session extent"), { code: "out_of_extent" });
    }
    let skipped = 0;
    let list = cells;
    if (r.value.box) {
      const [min, max] = [r.value.box.min, r.value.box.max];
      list = cells.filter((c) => c.pos[0] >= min[0] && c.pos[0] <= max[0]
        && c.pos[1] >= min[1] && c.pos[1] <= max[1] && c.pos[2] >= min[2] && c.pos[2] <= max[2]);
      skipped = cells.length - list.length;
    }
    if (list.length === 0) return { pass: true, checked: 0, mismatches: [], note: "no expected cells inside box" };
    const res = await ctx.hub.requestVerifyPlan(s.adapterId, s.id, list);
    const out: any = { pass: res.pass, checked: res.checked, mismatches: res.mismatches };
    if (res.truncated) out.truncated = true;
    if (res.mismatched_total > res.mismatches.length) out.mismatched_total = res.mismatched_total;
    if (skipped) out.skipped_outside_box = skipped;
    return cap2kb(out);
  }
  if (name === "find_blocks") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub?.requestFindBlocks) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    requireCap(ctx, s.adapterId, "read_map", "find_blocks");
    const res = await ctx.hub.requestFindBlocks(s.adapterId, s.id, r.value.box, r.value.blocks);
    return { positions: res.positions, total: res.total, truncated: res.truncated };
  }
  if (name === "get_entities") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub?.requestGetEntities) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    requireCap(ctx, s.adapterId, "read_entities", "get_entities");
    const res = await ctx.hub.requestGetEntities(s.adapterId, s.id, r.value.box ?? extentBox(s));
    return { entities: res.entities, total: res.total, truncated: res.truncated };
  }
  if (name === "clear_entities") {
    ctx.sessions.get(r.value.session_id);
    throw Object.assign(new Error("clear_entities is embedded-Paper only in v0.17.0"),
      { code: "entity_clear_unsupported" });
  }
  if (name === "get_biome") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub?.requestGetBiome) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    requireCap(ctx, s.adapterId, "read_map", "get_biome");
    const res = await ctx.hub.requestGetBiome(s.adapterId, s.id, r.value.box);
    return { biome: res.biome, counts: res.counts, sampled: res.sampled };
  }
  if (name === "get_world_state") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    return { world: await ctx.hub.requestWorld(s.adapterId, s.id, 5000) };
  }
  if (name === "get_nbt") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub?.requestNbtRead) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    requireNbtCap(ctx, s.adapterId, "nbt_read", "get_nbt");
    const target = { target: r.value.target, uuid: r.value.uuid, pos: r.value.pos };
    const res = await ctx.hub.requestNbtRead(s.adapterId, s.id, target, r.value.path ?? "");
    return { target: r.value.target, format: res.format ?? "snbt", nbt: res.nbt,
      bytes: res.bytes ?? nbtBytes(res.nbt), hash: res.hash ?? nbtHash(res.nbt),
      ...(r.value.path ? { path: r.value.path } : {}) };
  }
  if (name === "set_nbt") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub?.requestNbtWrite) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    requireNbtCap(ctx, s.adapterId, "nbt_write", "set_nbt");
    validateNbt(r.value.nbt);
    const denied = deniedKeyViolation(r.value.nbt);
    if (denied) throw Object.assign(new Error(denied), { code: "denied_nbt" });
    const target = { target: r.value.target, uuid: r.value.uuid, pos: r.value.pos };
    const res = await ctx.hub.requestNbtWrite(s.adapterId, s.id, target, r.value.nbt,
      r.value.merge ?? true);
    return { target: r.value.target, merge: res.merge ?? (r.value.merge ?? true),
      bytes: res.bytes ?? nbtBytes(r.value.nbt), hash: res.hash ?? nbtHash(r.value.nbt) };
  }
  if (name === "search_registry") {
    if (!ctx.hub?.requestRegistry) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    const m = ctx.hub.metrics();
    const list: any[] = Array.isArray(m) ? m : m ? [m] : [];
    const online = list.filter((x) => x?.online);
    const target = online.find((x) => x.adapterId === "paper-1") ?? online[0];
    if (!target) throw Object.assign(new Error("no online adapter for registry search"), { code: "adapter_offline" });
    const limit = r.value.limit ?? 50;
    const page = r.value.page ?? 0;
    const res = await ctx.hub.requestRegistry(String(target.adapterId), { kind: r.value.kind, query: r.value.query ?? "", limit, page }, 5000);
    const ids = (res.ids ?? []).slice(0, limit);
    return { ids, total: res.total ?? ids.length, has_more: !!res.has_more };
  }
  if (name === "queue_control") {
    const s = ctx.sessions.get(r.value.session_id);
    const action = r.value.action;
    if (action === "cancel") ctx.queue.cancelAll(s.id);
    ctx.hub?.setPaused(s.id, action === "pause");
    ctx.hub?.control(s.id, s.adapterId, action);
    return { state: action };
  }
  if (name === "list_templates") return { templates: [...TEMPLATES.keys()], builtin: BUILTIN_TEMPLATES };
  if (name === "save_template") registerTemplate(r.value.name);
  if (name === "apply_ops") {
    return enqueueOps(r.value.session_id, r.value.ops, ctx);
  }
  if (name === "submit_plan") {
    const sid: string = r.value.session_id;
    const s = ctx.sessions.get(sid);
    const mode = ctx.config.accessMode ?? DEVELOPMENT_DEFAULT_ACCESS_MODE;
    const ops: any[] | undefined = r.value.ops;
    const batchesIn: any[][] | undefined = r.value.ops_batches;
    const actionsIn: Array<{ tool: string; args: Record<string, unknown> }> | undefined = r.value.actions;
    const nbtIn: Array<{ target: "entity" | "block_entity"; uuid?: string; pos?: [number, number, number];
      nbt: string; merge?: boolean }> | undefined = r.value.nbt;
    if (ops && batchesIn) throw Object.assign(new Error("use ops or ops_batches, not both"), { code: "schema" });
    if (!ops && !batchesIn && !actionsIn && !nbtIn) {
      throw Object.assign(new Error("plan must include ops, ops_batches, nbt or actions"), { code: "schema" });
    }
    const batches: any[][] = batchesIn ?? (ops ? [ops] : []);
    const requester: string = r.value.requester ?? s.requester ?? "";
    if (!requester && mode === "askeverytime") {
      throw Object.assign(new Error("access mode askeverytime requires requester "
        + "(online player name) or session_start(requester)"), { code: "requester_required" });
    }
    if (requester) await validateRequesterOnline(ctx, s.adapterId, requester);
    const nbtWrites: Plan["nbtWrites"] = [];
    if (nbtIn) {
      for (let i = 0; i < nbtIn.length; i++) {
        const write = nbtIn[i];
        try {
          validateNbt(write.nbt);
        } catch (e: any) {
          throw Object.assign(new Error(`nbt[${i}] ${e.message}`), { code: e.code ?? "schema" });
        }
        const denied = deniedKeyViolation(write.nbt);
        if (denied) throw Object.assign(new Error(`nbt[${i}] ${denied}`), { code: "denied_nbt" });
        const violation = allowlistViolation(write.nbt);
        if (violation) throw Object.assign(new Error(`nbt[${i}] ${violation}`), { code: "denied_nbt" });
        if (write.merge === false) {
          throw Object.assign(new Error(`nbt[${i}] plan writes always merge; replace requires fullaccess set_nbt`),
            { code: "schema" });
        }
        nbtWrites.push({ target: write.target, uuid: write.uuid, pos: write.pos, nbt: write.nbt, merge: true });
      }
    }
    if (mode === "askeverytime") {
      // The broker bridge has no in-game chat channel, so a pending plan could never be decided.
      throw Object.assign(new Error("approval_unsupported: this broker bridge has no in-game chat approval; "
        + "use the embedded adapter (Paper/Fabric/NeoForge) or set /aibuild access autoapprove|fullaccess"), { code: "approval_unsupported" });
    }
    const store = plansOf(ctx);
    let plan: Plan;
    try {
      plan = store.create({
        sessionId: sid, requester, summary: r.value.summary,
        opsBatches: batches, actions: actionsIn ?? [], nbtWrites, now: planNow(ctx),
      });
    } catch (e: any) {
      throw Object.assign(new Error(e.message), { code: e instanceof PlanError ? e.code : "internal" });
    }
    return await executePlan(plan, ctx);
  }
  if (name === "plan_status") {
    const store = plansOf(ctx);
    const plan = store.get(r.value.plan_id, planNow(ctx));
    if (!plan) throw Object.assign(new Error(`unknown plan: ${r.value.plan_id}`), { code: "plan_not_found" });
    return planView(plan, store, planNow(ctx));
  }
  if (name === "compose_zone") {
    let first = 0;
    let last = 0;
    for (const p of r.value.placements) {
      const op = ctx.queue.enqueue(r.value.session_id, "paste_template", { session_id: r.value.session_id, template: p.template, anchor: p.anchor });
      if (!first) first = op.seq;
      last = op.seq;
    }
    return { ticket_id: `${r.value.session_id}:${first}`, seq: first, seq_end: last, placements: r.value.placements.length };
  }
  if (name === "plan_layout") {
    const plan = computePlan(r.value);
    if (!plan.ok || !r.value.apply) return plan;
    const sid: string = r.value.session_id;
    const s = ctx.sessions.get(sid);
    const allOps: any[] = plan.ops ?? plan.ops_batches?.flat() ?? [];
    let first = 0;
    let last = 0;
    for (const entry of allOps) {
      const { op, ...args } = entry;
      const inner = validateCall(op, { ...args, session_id: sid }, ctx);
      if (!inner.ok) throw Object.assign(new Error(inner.error), { code: inner.code });
      const opName = isSugar(op) ? "fill_box" : op;
      const opValues = isSugar(op) ? sugarPayloads(op, { ...inner.value, session_id: sid }) : [inner.value];
      for (const opValue of opValues) {
        for (const payload of chunkPayload(opName, opValue)) {
          const queued = ctx.queue.enqueue(sid, opName, payload);
          if (!first) first = queued.seq;
          last = queued.seq;
        }
      }
    }
    ctx.hub?.dispatchPending?.(sid, s.adapterId);
    return { ...plan, applied: { ticket_id: `${sid}:${first}`, seq: first, seq_end: last, executed: allOps.length, batches: plan.summary.batches } };
  }
  const opName = isSugar(name) ? "fill_box" : name;
  const opValues = isSugar(name) ? sugarPayloads(name, r.value) : [r.value];
  const payloads = opValues.flatMap((opValue) => chunkPayload(opName, opValue));
  if (opValues.length > 1) {
    let first = 0;
    let last = 0;
    for (const payload of payloads) {
      const queued = ctx.queue.enqueue(r.value.session_id, opName, payload);
      if (!first) first = queued.seq;
      last = queued.seq;
    }
    return {
      ticket_id: `${r.value.session_id}:${first}`, seq: first, seq_end: last, segments: opValues.length,
    };
  }
  if (payloads.length > 1) {
    let first = 0;
    let last = 0;
    for (const payload of payloads) {
      const chunk = ctx.queue.enqueue(r.value.session_id, opName, payload);
      if (!first) first = chunk.seq;
      last = chunk.seq;
    }
    const b = opName === "clone_region" ? opValues[0].src : opValues[0].box;
    const blocks = (b.max[0] - b.min[0] + 1) * (b.max[1] - b.min[1] + 1) * (b.max[2] - b.min[2] + 1);
    return { ticket_id: `${r.value.session_id}:${first}`, seq: first, seq_end: last, chunks: payloads.length, blocks };
  }
  const op = ctx.queue.enqueue(r.value.session_id, opName, payloads[0]);
  return { ticket_id: `${r.value.session_id}:${op.seq}`, seq: op.seq };
}
