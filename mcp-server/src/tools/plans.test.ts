import { describe, it, expect } from "vitest";
import { SessionManager } from "../sessions/manager.js";
import { OpQueue } from "../queue/opQueue.js";
import { PlanStore, PLAN_LIMITS } from "../plans/planStore.js";
import { handleTool } from "./handlers.js";

type Mode = "askeverytime" | "autoapprove" | "fullaccess";

const fakeHub = (players: string[], opts: { actions?: boolean; record?: any[] } = {}) => ({
  requestPlayers: async () => players.map((name) => ({ name, dimension: "world", x: 0, y: 64, z: 0 })),
  metrics: () => [{ adapterId: "paper-1", online: true,
    capabilities: { actions: opts.actions !== false } }],
  requestAction: async (_adapterId: string, action: { tool: string; args: Record<string, unknown> }) => {
    opts.record?.push(action);
    return { ok: true, result: { ok: true, tool: action.tool } };
  },
  dispatchPending: () => 0,
  setPaused: () => undefined,
  control: () => true,
}) as any;

const setup = (accessMode: Mode = "fullaccess", hub?: any) => {
  const sessions = new SessionManager({ maxExtent: { dx: 256, dy: 128, dz: 256 }, lockTtlMs: 600000 });
  const queue = new OpQueue(":memory:");
  const plans = new PlanStore();
  let now = 1_000_000;
  const ctx = {
    sessions, queue, plans, hub, now,
    clock: () => now,
    config: { fineEditMaxCalls: 512, bulkOpsPerCall: 262144, accessMode },
  };
  const advance = (ms: number) => { now += ms; };
  return { sessions, queue, plans, ctx, advance, setNow: (n: number) => { now = n; } };
};

