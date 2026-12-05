import { describe, it, expect } from "vitest";
import { SessionManager } from "./manager.js";

const mk = () => new SessionManager({ maxExtent: { dx: 256, dy: 128, dz: 256 }, lockTtlMs: 30 * 60_000 });

describe("SessionManager", () => {
  it("starts a session and rejects overlapping extent on same adapter", () => {
    const m = mk();
    m.start({ name: "lobby", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 32, dy: 16, dz: 32 }, fineEdit: false, now: 0 });
    expect(() => m.start({ name: "house", adapterId: "paper-1", origin: [16,64,16], rotation: 0, extent: { dx: 32, dy: 16, dz: 32 }, fineEdit: false, now: 0 }))
      .toThrow(/overlap/i);
  });
  it("allows overlapping on a different adapter and rejects oversize extent", () => {
    const m = mk();
    m.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 32, dy: 16, dz: 32 }, fineEdit: false, now: 0 });
    expect(() => m.start({ name: "b", adapterId: "paper-2", origin: [0,64,0], rotation: 0, extent: { dx: 32, dy: 16, dz: 32 }, fineEdit: false, now: 0 })).not.toThrow();
    expect(() => m.start({ name: "c", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 999, dy: 16, dz: 16 }, fineEdit: false, now: 0 }))
      .toThrow(/max extent/i);
  });
  it("contains() enforces extent bounds", () => {
    const m = mk();
    const s = m.start({ name: "a", adapterId: "paper-1", origin: [10,64,10], rotation: 0, extent: { dx: 32, dy: 16, dz: 32 }, fineEdit: false, now: 0 });
    expect(m.contains(s, { min: [10,64,10], max: [41,79,41] })).toBe(true);
    expect(m.contains(s, { min: [9,64,10], max: [20,70,20] })).toBe(false);
  });
  it("ends session and frees the lock", () => {
    const m = mk();
    const s = m.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 32, dy: 16, dz: 32 }, fineEdit: false, now: 0 });
    m.end(s.id, true);
    expect(() => m.start({ name: "b", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 32, dy: 16, dz: 32 }, fineEdit: false, now: 1 })).not.toThrow();
  });
  it("expires stale locks", () => {
    const m = mk();
    m.start({ name: "a", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 32, dy: 16, dz: 32 }, fineEdit: false, now: 0 });
    m.expireStale(31 * 60_000);
    expect(() => m.start({ name: "b", adapterId: "paper-1", origin: [0,64,0], rotation: 0, extent: { dx: 32, dy: 16, dz: 32 }, fineEdit: false, now: 31 * 60_000 })).not.toThrow();
  });
});
