import http from "node:http";
import { randomUUID } from "node:crypto";
import { pathToFileURL } from "node:url";
import { WebSocketServer } from "ws";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import { TOOLS } from "./tools/schemas.js";
import { handleTool } from "./tools/handlers.js";
import { SessionManager } from "./sessions/manager.js";
import { OpQueue } from "./queue/opQueue.js";
import { AdapterHub } from "./connector/hub.js";
import { PlanStore } from "./plans/planStore.js";
import { DEFAULT_DENIED_BLOCKS, DEVELOPMENT_DEFAULT_ACCESS_MODE, loadConfig, type ServerConfig } from "./config.js";
import { logToolTiming } from "./timing.js";

type RunningServer = {
  port: number;
  hub: AdapterHub;
  queue: OpQueue;
  sessions: SessionManager;
  close(): Promise<void>;
};

export function createMcpServer(ctx: Parameters<typeof handleTool>[2], auditWho?: () => string): McpServer {
  const server = new McpServer({ name: "mc-ai-mcp", version: "0.16.0" });
  const toolCtx = auditWho ? { ...ctx, auditWho } : ctx;
  for (const def of TOOLS) {
    server.registerTool(
      def.name,
      { description: def.description, inputSchema: (def.input as any).shape ?? {} },
      async (args: any) => {
        const started = performance.now();
        let ok = true;
        let code: string | undefined;
        let out: any;
        try {
          out = await handleTool(def.name, args, toolCtx);
          return { content: [{ type: "text" as const, text: JSON.stringify(out) }] };
        } catch (e: any) {
          ok = false;
          code = e.code ?? "internal";
          return {
            content: [{ type: "text" as const, text: JSON.stringify({ error: e.message, code }) }],
            isError: true,
          };
        } finally {
          logToolTiming({
            tool: def.name,
            ms: performance.now() - started,
            ok,
            code,
            seq: typeof out?.seq === "number" ? out.seq : undefined,
            seq_end: typeof out?.seq_end === "number" ? out.seq_end : undefined,
            chunks: typeof out?.chunks === "number" ? out.chunks : undefined,
            blocks: typeof out?.blocks === "number" ? out.blocks : undefined,
          });
        }
      },
    );
  }
  return server;
}

function readJsonBody(req: http.IncomingMessage): Promise<{ ok: true; body: unknown } | { ok: false }> {
  return new Promise((resolve) => {
    const chunks: Buffer[] = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => {
      const raw = Buffer.concat(chunks).toString("utf8");
      if (!raw) return resolve({ ok: true, body: undefined });
      try {
        resolve({ ok: true, body: JSON.parse(raw) });
      } catch {
        resolve({ ok: false });
      }
    });
    req.on("error", () => resolve({ ok: false }));
  });
}

export async function startServer(cfg: ServerConfig): Promise<RunningServer> {
  const sessions = new SessionManager({ maxExtent: { dx: 256, dy: 128, dz: 256 }, lockTtlMs: 1800000 });
  const queue = new OpQueue(cfg.dbPath);
  const hub = new AdapterHub(queue, { adapterTokens: cfg.adapterTokens });
  const ctx = {
    sessions,
    queue,
    now: Date.now(),
    plans: new PlanStore(),
    clock: () => Date.now(),
    config: {
      fineEditMaxCalls: cfg.limits?.fineEditMaxCalls ?? 512,
      bulkOpsPerCall: cfg.limits?.bulkOpsPerCall ?? 262144,
      deniedBlocks: new Set(cfg.deniedBlocks ?? DEFAULT_DENIED_BLOCKS),
      accessMode: cfg.accessMode ?? DEVELOPMENT_DEFAULT_ACCESS_MODE,
    },
    hub,
  };

  const transports = new Map<string, { transport: StreamableHTTPServerTransport; mcp: McpServer }>();

  const dispatchTimer = setInterval(() => {
    for (const s of sessions.list()) hub.dispatchPending(s.id, s.adapterId);
  }, 50);
  dispatchTimer.unref();

  const wss = new WebSocketServer({ noServer: true });
  hub.attach(wss);

  const authOk = (req: http.IncomingMessage): boolean => {
    const header = req.headers.authorization ?? "";
    const token = header.startsWith("Bearer ") ? header.slice("Bearer ".length) : "";
    return token !== "" && cfg.authTokens.includes(token);
  };

  const httpServer = http.createServer(async (req, res) => {
    const url = new URL(req.url ?? "/", "http://localhost");
    if (req.method === "GET" && url.pathname === "/health") {
      res.writeHead(200, { "content-type": "application/json" });
      res.end(JSON.stringify({ ok: true }));
      return;
    }
    if (url.pathname !== "/mcp") {
      res.writeHead(404, { "content-type": "application/json" });
      res.end(JSON.stringify({ error: "not found" }));
      return;
    }
    if (!authOk(req)) {
      res.writeHead(401, { "content-type": "application/json" });
      res.end(JSON.stringify({ error: "unauthorized" }));
      return;
    }
    let parsedBody: unknown;
    if (req.method === "POST") {
      const read = await readJsonBody(req);
      if (!read.ok) {
        res.writeHead(400, { "content-type": "application/json" });
        res.end(JSON.stringify({ error: "invalid json" }));
        return;
      }
      parsedBody = read.body;
    }
    const sessionHeader = req.headers["mcp-session-id"];
    const sid = typeof sessionHeader === "string" ? sessionHeader : undefined;
    const existing = sid ? transports.get(sid) : undefined;
    if (existing) {
      await existing.transport.handleRequest(req, res, parsedBody);
      return;
    }
    if (req.method === "POST" && !sid) {
      const sidRef = { id: "mcp" };
      const mcp = createMcpServer(ctx, () => sidRef.id);
      const transport = new StreamableHTTPServerTransport({
        sessionIdGenerator: () => randomUUID(),
        enableJsonResponse: true,
        onsessioninitialized: (id) => {
          sidRef.id = id;
          transports.set(id, { transport, mcp });
        },
      });
      await mcp.connect(transport);
      await transport.handleRequest(req, res, parsedBody);
      return;
    }
    res.writeHead(404, { "content-type": "application/json" });
    res.end(JSON.stringify({ error: "unknown session" }));
  });

  httpServer.on("upgrade", (req, socket, head) => {
    const url = new URL(req.url ?? "/", "http://localhost");
    if (url.pathname !== "/adapter") {
      socket.destroy();
      return;
    }
    wss.handleUpgrade(req, socket, head, (ws) => wss.emit("connection", ws, req));
  });

  await new Promise<void>((resolve) => httpServer.listen(cfg.mcpPort, cfg.mcpHost ?? "127.0.0.1", resolve));
  const address = httpServer.address();
  const port = typeof address === "object" && address ? address.port : cfg.mcpPort;

  return {
    port,
    hub,
    queue,
    sessions,
    close: async () => {
      clearInterval(dispatchTimer);
      for (const client of wss.clients) client.terminate();
      await new Promise<void>((resolve) => wss.close(() => resolve()));
      await new Promise<void>((resolve) => httpServer.close(() => resolve()));
      for (const { transport } of transports.values()) await transport.close().catch(() => undefined);
      transports.clear();
    },
  };
}

const isMain = process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href;
if (isMain) {
  startServer(loadConfig()).then(
    (srv) => console.error(`mc-ai-mcp server on :${srv.port}`),
    (e) => {
      console.error("mc-ai-mcp server failed:", e.message);
      process.exit(1);
    },
  );
}
