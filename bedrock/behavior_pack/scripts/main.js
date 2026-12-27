// mc-ai-mcp Bedrock adapter (BDS-only). Connector protocol v1 over @minecraft/server-net.
import { world, system, BlockPermutation, ItemStack } from "@minecraft/server";
import * as net from "@minecraft/server-net";
import userConfig from "./config.js";
import { BUILTIN_TEMPLATES } from "./builtin-templates.js";

const TAG = "[mcai]";
const OPS_PER_TICK = 2048;
const MAX_FILL = 4096; // guardrail layer 2, spec: shed <=16^3 per op on Bedrock

function readVar(name, fallback) {
  try {
    if (typeof ServerVariables !== "undefined") {
      const v = ServerVariables.get(name);
      if (v !== undefined) return v;
    }
  } catch { /* module not present */ }
  try {
    const v = world.getDynamicProperty(name);
    if (typeof v === "string" && v.length) return v;
  } catch { /* ignore */ }
  return fallback;
}

let ServerVariables = undefined;
try { ({ ServerVariables } = adminModule); } catch { /* ignore */ }
import * as adminModule from "@minecraft/server-admin";

const cfg = {
  url: readVar("mcai:broker_url", userConfig.brokerUrl),
  token: readVar("mcai:token", userConfig.token),
  adapterId: readVar("mcai:adapter_id", userConfig.adapterId),
};
// Opt-in actions: pack property mcai:enable_actions overrides config.js; default off.
const ENABLE_ACTIONS = String(readVar("mcai:enable_actions", String(userConfig.enableActions ?? false))).toLowerCase() === "true";
// Deny-list: blocks that must never be placed. Pack property mcai:denied_blocks
// overrides config.js; the literal "none" disables the list.
const DENIED_RAW = readVar("mcai:denied_blocks",
  Array.isArray(userConfig.deniedBlocks) ? userConfig.deniedBlocks.join(",") : String(userConfig.deniedBlocks ?? ""));
const DENIED = new Set(String(DENIED_RAW).split(",").map((s) => s.trim().toLowerCase()).filter((s) => s && s !== "none"));

function denyCheck(id) {
  if (typeof id === "string" && DENIED.has(id.toLowerCase())) {
    throw new Error("denied_block:" + id.toLowerCase());
  }
}

let ws = null;
let paused = false;
let queue = [];
let inflight = 0;
let watermarks = loadWm(); // { sessionId: seq }
const snapshots = new Map(); // sessionId -> [blocks[] | {kind:"entity",id}]
const entityBySession = new Map(); // sessionId -> [{seq,id,type}] (spawned decorations)
const ENTITY_MAX = 512;
let lastTick = Date.now();
let tickMs = 50;

function loadWm() {
  try {
    const v = world.getDynamicProperty("mcai:wm");
    if (typeof v === "string" && v.length) return JSON.parse(v);
  } catch { /* ignore */ }
  return {};
}
function saveWm(sessionId, seq) {
  watermarks[sessionId] = seq;
  try { world.setDynamicProperty("mcai:wm", JSON.stringify(watermarks)); } catch { /* ignore */ }
}
function send(obj) {
  if (!ws || !ws.isOpen) return false;
  try { ws.send(JSON.stringify(obj)); return true; } catch (e) { console.warn(TAG, "send failed", e); return false; }
}

function subscribeAll(client, onPayload, onClose) {
  const ev = client.afterEvents;
  if (!ev) return;
  const names = Object.getOwnPropertyNames(Object.getPrototypeOf(ev)).concat(Object.getOwnPropertyNames(ev));
  console.log(TAG, "afterEvents names=" + names.join("|"));
  for (const name of names) {
    const sig = ev[name];
    if (sig && typeof sig.subscribe === "function") {
      sig.subscribe((data) => {
        if (name.toLowerCase().includes("close")) { onClose(); return; }
        const msg = data?.message ?? data?.payload ?? data?.data ?? "";
        onPayload(String(msg));
      });
    }
  }
}

