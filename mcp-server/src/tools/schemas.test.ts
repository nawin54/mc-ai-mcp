import { describe, it, expect } from "vitest";
import { TOOLS, getTool } from "./schemas.js";

describe("tool contracts", () => {
  it("exposes exactly 26 tools", () => { expect(TOOLS).toHaveLength(26); });
  it("apply_ops batches only world ops", async () => {
    const t = getTool("apply_ops");
    expect(t.mutating).toBe(true);
    const ok = (t.input as any).safeParse({ session_id: "00000000-0000-4000-8000-000000000000",
      ops: [{ op: "fill_box", box: { min: [0,0,0], max: [1,1,1] }, block: "minecraft:stone",
              holes: [{ min: [0,0,0], max: [0,0,0] }] },
            { op: "set_block", pos: [0,0,0], block: "minecraft:dirt" },
            { op: "wall_run", from: [0,0,0], to: [3,0,0], axis: "x", height: 3, material: "minecraft:stone" },
            { op: "floor_slab", box: { min: [0,0,0], max: [3,0,3] }, material: "minecraft:stone" }] });
    expect(ok.success).toBe(true);
    const badOp = (t.input as any).safeParse({ session_id: "00000000-0000-4000-8000-000000000000",
      ops: [{ op: "session_end", keep_blocks: true }] });
    expect(badOp.success).toBe(false);
    const tooMany = (t.input as any).safeParse({ session_id: "00000000-0000-4000-8000-000000000000",
      ops: Array.from({ length: 257 }, () => ({ op: "set_block", pos: [0,0,0], block: "minecraft:dirt" })) });
    expect(tooMany.success).toBe(false);
  });
  it("fill_box accepts bounded holes and rejects malformed ones at the schema layer", () => {
    const t = getTool("fill_box");
    const sid = "00000000-0000-4000-8000-000000000000";
    const ok = (t.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [3,3,3] },
      block: "minecraft:stone", holes: [{ min: [1,1,1], max: [2,2,2] }] });
    expect(ok.success).toBe(true);
    const empty = (t.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [3,3,3] },
      block: "minecraft:stone", holes: [] });
    expect(empty.success).toBe(false);
    const seventeen = (t.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [3,3,3] },
      block: "minecraft:stone", holes: Array.from({ length: 17 }, () => ({ min: [0,0,0], max: [0,0,0] })) });
    expect(seventeen.success).toBe(false);
  });
  it("wall_run and floor_slab expose sugar schemas", () => {
    const sid = "00000000-0000-4000-8000-000000000000";
    const wall = getTool("wall_run");
    expect(wall.mutating).toBe(true);
    expect((wall.input as any).safeParse({ session_id: sid, from: [0,64,0], to: [9,64,0], axis: "x",
      height: 4, material: "minecraft:stone", openings: [{ offset: 1, width: 1, height: 2, type: "door" }] }).success).toBe(true);
    expect((wall.input as any).safeParse({ session_id: sid, from: [0,64,0], axis: "y", height: 4,
      material: "minecraft:stone" }).success).toBe(false);
    const slab = getTool("floor_slab");
    expect(slab.mutating).toBe(true);
    expect((slab.input as any).safeParse({ session_id: sid, box: { min: [0,64,0], max: [7,64,7] },
      material: "minecraft:smooth_stone", thickness: 3 }).success).toBe(true);
    expect((slab.input as any).safeParse({ session_id: sid, box: { min: [0,64,0], max: [7,64,7] },
      material: "minecraft:smooth_stone", thickness: 17 }).success).toBe(false);
  });
  it("set_block is a guarded fine-edit tool", () => {
    const t = getTool("set_block");
    expect(t.mutating).toBe(true);
    expect(t.description.toLowerCase()).toContain("fine-edit");
    expect(t.description.toLowerCase()).toContain("do not use for bulk");
  });
  it("every tool has a non-empty description and a zod input", () => {
    for (const t of TOOLS) {
      expect(t.description.length).toBeGreaterThan(20);
      expect(typeof (t.input as any).parse).toBe("function");
    }
  });
});
