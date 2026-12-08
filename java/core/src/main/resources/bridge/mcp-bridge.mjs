#!/usr/bin/env node
/**
 * mcp-bridge — stdio <-> Streamable-HTTP relay for mc-ai-mcp (universal "command+args" form).
 *
 * Reads newline-delimited JSON-RPC from stdin, POSTs each message to the
 * mc-ai-mcp MCP endpoint with a Bearer token, and prints JSON responses to stdout.
 * A dumb pipe on purpose: it forwards initialize/tools/* transparently, so any
 * MCP client that supports {command,args} servers can use the plugin directly.
 *
 * Usage:
 *   node mcp-bridge.mjs --url http://<host>:8877/mcp (--token TOKEN | --token-file FILE)
 *   [--timeout-ms 30000]
 * Secrets: prefer --token-file; --token appears in process listings.
 */
import { readFileSync } from "node:fs";

function parseArgs(argv) {
  const out = { url: "", token: "", tokenFile: "", timeoutMs: 30000 };
  for (let i = 2; i < argv.length; i++) {
    const a = argv[i];
    const next = () => argv[++i] ?? "";
    if (a === "--url") out.url = next();
    else if (a === "--token") out.token = next();
    else if (a === "--token-file") out.tokenFile = next();
    else if (a === "--timeout-ms") out.timeoutMs = Number(next());
    else {
      process.stderr.write(`mcp-bridge: unknown arg ${a}\n`);
      process.exit(2);
    }
  }
  if (!out.url) {
    process.stderr.write("mcp-bridge: --url is required (e.g. http://127.0.0.1:8877/mcp)\n");
    process.exit(2);
  }
  if (!out.token && out.tokenFile) out.token = readFileSync(out.tokenFile, "utf8").trim();
  if (!out.token) out.token = (process.env.MCP_TOKEN ?? process.env.MC_AI_TOKEN ?? "").trim();
  if (!out.token) {
    process.stderr.write("mcp-bridge: provide --token, --token-file, or MCP_TOKEN env\n");
    process.exit(2);
  }
  return out;
}

const cfg = parseArgs(process.argv);
process.stderr.write(`mcp-bridge: relaying stdio -> ${cfg.url}\n`);

async function forward(message) {
  const ac = new AbortController();
  const timer = setTimeout(() => ac.abort(), cfg.timeoutMs);
  try {
    const res = await fetch(cfg.url, {
      method: "POST",
      headers: { "content-type": "application/json", authorization: `Bearer ${cfg.token}` },
      body: message,
      signal: ac.signal,
    });
    if (res.status === 401) {
      process.stderr.write("mcp-bridge: 401 unauthorized (check token)\n");
      return { jsonrpc: "2.0", error: { code: -32001, message: "unauthorized" } };
    }
    const text = await res.text();
    if (!text) return null; // notifications may return empty
    return JSON.parse(text);
  } catch (e) {
    process.stderr.write(`mcp-bridge: request failed: ${e?.message ?? e}\n`);
    return { jsonrpc: "2.0", error: { code: -32000, message: "bridge request failed" } };
  } finally {
    clearTimeout(timer);
  }
}

let buffer = "";
function onLine(line) {
  const trimmed = line.trim();
  if (!trimmed) return;
  let parsed;
  try {
    parsed = JSON.parse(trimmed);
  } catch {
    process.stdout.write(JSON.stringify({ jsonrpc: "2.0", error: { code: -32700, message: "parse error" } }) + "\n");
    return;
  }
  const id = parsed?.id;
  const isNotification = id === undefined || id === null;
  forward(trimmed).then((resp) => {
    if (resp && !isNotification) process.stdout.write(JSON.stringify(resp) + "\n");
  });
}

process.stdin.setEncoding("utf8");
process.stdin.on("data", (chunk) => {
  buffer += chunk;
  let idx;
  while ((idx = buffer.indexOf("\n")) >= 0) {
    const line = buffer.slice(0, idx);
    buffer = buffer.slice(idx + 1);
    onLine(line);
  }
});
process.stdin.on("end", () => {
  if (buffer.trim()) onLine(buffer);
});