async function connectLoop() {
  if (ws && ws.isOpen) return;
  try {
    ws = await net.websocket.connect(cfg.url);
    console.log(TAG, "connected to", cfg.url);
    subscribeAll(ws, onMessage, () => { console.log(TAG, "socket closed"); ws = null; system.runTimeout(connectLoop, 100); });
    send({ v: 1, kind: "register", token: cfg.token, adapterId: cfg.adapterId });
    console.log(TAG, "registered as", cfg.adapterId);
  } catch (e) {
    console.warn(TAG, "connect failed:", e?.message ?? e);
    system.runTimeout(connectLoop, 100);
  }
}

function onMessage(text) {
  let msg;
  try { msg = JSON.parse(text); } catch { return; }
  if (msg.v !== 1) return;
  if (msg.kind === "dispatch") {
    for (const op of msg.ops ?? []) {
      if (op.seq <= (watermarks[op.sessionId] ?? 0)) { ack(op, "applied", "watermark"); continue; } // restart resume
      queue.push(op);
    }
  } else if (msg.kind === "control") {
    console.log(TAG, "control", msg.action, msg.sessionId ?? "");
    if (msg.action === "pause") paused = true;
    if (msg.action === "resume") paused = false;
    if (msg.action === "cancel") queue = queue.filter((o) => o.sessionId !== msg.sessionId);
  } else if (msg.kind === "request_players") {
    const players = (world.getPlayers() ?? []).map((p) => ({
      name: p.name, dimension: "overworld",
      x: p.location.x, y: p.location.y, z: p.location.z,
    }));
    send({ v: 1, kind: "players_result", requestId: msg.requestId, players });
  } else if (msg.kind === "request_world") {
    let time = 0;
    try { time = world.getTimeOfDay(); } catch { /* older API surface */ }
    send({ v: 1, kind: "world_result", requestId: msg.requestId, world: { time, weather: "clear" } });
  } else if (msg.kind === "request_heightmap") {
    sendHeightmap(msg.sessionId, msg.requestId, msg.bounds);
  } else if (msg.kind === "request_registry") {
    sendRegistry(msg);
  } else if (msg.kind === "request_get_block") {
    send({ v: 1, kind: "get_block_result", requestId: msg.requestId, block: readBlock(msg.pos ?? []) });
  } else if (msg.kind === "request_scan_region" || msg.kind === "request_verify_plan") {
    // read_deep=false on Bedrock: scanning whole boxes is too slow for the script tick.
    send({
      v: 1,
      kind: msg.kind === "request_scan_region" ? "scan_region_result" : "verify_plan_result",
      requestId: msg.requestId,
      error: "unsupported (read_deep=false on Bedrock)",
    });
  } else if (msg.kind === "request_find_blocks" || msg.kind === "request_get_biome") {
    // read_map=false on Bedrock: whole-box block walks are too slow for the script tick.
    send({
      v: 1,
      kind: msg.kind === "request_find_blocks" ? "find_blocks_result" : "get_biome_result",
      requestId: msg.requestId,
      error: "unsupported (read_map=false on Bedrock)",
    });
  } else if (msg.kind === "request_get_entities") {
    sendEntities(msg);
  } else if (msg.kind === "request_scan_light") {
    sendLightScan(msg);
  } else if (msg.kind === "request_action") {
    handleAction(msg);
  }
}

/** Opt-in typed actions: gate by config, best-effort execute, audit one INFO line. */
function handleAction(msg) {
  const started = Date.now();
  const action = msg.action ?? {};
  const tool = String(action.tool ?? "");
  const args = action.args ?? {};
  const reply = { v: 1, kind: "action_result", requestId: msg.requestId };
  let result = "error(actions_disabled)";
  if (!ENABLE_ACTIONS) {
    reply.ok = false;
    reply.code = "actions_disabled";
    reply.error = "opt-in actions are off; set enable_actions=true in the pack property (mcai:enable_actions) and reload";
  } else {
    try {
      reply.result = runAction(tool, args);
      reply.ok = true;
      result = "ok";
    } catch (e) {
      reply.ok = false;
      reply.code = e?.code ?? "action_failed";
      reply.error = String(e?.message ?? e);
      result = `error(${reply.code})`;
    }
  }
  console.info(TAG, `action audit: who=broker tool=${tool} args=${summarizeAction(tool, args)} result=${result} dur=${Date.now() - started}ms`);
  send(reply);
}

