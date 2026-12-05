import { describe, it, expect } from "vitest";
import { SessionManager } from "../sessions/manager.js";
import { OpQueue } from "../queue/opQueue.js";
import { handleTool } from "./handlers.js";
import type { Ctx } from "../validation/layer1.js";

const setup = (fineEditMaxCalls = 3) => {
  const sessions = new SessionManager({ maxExtent: { dx: 256, dy: 128, dz: 256 }, lockTtlMs: 60000 });
  const queue = new OpQueue(":memory:");
  const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
  const ctx: Ctx = { sessions, queue, now: 1, config: { fineEditMaxCalls, bulkOpsPerCall: 100000 } };
  return { sessions, queue, s, ctx };
};

describe("handlers", () => {
  it("fill_box enqueues an op and returns a ticket", async () => {
    const { queue, s, ctx } = setup();
    const r = await handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [1,64,1] }, block: "minecraft:stone" }, ctx);
    expect(r).toEqual({ ticket_id: `${s.id}:1`, seq: 1 });
    expect(queue.get(1, s.id)).toMatchObject({ type: "fill_box", state: "queued" });
    expect(queue.depth(s.id)).toBe(1);
  });
  it("rejects set_block beyond the fine-edit quota", async () => {
    const { s, ctx } = setup();
    const call = () => handleTool("set_block", { session_id: s.id, pos: [1,64,1], block: "minecraft:stone" }, ctx);
    expect(await call()).toMatchObject({ seq: 1 });
    ctx.config = { ...ctx.config, fineEditMaxCalls: 1 };
    await expect(call()).rejects.toMatchObject({ code: "fine_edit_quota" });
  });
  it("session_end cancels the session queue", async () => {
    const { queue, s, ctx } = setup();
    await handleTool("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [1,64,1] }, block: "minecraft:stone" }, ctx);
    const r = await handleTool("session_end", { session_id: s.id, keep_blocks: true }, ctx);
    expect(r).toEqual({ id: s.id });
    expect(queue.get(1, s.id)?.state).toBe("canceled");
    expect(queue.depth(s.id)).toBe(0);
  });
});
