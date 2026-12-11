import { describe, it, expect } from "vitest";
import { computePlan } from "./planLayout.js";
import { SessionManager } from "../sessions/manager.js";
import { OpQueue } from "../queue/opQueue.js";
import { handleTool } from "./handlers.js";

const HOTEL = {
  origin: [0, 100, 0] as [number, number, number],
  footprint: { dx: 43, dz: 23 },
  floors: 5,
  floor_height: 5,
  materials: {
    wall: "minecraft:white_concrete",
    floor: "minecraft:smooth_stone",
    column: "minecraft:quartz_block",
    window: "minecraft:glass",
  },
  corridor_width: 3,
  room: { dx: 10, dz: 9 },
  window_spacing: 3,
  stair_core: { dx: 5, dz: 5, position: "nw" as const },
  roof: true,
};

describe("plan_layout computePlan", () => {
  const r = computePlan(HOTEL);

  it("golden hotel fits and is deterministic", () => {
    expect(r.ok).toBe(true);
    expect(JSON.stringify(computePlan(HOTEL))).toBe(JSON.stringify(r));
  });

  it("golden hotel counts match TEST_3 (~8 rooms/floor, corridor 3, stair 5x5)", () => {
    if (!r.ok) throw new Error(r.error);
    expect(r.summary.rooms_per_floor).toBe(7); // 8 slots - 1 replaced by the stair core
    expect(r.summary.total_rooms).toBe(35);
    expect(r.summary.columns_per_row).toBe(4);
    expect(r.summary.ops_count).toBe(96);
    expect(r.summary.height).toBe(26);
    expect(r.summary.blocks_estimate).toBe(12472);
  });

  it("emits only wall_run/floor_slab/fill_box ops in plan order", () => {
    if (!r.ok) throw new Error(r.error);
    const ops = r.ops!;
    expect(ops[0].op).toBe("floor_slab");
    const kinds = new Set(ops.map((o) => o.op));
    expect([...kinds].sort()).toEqual(["fill_box", "floor_slab", "wall_run"]);
    expect(ops[ops.length - 1].op).toBe("floor_slab"); // roof slab
  });

  it("corridor walls carry one door per room column", () => {
    if (!r.ok) throw new Error(r.error);
    const allDoors = r.ops!.filter(
      (o) => o.op === "wall_run" && (o as any).openings && (o as any).openings.every((x: any) => x.type === "door"),
    );
    expect(allDoors.length).toBeGreaterThan(0);
    expect((allDoors[0] as any).openings).toHaveLength(4);
  });

  it("without stair and roof: 8 rooms/floor and 85 ops", () => {
    const b = computePlan({ ...HOTEL, stair_core: undefined, roof: false });
    if (!b.ok) throw new Error(b.error);
    expect(b.summary.rooms_per_floor).toBe(8);
    expect(b.summary.ops_count).toBe(85);
  });

  it("fit mismatch returns numbers that make the depth work", () => {
    const bad = computePlan({ ...HOTEL, room: { dx: 10, dz: 4 } });
    expect(bad.ok).toBe(false);
    if (bad.ok) return;
    expect(bad.code).toBe("fit");
    expect(bad.suggestions?.room_dz).toBe(9);
    expect(bad.suggestions?.footprint_dz).toBe(13);
  });

  it("too-wide rooms suggest a workable room.dx", () => {
    const bad = computePlan({ ...HOTEL, footprint: { dx: 9, dz: 23 } });
    expect(bad.ok).toBe(false);
    if (bad.ok) return;
    expect(bad.suggestions?.room_dx).toBe(7);
  });

  it("window density above 32 per wall is rejected with a spacing fix", () => {
    const bad = computePlan({ ...HOTEL, footprint: { dx: 256, dz: 23 }, room: { dx: 63, dz: 9 }, window_spacing: 1 });
    expect(bad.ok).toBe(false);
    if (bad.ok) return;
    expect(bad.suggestions?.window_spacing).toBe(8);
  });
});

