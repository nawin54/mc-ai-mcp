import { randomUUID } from "node:crypto";

export type PlanStatus = "pending" | "approved" | "denied" | "expired" | "executed" | "failed";
export type PlanAction = { tool: string; args: Record<string, unknown> };
/** One validated plan NBT write (target + SNBT payload); contents are never echoed. */
export type PlanNbtWrite = {
  target: "entity" | "block_entity";
  uuid?: string;
  pos?: [number, number, number];
  nbt: string;
  merge: boolean;
};
export type Plan = {
  id: string;
  sessionId: string;
  requester: string;
  summary: string;
  opsBatches: unknown[][];
  actions: PlanAction[];
  nbtWrites: PlanNbtWrite[];
  status: PlanStatus;
  createdAt: number;
  expiresAt: number;
  updatedAt: number;
  executed: number;
  remaining: number;
  actionsExecuted: number;
  nbtExecuted: number;
  /** Absolute ops index of the first failed op, or -1 for action/other failures. */
  errorIndex: number;
  firstError?: string;
};

export const PLAN_LIMITS = {
  maxPendingPerSession: 1,
  maxPlansPerSession: 16,
  maxOpsPerBatch: 256,
  maxBatches: 64,
  maxActions: 16,
  maxNbtWrites: 16,
  maxSummary: 512,
  ttlMs: 120_000,
} as const;

export class PlanError extends Error {
  code: string;
  constructor(code: string, message: string) {
    super(message);
    this.code = code;
  }
}

/** Per-session approval plans (parity with mcai.core.control.PlanRegistry). */
export class PlanStore {
  private plans = new Map<string, Plan>();

  create(input: {
    sessionId: string; requester: string; summary: string;
    opsBatches: unknown[][]; actions: PlanAction[]; nbtWrites?: PlanNbtWrite[]; now: number;
  }): Plan {
    let count = 0;
    let pending = false;
    for (const p of this.plans.values()) {
      if (p.sessionId !== input.sessionId) continue;
      this.expireIfDue(p, input.now);
      count++;
      if (p.status === "pending") pending = true;
    }
    if (pending) throw new PlanError("pending_plan_exists", "session already has a pending plan; decide it first");
    if (count >= PLAN_LIMITS.maxPlansPerSession) {
      throw new PlanError("plan_limit", `session already has ${PLAN_LIMITS.maxPlansPerSession} plans`);
    }
    const opsTotal = input.opsBatches.reduce((n, b) => n + b.length, 0);
    const plan: Plan = {
      id: randomUUID(), sessionId: input.sessionId, requester: input.requester, summary: input.summary,
      opsBatches: input.opsBatches, actions: input.actions, nbtWrites: input.nbtWrites ?? [],
      status: "pending",
      createdAt: input.now, expiresAt: input.now + PLAN_LIMITS.ttlMs, updatedAt: input.now,
      executed: 0, remaining: opsTotal, actionsExecuted: 0, nbtExecuted: 0, errorIndex: -1,
    };
    this.plans.set(plan.id, plan);
    return plan;
  }

  get(id: string, now: number): Plan | undefined {
    const p = this.plans.get(id);
    if (p) this.expireIfDue(p, now);
    return p;
  }

  approve(p: Plan, now: number): void {
    p.status = "approved";
    p.updatedAt = now;
  }

  deny(p: Plan, now: number): void {
    p.status = "denied";
    p.updatedAt = now;
  }

  executed(p: Plan, executedOps: number, nbtExecuted: number, actionsExecuted: number, now: number): void {
    p.status = "executed";
    p.executed = executedOps;
    p.remaining = Math.max(0, this.opsTotal(p) - executedOps);
    p.nbtExecuted = nbtExecuted;
    p.actionsExecuted = actionsExecuted;
    p.updatedAt = now;
  }

  failed(p: Plan, executedOps: number, nbtExecuted: number, actionsExecuted: number,
         errorIndex: number, error: string, now: number): void {
    p.status = "failed";
    p.executed = executedOps;
    p.remaining = Math.max(0, this.opsTotal(p) - executedOps);
    p.nbtExecuted = nbtExecuted;
    p.actionsExecuted = actionsExecuted;
    p.errorIndex = errorIndex;
    p.firstError = error.length > 300 ? error.slice(0, 300) : error;
    p.updatedAt = now;
  }

  /** Drops every plan of a session (session_end parity with Java). */
  clear(sessionId: string): void {
    for (const [id, p] of this.plans) if (p.sessionId === sessionId) this.plans.delete(id);
  }

  opsTotal(p: Plan): number {
    return p.opsBatches.reduce((n, b) => n + b.length, 0);
  }

  private expireIfDue(p: Plan, now: number): void {
    if (p.status === "pending" && now > p.expiresAt) {
      p.status = "expired";
      p.updatedAt = now;
    }
  }
}
