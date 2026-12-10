/**
 * Per-call timing logs: single-line JSON at INFO on stderr.
 * Never include payload contents, tokens, or player data here.
 */
export function logToolTiming(fields: {
  tool: string;
  ms: number;
  ok: boolean;
  code?: string;
  seq?: number;
  seq_end?: number;
  chunks?: number;
  blocks?: number;
}): void {
  const line: Record<string, string | number | boolean> = {
    level: "INFO",
    kind: "mcai.timing",
    side: "mcp-server",
    ev: "tool_call",
    ts: Date.now(),
    tool: fields.tool,
    ms: Math.round(fields.ms * 1000) / 1000,
    ok: fields.ok,
  };
  if (fields.code !== undefined) line.code = fields.code;
  if (fields.seq !== undefined) line.seq = fields.seq;
  if (fields.seq_end !== undefined) line.seq_end = fields.seq_end;
  if (fields.chunks !== undefined) line.chunks = fields.chunks;
  if (fields.blocks !== undefined) line.blocks = fields.blocks;
  try {
    console.error(JSON.stringify(line));
  } catch {
    // logging must never break dispatch
  }
}