function summarizeAction(tool, a) {
  if (tool === "teleport_player") return `player=${a.player} pos=${(a.pos ?? []).join(",")}`;
  if (tool === "give_item") return `player=${a.player} item=${a.item} count=${a.count}`;
  if (tool === "send_message") {
    const m = String(a.message ?? "");
    return `player=${a.player} message="${m.length > 40 ? m.slice(0, 40) + "..." : m}"`;
  }
  if (tool === "set_time") return `time=${a.time}`;
  if (tool === "set_weather") return `weather=${a.weather}${a.duration_s !== undefined ? ` duration_s=${a.duration_s}` : ""}`;
  if (tool === "play_sound") return `sound=${a.sound} ${a.player ? `player=${a.player}` : `pos=${(a.pos ?? []).join(",")}`}`;
  return "";
}

function findOnlinePlayer(name) {
  const players = world.getPlayers() ?? [];
  const hit = players.find((p) => p.name === name);
  if (!hit) throw actionError("unknown_player", `player not online: ${name}`);
  return hit;
}

function actionError(code, message) {
  const e = new Error(message);
  e.code = code;
  return e;
}

/** Best-effort action execution on Bedrock (teleport/give/message/time; sound try; weather unsupported). */
function runAction(tool, a) {
  if (tool === "teleport_player") {
    const p = findOnlinePlayer(a.player);
    p.teleport({ x: a.pos[0] + 0.5, y: a.pos[1], z: a.pos[2] + 0.5 }, { dimension: p.dimension });
    return { ok: true, tool, player: a.player };
  }
  if (tool === "give_item") {
    const p = findOnlinePlayer(a.player);
    const inventory = p.getComponent("inventory");
    if (!inventory?.container) throw actionError("action_failed", "inventory component unavailable");
    inventory.container.addItem(new ItemStack(a.item, a.count));
    return { ok: true, tool, player: a.player, item: a.item, count: a.count };
  }
  if (tool === "send_message") {
    findOnlinePlayer(a.player).sendMessage(a.message);
    return { ok: true, tool, player: a.player };
  }
  if (tool === "set_time") {
    const ticks = typeof a.time === "number" ? a.time : { day: 1000, noon: 6000, night: 13000, midnight: 18000 }[a.time];
    world.setTimeOfDay(ticks);
    return { ok: true, tool, time: ticks };
  }
  if (tool === "play_sound") {
    if (a.player) {
      const p = findOnlinePlayer(a.player);
      p.playSound(a.sound);
    } else {
      world.playSound(a.sound, { x: a.pos[0] + 0.5, y: a.pos[1], z: a.pos[2] + 0.5 });
    }
    return { ok: true, tool, sound: a.sound };
  }
  throw actionError("adapter_unsupported", `${tool} is not supported on Bedrock`);
}

/** Best-effort entity list via Dimension.getEntities (read_entities=true); empty on older APIs. */
function sendEntities(msg) {
  const b = msg.box && typeof msg.box === "object" ? msg.box : null;
  let entities = [];
  let total = 0;
  try {
    if (b) {
      const min = b.min ?? [0, 0, 0];
      const max = b.max ?? [16, 320, 16];
      const center = { x: (min[0] + max[0]) / 2, y: (min[1] + max[1]) / 2, z: (min[2] + max[2]) / 2 };
      const radius = Math.max(
        1,
        Math.hypot(max[0] - min[0], max[1] - min[1], max[2] - min[2]) / 2,
      );
      const near = dim().getEntities ? dim().getEntities({ location: center, maxDistance: radius }) : [];
      for (const e of near) {
        const p = e.location ?? { x: 0, y: 0, z: 0 };
        const bx = Math.floor(p.x);
        const by = Math.floor(p.y);
        const bz = Math.floor(p.z);
        if (bx < min[0] || bx > max[0] || by < min[1] || by > max[1] || bz < min[2] || bz > max[2]) continue;
        total++;
        if (entities.length < 256) entities.push({ type: e.typeId, uuid: String(e.id ?? ""), pos: [bx, by, bz] });
      }
    }
  } catch (e) {
    console.warn(TAG, "get_entities failed", e?.message ?? e);
  }
  send({ v: 1, kind: "get_entities_result", requestId: msg.requestId, entities, total, truncated: total > entities.length });
}

