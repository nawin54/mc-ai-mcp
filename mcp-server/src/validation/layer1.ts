import { getTool, BUILD_GUIDE_TOPICS, ACTION_TOOL_NAMES } from "../tools/schemas.js";
import { compileSugar } from "../tools/sugar.js";
import { deniedKeyViolation } from "../tools/nbt.js";
import { DEFAULT_DENIED_BLOCKS } from "../config.js";
import type { SessionManager, Session } from "../sessions/manager.js";
import type { OpQueue } from "../queue/opQueue.js";
import type { RegistryPage, RegistryRequest } from "../connector/protocol.js";
import type { PlanStore } from "../plans/planStore.js";

export type Limits = {
  fineEditMaxCalls: number;
  bulkOpsPerCall: number;
  /** Adapter deny-list snapshot; omitted -> the default three blocked ids. */
  deniedBlocks?: ReadonlySet<string>;
  /** Direct-call policy; omitted -> release default (askeverytime since v0.15.0). */
  accessMode?: "askeverytime" | "autoapprove" | "fullaccess";
};
export type AdapterHubLike = {
  requestHeightmap(
    sessionId: string,
    adapterId: string,
    timeoutMs?: number,
    bounds?: { minX: number; minY: number; minZ: number; dx: number; dy: number; dz: number },
  ): Promise<string[]>;
  metrics(adapterId?: string): unknown;
  isOnline?(adapterId: string): boolean;
  dispatchPending?(sessionId: string, adapterId: string): number;
  requestPlayers(adapterId: string, sessionId: string, timeoutMs?: number): Promise<unknown[]>;
  requestWorld(adapterId: string, sessionId: string, timeoutMs?: number): Promise<unknown>;
  requestRegistry?(adapterId: string, req: RegistryRequest, timeoutMs?: number): Promise<RegistryPage>;
  requestScanRegion?(adapterId: string, sessionId: string, box: { min: number[]; max: number[] },
    detail: { palette: boolean; height: boolean }, timeoutMs?: number): Promise<any>;
  requestScanLight?(adapterId: string, sessionId: string, box: { min: number[]; max: number[] },
    threshold: number, timeoutMs?: number): Promise<any>;
  requestGetBlock?(adapterId: string, sessionId: string, pos: [number, number, number], timeoutMs?: number): Promise<any>;
  requestVerifyPlan?(adapterId: string, sessionId: string, cells: Array<{ pos: [number, number, number]; block: string }>,
    timeoutMs?: number): Promise<any>;
  requestFindBlocks?(adapterId: string, sessionId: string, box: { min: number[]; max: number[] },
    blocks: string[], timeoutMs?: number): Promise<any>;
  requestGetEntities?(adapterId: string, sessionId: string, box: { min: number[]; max: number[] },
    timeoutMs?: number): Promise<any>;
  requestGetBiome?(adapterId: string, sessionId: string, box: { min: number[]; max: number[] },
    timeoutMs?: number): Promise<any>;
  requestAction?(adapterId: string, action: { tool: string; args: Record<string, unknown> },
    timeoutMs?: number): Promise<{ ok: boolean; result?: unknown; error?: string; code?: string }>;
  requestNbtRead?(adapterId: string, sessionId: string,
    target: { target: "entity" | "block_entity"; uuid?: string; pos?: [number, number, number] },
    path: string, timeoutMs?: number): Promise<{ nbt: string; format?: string; bytes?: number; hash?: string }>;
  requestNbtWrite?(adapterId: string, sessionId: string,
    target: { target: "entity" | "block_entity"; uuid?: string; pos?: [number, number, number] },
    nbt: string, merge: boolean, timeoutMs?: number): Promise<{ target?: string; merge?: boolean; bytes?: number; hash?: string }>;
  setPaused(sessionId: string, paused: boolean): void;
  control(sessionId: string, adapterId: string, action: "pause" | "resume" | "cancel"): boolean;
};
export type Ctx = { sessions: SessionManager; queue: OpQueue; now: number; config: Limits; hub?: AdapterHubLike; auditWho?: () => string;
  /** Plan store (v0.15 plan approval); a process-local default is used when omitted. */
  plans?: PlanStore;
  /** Wall-clock supplier for plan TTL (tests inject a fake); defaults to Date.now. */
  clock?: () => number;
};
type Result = { ok: true; value: any } | { ok: false; error: string; code: string };

