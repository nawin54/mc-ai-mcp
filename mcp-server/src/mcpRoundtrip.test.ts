import { describe, it, expect } from "vitest";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { MockAdapter } from "./adapters/mockAdapter.js";
import { startServer } from "./server.js";

const AUTH = "test-token";
const ADAPTER_TOKEN = "adapter-secret";

async function waitFor(cond: () => boolean, ms = 3000): Promise<void> {
  const t0 = Date.now();
  while (!cond()) {
    if (Date.now() - t0 > ms) throw new Error("timeout waiting for condition");
    await new Promise((r) => setTimeout(r, 10));
  }
}

async function call(client: Client, name: string, args: Record<string, unknown>): Promise<any> {
  const r: any = await client.callTool({ name, arguments: args });
  const text = r.content?.[0]?.text;
  const body = JSON.parse(text);
  if (r.isError) throw new Error(`tool ${name} failed: ${body.error}`);
  return body;
}

describe("MCP streamable-http roundtrip", () => {
  it("session_start -> fill_box -> status -> heightmap -> session_end; rejects bad bearer", async () => {
    const srv = await startServer({
      mcpPort: 0,
      authTokens: [AUTH],
      adapterTokens: { "paper-1": ADAPTER_TOKEN },
      dbPath: ":memory:",
      accessMode: "fullaccess",
    });
    const adapter = new MockAdapter({
      url: `ws://127.0.0.1:${srv.port}/adapter`,
      adapterId: "paper-1",
      token: ADAPTER_TOKEN,
    });
    await adapter.start();
    await waitFor(() => srv.hub.isOnline("paper-1"));

    const transport = new StreamableHTTPClientTransport(new URL(`http://127.0.0.1:${srv.port}/mcp`), {
      requestInit: { headers: { Authorization: `Bearer ${AUTH}` } },
    });
    const client = new Client({ name: "e2e", version: "0.0.0" });
    await client.connect(transport);

    const session = await call(client, "session_start", {
      name: "e2e",
      origin: [0, 0, 0],
      rotation: 0,
      extent: { dx: 8, dy: 4, dz: 8 },
    });
    expect(session.id).toBeTruthy();

    const fill = await call(client, "fill_box", {
      session_id: session.id,
      box: { min: [0, 0, 0], max: [7, 0, 7] },
      block: "minecraft:stone",
    });
    expect(fill.ticket_id).toBeTruthy();

    const t0 = Date.now();
    let depth = -1;
    while (Date.now() - t0 < 2000) {
      const st = await call(client, "get_status", { session_id: session.id });
      depth = st.queue?.[0]?.depth ?? -1;
      if (depth === 0 && adapter.world.size >= 64) break;
      await new Promise((r) => setTimeout(r, 25));
    }
    expect(depth).toBe(0);
    expect(adapter.world.size).toBe(64);

    const hm = await call(client, "get_heightmap", { session_id: session.id });
    expect(hm.lines).toHaveLength(8);
    for (const line of hm.lines) expect(line).toBe("11111111");

    const ended = await call(client, "session_end", { session_id: session.id, keep_blocks: true });
    expect(ended.id).toBe(session.id);

    const bad = await fetch(`http://127.0.0.1:${srv.port}/mcp`, {
      method: "POST",
      headers: { "content-type": "application/json", accept: "application/json, text/event-stream" },
      body: JSON.stringify({
        jsonrpc: "2.0",
        id: 1,
        method: "initialize",
        params: { protocolVersion: "2025-06-18", capabilities: {}, clientInfo: { name: "bad", version: "0" } },
      }),
    });
    expect(bad.status).toBe(401);

    await client.close();
    await adapter.stop();
    await srv.close();
  }, 15000);
});