/** Bedrock total-only light scan (read_light=true): block/sky are null, effective=Block.getLightLevel(). */
function sendLightScan(msg) {
  const b = msg.box ?? {};
  const min = b.min ?? [];
  const max = b.max ?? [];
  const reply = { v: 1, kind: "scan_light_result", requestId: msg.requestId };
  try {
    if (min.length !== 3 || max.length !== 3) throw Object.assign(new Error("box must be {min:[x,y,z],max:[x,y,z]}"), { code: "schema" });
    const cells = (max[0] - min[0] + 1) * (max[1] - min[1] + 1) * (max[2] - min[2] + 1);
    if (cells <= 0) throw Object.assign(new Error("box must be {min:[x,y,z],max:[x,y,z]}"), { code: "schema" });
    if (cells > 8192) throw Object.assign(new Error("Bedrock scan_light box limited to 8192 cells; split the region"), { code: "op_too_large" });
    const threshold = Number.isInteger(msg.threshold) ? Math.max(0, Math.min(15, msg.threshold)) : 8;
    const hist = Array(16).fill(0);
    const dark = [];
    let darkTotal = 0;
    let sum = 0;
    let minL = 15;
    let maxL = 0;
    const d = dim();
    for (let x = min[0]; x <= max[0]; x++) {
      for (let y = min[1]; y <= max[1]; y++) {
        for (let z = min[2]; z <= max[2]; z++) {
          const blk = d.getBlock({ x, y, z });
          if (!blk) throw new Error("chunk_not_loaded");
          const raw = typeof blk.getLightLevel === "function" ? Number(blk.getLightLevel()) : 0;
          const e = Math.max(0, Math.min(15, Number.isFinite(raw) ? raw : 0));
          hist[e]++;
          sum += e;
          if (e < minL) minL = e;
          if (e > maxL) maxL = e;
          if (e < threshold) {
            darkTotal++;
            if (dark.length < 256) dark.push({ pos: [x, y, z], effective: e, block: null, sky: null });
          }
        }
      }
    }
    reply.result = {
      cells,
      threshold,
      effective: { min: minL, max: maxL, avg: Math.round((sum / cells) * 100) / 100, histogram: hist },
      block: null,
      sky: null,
      dark,
      dark_total: darkTotal,
      truncated: darkTotal > dark.length,
    };
  } catch (e) {
    reply.error = String(e?.message ?? e);
    reply.code = e?.code ?? "light_failed";
  }
  send(reply);
}

function readBlock(pos) {  try {
    const b = dim().getBlock({ x: pos[0], y: pos[1], z: pos[2] });
    if (!b || b.typeId === "minecraft:air") return null;
    const info = { id: b.typeId };
    try {
      const states = b.permutation?.getAllStates?.();
      if (states && Object.keys(states).length) info.states = states;
    } catch { /* older API surface: id only */ }
    return info;
  } catch {
    return null;
  }
}

