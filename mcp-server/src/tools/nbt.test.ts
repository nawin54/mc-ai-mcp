import { describe, it, expect } from "vitest";
import { SessionManager } from "../sessions/manager.js";
import { OpQueue } from "../queue/opQueue.js";
import { PlanStore } from "../plans/planStore.js";
import { handleTool } from "./handlers.js";
import {
  NBT_MAX_BYTES, NBT_MAX_DEPTH, allowlistViolation, deniedBlockEntity, deniedKeyViolation,
  maxDepth, nbtHash, summarizeNbtWrite, topLevelKeys, validateNbt,
} from "./nbt.js";

type Mode = "askeverytime" | "autoapprove" | "fullaccess";

const nbtHub = (opts: { caps?: Record<string, unknown>; failWrite?: { code: string; error: string } } = {}) => {
  const reads: any[] = [];
  const writes: any[] = [];
  const hub = {
    requestPlayers: async () => [{ name: "Alice", dimension: "world", x: 0, y: 64, z: 0 }],
    metrics: () => [{ adapterId: "paper-1", online: true,
      capabilities: { actions: true, nbt_read: true, nbt_write: true, ...opts.caps } }],
    requestAction: async (_a: string, action: any) => ({ ok: true, result: { ok: true, tool: action.tool } }),
    requestNbtRead: async (adapterId: string, sessionId: string, target: any, path: string) => {
      reads.push({ adapterId, sessionId, target, path });
      return { nbt: "{CustomName:{\"text\":\"Cow\"}}", format: "snbt", bytes: 26 };
    },
    requestNbtWrite: async (adapterId: string, sessionId: string, target: any, nbt: string, merge: boolean) => {
      if (opts.failWrite) {
        throw Object.assign(new Error(opts.failWrite.error), { code: opts.failWrite.code });
      }
      writes.push({ adapterId, sessionId, target, nbt, merge });
      return { target: target.target, merge, bytes: Buffer.byteLength(nbt), hash: nbtHash(nbt) };
    },
    dispatchPending: () => 0,
    setPaused: () => undefined,
    control: () => true,
  } as any;
  return { hub, reads, writes };
};

const setup = (accessMode: Mode, hub?: any) => {
  const sessions = new SessionManager({ maxExtent: { dx: 256, dy: 128, dz: 256 }, lockTtlMs: 600000 });
  const queue = new OpQueue(":memory:");
  const plans = new PlanStore();
  const ctx = {
    sessions, queue, plans, hub, now: 1_000_000,
    clock: () => 1_000_000,
    config: { fineEditMaxCalls: 512, bulkOpsPerCall: 262144, accessMode },
  };
  return { sessions, queue, plans, ctx };
};

const start = async (ctx: any) =>
  (await handleTool("session_start", {
    name: "nbt", origin: [0, 64, 0], rotation: 0, extent: { dx: 8, dy: 4, dz: 8 },
  }, ctx)) as any;

