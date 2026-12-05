/**
 * Phase 1 gate: build a small house on a real Paper server via MCP tools.
 * Run: npx tsx testdata/e2e/house.plan.ts [port] [token]
 */
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";

const PORT = Number(process.argv[2] ?? 8876);
const TOKEN = process.argv[3] ?? "gate-token";

const client = new Client({ name: "gate-house", version: "0.1.0" });

async function call(name: string, args: Record<string, unknown>): Promise<any> {
  const r: any = await client.callTool({ name, arguments: args });
  const body = JSON.parse(r.content?.[0]?.text ?? "{}");
  if (r.isError) throw new Error(`tool ${name} failed: ${body.error ?? ""} [${body.code ?? ""}]`);
  return body;
}

async function poll0(sid: string): Promise<void> {
  const t0 = Date.now();
  while (Date.now() - t0 < 30000) {
    const st = await call("get_status", { session_id: sid });
    const depth = st.queue?.find((q: any) => q.session_id === sid)?.depth ?? -1;
    if (depth === 0) return;
    await new Promise((r) => setTimeout(r, 100));
  }
  throw new Error("queue did not drain in 30s");
}

async function main() {
  const transport = new StreamableHTTPClientTransport(new URL(`http://127.0.0.1:${PORT}/mcp`), {
    requestInit: { headers: { Authorization: `Bearer ${TOKEN}` } },
  });
  await client.connect(transport);

  const results: Record<string, unknown> = {};
  const session = await call("session_start", {
    name: "gate-shed",
    origin: [0, 64, 0],
    rotation: 0,
    extent: { dx: 32, dy: 16, dz: 32 },
  });
  const sid = session.id as string;
  results.session_id = sid;

  // flatten ground inside the session
  await call("clear_foundation", {
    session_id: sid,
    region: { min: [0, 64, 0], max: [31, 66, 31] },
    depth: 3,
  });
  await poll0(sid);

  const stone = "minecraft:stone_bricks";
  const plank = "minecraft:oak_planks";
  // floor 10x10
  await call("fill_box", { session_id: sid, box: { min: [0, 64, 0], max: [9, 64, 9] }, block: stone });
  // walls y65..67
  await call("fill_box", { session_id: sid, box: { min: [0, 65, 0], max: [0, 67, 9] }, block: plank });
  await call("fill_box", { session_id: sid, box: { min: [9, 65, 0], max: [9, 67, 9] }, block: plank });
  await call("fill_box", { session_id: sid, box: { min: [0, 65, 0], max: [3, 67, 0] }, block: plank });
  await call("fill_box", { session_id: sid, box: { min: [5, 65, 0], max: [9, 67, 0] }, block: plank });
  await call("fill_box", { session_id: sid, box: { min: [0, 65, 9], max: [9, 67, 9] }, block: plank });
  // roof y68
  await call("fill_box", { session_id: sid, box: { min: [0, 68, 0], max: [9, 68, 9] }, block: stone });
  // corner torches inside
  for (const [x, z] of [[1, 1], [8, 1], [1, 8], [8, 8]] as const) {
    await call("set_block", { session_id: sid, pos: [x, 65, z], block: "minecraft:torch" });
  }
  await poll0(sid);

  const hm = await call("get_heightmap", { session_id: sid });
  const lines: string[] = hm.lines;
  const nonZero = lines.map((l) => [...l].filter((c) => c !== "0").length).reduce((a, b) => a + b, 0);
  results.heightmap_lines = lines.length;
  results.nonzero_columns = nonZero;
  if (lines.length !== 32) throw new Error(`expected 32 heightmap lines, got ${lines.length}`);
  if (nonZero < 21) throw new Error(`expected >=21 non-air columns (10x10 house), got ${nonZero}`);

  const tpl = await call("save_template", {
    session_id: sid,
    name: "shed",
    region: { min: [0, 64, 0], max: [9, 68, 9] },
  });
  await poll0(sid);
  results.template = tpl;

  const view = await call("capture_view", { session_id: sid, mode: "heightmap" });
  results.view_lines = (view.lines ?? []).length;

  const ended = await call("session_end", { session_id: sid, keep_blocks: true });
  results.session_end = ended;

  console.log(JSON.stringify({ ok: true, results }, null, 2));
  await client.close();
}

main().catch((e) => {
  console.error(JSON.stringify({ ok: false, error: String(e?.message ?? e) }));
  process.exit(1);
});
