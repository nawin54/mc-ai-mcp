export const DEFAULT_DENIED_BLOCKS = ["minecraft:bedrock", "minecraft:barrier", "minecraft:command_block"];

export type AccessMode = "askeverytime" | "autoapprove" | "fullaccess";

/** Release default since v0.15.0: mutating calls require an approved plan unless an op sets a looser mode. */
export const DEVELOPMENT_DEFAULT_ACCESS_MODE: AccessMode = "askeverytime";

export const ACCESS_MODES: readonly AccessMode[] = ["askeverytime", "autoapprove", "fullaccess"];

/** Case-insensitive; null for null/unknown values (parity with mcai.core.AccessMode.parse). */
export function parseAccessMode(raw: string | undefined): AccessMode | null {
  if (raw === undefined) return null;
  const v = raw.trim().toLowerCase();
  return (ACCESS_MODES as readonly string[]).includes(v) ? (v as AccessMode) : null;
}

export type ServerConfig = {
  mcpHost?: string;
  mcpPort: number;
  authTokens: string[];
  adapterTokens: Record<string, string>;
  dbPath: string;
  /** Comma env MCP_DENIED_BLOCKS; omitted -> DEFAULT_DENIED_BLOCKS. */
  deniedBlocks?: string[];
  /** Env MC_AI_ACCESS; omitted or unknown -> DEVELOPMENT_DEFAULT_ACCESS_MODE. */
  accessMode?: AccessMode;
  limits?: { fineEditMaxCalls?: number; bulkOpsPerCall?: number };
};

/** null/undefined -> defaults; empty string -> empty list (explicit opt-out). */
export function parseDeniedBlocks(raw: string | undefined): string[] {
  if (raw === undefined) return [...DEFAULT_DENIED_BLOCKS];
  return raw.split(",").map((s) => s.trim().toLowerCase()).filter(Boolean);
}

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
  return {
    mcpHost: env.MCP_HOST || "127.0.0.1",
    mcpPort,
    authTokens,
    adapterTokens,
    dbPath: env.MCP_DB_PATH || ":memory:",
    deniedBlocks: parseDeniedBlocks(env.MCP_DENIED_BLOCKS),
    accessMode: parseAccessMode(env.MC_AI_ACCESS) ?? DEVELOPMENT_DEFAULT_ACCESS_MODE,
  };
}