describe("nbt policy utilities (parity with NbtOps)", () => {
  it("caps bytes and depth", () => {
    expect(() => validateNbt("{CustomName:\"" + "a".repeat(100) + "\"}")).not.toThrow();
    const big = "{CustomName:\"" + "a".repeat(NBT_MAX_BYTES) + "\"}";
    expect(() => validateNbt(big)).toThrowError(/bytes/);
    const deep = "{a:".repeat(NBT_MAX_DEPTH + 2) + "1" + "}".repeat(NBT_MAX_DEPTH + 2);
    expect(() => validateNbt(deep)).toThrowError(/depth/);
    expect(maxDepth("{a:{b:[{c:1}]}}")).toBe(4);
    expect(maxDepth("{CustomName:\"{[{{\" }")).toBe(1);
  });

  it("extracts top-level keys and enforces allow/deny lists", () => {
    const keys = topLevelKeys("{CustomName:'{\"text\":\"hi\"}',NoAI:1b,Attributes:[{Name:\"generic.max_health\"}],Item:{id:\"minecraft:diamond\"},\"weird key\":\"a,b}\"}");
    expect([...keys].sort()).toEqual(["Attributes", "CustomName", "Item", "NoAI", "weird key"]);
    expect(allowlistViolation("{CustomName:\"Cow\",NoAI:1b}")).toBeNull();
    expect(allowlistViolation("{Health:5f}")).toContain("Health");
    expect(deniedKeyViolation("{Command:\"say hi\"}")).toContain("Command");
    expect(deniedKeyViolation("{clickEvent:{action:\"open_url\"}}")).toContain("clickEvent");
    expect(deniedKeyViolation("{CustomName:\"Cow\"}")).toBeNull();
  });

  it("deny floor covers structure/jigsaw in every mode", () => {
    const denied = new Set(["minecraft:bedrock", "minecraft:command_block"]);
    expect(deniedBlockEntity("minecraft:command_block", denied)).toBe(true);
    expect(deniedBlockEntity("minecraft:structure_block", new Set())).toBe(true);
    expect(deniedBlockEntity("minecraft:jigsaw", new Set())).toBe(true);
    expect(deniedBlockEntity("minecraft:chest", denied)).toBe(false);
  });

  it("audit summary is stable and content-free", () => {
    const line = summarizeNbtWrite({ target: "block_entity", pos: [1, 2, 3] }, "{CustomName:\"Secret\"}", true);
    expect(line).toContain("target=block@1,2,3");
    expect(line).toContain("bytes=");
    expect(line).toMatch(/hash=sha256:[0-9a-f]{16}/);
    expect(line).not.toContain("Secret");
  });
});

describe("get_nbt / set_nbt (broker)", () => {
  it("session_start advertises nbt capabilities from the adapter", async () => {
    const { hub } = nbtHub();
    const { ctx } = setup("fullaccess", hub);
    const s = await start(ctx);
    expect(s.capabilities.nbt_read).toBe(true);
    expect(s.capabilities.nbt_write).toBe(true);

    const off = nbtHub({ caps: { nbt_read: false, nbt_write: false } });
    const { ctx: ctxOff } = setup("fullaccess", off.hub);
    const sOff = await start(ctxOff);
    expect(sOff.capabilities.nbt_read).toBe(false);
    expect(sOff.capabilities.nbt_write).toBe(false);
  });

  it("get_nbt reads by uuid or pos and rejects out-of-extent pos", async () => {
    const { hub, reads } = nbtHub();
    const { ctx } = setup("fullaccess", hub);
    const s = await start(ctx);

    const out: any = await handleTool("get_nbt", {
      session_id: s.id, target: "entity", uuid: "123e4567-e89b-12d3-a456-426614174000", path: "Attributes",
    }, ctx);
    expect(out.target).toBe("entity");
    expect(out.nbt).toContain("CustomName");
    expect(out.bytes).toBeGreaterThan(0);
    expect(reads[0].path).toBe("Attributes");

    await expect(handleTool("get_nbt", {
      session_id: s.id, target: "block_entity", pos: [40, 64, 40],
    }, ctx)).rejects.toMatchObject({ code: "out_of_extent" });
  });

  it("set_nbt direct is fullaccess-only and enforces caps/denied keys", async () => {
    const { hub, writes } = nbtHub();
    const { ctx } = setup("fullaccess", hub);
    const s = await start(ctx);

    const out: any = await handleTool("set_nbt", {
      session_id: s.id, target: "entity", pos: [1, 65, 1], nbt: "{CustomName:\"Bessie\"}",
    }, ctx);
    expect(out.merge).toBe(true);
    expect(writes[0].merge).toBe(true);

    await expect(handleTool("set_nbt", {
      session_id: s.id, target: "entity", pos: [1, 65, 1], nbt: "{Command:\"say hi\"}",
    }, ctx)).rejects.toMatchObject({ code: "denied_nbt" });
    await expect(handleTool("set_nbt", {
      session_id: s.id, target: "entity", pos: [1, 65, 1], nbt: "{\"a\":\"" + "a".repeat(NBT_MAX_BYTES + 8) + "\"}",
    }, ctx)).rejects.toMatchObject({ code: "schema" });
    expect(writes.length).toBe(1);

    const { ctx: gated } = setup("autoapprove", hub);
    const s2 = await start(gated);
    await expect(handleTool("set_nbt", {
      session_id: s2.id, target: "entity", pos: [1, 65, 1], nbt: "{CustomName:\"X\"}",
    }, gated)).rejects.toMatchObject({ code: "needs_plan" });
  });

  it("returns nbt_unsupported when the adapter capability is missing", async () => {
    const { hub } = nbtHub({ caps: { nbt_read: false, nbt_write: false } });
    const { ctx } = setup("fullaccess", hub);
    const s = await start(ctx);
    await expect(handleTool("get_nbt", {
      session_id: s.id, target: "entity", pos: [1, 65, 1],
    }, ctx)).rejects.toMatchObject({ code: "nbt_unsupported" });
    await expect(handleTool("set_nbt", {
      session_id: s.id, target: "entity", pos: [1, 65, 1], nbt: "{CustomName:\"X\"}",
    }, ctx)).rejects.toMatchObject({ code: "nbt_unsupported" });
  });
});

