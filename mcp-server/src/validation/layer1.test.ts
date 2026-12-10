import { describe, it, expect } from "vitest";
import { SessionManager } from "../sessions/manager.js";
import { OpQueue } from "../queue/opQueue.js";
import { validateCall, registerTemplate } from "./layer1.js";

const setup = () => {
  const sessions = new SessionManager({ maxExtent: { dx: 256, dy: 128, dz: 256 }, lockTtlMs: 60000 });
  const queue = new OpQueue(":memory:");
  const s = sessions.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 16, dy: 8, dz: 16 }, fineEdit: false, now: 0 });
  return { sessions, queue, s, config: { fineEditMaxCalls: 3, bulkOpsPerCall: 100000 } };
};

describe("layer1", () => {
  it("rejects writes before any active session", () => {
    const { sessions, queue, config } = setup();
    sessions.end([...sessions.list()][0].id, true);
    const r = validateCall("fill_box", { session_id: crypto.randomUUID(), box: { min: [0,0,0], max: [1,1,1] }, block: "minecraft:stone" }, { sessions, queue, now: 1, config });
    expect(r).toMatchObject({ ok: false, code: "session_inactive" });
  });
  it("rejects boxes outside the session extent", () => {
    const { sessions, queue, s, config } = setup();
    const r = validateCall("fill_box", { session_id: s.id, box: { min: [0,0,0], max: [20,1,1] }, block: "minecraft:stone" }, { sessions, queue, now: 1, config });
    expect(r).toMatchObject({ ok: false, code: "out_of_extent" });
  });
  it("enforces the set_block fine-edit quota", () => {
    const { sessions, queue, s, config } = setup();
    const call = () => validateCall("set_block", { session_id: s.id, pos: [1,64,1], block: "minecraft:stone" }, { sessions, queue, now: 1, config });
    expect(call()).toMatchObject({ ok: true });
    const r = validateCall("set_block", { session_id: s.id, pos: [2,64,2], block: "minecraft:stone" }, { sessions, queue, now: 1, config: { ...config, fineEditMaxCalls: 1 } });
    expect(r).toMatchObject({ ok: false, code: "fine_edit_quota" });
  });
  it("rejects invalid block ids and unknown tools", () => {
    const { sessions, queue, s, config } = setup();
    expect(validateCall("fill_box", { session_id: s.id, box: { min: [0,0,0], max: [1,1,1] }, block: "minecraft:Not A Block" }, { sessions, queue, now: 1, config }))
      .toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("nope", {}, { sessions, queue, now: 1, config })).toMatchObject({ ok: false, code: "unknown_tool" });
  });
  it("rejects bulk ops above the per-call size cap", () => {
    const { sessions, queue, s, config } = setup();
    const r = validateCall("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [15,64,15] }, block: "minecraft:stone" }, { sessions, queue, now: 1, config: { ...config, bulkOpsPerCall: 10 } });
    expect(r).toMatchObject({ ok: false, code: "op_too_large" });
  });
  it("rejects save_template regions above module scale", () => {
    const { sessions, queue, s, config } = setup();
    const big = validateCall("save_template", { session_id: s.id, name: "too-big", region: { min: [0,64,0], max: [63,127,63] } }, { sessions, queue, now: 1, config });
    expect(big).toMatchObject({ ok: false, code: "op_too_large" });
  });
  it("accepts paste_template for a registered template; rejects unknown", () => {
    const { sessions, queue, s, config } = setup();
    registerTemplate("dorm-wing");
    const r = validateCall("paste_template", { session_id: s.id, template: "dorm-wing", anchor: [0,64,0] }, { sessions, queue, now: 1, config });
    expect(r.ok).toBe(true);
    const r2 = validateCall("paste_template", { session_id: s.id, template: "nope", anchor: [0,64,0] }, { sessions, queue, now: 1, config });
    expect(r2).toMatchObject({ ok: false, code: "unknown_template" });
  });

  it("validates block states shape", () => {
    const { sessions, queue, s, config } = setup();
    const ok = validateCall("set_block", { session_id: s.id, pos: [1,64,1], block: "minecraft:oak_stairs", states: { facing: "east" } }, { sessions, queue, now: 1, config });
    expect(ok).toMatchObject({ ok: true });
    const tooMany: Record<string, string> = {};
    for (let i = 0; i < 17; i++) tooMany[`k${i}`] = "v";
    const r = validateCall("set_block", { session_id: s.id, pos: [2,64,2], block: "minecraft:oak_stairs", states: tooMany }, { sessions, queue, now: 1, config });
    expect(r).toMatchObject({ ok: false, code: "schema" });
    const badValue = validateCall("fill_box", { session_id: s.id, box: { min: [0,64,0], max: [1,64,1] }, block: "minecraft:oak_log", states: { axis: ["x"] } }, { sessions, queue, now: 1, config });
    expect(badValue).toMatchObject({ ok: false, code: "schema" });
  });

  it("gates entity tools to the session extent and required display payloads", () => {
    const { sessions, queue, s, config } = setup();
    const ok = validateCall("spawn_armor_stand", { session_id: s.id, pos: [1,64,1], pose: "salute" }, { sessions, queue, now: 1, config });
    expect(ok).toMatchObject({ ok: true });
    const outside = validateCall("summon_mob", { session_id: s.id, type: "minecraft:pig", pos: [40,64,40] }, { sessions, queue, now: 1, config });
    expect(outside).toMatchObject({ ok: false, code: "out_of_extent" });
    const noItem = validateCall("spawn_display", { session_id: s.id, kind: "item", pos: [1,64,1] }, { sessions, queue, now: 1, config });
    expect(noItem).toMatchObject({ ok: false, code: "schema" });
    const okText = validateCall("spawn_display", { session_id: s.id, kind: "text", pos: [1,64,1], text: "Hello" }, { sessions, queue, now: 1, config });
    expect(okText).toMatchObject({ ok: true });
  });

  it("action tools need no session but enforce typed ranges", () => {
    const { sessions, queue, config } = setup();
    const ctx = { sessions, queue, now: 1, config };
    expect(validateCall("teleport_player", { player: "Steve", pos: [10, 64, -10] }, ctx)).toMatchObject({ ok: true });
    expect(validateCall("teleport_player", { player: "", pos: [10, 64, -10] }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("teleport_player", { player: "Steve", pos: [10, 64] }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("give_item", { player: "Steve", item: "minecraft:diamond", count: 1 }, ctx)).toMatchObject({ ok: true });
    expect(validateCall("give_item", { player: "Steve", item: "minecraft:diamond", count: 0 }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("give_item", { player: "Steve", item: "minecraft:diamond", count: 65 }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("give_item", { player: "Steve", item: "diamond", count: 1 }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("send_message", { player: "Steve", message: "hi" }, ctx)).toMatchObject({ ok: true });
    expect(validateCall("send_message", { player: "Steve", message: "x".repeat(257) }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("set_time", { time: "noon" }, ctx)).toMatchObject({ ok: true });
    expect(validateCall("set_time", { time: 18000 }, ctx)).toMatchObject({ ok: true });
    expect(validateCall("set_time", { time: 24001 }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("set_time", { time: -1 }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("set_time", { time: "dusk" }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("set_weather", { weather: "rain", duration_s: 60 }, ctx)).toMatchObject({ ok: true });
    expect(validateCall("set_weather", { weather: "rain", duration_s: 3601 }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("set_weather", { weather: "snow" }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("play_sound", { sound: "minecraft:ui.button.click", player: "Steve" }, ctx)).toMatchObject({ ok: true });
    expect(validateCall("play_sound", { sound: "minecraft:ui.button.click", pos: [0, 64, 0] }, ctx)).toMatchObject({ ok: true });
    expect(validateCall("play_sound", { sound: "minecraft:ui.button.click" }, ctx)).toMatchObject({ ok: false, code: "schema" });
    expect(validateCall("play_sound", { sound: "minecraft:ui.button.click", player: "Steve", pos: [0, 64, 0] }, ctx))
      .toMatchObject({ ok: false, code: "schema" });
  });

  it("rejects denied blocks on every block-placing tool (default list)", () => {
    const { sessions, queue, s, config } = setup();
    const ctx = { sessions, queue, now: 1, config };

    expect(validateCall("set_block", { session_id: s.id, pos: [1, 64, 1], block: "minecraft:command_block" }, ctx))
      .toMatchObject({ ok: false, code: "denied_block" });
    const barrier = validateCall("fill_box", { session_id: s.id, box: { min: [0, 64, 0], max: [1, 64, 1] }, block: "minecraft:barrier" }, ctx);
    expect(barrier).toMatchObject({ ok: false, code: "denied_block" });
    expect(barrier.ok === false && barrier.error).toContain("minecraft:barrier");
    expect(validateCall("replace_blocks", {
      session_id: s.id, box: { min: [0, 64, 0], max: [1, 64, 0] },
      from: "minecraft:stone", to: "minecraft:bedrock",
    }, ctx)).toMatchObject({ ok: false, code: "denied_block" });
    expect(validateCall("wall_run", {
      session_id: s.id, from: [0, 64, 0], axis: "x", height: 3, material: "minecraft:bedrock",
    }, ctx)).toMatchObject({ ok: false, code: "denied_block" });
    expect(validateCall("floor_slab", {
      session_id: s.id, box: { min: [0, 64, 0], max: [2, 64, 2] }, material: "minecraft:command_block",
    }, ctx)).toMatchObject({ ok: false, code: "denied_block" });

    expect(validateCall("fill_box", { session_id: s.id, box: { min: [0, 64, 0], max: [1, 64, 1] }, block: "minecraft:stone" }, ctx))
      .toMatchObject({ ok: true });
    expect(validateCall("set_block", { session_id: s.id, pos: [2, 64, 2], block: "minecraft:oak_log" }, ctx))
      .toMatchObject({ ok: true });
    expect(validateCall("replace_blocks", {
      session_id: s.id, box: { min: [0, 64, 0], max: [1, 64, 0] },
      from: "minecraft:bedrock", to: "minecraft:dirt",
    }, ctx)).toMatchObject({ ok: true }, "replacing a denied block away stays allowed");
  });

  it("honors a custom or emptied deny-list snapshot", () => {
    const { sessions, queue, s, config } = setup();
    const custom = { ...config, deniedBlocks: new Set(["minecraft:sponge"]) };
    expect(validateCall("fill_box", { session_id: s.id, box: { min: [0, 64, 0], max: [1, 64, 1] }, block: "minecraft:command_block" }, { sessions, queue, now: 1, config: custom }))
      .toMatchObject({ ok: true }, "custom list replaces the defaults");
    expect(validateCall("set_block", { session_id: s.id, pos: [1, 64, 1], block: "minecraft:sponge" }, { sessions, queue, now: 1, config: custom }))
      .toMatchObject({ ok: false, code: "denied_block" });

    const open = { ...config, deniedBlocks: new Set<string>() };
    expect(validateCall("set_block", { session_id: s.id, pos: [2, 64, 2], block: "minecraft:barrier" }, { sessions, queue, now: 1, config: open }))
      .toMatchObject({ ok: true }, "empty set disables the list");
  });
});
