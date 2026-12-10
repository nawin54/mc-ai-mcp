import type { Op } from "../queue/opQueue.js";

export type AdapterCapabilities = {
  topdown_png: boolean;
  native_templates: boolean;
  entity_decor?: boolean;
  block_states?: boolean;
  registry_search?: boolean;
};
export type RegisterMsg = { v: 1; kind: "register"; token: string; adapterId: string };
export type HeartbeatMsg = {
  v: 1;
  kind: "heartbeat";
  watermarks: Record<string, number>;
  mspt: number;
  tps: number;
  capabilities: AdapterCapabilities;
};
export type AckMsg = {
  v: 1;
  kind: "ack";
  sessionId: string;
  seq: number;
  state: "applied" | "rejected";
  reason?: string;
};
export type HeightmapResultMsg = { v: 1; kind: "heightmap_result"; requestId: string; lines: string[] };
export type PlayerInfo = { name: string; dimension: string; x: number; y: number; z: number; health?: number };
export type PlayersResultMsg = { v: 1; kind: "players_result"; requestId: string; players: PlayerInfo[] };
export type WorldState = { time: number; weather: string; dimension?: string };
export type WorldResultMsg = { v: 1; kind: "world_result"; requestId: string; world: WorldState };
export type RegistryKind = "block" | "entity";
export type RegistryRequest = { kind: RegistryKind; query?: string; limit?: number; page?: number };
export type RegistryPage = { ids: string[]; total: number; has_more: boolean };
export type RegistryResultMsg = { v: 1; kind: "registry_result"; requestId: string; ids: string[]; total: number; has_more: boolean };

export type InMsg = RegisterMsg | HeartbeatMsg | AckMsg | HeightmapResultMsg | PlayersResultMsg | WorldResultMsg | RegistryResultMsg;

export type OutMsg =
  | { v: 1; kind: "dispatch"; sessionId: string; ops: Op[] }
  | { v: 1; kind: "control"; sessionId: string; action: "pause" | "resume" | "cancel" }
  | { v: 1; kind: "request_heightmap"; sessionId: string; requestId: string; bounds?: { minX: number; minY: number; minZ: number; dx: number; dy: number; dz: number } }
  | { v: 1; kind: "request_players"; sessionId: string; requestId: string }
  | { v: 1; kind: "request_world"; sessionId: string; requestId: string }
  | { v: 1; kind: "request_registry"; requestId: string; registry_kind: RegistryKind; query?: string; limit?: number; page?: number };
