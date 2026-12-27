import { WebSocket } from "ws";
import type { Op } from "../queue/opQueue.js";
import type { AdapterCapabilities, OutMsg } from "../connector/protocol.js";

type Vec3 = [number, number, number];
type Box = { min: Vec3; max: Vec3 };
type BlockStates = Record<string, string | number | boolean>;
type EntityRec = { seq: number; ref: string; type: string; pos: Vec3 };
type UndoEntry = { kind: "blocks"; snapshot: Map<string, string> } | { kind: "entity"; ref: string };

export type MockAdapterOpts = {
  url: string;
  adapterId: string;
  token: string;
  capabilities?: AdapterCapabilities;
  entityMax?: number;
};

const key = (x: number, y: number, z: number) => `${x},${y},${z}`;
const SNAPSHOT_RING = 8;

/** Small fixed catalog so registry searches are testable without a live server. */
export const MOCK_REGISTRY: Record<"block" | "entity" | "item" | "dimension", string[]> = {
  block: [
    "minecraft:air", "minecraft:dark_oak_planks", "minecraft:dirt", "minecraft:glass",
    "minecraft:grass_block", "minecraft:oak_fence", "minecraft:oak_planks", "minecraft:oak_stairs",
    "minecraft:smooth_stone", "minecraft:stone", "minecraft:stone_brick_stairs", "minecraft:stone_bricks",
  ],
  entity: [
    "minecraft:armor_stand", "minecraft:chicken", "minecraft:cow", "minecraft:item_frame",
    "minecraft:pig", "minecraft:sheep", "minecraft:skeleton", "minecraft:zombie",
  ],
  item: [
    "minecraft:apple", "minecraft:diamond_sword", "minecraft:oak_stairs", "minecraft:stick",
    "minecraft:stone_sword", "minecraft:water_bucket",
  ],
  dimension: ["minecraft:overworld", "minecraft:the_end", "minecraft:the_nether"],
};

const MOCK_REGISTRY_KINDS = ["block", "entity", "item", "dimension"] as const;

/** Block string with optional state suffix, e.g. minecraft:oak_stairs[facing=east,half=top]. */
export function blockWithStates(id: string, states?: BlockStates): string {
  if (!states || Object.keys(states).length === 0) return id;
  const pairs = Object.keys(states).sort().map((k) => `${k}=${String(states[k])}`);
  return `${id}[${pairs.join(",")}]`;
}

function typeOf(block: string): string {
  const i = block.indexOf("[");
  return i < 0 ? block : block.slice(0, i);
}

export class MockAdapter {
  world = new Map<string, string>();
  /** sessionId -> live spawned entities (registry mirrors the Java adapters). */
  entities = new Map<string, EntityRec[]>();
  /** Ops-per-dispatch-frame history (test observability for apply_ops batching). */
  dispatchLog: number[] = [];
  /** Opt-in action calls received (test observability for the action tools). */
  actionLog: Array<{ tool: string; args: Record<string, unknown> }> = [];
  /** NBT writes received (test observability; the mock stores the SNBT per target key). */
  nbtLog: Array<{ sessionId: string; target: string; key: string; nbt: string; merge: boolean }> = [];
  private nbtStore = new Map<string, string>();
  private undoStacks = new Map<string, UndoEntry[]>();
  private templates = new Map<string, Map<string, string>>();
  private lastRegion = new Map<string, Box>();
  private paused = new Set<string>();
  private ws: WebSocket | null = null;
  private heartbeat: ReturnType<typeof setInterval> | null = null;
  private watermarks: Record<string, number> = {};
  private stopped = false;
  private entitySeq = 0;

  constructor(private opts: MockAdapterOpts) {}

  private get entityMax(): number {
    return this.opts.entityMax ?? 512;
  }

  start(): Promise<void> {
    return new Promise((resolve, reject) => {
      const ws = new WebSocket(this.opts.url);
      this.ws = ws;
      ws.on("open", () => {
        ws.send(JSON.stringify({ v: 1, kind: "register", token: this.opts.token, adapterId: this.opts.adapterId }));
        this.heartbeat = setInterval(() => this.sendHeartbeat(), 500);
        resolve();
      });
      ws.on("error", (e) => { if (!this.stopped) reject(e); });
      ws.on("message", (data) => this.onMessage(data.toString()));
    });
  }

