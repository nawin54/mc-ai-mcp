import { describe, it, expect } from "vitest";
import { once } from "node:events";
import type { AddressInfo } from "node:net";
import { WebSocketServer, WebSocket } from "ws";
import { AdapterHub } from "./hub.js";
import { OpQueue } from "../queue/opQueue.js";

async function waitFor(cond: () => boolean, ms = 2000): Promise<void> {
  const t0 = Date.now();
  while (!cond()) {
    if (Date.now() - t0 > ms) throw new Error("timeout waiting for condition");
    await new Promise((r) => setTimeout(r, 10));
  }
}

function nextMessage(ws: WebSocket): Promise<any> {
  return new Promise((resolve, reject) => {
    const onMsg = (d: WebSocket.RawData) => { cleanup(); resolve(JSON.parse(d.toString())); };
    const onErr = (e: Error) => { cleanup(); reject(e); };
    const cleanup = () => { ws.off("message", onMsg); ws.off("error", onErr); };
    ws.on("message", onMsg);
    ws.on("error", onErr);
  });
}

async function rig(adapterTokens: Record<string, string> = { "paper-1": "tok-1" }) {
  const queue = new OpQueue(":memory:");
  const hub = new AdapterHub(queue, { adapterTokens });
  const wss = new WebSocketServer({ port: 0 });
  hub.attach(wss);
  await once(wss, "listening");
  const port = (wss.address() as AddressInfo).port;
  const clients: WebSocket[] = [];
  const connect = async (reg: Record<string, unknown>) => {
    const ws = new WebSocket(`ws://127.0.0.1:${port}/adapter`);
    clients.push(ws);
    await once(ws, "open");
    ws.send(JSON.stringify({ v: 1, kind: "register", ...reg }));
    return ws;
  };
  const close = async () => {
    for (const c of clients) c.terminate();
    for (const s of wss.clients) s.terminate();
    await new Promise<void>((r) => wss.close(() => r()));
  };
  return { queue, hub, wss, port, connect, close };
}