describe("plan_layout advisory limits + confirm", () => {
  const BIG = { ...HOTEL, footprint: { dx: 300, dz: 23 }, window_spacing: 10, floors: 1 };

  it("beyond recommended without confirm returns needs_confirmation", () => {
    const r = computePlan(BIG);
    expect(r.ok).toBe(false);
    if (r.ok) return;
    expect(r.code).toBe("needs_confirmation");
    if (r.code !== "needs_confirmation") return;
    expect(r.beyond).toEqual([{ param: "footprint.dx", value: 300, recommended: 256 }]);
    expect(r.blocks_estimate).toBeGreaterThan(0);
    expect(r.advice).toContain("confirm:true");
    expect(r.error).toContain("recommended limits");
  });

  it("confirm:true proceeds and returns the same list as warnings", () => {
    const base = computePlan(BIG);
    if (base.ok || base.code !== "needs_confirmation") throw new Error("expected needs_confirmation");
    const r = computePlan({ ...BIG, confirm: true });
    expect(r.ok).toBe(true);
    if (!r.ok) throw new Error(r.error);
    expect(r.warnings).toEqual(base.beyond);
    expect(r.summary.blocks_estimate).toBe(base.blocks_estimate);
  });

  it("in-recommended params with confirm stay unchanged and carry no warnings", () => {
    const r = computePlan({ ...HOTEL, confirm: true });
    expect(r.ok).toBe(true);
    if (!r.ok) return;
    expect(r.warnings).toBeUndefined();
    expect(r.summary.blocks_estimate).toBe(12472);
  });

  it("hard ceiling returns too_large even with confirm", () => {
    const r = computePlan({ ...HOTEL, footprint: { dx: 1025, dz: 23 }, window_spacing: 64, confirm: true });
    expect(r.ok).toBe(false);
    if (r.ok) return;
    expect(r.code).toBe("too_large");
    expect(r.error).toContain("footprint.dx=1025 (max 1024)");
  });

  it("blocks above 2,000,000 return too_large; confirm cannot bypass", () => {
    const r = computePlan({
      origin: [0, 100, 0],
      footprint: { dx: 1024, dz: 578 },
      floors: 4,
      floor_height: 3,
      materials: { wall: "minecraft:white_concrete", floor: "minecraft:smooth_stone" },
      corridor_width: 64,
      room: { dx: 256, dz: 256 },
      window_spacing: 32,
      confirm: true,
    });
    expect(r.ok).toBe(false);
    if (r.ok) return;
    expect(r.code).toBe("too_large");
    if (r.code !== "too_large") return;
    expect(r.blocks_estimate).toBeGreaterThan(2_000_000);
    expect(r.error).toContain("confirm cannot bypass");
  });

  it("blocks_estimate alone can trigger needs_confirmation", () => {
    const r = computePlan({
      origin: [0, 100, 0],
      footprint: { dx: 256, dz: 146 },
      floors: 13,
      floor_height: 16,
      materials: { wall: "minecraft:white_concrete", floor: "minecraft:smooth_stone" },
      corridor_width: 16,
      room: { dx: 64, dz: 64 },
      window_spacing: 32,
    });
    expect(r.ok).toBe(false);
    if (r.ok) return;
    expect(r.code).toBe("needs_confirmation");
    if (r.code !== "needs_confirmation") return;
    expect(r.beyond).toHaveLength(1);
    expect(r.beyond[0].param).toBe("blocks_estimate");
    expect(r.beyond[0].recommended).toBe(300_000);
  });
});

describe("plan_layout T-093 advisory ordering + ops batches", () => {
  const TOWER = { ...HOTEL, footprint: { dx: 60, dz: 23 }, floors: 80, window_spacing: 3, door: { w: 1, h: 3 },
    stair_core: undefined, roof: false };

  it("floors above the recommended envelope return needs_confirmation before any ops limit", () => {
    const r = computePlan(TOWER);
    expect(r.ok).toBe(false);
    if (r.ok) return;
    expect(r.code).toBe("needs_confirmation");
    if (r.code !== "needs_confirmation") return;
    expect(r.beyond).toEqual([{ param: "floors", value: 80, recommended: 64 }]);
    expect(r.blocks_estimate).toBe(242_557); // analytic estimate, parity with Java
    expect(r.advice).toContain("confirm:true");
  });

  it("confirm beyond 256 ops returns warnings plus chunked ops_batches", () => {
    const r = computePlan({ ...TOWER, confirm: true });
    expect(r.ok).toBe(true);
    if (!r.ok) throw new Error(r.error);
    expect(r.ops).toBeUndefined();
    expect(r.ops_batches).toBeDefined();
    const batches = r.ops_batches!;
    expect(r.summary.ops_count).toBe(1520);
    expect(r.summary.batches).toBe(6);
    expect(batches).toHaveLength(6);
    for (const b of batches) expect(b.length).toBeLessThanOrEqual(256);
    expect(batches.reduce((n, b) => n + b.length, 0)).toBe(1520);
    expect(batches[0][0].op).toBe("floor_slab");
    expect(r.warnings).toEqual([{ param: "floors", value: 80, recommended: 64 }]);
    expect(r.summary.blocks_estimate).toBe(242_557);
  });

  it("floors=200 inside the hard cap stays advisory-gated", () => {
    const r = computePlan({ ...TOWER, floors: 200 });
    expect(r.ok).toBe(false);
    if (r.ok) return;
    if (r.code === "too_large") {
      expect(r.blocks_estimate!).toBeGreaterThan(2_000_000);
    } else {
      expect(r.code).toBe("needs_confirmation");
    }
  });

  it("long dz fit failure carries a compose hint next to the arithmetic suggestion", () => {
    const r = computePlan({ ...TOWER, footprint: { dx: 60, dz: 300 }, confirm: true });
    expect(r.ok).toBe(false);
    if (r.ok) return;
    expect(r.code).toBe("fit");
    expect(r.suggestions?.footprint_dz).toBe(23);
    expect(r.suggestions?.compose).toContain("split along z into segments with footprint.dz<=256");
  });
});

