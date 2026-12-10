import { randomUUID } from "node:crypto";
import type { WebSocketServer, WebSocket } from "ws";
import type { OpQueue } from "../queue/opQueue.js";
import type { AckMsg, AdapterCapabilities, HeartbeatMsg, HeightmapResultMsg, InMsg, OutMsg, PlayerInfo, PlayersResultMsg, RegisterMsg, RegistryPage, RegistryRequest, RegistryResultMsg, WorldResultMsg, WorldState } from "./protocol.js";

export type AdapterMetrics = {
  adapterId: string;
  online: boolean;
  watermarks: Record<string, number>;
  mspt: number;
  tps: number;
  capabilities: AdapterCapabilities;
};

type AdapterState = {
  ws: WebSocket;
  watermarks: Record<string, number>;
  mspt: number;
  tps: number;
  capabilities: AdapterCapabilities;
  online: boolean;
  sentUpTo: Map<string, number>;
};

const DISPATCH_WINDOW = 256;

export class AdapterHub {
  private adapters = new Map<string, AdapterState>();
  private paused = new Set<string>();
  private pendingHeightmaps = new Map<string, { resolve: (lines: string[]) => void; reject: (e: Error) => void }>();
  private pendingPlayers = new Map<string, { resolve: (players: PlayerInfo[]) => void; reject: (e: Error) => void }>();
  private pendingWorlds = new Map<string, { resolve: (world: WorldState) => void; reject: (e: Error) => void }>();
  private pendingRegistries = new Map<string, { resolve: (page: RegistryPage) => void; reject: (e: Error) => void }>();

  constructor(private queue: OpQueue, private opts: { adapterTokens: Record<string, string> }) {}

  attach(wss: WebSocketServer): void {
    wss.on("connection", (ws) => {
      let adapterId: string | null = null;
      ws.on("message", (data) => {
        let msg: InMsg;
        try {
          msg = JSON.parse(data.toString());
        } catch {
          return;
        }
        if (!adapterId) {
          if (msg?.kind !== "register") {
            ws.close(4002, "register required");
            return;
          }
          const reg = msg as RegisterMsg;
          if (this.opts.adapterTokens[reg.adapterId] !== reg.token) {
            ws.close(4001, "bad token");
            return;
          }
          adapterId = reg.adapterId;
          this.adapters.set(adapterId, {
            ws,
            watermarks: {},
            mspt: 0,
            tps: 0,
            capabilities: { topdown_png: false, native_templates: false },
            online: true,
            sentUpTo: new Map(),
          });
          return;
        }
        this.handleMessage(adapterId, msg);
      });
      ws.on("close", () => {
        if (!adapterId) return;
        const st = this.adapters.get(adapterId);
        if (st && st.ws === ws) st.online = false;
      });
    });
  }

  private handleMessage(adapterId: string, msg: InMsg): void {
    const st = this.adapters.get(adapterId);
    if (!st) return;
    if (msg.kind === "heartbeat") {
      const hb = msg as HeartbeatMsg;
      st.watermarks = hb.watermarks;
      st.mspt = hb.mspt;
      st.tps = hb.tps;
      st.capabilities = hb.capabilities;
      return;
    }
    if (msg.kind === "ack") {
      const ack = msg as AckMsg;
      if (ack.state === "applied") this.queue.markApplied(ack.seq, ack.sessionId);
      else this.queue.markRejected(ack.seq, ack.reason ?? "rejected", ack.sessionId);
      return;
    }
    if (msg.kind === "heightmap_result") {
      const res = msg as HeightmapResultMsg;
      const pending = this.pendingHeightmaps.get(res.requestId);
      if (pending) {
        this.pendingHeightmaps.delete(res.requestId);
        pending.resolve(res.lines);
      }
      return;
    }
    if (msg.kind === "players_result") {
      const res = msg as PlayersResultMsg;
      const pending = this.pendingPlayers.get(res.requestId);
      if (pending) {
        this.pendingPlayers.delete(res.requestId);
        pending.resolve(res.players ?? []);
      }
      return;
    }
    if (msg.kind === "world_result") {
      const res = msg as WorldResultMsg;
      const pending = this.pendingWorlds.get(res.requestId);
      if (pending) {
        this.pendingWorlds.delete(res.requestId);
        pending.resolve(res.world ?? { time: 0, weather: "clear" });
      }
      return;
    }
    if (msg.kind === "registry_result") {
      const res = msg as RegistryResultMsg;
      const pending = this.pendingRegistries.get(res.requestId);
      if (pending) {
        this.pendingRegistries.delete(res.requestId);
        const ids = Array.isArray(res.ids) ? res.ids : [];
        pending.resolve({ ids, total: typeof res.total === "number" ? res.total : ids.length, has_more: !!res.has_more });
      }
    }
  }

