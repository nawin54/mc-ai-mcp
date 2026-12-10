import type { Op } from "../queue/opQueue.js";

export type AdapterCapabilities = {
  topdown_png: boolean;
  native_templates: boolean;
  entity_decor?: boolean;
  block_states?: boolean;
  registry_search?: boolean;
  /** scan_region/verify_plan deep reads supported by this adapter. */
  read_deep?: boolean;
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

export type ScanPaletteEntry = { id: string; count: number };
export type ScanResult = {
  palette?: ScanPaletteEntry[];
  min_y?: number | null;
  max_y?: number | null;
  water?: boolean;
  lava?: boolean;
  cells?: number;
};
export type ScanRegionResultMsg = { v: 1; kind: "scan_region_result"; requestId: string; result?: ScanResult; error?: string };
export type BlockInfo = { id: string; states?: Record<string, string> };
export type GetBlockResultMsg = { v: 1; kind: "get_block_result"; requestId: string; block?: BlockInfo | null; error?: string };
export type PlanMismatch = { pos: [number, number, number]; expected: string; actual: string };
export type VerifyPlanResultMsg = {
  v: 1; kind: "verify_plan_result"; requestId: string;
  pass?: boolean; checked?: number; mismatches?: PlanMismatch[]; truncated?: boolean; mismatched_total?: number; error?: string;
};
export type ExpectedCell = { pos: [number, number, number]; block: string };

export type InMsg = RegisterMsg | HeartbeatMsg | AckMsg | HeightmapResultMsg | PlayersResultMsg | WorldResultMsg | RegistryResultMsg
  | ScanRegionResultMsg | GetBlockResultMsg | VerifyPlanResultMsg;

export type OutMsg =
  | { v: 1; kind: "dispatch"; sessionId: string; ops: Op[] }
  | { v: 1; kind: "control"; sessionId: string; action: "pause" | "resume" | "cancel" }
  | { v: 1; kind: "request_heightmap"; sessionId: string; requestId: string; bounds?: { minX: number; minY: number; minZ: number; dx: number; dy: number; dz: number } }
  | { v: 1; kind: "request_players"; sessionId: string; requestId: string }
  | { v: 1; kind: "request_world"; sessionId: string; requestId: string }
  | { v: 1; kind: "request_registry"; requestId: string; registry_kind: RegistryKind; query?: string; limit?: number; page?: number }
  | { v: 1; kind: "request_scan_region"; sessionId: string; requestId: string; box: { min: [number, number, number]; max: [number, number, number] }; palette: boolean; height: boolean }
  | { v: 1; kind: "request_get_block"; sessionId: string; requestId: string; pos: [number, number, number] }
  | { v: 1; kind: "request_verify_plan"; sessionId: string; requestId: string; cells: ExpectedCell[] };
