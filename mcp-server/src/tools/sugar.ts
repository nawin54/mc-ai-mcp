/**
 * Sugar ops compile server-side to a fill_box(+holes) payload before enqueue,
 * so adapters only ever execute the base op IR. Semantics are kept 1:1 with
 * the Java ToolRouter (mcai.core.control.ToolRouter#compileSugar).
 */
export type Vec3 = [number, number, number];
export type SugarBox = { min: Vec3; max: Vec3 };

export type CompiledFill = { ok: true; box: SugarBox; block: string; holes?: SugarBox[] };
export type CompileResult = CompiledFill | { ok: false; error: string };
export type CompileManyResult = { ok: true; fills: CompiledFill[] } | { ok: false; error: string };

const span = (a: number, b: number): [number, number] => (a <= b ? [a, b] : [b, a]);

/** One wall opening: its span on the wall axis plus the emitted hole box. */
type WallHole = { hlo: number; hhi: number; box: SugarBox };
type WallGeometry = {
  block: string; axis: "x" | "z"; fy: number; height: number; lo: number; hi: number; perp: number;
  holes: WallHole[];
};

function wallGeometry(v: any): { ok: true; g: WallGeometry } | { ok: false; error: string } {
  const from: Vec3 = v.from;
  const to: Vec3 | undefined = v.to;
  if (!to) return { ok: false, error: "wall_run requires to [x,y,z]" };
  const axis: "x" | "z" = v.axis;
  if (axis !== "x" && axis !== "z") return { ok: false, error: "wall_run axis must be x or z" };
  const height: number = v.height;
  if (height < 1 || height > 64) return { ok: false, error: "wall_run height must be 1..64" };
  const ai = axis === "x" ? 0 : 2;
  const pi = axis === "x" ? 2 : 0;
  const fy = from[1];
  if (fy !== to[1]) return { ok: false, error: "wall_run from/to must share the same base y" };
  if (from[pi] !== to[pi]) return { ok: false, error: `wall_run to must run along the ${axis} axis` };
  const [lo, hi] = span(from[ai], to[ai]);
  const length = hi - lo + 1;
  const perp = from[pi];
  const dir = to[ai] >= from[ai] ? 1 : -1;
  const openings: any[] = v.openings ?? [];
  if (openings.length > 32) return { ok: false, error: "wall_run openings must be <= 32" };
  const holes: WallHole[] = [];
  for (const o of openings) {
    if (o.type !== "door" && o.type !== "window") return { ok: false, error: "opening type must be window or door" };
    if (o.offset < 0 || o.width < 1 || o.offset + o.width > length) return { ok: false, error: "opening outside wall run" };
    if (o.type === "door" && o.height > height) return { ok: false, error: "door is taller than the wall" };
    if (o.type === "window" && o.height + 1 > height) return { ok: false, error: "window is taller than the wall" };
    const s0 = from[ai] + dir * o.offset;
    const s1 = s0 + dir * (o.width - 1);
    const [hlo, hhi] = span(s0, s1);
    const y0 = fy + (o.type === "door" ? 0 : 1);
    const y1 = y0 + o.height - 1;
    holes.push({ hlo, hhi, box: axis === "x"
      ? { min: [hlo, y0, perp], max: [hhi, y1, perp] }
      : { min: [perp, y0, hlo], max: [perp, y1, hhi] } });
  }
  return { ok: true, g: { block: v.material, axis, fy, height, lo, hi, perp, holes } };
}

/** fill_box payload for one wall segment: full height, one block thick. */
const wallFill = (g: WallGeometry, segLo: number, segHi: number, holes: WallHole[]): CompiledFill => ({
  ok: true,
  box: g.axis === "x"
    ? { min: [segLo, g.fy, g.perp], max: [segHi, g.fy + g.height - 1, g.perp] }
    : { min: [g.perp, g.fy, segLo], max: [g.perp, g.fy + g.height - 1, segHi] },
  block: g.block,
  ...(holes.length ? { holes: holes.map((h) => h.box) } : {}),
});

/** Single full-wall fill (the classic sugar form); compileWallRuns splits when needed. */
export function compileWallRun(v: any): CompileResult {
  const r = wallGeometry(v);
  if (!r.ok) return r;
  return wallFill(r.g, r.g.lo, r.g.hi, r.g.holes);
}

/**
 * fill_box accepts at most 16 holes, so a wall with more openings compiles to
 * contiguous fill_box segments along the wall axis. Boundaries sit after the
 * last opening of a group, so no hole is ever cut; the union of segments
 * reproduces the wall exactly (parity with Java compileWallRun).
 */
export function compileWallRuns(v: any): CompileManyResult {
  const r = wallGeometry(v);
  if (!r.ok) return r;
  const g = r.g;
  if (g.holes.length <= 16) return { ok: true, fills: [wallFill(g, g.lo, g.hi, g.holes)] };
  const sorted = [...g.holes].sort((a, b) => a.hlo - b.hlo || a.hhi - b.hhi);
  const fills: CompiledFill[] = [];
  let start = g.lo;
  let i = 0;
  while (i < sorted.length) {
    const end = Math.min(i + 16, sorted.length);
    let boundary = g.hi;
    if (end < sorted.length) {
      boundary = Math.max(...sorted.slice(i, end).map((h) => h.hhi));
      if (sorted[end].hlo <= boundary) {
        return { ok: false, error: "wall_run openings overlap too densely to split into <=16-hole fill_box segments" };
      }
    }
    fills.push(wallFill(g, start, boundary, sorted.slice(i, end)));
    start = boundary + 1;
    i = end;
  }
  return { ok: true, fills };
}

export function compileFloorSlab(v: any): CompileResult {
  const b: SugarBox = v.box;
  const thickness: number = v.thickness ?? 1;
  for (let i = 0; i < 3; i++) {
    if (b.min[i] > b.max[i]) return { ok: false, error: "floor_slab box is inverted" };
  }
  return {
    ok: true,
    box: {
      min: [b.min[0], b.min[1] - thickness + 1, b.min[2]],
      max: [b.max[0], b.min[1], b.max[2]],
    },
    block: v.material,
  };
}

export function compileSugar(name: string, v: any): CompileResult {
  if (name === "wall_run") return compileWallRun(v);
  if (name === "floor_slab") return compileFloorSlab(v);
  return { ok: false, error: `not a sugar op: ${name}` };
}