  dispatchPending(sessionId: string, adapterId: string): number {
    if (this.paused.has(sessionId)) return 0;
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return 0;
    const watermark = Math.max(st.watermarks[sessionId] ?? 0, st.sentUpTo.get(sessionId) ?? 0);
    const ops = this.queue.pendingAfter(sessionId, watermark).slice(0, DISPATCH_WINDOW);
    if (ops.length === 0) return 0;
    for (const op of ops) this.queue.markDispatched(op.seq, sessionId);
    st.sentUpTo.set(sessionId, ops[ops.length - 1].seq);
    this.send(st, { v: 1, kind: "dispatch", sessionId, ops });
    return ops.length;
  }

  requestHeightmap(sessionId: string, adapterId: string, timeoutMs = 5000, bounds?: { minX: number; minY: number; minZ: number; dx: number; dy: number; dz: number }): Promise<string[]> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<string[]>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingHeightmaps.delete(requestId);
        reject(new Error("heightmap request timed out"));
      }, timeoutMs);
      this.pendingHeightmaps.set(requestId, {
        resolve: (lines) => { clearTimeout(timer); resolve(lines); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, { v: 1, kind: "request_heightmap", sessionId, requestId, bounds });
    });
  }

  requestPlayers(adapterId: string, sessionId: string, timeoutMs = 5000): Promise<PlayerInfo[]> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<PlayerInfo[]>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingPlayers.delete(requestId);
        reject(new Error("players request timed out"));
      }, timeoutMs);
      this.pendingPlayers.set(requestId, {
        resolve: (players) => { clearTimeout(timer); resolve(players); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, { v: 1, kind: "request_players", sessionId, requestId });
    });
  }

  requestWorld(adapterId: string, sessionId: string, timeoutMs = 5000): Promise<WorldState> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<WorldState>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingWorlds.delete(requestId);
        reject(new Error("world request timed out"));
      }, timeoutMs);
      this.pendingWorlds.set(requestId, {
        resolve: (world) => { clearTimeout(timer); resolve(world); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, { v: 1, kind: "request_world", sessionId, requestId });
    });
  }

  requestRegistry(adapterId: string, req: RegistryRequest, timeoutMs = 5000): Promise<RegistryPage> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<RegistryPage>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingRegistries.delete(requestId);
        reject(new Error("registry request timed out"));
      }, timeoutMs);
      this.pendingRegistries.set(requestId, {
        resolve: (page) => { clearTimeout(timer); resolve(page); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, {
        v: 1, kind: "request_registry", requestId, registry_kind: req.kind,
        query: req.query ?? "", limit: req.limit ?? 50, page: req.page ?? 0,
      });
    });
  }

  setPaused(sessionId: string, paused: boolean): void {
    if (paused) this.paused.add(sessionId);
    else this.paused.delete(sessionId);
  }

  /** Relays a queue_control to the adapter so it also parks/clears in-flight frames. */
  control(sessionId: string, adapterId: string, action: "pause" | "resume" | "cancel"): boolean {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return false;
    this.send(st, { v: 1, kind: "control", sessionId, action });
    return true;
  }

  isOnline(adapterId: string): boolean {
    return this.adapters.get(adapterId)?.online ?? false;
  }

  metrics(adapterId?: string): AdapterMetrics | AdapterMetrics[] | undefined {
    const one = (id: string, st: AdapterState): AdapterMetrics => ({
      adapterId: id,
      online: st.online,
      watermarks: { ...st.watermarks },
      mspt: st.mspt,
      tps: st.tps,
      capabilities: { ...st.capabilities },
    });
    if (adapterId) {
      const st = this.adapters.get(adapterId);
      return st ? one(adapterId, st) : undefined;
    }
    return [...this.adapters.entries()].map(([id, st]) => one(id, st));
  }

  private send(st: AdapterState, msg: OutMsg): void {
    if (st.ws.readyState === st.ws.OPEN) st.ws.send(JSON.stringify(msg));
  }
}