// Bedrock script API cannot enumerate the full registry; static best-effort list.
// Capability registry_search=false tells the host this catalog is not authoritative.
const STATIC_ENTITIES = [
  "minecraft:armor_stand", "minecraft:chicken", "minecraft:cow", "minecraft:creeper",
  "minecraft:frame", "minecraft:pig", "minecraft:sheep", "minecraft:skeleton",
  "minecraft:villager", "minecraft:zombie",
];
const STATIC_ITEMS = [
  "minecraft:apple", "minecraft:bread", "minecraft:diamond", "minecraft:diamond_pickaxe",
  "minecraft:diamond_sword", "minecraft:iron_ingot", "minecraft:oak_log", "minecraft:stick",
  "minecraft:stone_axe", "minecraft:stone_pickaxe", "minecraft:torch", "minecraft:water_bucket",
];
const STATIC_DIMENSIONS = ["minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"];
function staticBlockIds() {
  const set = new Set(["minecraft:air"]);
  for (const tpl of Object.values(BUILTIN_TEMPLATES)) {
    for (const e of tpl.ops) set.add(e[3]);
  }
  return Array.from(set).sort();
}
function staticRegistryIds(kind) {
  if (kind === "entity") return STATIC_ENTITIES.slice().sort();
  if (kind === "item") return STATIC_ITEMS.slice().sort();
  if (kind === "dimension") return STATIC_DIMENSIONS.slice();
  return staticBlockIds();
}

function sendRegistry(msg) {
  const rawKind = String(msg.registry_kind ?? "block");
  const kind = ["block", "entity", "item", "dimension"].includes(rawKind) ? rawKind : "block";
  const q = String(msg.query ?? "").toLowerCase();
  const limit = Math.min(50, Math.max(1, Number(msg.limit) || 50));
  const page = Math.max(0, Number(msg.page) || 0);
  const hits = staticRegistryIds(kind).filter((id) => id.includes(q));
  const from = Math.min(hits.length, page * limit);
  const ids = hits.slice(from, from + limit);
  send({
    v: 1, kind: "registry_result", requestId: msg.requestId, ids,
    total: hits.length, has_more: from + ids.length < hits.length,
  });
}

function ack(op, state, reason) {
  const out = { v: 1, kind: "ack", sessionId: op.sessionId, seq: op.seq, state };
  if (reason) out.reason = reason;
  send(out);
}

function dim() { return world.getDimension("overworld"); }

const TEMPLATE_OP_CAP = 4096;
function loadTemplates() {
  try {
    const v = world.getDynamicProperty("mcai:templates");
    if (typeof v === "string" && v.length) return JSON.parse(v);
  } catch { /* ignore */ }
  return {};
}
function storeTemplate(name, ops) {
  const store = loadTemplates();
  store[name] = { ops };
  world.setDynamicProperty("mcai:templates", JSON.stringify(store));
}
function resolveTemplate(name) {
  const store = loadTemplates();
  if (store[name]) return store[name];
  const b = BUILTIN_TEMPLATES[name];
  if (b) return { ops: b.ops };
  return null;
}
function pushSnap(sessionId, entries) {
  const list = snapshots.get(sessionId) ?? [];
  list.push(entries);
  while (list.length > 32) list.shift();
  snapshots.set(sessionId, list);
}

let allowlistWarned = false;
function allowlistCheck(op) {
  const playerName = op.payload?.player;
  if (!playerName) return true;
  try {
    const al = new adminModule.AllowList();
    if (!al.enabled) return true;
    return al.contains({ name: playerName });
  } catch (e) {
    // @minecraft/server-admin 1.0.0-beta on BDS 1.26.66: AllowList is not
    // constructible from scripts ("No constructor for native class").
    // Fail open with a one-time warning; server-level allow-list still applies.
    if (!allowlistWarned) {
      allowlistWarned = true;
      console.warn(TAG, "op-level allowlist check unavailable (" + e + "); relying on server allow-list");
    }
    return true;
  }
}

function resolvePerm(typeId, states) {
  try {
    if (states && typeof states === "object" && Object.keys(states).length) {
      return BlockPermutation.resolve(typeId, states);
    }
  } catch { /* unknown state keys: fall back to the default permutation */ }
  return BlockPermutation.resolve(typeId);
}

function killEntityById(id) {
  try {
    for (const e of dim().getEntities()) {
      if (e.id === id) {
        try { e.remove(); } catch { e.kill(); }
        return true;
      }
    }
  } catch { /* best-effort despawn */ }
  return false;
}

function removeEntityRec(sessionId, id) {
  const list = entityBySession.get(sessionId);
  if (list) entityBySession.set(sessionId, list.filter((r) => r.id !== id));
}

