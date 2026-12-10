import { describe, it, expect } from "vitest";
import { TOOLS, getTool } from "./schemas.js";

describe("tool contracts", () => {
  it("exposes exactly 23 tools", () => { expect(TOOLS).toHaveLength(23); });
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
