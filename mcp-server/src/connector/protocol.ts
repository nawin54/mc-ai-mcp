import type { Op } from "../queue/opQueue.js";

export type RegisterMsg = { v: 1; kind: "register"; token: string; adapterId: string };
export type HeartbeatMsg = {
  v: 1;
  kind: "heartbeat";
  watermarks: Record<string, number>;
  mspt: number;
  tps: number;
  capabilities: { topdown_png: boolean; native_templates: boolean };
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

export type InMsg = RegisterMsg | HeartbeatMsg | AckMsg | HeightmapResultMsg;

export type OutMsg =
  | { v: 1; kind: "dispatch"; sessionId: string; ops: Op[] }
  | { v: 1; kind: "control"; sessionId: string; action: "pause" | "resume" | "cancel" }
  | { v: 1; kind: "request_heightmap"; sessionId: string; requestId: string; bounds?: { minX: number; minY: number; minZ: number; dx: number; dy: number; dz: number } };
