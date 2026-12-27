import { describe, it, expect } from "vitest";
import { SessionManager } from "../sessions/manager.js";
import { OpQueue } from "../queue/opQueue.js";
import { handleTool } from "./handlers.js";

const setup = (accessMode: "askeverytime" | "autoapprove" | "fullaccess" = "fullaccess") => {
  const sessions = new SessionManager({ maxExtent: { dx: 256, dy: 128, dz: 256 }, lockTtlMs: 60000 });
  const queue = new OpQueue(":memory:");
  return { sessions, queue, ctx: { sessions, queue, now: 0, config: { fineEditMaxCalls: 3, bulkOpsPerCall: 100000, accessMode } } };
};

describe("handlers", () => {
  it("session_start routes to SessionManager with adapterId default", async () => {
    const { ctx } = setup();
    const s: any = await handleTool("session_start", { name: "a", origin: [0,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 } }, ctx);
    expect(s.adapterId).toBe("paper-1");
    expect(s.state).toBe("active");
  });

  it("fill_box enqueues an op and returns a ticket", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [3,64,3] }, block: "minecraft:stone" }, ctx);
    expect(r.ticket_id).toBe(`${s.id}:1`);
    expect(r.seq).toBe(1);
    expect(queue.depth(s.id)).toBe(1);
  });

  it("denies block-placing tools and stops apply_ops at the first denied op", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "d", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    await expect(handleTool("set_block", { session_id: s.id, pos: [1,64,1], block: "minecraft:command_block" }, ctx))
      .rejects.toMatchObject({ code: "denied_block" });
    const batch: any = await handleTool("apply_ops", { session_id: s.id, ops: [
      { op: "set_block", pos: [0,64,0], block: "minecraft:stone" },
      { op: "fill_box", box: { min: [0,64,1], max: [1,64,1] }, block: "minecraft:barrier" },
      { op: "set_block", pos: [2,64,0], block: "minecraft:dirt" },
    ] }, ctx);
    expect(batch.executed).toBe(1);
    expect(batch.error_index).toBe(1);
    expect(batch.code).toBe("denied_block");
    expect(batch.remaining).toBe(1);
    expect(queue.depth(s.id)).toBe(1); // only the allowed op was enqueued
  });

  it("fill_box splits large calls into 2048-block chunks", async () => {
    const { ctx, sessions, queue } = setup();
    ctx.config.bulkOpsPerCall = 262144;
    const s = sessions.start({ name: "big", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 64, dy: 64, dz: 64 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [63,127,63] }, block: "minecraft:stone" }, ctx);
    expect(r.chunks).toBe(128);
    expect(r.blocks).toBe(262144);
    expect(r.seq_end - r.seq).toBe(127);
    expect(queue.depth(s.id)).toBe(128);
  });

  it("compose_zone enqueues one paste op per placement", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("compose_zone", { session_id: s.id, placements: [
      { template: "hut-8x8", anchor: [0,64,0] },
      { template: "walkway-4x16", anchor: [8,64,0] },
    ] }, ctx);
    expect(r.placements).toBe(2);
    expect(r.seq_end - r.seq).toBe(1);
    expect(queue.depth(s.id)).toBe(2);
    await expect(handleTool("compose_zone", { session_id: s.id, placements: [{ template: "nope", anchor: [0,64,0] }] }, ctx))
      .rejects.toMatchObject({ code: "unknown_template" });
    await expect(handleTool("compose_zone", { session_id: s.id, placements: [{ template: "hut-8x8", anchor: [100,64,0] }] }, ctx))
      .rejects.toMatchObject({ code: "out_of_extent" });
  });

  it("region transform tools are registered but return region_unsupported in broker v1", async () => {
    const { ctx, sessions } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const box = { min: [0,64,0], max: [1,64,1] };
    await expect(handleTool("copy_region", { session_id: s.id, box }, ctx))
      .rejects.toMatchObject({ code: "region_unsupported" });
    await expect(handleTool("paste_clipboard", { session_id: s.id, anchor: [2,64,2], rotation: 90 }, ctx))
      .rejects.toMatchObject({ code: "region_unsupported" });
    await expect(handleTool("move_region", { session_id: s.id, src: box, dst: [4,64,4], delete_source: true }, ctx))
      .rejects.toMatchObject({ code: "region_unsupported" });
  });

  it("block-state tools are registered but return state_unsupported in broker v1", async () => {
    const { ctx, sessions } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    await expect(handleTool("edit_block_states", { session_id: s.id, pos: [1,64,1], states: { facing: "south" } }, ctx))
      .rejects.toMatchObject({ code: "state_unsupported" });
    await expect(handleTool("list_block_states", { block: "minecraft:oak_stairs" }, ctx))
      .rejects.toMatchObject({ code: "state_unsupported" });
    await expect(handleTool("edit_block_states", { session_id: s.id, pos: [1,64,1], states: {} }, ctx))
      .rejects.toMatchObject({ code: "schema" });
    await expect(handleTool("edit_block_states", { session_id: s.id, pos: [99,64,1], states: { facing: "south" } }, ctx))
      .rejects.toMatchObject({ code: "out_of_extent" });
  });

  it("set_block is rejected once the fine-edit quota is exhausted", async () => {
    const { ctx, sessions } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    ctx.config.fineEditMaxCalls = 1;
    await handleTool("set_block", { session_id: s.id, pos: [1,64,1], block: "minecraft:stone" }, ctx);
    await expect(handleTool("set_block", { session_id: s.id, pos: [2,64,2], block: "minecraft:stone" }, ctx))
      .rejects.toMatchObject({ code: "fine_edit_quota" });
  });

  it("session_end cancels the queue and ends the session", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    await handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [1,64,1] }, block: "minecraft:stone" }, ctx);
    expect(queue.depth(s.id)).toBe(1);
    await handleTool("session_end", { session_id: s.id, keep_blocks: true }, ctx);
    expect(queue.depth(s.id)).toBe(0);
    expect(sessions.list()).toHaveLength(0);
  });

  it("get_status lists active sessions", async () => {
    const { ctx, sessions } = setup();
    sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("get_status", {}, ctx);
    expect(r.sessions).toHaveLength(1);
    expect(r.sessions[0].recent_errors).toBeUndefined();
  });

  it("get_status surfaces async spawn rejections per session", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "cow", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, fineEdit: false, now: 0 });
    const ticket: any = await handleTool("summon_mob", { session_id: s.id, pos: [1,64,1], type: "minecraft:cow" }, ctx);
    queue.markRejected(ticket.seq, "entity_decor_unsupported: minecraft:cow");
    const r: any = await handleTool("get_status", {}, ctx);
    expect(r.sessions).toHaveLength(1);
    expect(r.sessions[0].recent_errors).toEqual([{
      seq: ticket.seq,
      op: "summon_mob",
      code: "entity_decor_unsupported",
      message: "entity_decor_unsupported: minecraft:cow",
    }]);
  });

  it("queue_control cancel empties the queue", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    await handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [1,64,1] }, block: "minecraft:stone" }, ctx);
    const r: any = await handleTool("queue_control", { session_id: s.id, action: "cancel" }, ctx);
    expect(r.state).toBe("cancel");
    expect(queue.depth(s.id)).toBe(0);
  });

  it("session_start reports capabilities (defaults false without a hub)", async () => {
    const { ctx } = setup();
    const s: any = await handleTool("session_start", { name: "a", origin: [0,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 } }, ctx);
    expect(s.capabilities).toMatchObject({ entity_decor: false, block_states: false, registry_search: false });
  });

  it("session_start advertises registry_search from adapter capabilities", async () => {
    const { ctx } = setup();
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "paper-1", online: true,
        capabilities: { topdown_png: true, native_templates: true, registry_search: true } }),
    };
    const s: any = await handleTool("session_start", { name: "a", origin: [0,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 } }, ctx);
    expect(s.capabilities.registry_search).toBe(true);
  });

  it("search_registry prefers the paper adapter and clamps ids to the limit", async () => {
    const { ctx } = setup();
    const calls: any[] = [];
    (ctx as any).hub = {
      metrics: () => [
        { adapterId: "fabric-1", online: true },
        { adapterId: "paper-1", online: true },
        { adapterId: "bedrock-1", online: false },
      ],
      requestRegistry: async (adapterId: string, req: unknown) => {
        calls.push({ adapterId, req });
        return { ids: ["minecraft:oak_stairs", "minecraft:stone_brick_stairs"], total: 2, has_more: false };
      },
    };
    const r: any = await handleTool("search_registry", { kind: "block", query: "stairs", limit: 1 }, ctx);
    expect(calls[0].adapterId).toBe("paper-1");
    expect(calls[0].req).toMatchObject({ kind: "block", query: "stairs", limit: 1, page: 0 });
    expect(r.ids).toEqual(["minecraft:oak_stairs"]);
    expect(r.total).toBe(2);
    await expect(handleTool("search_registry", { kind: "nope" }, ctx)).rejects.toMatchObject({ code: "schema" });
  });

  it("search_registry forwards item and dimension queries", async () => {
    const { ctx } = setup();
    const calls: any[] = [];
    (ctx as any).hub = {
      metrics: () => [{ adapterId: "paper-1", online: true }],
      requestRegistry: async (adapterId: string, req: any) => {
        calls.push({ adapterId, req });
        if (req.kind === "item") {
          return { ids: ["minecraft:diamond_sword", "minecraft:stone_sword"], total: 2, has_more: false };
        }
        return { ids: ["minecraft:overworld", "minecraft:the_end", "minecraft:the_nether"], total: 3, has_more: false };
      },
    };
    const item: any = await handleTool("search_registry", { kind: "item", query: "sword" }, ctx);
    expect(calls[0]).toMatchObject({ adapterId: "paper-1", req: { kind: "item", query: "sword", limit: 50, page: 0 } });
    expect(item).toEqual({ ids: ["minecraft:diamond_sword", "minecraft:stone_sword"], total: 2, has_more: false });
    const dim: any = await handleTool("search_registry", { kind: "dimension" }, ctx);
    expect(calls[1]).toMatchObject({ req: { kind: "dimension", query: "" } });
    expect(dim.ids).toContain("minecraft:overworld");
  });

  it("search_registry pages with has_more and returns empty results", async () => {
    const { ctx } = setup();
    (ctx as any).hub = {
      metrics: () => [{ adapterId: "paper-1", online: true }],
      requestRegistry: async (_adapterId: string, req: any) => {
        if (req.query === "zzz") return { ids: [], total: 0, has_more: false };
        return { ids: ["minecraft:stick"], total: 5, has_more: true };
      },
    };
    const page1: any = await handleTool("search_registry", { kind: "item", query: "a", limit: 1, page: 0 }, ctx);
    expect(page1).toEqual({ ids: ["minecraft:stick"], total: 5, has_more: true });
    const empty: any = await handleTool("search_registry", { kind: "item", query: "zzz" }, ctx);
    expect(empty).toEqual({ ids: [], total: 0, has_more: false });
  });

  it("search_registry is best-effort on adapters without registry_search (Bedrock)", async () => {
    const { ctx } = setup();
    const calls: any[] = [];
    (ctx as any).hub = {
      metrics: () => [{ adapterId: "bedrock-1", online: true,
        capabilities: { topdown_png: false, native_templates: true, registry_search: false } }],
      requestRegistry: async (adapterId: string, req: any) => {
        calls.push({ adapterId, req });
        return { ids: ["minecraft:overworld", "minecraft:the_end", "minecraft:the_nether"], total: 3, has_more: false };
      },
    };
    const r: any = await handleTool("search_registry", { kind: "dimension" }, ctx);
    expect(calls[0]).toMatchObject({ adapterId: "bedrock-1", req: { kind: "dimension" } });
    expect(r).toEqual({ ids: ["minecraft:overworld", "minecraft:the_end", "minecraft:the_nether"], total: 3, has_more: false });
  });

  it("search_registry errors when no adapter is online", async () => {
    const { ctx } = setup();
    (ctx as any).hub = { metrics: () => [{ adapterId: "paper-1", online: false }], requestRegistry: async () => ({ ids: [], total: 0, has_more: false }) };
    await expect(handleTool("search_registry", { kind: "block" }, ctx)).rejects.toMatchObject({ code: "adapter_offline" });
    await expect(handleTool("search_registry", { kind: "block" }, { sessions: ctx.sessions, queue: ctx.queue, now: 0, config: ctx.config } as any))
      .rejects.toMatchObject({ code: "hub_unavailable" });
  });

  it("apply_ops enqueues one journal op per inner op in order", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("apply_ops", { session_id: s.id, ops: [
      { op: "fill_box", box: { min: [0,64,0], max: [3,64,3] }, block: "minecraft:stone" },
      { op: "set_block", pos: [5,64,5], block: "minecraft:dirt" },
      { op: "fill_box", box: { min: [0,64,8], max: [1,64,9] }, block: "minecraft:glass" },
    ] }, ctx);
    expect(r.executed).toBe(3);
    expect(r.remaining).toBe(0);
    expect(r.seq).toBe(1);
    expect(r.seq_end).toBe(3);
    expect(queue.depth(s.id)).toBe(3);
    expect(queue.get(1, s.id)?.type).toBe("fill_box");
    expect(queue.get(2, s.id)?.type).toBe("set_block");
    expect(queue.get(3, s.id)?.type).toBe("fill_box");
  });

  it("apply_ops stops at the first invalid op and keeps earlier ops", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("apply_ops", { session_id: s.id, ops: [
      { op: "fill_box", box: { min: [0,64,0], max: [1,64,1] }, block: "minecraft:stone" },
      { op: "fill_box", box: { min: [99,64,0], max: [100,64,1] }, block: "minecraft:stone" },
      { op: "set_block", pos: [2,64,2], block: "minecraft:dirt" },
    ] }, ctx);
    expect(r.executed).toBe(1);
    expect(r.error_index).toBe(1);
    expect(r.code).toBe("out_of_extent");
    expect(r.remaining).toBe(1);
    expect(queue.depth(s.id)).toBe(1);
  });

  it("apply_ops rejects oversized batches, foreign ops and inactive sessions", async () => {
    const { ctx, sessions } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const many = Array.from({ length: 257 }, () => ({ op: "set_block", pos: [0,64,0], block: "minecraft:dirt" }));
    await expect(handleTool("apply_ops", { session_id: s.id, ops: many }, ctx)).rejects.toMatchObject({ code: "schema" });
    await expect(handleTool("apply_ops", { session_id: s.id, ops: [{ op: "session_end", keep_blocks: true }] }, ctx))
      .rejects.toMatchObject({ code: "schema" });
    await expect(handleTool("apply_ops", { session_id: "5f0c0f0a-0000-4000-8000-000000000000", ops: [
      { op: "set_block", pos: [0,64,0], block: "minecraft:dirt" }] }, ctx))
      .rejects.toMatchObject({ code: "session_inactive" });
  });

  it("apply_ops counts a chunked inner op as one executed op", async () => {
    const { ctx, sessions, queue } = setup();
    ctx.config.bulkOpsPerCall = 262144;
    const s = sessions.start({ name: "big", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 64, dy: 64, dz: 64 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("apply_ops", { session_id: s.id, ops: [
      { op: "fill_box", box: { min: [0,64,0], max: [63,127,63] }, block: "minecraft:stone" },
    ] }, ctx);
    expect(r.executed).toBe(1);
    expect(queue.depth(s.id)).toBe(128);
    expect(r.seq_end - r.seq).toBe(127);
  });

  it("wall_run compiles to ONE fill_box op with window+door holes", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 8 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("wall_run", { session_id: s.id, from: [0,64,0], to: [9,64,0], axis: "x",
      height: 4, material: "minecraft:stone_bricks", openings: [
        { offset: 2, width: 2, height: 2, type: "window" },
        { offset: 6, width: 1, height: 2, type: "door" }] }, ctx);
    expect(r.seq).toBe(1);
    expect(queue.depth(s.id)).toBe(1);
    const op: any = queue.get(1, s.id);
    expect(op.type).toBe("fill_box");
    expect(op.payload.box).toEqual({ min: [0,64,0], max: [9,67,0] });
    expect(op.payload.holes).toEqual([
      { min: [2,65,0], max: [3,66,0] },
      { min: [6,64,0], max: [6,65,0] },
    ]);
    await expect(handleTool("wall_run", { session_id: s.id, from: [0,64,0], to: [9,64,2], axis: "x",
      height: 4, material: "minecraft:stone" }, ctx)).rejects.toMatchObject({ code: "schema" });
    await expect(handleTool("wall_run", { session_id: s.id, from: [0,64,0], to: [40,64,0], axis: "x",
      height: 4, material: "minecraft:stone" }, ctx)).rejects.toMatchObject({ code: "out_of_extent" });
    await expect(handleTool("wall_run", { session_id: s.id, from: [0,64,0], to: [9,64,0], axis: "x",
      height: 4, material: "minecraft:stone", openings: [{ offset: 8, width: 3, height: 1, type: "door" }] }, ctx))
      .rejects.toMatchObject({ code: "schema" });
  });

  it("wall_run with more than 16 openings splits into contiguous fill_box segments", async () => {
    const { ctx, sessions, queue } = setup();
    ctx.config.bulkOpsPerCall = 262144;
    const s = sessions.start({ name: "wide", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 64, dy: 8, dz: 8 }, fineEdit: false, now: 0 });
    const openings: any[] = [];
    for (let o = 1; o <= 58; o += 3) openings.push({ offset: o, width: 1, height: 2, type: "window" });
    openings.push({ offset: 29, width: 1, height: 3, type: "door" });
    const r: any = await handleTool("wall_run", { session_id: s.id, from: [0,64,0], to: [59,64,0], axis: "x",
      height: 5, material: "minecraft:white_concrete", openings }, ctx);
    expect(r.segments).toBe(2);
    expect(queue.depth(s.id)).toBe(2);
    const a: any = queue.get(1, s.id);
    const b: any = queue.get(2, s.id);
    expect(a.type).toBe("fill_box");
    expect(b.type).toBe("fill_box");
    expect(a.payload.box).toEqual({ min: [0,64,0], max: [43,68,0] });
    expect(b.payload.box).toEqual({ min: [44,64,0], max: [59,68,0] });
    expect(a.payload.holes).toHaveLength(16);
    expect(b.payload.holes).toHaveLength(5);
    for (const op of [a, b]) {
      expect(op.payload.holes.length).toBeLessThanOrEqual(16);
      for (const h of op.payload.holes) {
        expect(h.min[0]).toBeGreaterThanOrEqual(op.payload.box.min[0]);
        expect(h.max[0]).toBeLessThanOrEqual(op.payload.box.max[0]);
      }
    }
  });

  it("apply_ops accepts a wall_run with 21 openings via multiple journaled segments", async () => {
    const { ctx, sessions, queue } = setup();
    ctx.config.bulkOpsPerCall = 262144;
    const s = sessions.start({ name: "batch", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 64, dy: 8, dz: 8 }, fineEdit: false, now: 0 });
    const openings: any[] = [];
    for (let o = 1; o <= 58; o += 3) openings.push({ offset: o, width: 1, height: 2, type: "window" });
    openings.push({ offset: 29, width: 1, height: 3, type: "door" });
    const r: any = await handleTool("apply_ops", { session_id: s.id, ops: [
      { op: "wall_run", from: [0,64,0], to: [59,64,0], axis: "x", height: 5,
        material: "minecraft:white_concrete", openings },
    ] }, ctx);
    expect(r.executed).toBe(1);
    expect(r.remaining).toBe(0);
    expect(r.error).toBeUndefined();
    expect(queue.depth(s.id)).toBe(2);
    for (let seq = 1; seq <= 2; seq++) {
      const op: any = queue.get(seq, s.id);
      expect(op.type).toBe("fill_box");
      expect(op.payload.holes.length).toBeLessThanOrEqual(16);
    }
  });

  it("floor_slab compiles to ONE fill_box op (top at box.min.y, thickness downward)", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 8 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("floor_slab", { session_id: s.id, box: { min: [1,66,1], max: [4,68,4] },
      material: "minecraft:smooth_stone", thickness: 3 }, ctx);
    expect(r.seq).toBe(1);
    const op: any = queue.get(1, s.id);
    expect(op.type).toBe("fill_box");
    expect(op.payload.box).toEqual({ min: [1,64,1], max: [4,66,4] });
    expect(op.payload.holes).toBeUndefined();
    await expect(handleTool("floor_slab", { session_id: s.id, box: { min: [1,66,1], max: [4,68,4] },
      material: "minecraft:stone", thickness: 17 }, ctx)).rejects.toMatchObject({ code: "schema" });
  });

  it("fill_box holes are validated in layer1 and carried to the queue", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    await handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [3,64,3] },
      block: "minecraft:stone", holes: [{ min: [1,64,1], max: [2,64,2] }] }, ctx);
    const op: any = queue.get(1, s.id);
    expect(op.payload.holes).toEqual([{ min: [1,64,1], max: [2,64,2] }]);
    await expect(handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [3,64,3] },
      block: "minecraft:stone", holes: [{ min: [3,64,3], max: [4,64,4] }] }, ctx))
      .rejects.toMatchObject({ code: "schema" });
    await expect(handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [3,64,3] },
      block: "minecraft:stone", holes: [] }, ctx)).rejects.toMatchObject({ code: "schema" });
  });

  it("apply_ops compiles sugar and accepts holes; bad hole stops the batch", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("apply_ops", { session_id: s.id, ops: [
      { op: "wall_run", from: [0,64,0], to: [3,64,0], axis: "x", height: 3, material: "minecraft:stone_bricks",
        openings: [{ offset: 1, width: 1, height: 2, type: "door" }] },
      { op: "floor_slab", box: { min: [0,66,4], max: [3,66,7] }, material: "minecraft:smooth_stone", thickness: 2 },
      { op: "fill_box", box: { min: [0,64,8], max: [3,64,9] }, block: "minecraft:stone",
        holes: [{ min: [9,64,9], max: [10,64,10] }] },
      { op: "set_block", pos: [1,64,1], block: "minecraft:dirt" },
    ] }, ctx);
    expect(r.executed).toBe(2);
    expect(r.error_index).toBe(2);
    expect(r.code).toBe("schema");
    expect(r.remaining).toBe(1);
    expect(queue.depth(s.id)).toBe(2);
    expect((queue.get(1, s.id) as any).type).toBe("fill_box");
    expect((queue.get(1, s.id) as any).payload.holes).toEqual([{ min: [1,64,0], max: [1,65,0] }]);
    expect((queue.get(2, s.id) as any).type).toBe("fill_box");
  });

  it("chunked fill_box clips holes per chunk", async () => {
    const { ctx, sessions, queue } = setup();
    ctx.config.bulkOpsPerCall = 262144;
    const s = sessions.start({ name: "big", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 64, dy: 64, dz: 64 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [63,103,0] },
      block: "minecraft:stone", holes: [{ min: [48,65,0], max: [53,66,0] }] }, ctx);
    expect(r.chunks).toBe(2);
    expect(queue.depth(s.id)).toBe(2);
    expect((queue.get(1, s.id) as any).payload.holes).toEqual([{ min: [48,65,0], max: [50,66,0] }]);
    expect((queue.get(2, s.id) as any).payload.holes).toEqual([{ min: [51,65,0], max: [53,66,0] }]);
  });

  it("scan_region forwards detail flags and wraps the adapter result", async () => {
    const { ctx } = setup();
    const calls: any[] = [];
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "paper-1", online: true, capabilities: { read_deep: true } }),
      requestScanRegion: async (...args: any[]) => {
        calls.push(args);
        return { palette: [{ id: "minecraft:stone", count: 4 }], water: false, lava: false, cells: 4 };
      },
    };
    const s = ctx.sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("scan_region", { session_id: s.id, box: { min: [0,64,0], max: [1,65,1] }, detail: "palette" }, ctx);
    expect(calls[0][3]).toEqual({ palette: true, height: false });
    expect(r.detail).toBe("palette");
    expect(r.palette[0].id).toBe("minecraft:stone");
    const both: any = await handleTool("scan_region", { session_id: s.id, box: { min: [0,64,0], max: [1,65,1] } }, ctx);
    expect(calls[1][3]).toEqual({ palette: true, height: true });
    expect(both.detail).toBe("both");
    await expect(handleTool("scan_region", { session_id: s.id, box: { min: [99,64,0], max: [100,65,1] } }, ctx))
      .rejects.toMatchObject({ code: "out_of_extent" });
  });

  it("scan_region and verify_plan reject adapters without read_deep", async () => {
    const { ctx } = setup();
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "bedrock-1", online: true, capabilities: { read_deep: false } }),
      requestScanRegion: async () => ({}),
      requestVerifyPlan: async () => ({ pass: true }),
    };
    const s = ctx.sessions.start({ name: "a", adapterId: "bedrock-1", origin: [0,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, fineEdit: false, now: 0 });
    await expect(handleTool("scan_region", { session_id: s.id, box: { min: [0,64,0], max: [1,64,1] } }, ctx))
      .rejects.toMatchObject({ code: "adapter_unsupported" });
    await expect(handleTool("verify_plan", { session_id: s.id, expected: { cells: [{ pos: [0,64,0], block: "minecraft:stone" }] } }, ctx))
      .rejects.toMatchObject({ code: "adapter_unsupported" });
  });

  it("scan_light forwards box/threshold, defaults threshold 8, and gates read_light", async () => {
    const { ctx } = setup();
    const calls: any[] = [];
    const summary = { min: 0, max: 15, avg: 7.5, histogram: Array(16).fill(0) };
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "paper-1", online: true, capabilities: { read_light: true } }),
      requestScanLight: async (...args: any[]) => {
        calls.push(args);
        return { cells: 4, threshold: args[3], effective: summary, block: summary, sky: summary, dark: [], dark_total: 0, truncated: false };
      },
    };
    const s = ctx.sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const box = { min: [0,64,0], max: [1,65,1] };
    const r: any = await handleTool("scan_light", { session_id: s.id, box, threshold: 5 }, ctx);
    expect(calls[0][2]).toEqual(box);
    expect(calls[0][3]).toBe(5);
    expect(r.threshold).toBe(5);
    const def: any = await handleTool("scan_light", { session_id: s.id, box }, ctx);
    expect(calls[1][3]).toBe(8);
    expect(def.cells).toBe(4);
    await expect(handleTool("scan_light", { session_id: s.id, box, threshold: 16 }, ctx))
      .rejects.toMatchObject({ code: "schema" });
    await expect(handleTool("scan_light", { session_id: s.id, box: { min: [99,64,0], max: [100,65,1] } }, ctx))
      .rejects.toMatchObject({ code: "out_of_extent" });
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "bedrock-1", online: true, capabilities: { read_light: false } }),
      requestScanLight: async () => ({}),
    };
    const sb = ctx.sessions.start({ name: "b", adapterId: "bedrock-1", origin: [32,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, fineEdit: false, now: 0 });
    await expect(handleTool("scan_light", { session_id: sb.id, box: { min: [32,64,0], max: [33,64,1] } }, ctx))
      .rejects.toMatchObject({ code: "light_unsupported" });
  });

  it("get_block wraps the adapter block and validates the position", async () => {
    const { ctx } = setup();
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "paper-1", online: true, capabilities: { read_deep: true } }),
      requestGetBlock: async (_a: string, _s: string, pos: number[]) => pos[0] === 1 ? { id: "minecraft:oak_stairs", states: { facing: "east" } } : null,
    };
    const s = ctx.sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("get_block", { session_id: s.id, pos: [1,64,1] }, ctx);
    expect(r.block).toEqual({ id: "minecraft:oak_stairs", states: { facing: "east" } });
    expect((await handleTool("get_block", { session_id: s.id, pos: [2,64,1] }, ctx) as any).block).toBeNull();
    await expect(handleTool("get_block", { session_id: s.id, pos: [99,64,1] }, ctx))
      .rejects.toMatchObject({ code: "out_of_extent" });
  });

  it("verify_plan expands ops/cells, filters by box and caps mismatches at 10", async () => {
    const { ctx } = setup();
    const calls: any[] = [];
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "paper-1", online: true, capabilities: { read_deep: true } }),
      requestVerifyPlan: async (...args: any[]) => {
        calls.push(args);
        const mismatches = Array.from({ length: 10 }, (_, i) => ({ pos: [i, 64, 4], expected: "minecraft:stone", actual: "minecraft:dirt" }));
        return { pass: false, checked: args[2].length, mismatches, truncated: true, mismatched_total: 15 };
      },
    };
    const s = ctx.sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("verify_plan", { session_id: s.id, expected: { ops: [
      { op: "fill_box", box: { min: [0,64,0], max: [1,64,1] }, block: "minecraft:stone" },
      { op: "wall_run", from: [0,64,4], to: [3,64,4], axis: "x", height: 2, material: "minecraft:stone_bricks" },
      { op: "floor_slab", box: { min: [6,66,6], max: [7,66,7] }, material: "minecraft:smooth_stone" },
    ] } }, ctx);
    expect(calls[0][2]).toHaveLength(4 + 8 + 4);
    expect(r.pass).toBe(false);
    expect(r.mismatches).toHaveLength(10);
    expect(r.truncated).toBe(true);
    expect(r.mismatched_total).toBe(15);
    expect(JSON.stringify(r).length).toBeLessThanOrEqual(2048);
    const filtered: any = await handleTool("verify_plan", { session_id: s.id,
      expected: { cells: [{ pos: [0,64,0], block: "minecraft:stone" }, { pos: [1,64,0], block: "minecraft:stone" }] },
      box: { min: [1,64,0], max: [1,64,0] } }, ctx);
    expect(filtered.checked).toBe(1);
    expect(filtered.skipped_outside_box).toBe(1);
    await expect(handleTool("verify_plan", { session_id: s.id, expected: { ops: [
      { op: "fill_box", box: { min: [0,64,0], max: [300,64,0] }, block: "minecraft:stone" }] } }, ctx))
      .rejects.toMatchObject({ code: "out_of_extent" });
  });

  it("find_blocks forwards box/blocks and caps the reply; read_map gates it", async () => {
    const { ctx } = setup();
    const calls: any[] = [];
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "paper-1", online: true, capabilities: { read_map: true } }),
      requestFindBlocks: async (...args: any[]) => {
        calls.push(args);
        return { positions: [{ pos: [0,64,0], id: "minecraft:stone" }], total: 3, truncated: true };
      },
    };
    const s = ctx.sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("find_blocks", { session_id: s.id,
      box: { min: [0,64,0], max: [7,67,7] }, blocks: ["minecraft:stone"] }, ctx);
    expect(calls[0][2]).toEqual({ min: [0,64,0], max: [7,67,7] });
    expect(calls[0][3]).toEqual(["minecraft:stone"]);
    expect(r).toMatchObject({ positions: [{ pos: [0,64,0], id: "minecraft:stone" }], total: 3, truncated: true });
    await expect(handleTool("find_blocks", { session_id: s.id,
      box: { min: [90,64,0], max: [91,67,1] }, blocks: ["minecraft:stone"] }, ctx))
      .rejects.toMatchObject({ code: "out_of_extent" });
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "bedrock-1", online: true, capabilities: { read_map: false } }),
      requestFindBlocks: async () => ({ positions: [], total: 0, truncated: false }),
    };
    const sb = ctx.sessions.start({ name: "b", adapterId: "bedrock-1", origin: [32,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, fineEdit: false, now: 0 });
    await expect(handleTool("find_blocks", { session_id: sb.id,
      box: { min: [32,64,0], max: [39,67,7] }, blocks: ["minecraft:stone"] }, ctx))
      .rejects.toMatchObject({ code: "adapter_unsupported" });
  });

  it("get_entities defaults box to the session extent and filters when given", async () => {
    const { ctx } = setup();
    const calls: any[] = [];
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "paper-1", online: true, capabilities: { read_entities: true } }),
      requestGetEntities: async (...args: any[]) => {
        calls.push(args);
        return { entities: [{ type: "minecraft:cow", uuid: "u-1", pos: [1,64,1] }], total: 1, truncated: false };
      },
    };
    const s = ctx.sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("get_entities", { session_id: s.id }, ctx);
    expect(calls[0][2]).toEqual({ min: [0,64,0], max: [7,67,7] });
    expect(r.entities[0]).toMatchObject({ type: "minecraft:cow", uuid: "u-1", pos: [1,64,1] });
    await handleTool("get_entities", { session_id: s.id, box: { min: [0,64,0], max: [3,64,3] } }, ctx);
    expect(calls[1][2]).toEqual({ min: [0,64,0], max: [3,64,3] });
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "bedrock-1", online: true, capabilities: { read_entities: false } }),
      requestGetEntities: async () => ({ entities: [], total: 0, truncated: false }),
    };
    const sb = ctx.sessions.start({ name: "b", adapterId: "bedrock-1", origin: [32,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, fineEdit: false, now: 0 });
    await expect(handleTool("get_entities", { session_id: sb.id }, ctx)).rejects.toMatchObject({ code: "adapter_unsupported" });
  });

  it("get_biome forwards the box and wraps dominant biome counts", async () => {
    const { ctx } = setup();
    const calls: any[] = [];
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "paper-1", online: true, capabilities: { read_map: true } }),
      requestGetBiome: async (...args: any[]) => {
        calls.push(args);
        return { biome: "minecraft:plains", counts: [{ id: "minecraft:plains", count: 64 }], sampled: 64 };
      },
    };
    const s = ctx.sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("get_biome", { session_id: s.id, box: { min: [0,64,0], max: [7,67,7] } }, ctx);
    expect(calls[0][2]).toEqual({ min: [0,64,0], max: [7,67,7] });
    expect(r).toMatchObject({ biome: "minecraft:plains", sampled: 64 });
    expect(r.counts[0]).toEqual({ id: "minecraft:plains", count: 64 });
    await expect(handleTool("get_biome", { session_id: s.id, box: { min: [90,64,0], max: [91,67,1] } }, ctx))
      .rejects.toMatchObject({ code: "out_of_extent" });
  });

  it("build_guide returns curated checklists without a session; invalid topic → invalid_topic", async () => {
    const { ctx } = setup();
    const all: any = await handleTool("build_guide", {}, ctx);
    expect(all.topics).toEqual(["composition", "palette", "lighting", "proportions", "detailing", "loop"]);
    expect(Buffer.byteLength(all.content, "utf8")).toBeLessThanOrEqual(4096);
    for (const t of all.topics) expect(all.content).toContain(t);
    expect(all.content).toContain("verify_plan");
    expect(all.content).toContain("apply_ops");
    const one: any = await handleTool("build_guide", { topic: "lighting" }, ctx);
    expect(one.topic).toBe("lighting");
    expect(one.content).toContain("6-8 blocks");
    expect(Buffer.byteLength(one.content, "utf8")).toBeLessThanOrEqual(4096);
    const loop: any = await handleTool("build_guide", { topic: "loop" }, ctx);
    expect(loop.content).toContain("plan_layout");
    expect(loop.content).toContain("capture_view");
    expect(loop.content).toContain("verify_plan");
    await expect(handleTool("build_guide", { topic: "nope" }, ctx)).rejects.toMatchObject({
      code: "invalid_topic", message: expect.stringContaining("composition|palette|lighting"),
    });
  });

  it("entity tools enqueue ops and pass states through", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const spawn: any = await handleTool("spawn_armor_stand", {
      session_id: s.id, pos: [1,64,1], pose: "salute", small: true, arms: true, held_item: "minecraft:diamond_sword", rotation: 90,
    }, ctx);
    expect(spawn.ticket_id).toBe(`${s.id}:1`);
    await handleTool("spawn_display", { session_id: s.id, kind: "item", pos: [2,64,2], item: "minecraft:diamond", scale: 2, billboard: "center" }, ctx);
    await handleTool("spawn_item_frame", { session_id: s.id, pos: [3,64,3], facing: "north", item: "minecraft:map" }, ctx);
    await handleTool("summon_mob", { session_id: s.id, type: "minecraft:pig", pos: [4,64,4], name: "GatePig" }, ctx);
    await handleTool("set_block", { session_id: s.id, pos: [5,64,5], block: "minecraft:oak_stairs", states: { facing: "east", half: "top" } }, ctx);
    expect(queue.depth(s.id)).toBe(5);
    await expect(handleTool("spawn_armor_stand", { session_id: s.id, pos: [40,64,1] }, ctx))
      .rejects.toMatchObject({ code: "out_of_extent" });
    await expect(handleTool("spawn_display", { session_id: s.id, kind: "item", pos: [1,64,1] }, ctx))
      .rejects.toMatchObject({ code: "schema" });
  });

  it("actions are gated by the adapter actions capability (actions_disabled when off)", async () => {
    const { ctx, queue } = setup();
    const calls: any[] = [];
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "paper-1", online: true,
        capabilities: { topdown_png: false, native_templates: true, actions: false } }),
      requestAction: async () => { calls.push(1); return { ok: true }; },
    };
    await expect(handleTool("teleport_player", { player: "Steve", pos: [0, 64, 0] }, ctx))
      .rejects.toMatchObject({ code: "actions_disabled", message: expect.stringContaining("enable-actions=true") });
    await expect(handleTool("set_time", { time: "day" }, ctx)).rejects.toMatchObject({ code: "actions_disabled" });
    expect(calls).toHaveLength(0);
    expect(queue.depth("any")).toBe(0);
  });

  it("actions are gated off when the adapter does not advertise the capability", async () => {
    const { ctx } = setup();
    (ctx as any).hub = {
      metrics: () => [{ adapterId: "fabric-1", online: true, capabilities: { topdown_png: false, native_templates: true } }],
      requestAction: async () => ({ ok: true }),
    };
    await expect(handleTool("give_item", { player: "Steve", item: "minecraft:diamond", count: 1 }, ctx))
      .rejects.toMatchObject({ code: "actions_disabled" });
  });

  it("actions dispatch to the adapter when enabled and audit one INFO line per call", async () => {
    const { ctx } = setup();
    const seen: Array<{ adapterId: string; action: any }> = [];
    (ctx as any).hub = {
      metrics: () => [
        { adapterId: "fabric-1", online: true, capabilities: { actions: true } },
        { adapterId: "paper-1", online: true, capabilities: { actions: true } },
      ],
      requestAction: async (adapterId: string, action: any) => {
        seen.push({ adapterId, action });
        return { ok: true, result: { ok: true, echoed: action.tool } };
      },
    };
    (ctx as any).auditWho = () => "mcp-session-1";
    const lines: string[] = [];
    const orig = console.error;
    console.error = (...args: any[]) => { lines.push(args.map(String).join(" ")); };
    try {
      const r: any = await handleTool("teleport_player", { player: "Steve", pos: [10, 64, 10] }, ctx);
      expect(r.echoed).toBe("teleport_player");
      await handleTool("set_weather", { weather: "rain", duration_s: 60 }, ctx);
      await handleTool("play_sound", { sound: "minecraft:ui.button.click", player: "Steve" }, ctx);
    } finally {
      console.error = orig;
    }
    expect(seen.map((c) => c.adapterId)).toEqual(["paper-1", "paper-1", "paper-1"]);
    expect(seen.map((c) => c.action.tool)).toEqual(["teleport_player", "set_weather", "play_sound"]);
    expect(lines).toHaveLength(3);
    const audit = JSON.parse(lines[0]);
    expect(audit).toMatchObject({ level: "INFO", kind: "mcai.audit", ev: "action", who: "mcp-session-1",
      tool: "teleport_player", args: "player=Steve pos=10,64,10", ok: true });
    expect(typeof audit.ms).toBe("number");
    expect(lines[1]).toContain("\"weather=rain duration_s=60\"");
    expect(lines[2]).toContain("player=Steve");
    for (const line of lines) expect(line).toContain("\"ok\":true");
  });

  it("audits adapter failures and the adapter error propagates", async () => {
    const { ctx } = setup();
    (ctx as any).hub = {
      metrics: () => ({ adapterId: "paper-1", online: true, capabilities: { actions: true } }),
      requestAction: async () => ({ ok: false, error: "player not online: Steve", code: "unknown_player" }),
    };
    const lines: string[] = [];
    const orig = console.error;
    console.error = (...args: any[]) => { lines.push(args.map(String).join(" ")); };
    try {
      await expect(handleTool("send_message", { player: "Steve", message: "hi" }, ctx))
        .rejects.toMatchObject({ code: "unknown_player", message: expect.stringContaining("not online") });
    } finally {
      console.error = orig;
    }
    expect(lines).toHaveLength(1);
    const audit = JSON.parse(lines[0]);
    expect(audit).toMatchObject({ kind: "mcai.audit", tool: "send_message", ok: false, code: "unknown_player", who: "mcp" });
    expect(String(audit.args)).toContain("message=\"hi\"");
  });

  it("actions require an online adapter and are not part of apply_ops", async () => {
    const { ctx } = setup();
    (ctx as any).hub = { metrics: () => [], requestAction: async () => ({ ok: true }) };
    await expect(handleTool("set_time", { time: 1000 }, ctx)).rejects.toMatchObject({ code: "adapter_offline" });
    const s = ctx.sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 }, fineEdit: false, now: 0 });
    await expect(handleTool("apply_ops", { session_id: s.id, ops: [{ op: "teleport_player", player: "Steve", pos: [0, 64, 0] }] }, ctx))
      .rejects.toMatchObject({ code: "schema" });
  });

  it("non-fullaccess modes return needs_plan for direct build, entity and action calls", async () => {
    const { ctx, sessions, queue } = setup("askeverytime");
    const s = sessions.start({ name: "gate", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const gated: Array<[string, any]> = [
      ["set_block", { session_id: s.id, pos: [0,64,0], block: "minecraft:stone" }],
      ["fill_box", { session_id: s.id, box: { min: [0,64,0], max: [1,64,1] }, block: "minecraft:stone" }],
      ["wall_run", { session_id: s.id, from: [0,64,0], to: [3,64,0], axis: "x", height: 3, material: "minecraft:stone" }],
      ["apply_ops", { session_id: s.id, ops: [{ op: "set_block", pos: [0,64,0], block: "minecraft:stone" }] }],
      ["spawn_armor_stand", { session_id: s.id, pos: [0,64,0] }],
      ["summon_mob", { session_id: s.id, type: "minecraft:pig", pos: [0,64,0] }],
      ["save_template", { session_id: s.id, name: "hut", region: { min: [0,64,0], max: [2,66,2] } }],
      ["compose_zone", { session_id: s.id, placements: [{ template: "hut-8x8", anchor: [0,64,0] }] }],
      ["teleport_player", { player: "Alice", pos: [0,64,0] }],
      ["send_message", { player: "Alice", message: "hi" }],
    ];
    for (const [tool, args] of gated) {
      await expect(handleTool(tool, args, ctx)).rejects.toMatchObject({ code: "needs_plan" });
    }
    expect(queue.depth(s.id)).toBe(0);
    ctx.config.accessMode = "autoapprove";
    await expect(handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [1,64,1] }, block: "minecraft:stone" }, ctx))
      .rejects.toMatchObject({ code: "needs_plan" });
  });

  it("plan_layout dry run stays allowed; apply=true needs a plan", async () => {
    const { ctx, sessions } = setup("askeverytime");
    const s = sessions.start({ name: "plan", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 64, dy: 32, dz: 32 }, fineEdit: false, now: 0 });
    const base = {
      origin: [0,64,0], footprint: { dx: 16, dz: 10 }, floors: 2, floor_height: 4,
      materials: { wall: "minecraft:stone", floor: "minecraft:oak_planks" }, corridor_width: 2, room: { dx: 4, dz: 3 },
    };
    const plan: any = await handleTool("plan_layout", base, ctx);
    expect(plan.ok).toBe(true);
    await expect(handleTool("plan_layout", { ...base, apply: true, session_id: s.id }, ctx))
      .rejects.toMatchObject({ code: "needs_plan" });
  });

  it("fullaccess keeps today's direct-call behavior and deny-list", async () => {
    const { ctx, sessions, queue } = setup("fullaccess");
    const s = sessions.start({ name: "full", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    const r: any = await handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [1,64,1] }, block: "minecraft:stone" }, ctx);
    expect(r.ticket_id).toBe(`${s.id}:1`);
    expect(queue.depth(s.id)).toBe(1);
    await expect(handleTool("set_block", { session_id: s.id, pos: [2,64,2], block: "minecraft:command_block" }, ctx))
      .rejects.toMatchObject({ code: "denied_block" });
  });

  it("a gated set_block does not consume the fine-edit quota", async () => {
    const { ctx, sessions } = setup("askeverytime");
    const s = sessions.start({ name: "quota", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    ctx.config.fineEditMaxCalls = 1;
    await expect(handleTool("set_block", { session_id: s.id, pos: [0,64,0], block: "minecraft:stone" }, ctx))
      .rejects.toMatchObject({ code: "needs_plan" });
    ctx.config.accessMode = "fullaccess";
    const r: any = await handleTool("set_block", { session_id: s.id, pos: [0,64,0], block: "minecraft:stone" }, ctx);
    expect(r.seq).toBe(1);
  });
});
