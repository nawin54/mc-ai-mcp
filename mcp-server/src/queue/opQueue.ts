import Database from "better-sqlite3";

export type OpState = "queued" | "dispatched" | "applied" | "rejected" | "canceled";
export type Op = { seq: number; sessionId: string; type: string; payload: unknown; state: OpState; reason?: string };
/** One failed op surfaced by get_status; never carries payload/args data. */
export type RecentOpError = { seq: number; op: string; code: string; message: string };

export class OpQueue {
  private db: Database.Database;
  constructor(file: string) {
    this.db = new Database(file);
    this.db.pragma("journal_mode = WAL");
    this.db.exec(`CREATE TABLE IF NOT EXISTS ops (
      session_id TEXT NOT NULL, seq INTEGER NOT NULL, type TEXT NOT NULL,
      payload TEXT NOT NULL, state TEXT NOT NULL, reason TEXT,
      PRIMARY KEY (session_id, seq));`);
  }
  enqueue(sessionId: string, type: string, payload: unknown): Op {
    const row = this.db.prepare("SELECT COALESCE(MAX(seq),0) AS m FROM ops WHERE session_id = ?").get(sessionId) as { m: number };
    const seq = row.m + 1;
    this.db.prepare("INSERT INTO ops VALUES (?,?,?,?,?,NULL)").run(sessionId, seq, type, JSON.stringify(payload), "queued");
    return { seq, sessionId, type, payload, state: "queued" };
  }
  get(seq: number, sessionId?: string): Op | undefined {
    const stmt = sessionId
      ? this.db.prepare("SELECT * FROM ops WHERE session_id=? AND seq=?")
      : this.db.prepare("SELECT * FROM ops WHERE seq=? LIMIT 1");
    const r = (sessionId ? stmt.get(sessionId, seq) : stmt.get(seq)) as any;
    return r ? this.map(r) : undefined;
  }
  markDispatched(seq: number, s = this.anySession(seq)): void { this.setState(s, seq, "dispatched"); }
  markApplied(seq: number, s = this.anySession(seq)): void { this.setState(s, seq, "applied"); }
  markRejected(seq: number, reason: string, s = this.anySession(seq)): void { this.setState(s, seq, "rejected", reason); }
  pendingAfter(sessionId: string, watermark: number): Op[] {
    return (this.db.prepare("SELECT * FROM ops WHERE session_id=? AND seq>? AND state IN ('queued','dispatched') ORDER BY seq")
      .all(sessionId, watermark) as any[]).map((r) => this.map(r));
  }
  depth(sessionId: string): number {
    return (this.db.prepare("SELECT COUNT(*) AS c FROM ops WHERE session_id=? AND state IN ('queued','dispatched')").get(sessionId) as { c: number }).c;
  }
  cancelAll(sessionId: string): void {
    this.db.prepare("UPDATE ops SET state='canceled' WHERE session_id=? AND state IN ('queued','dispatched')").run(sessionId);
  }
  /** Recent rejected ops for one session, newest last, bounded to `limit` (get_status ring). */
  recentRejected(sessionId: string, limit = 3): RecentOpError[] {
    const rows = this.db.prepare(
      "SELECT seq, type, reason FROM ops WHERE session_id=? AND state='rejected' ORDER BY seq DESC LIMIT ?")
      .all(sessionId, limit) as Array<{ seq: number; type: string; reason: string | null }>;
    return rows.map((r) => {
      const message = String(r.reason ?? "rejected").slice(0, 160);
      const colon = message.indexOf(":");
      return { seq: r.seq, op: r.type, code: colon > 0 ? message.slice(0, colon) : message, message };
    }).reverse();
  }
  private anySession(seq: number): string {
    const r = this.db.prepare("SELECT session_id FROM ops WHERE seq=? LIMIT 1").get(seq) as any;
    if (!r) throw new Error("op not found: " + seq);
    return r.session_id;
  }
  private setState(sessionId: string, seq: number, state: OpState, reason?: string): void {
    this.db.prepare("UPDATE ops SET state=?, reason=? WHERE session_id=? AND seq=?").run(state, reason ?? null, sessionId, seq);
  }
  private map(r: any): Op { return { seq: r.seq, sessionId: r.session_id, type: r.type, payload: JSON.parse(r.payload), state: r.state, reason: r.reason ?? undefined }; }
}