describe("AdapterHub", () => {
  it("registers, dispatches pending ops, and applies acks", async () => {
    const r = await rig();
    try {
      r.queue.enqueue("s1", "fill_box", { n: 1 });
      r.queue.enqueue("s1", "fill_box", { n: 2 });
      const ws = await r.connect({ token: "tok-1", adapterId: "paper-1" });
      await waitFor(() => r.hub.isOnline("paper-1"));

      expect(r.hub.dispatchPending("s1", "paper-1")).toBe(2);
      const msg = await nextMessage(ws);
      expect(msg).toMatchObject({ v: 1, kind: "dispatch", sessionId: "s1" });
      expect(msg.ops.map((o: any) => o.seq)).toEqual([1, 2]);

      ws.send(JSON.stringify({ v: 1, kind: "ack", sessionId: "s1", seq: 1, state: "applied" }));
      ws.send(JSON.stringify({ v: 1, kind: "ack", sessionId: "s1", seq: 2, state: "rejected", reason: "out_of_extent" }));
      await waitFor(() => r.queue.get(1, "s1")?.state === "applied" && r.queue.get(2, "s1")?.state === "rejected");
      expect(r.queue.get(2, "s1")?.reason).toBe("out_of_extent");
    } finally {
      await r.close();
    }
  });

  it("closes the socket with 4001 on a bad token", async () => {
    const r = await rig();
    try {
      const ws = await r.connect({ token: "wrong", adapterId: "paper-1" });
      const [code] = (await once(ws, "close")) as [number, Buffer];
      expect(code).toBe(4001);
      expect(r.hub.isOnline("paper-1")).toBe(false);
    } finally {
      await r.close();
    }
  });

  it("stores heartbeat metrics and dispatches only after the watermark", async () => {
    const r = await rig();
    try {
      r.queue.enqueue("s2", "fill_box", { n: 1 });
      r.queue.enqueue("s2", "fill_box", { n: 2 });
      r.queue.enqueue("s2", "fill_box", { n: 3 });
      const ws = await r.connect({ token: "tok-1", adapterId: "paper-1" });
      await waitFor(() => r.hub.isOnline("paper-1"));

      ws.send(JSON.stringify({
        v: 1, kind: "heartbeat", watermarks: { s2: 1 }, mspt: 12.5, tps: 19.8,
        capabilities: { topdown_png: false, native_templates: true },
      }));
      await waitFor(() => r.hub.metrics("paper-1").mspt === 12.5);
      const m = r.hub.metrics("paper-1");
      expect(m.tps).toBe(19.8);
      expect(m.capabilities).toEqual({ topdown_png: false, native_templates: true });

      expect(r.hub.dispatchPending("s2", "paper-1")).toBe(2);
      const msg = await nextMessage(ws);
      expect(msg.ops.map((o: any) => o.seq)).toEqual([2, 3]);
    } finally {
      await r.close();
    }
  });

  it("caps dispatch windows at 256 ops", async () => {
    const r = await rig();
    try {
      for (let i = 0; i < 300; i++) r.queue.enqueue("s3", "fill_box", { n: i });
      await r.connect({ token: "tok-1", adapterId: "paper-1" });
      await waitFor(() => r.hub.isOnline("paper-1"));

      expect(r.hub.dispatchPending("s3", "paper-1")).toBe(256);
      expect(r.hub.dispatchPending("s3", "paper-1")).toBe(44);
    } finally {
      await r.close();
    }
  });

  it("pause holds dispatch until resume", async () => {
    const r = await rig();
    try {
      r.queue.enqueue("s4", "fill_box", { n: 1 });
      await r.connect({ token: "tok-1", adapterId: "paper-1" });
      await waitFor(() => r.hub.isOnline("paper-1"));
      r.hub.setPaused("s4", true);
      expect(r.hub.dispatchPending("s4", "paper-1")).toBe(0);
      r.hub.setPaused("s4", false);
      expect(r.hub.dispatchPending("s4", "paper-1")).toBe(1);
    } finally {
      await r.close();
    }
  });

  it("control relays pause/resume/cancel to the adapter", async () => {
    const r = await rig();
    try {
      const ws = await r.connect({ token: "tok-1", adapterId: "paper-1" });
      await waitFor(() => r.hub.isOnline("paper-1"));
      expect(r.hub.control("s4", "paper-1", "pause")).toBe(true);
      expect(await nextMessage(ws)).toMatchObject({ v: 1, kind: "control", sessionId: "s4", action: "pause" });
      expect(r.hub.control("s4", "paper-1", "resume")).toBe(true);
      expect(await nextMessage(ws)).toMatchObject({ kind: "control", action: "resume" });
      expect(r.hub.control("s4", "missing", "pause")).toBe(false);
    } finally {
      await r.close();
    }
  });

  it("registry requests round-trip to the adapter", async () => {
    const r = await rig();
    try {
      const ws = await r.connect({ token: "tok-1", adapterId: "paper-1" });
      await waitFor(() => r.hub.isOnline("paper-1"));

      const pending = r.hub.requestRegistry("paper-1", { kind: "block", query: "stairs", limit: 1, page: 0 });
      const req = await nextMessage(ws);
      expect(req).toMatchObject({
        v: 1, kind: "request_registry", registry_kind: "block", query: "stairs", limit: 1, page: 0,
      });
      ws.send(JSON.stringify({
        v: 1, kind: "registry_result", requestId: req.requestId,
        ids: ["minecraft:oak_stairs"], total: 2, has_more: true,
      }));
      await expect(pending).resolves.toEqual({ ids: ["minecraft:oak_stairs"], total: 2, has_more: true });

      const itemPending = r.hub.requestRegistry("paper-1", { kind: "item", query: "sword", limit: 5, page: 0 });
      const itemReq = await nextMessage(ws);
      expect(itemReq).toMatchObject({
        v: 1, kind: "request_registry", registry_kind: "item", query: "sword", limit: 5, page: 0,
      });
      ws.send(JSON.stringify({
        v: 1, kind: "registry_result", requestId: itemReq.requestId,
        ids: ["minecraft:stone_sword"], total: 1, has_more: false,
      }));
      await expect(itemPending).resolves.toEqual({ ids: ["minecraft:stone_sword"], total: 1, has_more: false });
    } finally {
      await r.close();
    }
  });

  it("registry requests to an offline adapter reject", async () => {
    const r = await rig();
    try {
      await expect(r.hub.requestRegistry("paper-1", { kind: "block" })).rejects.toThrow(/offline/);
    } finally {
      await r.close();
    }
  });

  it("marks the adapter offline on disconnect", async () => {
    const r = await rig();
    try {
      const ws = await r.connect({ token: "tok-1", adapterId: "paper-1" });
      await waitFor(() => r.hub.isOnline("paper-1"));
      ws.close();
      await waitFor(() => !r.hub.isOnline("paper-1"));
      expect(r.hub.metrics("paper-1").online).toBe(false);
    } finally {
      await r.close();
    }
  });
});
