import { describe, it, expect, beforeAll, afterAll } from "vitest";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { MockAdapter } from "./adapters/mockAdapter.js";
import { startServer } from "./server.js";

const AUTH = "contract-token";
const ADAPTER_TOKEN = "contract-adapter-secret";

type RunningServer = Awaited<ReturnType<typeof startServer>>;

let srv: RunningServer;
let adapter: MockAdapter;
let client: Client;
let originX = 0;

async function waitFor(cond: () => boolean, ms = 3000): Promise<void> {
  const t0 = Date.now();
  while (!cond()) {
    if (Date.now() - t0 > ms) throw new Error("timeout waiting for condition");
    await new Promise((r) => setTimeout(r, 10));
  }
}

async function call(name: string, args: Record<string, unknown>): Promise<any> {
  const r: any = await client.callTool({ name, arguments: args });
  const text = r.content?.[0]?.text ?? "{}";
  let body: any;
  try {
    body = JSON.parse(text);
  } catch {
    body = { error: String(text) };
  }
  if (r.isError) throw new Error(`tool ${name} failed: ${body.error ?? ""} [${body.code ?? ""}]`);
  return body;
}

async function expectErr(name: string, args: Record<string, unknown>, needle: string): Promise<void> {
  try {
    await call(name, args);
  } catch (e: any) {
    expect(String(e.message)).toContain(needle);
    return;
  }
  throw new Error(`expected tool ${name} to fail with ${needle}`);
}

async function newSession(label: string): Promise<string> {
  const origin = [originX, 0, 0];
  originX += 16;
  const s = await call("session_start", { name: label, origin, rotation: 0, extent: { dx: 8, dy: 4, dz: 8 } });
  return s.id;
}

async function depthOf(sid: string): Promise<number> {
  const st = await call("get_status", { session_id: sid });
  return st.queue?.find((q: any) => q.session_id === sid)?.depth ?? -1;
}

async function poll0(sid: string): Promise<void> {
  const t0 = Date.now();
  while (Date.now() - t0 < 2000) {
    if ((await depthOf(sid)) === 0) return;
    await new Promise((r) => setTimeout(r, 25));
  }
  throw new Error("queue did not drain");
}

function originOf(sid: string): number {
  const entries = [...(srv.sessions as any).sessions?.values?.() ?? []] as any[];
  const s = entries.find((x: any) => x.id === sid);
  return s ? s.origin[0] : 0;
}

beforeAll(async () => {
  srv = await startServer({
    mcpPort: 0,
    authTokens: [AUTH],
    adapterTokens: { "paper-1": ADAPTER_TOKEN },
    dbPath: ":memory:",
    limits: { fineEditMaxCalls: 2, bulkOpsPerCall: 256 },
    accessMode: "fullaccess",
  });
  adapter = new MockAdapter({ url: `ws://127.0.0.1:${srv.port}/adapter`, adapterId: "paper-1", token: ADAPTER_TOKEN });
  await adapter.start();
  await waitFor(() => srv.hub.isOnline("paper-1"));
  const transport = new StreamableHTTPClientTransport(new URL(`http://127.0.0.1:${srv.port}/mcp`), {
    requestInit: { headers: { Authorization: `Bearer ${AUTH}` } },
  });
  client = new Client({ name: "contract", version: "0.0.0" });
  await client.connect(transport);
}, 15000);

afterAll(async () => {
  await client?.close().catch(() => undefined);
  await adapter?.stop().catch(() => undefined);
  await srv?.close().catch(() => undefined);
}, 15000);

