import { WebSocket } from "ws";
import type { Op } from "../queue/opQueue.js";
import type { OutMsg } from "../connector/protocol.js";

type Vec3 = [number, number, number];
type Box = { min: Vec3; max: Vec3 };

export type MockAdapterOpts = {
  url: string;
  adapterId: string;
  token: string;
  capabilities?: { topdown_png: boolean; native_templates: boolean };
};

const key = (x: number, y: number, z: number) => `${x},${y},${z}`;
const SNAPSHOT_RING = 8;

export class MockAdapter {
  world = new Map<string, string>();
  private snapshots: Map<string, string>[] = [];
  private templates = new Map<string, Map<string, string>>();
  private lastRegion = new Map<string, Box>();
  private paused = new Set<string>();
  private ws: WebSocket | null = null;
  private heartbeat: ReturnType<typeof setInterval> | null = null;
  private watermarks: Record<string, number> = {};
  private stopped = false;

  constructor(private opts: MockAdapterOpts) {}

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
    if (!ws) return Promise.resolve();
    return new Promise((resolve) => { ws.once("close", () => resolve()); ws.close(); });
  }

  private sendHeartbeat(): void {
    this.ws?.send(JSON.stringify({
      v: 1, kind: "heartbeat", watermarks: { ...this.watermarks }, mspt: 1.5, tps: 19.9,
      capabilities: this.opts.capabilities ?? { topdown_png: false, native_templates: true },
    }));
  }

  private onMessage(raw: string): void {
    let msg: OutMsg;
    try { msg = JSON.parse(raw); } catch { return; }
    if (msg.kind === "dispatch") {
      this.lastRegion.set(msg.sessionId, this.regionOf(msg.ops));
      for (const op of msg.ops) this.applyOp(op);
      const acks = msg.ops.map((op) => ({ v: 1, kind: "ack", sessionId: msg.sessionId, seq: op.seq, state: "applied" }));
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
    if (msg.kind === "control") {
      if (msg.action === "pause") this.paused.add(msg.sessionId);
      else if (msg.action === "resume") this.paused.delete(msg.sessionId);
      else if (msg.action === "cancel") this.paused.delete(msg.sessionId);
    }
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

  private snapshot(): void {
    this.snapshots.push(new Map(this.world));
    if (this.snapshots.length > SNAPSHOT_RING) this.snapshots.shift();
  }

  private set(x: number, y: number, z: number, block: string): void {
    if (block === "minecraft:air") this.world.delete(key(x, y, z));
    else this.world.set(key(x, y, z), block);
  }

  applyOp(op: Op): void {
    const p: any = op.payload;
    const mutating = ["fill_box", "replace_blocks", "set_block", "clone_region", "paste_template", "clear_foundation"].includes(op.type);
    if (mutating) this.snapshot();
    if (op.type === "fill_box") {
      const b: Box = p.box;
      for (let x = b.min[0]; x <= b.max[0]; x++)
        for (let y = b.min[1]; y <= b.max[1]; y++)
          for (let z = b.min[2]; z <= b.max[2]; z++) this.set(x, y, z, p.block);
    } else if (op.type === "replace_blocks") {
      const b: Box = p.box;
      const from = new Set<string>(Array.isArray(p.from) ? p.from : [p.from]);
      for (let x = b.min[0]; x <= b.max[0]; x++)
        for (let y = b.min[1]; y <= b.max[1]; y++)
          for (let z = b.min[2]; z <= b.max[2]; z++) {
            const cur = this.world.get(key(x, y, z));
            if (cur !== undefined && from.has(cur)) this.set(x, y, z, p.to);
          }
    } else if (op.type === "set_block") {
      this.set(p.pos[0], p.pos[1], p.pos[2], p.block);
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
    } else if (op.type === "undo_last") {
      const n = p.ops ?? 1;
      for (let i = 0; i < n; i++) {
        const snap = this.snapshots.pop();
        if (snap) this.world = snap;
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
