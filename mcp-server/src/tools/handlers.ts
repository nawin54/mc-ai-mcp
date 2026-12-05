import { validateCall } from "../validation/layer1.js";
import type { Ctx } from "../validation/layer1.js";

export async function handleTool(name: string, raw: unknown, ctx: Ctx) {
  const r = validateCall(name, raw, ctx);
  if (!r.ok) throw Object.assign(new Error(r.error), { code: r.code });
  if (name === "session_start") return ctx.sessions.start({ ...r.value, fineEdit: r.value.fine_edit ?? false, adapterId: (raw as any).adapter_id ?? "paper-1", now: ctx.now });
  if (name === "session_end") { ctx.queue.cancelAll(r.value.session_id); return ctx.sessions.end(r.value.session_id, r.value.keep_blocks); }
  if (name === "get_status") return { sessions: ctx.sessions.list() };
  if (name === "queue_control") {
    if (r.value.action === "cancel") ctx.queue.cancelAll(r.value.session_id);
    return { state: r.value.action };
  }
  const op = ctx.queue.enqueue(r.value.session_id, name, r.value);
  return { ticket_id: `${r.value.session_id}:${op.seq}`, seq: op.seq };
}