describe("15-tool contract suite", () => {
  it("session_start returns a session; overlapping start rejected", async () => {
    const sid = await newSession("start");
    expect(sid).toBeTruthy();
    const x = originOf(sid);
    await expectErr(
      "session_start",
      { name: "overlap", origin: [x, 0, 0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 } },
      "overlap",
    );
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("session_end then fill_box -> session_inactive", async () => {
    const sid = await newSession("end");
    const x = originOf(sid);
    await call("session_end", { session_id: sid, keep_blocks: true });
    await expectErr(
      "fill_box",
      { session_id: sid, box: { min: [x, 0, 0], max: [x + 1, 0, 1] }, block: "minecraft:stone" },
      "session is not active",
    );
  }, 15000);

  it("get_status lists active session then empty after end", async () => {
    const sid = await newSession("status");
    const st = await call("get_status", { session_id: sid });
    expect(st.sessions.some((s: any) => s.id === sid)).toBe(true);
    await call("session_end", { session_id: sid, keep_blocks: true });
    const st2 = await call("get_status", {});
    expect(st2.sessions.some((s: any) => s.id === sid)).toBe(false);
  }, 15000);

  it("fill_box floor then get_heightmap returns 8x8 lines", async () => {
    const sid = await newSession("hm");
    const x = originOf(sid);
    await call("fill_box", { session_id: sid, box: { min: [x, 0, 0], max: [x + 7, 0, 7] }, block: "minecraft:stone" });
    await poll0(sid);
    const hm = await call("get_heightmap", { session_id: sid });
    expect(hm.lines).toHaveLength(8);
    for (const line of hm.lines) expect(line).toHaveLength(8);
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("fill_box returns ticket and applies; outside extent rejected", async () => {
    const sid = await newSession("fill");
    const x = originOf(sid);
    const before = adapter.world.size;
    const fill = await call("fill_box", { session_id: sid, box: { min: [x, 0, 0], max: [x + 1, 0, 1] }, block: "minecraft:stone" });
    expect(fill.ticket_id).toBeTruthy();
    await poll0(sid);
    expect(adapter.world.size).toBe(before + 4);
    await expectErr(
      "fill_box",
      { session_id: sid, box: { min: [x, 0, 0], max: [x + 8, 0, 0] }, block: "minecraft:stone" },
      "out_of_extent",
    );
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("replace_blocks swaps only matching blocks; bad from id rejected", async () => {
    const sid = await newSession("replace");
    const x = originOf(sid);
    await call("fill_box", { session_id: sid, box: { min: [x, 0, 0], max: [x + 1, 0, 1] }, block: "minecraft:stone" });
    await poll0(sid);
    await call("set_block", { session_id: sid, pos: [x, 0, 0], block: "minecraft:grass_block" });
    await poll0(sid);
    const rep = await call("replace_blocks", {
      session_id: sid,
      box: { min: [x, 0, 0], max: [x + 1, 0, 1] },
      from: "minecraft:grass_block",
      to: "minecraft:dirt",
    });
    expect(rep.ticket_id).toBeTruthy();
    await poll0(sid);
    expect(adapter.world.get(`${x},0,0`)).toBe("minecraft:dirt");
    expect(adapter.world.get(`${x + 1},0,1`)).toBe("minecraft:stone");
    await expectErr(
      "replace_blocks",
      { session_id: sid, box: { min: [x, 0, 0], max: [x, 0, 0] }, from: "NotAValid", to: "minecraft:dirt" },
      "Input validation error",
    );
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("set_block allows 2 then fine_edit_quota", async () => {
    const sid = await newSession("quota");
    const x = originOf(sid);
    await call("set_block", { session_id: sid, pos: [x, 0, 0], block: "minecraft:stone" });
    await call("set_block", { session_id: sid, pos: [x + 1, 0, 0], block: "minecraft:stone" });
    await expectErr("set_block", { session_id: sid, pos: [x + 2, 0, 0], block: "minecraft:stone" }, "fine_edit_quota");
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("clone_region copies blocks; mirror accepted", async () => {
    const sid = await newSession("clone");
    const x = originOf(sid);
    await call("fill_box", { session_id: sid, box: { min: [x, 0, 0], max: [x + 1, 0, 1] }, block: "minecraft:stone" });
    await poll0(sid);
    const before = adapter.world.size;
    await call("clone_region", {
      session_id: sid,
      src: { min: [x, 0, 0], max: [x + 1, 0, 1] },
      dst: [x + 4, 0, 0],
      mirror: "x",
    });
    await poll0(sid);
    expect(adapter.world.size).toBe(before + 4);
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("save_template + list_templates + paste twice + unknown template rejected", async () => {
    const sid = await newSession("tpl");
    const x = originOf(sid);
    await call("fill_box", { session_id: sid, box: { min: [x, 0, 0], max: [x + 1, 0, 1] }, block: "minecraft:stone" });
    await poll0(sid);
    await call("save_template", { session_id: sid, name: "shed", region: { min: [x, 0, 0], max: [x + 1, 0, 1] } });
    const list = await call("list_templates", {});
    expect(list.templates).toContain("shed");
    const before = adapter.world.size;
    await call("paste_template", { session_id: sid, template: "shed", anchor: [x, 0, 2] });
    await poll0(sid);
    await call("paste_template", { session_id: sid, template: "shed", anchor: [x + 4, 0, 2] });
    await poll0(sid);
    expect(adapter.world.size).toBe(before + 8);
    await expectErr("paste_template", { session_id: sid, template: "nope", anchor: [x, 0, 4] }, "unknown template");
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 20000);

  it("clear_foundation applies in extent; outside rejected", async () => {
    const sid = await newSession("clear");
    const x = originOf(sid);
    await call("fill_box", { session_id: sid, box: { min: [x, 0, 0], max: [x + 3, 0, 3] }, block: "minecraft:stone" });
    await poll0(sid);
    const p = await call("clear_foundation", { session_id: sid, region: { min: [x, 0, 0], max: [x + 3, 0, 3] }, depth: 2 });
    expect(p.ticket_id).toBeTruthy();
    await poll0(sid);
    await expectErr(
      "clear_foundation",
      { session_id: sid, region: { min: [x, 0, 0], max: [x + 9, 0, 0] }, depth: 1 },
      "out_of_extent",
    );
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("queue_control pause/resume/cancel", async () => {
    const sid = await newSession("qc");
    const x = originOf(sid);
    expect((await call("queue_control", { session_id: sid, action: "pause" })).state).toBe("pause");
    expect((await call("queue_control", { session_id: sid, action: "resume" })).state).toBe("resume");
    await call("fill_box", { session_id: sid, box: { min: [x, 0, 0], max: [x + 1, 0, 1] }, block: "minecraft:stone" });
    await call("queue_control", { session_id: sid, action: "cancel" });
    expect(await depthOf(sid)).toBe(0);
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("undo_last restores blocks", async () => {
    const sid = await newSession("undo");
    const x = originOf(sid);
    const before = adapter.world.size;
    await call("fill_box", { session_id: sid, box: { min: [x, 0, 0], max: [x + 1, 0, 1] }, block: "minecraft:stone" });
    await poll0(sid);
    expect(adapter.world.size).toBe(before + 4);
    await call("undo_last", { session_id: sid });
    await poll0(sid);
    expect(adapter.world.size).toBe(before);
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("apply_ops runs a batch in one dispatch frame; undo_last reverts only the last op", async () => {
    const sid = await newSession("batch");
    const x = originOf(sid);
    const before = adapter.world.size;
    const batch = await call("apply_ops", { session_id: sid, ops: [
      { op: "fill_box", box: { min: [x, 0, 0], max: [x + 1, 0, 1] }, block: "minecraft:stone" },
      { op: "set_block", pos: [x, 0, 4], block: "minecraft:glass" },
      { op: "fill_box", box: { min: [x + 2, 0, 0], max: [x + 3, 0, 0] }, block: "minecraft:dirt" },
    ] });
    expect(batch.executed).toBe(3);
    expect(batch.remaining).toBe(0);
    expect(batch.ticket_id).toBeTruthy();
    await poll0(sid);
    await waitFor(() => adapter.dispatchLog[adapter.dispatchLog.length - 1] === 3);
    expect(adapter.world.size).toBe(before + 4 + 1 + 2);
    expect(adapter.world.get(`${x},0,4`)).toBe("minecraft:glass");
    await call("undo_last", { session_id: sid, ops: 1 });
    await poll0(sid);
    expect(adapter.world.get(`${x + 2},0,0`)).toBeUndefined();
    expect(adapter.world.get(`${x},0,4`)).toBe("minecraft:glass");
    expect(adapter.world.size).toBe(before + 4 + 1);
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("apply_ops stops at the first invalid op and keeps the valid prefix", async () => {
    const sid = await newSession("batchstop");
    const x = originOf(sid);
    const before = adapter.world.size;
    const r = await call("apply_ops", { session_id: sid, ops: [
      { op: "fill_box", box: { min: [x, 0, 0], max: [x + 1, 0, 1] }, block: "minecraft:stone" },
      { op: "fill_box", box: { min: [x + 8, 0, 0], max: [x + 9, 0, 1] }, block: "minecraft:stone" },
      { op: "set_block", pos: [x, 0, 6], block: "minecraft:dirt" },
    ] });
    expect(r.executed).toBe(1);
    expect(r.error_index).toBe(1);
    expect(r.code).toBe("out_of_extent");
    expect(r.remaining).toBe(1);
    await poll0(sid);
    expect(adapter.world.size).toBe(before + 4);
    expect(adapter.world.get(`${x},0,6`)).toBeUndefined();
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("floor_slab + wall_run sugar and fill_box holes execute on the adapter", async () => {
    const sid = await newSession("sugar");
    const x = originOf(sid);
    const before = adapter.world.size;
    await call("floor_slab", { session_id: sid, box: { min: [x, 0, 0], max: [x + 7, 3, 7] }, material: "minecraft:stone", thickness: 1 });
    await poll0(sid);
    expect(adapter.world.size).toBe(before + 64);
    await call("wall_run", {
      session_id: sid, from: [x, 1, 0], to: [x + 7, 1, 0], axis: "x", height: 3,
      material: "minecraft:stone_bricks",
      openings: [{ offset: 0, width: 2, height: 2, type: "door" }],
    });
    await poll0(sid);
    expect(adapter.world.size).toBe(before + 64 + 20, "24 wall cells minus a 2x2 door");
    expect(adapter.world.get(`${x},1,0`)).toBeUndefined();
    expect(adapter.world.get(`${x + 1},2,0`)).toBeUndefined();
    expect(adapter.world.get(`${x + 2},1,0`)).toBe("minecraft:stone_bricks");
    await call("fill_box", {
      session_id: sid, box: { min: [x, 2, 4], max: [x + 2, 2, 6] }, block: "minecraft:glass",
      holes: [{ min: [x + 1, 2, 5], max: [x + 1, 2, 5] }],
    });
    await poll0(sid);
    expect(adapter.world.get(`${x + 1},2,5`)).toBeUndefined();
    expect(adapter.world.get(`${x},2,4`)).toBe("minecraft:glass");
    await call("undo_last", { session_id: sid, ops: 1 });
    await poll0(sid);
    expect(adapter.world.get(`${x},2,4`)).toBeUndefined();
    expect(adapter.world.get(`${x + 2},1,0`)).toBe("minecraft:stone_bricks");
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 20000);

  it("capture_view heightmap text; topdown_png returns a PNG", async () => {
    const sid = await newSession("view");
    const x = originOf(sid);
    await call("fill_box", { session_id: sid, box: { min: [x, 0, 0], max: [x + 7, 0, 7] }, block: "minecraft:stone" });
    await poll0(sid);
    const hm = await call("capture_view", { session_id: sid, mode: "heightmap" });
    expect(Array.isArray(hm.lines)).toBe(true);
    const png = await call("capture_view", { session_id: sid, mode: "topdown_png" });
    expect(String(png.mode)).toBe("topdown_png");
    const bytes = Buffer.from(String(png.png_base64), "base64");
    expect(bytes.subarray(0, 4).toString("hex")).toBe("89504e47");
    expect(Array.isArray(png.lines)).toBe(true);
    expect(typeof png.width).toBe("number");
    expect(typeof png.height).toBe("number");
    expect(Number(png.max_size)).toBe(512);
    // small mock region stays untouched (well under the cap)
    expect(png.downsampled).toBe(false);
    expect(bytes.readUInt32BE(16)).toBe(Number(png.width));
    expect(bytes.readUInt32BE(20)).toBe(Number(png.height));
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("block states apply to set_block/fill_box/replace_blocks", async () => {
    const sid = await newSession("states");
    const x = originOf(sid);
    await call("set_block", { session_id: sid, pos: [x, 0, 0], block: "minecraft:oak_stairs", states: { facing: "east", half: "top" } });
    await poll0(sid);
    expect(adapter.world.get(`${x},0,0`)).toBe("minecraft:oak_stairs[facing=east,half=top]");
    await call("fill_box", { session_id: sid, box: { min: [x + 1, 0, 0], max: [x + 2, 0, 0] }, block: "minecraft:oak_log", states: { axis: "x" } });
    await poll0(sid);
    expect(adapter.world.get(`${x + 1},0,0`)).toBe("minecraft:oak_log[axis=x]");
    await call("replace_blocks", { session_id: sid, box: { min: [x, 0, 0], max: [x + 2, 0, 0] }, from: "minecraft:oak_log", to: "minecraft:oak_slab", to_states: { type: "top" } });
    await poll0(sid);
    expect(adapter.world.get(`${x + 2},0,0`)).toBe("minecraft:oak_slab[type=top]");
    expect(adapter.world.get(`${x},0,0`)).toBe("minecraft:oak_stairs[facing=east,half=top]");
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 15000);

  it("scan_region palette/height and get_block text verification", async () => {
    const sid = await newSession("scan");
    const x = originOf(sid);
    await call("apply_ops", { session_id: sid, ops: [
      { op: "floor_slab", box: { min: [x, 0, 0], max: [x + 7, 3, 7] }, material: "minecraft:stone" },
      { op: "wall_run", from: [x, 0, 0], to: [x + 7, 0, 0], axis: "x", height: 2, material: "minecraft:stone_bricks" },
    ] });
    await poll0(sid);
    const scan = await call("scan_region", { session_id: sid, box: { min: [x, 0, 0], max: [x + 7, 3, 7] }, detail: "both" });
    expect(scan.detail).toBe("both");
    expect(scan.palette[0].id).toBe("minecraft:stone");
    expect(scan.palette.some((e: any) => e.id === "minecraft:stone_bricks" && e.count === 16)).toBe(true);
    expect(scan.min_y).toBe(0);
    expect(scan.max_y).toBe(1);
    expect(scan.water).toBe(false);
    expect(scan.lava).toBe(false);
    const heightOnly = await call("scan_region", { session_id: sid, box: { min: [x, 0, 0], max: [x + 7, 3, 7] }, detail: "height" });
    expect(heightOnly.palette).toBeUndefined();
    expect(heightOnly.min_y).toBe(0);
    const paletteOnly = await call("scan_region", { session_id: sid, box: { min: [x, 0, 0], max: [x + 7, 3, 7] }, detail: "palette" });
    expect(paletteOnly.min_y).toBeUndefined();
    expect((await call("get_block", { session_id: sid, pos: [x, 0, 3] })).block.id).toBe("minecraft:stone");
    expect((await call("get_block", { session_id: sid, pos: [x, 3, 3] })).block).toBeNull();
    await call("set_block", { session_id: sid, pos: [x + 5, 2, 5], block: "minecraft:oak_stairs", states: { facing: "east" } });
    await poll0(sid);
    const stair = await call("get_block", { session_id: sid, pos: [x + 5, 2, 5] });
    expect(stair.block).toMatchObject({ id: "minecraft:oak_stairs", states: { facing: "east" } });
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 20000);

  it("verify_plan PASS then FAIL after one edit; mismatches capped at 10", async () => {
    const sid = await newSession("verify");
    const x = originOf(sid);
    const ops = [
      { op: "floor_slab", box: { min: [x, 0, 0], max: [x + 7, 3, 7] }, material: "minecraft:stone" },
      { op: "wall_run", from: [x, 0, 0], to: [x + 7, 0, 0], axis: "x", height: 2,
        material: "minecraft:stone_bricks", openings: [{ offset: 3, width: 1, height: 2, type: "door" }] },
    ];
    await call("apply_ops", { session_id: sid, ops });
    await poll0(sid);
    const pass = await call("verify_plan", { session_id: sid, expected: { ops } });
    expect(pass.pass).toBe(true);
    expect(pass.mismatches).toHaveLength(0);
    expect(pass.checked).toBe(71);
    const cellPass = await call("verify_plan", { session_id: sid, expected: { cells: [
      { pos: [x, 0, 3], block: "minecraft:stone" },
      { pos: [x, 1, 0], block: "minecraft:stone_bricks" },
    ] } });
    expect(cellPass.pass).toBe(true);
    await call("set_block", { session_id: sid, pos: [x, 0, 3], block: "minecraft:dirt" });
    await poll0(sid);
    const fail = await call("verify_plan", { session_id: sid, expected: { ops } });
    expect(fail.pass).toBe(false);
    expect(fail.mismatches).toHaveLength(1);
    expect(fail.mismatches[0]).toMatchObject({ pos: [x, 0, 3], expected: "minecraft:stone", actual: "minecraft:dirt" });
    const manyCells = [
      ...Array.from({ length: 8 }, (_, i) => ({ pos: [x + i, 2, 7], block: "minecraft:stone" })),
      ...Array.from({ length: 4 }, (_, i) => ({ pos: [x + i, 3, 7], block: "minecraft:stone" })),
    ];
    await call("fill_box", { session_id: sid, box: { min: [x, 2, 7], max: [x + 7, 3, 7] }, block: "minecraft:dirt" });
    await poll0(sid);
    const many = await call("verify_plan", { session_id: sid, expected: { cells: manyCells } });
    expect(many.pass).toBe(false);
    expect(many.mismatches).toHaveLength(10);
    expect(many.truncated).toBe(true);
    expect(many.mismatched_total).toBe(12);
    expect(JSON.stringify(many).length).toBeLessThanOrEqual(2048);
    const outside = await call("verify_plan", { session_id: sid, expected: { cells: [
      { pos: [x, 0, 0], block: "minecraft:stone" }, { pos: [x + 50, 0, 0], block: "minecraft:stone" },
    ] } }).catch((e: any) => e.message);
    expect(String(outside)).toContain("out_of_extent");
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 20000);

  it("find_blocks/get_entities/get_biome read the adapter world", async () => {
    const sid = await newSession("map");
    const x = originOf(sid);
    await call("apply_ops", { session_id: sid, ops: [
      { op: "wall_run", from: [x, 0, 0], to: [x + 7, 0, 0], axis: "x", height: 2, material: "minecraft:stone_bricks" },
      { op: "fill_box", box: { min: [x, 0, 1], max: [x + 1, 0, 1] }, block: "minecraft:stone" },
    ] });
    await poll0(sid);
    const find = await call("find_blocks", { session_id: sid,
      box: { min: [x, 0, 0], max: [x + 7, 3, 7] }, blocks: ["minecraft:stone_bricks"] });
    expect(find.total).toBe(16);
    expect(find.positions).toHaveLength(16);
    expect(find.truncated).toBe(false);
    expect(find.positions.some((p: any) =>
      p.pos[0] === x && p.pos[1] === 0 && p.pos[2] === 0 && p.id === "minecraft:stone_bricks")).toBe(true);
    const stone = await call("find_blocks", { session_id: sid,
      box: { min: [x, 0, 0], max: [x + 7, 3, 7] }, blocks: ["minecraft:stone", "minecraft:stone_bricks"] });
    expect(stone.total).toBe(18);
    await expectErr("find_blocks", { session_id: sid,
      box: { min: [x + 50, 0, 0], max: [x + 51, 0, 1] }, blocks: ["minecraft:stone"] }, "out_of_extent");
    const bx = originX;
    originX += 32;
    const big = await call("session_start", { name: "big-find", origin: [bx, 0, 0], rotation: 0, extent: { dx: 20, dy: 4, dz: 20 } });
    expect(big.capabilities.read_map).toBe(true);
    await call("apply_ops", { session_id: big.id, ops: [
      { op: "fill_box", box: { min: [bx, 0, 0], max: [bx + 19, 0, 9] }, block: "minecraft:dirt" },
      { op: "fill_box", box: { min: [bx, 0, 10], max: [bx + 19, 0, 19] }, block: "minecraft:dirt" },
    ] });
    await poll0(big.id);
    const capped = await call("find_blocks", { session_id: big.id,
      box: { min: [bx, 0, 0], max: [bx + 19, 3, 19] }, blocks: ["minecraft:dirt"] });
    expect(capped.total).toBe(400);
    expect(capped.positions).toHaveLength(256);
    expect(capped.truncated).toBe(true);
    await call("session_end", { session_id: big.id, keep_blocks: true });
    await call("summon_mob", { session_id: sid, type: "minecraft:cow", pos: [x + 2, 0, 2] });
    await call("spawn_armor_stand", { session_id: sid, pos: [x + 3, 0, 2] });
    await poll0(sid);
    const ents = await call("get_entities", { session_id: sid });
    expect(ents.total).toBe(2);
    const types = ents.entities.map((e: any) => e.type).sort();
    expect(types).toEqual(["minecraft:armor_stand", "minecraft:cow"]);
    for (const e of ents.entities) {
      expect(typeof e.uuid).toBe("string");
      expect(e.uuid.length).toBeGreaterThan(0);
      expect(e.pos).toHaveLength(3);
    }
    const filtered = await call("get_entities", { session_id: sid, box: { min: [x + 2, 0, 2], max: [x + 2, 0, 2] } });
    expect(filtered.total).toBe(1);
    expect(filtered.entities[0].type).toBe("minecraft:cow");
    await expectErr("get_entities", { session_id: sid, box: { min: [x + 50, 0, 0], max: [x + 51, 0, 1] } }, "out_of_extent");
    const biome = await call("get_biome", { session_id: sid, box: { min: [x, 0, 0], max: [x + 7, 3, 7] } });
    expect(biome.biome).toBe("minecraft:plains");
    expect(biome.counts[0].id).toBe("minecraft:plains");
    expect(biome.sampled).toBe(64);
    await expectErr("get_biome", { session_id: sid, box: { min: [x + 50, 0, 0], max: [x + 51, 0, 1] } }, "out_of_extent");
    await call("session_end", { session_id: sid, keep_blocks: true });
  }, 30000);

  it("entity decoration: spawn, track, undo kills, session_end despawns", async () => {
    const sid = await newSession("entities");
    const x = originOf(sid);
    await call("spawn_armor_stand", { session_id: sid, pos: [x, 0, 0], pose: "salute", arms: true, held_item: "minecraft:diamond_sword", rotation: 90 });
    await call("spawn_display", { session_id: sid, kind: "text", pos: [x + 1, 0, 0], text: "Hello", billboard: "center" });
    await call("spawn_item_frame", { session_id: sid, pos: [x + 2, 0, 0], facing: "north", item: "minecraft:map" });
    await call("summon_mob", { session_id: sid, type: "minecraft:pig", pos: [x + 3, 0, 0], name: "GatePig" });
    await poll0(sid);
    expect(adapter.entities.get(sid)?.length).toBe(4);
    await call("undo_last", { session_id: sid, ops: 1 });
    await poll0(sid);
    expect(adapter.entities.get(sid)?.length).toBe(3);
    await call("session_end", { session_id: sid, keep_blocks: false });
    await waitFor(() => adapter.entities.get(sid) === undefined);
    expect(adapter.entities.get(sid)).toBeUndefined();
  }, 20000);
});
