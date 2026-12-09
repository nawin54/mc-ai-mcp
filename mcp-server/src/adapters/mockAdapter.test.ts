import { describe, it, expect } from "vitest";
import { MockAdapter, blockWithStates } from "./mockAdapter.js";

const adapter = (entityMax = 512) => new MockAdapter({ url: "ws://unused", adapterId: "paper-1", token: "t", entityMax });
const op = (seq: number, type: string, payload: Record<string, unknown>) => ({ seq, sessionId: "s1", type, payload });

describe("mockAdapter entity registry", () => {
  it("composes block ids with sorted state suffixes", () => {
    expect(blockWithStates("minecraft:oak_stairs")).toBe("minecraft:oak_stairs");
    expect(blockWithStates("minecraft:oak_stairs", { half: "top", facing: "east" }))
      .toBe("minecraft:oak_stairs[facing=east,half=top]");
  });

  it("tracks spawned entities and enforces the per-session cap", () => {
    const a = adapter(2);
    a.applyOp(op(1, "spawn_armor_stand", { session_id: "s1", pos: [0, 64, 0] }));
    a.applyOp(op(2, "summon_mob", { session_id: "s1", pos: [1, 64, 0], type: "minecraft:pig" }));
    expect(a.entities.get("s1")?.length).toBe(2);
    expect(() => a.applyOp(op(3, "spawn_item_frame", { session_id: "s1", pos: [2, 64, 0] })))
      .toThrow("entity_limit");
  });

  it("undo_last kills entities from entity ops and restores block ops in order", () => {
    const a = adapter();
    a.applyOp(op(1, "fill_box", { session_id: "s1", box: { min: [0, 64, 0], max: [0, 64, 0] }, block: "minecraft:stone" }));
    a.applyOp(op(2, "spawn_armor_stand", { session_id: "s1", pos: [0, 64, 0] }));
    expect(a.entities.get("s1")?.length).toBe(1);
    a.applyOp(op(3, "undo_last", { session_id: "s1", ops: 1 }));
    expect(a.entities.get("s1")?.length).toBe(0);
    expect(a.world.get("0,64,0")).toBe("minecraft:stone");
    a.applyOp(op(4, "undo_last", { session_id: "s1", ops: 1 }));
    expect(a.world.get("0,64,0")).toBeUndefined();
  });

  it("session_end keep_blocks=false despawns; keep_blocks=true keeps entities", () => {
    const a = adapter();
    a.applyOp(op(1, "spawn_armor_stand", { session_id: "s1", pos: [0, 64, 0] }));
    a.applyOp(op(2, "session_end", { session_id: "s1", keep_blocks: false }));
    expect(a.entities.get("s1")).toBeUndefined();
    a.applyOp(op(1, "spawn_armor_stand", { session_id: "s2", pos: [0, 64, 0] }));
    a.applyOp(op(2, "session_end", { session_id: "s2", keep_blocks: true }));
    expect(a.entities.get("s2")?.length).toBe(1);
  });

  it("applies states to set_block and replace_blocks by type id only", () => {
    const a = adapter();
    a.applyOp(op(1, "set_block", { session_id: "s1", pos: [0, 64, 0], block: "minecraft:oak_stairs", states: { facing: "north", half: "top" } }));
    expect(a.world.get("0,64,0")).toBe("minecraft:oak_stairs[facing=north,half=top]");
    a.applyOp(op(2, "replace_blocks", {
      session_id: "s1", box: { min: [0, 64, 0], max: [0, 64, 0] },
      from: "minecraft:oak_stairs", to: "minecraft:spruce_stairs", to_states: { facing: "south" },
    }));
    expect(a.world.get("0,64,0")).toBe("minecraft:spruce_stairs[facing=south]");
  });
});
