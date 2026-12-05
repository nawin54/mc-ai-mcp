import { describe, it, expect } from "vitest";
import { SessionManager } from "../sessions/manager.js";
import { OpQueue } from "../queue/opQueue.js";
import { handleTool } from "./handlers.js";

const setup = () => {
  const sessions = new SessionManager({ maxExtent: { dx: 256, dy: 128, dz: 256 }, lockTtlMs: 60000 });
  const queue = new OpQueue(":memory:");
  return { sessions, queue, ctx: { sessions, queue, now: 0, config: { fineEditMaxCalls: 3, bulkOpsPerCall: 100000 } } };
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
  });

  it("queue_control cancel empties the queue", async () => {
    const { ctx, sessions, queue } = setup();
    const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
    await handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [1,64,1] }, block: "minecraft:stone" }, ctx);
    const r: any = await handleTool("queue_control", { session_id: s.id, action: "cancel" }, ctx);
    expect(r.state).toBe("cancel");
    expect(queue.depth(s.id)).toBe(0);
  });
});
