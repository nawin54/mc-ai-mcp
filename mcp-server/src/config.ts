export type ServerConfig = {
  mcpHost?: string;
  mcpPort: number;
  authTokens: string[];
  adapterTokens: Record<string, string>;
  dbPath: string;
  limits?: { fineEditMaxCalls?: number; bulkOpsPerCall?: number };
};

export function loadConfig(env: NodeJS.ProcessEnv = process.env): ServerConfig {
  const mcpPort = Number(env.MCP_PORT ?? 8787);
  if (!Number.isInteger(mcpPort) || mcpPort < 0 || mcpPort > 65535) throw new Error("MCP_PORT must be a port number");
  const authTokens = (env.MCP_AUTH_TOKENS ?? "").split(",").map((t) => t.trim()).filter(Boolean);
  if (authTokens.length === 0) throw new Error("MCP_AUTH_TOKENS is required (comma-separated bearer tokens)");
  let adapterTokens: Record<string, string>;
  try {
    adapterTokens = JSON.parse(env.ADAPTER_TOKENS ?? "{}");
  } catch {
    throw new Error("ADAPTER_TOKENS must be a JSON object of adapterId -> token");
  }
  return { mcpHost: env.MCP_HOST || "127.0.0.1", mcpPort, authTokens, adapterTokens, dbPath: env.MCP_DB_PATH || ":memory:" };
}
