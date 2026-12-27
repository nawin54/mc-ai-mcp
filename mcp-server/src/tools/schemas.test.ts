import { describe, it, expect } from "vitest";
import { TOOLS, getTool } from "./schemas.js";

describe("tool contracts", () => {
  it("exposes exactly 51 tools", () => { expect(TOOLS).toHaveLength(51); });
  it("block-state tools validate patches and the registry query", () => {
    const sid = "00000000-0000-4000-8000-000000000000";
    const edit = getTool("edit_block_states");
    expect(edit.mutating).toBe(true);
    expect((edit.input as any).safeParse({ session_id: sid, pos: [0,64,0], states: { facing: "south" } }).success).toBe(true);
    expect((edit.input as any).safeParse({ session_id: sid, pos: [0,64,0], states: {} }).success).toBe(false);
    expect((edit.input as any).safeParse({ session_id: sid, pos: [0,64,0], states: { Facing: "south" } }).success).toBe(false);
    const tooMany = Object.fromEntries(Array.from({ length: 33 }, (_, i) => [`p${i}`, "v"]));
    expect((edit.input as any).safeParse({ session_id: sid, pos: [0,64,0], states: tooMany }).success).toBe(false);
    expect((edit.input as any).safeParse({ session_id: sid, pos: [0,64,0], states: { facing: "x".repeat(65) } }).success).toBe(false);
    const list = getTool("list_block_states");
    expect(list.mutating).toBe(false);
    expect((list.input as any).safeParse({ block: "minecraft:oak_stairs" }).success).toBe(true);
    expect((list.input as any).safeParse({ block: "oak_stairs" }).success).toBe(false);
    expect((list.input as any).safeParse({}).success).toBe(false);
  });
  it("scan_region/get_block/verify_plan schemas validate plans", () => {
    const sid = "00000000-0000-4000-8000-000000000000";
    const scan = getTool("scan_region");
    expect(scan.mutating).toBe(false);
    expect((scan.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] }, detail: "palette" }).success).toBe(true);
    expect((scan.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] }, detail: "nope" }).success).toBe(false);
    const get = getTool("get_block");
    expect((get.input as any).safeParse({ session_id: sid, pos: [1,2,3] }).success).toBe(true);
    expect((get.input as any).safeParse({ session_id: sid, pos: [1,2] }).success).toBe(false);
    const verify = getTool("verify_plan");
    expect(verify.mutating).toBe(false);
    expect((verify.input as any).safeParse({ session_id: sid, expected: { ops: [
      { op: "fill_box", box: { min: [0,0,0], max: [1,0,1] }, block: "minecraft:stone" },
      { op: "wall_run", from: [0,0,0], to: [3,0,0], axis: "x", height: 2, material: "minecraft:stone" },
    ] } }).success).toBe(true);
    expect((verify.input as any).safeParse({ session_id: sid, expected: { cells: [{ pos: [0,0,0], block: "minecraft:stone" }] } }).success).toBe(true);
    expect((verify.input as any).safeParse({ session_id: sid, expected: { cells: [{ pos: [0,0,0], block: "stone" }] } }).success).toBe(false);
    expect((verify.input as any).safeParse({ session_id: sid, expected: { ops: [
      { op: "clone_region", src: { min: [0,0,0], max: [1,0,1] }, dst: [2,0,2] }] } }).success).toBe(false);
  });
  it("find_blocks/get_entities/get_biome schemas validate read-only map queries", () => {
    const sid = "00000000-0000-4000-8000-000000000000";
    const find = getTool("find_blocks");
    expect(find.mutating).toBe(false);
    expect((find.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] },
      blocks: ["minecraft:stone", "minecraft:stone_bricks"] }).success).toBe(true);
    expect((find.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] }, blocks: [] }).success).toBe(false);
    expect((find.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] },
      blocks: Array.from({ length: 17 }, () => "minecraft:stone") }).success).toBe(false);
    expect((find.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] },
      blocks: ["stone"] }).success).toBe(false);
    const entities = getTool("get_entities");
    expect(entities.mutating).toBe(false);
    expect((entities.input as any).safeParse({ session_id: sid }).success).toBe(true);
    expect((entities.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] } }).success).toBe(true);
    const biome = getTool("get_biome");
    expect(biome.mutating).toBe(false);
    expect((biome.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] } }).success).toBe(true);
    expect((biome.input as any).safeParse({ session_id: sid }).success).toBe(false);
    const light = getTool("scan_light");
    expect(light.mutating).toBe(false);
    expect((light.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] } }).success).toBe(true);
    expect((light.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] }, threshold: 15 }).success).toBe(true);
    expect((light.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] }, threshold: 16 }).success).toBe(false);
    expect((light.input as any).safeParse({ session_id: sid, box: { min: [0,0,0], max: [7,3,7] }, threshold: 1.5 }).success).toBe(false);
  });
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
  it("build_guide schema accepts known topics and no topic; bad input fails at the schema layer", () => {
    const guide = getTool("build_guide");
    expect(guide.mutating).toBe(false);
    expect((guide.input as any).safeParse({}).success).toBe(true);
    expect((guide.input as any).safeParse({ topic: "composition" }).success).toBe(true);
    expect((guide.input as any).safeParse({ topic: "loop" }).success).toBe(true);
    expect((guide.input as any).safeParse({ topic: "" }).success).toBe(false);
    expect((guide.input as any).safeParse({ topic: 7 }).success).toBe(false);
    expect((guide.input as any).safeParse({ topic: "x".repeat(33) }).success).toBe(false);
  });
  it("action tools default on and validate typed args at the schema layer", () => {
    for (const name of ["teleport_player", "give_item", "send_message", "set_time", "set_weather", "play_sound"]) {
      const t = getTool(name);
      expect(t.description.toLowerCase()).toContain("on by default");
      expect(t.description).toContain("enable-actions=false");
    }
    const tp = getTool("teleport_player");
    expect(tp.mutating).toBe(true);
    expect((tp.input as any).safeParse({ player: "Steve", pos: [0, 64, 0] }).success).toBe(true);
    expect((tp.input as any).safeParse({ player: "Steve", pos: [0, 64] }).success).toBe(false);
    expect((tp.input as any).safeParse({ player: "Steve Smith", pos: [0, 64, 0] }).success).toBe(false);
    const give = getTool("give_item");
    expect((give.input as any).safeParse({ player: "Steve", item: "minecraft:diamond", count: 64 }).success).toBe(true);
    expect((give.input as any).safeParse({ player: "Steve", item: "minecraft:diamond", count: 0 }).success).toBe(false);
    expect((give.input as any).safeParse({ player: "Steve", item: "minecraft:diamond", count: 65 }).success).toBe(false);
    const msg = getTool("send_message");
    expect((msg.input as any).safeParse({ player: "Steve", message: "hello" }).success).toBe(true);
    expect((msg.input as any).safeParse({ player: "Steve", message: "" }).success).toBe(false);
    expect((msg.input as any).safeParse({ player: "Steve", message: "x".repeat(257) }).success).toBe(false);
    const time = getTool("set_time");
    expect((time.input as any).safeParse({ time: "midnight" }).success).toBe(true);
    expect((time.input as any).safeParse({ time: 0 }).success).toBe(true);
    expect((time.input as any).safeParse({ time: 24000 }).success).toBe(true);
    expect((time.input as any).safeParse({ time: 24001 }).success).toBe(false);
    expect((time.input as any).safeParse({ time: 1.5 }).success).toBe(false);
    const weather = getTool("set_weather");
    expect((weather.input as any).safeParse({ weather: "thunder", duration_s: 3600 }).success).toBe(true);
    expect((weather.input as any).safeParse({ weather: "thunder", duration_s: 3601 }).success).toBe(false);
    expect((weather.input as any).safeParse({ weather: "snow" }).success).toBe(false);
    const sound = getTool("play_sound");
    expect((sound.input as any).safeParse({ sound: "minecraft:ui.button.click", player: "Steve" }).success).toBe(true);
    expect((sound.input as any).safeParse({ sound: "minecraft:ui.button.click", pos: [0, 64, 0] }).success).toBe(true);
    expect((sound.input as any).safeParse({ sound: "ui.button.click", pos: [0, 64, 0] }).success).toBe(false);
  });
  it("plan_layout schema raises hard maxima and accepts confirm", () => {
    const t = getTool("plan_layout");
    const base = {
      origin: [0, 64, 0],
      footprint: { dx: 1024, dz: 1024 },
      floors: 256,
      floor_height: 32,
      materials: { wall: "minecraft:stone", floor: "minecraft:stone" },
      corridor_width: 64,
      room: { dx: 256, dz: 256 },
      window_spacing: 64,
      stair_core: { dx: 128, dz: 128, position: "nw" },
      roof: true,
      confirm: true,
    };
    expect((t.input as any).safeParse(base).success).toBe(true);
    expect((t.input as any).safeParse({ ...base, footprint: { dx: 1025, dz: 1024 } }).success).toBe(false);
    expect((t.input as any).safeParse({ ...base, floors: 257 }).success).toBe(false);
    expect((t.input as any).safeParse({ ...base, window_spacing: 65 }).success).toBe(false);
    expect((t.input as any).safeParse({ ...base, confirm: "yes" }).success).toBe(false);
    expect(t.description).toContain("advisory");
    expect(t.description).toContain("confirm:true");
  });
  it("every tool has a non-empty description and a zod input", () => {
    for (const t of TOOLS) {
      expect(t.description.length).toBeGreaterThan(20);
      expect(typeof (t.input as any).parse).toBe("function");
    }
  });
  it("mutating tools mention the access-mode gate", () => {
    for (const name of ["set_block", "fill_box", "apply_ops", "plan_layout", "teleport_player"]) {
      expect(getTool(name).description).toContain("access-mode=fullaccess");
    }
    expect(getTool("get_status").description).not.toContain("access-mode=fullaccess");
  });
});