function spawnEntityOp(op) {
  const p = op.payload ?? {};
  const [x, y, z] = p.pos ?? [];
  if ([x, y, z].some((v) => typeof v !== "number")) throw new Error("bad_pos");
  if (op.type === "spawn_display") throw new Error("display_unsupported");
  const list = entityBySession.get(op.sessionId) ?? [];
  if (list.length >= ENTITY_MAX) throw new Error("entity_limit");
  const d = dim();
  const loc = { x: x + 0.5, y, z: z + 0.5 };
  let ent = null;
  if (op.type === "spawn_armor_stand") {
    ent = d.spawnEntity("minecraft:armor_stand", loc);
    if (p.rotation) { try { ent.setRotation({ x: 0, y: p.rotation }); } catch { /* older API */ } }
  } else if (op.type === "spawn_item_frame") {
    const opts = {};
    if (p.item) { try { opts.initialItem = new ItemStack(p.item); } catch { /* bad id: empty frame */ } }
    ent = d.spawnEntity("minecraft:frame", loc, opts);
  } else if (op.type === "summon_mob") {
    const opts = {};
    if (p.name) opts.nameTag = p.name;
    ent = d.spawnEntity(p.type, loc, opts);
  } else {
    throw new Error("unsupported_op:" + op.type);
  }
  if (!ent) throw new Error("entity_decor_unsupported");
  list.push({ seq: op.seq, id: ent.id, type: op.type });
  entityBySession.set(op.sessionId, list);
  const stack = snapshots.get(op.sessionId) ?? [];
  stack.push({ kind: "entity", id: ent.id });
  while (stack.length > 32) stack.shift();
  snapshots.set(op.sessionId, stack);
  return true;
}