const BULK = new Set(["fill_box", "replace_blocks", "clone_region", "paste_template", "clear_foundation"]);
const ENTITY_TOOLS = new Set(["spawn_armor_stand", "spawn_display", "spawn_item_frame", "summon_mob"]);
const DEFAULT_DENIED_SET: ReadonlySet<string> = new Set(DEFAULT_DENIED_BLOCKS);
const quota = new Map<string, number>(); // sessionId -> set_block count (process-local; resets on restart, acceptable v1)

const deniedSet = (ctx: Ctx): ReadonlySet<string> => ctx.config.deniedBlocks ?? DEFAULT_DENIED_SET;

/** Block id an op would place, or undefined when the tool places no block id. */
function placedBlockId(tool: string, v: any): string | undefined {
  switch (tool) {
    case "set_block":
    case "fill_box":
      return v.block;
    case "wall_run":
    case "floor_slab":
      return v.material;
    case "replace_blocks":
      return v.to; // replacing a denied block away stays allowed
    default:
      return undefined;
  }
}

export const BUILTIN_TEMPLATES = ["hut-8x8", "tower-r6", "walkway-4x16"];
export const TEMPLATES = new Map<string, true>(BUILTIN_TEMPLATES.map((n) => [n, true as const]));

export function registerTemplate(name: string): void {
  TEMPLATES.set(name, true);
}

