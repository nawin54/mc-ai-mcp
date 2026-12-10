import { validateCall, registerTemplate, TEMPLATES, BUILTIN_TEMPLATES } from "../validation/layer1.js";
import type { Ctx } from "../validation/layer1.js";
import { chunkPayload } from "./chunks.js";
import { renderHeightPng } from "./png.js";
import { compileSugar } from "./sugar.js";
import { computePlan } from "./planLayout.js";

const isSugar = (name: string) => name === "wall_run" || name === "floor_slab";

/** Compiles a sugar op to its fill_box payload; layer1 already validated, so failures are defensive. */
function sugarPayload(name: string, value: any): any {
  const c = compileSugar(name, value);
  if (!c.ok) throw Object.assign(new Error(c.error), { code: "schema" });
  return { session_id: value.session_id, box: c.box, block: c.block, ...(c.holes ? { holes: c.holes } : {}) };
}

export async function handleTool(name: string, raw: unknown, ctx: Ctx) {
  const r = validateCall(name, raw, ctx);
  if (!r.ok) throw Object.assign(new Error(r.error), { code: r.code });
  if (name === "session_start") {
    const s = ctx.sessions.start({ ...r.value, fineEdit: r.value.fine_edit ?? false, adapterId: (raw as any).adapter_id ?? "paper-1", now: ctx.now });
    const m = (ctx.hub?.metrics(s.adapterId) ?? {}) as any;
    return { ...s, capabilities: {
      topdown_png: !!m?.capabilities?.topdown_png,
      native_templates: !!m?.capabilities?.native_templates,
      entity_decor: !!m?.capabilities?.entity_decor,
      block_states: !!m?.capabilities?.block_states,
      registry_search: !!m?.capabilities?.registry_search,
    } };
  }
  if (name === "session_end") {
    const s = ctx.sessions.get(r.value.session_id);
    ctx.queue.cancelAll(s.id);
    if (ctx.hub && (!ctx.hub.isOnline || ctx.hub.isOnline(s.adapterId))) {
      ctx.queue.enqueue(s.id, "session_end", { session_id: s.id, keep_blocks: r.value.keep_blocks });
      ctx.hub.dispatchPending?.(s.id, s.adapterId);
    }
    return ctx.sessions.end(s.id, r.value.keep_blocks);
  }
  if (name === "get_status") {
    const list = ctx.sessions.list();
    return {
      sessions: list,
      queue: list.map((s) => ({ session_id: s.id, depth: ctx.queue.depth(s.id) })),
      adapters: ctx.hub?.metrics() ?? [],
    };
  }
  if (name === "get_heightmap" || name === "capture_view") {
    const s = ctx.sessions.get(r.value.session_id);
    if (name === "capture_view" && r.value.mode === "ir") {
      return {
        mode: "ir",
        sessions: ctx.sessions.list().map((x) => ({ id: x.id, name: x.name, depth: ctx.queue.depth(x.id) })),
        adapters: ctx.hub?.metrics() ?? [],
      };
    }
    if (!ctx.hub) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    const lines = await ctx.hub.requestHeightmap(
      s.id, s.adapterId, 5000,
      { minX: s.origin[0], minY: s.origin[1], minZ: s.origin[2], dx: s.extent.dx, dy: s.extent.dy, dz: s.extent.dz },
    );
    if (name === "capture_view") {
      if (r.value.mode === "topdown_png") {
        const png = renderHeightPng(lines);
        return { mode: "topdown_png", png_base64: png.toString("base64"), lines, note: "height-shaded preview; material colours are not yet included" };
      }
      return { mode: "heightmap", lines };
    }
    return { lines };
  }
  if (name === "get_players") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    return { players: await ctx.hub.requestPlayers(s.adapterId, s.id, 5000) };
  }
  if (name === "get_world_state") {
    const s = ctx.sessions.get(r.value.session_id);
    if (!ctx.hub) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    return { world: await ctx.hub.requestWorld(s.adapterId, s.id, 5000) };
  }
  if (name === "search_registry") {
    if (!ctx.hub?.requestRegistry) throw Object.assign(new Error("adapter hub not attached"), { code: "hub_unavailable" });
    const m = ctx.hub.metrics();
    const list: any[] = Array.isArray(m) ? m : m ? [m] : [];
    const online = list.filter((x) => x?.online);
    const target = online.find((x) => x.adapterId === "paper-1") ?? online[0];
    if (!target) throw Object.assign(new Error("no online adapter for registry search"), { code: "adapter_offline" });
    const limit = r.value.limit ?? 50;
    const page = r.value.page ?? 0;
    const res = await ctx.hub.requestRegistry(String(target.adapterId), { kind: r.value.kind, query: r.value.query ?? "", limit, page }, 5000);
    const ids = (res.ids ?? []).slice(0, limit);
    return { ids, total: res.total ?? ids.length, has_more: !!res.has_more };
  }
  if (name === "queue_control") {
    const s = ctx.sessions.get(r.value.session_id);
    const action = r.value.action;
    if (action === "cancel") ctx.queue.cancelAll(s.id);
    ctx.hub?.setPaused(s.id, action === "pause");
    ctx.hub?.control(s.id, s.adapterId, action);
    return { state: action };
  }
  if (name === "list_templates") return { templates: [...TEMPLATES.keys()], builtin: BUILTIN_TEMPLATES };
  if (name === "save_template") registerTemplate(r.value.name);
  if (name === "apply_ops") {
    const sid: string = r.value.session_id;
    const s = ctx.sessions.get(sid);
    const ops: any[] = r.value.ops;
    let first = 0;
    let last = 0;
    for (let i = 0; i < ops.length; i++) {
      const { op, ...args } = ops[i];
      const inner = validateCall(op, { ...args, session_id: sid }, ctx);
      if (!inner.ok) {
        return {
          executed: i, error_index: i, error: inner.error, code: inner.code, remaining: ops.length - i - 1,
          ...(first ? { seq: first, seq_end: last } : {}),
        };
      }
      const opName = isSugar(op) ? "fill_box" : op;
      const opValue = isSugar(op) ? sugarPayload(op, { ...inner.value, session_id: sid }) : inner.value;
      for (const payload of chunkPayload(opName, opValue)) {
        const queued = ctx.queue.enqueue(sid, opName, payload);
        if (!first) first = queued.seq;
        last = queued.seq;
      }
    }
    ctx.hub?.dispatchPending?.(sid, s.adapterId);
    return { ticket_id: `${sid}:${first}`, seq: first, seq_end: last, executed: ops.length, remaining: 0 };
  }
  if (name === "compose_zone") {
    let first = 0;
    let last = 0;
    for (const p of r.value.placements) {
      const op = ctx.queue.enqueue(r.value.session_id, "paste_template", { session_id: r.value.session_id, template: p.template, anchor: p.anchor });
      if (!first) first = op.seq;
      last = op.seq;
    }
    return { ticket_id: `${r.value.session_id}:${first}`, seq: first, seq_end: last, placements: r.value.placements.length };
  }
  if (name === "plan_layout") {
    const plan = computePlan(r.value);
    if (!plan.ok || !r.value.apply) return plan;
    const sid: string = r.value.session_id;
    const s = ctx.sessions.get(sid);
    let first = 0;
    let last = 0;
    for (const entry of plan.ops as any[]) {
      const { op, ...args } = entry;
      const inner = validateCall(op, { ...args, session_id: sid }, ctx);
      if (!inner.ok) throw Object.assign(new Error(inner.error), { code: inner.code });
      const opName = isSugar(op) ? "fill_box" : op;
      const opValue = isSugar(op) ? sugarPayload(op, { ...inner.value, session_id: sid }) : inner.value;
      for (const payload of chunkPayload(opName, opValue)) {
        const queued = ctx.queue.enqueue(sid, opName, payload);
        if (!first) first = queued.seq;
        last = queued.seq;
      }
    }
    ctx.hub?.dispatchPending?.(sid, s.adapterId);
    return { ...plan, applied: { ticket_id: `${sid}:${first}`, seq: first, seq_end: last, executed: plan.ops.length } };
  }
  const opName = isSugar(name) ? "fill_box" : name;
  const opValue = isSugar(name) ? sugarPayload(name, r.value) : r.value;
  const payloads = chunkPayload(opName, opValue);
  if (payloads.length > 1) {
    let first = 0;
    let last = 0;
    for (const payload of payloads) {
      const chunk = ctx.queue.enqueue(r.value.session_id, opName, payload);
      if (!first) first = chunk.seq;
      last = chunk.seq;
    }
    const b = opName === "clone_region" ? opValue.src : opValue.box;
    const blocks = (b.max[0] - b.min[0] + 1) * (b.max[1] - b.min[1] + 1) * (b.max[2] - b.min[2] + 1);
    return { ticket_id: `${r.value.session_id}:${first}`, seq: first, seq_end: last, chunks: payloads.length, blocks };
  }
  const op = ctx.queue.enqueue(r.value.session_id, opName, payloads[0]);
  return { ticket_id: `${r.value.session_id}:${op.seq}`, seq: op.seq };
}
