import { describe, it, expect } from "vitest";
import { once } from "node:events";
import type { AddressInfo } from "node:net";
import { WebSocketServer } from "ws";
import { MockAdapter, blockWithStates } from "./mockAdapter.js";
import { AdapterHub } from "../connector/hub.js";
import { OpQueue } from "../queue/opQueue.js";

const adapter = (entityMax = 512) => new MockAdapter({ url: "ws://unused", adapterId: "paper-1", token: "t", entityMax });
const op = (seq: number, type: string, payload: Record<string, unknown>) => ({ seq, sessionId: "s1", type, payload });

describe("mockAdapter entity registry", () => {
  it("composes block ids with sorted state suffixes", () => {
    expect(blockWithStates("minecraft:oak_stairs")).toBe("minecraft:oak_stairs");
    expect(blockWithStates("minecraft:oak_stairs", { half: "top", facing: "east" }))
      .toBe("minecraft:oak_stairs[facing=east,half=top]");
  });

  it("tracks spawned entities and enforces the per-session cap", () => {
    const a = adapter(2);
    a.applyOp(op(1, "spawn_armor_stand", { session_id: "s1", pos: [0, 64, 0] }));
    a.applyOp(op(2, "summon_mob", { session_id: "s1", pos: [1, 64, 0], type: "minecraft:pig" }));
    expect(a.entities.get("s1")?.length).toBe(2);
    expect(() => a.applyOp(op(3, "spawn_item_frame", { session_id: "s1", pos: [2, 64, 0] })))
      .toThrow("entity_limit");
  });

  it("undo_last kills entities from entity ops and restores block ops in order", () => {
    const a = adapter();
    a.applyOp(op(1, "fill_box", { session_id: "s1", box: { min: [0, 64, 0], max: [0, 64, 0] }, block: "minecraft:stone" }));
    a.applyOp(op(2, "spawn_armor_stand", { session_id: "s1", pos: [0, 64, 0] }));
    expect(a.entities.get("s1")?.length).toBe(1);
    a.applyOp(op(3, "undo_last", { session_id: "s1", ops: 1 }));
    expect(a.entities.get("s1")?.length).toBe(0);
    expect(a.world.get("0,64,0")).toBe("minecraft:stone");
    a.applyOp(op(4, "undo_last", { session_id: "s1", ops: 1 }));
    expect(a.world.get("0,64,0")).toBeUndefined();
  });

  it("session_end keep_blocks=false despawns; keep_blocks=true keeps entities", () => {
    const a = adapter();
    a.applyOp(op(1, "spawn_armor_stand", { session_id: "s1", pos: [0, 64, 0] }));
    a.applyOp(op(2, "session_end", { session_id: "s1", keep_blocks: false }));
    expect(a.entities.get("s1")).toBeUndefined();
    a.applyOp(op(1, "spawn_armor_stand", { session_id: "s2", pos: [0, 64, 0] }));
    a.applyOp(op(2, "session_end", { session_id: "s2", keep_blocks: true }));
    expect(a.entities.get("s2")?.length).toBe(1);
  });

  it("serves registry searches over the broker protocol", async () => {
    const queue = new OpQueue(":memory:");
    const hub = new AdapterHub(queue, { adapterTokens: { "paper-1": "t" } });
    const wss = new WebSocketServer({ port: 0 });
    hub.attach(wss);
    await once(wss, "listening");
    const port = (wss.address() as AddressInfo).port;
    const a = new MockAdapter({ url: `ws://127.0.0.1:${port}/adapter`, adapterId: "paper-1", token: "t" });
    await a.start();
    try {
      const t0 = Date.now();
      while (!hub.isOnline("paper-1")) {
        if (Date.now() - t0 > 2000) throw new Error("adapter did not register");
        await new Promise((r) => setTimeout(r, 10));
      }
      const page = await hub.requestRegistry("paper-1", { kind: "block", query: "stairs", limit: 1, page: 0 });
      expect(page).toEqual({ ids: ["minecraft:oak_stairs"], total: 2, has_more: true });
      const entities = await hub.requestRegistry("paper-1", { kind: "entity", query: "cow" });
      expect(entities.ids).toEqual(["minecraft:cow"]);
      const items = await hub.requestRegistry("paper-1", { kind: "item", query: "sword" });
      expect(items.ids).toEqual(["minecraft:diamond_sword", "minecraft:stone_sword"]);
      const dims = await hub.requestRegistry("paper-1", { kind: "dimension" });
      expect(dims.ids).toEqual(["minecraft:overworld", "minecraft:the_end", "minecraft:the_nether"]);
      const browse = await hub.requestRegistry("paper-1", { kind: "block", limit: 3, page: 0 });
      expect(browse.ids).toHaveLength(3);
      expect(browse.has_more).toBe(true);
    } finally {
      await a.stop();
      await new Promise<void>((r) => wss.close(() => r()));
    }
  });

  it("round-trips NBT read/write over the broker protocol", async () => {
    const queue = new OpQueue(":memory:");
    const hub = new AdapterHub(queue, { adapterTokens: { "paper-1": "t" } });
    const wss = new WebSocketServer({ port: 0 });
    hub.attach(wss);
    await once(wss, "listening");
    const port = (wss.address() as AddressInfo).port;
    const a = new MockAdapter({ url: `ws://127.0.0.1:${port}/adapter`, adapterId: "paper-1", token: "t" });
    await a.start();
    try {
      const t0 = Date.now();
      while (!hub.isOnline("paper-1")) {
        if (Date.now() - t0 > 2000) throw new Error("adapter did not register");
        await new Promise((r) => setTimeout(r, 10));
      }
      while (!(hub.metrics("paper-1") as any)?.capabilities?.nbt_read) {
        if (Date.now() - t0 > 2000) throw new Error("adapter heartbeat did not arrive");
        await new Promise((r) => setTimeout(r, 10));
      }
      const caps = (hub.metrics("paper-1") as any).capabilities;
      expect(caps.nbt_read).toBe(true);
      expect(caps.nbt_write).toBe(true);

      const target = { target: "entity" as const, pos: [1, 65, 1] as [number, number, number] };
      const written = await hub.requestNbtWrite("paper-1", "s1", target, "{CustomName:\"Bessie\"}", true);
      expect(written.merge).toBe(true);
      expect(a.nbtLog).toHaveLength(1);
      expect(a.nbtLog[0].nbt).toContain("Bessie");

      const read = await hub.requestNbtRead("paper-1", "s1", target, "");
      expect(read.nbt).toContain("Bessie");
      expect(read.format).toBe("snbt");
    } finally {
      await a.stop();
      await new Promise<void>((r) => wss.close(() => r()));
    }
  });

  it("applies states to set_block and replace_blocks by type id only", () => {
    const a = adapter();
    a.applyOp(op(1, "set_block", { session_id: "s1", pos: [0, 64, 0], block: "minecraft:oak_stairs", states: { facing: "north", half: "top" } }));
    expect(a.world.get("0,64,0")).toBe("minecraft:oak_stairs[facing=north,half=top]");
    a.applyOp(op(2, "replace_blocks", {
      session_id: "s1", box: { min: [0, 64, 0], max: [0, 64, 0] },
      from: "minecraft:oak_stairs", to: "minecraft:spruce_stairs", to_states: { facing: "south" },
    }));
    expect(a.world.get("0,64,0")).toBe("minecraft:spruce_stairs[facing=south]");
  });
});