export function validateCall(tool: string, raw: unknown, ctx: Ctx): Result {
  let def;
  try { def = getTool(tool); } catch { return { ok: false, error: "unknown tool", code: "unknown_tool" }; }
  const parsed = def.input.safeParse(raw);
  if (!parsed.success) return { ok: false, error: parsed.error.message, code: "schema" };
  const v: any = parsed.data;

  if (tool === "session_start" || tool === "list_templates" || tool === "get_status" || tool === "search_registry"
    || tool === "list_block_states" || tool === "plan_status") return { ok: true, value: v };

  if (tool === "build_guide") {
    if (v.topic && !(BUILD_GUIDE_TOPICS as readonly string[]).includes(v.topic)) {
      return { ok: false, error: `invalid_topic: ${v.topic}; valid topics: ${BUILD_GUIDE_TOPICS.join("|")}`, code: "invalid_topic" };
    }
    return { ok: true, value: v };
  }

  if ((ACTION_TOOL_NAMES as readonly string[]).includes(tool)) {
    if (tool === "play_sound" && ((v.player === undefined) === (v.pos === undefined))) {
      return { ok: false, error: "exactly one of player or pos", code: "schema" };
    }
    return { ok: true, value: v };
  }

  if (tool === "plan_layout") {
    if (!v.apply) return { ok: true, value: v };
    if (typeof v.session_id !== "string") return { ok: false, error: "apply requires session_id", code: "schema" };
    let ps: Session;
    try { ps = ctx.sessions.get(v.session_id); } catch { return { ok: false, error: "session is not active", code: "session_inactive" }; }
    if (ps.state !== "active") return { ok: false, error: "session is not active", code: "session_inactive" };
    const top = v.origin[1] + v.floors * v.floor_height - 1 + (v.roof ? 1 : 0);
    const bb = {
      min: v.origin as [number, number, number],
      max: [v.origin[0] + v.footprint.dx - 1, top, v.origin[2] + v.footprint.dz - 1] as [number, number, number],
    };
    if (!ctx.sessions.contains(ps, bb)) return { ok: false, error: "layout outside session extent", code: "out_of_extent" };
    return { ok: true, value: v };
  }

  let s: Session;
  try { s = ctx.sessions.get(v.session_id); } catch { return { ok: false, error: "session is not active", code: "session_inactive" }; }
  if (s.state !== "active") return { ok: false, error: "session is not active", code: "session_inactive" };
  ctx.sessions.expireStale(ctx.now);

  const placed = placedBlockId(tool, v);
  if (placed !== undefined && deniedSet(ctx).has(placed.toLowerCase())) {
    return { ok: false, error: `denied_block: ${placed} is on the denied-blocks list`, code: "denied_block" };
  }

  if (BULK.has(tool)) {
    const b = v.box ?? v.region ?? v.src;
    if (b && !ctx.sessions.contains(s, b)) return { ok: false, error: "box outside session extent", code: "out_of_extent" };
  }
  if (tool === "wall_run" || tool === "floor_slab") {
    const c = compileSugar(tool, v);
    if (!c.ok) return { ok: false, error: c.error, code: "schema" };
    if (!ctx.sessions.contains(s, c.box)) return { ok: false, error: "box outside session extent", code: "out_of_extent" };
    const n = (c.box.max[0] - c.box.min[0] + 1) * (c.box.max[1] - c.box.min[1] + 1) * (c.box.max[2] - c.box.min[2] + 1);
    if (n > ctx.config.bulkOpsPerCall) return { ok: false, error: "op too large; split the call", code: "op_too_large" };
    return { ok: true, value: v };
  }
  if (tool === "fill_box" && v.holes) {
    for (let i = 0; i < v.holes.length; i++) {
      const hb = v.holes[i];
      for (let d = 0; d < 3; d++) {
        if (hb.min[d] > hb.max[d]) return { ok: false, error: `holes[${i}] is inverted`, code: "schema" };
      }
      if (!containsBox(v.box, hb)) return { ok: false, error: `holes[${i}] outside box`, code: "schema" };
    }
  }
  if (tool === "fill_box" || tool === "replace_blocks" || tool === "clone_region" || tool === "clear_foundation" || tool === "paste_template") {
    const b = v.box ?? v.region ?? v.src;
    if (b) {
      const n = (b.max[0]-b.min[0]+1) * (b.max[1]-b.min[1]+1) * (b.max[2]-b.min[2]+1);
      if (n > ctx.config.bulkOpsPerCall) return { ok: false, error: "op too large; split the call", code: "op_too_large" };
    }
  }
  if (tool === "scan_region" || tool === "scan_light") {
    const b = v.box;
    if (!ctx.sessions.contains(s, b)) return { ok: false, error: "box outside session extent", code: "out_of_extent" };
    const n = (b.max[0]-b.min[0]+1) * (b.max[1]-b.min[1]+1) * (b.max[2]-b.min[2]+1);
    if (n > 1_048_576) return { ok: false, error: `${tool} box too large; split the region`, code: "op_too_large" };
    if (tool === "scan_light") {
      if (v.threshold !== undefined && (!Number.isInteger(v.threshold) || v.threshold < 0 || v.threshold > 15)) {
        return { ok: false, error: "threshold must be an integer 0..15", code: "schema" };
      }
      return { ok: true, value: { ...v, threshold: v.threshold ?? 8 } };
    }
  }
  if (tool === "find_blocks" || tool === "get_biome") {
    const b = v.box;
    if (!ctx.sessions.contains(s, b)) return { ok: false, error: "box outside session extent", code: "out_of_extent" };
    const n = (b.max[0]-b.min[0]+1) * (b.max[1]-b.min[1]+1) * (b.max[2]-b.min[2]+1);
    if (n > 1_048_576) return { ok: false, error: `${tool} box too large; split the region`, code: "op_too_large" };
  }
  if (tool === "get_entities" && v.box && !ctx.sessions.contains(s, v.box)) {
    return { ok: false, error: "box outside session extent", code: "out_of_extent" };
  }
  if (tool === "get_block") {
    if (!ctx.sessions.contains(s, { min: v.pos, max: v.pos })) {
      return { ok: false, error: "pos outside session extent", code: "out_of_extent" };
    }
  }
  if (tool === "edit_block_states") {
    if (v.merge === false) {
      return { ok: false, error: "merge=false is not supported; edit_block_states only patches", code: "schema" };
    }
    if (!ctx.sessions.contains(s, { min: v.pos, max: v.pos })) {
      return { ok: false, error: "pos outside session extent", code: "out_of_extent" };
    }
  }
  if (tool === "get_nbt" || tool === "set_nbt") {
    if (v.target === "block_entity" && !v.pos) {
      return { ok: false, error: "block_entity target requires pos", code: "schema" };
    }
    if (v.target === "entity" && !v.uuid && !v.pos) {
      return { ok: false, error: "entity target requires uuid or pos", code: "schema" };
    }
    if (v.uuid && !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(v.uuid)) {
      return { ok: false, error: "uuid must be a valid UUID", code: "schema" };
    }
    if (v.pos && !ctx.sessions.contains(s, { min: v.pos, max: v.pos })) {
      return { ok: false, error: "pos outside session extent", code: "out_of_extent" };
    }
    if (tool === "set_nbt") {
      const snbt: string = v.nbt;
      const bytes = Buffer.byteLength(snbt, "utf8");
      if (bytes > 32 * 1024) {
        return { ok: false, error: `nbt must be <= ${32 * 1024} bytes (got ${bytes})`, code: "nbt_too_large" };
      }
      if (!snbt.trimStart().startsWith("{")) {
        return { ok: false, error: "nbt must be an SNBT compound {...}", code: "schema" };
      }
      const denied = deniedKeyViolation(snbt);
      if (denied) return { ok: false, error: denied, code: "denied_nbt" };
    }
  }
  if (tool === "verify_plan" && v.box && !ctx.sessions.contains(s, v.box)) {
    return { ok: false, error: "box outside session extent", code: "out_of_extent" };
  }
  if (tool === "save_template") {
    const b = v.region;
    if (b) {
      const n = (b.max[0]-b.min[0]+1) * (b.max[1]-b.min[1]+1) * (b.max[2]-b.min[2]+1);
      if (n > 8192) return { ok: false, error: "save region too large; modules <= 8192 blocks", code: "op_too_large" };
    }
  }
  if (tool === "set_block") {
    const used = quota.get(s.id) ?? 0;
    if (used >= ctx.config.fineEditMaxCalls) return { ok: false, error: "fine-edit quota exhausted; use bulk tools", code: "fine_edit_quota" };
    quota.set(s.id, used + 1);
  }
  if (tool === "replace_blocks") {
    const BLOCK_ID_RE = /^[a-z0-9_.-]+:[a-z0-9_./-]+$/;
    const from: unknown[] = Array.isArray(v.from) ? v.from : [v.from];
    if (from.length < 1 || from.length > 16) return { ok: false, error: "from must be 1..16 block ids", code: "schema" };
    for (const id of from) {
      if (typeof id !== "string" || id.length === 0 || !BLOCK_ID_RE.test(id)) {
        return { ok: false, error: `invalid from block id: ${String(id)}`, code: "schema" };
      }
    }
    if (typeof v.to !== "string" || v.to.length === 0 || !BLOCK_ID_RE.test(v.to)) {
      return { ok: false, error: `invalid to block id: ${String(v.to)}`, code: "schema" };
    }
  }
  if (tool === "paste_template" && !templateExists(v.template)) return { ok: false, error: "unknown template", code: "unknown_template" };
  if (tool === "compose_zone") {
    for (const p of v.placements) {
      if (!templateExists(p.template)) return { ok: false, error: `unknown template: ${p.template}`, code: "unknown_template" };
      if (!ctx.sessions.contains(s, { min: p.anchor, max: p.anchor })) return { ok: false, error: "anchor outside session extent", code: "out_of_extent" };
    }
  }
  if (ENTITY_TOOLS.has(tool)) {
    if (!ctx.sessions.contains(s, { min: v.pos, max: v.pos })) {
      return { ok: false, error: "pos outside session extent", code: "out_of_extent" };
    }
  }
  if (tool === "spawn_display") {
    if (v.kind === "item" && !v.item) return { ok: false, error: "kind=item requires item", code: "schema" };
    if (v.kind === "block" && !v.block) return { ok: false, error: "kind=block requires block", code: "schema" };
    if (v.kind === "text" && !v.text) return { ok: false, error: "kind=text requires text", code: "schema" };
  }
  return { ok: true, value: v };
}

function templateExists(name: string): boolean { return TEMPLATES.has(name); }

function containsBox(outer: { min: number[]; max: number[] }, inner: { min: number[]; max: number[] }): boolean {
  for (let d = 0; d < 3; d++) {
    if (inner.min[d] < outer.min[d] || inner.max[d] > outer.max[d]) return false;
  }
  return true;
}
