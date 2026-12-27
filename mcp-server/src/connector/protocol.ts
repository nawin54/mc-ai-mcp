import type { Op } from "../queue/opQueue.js";

export type AdapterCapabilities = {
  topdown_png: boolean;
  native_templates: boolean;
  entity_decor?: boolean;
  block_states?: boolean;
  /** Debug-stick state editing (edit_block_states) validated against the adapter registry. */
  state_edit?: boolean;
  /** Block-state enumeration (list_block_states) supported by this adapter. */
  state_enum?: boolean;
  registry_search?: boolean;
  /** scan_region/verify_plan deep reads supported by this adapter. */
  read_deep?: boolean;
  /** find_blocks/get_biome box map reads supported by this adapter. */
  read_map?: boolean;
  /** get_entities world entity listing supported by this adapter. */
  read_entities?: boolean;
  /** scan_light block/sky/effective light scan supported by this adapter. */
  read_light?: boolean;
  /** Opt-in live actions (teleport/give/message/time/weather/sound) enabled on this adapter. */
  actions?: boolean;
  /** NBT read (get_nbt) supported by this adapter. */
  nbt_read?: boolean;
  /** NBT write (set_nbt and plan nbt writes) supported by this adapter. */
  nbt_write?: boolean;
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
export type RegistryKind = "block" | "entity" | "item" | "dimension";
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

export type FindPosition = { pos: [number, number, number]; id: string };
export type FindBlocksResultMsg = {
  v: 1; kind: "find_blocks_result"; requestId: string;
  positions?: FindPosition[]; total?: number; truncated?: boolean; error?: string;
};
export type EntityInfo = { type: string; uuid: string; pos: [number, number, number] };
export type GetEntitiesResultMsg = {
  v: 1; kind: "get_entities_result"; requestId: string;
  entities?: EntityInfo[]; total?: number; truncated?: boolean; error?: string;
};
export type BiomeCount = { id: string; count: number };
export type GetBiomeResultMsg = {
  v: 1; kind: "get_biome_result"; requestId: string;
  biome?: string | null; counts?: BiomeCount[]; sampled?: number; error?: string;
};
export type LightChannelSummary = { min: number; max: number; avg: number; histogram: number[] };
export type LightDarkCell = {
  pos: [number, number, number]; effective: number; block: number | null; sky: number | null;
};
export type ScanLightResult = {
  cells: number;
  threshold: number;
  effective: LightChannelSummary;
  block: LightChannelSummary | null;
  sky: LightChannelSummary | null;
  dark: LightDarkCell[];
  dark_total: number;
  truncated: boolean;
};
export type ScanLightResultMsg = {
  v: 1; kind: "scan_light_result"; requestId: string;
  result?: ScanLightResult; error?: string; code?: string;
};

/** Typed action request (args are pre-validated by the MCP layer; adapters re-validate). */
export type ActionRequest = { tool: string; args: Record<string, unknown> };
export type ActionResponse = { ok: boolean; result?: unknown; error?: string; code?: string };
export type ActionResultMsg = {
  v: 1; kind: "action_result"; requestId: string;
  ok?: boolean; result?: unknown; error?: string; code?: string;
};

/** NBT target: entity by uuid or pos; block entity by pos (adapter enforces extent/deny-list). */
export type NbtTargetInput = { target: "entity" | "block_entity"; uuid?: string; pos?: [number, number, number] };
export type NbtReadResultMsg = {
  v: 1; kind: "get_nbt_result"; requestId: string;
  result?: { nbt?: string; format?: string; bytes?: number; hash?: string; target?: string; path?: string };
  error?: string; code?: string;
};
export type NbtWriteResultMsg = {
  v: 1; kind: "set_nbt_result"; requestId: string;
  result?: { target?: string; merge?: boolean; bytes?: number; hash?: string };
  error?: string; code?: string;
};

export type InMsg = RegisterMsg | HeartbeatMsg | AckMsg | HeightmapResultMsg | PlayersResultMsg | WorldResultMsg | RegistryResultMsg
  | ScanRegionResultMsg | GetBlockResultMsg | VerifyPlanResultMsg
  | FindBlocksResultMsg | GetEntitiesResultMsg | GetBiomeResultMsg | ScanLightResultMsg | ActionResultMsg
  | NbtReadResultMsg | NbtWriteResultMsg;

export type OutMsg =
  | { v: 1; kind: "dispatch"; sessionId: string; ops: Op[] }
  | { v: 1; kind: "control"; sessionId: string; action: "pause" | "resume" | "cancel" }
  | { v: 1; kind: "request_heightmap"; sessionId: string; requestId: string; bounds?: { minX: number; minY: number; minZ: number; dx: number; dy: number; dz: number } }
  | { v: 1; kind: "request_players"; sessionId: string; requestId: string }
  | { v: 1; kind: "request_world"; sessionId: string; requestId: string }
  | { v: 1; kind: "request_registry"; requestId: string; registry_kind: RegistryKind; query?: string; limit?: number; page?: number }
  | { v: 1; kind: "request_scan_region"; sessionId: string; requestId: string; box: { min: [number, number, number]; max: [number, number, number] }; palette: boolean; height: boolean }
  | { v: 1; kind: "request_get_block"; sessionId: string; requestId: string; pos: [number, number, number] }
  | { v: 1; kind: "request_verify_plan"; sessionId: string; requestId: string; cells: ExpectedCell[] }
  | { v: 1; kind: "request_find_blocks"; sessionId: string; requestId: string; box: { min: [number, number, number]; max: [number, number, number] }; blocks: string[] }
  | { v: 1; kind: "request_get_entities"; sessionId: string; requestId: string; box: { min: [number, number, number]; max: [number, number, number] } }
  | { v: 1; kind: "request_get_biome"; sessionId: string; requestId: string; box: { min: [number, number, number]; max: [number, number, number] } }
  | { v: 1; kind: "request_scan_light"; sessionId: string; requestId: string; box: { min: [number, number, number]; max: [number, number, number] }; threshold: number }
  | { v: 1; kind: "request_get_nbt"; sessionId: string; requestId: string; target: "entity" | "block_entity"; uuid?: string; pos?: [number, number, number]; path?: string }
  | { v: 1; kind: "request_set_nbt"; sessionId: string; requestId: string; target: "entity" | "block_entity"; uuid?: string; pos?: [number, number, number]; nbt: string; merge: boolean }
  | { v: 1; kind: "request_action"; requestId: string; action: ActionRequest };
