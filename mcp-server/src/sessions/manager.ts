import { randomUUID } from "node:crypto";

export type Vec3 = [number, number, number];
export type Box = { min: Vec3; max: Vec3 };
export type Session = {
  id: string; name: string; adapterId: string; origin: Vec3;
  rotation: 0 | 90 | 180 | 270; extent: { dx: number; dy: number; dz: number };
  fineEdit: boolean; state: "active" | "ended"; createdAt: number; lockExpiresAt: number;
  /** In-game player that approves askeverytime plans (validated online at session_start). */
  requester?: string;
};
type StartInput = Omit<Session, "id" | "state" | "createdAt" | "lockExpiresAt"> & { now: number };

export class SessionManager {
  private sessions = new Map<string, Session>();
  constructor(private cfg: { maxExtent: { dx: number; dy: number; dz: number }; lockTtlMs: number }) {}

  start(i: StartInput): Session {
    const { dx, dy, dz } = i.extent;
    const m = this.cfg.maxExtent;
    if (dx > m.dx || dy > m.dy || dz > m.dz) throw new Error("extent exceeds max extent");
    const box = boxOf(i.origin, i.extent);
    for (const s of this.sessions.values()) {
      if (s.state === "active" && s.adapterId === i.adapterId && intersects(box, boxOf(s.origin, s.extent)))
        throw new Error("extent overlap with active session " + s.name);
    }
    const s: Session = { ...i, id: randomUUID(), state: "active", createdAt: i.now, lockExpiresAt: i.now + this.cfg.lockTtlMs };
    this.sessions.set(s.id, s);
    return s;
  }
  get(id: string): Session { const s = this.sessions.get(id); if (!s) throw new Error("session not found"); return s; }
  list(): Session[] { return [...this.sessions.values()].filter((s) => s.state === "active"); }
  end(id: string, _keep: boolean): { id: string } { const s = this.get(id); s.state = "ended"; return { id }; }
  expireStale(now: number): void { for (const s of this.sessions.values()) if (s.state === "active" && now > s.lockExpiresAt) s.state = "ended"; }
  contains(s: Session, box: Box): boolean { const outer = boxOf(s.origin, s.extent); return within(box, outer); }
}
export function boxOf(o: Vec3, e: { dx: number; dy: number; dz: number }): Box { return { min: o, max: [o[0]+e.dx-1, o[1]+e.dy-1, o[2]+e.dz-1] }; }
export function intersects(a: Box, b: Box): boolean { return a.min[0] <= b.max[0] && b.min[0] <= a.max[0] && a.min[1] <= b.max[1] && b.min[1] <= a.max[1] && a.min[2] <= b.max[2] && b.min[2] <= a.max[2]; }
export function within(inner: Box, outer: Box): boolean { return inner.min[0] >= outer.min[0] && inner.max[0] <= outer.max[0] && inner.min[1] >= outer.min[1] && inner.max[1] <= outer.max[1] && inner.min[2] >= outer.min[2] && inner.max[2] <= outer.max[2]; }
