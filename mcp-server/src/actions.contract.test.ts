import { describe, it, expect, beforeAll, afterAll } from "vitest";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { MockAdapter } from "./adapters/mockAdapter.js";
import { startServer } from "./server.js";
import type { AdapterCapabilities } from "./connector/protocol.js";

const AUTH = "actions-token";
const ADAPTER_TOKEN = "actions-adapter-secret";
const CAPS_ON: AdapterCapabilities = {
  topdown_png: false, native_templates: true, actions: true,
};
const CAPS_OFF: AdapterCapabilities = {
  topdown_png: false, native_templates: true, actions: false,
};

type RunningServer = Awaited<ReturnType<typeof startServer>>;

let srv: RunningServer;
let on: MockAdapter;
let off: MockAdapter;
let client: Client;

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
  try { body = JSON.parse(text); } catch { body = { error: String(text) }; }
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

beforeAll(async () => {
  srv = await startServer({
    mcpPort: 0,
    authTokens: [AUTH],
    adapterTokens: { "paper-1": ADAPTER_TOKEN, "fabric-1": "actions-fabric-secret" },
    dbPath: ":memory:",
    accessMode: "fullaccess",
  });
  on = new MockAdapter({ url: `ws://127.0.0.1:${srv.port}/adapter`, adapterId: "paper-1", token: ADAPTER_TOKEN, capabilities: CAPS_ON });
  off = new MockAdapter({ url: `ws://127.0.0.1:${srv.port}/adapter`, adapterId: "fabric-1", token: "actions-fabric-secret", capabilities: CAPS_OFF });
  await on.start();
  await waitFor(() => srv.hub.isOnline("paper-1"));
  await waitFor(() => (srv.hub.metrics("paper-1") as any)?.capabilities?.actions === true);
  const transport = new StreamableHTTPClientTransport(new URL(`http://127.0.0.1:${srv.port}/mcp`), {
    requestInit: { headers: { Authorization: `Bearer ${AUTH}` } },
  });
  client = new Client({ name: "actions-contract", version: "0.0.0" });
  await client.connect(transport);
}, 15000);

afterAll(async () => {
  await client?.close().catch(() => undefined);
  await on?.stop().catch(() => undefined);
  await off?.stop().catch(() => undefined);
  await srv?.close().catch(() => undefined);
}, 15000);

describe("action tools contract", () => {
  it("advertises all 44 tools; action descriptions mention the v0.15.0 default", async () => {
    const r = await client.callTool({ name: "get_status", arguments: {} });
    expect(r.isError).not.toBe(true);
    const { TOOLS } = await import("./tools/schemas.js");
    expect(TOOLS).toHaveLength(44);
    for (const name of ["teleport_player", "give_item", "send_message", "set_time", "set_weather", "play_sound"]) {
      const def = TOOLS.find((t) => t.name === name)!;
      expect(def.description.toLowerCase()).toContain("on by default");
      expect(def.description).toContain("enable-actions=false");
    }
  }, 15000);

  it("dispatches every action to the adapter with typed args", async () => {
    on.actionLog.length = 0;
    await call("teleport_player", { player: "Steve", pos: [10, 64, -5] });
    await call("give_item", { player: "Steve", item: "minecraft:diamond", count: 8 });
    await call("send_message", { player: "Steve", message: "hello builder" });
    await call("set_time", { time: "night" });
    await call("set_time", { time: 6000 });
    await call("set_weather", { weather: "thunder", duration_s: 120 });
    await call("play_sound", { sound: "minecraft:ui.button.click", player: "Steve" });
    await call("play_sound", { sound: "minecraft:block.note_block.harp", pos: [0, 70, 0] });
    expect(on.actionLog.map((a) => a.tool)).toEqual([
      "teleport_player", "give_item", "send_message", "set_time", "set_time", "set_weather", "play_sound", "play_sound",
    ]);
    expect(on.actionLog[0].args).toMatchObject({ player: "Steve", pos: [10, 64, -5] });
    expect(on.actionLog[1].args).toMatchObject({ item: "minecraft:diamond", count: 8 });
    expect(on.actionLog[4].args).toMatchObject({ time: 6000 });
    expect(on.actionLog[7].args).toMatchObject({ pos: [0, 70, 0] });
  }, 20000);

  it("validation errors never reach the adapter", async () => {
    on.actionLog.length = 0;
    await expectErr("give_item", { player: "Steve", item: "minecraft:diamond", count: 65 }, "validation");
    await expectErr("set_time", { time: 24001 }, "validation");
    await expectErr("set_weather", { weather: "snow" }, "validation");
    await expectErr("play_sound", { sound: "minecraft:ui.button.click" }, "exactly one");
    await expectErr("send_message", { player: "Steve", message: "" }, "validation");
    expect(on.actionLog).toHaveLength(0);
  }, 15000);

  it("reports actions_disabled when the adapter config has actions off", async () => {
    await off.start().catch(() => undefined);
    await waitFor(() => srv.hub.isOnline("fabric-1"));
    // The tool layer prefers paper-1; stop it so fabric-1 (actions off) is the target.
    await on.stop();
    await waitFor(() => !srv.hub.isOnline("paper-1"));
    await expectErr("teleport_player", { player: "Steve", pos: [0, 64, 0] }, "actions_disabled");
    await expectErr("set_weather", { weather: "rain" }, "actions_disabled");
  }, 20000);
});
