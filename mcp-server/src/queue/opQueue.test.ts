import { describe, it, expect } from "vitest";
import { OpQueue } from "./opQueue.js";

describe("OpQueue", () => {
  it("assigns monotonically increasing per-session seq", () => {
    const q = new OpQueue(":memory:");
    const a1 = q.enqueue("s1", "fill_box", { box: 1 });
    const a2 = q.enqueue("s1", "fill_box", { box: 2 });
    const b1 = q.enqueue("s2", "fill_box", { box: 3 });
    expect([a1.seq, a2.seq, b1.seq]).toEqual([1, 2, 1]);
  });
  it("replays only ops after the adapter watermark", () => {
    const q = new OpQueue(":memory:");
    q.enqueue("s1", "fill_box", {});
    q.enqueue("s1", "set_block", {});
    q.enqueue("s1", "fill_box", {});
    expect(q.pendingAfter("s1", 1).map((o) => o.seq)).toEqual([2, 3]);
  });
  it("tracks states and rejects with reason", () => {
    const q = new OpQueue(":memory:");
    const op = q.enqueue("s1", "fill_box", {});
    q.markDispatched(op.seq);
    q.markRejected(op.seq, "out_of_extent");
    expect(q.get(op.seq)?.state).toBe("rejected");
    expect(q.get(op.seq)?.reason).toBe("out_of_extent");
  });
  it("recentRejected keeps the newest three reasons without payloads", () => {
    const q = new OpQueue(":memory:");
    for (let i = 0; i < 5; i++) {
      const op = q.enqueue("s1", i === 4 ? "summon_mob" : "fill_box", { nbt: "secret", box: i });
      q.markRejected(op.seq, i === 4 ? "entity_decor_unsupported: minecraft:cow" : "out_of_extent");
    }
    const ok = q.enqueue("s1", "set_block", { block: "minecraft:stone" });
    q.markApplied(ok.seq);
    const recent = q.recentRejected("s1");
    expect(recent.map((e) => e.seq)).toEqual([3, 4, 5]);
    expect(recent[2]).toEqual({
      seq: 5, op: "summon_mob", code: "entity_decor_unsupported", message: "entity_decor_unsupported: minecraft:cow",
    });
    expect(JSON.stringify(recent)).not.toContain("secret");
    expect(q.recentRejected("other")).toEqual([]);
  });
  it("cancelAll cancels queued ops but keeps history", () => {
    const q = new OpQueue(":memory:");
    q.enqueue("s1", "fill_box", {});
    q.cancelAll("s1");
    expect(q.pendingAfter("s1", 0)).toEqual([]);
    expect(q.depth("s1")).toBe(0);
  });
});
