import { MockAdapter } from "./adapters/mockAdapter.js";

const port = Number(process.env.MCP_PORT ?? 8787);
const adapterId = process.env.ADAPTER_ID ?? "paper-1";
let token = process.env.ADAPTER_TOKEN ?? "";
if (!token) {
  try {
    token = (JSON.parse(process.env.ADAPTER_TOKENS ?? "{}") as Record<string, string>)[adapterId] ?? "";
  } catch {
    token = "";
  }
}
if (!token) {
  console.error("mock adapter: set ADAPTER_TOKEN or ADAPTER_TOKENS json");
  process.exit(1);
}

const url = process.env.CONNECTOR_URL ?? `ws://127.0.0.1:${port}/adapter`;
const adapter = new MockAdapter({ url, adapterId, token });
adapter.start().then(
  () => console.error(`mock adapter ${adapterId} connected to ${url}`),
  (e) => { console.error("mock adapter failed:", e.message); process.exit(1); },
);

for (const sig of ["SIGINT", "SIGTERM"] as const) {
  process.on(sig, () => { adapter.stop().finally(() => process.exit(0)); });
}
