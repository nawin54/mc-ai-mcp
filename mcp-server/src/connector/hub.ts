import { randomUUID } from "node:crypto";
import type { WebSocketServer, WebSocket } from "ws";
import type { OpQueue } from "../queue/opQueue.js";
import type { AckMsg, ActionRequest, ActionResponse, ActionResultMsg, AdapterCapabilities, BiomeCount, BlockInfo, EntityInfo, ExpectedCell, FindBlocksResultMsg, FindPosition, GetBiomeResultMsg, GetBlockResultMsg, GetEntitiesResultMsg, HeartbeatMsg, HeightmapResultMsg, InMsg, NbtReadResultMsg, NbtTargetInput, NbtWriteResultMsg, OutMsg, PlanMismatch, PlayerInfo, PlayersResultMsg, RegisterMsg, RegistryPage, RegistryRequest, RegistryResultMsg, ScanLightResult, ScanLightResultMsg, ScanRegionResultMsg, ScanResult, VerifyPlanResultMsg, WorldResultMsg, WorldState } from "./protocol.js";

export type AdapterMetrics = {
  adapterId: string;
  online: boolean;
  watermarks: Record<string, number>;
  mspt: number;
  tps: number;
  capabilities: AdapterCapabilities;
};

export type VerifyOutcome = {
  pass: boolean;
  checked: number;
  mismatches: PlanMismatch[];
  truncated: boolean;
  mismatched_total: number;
};