describe("plan_layout handler", () => {
  const setup = () => {
    const sessions = new SessionManager({ maxExtent: { dx: 256, dy: 128, dz: 256 }, lockTtlMs: 60000 });
    const queue = new OpQueue(":memory:");
    return { sessions, queue, ctx: { sessions, queue, now: 0, config: { fineEditMaxCalls: 3, bulkOpsPerCall: 262144, accessMode: "fullaccess" } } };
  };

  it("dry run needs no session and journals nothing", async () => {
    const { ctx, queue } = setup();
    const r: any = await handleTool("plan_layout", HOTEL, ctx);
    expect(r.ok).toBe(true);
    expect(r.ops.length).toBe(96);
    expect(queue.depth("anything")).toBe(0);
  });

  it("dry run beyond the recommended envelope returns needs_confirmation and journals nothing", async () => {
    const { ctx, queue } = setup();
    const r: any = await handleTool("plan_layout",
      { ...HOTEL, footprint: { dx: 300, dz: 23 }, window_spacing: 10, floors: 1 }, ctx);
    expect(r.ok).toBe(false);
    expect(r.code).toBe("needs_confirmation");
    expect(r.beyond[0].param).toBe("footprint.dx");
    expect(queue.depth("anything")).toBe(0);
  });

  it("apply:true enqueues the whole plan via the apply_ops path", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "hotel", adapterId: "paper-1", origin: [0, 100, 0], rotation: 0,
      extent: { dx: 43, dy: 26, dz: 23 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("plan_layout", { ...HOTEL, session_id: s.id, apply: true }, ctx);
    expect(r.ok).toBe(true);
    expect(r.applied.executed).toBe(96);
    expect(r.applied.seq_end - r.applied.seq).toBe(95);
    expect(queue.depth(s.id)).toBe(96);
  });

  it("apply:true enqueues plans beyond 256 ops batch by batch", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "tower", adapterId: "paper-1", origin: [0, 100, 0], rotation: 0,
      extent: { dx: 60, dy: 80, dz: 23 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("plan_layout", {
      ...HOTEL, footprint: { dx: 60, dz: 23 }, floors: 16, window_spacing: 10,
      door: { w: 1, h: 3 }, stair_core: undefined, roof: false, session_id: s.id, apply: true }, ctx);
    expect(r.ok).toBe(true);
    expect(r.summary.ops_count).toBe(304);
    expect(r.summary.batches).toBe(2);
    expect(r.applied.executed).toBe(304);
    expect(queue.depth(s.id)).toBe(304);
  });

  it("apply:true expands walls with more than 16 openings into contiguous fill_box segments (spacing=3)", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "wide", adapterId: "paper-1", origin: [0, 100, 0], rotation: 0,
      extent: { dx: 60, dy: 5, dz: 23 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("plan_layout", {
      ...HOTEL, footprint: { dx: 60, dz: 23 }, floors: 1, window_spacing: 3,
      stair_core: undefined, roof: false, session_id: s.id, apply: true }, ctx);
    expect(r.ok).toBe(true);
    expect(r.summary.ops_count).toBe(19);
    expect(r.applied.executed).toBe(19);
    // ground front (21 openings) and back wall (20 windows) each split into two fill_box ops
    expect(queue.depth(s.id)).toBe(21);
    for (let seq = 1; seq <= queue.depth(s.id); seq++) {
      const op: any = queue.get(seq, s.id);
      expect(op.type).toBe("fill_box");
      expect((op.payload.holes ?? []).length).toBeLessThanOrEqual(16);
    }
  });

  it("apply:true rejects a session that does not contain the layout", async () => {
    const { ctx, sessions } = setup();
    const s = sessions.start({ name: "small", adapterId: "paper-1", origin: [0, 100, 0], rotation: 0,
      extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    await expect(handleTool("plan_layout", { ...HOTEL, session_id: s.id, apply: true }, ctx))
      .rejects.toMatchObject({ code: "out_of_extent" });
  });
});