  stop(): Promise<void> {
    this.stopped = true;
    if (this.heartbeat) clearInterval(this.heartbeat);
    const ws = this.ws;
    this.ws = null;
    if (!ws) return Promise.resolve();
    return new Promise((resolve) => {
      if (ws.readyState === WebSocket.CLOSED) return resolve();
      ws.once("close", () => resolve());
      ws.close();
    });
  }

  private sendHeartbeat(): void {
    this.ws?.send(JSON.stringify({
      v: 1, kind: "heartbeat", watermarks: { ...this.watermarks }, mspt: 1.5, tps: 19.9,
      capabilities: this.opts.capabilities ?? { topdown_png: false, native_templates: true, entity_decor: true, block_states: true, registry_search: true, read_deep: true, read_map: true, read_entities: true, read_light: true, actions: true, nbt_read: true, nbt_write: true },
    }));
  }

  /** NBT target key: entity UUID or block/entity pos. */
  private nbtKey(m: any): string {
    return m.uuid ? `entity:${m.uuid}` : `${m.target === "entity" ? "entity@" : "block@"}${(m.pos ?? []).join(",")}`;
  }

  private onMessage(raw: string): void {    let msg: OutMsg;
    try { msg = JSON.parse(raw); } catch { return; }
    if (msg.kind === "dispatch") {
      this.dispatchLog.push(msg.ops.length);
      this.lastRegion.set(msg.sessionId, this.regionOf(msg.ops));
      const acks = [];
      for (const op of msg.ops) {
        try {
          this.applyOp(op);
          acks.push({ v: 1, kind: "ack", sessionId: msg.sessionId, seq: op.seq, state: "applied" });
        } catch (e: any) {
          acks.push({ v: 1, kind: "ack", sessionId: msg.sessionId, seq: op.seq, state: "rejected", reason: String(e?.message ?? e) });
        }
      }
      if (acks.length > 0) {
        this.watermarks[msg.sessionId] = Math.max(this.watermarks[msg.sessionId] ?? 0, msg.ops[msg.ops.length - 1].seq);
      }
      for (const ack of acks) this.ws?.send(JSON.stringify(ack));
      return;
    }
    if (msg.kind === "request_heightmap") {
      this.ws?.send(JSON.stringify({ v: 1, kind: "heightmap_result", requestId: msg.requestId, lines: this.heightmap(msg.sessionId) }));
      return;
    }
    if (msg.kind === "request_registry") {
      const req: any = msg;
      const rawKind = String(req.registry_kind ?? "block");
      const kind = (MOCK_REGISTRY_KINDS as readonly string[]).includes(rawKind) ? rawKind as keyof typeof MOCK_REGISTRY : "block";
      const q = String(req.query ?? "").toLowerCase();
      const limit = Math.min(50, Math.max(1, Number(req.limit) || 50));
      const page = Math.max(0, Number(req.page) || 0);
      const hits = MOCK_REGISTRY[kind].filter((id) => id.includes(q)).sort();
      const from = Math.min(hits.length, page * limit);
      const ids = hits.slice(from, from + limit);
      this.ws?.send(JSON.stringify({
        v: 1, kind: "registry_result", requestId: req.requestId, ids,
        total: hits.length, has_more: from + ids.length < hits.length,
      }));
      return;
    }
    if (msg.kind === "request_scan_region") {
      const m: any = msg;
      const b = m.box ?? {};
      this.ws?.send(JSON.stringify({
        v: 1, kind: "scan_region_result", requestId: m.requestId,
        result: this.scanRegion(b.min, b.max, !!m.palette, !!m.height),
      }));
      return;
    }
    if (msg.kind === "request_get_block") {
      const m: any = msg;
      const p = m.pos ?? [];
      this.ws?.send(JSON.stringify({
        v: 1, kind: "get_block_result", requestId: m.requestId,
        block: this.blockInfo(this.world.get(key(p[0], p[1], p[2]))),
      }));
      return;
    }
    if (msg.kind === "request_verify_plan") {
      const m: any = msg;
      this.ws?.send(JSON.stringify({ v: 1, kind: "verify_plan_result", requestId: m.requestId, ...this.verifyPlan(m.cells ?? []) }));
      return;
    }
    if (msg.kind === "request_find_blocks") {
      const m: any = msg;
      this.ws?.send(JSON.stringify({ v: 1, kind: "find_blocks_result", requestId: m.requestId, ...this.findBlocks(m.box ?? {}, m.blocks ?? []) }));
      return;
    }
    if (msg.kind === "request_get_entities") {
      const m: any = msg;
      this.ws?.send(JSON.stringify({ v: 1, kind: "get_entities_result", requestId: m.requestId, ...this.listEntities(m.sessionId, m.box ?? {}) }));
      return;
    }
    if (msg.kind === "request_get_biome") {
      const m: any = msg;
      this.ws?.send(JSON.stringify({ v: 1, kind: "get_biome_result", requestId: m.requestId, ...this.biomeCounts(m.box ?? {}) }));
      return;
    }
    if (msg.kind === "request_scan_light") {
      const m: any = msg;
      const b = m.box ?? {};
      const cells = Math.max(0, (Number(b.max?.[0]) - Number(b.min?.[0]) + 1)
        * (Number(b.max?.[1]) - Number(b.min?.[1]) + 1)
        * (Number(b.max?.[2]) - Number(b.min?.[2]) + 1)) || 0;
      const histogram = Array(16).fill(0);
      histogram[15] = cells;
      const summary = { min: cells ? 15 : 0, max: cells ? 15 : 0, avg: cells ? 15 : 0, histogram };
      this.ws?.send(JSON.stringify({
        v: 1, kind: "scan_light_result", requestId: m.requestId,
        result: { cells, threshold: m.threshold ?? 8, effective: summary, block: summary, sky: summary,
          dark: [], dark_total: 0, truncated: false },
      }));
      return;
    }
    if (msg.kind === "request_get_nbt") {
      const m: any = msg;
      const k = this.nbtKey(m);
      this.ws?.send(JSON.stringify({
        v: 1, kind: "get_nbt_result", requestId: m.requestId,
        result: { target: m.target, format: "snbt", nbt: this.nbtStore.get(k) ?? "{CustomName:\"Mock\"}",
          bytes: (this.nbtStore.get(k) ?? "").length, hash: "sha256:mock" },
      }));
      return;
    }
    if (msg.kind === "request_set_nbt") {
      const m: any = msg;
      const k = this.nbtKey(m);
      this.nbtLog.push({ sessionId: m.sessionId, target: String(m.target), key: k, nbt: String(m.nbt), merge: !!m.merge });
      this.nbtStore.set(k, String(m.nbt));
      this.ws?.send(JSON.stringify({
        v: 1, kind: "set_nbt_result", requestId: m.requestId,
        result: { target: m.target, merge: !!m.merge, bytes: String(m.nbt).length, hash: "sha256:mock" },
      }));
      return;
    }
    if (msg.kind === "request_action") {
      const m: any = msg;
      const action = m.action ?? {};
      this.actionLog.push({ tool: String(action.tool ?? ""), args: action.args ?? {} });
      this.ws?.send(JSON.stringify({
        v: 1, kind: "action_result", requestId: m.requestId,
        ok: true, result: { ok: true, tool: action.tool },
      }));
      return;
    }
    if (msg.kind === "control") {
      if (msg.action === "pause") this.paused.add(msg.sessionId);
      else if (msg.action === "resume") this.paused.delete(msg.sessionId);
      else if (msg.action === "cancel") this.paused.delete(msg.sessionId);
    }
  }

