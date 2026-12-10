import { describe, it, expect } from "vitest";
import { compileWallRun, compileFloorSlab } from "./sugar.js";
import { chunkPayload } from "./chunks.js";

// Golden cases are kept 1:1 with the Java ToolRouter tests (semantic equivalence).
describe("sugar compilers", () => {
  it("wall_run compiles to one fill_box with window+door holes (golden)", () => {
    const c = compileWallRun({
      from: [0, 64, 0], to: [9, 64, 0], axis: "x", height: 4, material: "minecraft:stone_bricks",
      openings: [
        { offset: 2, width: 2, height: 2, type: "window" },
        { offset: 6, width: 1, height: 2, type: "door" },
      ],
    });
    expect(c).toEqual({
      ok: true,
      box: { min: [0, 64, 0], max: [9, 67, 0] },
      block: "minecraft:stone_bricks",
      holes: [
        { min: [2, 65, 0], max: [3, 66, 0] },
        { min: [6, 64, 0], max: [6, 65, 0] },
      ],
    });
  });

  it("wall_run on the z axis counts offsets from `from` (golden)", () => {
    const c = compileWallRun({
      from: [2, 64, 1], to: [2, 64, 5], axis: "z", height: 3, material: "minecraft:stone_bricks",
      openings: [{ offset: 1, width: 1, height: 2, type: "door" }],
    });
    expect(c).toEqual({
      ok: true,
      box: { min: [2, 64, 1], max: [2, 66, 5] },
      block: "minecraft:stone_bricks",
      holes: [{ min: [2, 64, 2], max: [2, 65, 2] }],
    });
  });

  it("wall_run handles a reversed run (from > to) and keeps offsets from `from`", () => {
    const c = compileWallRun({
      from: [5, 64, 0], to: [0, 64, 0], axis: "x", height: 3, material: "minecraft:stone",
      openings: [{ offset: 0, width: 2, height: 2, type: "door" }],
    });
    expect(c.ok).toBe(true);
    if (!c.ok) return;
    expect(c.box).toEqual({ min: [0, 64, 0], max: [5, 66, 0] });
    expect(c.holes).toEqual([{ min: [4, 64, 0], max: [5, 65, 0] }]);
  });

  it("wall_run rejects bad geometry", () => {
    const base = { from: [0, 64, 0], to: [9, 64, 0], axis: "x", height: 4, material: "minecraft:stone" };
    expect(compileWallRun({ ...base, to: undefined }).ok).toBe(false);
    expect(compileWallRun({ ...base, to: [9, 64, 2] }).ok).toBe(false);
    expect(compileWallRun({ ...base, to: [9, 65, 0] }).ok).toBe(false);
    expect(compileWallRun({ ...base, openings: [{ offset: 8, width: 3, height: 1, type: "door" }] }).ok).toBe(false);
    expect(compileWallRun({ ...base, openings: [{ offset: 0, width: 1, height: 4, type: "window" }] }).ok).toBe(false);
    expect(compileWallRun({ ...base, openings: [{ offset: 0, width: 1, height: 5, type: "door" }] }).ok).toBe(false);
  });

  it("floor_slab puts the top layer at box.min.y and thickness downward (golden)", () => {
    expect(compileFloorSlab({ box: { min: [1, 66, 1], max: [4, 68, 4] }, material: "minecraft:smooth_stone", thickness: 3 }))
      .toEqual({ ok: true, box: { min: [1, 64, 1], max: [4, 66, 4] }, block: "minecraft:smooth_stone" });
    expect(compileFloorSlab({ box: { min: [1, 66, 1], max: [4, 68, 4] }, material: "minecraft:stone" }))
      .toEqual({ ok: true, box: { min: [1, 66, 1], max: [4, 66, 4] }, block: "minecraft:stone" });
    expect(compileFloorSlab({ box: { min: [4, 66, 4], max: [1, 68, 1] }, material: "minecraft:stone" }).ok).toBe(false);
  });

  it("chunkPayload clips holes per chunk and drops them when absent", () => {
    const payload = {
      session_id: "s", block: "minecraft:stone",
      box: { min: [0, 0, 0], max: [63, 39, 0] },
      holes: [{ min: [48, 1, 0], max: [53, 2, 0] }],
    };
    const chunks = chunkPayload("fill_box", payload);
    expect(chunks).toHaveLength(2);
    expect(chunks[0].holes).toEqual([{ min: [48, 1, 0], max: [50, 2, 0] }]);
    expect(chunks[1].holes).toEqual([{ min: [51, 1, 0], max: [53, 2, 0] }]);
    const noHoles = chunkPayload("fill_box", { ...payload, holes: [{ min: [0, 0, 0], max: [0, 0, 0] }] });
    expect(noHoles[1].holes).toBeUndefined();
    expect("holes" in noHoles[1]).toBe(false);
  });
});
