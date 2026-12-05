import { describe, it, expect } from "vitest";
import { spawn } from "node:child_process";
import http from "node:http";

function startFakeMcp() {
  return new Promise((resolve, reject) => {
    const server = http.createServer((req, res) => {
      if (req.headers.authorization !== "Bearer good-token") {
        res.writeHead(401, { "content-type": "application/json" });
        res.end(JSON.stringify({ error: "unauthorized" }));
        return;
      }
      let body = "";
      req.on("data", (c) => (body += c));
      req.on("end", () => {
        const msg = JSON.parse(body);
        const reply = { jsonrpc: "2.0", id: msg.id, result: { protocolVersion: "2025-06-18", echo: msg.method } };
        res.writeHead(200, { "content-type": "application/json" });
        res.end(JSON.stringify(reply));
      });
    });
    server.listen(0, "127.0.0.1", () => resolve({ server, port: server.address().port }));
    server.on("error", reject);
  });
}

function runBridge(port, args, stdinLines) {
  return new Promise((resolve, reject) => {
    const proc = spawn(process.execPath, ["bridge/mcp-bridge.mjs", "--url", `http://127.0.0.1:${port}/mcp`, ...args], {
      cwd: process.cwd(),
    });
    let out = "";
    let err = "";
    proc.stdout.on("data", (d) => (out += d));
    proc.stderr.on("data", (d) => (err += d));
    proc.on("error", reject);
    proc.on("close", (code) => resolve({ code, out, err }));
    for (const line of stdinLines) proc.stdin.write(line + "\n");
    proc.stdin.end();
  });
}

describe("mcp-bridge (stdio <-> HTTP)", () => {
  it("relays a request and prints the JSON-RPC response", async () => {
    const { server, port } = await startFakeMcp();
    const r = await runBridge(port, ["--token", "good-token"], [
      '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}',
    ]);
    server.close();
    expect(r.code).toBe(0);
    const line = r.out.trim().split("\n")[0];
    const resp = JSON.parse(line);
    expect(resp.id).toBe(1);
    expect(resp.result.protocolVersion).toBe("2025-06-18");
    expect(resp.result.echo).toBe("initialize");
  }, 15000);

  it("returns structured error on 401", async () => {
    const { server, port } = await startFakeMcp();
    const r = await runBridge(port, ["--token", "bad-token"], [
      '{"jsonrpc":"2.0","id":2,"method":"initialize"}',
    ]);
    server.close();
    const resp = JSON.parse(r.out.trim().split("\n")[0]);
    expect(resp.error.message).toBe("unauthorized");
  }, 15000);

  it("reads token from --token-file", async () => {
    const { server, port } = await startFakeMcp();
    const { writeFileSync, unlinkSync } = await import("node:fs");
    const os = await import("node:os");
    const path = await import("node:path");
    const tmp = path.join(os.tmpdir(), `mcai-bridge-token-${process.pid}.test`);
    writeFileSync(tmp, "good-token\n");
    const r = await runBridge(port, ["--token-file", tmp], ['{"jsonrpc":"2.0","id":3,"method":"ping"}']);
    server.close();
    unlinkSync(tmp);
    const resp = JSON.parse(r.out.trim().split("\n")[0]);
    expect(resp.id).toBe(3);
  }, 15000);
});