  private blockInfo(raw: string | undefined): { id: string; states?: Record<string, string> } | null {
    if (!raw) return null;
    const i = raw.indexOf("[");
    if (i < 0) return { id: raw };
    const id = raw.slice(0, i);
    const states: Record<string, string> = {};
    for (const pair of raw.slice(i + 1, raw.lastIndexOf("]")).split(",")) {
      const eq = pair.indexOf("=");
      if (eq > 0) states[pair.slice(0, eq)] = pair.slice(eq + 1);
    }
    return { id, states };
  }

  private scanRegion(min: number[], max: number[], palette: boolean, height: boolean): any {
    const [x0, y0, z0] = [min[0] | 0, min[1] | 0, min[2] | 0];
    const [x1, y1, z1] = [max[0] | 0, max[1] | 0, max[2] | 0];
    const counts = new Map<string, number>();
    let minY: number | null = null;
    let maxY: number | null = null;
    let water = false;
    let lava = false;
    const isAir = (id: string) => id === "minecraft:air" || id.endsWith("_air");
    for (let x = x0; x <= x1; x++)
      for (let z = z0; z <= z1; z++) {
        let top: number | null = null;
        for (let y = y1; y >= y0; y--) {
          const raw = this.world.get(key(x, y, z));
          if (!raw) continue;
          const info = typeOf(raw);
          if (palette) counts.set(info, (counts.get(info) ?? 0) + 1);
          if (palette) {
            if (info.includes("water")) water = true;
            if (info.includes("lava")) lava = true;
          }
          if (top === null && !isAir(info)) {
            top = y;
            if (!palette) {
              if (info.includes("water")) water = true;
              if (info.includes("lava")) lava = true;
            }
          }
          if (!palette && top !== null) break;
        }
        if (top !== null) {
          minY = minY === null ? top : Math.min(minY, top);
          maxY = maxY === null ? top : Math.max(maxY, top);
        }
      }
    const out: any = {};
    if (palette) {
      out.palette = [...counts.entries()]
        .map(([id, count]) => ({ id, count }))
        .sort((a, b) => b.count - a.count || a.id.localeCompare(b.id))
        .slice(0, 12);
    }
    if (height) {
      out.min_y = minY;
      out.max_y = maxY;
    }
    out.water = water;
    out.lava = lava;
    out.cells = (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
    return out;
  }

  private verifyPlan(cells: Array<{ pos: number[]; block: string }>): any {
    let mismatchedTotal = 0;
    const mismatches: any[] = [];
    for (const c of cells) {
      const p = c.pos ?? [];
      const expected = typeOf(String(c.block ?? ""));
      const actual = typeOf(this.world.get(key(p[0], p[1], p[2])) ?? "minecraft:air");
      if (expected !== actual) {
        mismatchedTotal++;
        if (mismatches.length < 10) mismatches.push({ pos: p, expected, actual });
      }
    }
    return { pass: mismatchedTotal === 0, checked: cells.length, mismatches, truncated: mismatchedTotal > mismatches.length, mismatched_total: mismatchedTotal };
  }

  private findBlocks(box: { min?: number[]; max?: number[] }, blocks: string[]): any {
    const min = box.min ?? [0, 0, 0];
    const max = box.max ?? [0, 0, 0];
    const wanted = new Set(blocks.map((b) => typeOf(String(b))));
    const positions: any[] = [];
    let total = 0;
    for (let x = min[0]; x <= max[0]; x++)
      for (let y = min[1]; y <= max[1]; y++)
        for (let z = min[2]; z <= max[2]; z++) {
          const raw = this.world.get(key(x, y, z));
          if (!raw) continue;
          const id = typeOf(raw);
          if (!wanted.has(id)) continue;
          total++;
          if (positions.length < 256) positions.push({ pos: [x, y, z], id });
        }
    return { positions, total, truncated: total > positions.length };
  }

  private listEntities(sessionId: string, box: { min?: number[]; max?: number[] }): any {
    const min = box.min ?? [0, 0, 0];
    const max = box.max ?? [0, 0, 0];
    const inside = (p: Vec3) => p[0] >= min[0] && p[0] <= max[0] && p[1] >= min[1] && p[1] <= max[1] && p[2] >= min[2] && p[2] <= max[2];
    const entities: any[] = [];
    let total = 0;
    for (const e of this.entities.get(sessionId) ?? []) {
      if (!inside(e.pos)) continue;
      total++;
      if (entities.length < 256) entities.push({ type: e.type, uuid: e.ref, pos: e.pos });
    }
    return { entities, total, truncated: total > entities.length };
  }

  /** Mock biome: a column is river when its top block is water, else plains. */
  private biomeCounts(box: { min?: number[]; max?: number[] }): any {
    const min = box.min ?? [0, 0, 0];
    const max = box.max ?? [0, 0, 0];
    const counts = new Map<string, number>();
    for (let x = min[0]; x <= max[0]; x++)
      for (let z = min[2]; z <= max[2]; z++) {
        let biome = "minecraft:plains";
        for (let y = max[1]; y >= min[1]; y--) {
          const raw = this.world.get(key(x, y, z));
          if (!raw) continue;
          if (typeOf(raw).includes("water")) biome = "minecraft:river";
          break;
        }
        counts.set(biome, (counts.get(biome) ?? 0) + 1);
      }
    const entries = [...counts.entries()]
      .map(([id, count]) => ({ id, count }))
      .sort((a, b) => b.count - a.count || a.id.localeCompare(b.id));
    return { biome: entries[0]?.id ?? null, counts: entries.slice(0, 3), sampled: entries.reduce((n, e) => n + e.count, 0) };
  }

  private regionOf(ops: Op[]): Box {
    for (const op of ops) {
      const p: any = op.payload;
      const b: Box | undefined = p?.box ?? (p?.src ? { min: p.src.min, max: p.src.max } : undefined);
      if (b) {
        const end = p?.dst ?? p?.anchor ?? b.max;
        return { min: [Math.min(b.min[0], end[0]), Math.min(b.min[1], end[1]), Math.min(b.min[2], end[2])],
                 max: [Math.max(b.max[0], end[0]), Math.max(b.max[1], end[1]), Math.max(b.max[2], end[2])] };
      }
    }
    return { min: [0, 0, 0], max: [7, 3, 7] };
  }

  private pushUndo(sessionId: string, entry: UndoEntry): void {
    const stack = this.undoStacks.get(sessionId) ?? [];
    stack.push(entry);
    while (stack.length > SNAPSHOT_RING) stack.shift();
    this.undoStacks.set(sessionId, stack);
  }

  private snapshot(sessionId: string): void {
    this.pushUndo(sessionId, { kind: "blocks", snapshot: new Map(this.world) });
  }

  private set(x: number, y: number, z: number, block: string): void {
    if (block === "minecraft:air") this.world.delete(key(x, y, z));
    else this.world.set(key(x, y, z), block);
  }

  private spawnEntity(sessionId: string, seq: number, type: string, pos: Vec3): string {
    const list = this.entities.get(sessionId) ?? [];
    if (list.length >= this.entityMax) throw new Error("entity_limit");
    const ref = `mock-e${++this.entitySeq}`;
    list.push({ seq, ref, type, pos });
    this.entities.set(sessionId, list);
    this.pushUndo(sessionId, { kind: "entity", ref });
    return ref;
  }

  private killEntity(sessionId: string, ref: string): boolean {
    const list = this.entities.get(sessionId) ?? [];
    const idx = list.findIndex((e) => e.ref === ref);
    if (idx < 0) return false;
    list.splice(idx, 1);
    return true;
  }

  applyOp(op: Op): void {
    const p: any = op.payload;
    const sid = (p?.session_id as string) ?? op.sessionId;
    const mutating = ["fill_box", "replace_blocks", "set_block", "clone_region", "paste_template", "clear_foundation"].includes(op.type);
    if (mutating) this.snapshot(sid);
    if (op.type === "fill_box") {
      const b: Box = p.box;
      const block = blockWithStates(p.block, p.states);
      const holes: Box[] = Array.isArray(p.holes) ? p.holes : [];
      const inHole = (x: number, y: number, z: number) =>
        holes.some((h) => x >= h.min[0] && x <= h.max[0] && y >= h.min[1] && y <= h.max[1] && z >= h.min[2] && z <= h.max[2]);
      for (let x = b.min[0]; x <= b.max[0]; x++)
        for (let y = b.min[1]; y <= b.max[1]; y++)
          for (let z = b.min[2]; z <= b.max[2]; z++) {
            if (inHole(x, y, z)) continue;
            this.set(x, y, z, block);
          }
    } else if (op.type === "replace_blocks") {
      const b: Box = p.box;
      const from = new Set<string>(Array.isArray(p.from) ? p.from : [p.from]);
      const to = blockWithStates(p.to, p.to_states);
      for (let x = b.min[0]; x <= b.max[0]; x++)
        for (let y = b.min[1]; y <= b.max[1]; y++)
          for (let z = b.min[2]; z <= b.max[2]; z++) {
            const cur = this.world.get(key(x, y, z));
            if (cur !== undefined && from.has(typeOf(cur))) this.set(x, y, z, to);
          }
    } else if (op.type === "set_block") {
      this.set(p.pos[0], p.pos[1], p.pos[2], blockWithStates(p.block, p.states));
    } else if (op.type === "clone_region") {
      const b: Box = p.src;
      const captured = new Map<string, string>();
      for (let x = b.min[0]; x <= b.max[0]; x++)
        for (let y = b.min[1]; y <= b.max[1]; y++)
          for (let z = b.min[2]; z <= b.max[2]; z++) {
            const v = this.world.get(key(x, y, z));
            if (v) captured.set(key(x - b.min[0], y - b.min[1], z - b.min[2]), v);
          }
      for (const [k, v] of captured) {
        const [dx, dy, dz] = k.split(",").map(Number);
        this.set(p.dst[0] + dx, p.dst[1] + dy, p.dst[2] + dz, v);
      }
    } else if (op.type === "paste_template") {
      const tpl = this.templates.get(p.template);
      if (tpl) {
        for (const [k, v] of tpl) {
          const [dx, dy, dz] = k.split(",").map(Number);
          this.set(p.anchor[0] + dx, p.anchor[1] + dy, p.anchor[2] + dz, v);
        }
      }
    } else if (op.type === "save_template") {
      const b: Box = p.region;
      const tpl = new Map<string, string>();
      for (let x = b.min[0]; x <= b.max[0]; x++)
        for (let y = b.min[1]; y <= b.max[1]; y++)
          for (let z = b.min[2]; z <= b.max[2]; z++) {
            const v = this.world.get(key(x, y, z));
            if (v) tpl.set(key(x - b.min[0], y - b.min[1], z - b.min[2]), v);
          }
      this.templates.set(p.name, tpl);
    } else if (op.type === "clear_foundation") {
      const b: Box = p.region;
      const depth = p.depth ?? 1;
      for (let x = b.min[0]; x <= b.max[0]; x++)
        for (let y = b.min[1] - depth; y <= b.max[1]; y++)
          for (let z = b.min[2]; z <= b.max[2]; z++) this.set(x, y, z, "minecraft:air");
    } else if (op.type === "spawn_armor_stand" || op.type === "spawn_display" || op.type === "spawn_item_frame" || op.type === "summon_mob") {
      const type = op.type === "summon_mob" ? (p.type ?? "minecraft:pig")
        : op.type === "spawn_armor_stand" ? "minecraft:armor_stand"
        : op.type === "spawn_item_frame" ? "minecraft:item_frame"
        : `minecraft:${p.kind ?? "item"}_display`;
      this.spawnEntity(sid, op.seq, type, p.pos);
    } else if (op.type === "session_end") {
      if (p.keep_blocks === false) this.entities.delete(sid);
      this.undoStacks.delete(sid);
    } else if (op.type === "undo_last") {
      const n = p.ops ?? 1;
      const stack = this.undoStacks.get(sid) ?? [];
      for (let i = 0; i < n; i++) {
        const entry = stack.pop();
        if (!entry) break;
        if (entry.kind === "blocks") this.world = entry.snapshot;
        else this.killEntity(sid, entry.ref);
      }
    }
  }

  heightmap(sessionId: string): string[] {
    const r = this.lastRegion.get(sessionId) ?? { min: [0, 0, 0], max: [7, 3, 7] };
    const width = r.max[0] - r.min[0] + 1;
    const depth = r.max[2] - r.min[2] + 1;
    const lines: string[] = [];
    for (let z = r.min[2]; z <= r.max[2]; z++) {
      let line = "";
      for (let x = r.min[0]; x <= r.max[0]; x++) {
        let top = 0;
        for (let y = r.max[1]; y >= r.min[1]; y--) {
          if (this.world.has(key(x, y, z))) { top = y + 1; break; }
        }
        line += Math.min(top, 35).toString(36);
      }
      lines.push(line);
    }
    if (lines.length === 0 || width === 0 || depth === 0) return ["0"];
    return lines;
  }
}