describe("plan nbt writes (broker)", () => {
  it("autoapprove executes allowlisted NBT after ops and before actions", async () => {
    const { hub, writes } = nbtHub();
    const { ctx, queue } = setup("autoapprove", hub);
    const s = await start(ctx);
    const out: any = await handleTool("submit_plan", {
      session_id: s.id, summary: "name the cow",
      ops: [{ op: "set_block", pos: [0, 64, 0], block: "minecraft:stone" }],
      nbt: [{ target: "entity", pos: [2, 65, 2], nbt: "{CustomName:\"Bessie\",NoAI:1b}" }],
      actions: [{ tool: "send_message", args: { player: "Alice", message: "done" } }],
    }, ctx);
    expect(out.status).toBe("executed");
    expect(out.executed).toBe(1);
    expect(out.nbt_total).toBe(1);
    expect(out.nbt_executed).toBe(1);
    expect(out.actions_executed).toBe(1);
    expect(writes).toHaveLength(1);
    expect(writes[0].merge).toBe(true);
    expect(writes[0].nbt).toContain("Bessie");
    expect(queue.depth(s.id)).toBe(1);
    expect(JSON.stringify(out)).not.toContain("Bessie");
  });

  it("rejects allowlist violations, denied keys and replace before execution", async () => {
    const { hub, writes } = nbtHub();
    const { ctx } = setup("autoapprove", hub);
    const s = await start(ctx);

    await expect(handleTool("submit_plan", {
      session_id: s.id, summary: "raw nbt",
      nbt: [{ target: "entity", pos: [2, 65, 2], nbt: "{Health:1f}" }],
    }, ctx)).rejects.toMatchObject({ code: "denied_nbt" });
    await expect(handleTool("submit_plan", {
      session_id: s.id, summary: "cmd",
      nbt: [{ target: "entity", pos: [2, 65, 2], nbt: "{Command:\"say hi\"}" }],
    }, ctx)).rejects.toMatchObject({ code: "denied_nbt" });
    await expect(handleTool("submit_plan", {
      session_id: s.id, summary: "replace",
      nbt: [{ target: "entity", pos: [2, 65, 2], nbt: "{CustomName:\"X\"}", merge: false }],
    }, ctx)).rejects.toMatchObject({ code: "schema" });
    expect(writes).toHaveLength(0);
  });

  it("fails the plan at the first NBT error without echoing contents", async () => {
    const failing = nbtHub({ failWrite: { code: "denied_nbt", error: "block entity is denied" } });
    const { ctx } = setup("autoapprove", failing.hub);
    const s = await start(ctx);
    const out: any = await handleTool("submit_plan", {
      session_id: s.id, summary: "denied target",
      nbt: [{ target: "block_entity", pos: [7, 65, 7], nbt: "{CustomName:\"SecretName\"}" }],
    }, ctx);
    expect(out.status).toBe("failed");
    expect(out.nbt_executed).toBe(0);
    expect(out.first_error).toContain("nbt[0] denied_nbt");
    expect(JSON.stringify(out)).not.toContain("SecretName");
  });
});
