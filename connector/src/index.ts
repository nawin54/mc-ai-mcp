// Connector protocol v1 — shared types (adapter dials out, JSON over WS).

export type Vec3 = [number, number, number];
export type Box = { min: Vec3; max: Vec3 };

export type Op = { seq: number; sessionId: string; type: string; payload: unknown; state: string; reason?: string };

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
  | { v: 1; kind: "request_heightmap"; sessionId: string; requestId: string };