const startSession = async (ctx: any, overrides: Record<string, unknown> = {}) => {
  const s: any = await handleTool("session_start", {
    name: "t", origin: [0, 64, 0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, ...overrides,
  }, ctx);
  return s;
};

describe("plan approval (broker parity)", () => {
  it("autoapprove executes ops batches then actions immediately", async () => {
    const record: any[] = [];
    const hub = fakeHub(["Alice"], { record });
    const { ctx, queue, sessions } = setup("autoapprove", hub);
    const s = await startSession(ctx, { requester: "Alice" });

    const out: any = await handleTool("submit_plan", {
      session_id: s.id, summary: "auto build",
      ops_batches: [
        [{ op: "set_block", pos: [0, 64, 0], block: "minecraft:stone" }],
        [
          { op: "set_block", pos: [1, 64, 0], block: "minecraft:stone" },
          { op: "fill_box", box: { min: [0, 64, 1], max: [1, 64, 1] }, block: "minecraft:dirt" },
        ],
      ],
      actions: [
        { tool: "set_time", args: { time: "night" } },
        { tool: "send_message", args: { player: "Alice", message: "done" } },
      ],
    }, ctx);

    expect(out.status).toBe("executed");
    expect(out.executed).toBe(3);
    expect(out.remaining).toBe(0);
    expect(out.batches).toBe(2);
    expect(out.actions_executed).toBe(2);
    expect(queue.depth(s.id)).toBe(3);
    expect(record.map((a) => a.tool)).toEqual(["set_time", "send_message"]);
    expect(sessions.get(s.id).state).toBe("active");
  });

  it("stops at the first failing op and reports bounded counts", async () => {
    const { ctx, queue } = setup("autoapprove");
    const s = await startSession(ctx);
    const out: any = await handleTool("submit_plan", {
      session_id: s.id, summary: "denied mid-batch",
      ops_batches: [[
        { op: "set_block", pos: [0, 64, 0], block: "minecraft:stone" },
        { op: "set_block", pos: [1, 64, 0], block: "minecraft:command_block" },
        { op: "set_block", pos: [2, 64, 0], block: "minecraft:dirt" },
      ], [
        { op: "set_block", pos: [3, 64, 0], block: "minecraft:stone" },
      ]],
    }, ctx);
    expect(out.status).toBe("failed");
    expect(out.executed).toBe(1);
    expect(out.error_index).toBe(1);
    expect(out.remaining).toBe(3);
    expect(out.first_error).toContain("denied_block");
    expect(queue.depth(s.id)).toBe(1);
  });

  it("marks the plan failed when an action fails after ops", async () => {
    const hub = fakeHub(["Alice"]);
    hub.requestAction = async () => ({ ok: false, error: "player Ghost is not online", code: "unknown_player" });
    const { ctx } = setup("autoapprove", hub);
    const s = await startSession(ctx, { requester: "Alice" });
    const out: any = await handleTool("submit_plan", {
      session_id: s.id, summary: "action fails",
      ops: [{ op: "set_block", pos: [0, 64, 0], block: "minecraft:stone" }],
      actions: [{ tool: "teleport_player", args: { player: "Ghost", pos: [0, 64, 0] } }],
    }, ctx);
    expect(out.status).toBe("failed");
    expect(out.executed).toBe(1);
    expect(out.actions_executed).toBe(0);
    expect(out.first_error).toContain("action[0]");
    expect(out.first_error).toContain("unknown_player");
  });

  it("plan_status is bounded and never echoes payloads", async () => {
    const { ctx } = setup("fullaccess");
    const s = await startSession(ctx);
    const out: any = await handleTool("submit_plan", {
      session_id: s.id, summary: "executed plan",
      ops: [{ op: "set_block", pos: [0, 64, 0], block: "minecraft:stone" }],
    }, ctx);
    const status: any = await handleTool("plan_status", { plan_id: out.plan_id }, ctx);
    expect(status.status).toBe("executed");
    expect(status.executed).toBe(1);
    expect(status.remaining).toBe(0);
    expect(status.ops_total).toBe(1);
    expect(status.actions_total).toBe(0);
    expect(status.ops).toBeUndefined();
    expect(status.actions).toBeUndefined();
    await expect(handleTool("plan_status", { plan_id: "nope" }, ctx))
      .rejects.toMatchObject({ code: "plan_not_found" });
  });

  it("askeverytime returns approval_unsupported on the broker bridge", async () => {
    const hub = fakeHub(["Alice"]);
    const { ctx } = setup("askeverytime", hub);
    const s = await startSession(ctx, { requester: "Alice" });
    await expect(handleTool("submit_plan", {
      session_id: s.id, summary: "needs a human",
      ops: [{ op: "set_block", pos: [0, 64, 0], block: "minecraft:stone" }],
    }, ctx)).rejects.toMatchObject({ code: "approval_unsupported" });
  });

  it("askeverytime requires an online requester at session_start and submit time", async () => {
    const hub = fakeHub(["Alice"]);
    const { ctx } = setup("askeverytime", hub);
    await expect(handleTool("session_start", {
      name: "t", origin: [0, 64, 0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 },
    }, ctx)).rejects.toMatchObject({ code: "requester_required" });
    await expect(handleTool("session_start", {
      name: "t", origin: [0, 64, 0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, requester: "Ghost",
    }, ctx)).rejects.toMatchObject({ code: "requester_offline" });
    await expect(handleTool("session_start", {
      name: "t", origin: [0, 64, 0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, requester: "bad name!",
    }, ctx)).rejects.toMatchObject({ code: "schema", message: expect.stringContaining("requester") });

    const s = await startSession(ctx, { requester: "Alice" });
    await expect(handleTool("submit_plan", {
      session_id: s.id, summary: "x", requester: "Ghost",
      ops: [{ op: "set_block", pos: [0, 64, 0], block: "minecraft:stone" }],
    }, ctx)).rejects.toMatchObject({ code: "requester_offline" });
  });

  it("session_end clears the plan store", async () => {
    const { ctx } = setup("fullaccess");
    const s = await startSession(ctx);
    const out: any = await handleTool("submit_plan", {
      session_id: s.id, summary: "short lived",
      ops: [{ op: "set_block", pos: [0, 64, 0], block: "minecraft:stone" }],
    }, ctx);
    await handleTool("session_end", { session_id: s.id, keep_blocks: true }, ctx);
    await expect(handleTool("plan_status", { plan_id: out.plan_id }, ctx))
      .rejects.toMatchObject({ code: "plan_not_found" });
  });

  it("rejects invalid plan payloads at submit time", async () => {
    const { ctx } = setup("autoapprove");
    const s = await startSession(ctx);
    await expect(handleTool("submit_plan", { session_id: s.id, summary: "x" }, ctx))
      .rejects.toMatchObject({ code: "schema" });
    await expect(handleTool("submit_plan", {
      session_id: s.id, summary: "x",
      ops: [{ op: "send_message", player: "Alice", message: "hi" }],
    }, ctx)).rejects.toMatchObject({ code: "schema" });
    await expect(handleTool("submit_plan", {
      session_id: s.id, summary: "x",
      actions: [{ tool: "teleport_player", args: { player: "Alice" } }],
    }, ctx)).rejects.toMatchObject({ code: "schema" });
  });
});

describe("PlanStore limits", () => {
  it("allows one pending plan per session and expires it lazily", () => {
    const store = new PlanStore();
    const p = store.create({ sessionId: "s", requester: "Alice", summary: "x",
      opsBatches: [[{ op: "set_block" }]], actions: [], now: 1000 });
    expect(() => store.create({ sessionId: "s", requester: "Alice", summary: "y",
      opsBatches: [[{ op: "set_block" }]], actions: [], now: 1000 }))
      .toThrowError(/pending plan/);
    expect(store.get(p.id, 1000)?.status).toBe("pending");
    expect(store.get(p.id, 1000 + PLAN_LIMITS.ttlMs + 1)?.status).toBe("expired");
    const again = store.create({ sessionId: "s", requester: "Alice", summary: "y",
      opsBatches: [[{ op: "set_block" }]], actions: [], now: 1000 + PLAN_LIMITS.ttlMs + 1 });
    expect(again.status).toBe("pending");
  });

  it("caps plans per session at 16", () => {
    const store = new PlanStore();
    for (let i = 0; i < PLAN_LIMITS.maxPlansPerSession; i++) {
      const p = store.create({ sessionId: "s", requester: "", summary: `p${i}`,
        opsBatches: [[{ op: "set_block" }]], actions: [], now: 1 });
      store.deny(p, 1);
    }
    expect(() => store.create({ sessionId: "s", requester: "", summary: "over",
      opsBatches: [[{ op: "set_block" }]], actions: [], now: 1 })).toThrowError(/16 plans/);
  });
});
