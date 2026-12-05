import type { Limits } from "./validation/layer1.js";

export type ServerConfig = {
  port: number;
  mcpTokens: string[];
  adapterTokens: Record<string, string>;
  dbPath: string;
  limits: Limits;
};

export function loadConfig(env: NodeJS.ProcessEnv = process.env): ServerConfig {
  const port = Number(env.MCP_PORT ?? 8787);
  if (!Number.isInteger(port) || port < 0 || port > 65535) throw new Error("MCP_PORT must be a port number");
  const mcpTokens = (env.MCP_AUTH_TOKENS ?? "").split(",").map((t) => t.trim()).filter(Boolean);
  if (mcpTokens.length === 0) throw new Error("MCP_AUTH_TOKENS is required (comma-separated bearer tokens)");
  let adapterTokens: Record<string, string>;
  try {
    adapterTokens = JSON.parse(env.ADAPTER_TOKENS ?? "{}");
  } catch {
    throw new Error("ADAPTER_TOKENS must be a JSON object of adapterId -> token");
  }
  return {
    port,
    mcpTokens,
    adapterTokens,
    dbPath: env.MCP_DB_PATH || ":memory:",
    limits: { fineEditMaxCalls: 512, bulkOpsPerCall: 100_000 },
  };
}