export type FindOutcome = { positions: FindPosition[]; total: number; truncated: boolean };
export type EntitiesOutcome = { entities: EntityInfo[]; total: number; truncated: boolean };
export type BiomeOutcome = { biome: string | null; counts: BiomeCount[]; sampled: number };
export type ScanLightOutcome = ScanLightResult;
export type NbtReadOutcome = { nbt: string; format?: string; bytes?: number; hash?: string; target?: string; path?: string };
export type NbtWriteOutcome = { target?: string; merge?: boolean; bytes?: number; hash?: string };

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
  private pendingScans = new Map<string, { resolve: (result: ScanResult) => void; reject: (e: Error) => void }>();
  private pendingBlocks = new Map<string, { resolve: (block: BlockInfo | null) => void; reject: (e: Error) => void }>();
  private pendingVerifies = new Map<string, { resolve: (r: VerifyOutcome) => void; reject: (e: Error) => void }>();
  private pendingFinds = new Map<string, { resolve: (r: FindOutcome) => void; reject: (e: Error) => void }>();
  private pendingEntities = new Map<string, { resolve: (r: EntitiesOutcome) => void; reject: (e: Error) => void }>();
  private pendingBiomes = new Map<string, { resolve: (r: BiomeOutcome) => void; reject: (e: Error) => void }>();
  private pendingLights = new Map<string, { resolve: (r: ScanLightOutcome) => void; reject: (e: Error) => void }>();
  private pendingActions = new Map<string, { resolve: (r: ActionResponse) => void; reject: (e: Error) => void }>();
  private pendingNbtReads = new Map<string, { resolve: (r: NbtReadOutcome) => void; reject: (e: Error) => void }>();
  private pendingNbtWrites = new Map<string, { resolve: (r: NbtWriteOutcome) => void; reject: (e: Error) => void }>();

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
      return;
    }
    if (msg.kind === "scan_region_result") {
      const res = msg as ScanRegionResultMsg;
      const pending = this.pendingScans.get(res.requestId);
      if (pending) {
        this.pendingScans.delete(res.requestId);
        if (res.error) pending.reject(Object.assign(new Error(res.error), { code: "adapter_unsupported" }));
        else pending.resolve(res.result ?? {});
      }
      return;
    }
    if (msg.kind === "get_block_result") {
      const res = msg as GetBlockResultMsg;
      const pending = this.pendingBlocks.get(res.requestId);
      if (pending) {
        this.pendingBlocks.delete(res.requestId);
        if (res.error) pending.reject(Object.assign(new Error(res.error), { code: "adapter_unsupported" }));
        else pending.resolve(res.block ?? null);
      }
      return;
    }
    if (msg.kind === "verify_plan_result") {
      const res = msg as VerifyPlanResultMsg;
      const pending = this.pendingVerifies.get(res.requestId);
      if (pending) {
        this.pendingVerifies.delete(res.requestId);
        if (res.error) {
          pending.reject(Object.assign(new Error(res.error), { code: "adapter_unsupported" }));
          return;
        }
        const mismatches = Array.isArray(res.mismatches) ? res.mismatches.slice(0, 10) : [];
        const mismatchedTotal = typeof res.mismatched_total === "number" ? res.mismatched_total : mismatches.length;
        pending.resolve({
          pass: !!res.pass,
          checked: typeof res.checked === "number" ? res.checked : 0,
          mismatches,
          truncated: !!res.truncated || mismatchedTotal > mismatches.length,
          mismatched_total: mismatchedTotal,
        });
      }
      return;
    }
    if (msg.kind === "find_blocks_result") {
      const res = msg as FindBlocksResultMsg;
      const pending = this.pendingFinds.get(res.requestId);
      if (pending) {
        this.pendingFinds.delete(res.requestId);
        if (res.error) {
          pending.reject(Object.assign(new Error(res.error), { code: "adapter_unsupported" }));
          return;
        }
        const positions = Array.isArray(res.positions) ? res.positions.slice(0, 256) : [];
        const total = typeof res.total === "number" ? res.total : positions.length;
        pending.resolve({ positions, total, truncated: !!res.truncated || total > positions.length });
      }
      return;
    }
    if (msg.kind === "get_entities_result") {
      const res = msg as GetEntitiesResultMsg;
      const pending = this.pendingEntities.get(res.requestId);
      if (pending) {
        this.pendingEntities.delete(res.requestId);
        if (res.error) {
          pending.reject(Object.assign(new Error(res.error), { code: "adapter_unsupported" }));
          return;
        }
        const entities = Array.isArray(res.entities) ? res.entities.slice(0, 256) : [];
        const total = typeof res.total === "number" ? res.total : entities.length;
        pending.resolve({ entities, total, truncated: !!res.truncated || total > entities.length });
      }
      return;
    }
    if (msg.kind === "get_biome_result") {
      const res = msg as GetBiomeResultMsg;
      const pending = this.pendingBiomes.get(res.requestId);
      if (pending) {
        this.pendingBiomes.delete(res.requestId);
        if (res.error) {
          pending.reject(Object.assign(new Error(res.error), { code: "adapter_unsupported" }));
          return;
        }
        const counts = Array.isArray(res.counts) ? res.counts.slice(0, 3) : [];
        pending.resolve({
          biome: typeof res.biome === "string" ? res.biome : null,
          counts,
          sampled: typeof res.sampled === "number" ? res.sampled : counts.reduce((n, c) => n + c.count, 0),
        });
      }
    }
    if (msg.kind === "scan_light_result") {
      const res = msg as ScanLightResultMsg;
      const pending = this.pendingLights.get(res.requestId);
      if (!pending) return;
      this.pendingLights.delete(res.requestId);
      if (res.error) {
        pending.reject(Object.assign(new Error(res.error), { code: res.code ?? "light_unsupported" }));
        return;
      }
      pending.resolve(res.result as ScanLightOutcome);
      return;
    }
    if (msg.kind === "action_result") {
      const res = msg as ActionResultMsg;
      const pending = this.pendingActions.get(res.requestId);
      if (pending) {
        this.pendingActions.delete(res.requestId);
        pending.resolve({
          ok: !!res.ok,
          result: res.result,
          error: res.error,
          code: res.code,
        });
      }
    }
    if (msg.kind === "get_nbt_result") {
      const res = msg as NbtReadResultMsg;
      const pending = this.pendingNbtReads.get(res.requestId);
      if (!pending) return;
      this.pendingNbtReads.delete(res.requestId);
      if (res.error || !res.result?.nbt) {
        pending.reject(Object.assign(new Error(res.error ?? "nbt read failed"),
          { code: res.code ?? "nbt_unsupported" }));
        return;
      }
      pending.resolve({
        nbt: res.result.nbt,
        format: res.result.format,
        bytes: res.result.bytes ?? res.result.nbt.length,
        hash: res.result.hash,
        target: res.result.target,
        path: res.result.path,
      });
      return;
    }
    if (msg.kind === "set_nbt_result") {
      const res = msg as NbtWriteResultMsg;
      const pending = this.pendingNbtWrites.get(res.requestId);
      if (!pending) return;
      this.pendingNbtWrites.delete(res.requestId);
      if (res.error) {
        pending.reject(Object.assign(new Error(res.error), { code: res.code ?? "nbt_failed" }));
        return;
      }
      pending.resolve(res.result ?? {});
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

  requestScanRegion(adapterId: string, sessionId: string, box: { min: [number, number, number]; max: [number, number, number] },
                    detail: { palette: boolean; height: boolean }, timeoutMs = 10000): Promise<ScanResult> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<ScanResult>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingScans.delete(requestId);
        reject(new Error("scan_region request timed out"));
      }, timeoutMs);
      this.pendingScans.set(requestId, {
        resolve: (result) => { clearTimeout(timer); resolve(result); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, { v: 1, kind: "request_scan_region", sessionId, requestId, box, palette: detail.palette, height: detail.height });
    });
  }

  requestGetBlock(adapterId: string, sessionId: string, pos: [number, number, number], timeoutMs = 5000): Promise<BlockInfo | null> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<BlockInfo | null>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingBlocks.delete(requestId);
        reject(new Error("get_block request timed out"));
      }, timeoutMs);
      this.pendingBlocks.set(requestId, {
        resolve: (block) => { clearTimeout(timer); resolve(block); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, { v: 1, kind: "request_get_block", sessionId, requestId, pos });
    });
  }

  requestVerifyPlan(adapterId: string, sessionId: string, cells: ExpectedCell[], timeoutMs = 20000): Promise<VerifyOutcome> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<VerifyOutcome>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingVerifies.delete(requestId);
        reject(new Error("verify_plan request timed out"));
      }, timeoutMs);
      this.pendingVerifies.set(requestId, {
        resolve: (r) => { clearTimeout(timer); resolve(r); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, { v: 1, kind: "request_verify_plan", sessionId, requestId, cells });
    });
  }

  requestFindBlocks(adapterId: string, sessionId: string, box: { min: [number, number, number]; max: [number, number, number] },
                    blocks: string[], timeoutMs = 10000): Promise<FindOutcome> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<FindOutcome>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingFinds.delete(requestId);
        reject(new Error("find_blocks request timed out"));
      }, timeoutMs);
      this.pendingFinds.set(requestId, {
        resolve: (r) => { clearTimeout(timer); resolve(r); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, { v: 1, kind: "request_find_blocks", sessionId, requestId, box, blocks });
    });
  }

  requestGetEntities(adapterId: string, sessionId: string, box: { min: [number, number, number]; max: [number, number, number] },
                     timeoutMs = 5000): Promise<EntitiesOutcome> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<EntitiesOutcome>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingEntities.delete(requestId);
        reject(new Error("get_entities request timed out"));
      }, timeoutMs);
      this.pendingEntities.set(requestId, {
        resolve: (r) => { clearTimeout(timer); resolve(r); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, { v: 1, kind: "request_get_entities", sessionId, requestId, box });
    });
  }

  requestGetBiome(adapterId: string, sessionId: string, box: { min: [number, number, number]; max: [number, number, number] },
                  timeoutMs = 10000): Promise<BiomeOutcome> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<BiomeOutcome>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingBiomes.delete(requestId);
        reject(new Error("get_biome request timed out"));
      }, timeoutMs);
      this.pendingBiomes.set(requestId, {
        resolve: (r) => { clearTimeout(timer); resolve(r); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, { v: 1, kind: "request_get_biome", sessionId, requestId, box });
    });
  }

  requestScanLight(adapterId: string, sessionId: string, box: { min: [number, number, number]; max: [number, number, number] },
                   threshold: number, timeoutMs = 10000): Promise<ScanLightOutcome> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<ScanLightOutcome>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingLights.delete(requestId);
        reject(Object.assign(new Error("scan_light request timed out"), { code: "timeout" }));
      }, timeoutMs);
      this.pendingLights.set(requestId, {
        resolve: (r) => { clearTimeout(timer); resolve(r); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, { v: 1, kind: "request_scan_light", sessionId, requestId, box, threshold });
    });
  }

  requestAction(adapterId: string, action: ActionRequest, timeoutMs = 5000): Promise<ActionResponse> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<ActionResponse>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingActions.delete(requestId);
        reject(Object.assign(new Error("action request timed out"), { code: "timeout" }));
      }, timeoutMs);
      this.pendingActions.set(requestId, {
        resolve: (r) => { clearTimeout(timer); resolve(r); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, { v: 1, kind: "request_action", requestId, action });
    });
  }

  requestNbtRead(adapterId: string, sessionId: string, target: NbtTargetInput, path: string,
                 timeoutMs = 10000): Promise<NbtReadOutcome> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<NbtReadOutcome>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingNbtReads.delete(requestId);
        reject(Object.assign(new Error("get_nbt request timed out"), { code: "timeout" }));
      }, timeoutMs);
      this.pendingNbtReads.set(requestId, {
        resolve: (r) => { clearTimeout(timer); resolve(r); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, {
        v: 1, kind: "request_get_nbt", sessionId, requestId,
        target: target.target, uuid: target.uuid, pos: target.pos, path: path || undefined,
      });
    });
  }

  requestNbtWrite(adapterId: string, sessionId: string, target: NbtTargetInput, nbt: string, merge: boolean,
                  timeoutMs = 10000): Promise<NbtWriteOutcome> {
    const st = this.adapters.get(adapterId);
    if (!st || !st.online) return Promise.reject(new Error("adapter offline: " + adapterId));
    const requestId = randomUUID();
    return new Promise<NbtWriteOutcome>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingNbtWrites.delete(requestId);
        reject(Object.assign(new Error("set_nbt request timed out"), { code: "timeout" }));
      }, timeoutMs);
      this.pendingNbtWrites.set(requestId, {
        resolve: (r) => { clearTimeout(timer); resolve(r); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      });
      this.send(st, {
        v: 1, kind: "request_set_nbt", sessionId, requestId,
        target: target.target, uuid: target.uuid, pos: target.pos, nbt, merge,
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
