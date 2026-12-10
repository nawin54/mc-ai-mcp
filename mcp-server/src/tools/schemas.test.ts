import { describe, it, expect } from "vitest";
import { TOOLS, getTool } from "./schemas.js";

describe("tool contracts", () => {
  it("exposes exactly 24 tools", () => { expect(TOOLS).toHaveLength(24); });
  it("apply_ops batches only world ops", async () => {
    const t = getTool("apply_ops");
    expect(t.mutating).toBe(true);
    const ok = (t.input as any).safeParse({ session_id: "00000000-0000-4000-8000-000000000000",
      ops: [{ op: "fill_box", box: { min: [0,0,0], max: [1,1,1] }, block: "minecraft:stone" },
            { op: "set_block", pos: [0,0,0], block: "minecraft:dirt" }] });
    expect(ok.success).toBe(true);
    const badOp = (t.input as any).safeParse({ session_id: "00000000-0000-4000-8000-000000000000",
      ops: [{ op: "session_end", keep_blocks: true }] });
    expect(badOp.success).toBe(false);
    const tooMany = (t.input as any).safeParse({ session_id: "00000000-0000-4000-8000-000000000000",
      ops: Array.from({ length: 257 }, () => ({ op: "set_block", pos: [0,0,0], block: "minecraft:dirt" })) });
    expect(tooMany.success).toBe(false);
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