function applyOp(op) {
  if (!allowlistCheck(op)) throw new Error("allowlist_blocked");
  const d = dim();
  const p = op.payload ?? {};
  if (op.type === "set_block") {
    denyCheck(p.block);
    const prev = d.getBlock({ x: p.x, y: p.y, z: p.z });
    if (prev) pushSnap(op.sessionId, [{ x: p.x, y: p.y, z: p.z, block: prev.typeId }]);
    const perm = resolvePerm(p.block, p.states);
    const blk = d.getBlock({ x: p.x, y: p.y, z: p.z });
    if (!blk) throw new Error("chunk_not_loaded");
    blk.setPermutation(perm);
    if (blk.typeId !== perm.type.id) throw new Error("write_failed");
    return true;
  }
  if (op.type === "fill_box" || op.type === "clear_foundation") {
    if (op.type === "fill_box") denyCheck(p.block);
    const [x0, y0, z0] = p.box?.min ?? [];
    const [x1, y1, z1] = p.box?.max ?? [];
    if ([x0, y0, z0, x1, y1, z1].some((v) => typeof v !== "number")) throw new Error("bad box");
    const vol = (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
    if (vol > MAX_FILL) throw new Error("op_too_large");
    const perm = resolvePerm(op.type === "clear_foundation" ? "minecraft:air" : p.block,
      op.type === "clear_foundation" ? null : p.states);
    const snap = [];
    for (let x = x0; x <= x1; x++) for (let y = y0; y <= y1; y++) for (let z = z0; z <= z1; z++) {
      const prev = d.getBlock({ x, y, z });
      if (prev) snap.push({ x, y, z, block: prev.typeId });
    }
    pushSnap(op.sessionId, snap);
    for (let x = x0; x <= x1; x++) for (let y = y0; y <= y1; y++) for (let z = z0; z <= z1; z++) {
      const blk = d.getBlock({ x, y, z });
      if (!blk) throw new Error("chunk_not_loaded");
      blk.setPermutation(perm);
    }
    return true;
  }
  if (op.type === "replace_blocks") {
    denyCheck(p.to);
    const [x0, y0, z0] = p.box?.min ?? [];
    const [x1, y1, z1] = p.box?.max ?? [];
    if ([x0, y0, z0, x1, y1, z1].some((v) => typeof v !== "number")) throw new Error("bad box");
    const vol = (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
    if (vol > MAX_FILL) throw new Error("op_too_large");
    const from = new Set(Array.isArray(p.from) ? p.from : [p.from]);
    if (!from.size || Array.from(from).some((id) => typeof id !== "string")) throw new Error("bad from");
    const perm = resolvePerm(p.to, p.to_states);
    const snap = [];
    for (let x = x0; x <= x1; x++) for (let y = y0; y <= y1; y++) for (let z = z0; z <= z1; z++) {
      const blk = d.getBlock({ x, y, z });
      if (!blk) throw new Error("chunk_not_loaded");
      if (from.has(blk.typeId)) {
        snap.push({ x, y, z, block: blk.typeId });
        blk.setPermutation(perm);
      }
    }
    if (snap.length) pushSnap(op.sessionId, snap);
    return true;
  }
  if (op.type === "paste_template") {
    const name = p.template ?? p.name;
    const anchor = p.anchor;
    if (typeof name !== "string" || !Array.isArray(anchor) || anchor.length !== 3) throw new Error("bad_paste");
    const tpl = resolveTemplate(name);
    if (!tpl) throw new Error("unknown_template:" + name);
    for (const e of tpl.ops) denyCheck(e[3]);
    const [ax, ay, az] = anchor;
    const snap = [];
    for (const e of tpl.ops) {
      const [lx, ly, lz, block] = e;
      const pos = { x: ax + lx, y: ay + ly, z: az + lz };
      const prev = d.getBlock(pos);
      if (!prev) throw new Error("chunk_not_loaded");
      snap.push({ x: pos.x, y: pos.y, z: pos.z, block: prev.typeId });
      prev.setPermutation(BlockPermutation.resolve(block));
    }
    pushSnap(op.sessionId, snap);
    console.log(TAG, "pasted template=" + name + " ops=" + tpl.ops.length + " at " + JSON.stringify(anchor));
    return true;
  }
  if (op.type === "save_template") {
    const [x0, y0, z0] = p.region?.min ?? [];
    const [x1, y1, z1] = p.region?.max ?? [];
    if ([x0, y0, z0, x1, y1, z1].some((v) => typeof v !== "number")) throw new Error("bad_region");
    const vol = (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
    if (vol > 32768) throw new Error("template_too_large");
    const opsOut = [];
    for (let x = x0; x <= x1; x++) for (let y = y0; y <= y1; y++) for (let z = z0; z <= z1; z++) {
      const b = d.getBlock({ x, y, z });
      if (!b) throw new Error("chunk_not_loaded");
      if (b.typeId === "minecraft:air") continue;
      opsOut.push({ op: "set_block", x: x - x0, y: y - y0, z: z - z0, block: b.typeId });
    }
    send({ v: 1, kind: "template_result", sessionId: op.sessionId, name: p.name, bounds: { min: [0,0,0], max: [x1-x0, y1-y0, z1-z0] }, ops: opsOut });
    console.log(TAG, "template_result name=" + p.name + " ops=" + opsOut.length);
    if (opsOut.length > TEMPLATE_OP_CAP) throw new Error("template_too_large");
    storeTemplate(p.name, opsOut.map((o) => [o.x, o.y, o.z, o.block]));
    return true;
  }
  if (op.type === "spawn_armor_stand" || op.type === "spawn_display" || op.type === "spawn_item_frame" || op.type === "summon_mob") {
    return spawnEntityOp(op);
  }
  if (op.type === "session_end") {
    const list = entityBySession.get(op.sessionId) ?? [];
    if (p.keep_blocks === false) for (const rec of list) killEntityById(rec.id);
    entityBySession.delete(op.sessionId);
    snapshots.delete(op.sessionId);
    return true;
  }
  if (op.type === "undo_last") {
    const snap = snapshots.get(op.sessionId);
    if (!snap || !snap.length) throw new Error("nothing_to_undo");
    const last = snap.pop();
    if (!last) throw new Error("nothing_to_undo");
    if (!Array.isArray(last) && last.kind === "entity") {
      killEntityById(last.id);
      removeEntityRec(op.sessionId, last.id);
      return true;
    }
    const d2 = dim();
    for (const b of last) d2.getBlock({ x: b.x, y: b.y, z: b.z })?.setPermutation(BlockPermutation.resolve(b.block));
    return true;
  }
  throw new Error("unsupported_op:" + op.type);
}

function drain() {
  lastTick = Date.now();
  if (paused || !queue.length) return;
  let budget = OPS_PER_TICK;
  while (queue.length && budget-- > 0) {
    const op = queue.shift();
    try { applyOp(op); ack(op, "applied"); saveWm(op.sessionId, op.seq); }
    catch (e) { ack(op, "rejected", String(e?.message ?? e)); saveWm(op.sessionId, op.seq); }
  }
  tickMs = Date.now() - lastTick;
}

function heartbeat() {
  send({
    v: 1, kind: "heartbeat",
    watermarks,
    mspt: tickMs, tps: Math.min(20, Math.round(1000 / Math.max(tickMs, 1))),
    capabilities: { topdown_png: false, native_templates: true, entity_decor: false, block_states: true, registry_search: false, read_deep: false, read_map: false, read_entities: true, read_light: true, actions: ENABLE_ACTIONS },
  });
}

let origin = null;
async function resolveOrigin() {
  try {
    const s2 = world.getDefaultSpawnLocation();
    origin = { x: Math.floor(s2.x / 16) * 16, z: Math.floor(s2.z / 16) * 16 };
    console.log(TAG, "origin=" + JSON.stringify(origin));
    const mgr = world.tickingAreaManager;
    if (!mgr.hasTickingArea("mcai-ops")) {
      await mgr.createTickingArea("mcai-ops", {
        dimension: dim(),
        from: { x: origin.x - 16, y: -64, z: origin.z - 16 },
        to: { x: origin.x + 47, y: 320, z: origin.z + 47 },
      });
    }
    console.log(TAG, "ticking area ready (chunks=" + mgr.chunkCount + "/" + mgr.maxChunkCount + ")");
    try {
      try {
        const al = new adminModule.AllowList();
        console.log(TAG, "allowlist enabled=" + al.enabled + " entries=" + (al.entries?.length ?? "n/a"));
      } catch (e) {
        console.log(TAG, "allowlist api unavailable on this BDS (" + e + ")");
      }
    } catch (e) { console.log(TAG, "allowapi err " + e); }
    try { console.log(TAG, "ALLOWAPI=" + Object.getOwnPropertyNames(Object.getPrototypeOf(adminModule.AllowList ?? {})).join("|")); } catch (e) { console.log(TAG, "allowapi err " + e); }
  } catch (e) {
    console.log(TAG, "origin retry: " + e);
    system.runTimeout(resolveOrigin, 60);
  }
}

function sendHeightmap(sessionId, requestId, bounds) {
  const lines = [];
  const b = bounds && typeof bounds === "object" ? bounds : null;
  const o = b ? { x: b.minX | 0, z: b.minZ | 0 } : (origin ?? { x: 0, z: 0 });
  const dx = b && b.dx > 0 ? b.dx : 16;
  const dz = b && b.dz > 0 ? b.dz : 16;
  // session-scoped like the Java adapters: never show blocks above the session top
  const top = b ? Math.min((b.minY | 0) + Math.max(1, b.dy | 0) - 1, 320) : 320;
  try {
    const d = dim();
    for (let z = 0; z < dz; z++) {
      let line = "";
      for (let x = 0; x < dx; x++) {
        let h = 0;
        for (let y = top; y >= -64; y--) {
          const blk = d.getBlock({ x: o.x + x, y, z: o.z + z });
          if (blk && blk.typeId !== "minecraft:air") { h = y; break; }
        }
        line += Math.max(0, h).toString(36).padStart(2, "0");
      }
      lines.push(line);
    }
  } catch (e) {
    console.warn(TAG, "heightmap failed", e);
  }
  send({ v: 1, kind: "heightmap_result", requestId, origin: o, lines });
}


connectLoop();
system.runTimeout(resolveOrigin, 40);
system.runInterval(drain, 1);
system.runInterval(heartbeat, 100);
console.log(TAG, "adapter booted; url=" + cfg.url);
